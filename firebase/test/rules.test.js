// Ding's access rules against the Firestore emulator (run with `npm test`).
import { readFileSync } from 'node:fs';
import { after, beforeEach, describe, test } from 'node:test';
import {
  assertFails,
  assertSucceeds,
  initializeTestEnvironment,
} from '@firebase/rules-unit-testing';
import assert from 'node:assert/strict';
import {
  Bytes,
  collection,
  getDocs,
  query,
  where,
  arrayRemove,
  arrayUnion,
  deleteField,
  updateDoc,
  writeBatch,
  Timestamp,
  doc,
  getDoc,
  runTransaction,
  serverTimestamp,
  setDoc,
  deleteDoc,
} from 'firebase/firestore';

const env = await initializeTestEnvironment({
  projectId: 'demo-ding',
  firestore: { rules: readFileSync(new URL('../firestore.rules', import.meta.url), 'utf8') },
});

after(() => env.cleanup());

beforeEach(() => env.clearFirestore());

const db = (uid) => env.authenticatedContext(uid, { email: `${uid}@example.com` }).firestore();

const bytes = (n) => Bytes.fromUint8Array(new Uint8Array(n).fill(7));

/**
 * A write counted as one of the user's uploads, the way the app does it: `write(tx)` and
 * the usage raise in one transaction, counted in the current window; if that is refused,
 * once more as a new window's first.
 */
async function counted(firestore, uid, last, raiseBy, write) {
  const attempt = (newWindow) =>
    runTransaction(firestore, async (tx) => {
      const usage = doc(firestore, 'usage', uid);
      const now = (await tx.get(usage)).data();
      const fresh = newWindow || !now;
      tx.set(usage, {
        bytes: (now?.bytes ?? 0) + raiseBy,
        last,
        windowStart: fresh ? serverTimestamp() : now.windowStart,
        writes: fresh ? 1 : now.writes + 1,
      });
      write(tx);
    });
  try {
    await attempt(false);
  } catch {
    await attempt(true);
  }
}

/** Uploads a bundle the way the app does. */
function upload(firestore, uid, id, size, { raiseBy = size, last = id, space = `users/${uid}` } = {}) {
  return counted(firestore, uid, last, raiseBy, (tx) =>
    tx.set(doc(firestore, `${space}/bundles/${id}`), { data: bytes(size), at: serverTimestamp(), by: uid }),
  );
}

/** Sets a user's usage counter directly, as if they had uploaded before. */
function usageIs(uid, usage) {
  return env.withSecurityRulesDisabled((ctx) => setDoc(doc(ctx.firestore(), 'usage', uid), usage));
}

describe('saves', () => {
  test('a user can upload saves and read them back', async () => {
    await assertSucceeds(upload(db('alice'), 'alice', 'b1', 100));
    await assertSucceeds(getDoc(doc(db('alice'), 'users/alice/bundles/b1')));
  });

  test("nobody can read or write another user's saves", async () => {
    await upload(db('alice'), 'alice', 'b1', 100);
    await assertFails(getDoc(doc(db('bob'), 'users/alice/bundles/b1')));
    await assertFails(upload(db('bob'), 'bob', 'b2', 100, { space: 'users/alice' }));
  });

  test('signed-out visitors can do nothing', async () => {
    const visitor = env.unauthenticatedContext().firestore();
    await assertFails(getDoc(doc(visitor, 'users/alice/bundles/b1')));
    await assertFails(setDoc(doc(visitor, 'users/alice/bundles/b1'), { data: bytes(1) }));
  });

  test("an upload that doesn't raise the usage counter is refused", async () => {
    const alice = db('alice');
    await assertFails(
      setDoc(doc(alice, 'users/alice/bundles/b1'), { data: bytes(100), at: serverTimestamp(), by: 'alice' }),
    );
    await assertFails(upload(alice, 'alice', 'b1', 100, { raiseBy: 1 }));
  });

  test('one usage raise cannot cover a second upload', async () => {
    await assertFails(upload(db('alice'), 'alice', 'b1', 100, { last: 'other' }));
  });

  test('uploaded saves can never be changed or deleted', async () => {
    const alice = db('alice');
    await upload(alice, 'alice', 'b1', 100);
    await assertFails(setDoc(doc(alice, 'users/alice/bundles/b1'), { data: bytes(1) }));
    await assertFails(deleteDoc(doc(alice, 'users/alice/bundles/b1')));
  });
});

describe('limits', () => {
  test('an upload past the per-user byte cap is refused', async () => {
    await usageIs('alice', { bytes: 20 * 1024 * 1024 - 50, last: 'x', windowStart: Timestamp.now(), writes: 1 });
    await assertFails(upload(db('alice'), 'alice', 'b1', 100));
    await assertSucceeds(upload(db('alice'), 'alice', 'b2', 50));
  });

  test('an upload bigger than one cloud document allows is refused', async () => {
    await assertFails(upload(db('alice'), 'alice', 'b1', 1_000_001));
  });

  test('too many uploads in an hour are refused', async () => {
    await usageIs('alice', { bytes: 100, last: 'x', windowStart: Timestamp.now(), writes: 120 });
    await assertFails(upload(db('alice'), 'alice', 'b1', 100));
  });

  test('a new hour starts a new window of uploads', async () => {
    const twoHoursAgo = Timestamp.fromMillis(Date.now() - 2 * 3600_000);
    await usageIs('alice', { bytes: 100, last: 'x', windowStart: twoHoursAgo, writes: 120 });
    await assertSucceeds(upload(db('alice'), 'alice', 'b1', 100));
  });

  test("the upload window can't be restarted early to dodge the limit", async () => {
    await usageIs('alice', { bytes: 100, last: 'x', windowStart: Timestamp.now(), writes: 120 });
    const alice = db('alice');
    await assertFails(
      runTransaction(alice, async (tx) => {
        tx.set(doc(alice, 'usage/alice'), { bytes: 200, last: 'b1', windowStart: serverTimestamp(), writes: 1 });
        tx.set(doc(alice, 'users/alice/bundles/b1'), { data: bytes(100), at: serverTimestamp(), by: 'alice' });
      }),
    );
  });

  test("a user's usage can't be lowered, deleted, or touched by anyone else", async () => {
    await upload(db('alice'), 'alice', 'b1', 100);
    const alice = db('alice');
    await assertFails(setDoc(doc(alice, 'usage/alice'), { bytes: 0, last: 'x', windowStart: serverTimestamp(), writes: 1 }));
    await assertFails(deleteDoc(doc(alice, 'usage/alice')));
    await assertFails(getDoc(doc(db('bob'), 'usage/alice')));
  });
});

describe('households', () => {
  /** `uid` starts the household `hid`, as the app does. */
  const start = (uid, hid) => {
    const firestore = db(uid);
    return counted(firestore, uid, hid, 0, (tx) =>
      tx.set(doc(firestore, 'households', hid), { members: [uid], emails: { [uid]: `${uid}@example.com` } }),
    );
  };

  /** `uid`, in `hid`, invites `email`. */
  const invite = (uid, hid, email) => {
    const firestore = db(uid);
    return counted(firestore, uid, email, 0, (tx) =>
      tx.set(doc(firestore, 'invites', email), { household: hid, from: uid, fromEmail: `${uid}@example.com` }),
    );
  };

  /** `uid` joins `hid` with the invite to their email, as the app does. */
  const join = (uid, hid) => {
    const firestore = db(uid);
    const batch = writeBatch(firestore);
    batch.update(doc(firestore, 'households', hid), {
      members: arrayUnion(uid),
      [`emails.${uid}`]: `${uid}@example.com`,
    });
    batch.delete(doc(firestore, 'invites', `${uid}@example.com`));
    return batch.commit();
  };

  test('someone invited by email joins, and then both share saves', async () => {
    await assertSucceeds(start('alice', 'h1'));
    await assertSucceeds(invite('alice', 'h1', 'bob@example.com'));
    await assertSucceeds(getDoc(doc(db('bob'), 'invites/bob@example.com')));
    await assertSucceeds(join('bob', 'h1'));
    await assertSucceeds(upload(db('alice'), 'alice', 'b1', 100, { space: 'households/h1' }));
    await assertSucceeds(getDoc(doc(db('bob'), 'households/h1/bundles/b1')));
    await assertSucceeds(upload(db('bob'), 'bob', 'b2', 100, { space: 'households/h1' }));
  });

  test("outsiders can't see a household, its saves or its invites, nor join uninvited", async () => {
    await start('alice', 'h1');
    await upload(db('alice'), 'alice', 'b1', 100, { space: 'households/h1' });
    await invite('alice', 'h1', 'bob@example.com');
    await assertFails(getDoc(doc(db('eve'), 'households/h1')));
    await assertFails(getDoc(doc(db('eve'), 'households/h1/bundles/b1')));
    await assertFails(getDoc(doc(db('eve'), 'invites/bob@example.com')));
    await assertFails(upload(db('eve'), 'eve', 'b2', 100, { space: 'households/h1' }));
    await assertFails(
      updateDoc(doc(db('eve'), 'households/h1'), { members: arrayUnion('eve'), 'emails.eve': 'eve@example.com' }),
    );
  });

  test("an invite to one household doesn't let anyone into another", async () => {
    await start('alice', 'h1');
    await start('carol', 'h2');
    await invite('alice', 'h1', 'bob@example.com');
    await assertFails(join('bob', 'h2'));
  });

  test('the sender can list the invites they sent, the way the app asks', async () => {
    await start('alice', 'h1');
    await invite('alice', 'h1', 'bob@example.com');
    const sent = await assertSucceeds(
      getDocs(query(collection(db('alice'), 'invites'), where('from', '==', 'alice'))),
    );
    assert.equal(sent.size, 1);
    await assertFails(getDocs(query(collection(db('eve'), 'invites'), where('from', '==', 'alice'))));
  });

  test('only members invite, and nobody invites themselves', async () => {
    await start('alice', 'h1');
    await assertFails(invite('eve', 'h1', 'bob@example.com'));
    await assertFails(invite('alice', 'h1', 'alice@example.com'));
  });

  test('a household of two is full', async () => {
    await start('alice', 'h1');
    await invite('alice', 'h1', 'bob@example.com');
    await join('bob', 'h1');
    await invite('alice', 'h1', 'carol@example.com');
    await assertFails(join('carol', 'h1'));
  });

  test('people leave on their own, and nobody removes anyone else', async () => {
    await start('alice', 'h1');
    await invite('alice', 'h1', 'bob@example.com');
    await join('bob', 'h1');
    await assertFails(
      updateDoc(doc(db('alice'), 'households/h1'), { members: arrayRemove('bob'), 'emails.bob': deleteField() }),
    );
    await assertSucceeds(
      updateDoc(doc(db('bob'), 'households/h1'), { members: arrayRemove('bob'), 'emails.bob': deleteField() }),
    );
    await assertFails(getDoc(doc(db('bob'), 'households/h1/bundles/x')));
  });

  test('starting households and inviting count against the hourly limit', async () => {
    await usageIs('alice', { bytes: 100, last: 'x', windowStart: Timestamp.now(), writes: 120 });
    await assertFails(start('alice', 'h1'));
  });
});

describe('sync unlock', () => {
  const household = (members) =>
    env.withSecurityRulesDisabled((ctx) =>
      setDoc(doc(ctx.firestore(), 'households/h1'), {
        members,
        emails: Object.fromEntries(members.map((m) => [m, `${m}@example.com`])),
      }),
    );

  /** `uid` records their unlock, as the app does after a purchase. */
  const record = (uid, store = 'play') =>
    setDoc(doc(db(uid), 'unlocks', uid), { store, at: serverTimestamp() });

  /** `uid` brings their unlock to `hid`, as the app does. */
  const mark = (uid, hid = 'h1') => updateDoc(doc(db(uid), 'households', hid), { unlocked: arrayUnion(uid) });

  test('a buyer records their unlock once, and only they can read it', async () => {
    await assertSucceeds(record('alice'));
    await assertSucceeds(getDoc(doc(db('alice'), 'unlocks/alice')));
    await assertFails(getDoc(doc(db('bob'), 'unlocks/alice')));
    await assertFails(setDoc(doc(db('alice'), 'unlocks/alice'), { store: 'play', at: serverTimestamp() }));
    await assertFails(deleteDoc(doc(db('alice'), 'unlocks/alice')));
  });

  test("nobody records an unlock for someone else, or from a store that isn't one", async () => {
    await assertFails(setDoc(doc(db('eve'), 'unlocks/alice'), { store: 'play', at: serverTimestamp() }));
    await assertFails(record('alice', 'free'));
  });

  test('a buyer brings the unlock to their household, and the other person sees it', async () => {
    await household(['alice', 'bob']);
    await record('alice');
    await assertSucceeds(mark('alice'));
    const seen = await assertSucceeds(getDoc(doc(db('bob'), 'households/h1')));
    assert.deepEqual(seen.data().unlocked, ['alice']);
  });

  test('only someone holding an unlock marks a household unlocked, and only as themselves', async () => {
    await household(['alice', 'bob']);
    await assertFails(mark('alice'));
    await record('alice');
    await assertFails(updateDoc(doc(db('bob'), 'households/h1'), { unlocked: arrayUnion('alice') }));
    await assertFails(mark('eve'));
  });

  test("leaving takes the leaver's unlock out of the household", async () => {
    await household(['alice', 'bob']);
    await record('alice');
    await mark('alice');
    await assertFails(
      updateDoc(doc(db('alice'), 'households/h1'), { members: arrayRemove('alice'), 'emails.alice': deleteField() }),
    );
    await assertSucceeds(
      updateDoc(doc(db('alice'), 'households/h1'), {
        members: arrayRemove('alice'),
        'emails.alice': deleteField(),
        unlocked: arrayRemove('alice'),
      }),
    );
  });

  test("the other person can't take the buyer's unlock away", async () => {
    await household(['alice', 'bob']);
    await record('alice');
    await mark('alice');
    await assertFails(updateDoc(doc(db('bob'), 'households/h1'), { unlocked: arrayRemove('alice') }));
  });
});

describe('sounds', () => {
  /** Uploads piece `n` of `of` of the sound `hash`, the way the app does. */
  const piece = (uid, hash, n, of, size, { space = `users/${uid}`, id = `${hash}.${n}` } = {}) => {
    const firestore = db(uid);
    return counted(firestore, uid, id, size, (tx) =>
      tx.set(doc(firestore, `${space}/sounds/${id}`), {
        data: bytes(size),
        hash,
        n,
        of,
        at: serverTimestamp(),
        by: uid,
      }),
    );
  };

  test("a user uploads a sound's pieces, counted against their bytes, and reads them back", async () => {
    await assertSucceeds(piece('alice', 'abc', 0, 2, 500));
    await assertSucceeds(piece('alice', 'abc', 1, 2, 300));
    await assertSucceeds(getDoc(doc(db('alice'), 'users/alice/sounds/abc.1')));
    await assertFails(getDoc(doc(db('bob'), 'users/alice/sounds/abc.1')));
  });

  test("a piece must be filed under its sound's hash and number", async () => {
    await assertFails(piece('alice', 'abc', 0, 1, 10, { id: 'xyz.0' }));
    await assertFails(piece('alice', 'abc', 2, 2, 10));
  });

  test('pieces past the byte cap are refused', async () => {
    await usageIs('alice', { bytes: 20 * 1024 * 1024 - 100, last: 'x', windowStart: Timestamp.now(), writes: 1 });
    await assertFails(piece('alice', 'abc', 0, 1, 500));
  });

  test('pieces can never be changed or deleted', async () => {
    await piece('alice', 'abc', 0, 1, 10);
    await assertFails(setDoc(doc(db('alice'), 'users/alice/sounds/abc.0'), { data: bytes(1) }));
    await assertFails(deleteDoc(doc(db('alice'), 'users/alice/sounds/abc.0')));
  });
});

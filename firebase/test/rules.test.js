// Ding's access rules against the Firestore emulator (run with `npm test`).
import { readFileSync } from 'node:fs';
import { after, beforeEach, describe, test } from 'node:test';
import {
  assertFails,
  assertSucceeds,
  initializeTestEnvironment,
} from '@firebase/rules-unit-testing';
import {
  Bytes,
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

const db = (uid) => env.authenticatedContext(uid).firestore();

const bytes = (n) => Bytes.fromUint8Array(new Uint8Array(n).fill(7));

/**
 * Uploads a bundle the way the app does: the bundle and its usage raise in one write,
 * counted in the current window; if that is refused, once more as a new window's first.
 */
async function upload(firestore, uid, id, size, { raiseBy = size, last = id, space = `users/${uid}` } = {}) {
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
      tx.set(doc(firestore, `${space}/bundles/${id}`), {
        data: bytes(size),
        at: serverTimestamp(),
        by: uid,
      });
    });
  try {
    await attempt(false);
  } catch {
    await attempt(true);
  }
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

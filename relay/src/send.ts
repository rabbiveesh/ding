/**
 * Handing a sent timer to the rest of the household: who may send, and which phones get
 * it. The timer itself is opaque here (the app's core writes and reads it); this only
 * checks the sender and addresses the push.
 */

/** A phone that can be sent timers: whose it is, and its push address. */
export interface Device {
  uid: string;
  token: string;
}

/** What sending needs from the outside world. */
export interface Deps {
  /** The uid the Firebase ID token belongs to, or null if it isn't a valid one. */
  verify(idToken: string): Promise<string | null>;
  /** Whether this uid may send now (a rate limit per person). */
  allowed(uid: string): Promise<boolean>;
  /**
   * The household's members and its phones, read as the sender (with their ID token), so
   * the access rules decide: null if the sender isn't in it.
   */
  household(idToken: string, household: string): Promise<{ members: string[]; devices: Device[] } | null>;
  /** Pushes `timer` to a phone, for `ttlSecs` at most. False if the phone is gone. */
  push(token: string, timer: string, ttlSecs: number): Promise<boolean>;
}

/** What the app sends: which household, the timer as the core wrote it, and how long the offer lasts. */
export interface SendRequest {
  household: string;
  timer: string;
  ttlSecs: number;
}

/** The longest a message can be (FCM data messages hold 4 KB). */
const MAX_TIMER_BYTES = 3_000;
/** The longest FCM keeps a message for a phone that is off (28 days). */
const MAX_TTL_SECS = 28 * 24 * 60 * 60;

export function parseRequest(body: unknown): SendRequest | null {
  if (typeof body !== "object" || body === null) return null;
  const { household, timer, ttlSecs } = body as Record<string, unknown>;
  if (typeof household !== "string" || !/^[A-Za-z0-9]{1,64}$/.test(household)) return null;
  if (typeof timer !== "string" || timer.length === 0) return null;
  if (new TextEncoder().encode(timer).length > MAX_TIMER_BYTES) return null;
  if (typeof ttlSecs !== "number" || !Number.isInteger(ttlSecs) || ttlSecs < 1 || ttlSecs > MAX_TTL_SECS) return null;
  return { household, timer, ttlSecs };
}

/** The answer to a send: an HTTP status and how many phones were reached. */
export interface Sent {
  status: number;
  reached: number;
}

/** Sends `body` from whoever `idToken` is to the other members' phones. */
export async function send(idToken: string | null, body: unknown, deps: Deps): Promise<Sent> {
  if (!idToken) return { status: 401, reached: 0 };
  const uid = await deps.verify(idToken);
  if (!uid) return { status: 401, reached: 0 };
  const request = parseRequest(body);
  if (!request) return { status: 400, reached: 0 };
  if (!(await deps.allowed(uid))) return { status: 429, reached: 0 };
  const household = await deps.household(idToken, request.household);
  if (!household || !household.members.includes(uid)) return { status: 403, reached: 0 };
  // Only the other people's phones, and only while they are still in the household.
  const to = household.devices.filter((d) => d.uid !== uid && household.members.includes(d.uid));
  const results = await Promise.all(to.map((d) => deps.push(d.token, request.timer, request.ttlSecs)));
  return { status: 200, reached: results.filter(Boolean).length };
}

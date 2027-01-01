/**
 * Ding's relay: POST /timers with a Firebase ID token hands a running timer to the rest of
 * the household as a push. Firebase's free plan has no server of its own, and FCM can't
 * be sent from a phone, so this small Worker does it.
 */
import { firebaseKeys, messagingToken, pushTimer, readHousehold, verifyIdToken, type ServiceAccount } from "./google";
import { send } from "./send";

export interface Env {
  /** The Firebase project, e.g. ding-2cdc2. */
  PROJECT_ID: string;
  /** The key (JSON) of a service account that may only send pushes. A secret. */
  SERVICE_ACCOUNT: string;
  /** Sends per person per minute. */
  SENDS: { limit(options: { key: string }): Promise<{ success: boolean }> };
}

export default {
  async fetch(request: Request, env: Env): Promise<Response> {
    const url = new URL(request.url);
    if (url.pathname !== "/timers") return new Response(null, { status: 404 });
    if (request.method !== "POST") return new Response(null, { status: 405 });
    const idToken = request.headers.get("authorization")?.match(/^Bearer (.+)$/)?.[1] ?? null;
    const body = await request.json().catch(() => null);
    let accessToken: Promise<string> | null = null;
    const sent = await send(idToken, body, {
      verify: (token) => verifyIdToken(token, env.PROJECT_ID, firebaseKeys),
      allowed: async (uid) => (await env.SENDS.limit({ key: uid })).success,
      household: (token, household) => readHousehold(env.PROJECT_ID, token, household),
      push: async (token, timer, ttlSecs) => {
        accessToken ??= messagingToken(JSON.parse(env.SERVICE_ACCOUNT) as ServiceAccount);
        return pushTimer(env.PROJECT_ID, await accessToken, token, timer, ttlSecs);
      },
    });
    return Response.json({ reached: sent.reached }, { status: sent.status });
  },
};

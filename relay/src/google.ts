/**
 * Google's side: checking Firebase ID tokens, reading Firestore as the signed-in user, and
 * sending pushes with Firebase Cloud Messaging. JWTs are jose's; nothing here signs or
 * checks a token by hand.
 */
import { createRemoteJWKSet, importPKCS8, jwtVerify, SignJWT, type JWTVerifyGetKey } from "jose";
import type { Device } from "./send";

/** The keys Firebase signs ID tokens with. */
const FIREBASE_KEYS = "https://www.googleapis.com/service_accounts/v1/jwk/securetoken@system.gserviceaccount.com";

export const firebaseKeys: JWTVerifyGetKey = createRemoteJWKSet(new URL(FIREBASE_KEYS));

/**
 * The uid of a Firebase ID token for `projectId`, or null if it isn't a valid one. As
 * Firebase's docs say to check one with a JWT library: RS256, its issuer and audience,
 * not expired, and a subject.
 */
export async function verifyIdToken(idToken: string, projectId: string, keys: JWTVerifyGetKey): Promise<string | null> {
  try {
    const { payload } = await jwtVerify(idToken, keys, {
      algorithms: ["RS256"],
      issuer: `https://securetoken.google.com/${projectId}`,
      audience: projectId,
    });
    return typeof payload.sub === "string" && payload.sub.length > 0 ? payload.sub : null;
  } catch {
    return null;
  }
}

/** The service account that may send pushes (its key, as Google downloads it). */
export interface ServiceAccount {
  client_email: string;
  private_key: string;
}

const MESSAGING_SCOPE = "https://www.googleapis.com/auth/firebase.messaging";
const TOKEN_URL = "https://oauth2.googleapis.com/token";

/** An access token for sending pushes, by Google's service-account flow (a signed JWT, exchanged). */
export async function messagingToken(account: ServiceAccount, fetcher: typeof fetch = fetch): Promise<string> {
  const key = await importPKCS8(account.private_key, "RS256");
  const assertion = await new SignJWT({ scope: MESSAGING_SCOPE })
    .setProtectedHeader({ alg: "RS256", typ: "JWT" })
    .setIssuer(account.client_email)
    .setAudience(TOKEN_URL)
    .setIssuedAt()
    .setExpirationTime("1h")
    .sign(key);
  const response = await fetcher(TOKEN_URL, {
    method: "POST",
    headers: { "content-type": "application/x-www-form-urlencoded" },
    body: new URLSearchParams({ grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer", assertion }),
  });
  if (!response.ok) throw new Error(`token exchange failed: ${response.status}`);
  const { access_token } = (await response.json()) as { access_token: string };
  return access_token;
}

type FirestoreValue = { stringValue?: string; arrayValue?: { values?: FirestoreValue[] } };
type FirestoreDoc = { fields?: Record<string, FirestoreValue> };

/** A household's members and phones, read from Firestore as the user whose ID token this is. */
export async function readHousehold(
  projectId: string,
  idToken: string,
  household: string,
  fetcher: typeof fetch = fetch,
): Promise<{ members: string[]; devices: Device[] } | null> {
  const base = `https://firestore.googleapis.com/v1/projects/${projectId}/databases/(default)/documents/households/${household}`;
  const headers = { authorization: `Bearer ${idToken}` };
  const [doc, list] = await Promise.all([fetcher(base, { headers }), fetcher(`${base}/devices?pageSize=20`, { headers })]);
  if (!doc.ok || !list.ok) return null;
  const members = ((await doc.json()) as FirestoreDoc).fields?.members?.arrayValue?.values ?? [];
  const devices = ((await list.json()) as { documents?: FirestoreDoc[] }).documents ?? [];
  return {
    members: members.flatMap((m) => (m.stringValue ? [m.stringValue] : [])),
    devices: devices.flatMap((d) => {
      const uid = d.fields?.uid?.stringValue;
      const token = d.fields?.token?.stringValue;
      return uid && token ? [{ uid, token }] : [];
    }),
  };
}

/**
 * Pushes `timer` to the phone `token` as a data message, delivered at once even to a
 * sleeping phone, and dropped once `ttlSecs` pass (the timer will have rung by then).
 * False if the phone is no longer there.
 */
export async function pushTimer(
  projectId: string,
  accessToken: string,
  token: string,
  timer: string,
  ttlSecs: number,
  fetcher: typeof fetch = fetch,
): Promise<boolean> {
  const response = await fetcher(`https://fcm.googleapis.com/v1/projects/${projectId}/messages:send`, {
    method: "POST",
    headers: { authorization: `Bearer ${accessToken}`, "content-type": "application/json" },
    body: JSON.stringify({
      message: { token, data: { timer }, android: { priority: "high", ttl: `${ttlSecs}s` } },
    }),
  });
  return response.ok;
}

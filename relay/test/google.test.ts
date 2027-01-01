import { createLocalJWKSet, exportJWK, generateKeyPair, SignJWT } from "jose";
import { describe, expect, it } from "vitest";
import { pushTimer, readHousehold, verifyIdToken } from "../src/google";

const project = "ding-test";

async function signer() {
  const { publicKey, privateKey } = await generateKeyPair("RS256");
  const jwk = { ...(await exportJWK(publicKey)), kid: "k1", alg: "RS256" };
  const keys = createLocalJWKSet({ keys: [jwk] });
  const token = (claims: { iss?: string; aud?: string; sub?: string; exp?: string }) =>
    new SignJWT({})
      .setProtectedHeader({ alg: "RS256", kid: "k1" })
      .setIssuer(claims.iss ?? `https://securetoken.google.com/${project}`)
      .setAudience(claims.aud ?? project)
      .setSubject(claims.sub ?? "user-1")
      .setIssuedAt()
      .setExpirationTime(claims.exp ?? "1h")
      .sign(privateKey);
  return { keys, token };
}

describe("checking who is signed in", () => {
  it("knows the user from a token Firebase signed for this project", async () => {
    const { keys, token } = await signer();
    expect(await verifyIdToken(await token({}), project, keys)).toBe("user-1");
  });

  it("refuses a token for another project, from another issuer, or expired", async () => {
    const { keys, token } = await signer();
    expect(await verifyIdToken(await token({ aud: "other" }), project, keys)).toBeNull();
    expect(await verifyIdToken(await token({ iss: "https://evil.example" }), project, keys)).toBeNull();
    expect(await verifyIdToken(await token({ exp: "-1m" }), project, keys)).toBeNull();
    expect(await verifyIdToken("not a token", project, keys)).toBeNull();
  });

  it("refuses a token signed by someone else", async () => {
    const { keys } = await signer();
    const { token: forge } = await signer();
    expect(await verifyIdToken(await forge({}), project, keys)).toBeNull();
  });
});

describe("reading the household as the sender", () => {
  it("reads its members and phones with the sender's own sign-in", async () => {
    const asked: [string, string | null][] = [];
    const fetcher = (async (url: string, init: RequestInit) => {
      asked.push([url, new Headers(init.headers).get("authorization")]);
      const json = url.endsWith("/devices?pageSize=20")
        ? { documents: [{ fields: { uid: { stringValue: "b" }, token: { stringValue: "tb" } } }, { fields: {} }] }
        : { fields: { members: { arrayValue: { values: [{ stringValue: "a" }, { stringValue: "b" }] } } } };
      return Response.json(json);
    }) as typeof fetch;
    expect(await readHousehold(project, "id-token", "h1", fetcher)).toEqual({
      members: ["a", "b"],
      devices: [{ uid: "b", token: "tb" }],
    });
    expect(asked.every(([, auth]) => auth === "Bearer id-token")).toBe(true);
    expect(asked[0][0]).toContain(`/projects/${project}/databases/(default)/documents/households/h1`);
  });

  it("gets nothing when the access rules refuse the sender", async () => {
    const fetcher = (async () => new Response(null, { status: 403 })) as unknown as typeof fetch;
    expect(await readHousehold(project, "id-token", "h1", fetcher)).toBeNull();
  });
});

describe("pushing a timer", () => {
  it("sends it as a high-priority data message that lapses when the timer would have rung", async () => {
    let sent: unknown;
    const fetcher = (async (_url: string, init: RequestInit) => {
      sent = JSON.parse(init.body as string);
      return Response.json({ name: "m1" });
    }) as typeof fetch;
    expect(await pushTimer(project, "access", "phone-token", "{}", 240, fetcher)).toBe(true);
    expect(sent).toEqual({
      message: { token: "phone-token", data: { timer: "{}" }, android: { priority: "high", ttl: "240s" } },
    });
  });
});

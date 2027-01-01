import { describe, expect, it } from "vitest";
import { send, type Deps, type Device } from "../src/send";

const timer = '{"format":1,"timer":{}}';
const body = { household: "h1", timer, ttlSecs: 240 };

function deps(overrides: Partial<Deps> = {}, devices: Device[] = []) {
  const pushed: string[] = [];
  const all: Deps = {
    verify: async (token) => (token === "sender-token" ? "sender" : null),
    allowed: async () => true,
    household: async () => ({ members: ["sender", "other"], devices }),
    push: async (token) => {
      pushed.push(token);
      return true;
    },
    ...overrides,
  };
  return { all, pushed };
}

describe("sending a running timer to the household", () => {
  it("reaches every phone of the other person, and none of the sender's", async () => {
    const { all, pushed } = deps({}, [
      { uid: "sender", token: "my-phone" },
      { uid: "other", token: "their-phone" },
      { uid: "other", token: "their-tablet" },
    ]);
    expect(await send("sender-token", body, all)).toEqual({ status: 200, reached: 2 });
    expect(pushed).toEqual(["their-phone", "their-tablet"]);
  });

  it("doesn't reach someone who has left the household", async () => {
    const { all, pushed } = deps({}, [{ uid: "gone", token: "old-phone" }]);
    expect(await send("sender-token", body, all)).toEqual({ status: 200, reached: 0 });
    expect(pushed).toEqual([]);
  });

  it("is refused without a valid sign-in", async () => {
    const { all, pushed } = deps({}, [{ uid: "other", token: "their-phone" }]);
    expect((await send(null, body, all)).status).toBe(401);
    expect((await send("forged", body, all)).status).toBe(401);
    expect(pushed).toEqual([]);
  });

  it("is refused to someone outside the household", async () => {
    const { all, pushed } = deps({ household: async () => null }, []);
    expect((await send("sender-token", body, all)).status).toBe(403);
    const notMember = deps({ household: async () => ({ members: ["other"], devices: [{ uid: "other", token: "t" }] }) });
    expect((await send("sender-token", body, notMember.all)).status).toBe(403);
    expect([...pushed, ...notMember.pushed]).toEqual([]);
  });

  it("is refused when the sender sends too many too fast", async () => {
    const { all } = deps({ allowed: async () => false }, [{ uid: "other", token: "their-phone" }]);
    expect((await send("sender-token", body, all)).status).toBe(429);
  });

  it("is refused when the timer is missing, too big, or lasts no time", async () => {
    const { all } = deps();
    for (const bad of [
      null,
      { ...body, household: "../users/x" },
      { ...body, timer: "" },
      { ...body, timer: "x".repeat(4000) },
      { ...body, ttlSecs: 0 },
      { ...body, ttlSecs: 1.5 },
    ]) {
      expect((await send("sender-token", bad, all)).status).toBe(400);
    }
  });

  it("counts only the phones the push actually reached", async () => {
    const { all } = deps({ push: async (token) => token !== "gone-phone" }, [
      { uid: "other", token: "their-phone" },
      { uid: "other", token: "gone-phone" },
    ]);
    expect(await send("sender-token", body, all)).toEqual({ status: 200, reached: 1 });
  });
});

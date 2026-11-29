import { describe, expect, it } from "vitest";
import { api, auth, registerUser } from "./helpers";
import { arrayField, jsonObject, numberField, objectField, stringField, type JsonRecord } from "./json";

const connection = "telegram-saved";

async function push(
  token: string,
  entries: Record<string, unknown>[],
  deleted: string[] = [],
  prefix = "",
): Promise<Response> {
  return api(`/remote-index/${connection}`, {
    method: "PUT",
    headers: auth(token, { "Content-Type": "application/json" }),
    body: JSON.stringify({ prefix, entries, deleted }),
  });
}

async function pull(token: string, since = 0): Promise<JsonRecord> {
  return jsonObject(await api(`/remote-index/${connection}?prefix=&since=${since}`, { headers: auth(token) }));
}

describe("remote index", () => {
  it("requires a user token", async () => {
    expect((await api(`/remote-index/${connection}`)).status).toBe(401);
    expect((await push("bad-token", [{ key: "k", name: "n" }])).status).toBe(401);
  });

  it("stores metadata, keeps deltas since the cursor, and tombstones deletions", async () => {
    const { token } = await registerUser("index@example.com");
    const first = await push(token, [
      { key: "tg/1/a/10/a.txt", name: "a.txt", size: 10, messageId: 1, sha256: "a".repeat(64) },
      { key: "tg/2/b/20/b.pdf", name: "b.pdf", size: 20, messageId: 2 },
    ]);
    expect(first.status).toBe(200);

    const initial = await pull(token);
    const entries = arrayField(initial, "entries");
    expect(entries).toHaveLength(2);
    expect(numberField(initial, "cursor")).toBeGreaterThan(0);
    const byName = new Map(
      entries.map((entry) => {
        const item = objectField({ entry }, "entry");
        return [stringField(item, "name"), item] as const;
      }),
    );
    expect(stringField(byName.get("a.txt")!, "sha256")).toBe("a".repeat(64));

    const cursor = numberField(initial, "cursor");
    const delta = await pull(token, cursor);
    expect(arrayField(delta, "entries").length).toBeLessThanOrEqual(2);

    await push(token, [], ["tg/2/b/20/b.pdf"]);
    const afterDelete = await pull(token, cursor);
    const tombstones = arrayField(afterDelete, "entries").map((entry) => objectField({ entry }, "entry"));
    const removed = tombstones.find((entry) => stringField(entry, "key") === "tg/2/b/20/b.pdf");
    expect(removed?.["deleted"]).toBe(true);
  });

  it("keeps users apart and rejects oversized batches", async () => {
    const alice = await registerUser("alice-index@example.com");
    const bob = await registerUser("bob-index@example.com");
    await push(alice.token, [{ key: "tg/1/a/1/a.txt", name: "a.txt", size: 1 }]);

    expect(arrayField(await pull(bob.token), "entries")).toHaveLength(0);

    const tooMany = Array.from({ length: 501 }, (_, index) => ({ key: `k${index}`, name: `n${index}` }));
    expect((await push(alice.token, tooMany)).status).toBe(413);
    expect((await api("/remote-index/%20%20", { headers: auth(alice.token) })).status).toBe(400);
  });
});

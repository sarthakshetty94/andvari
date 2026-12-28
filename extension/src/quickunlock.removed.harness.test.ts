// node --test. Quick unlock keeps two halves in the browser: its record in storage.session, and a key in IndexedDB. Wherever a
// server's records are removed, both go, and the loss of either ends quick unlock. The real background.ts, driven through
// testing/bgharness.ts. A case named "control" shows that the PIN opens in the same set-up where nothing was removed.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { settle } from "./testing/bgharness.ts";
import { originKeyFor } from "./serverurl.ts";
import { followMove, lockedWorld } from "./testing/lockedtoldkit.ts";

const PIN = "Tq7#kw2pZ";
/** Andvari is locked, with a PIN set; the server answers the renewal of the session that a PIN needs. */
async function lockedWithAPin(): Promise<any> {
  const made = await lockedWorld({ before: async ({ w }) => assert.equal((await w.popup({ type: "enrollQuickUnlock", pin: PIN })).ok, true, "rig: the PIN is set") });
  const tokens = { accessToken: `at-${made.acct.userId}`, refreshToken: `rt-${made.acct.userId}` };
  made.server.override = (method: string, path: string) => (method === "POST" && path === "/api/v1/auth/refresh" ? new Response(JSON.stringify(tokens), { status: 200, headers: { "content-type": "application/json" } }) : null);
  assert.deepEqual([recordsAtRest(made).length, keysAtRest(made)], [1, [`ns.${originKeyFor(made.server.origin)}.k_nonexp`]], "rig: both halves are at rest");
  return made;
}
const keysAtRest = (made: any): string[] => [...(made.world.idb.get("andvari-qu")?.get("cokey")?.keys() ?? [])];
const recordsAtRest = (made: any): string[] => [...made.world.session.keys()].filter((k: string) => k.endsWith(".quickUnlock"));
const removeData = (made: any): Promise<any> => made.w.popup({ type: "purgeServerData", origin: made.server.origin });

test("\"Remove data for this server\" removes the key of quick unlock too", async () => {
  const made = await lockedWithAPin();
  assert.equal((await removeData(made))?.ok, true);
  await settle();
  assert.deepEqual([recordsAtRest(made), keysAtRest(made)], [[], []]);
});

for (const removed of [true, false]) {
  test(`${removed ? "\"Remove data for this server\", and the browser refuses to remove the record of quick unlock: the PIN opens nothing any more" : "control: nothing is removed: the PIN opens the vault"}`, async () => {
    const made = await lockedWithAPin();
    if (removed) {
      const area = (globalThis as any).chrome.storage.session;
      const { remove } = area;
      area.remove = () => Promise.reject(new Error("storage.session is not available"));
      assert.equal((await removeData(made))?.ok, true);
      area.remove = remove;
      await settle();
    }
    assert.equal(recordsAtRest(made).length, 1, "rig: the record is still there");
    const opened = await made.w.popup({ type: "unlockWithPin", pin: PIN });
    assert.deepEqual([opened?.ok, (await made.w.popup({ type: "status" }))?.unlocked], [!removed, !removed], JSON.stringify(opened));
  });
}

test("the person follows the server's move: nothing of quick unlock stays under the old address", async () => {
  const made = await lockedWithAPin();
  await followMove(made);
  await settle();
  assert.deepEqual([recordsAtRest(made), keysAtRest(made)], [[], []]);
});

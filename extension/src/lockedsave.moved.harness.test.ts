// node --test. A server moves to a new address and the person follows that move, at the very moment a Save pressed while
// locked is being counted or settled. The count goes along whatever the order: a login that is lost is told at the new
// address, and one that landed is not. The real background.ts, driven through testing/bgharness.ts.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { reached, settle } from "./testing/bgharness.ts";
import { originKeyFor } from "./serverurl.ts";
import { captureWhileLocked, putsSince, SHOP, TAB } from "./testing/lockedsavekit.ts";
import {
  assertNothingTold,
  assertToldUntilDismissed,
  atRest,
  closeTab,
  followMove,
  holdCount,
  holdSave,
  lockAgain,
  lockedWorld,
  MOVED,
  NEWS,
  NEWS_PW,
  NEWS_TAB,
  pressedWhileLocked,
  pressKept,
  PW,
  RECORD,
  refuseTabsWrite,
  restart,
  serverMoves,
  toldCount,
  unlock,
} from "./testing/lockedtoldkit.ts";

/** Every write in the worker's own store whose name [picks] accepts, from the [from]th on, waits for [release]. */
function holdWrites(made: any, picks: (key: string) => boolean, from = 1): { hit: () => boolean; release: () => void } {
  let free: () => void = () => {};
  let seen = 0;
  const freed = new Promise<void>((r) => (free = r));
  made.world.idbHold = (db: string, op: string, key: unknown) => (db === "andvari-trusted" && op === "put" && picks(String(key)) && ++seen >= from ? freed : null);
  return {
    hit: () => seen >= from,
    release: () => {
      made.world.idbHold = null;
      free();
    },
  };
}
/** The person follows the server's move; what comes of it is awaited by [done]. */
async function startToFollow(made: any): Promise<{ done: () => Promise<void> }> {
  serverMoves(made);
  await made.w.popup({ type: "chooseServer", choice: "own", origin: made.server.origin });
  const following = made.w.popup({ type: "followServerChange", hash: made.chain.newest.hash });
  return {
    done: async () => {
      const followed = await following;
      assert.equal(followed?.ok, true, `rig: the move is followed: ${JSON.stringify(followed)}`);
      await settle(80);
    },
  };
}
const pinAtNewAddress = `ns.${originKeyFor(MOVED)}.cardPin`;

for (const earlier of [false, true]) {
  test(`Save pressed while the records of a followed move are being written${earlier ? ", and another login was lost before it" : ""}; its login is lost: told at the new address`, async () => {
    const made = await lockedWorld();
    if (earlier) {
      await pressedWhileLocked(made, NEWS_PW, NEWS_TAB, NEWS);
      closeTab(made.world, NEWS_TAB);
    }
    const offer = await captureWhileLocked(made.w, SHOP, "sam", PW);
    await settle(40);
    const hold = holdWrites(made, (key) => key === pinAtNewAddress);
    const move = await startToFollow(made);
    await reached(hold.hit, "rig: the move is being written");
    await pressKept(made, offer);
    hold.release();
    await move.done();
    closeTab(made.world, TAB);
    await settle(40);
    await unlock(made);
    await assertToldUntilDismissed(made, earlier ? 2 : 1, "every press was counted");
  });
}

test("control: Save pressed while the records of a followed move are being written, and its login lands at the new address: nothing is told", async () => {
  const made = await lockedWorld();
  const offer = await captureWhileLocked(made.w, SHOP, "sam", PW);
  const hold = holdWrites(made, (key) => key === pinAtNewAddress);
  const move = await startToFollow(made);
  await reached(hold.hit, "rig: the move is being written");
  await pressKept(made, offer);
  hold.release();
  await move.done();
  const n = made.server.pushes.length;
  await unlock(made);
  assert.equal(putsSince(made.server, n).length, 1, "rig: it landed");
  await assertNothingTold(made, "it landed");
});

test("the count of a press is slow to be written, the person follows the server's move meanwhile, and the login is lost: told at the new address", async () => {
  const made = await lockedWorld();
  const offer = await captureWhileLocked(made.w, SHOP, "sam", PW);
  const count = holdCount(made);
  const pressing = pressKept(made, offer);
  await reached(count.hit, "rig: the count is being written");
  const move = await startToFollow(made);
  await settle(200);
  count.release();
  await pressing;
  await move.done();
  closeTab(made.world, TAB);
  await settle(40);
  await unlock(made);
  await assertToldUntilDismissed(made, 1, "it was pressed, and it is lost");
});

test("a login lands and the browser refuses to write that its tab is done with it; the person follows the server's move, then the browser takes that write: nothing is told at the new address", async () => {
  const made = await lockedWorld();
  await pressedWhileLocked(made);
  const writes = refuseTabsWrite();
  const n = made.server.pushes.length;
  await unlock(made);
  assert.equal(putsSince(made.server, n).length, 1, "rig: it landed");
  assert.deepEqual(atRest(made), { [made.acct.userId]: 1 }, "rig: its count waits for that write");
  await followMove(made);
  writes.release();
  await captureWhileLocked(made.w, NEWS, "kim", NEWS_PW, { mustOffer: false }); // the next write of the tabs
  await settle(80);
  await unlock(made);
  await assertNothingTold(made, "it landed");
});

// The login held is sealed for the address it was held at, so that stop takes it too.
test("control: the browser stops andvari once the new address of a followed move is stored, before andvari uses it: the login that was still held is lost with the one lost before it, and both are told at the new address", async () => {
  const made = await lockedWorld();
  await pressedWhileLocked(made);
  await pressedWhileLocked(made, NEWS_PW, NEWS_TAB, NEWS);
  closeTab(made.world, NEWS_TAB);
  await settle(40);
  const third = holdWrites(made, (key) => key === "serverUrl", 3); // the choice of the old address, the new one, and that once more
  await startToFollow(made);
  await reached(third.hit, "rig: the new address is stored, and andvari doesn't use it yet");
  made.world.idbHold = null;
  await restart(made);
  const n = made.server.pushes.length;
  await unlock(made);
  assert.deepEqual([putsSince(made.server, n).length, await toldCount(made)], [0, 2]);
});

/** The person follows the server's move, and the browser refuses to write the counts at the new address: they stay at the old one. */
async function followWithRefusedCounts(made: any): Promise<void> {
  const [before, after] = [made.server.origin, MOVED].map((origin) => `ns.${originKeyFor(origin)}.${RECORD}${made.acct.userId}`);
  let refused = false;
  made.world.idbFault = (db: string, op: string, key: unknown) => db === "andvari-trusted" && op === "put" && String(key) === after && (refused = true);
  await followMove(made);
  await reached(() => refused, "rig: that write is refused");
  await settle(40);
  made.world.idbFault = null;
  assert.deepEqual([before, after].map((name) => made.world.trusted().has(name)), [true, false], "rig: the count stays at the old address");
}

test("the browser refuses to write the counts at the new address of a followed move: a lost login is told there all the same", async () => {
  const made = await lockedWorld();
  await pressedWhileLocked(made);
  closeTab(made.world, TAB);
  await settle(40);
  await followWithRefusedCounts(made);
  await unlock(made);
  assert.equal(await toldCount(made), 1);
});

test("the browser refuses to write the counts at the new address of a followed move, and the login held lands there: nothing is told", async () => {
  const made = await lockedWorld();
  await pressedWhileLocked(made);
  await followWithRefusedCounts(made);
  const n = made.server.pushes.length;
  await unlock(made);
  assert.equal(putsSince(made.server, n).length, 1, "rig: it landed");
  assert.equal(await toldCount(made), 0, "it landed");
  await lockAgain(made);
  await unlock(made);
  assert.equal(await toldCount(made), 0, "nor at the next unlock");
});

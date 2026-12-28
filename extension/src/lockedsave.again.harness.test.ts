// node --test. The site sends a login again while an earlier save of it has no answer yet, and Save is pressed on it
// again while andvari is locked. That press counts by itself: another device may have deleted the login since it was
// saved, so what becomes of the earlier save doesn't answer it. After the unlock the login is saved, or the page is
// asked, or the popup says that it was lost. The same goes where the open vault was read before the earlier save
// landed, where the site sends the login once the next unlock has read the vault, with or without an earlier save of
// it, and where Save is pressed with the vault open on a login that another device has deleted since the last read.
// The real background.ts, driven through testing/bgharness.ts. A case named "control" shows what has to stay as it is.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { SAVE_NEEDS_UNLOCK_FIRST, saveErrorCopy } from "./errors.ts";
import { passTime, reached, settle } from "./testing/bgharness.ts";
import { pressOf } from "./testing/lockedsaveseam.ts";
import { changedElsewhere, offerOnPage, offersSince, putsSince, SHOP, TAB } from "./testing/lockedsavekit.ts";
import { atRest, chooseServer, closeTab, copyOfTheServer, held, holdCount, holdVaultAnswer, keepsItems, lockedWorld, MIN, NEWS, NEWS_PW, NEWS_TAB, noKeyStore, OTHER, pressedWhileLocked, pressKept, PW, RECORD, refuseTabsWrite, restart, toldCount, unlock } from "./testing/lockedtoldkit.ts";

const OLD_PW = "Alice-old-shop-pw-1";
const shopItem = (password: string): any => ({ type: "login", name: "Shop", login: { username: "sam", password, uris: [`${SHOP}/`] } });
const live = (made: any): any[] => made.acct.items.filter((i: any) => i.vaultId === made.acct.personalVaultId && !i.deleted);

/** The next save reaches the server at once, or, where it's [slow], only with `land`. What comes back waits: for
 *  `answer`, which hands over its answer, or for `lose`, which loses it. With [displacedId], the server says that the
 *  save replaced a version of that item which another device had made. */
function hold(made: any, displacedId?: string, slow = false): { came: boolean; land: () => Promise<void>; answer: () => Promise<void>; lose: () => Promise<void> } {
  const handle = made.server.handle;
  let free: (lost: boolean) => void = () => {};
  const freed = new Promise<boolean>((r) => (free = r));
  let there: () => void = () => {};
  const lands = slow ? new Promise<void>((r) => (there = r)) : Promise.resolve();
  const end = async (lost: boolean): Promise<void> => (free(lost), await settle(200));
  const save = { came: false, land: async (): Promise<void> => (there(), await settle(80)), answer: () => end(false), lose: () => end(true) };
  made.server.handle = async (method: string, path: string, ...rest: unknown[]) => {
    if (save.came || method !== "POST" || !path.endsWith("/sync/push")) return handle(method, path, ...rest);
    save.came = true;
    await lands;
    const row = made.acct.items.find((i: any) => i.itemId === displacedId);
    const displaced = row && { ...row };
    let r = await handle(method, path, ...rest);
    if (displaced) {
      const body = await r.json();
      Object.assign(made.acct.items.find((i: any) => i.itemId === displacedId), { conflict: true });
      r = new Response(JSON.stringify({ ...body, results: body.results.map((x: any) => ({ ...x, status: "conflict", serverItem: displaced })) }), { status: 200, headers: { "content-type": "application/json" } });
    }
    if (await freed) throw new TypeError("Failed to fetch");
    return r;
  };
  return save;
}
async function idleLock(made: any): Promise<void> {
  await made.w.alarm("autolock");
  await settle(80);
  assert.equal((await made.w.popup({ type: "status" }))?.unlocked, false, "rig: locked by itself");
}
/** Another device deletes the one login that the vault holds. */
function deletedElsewhere(made: any): void {
  assert.equal(live(made).length, 1, "rig: the vault holds it");
  Object.assign(live(made)[0], { deleted: true, rev: ++made.acct.rev });
}
/** The site sends the login (again): the offer its banner is drawn with. */
async function caughtAgain(made: any): Promise<any> {
  const caught = await made.w.page({ type: "capturedCredential", username: "sam", password: PW }, TAB, SHOP);
  assert.ok(caught?.pending, "rig: caught, and the page is asked");
  return caught.pending;
}

/** A Save pressed while locked, which the unlock sends as a new login; andvari locks by itself before the answer. */
async function newLoginOut(slow = false): Promise<{ made: any; save: ReturnType<typeof hold> }> {
  const made = await lockedWorld();
  keepsItems(made.server, made.acct);
  await pressedWhileLocked(made);
  const save = hold(made, undefined, slow);
  await unlock(made);
  await reached(() => save.came, "rig: on its way");
  await idleLock(made);
  return { made, save };
}
/** The vault holds the login with an older password, so once open it asks for the Update, which is pressed on the page. Another
 *  device has changed the login in between, and andvari locks by itself before the answer says so. The browser has no key store:
 *  while locked, andvari can't know that its vault has a login for that site and user name, so it asks on the page each time. */
async function updateOut(): Promise<{ made: any; save: ReturnType<typeof hold> }> {
  let id = "";
  const made = await lockedWorld({
    setup: (ctx: any) => {
      noKeyStore(ctx);
      id = ctx.acct.addItem(ctx.acct.personalVaultId, shopItem(OLD_PW));
    },
  });
  keepsItems(made.server, made.acct);
  await pressedWhileLocked(made);
  await unlock(made);
  const offer = await offerOnPage(made.w, SHOP);
  assert.ok(offer?.updatesItemId, "rig: asked as an update");
  changedElsewhere(made.acct, id, shopItem("Newest-shop-pw-9"));
  const save = hold(made, id);
  void made.w.page(pressOf(offer), TAB, SHOP);
  await settle(120);
  await reached(() => save.came, "rig: on its way");
  await idleLock(made);
  return { made, save };
}
const roads = [
  ["a new login's save", () => newLoginOut()],
  ["the update of a login that another device changed before that press", updateOut],
] as const;

/** An unlock that has read the vault, and opens it only with `open`. */
async function unlockReading(made: any): Promise<{ open: () => Promise<void> }> {
  const read = holdVaultAnswer(made);
  const opening = made.w.popup({ type: "unlock", email: made.acct.email, password: made.acct.password });
  for (let i = 0; i < 200 && !read.asked; i++) await settle(20);
  assert.equal(read.asked, true, "rig: the vault is being read");
  await settle(40);
  return {
    open: async () => {
      read.release();
      assert.equal((await opening)?.ok, true, "rig: open");
      await settle(200);
    },
  };
}

/** The login now: in how many items, in how many tabs by the popup's count, told as lost how often, and its presses counted at rest. */
const whereItIs = async (made: any): Promise<Record<string, unknown>> => ({ saved: live(made).length, asked: await held(made), told: await toldCount(made), atRest: Object.values(atRest(made)).reduce((a, b) => a + b, 0) });
const SAVED = { saved: 1, asked: 0, told: 0, atRest: 0 };
const WAITS = { saved: 0, asked: 1, told: 0, atRest: 1 };

for (const [what, out] of roads) {
  test(`${what} has no answer yet when andvari locks, another device deletes the login, the site sends it again, and Save is pressed on it; then the answer comes: the unlock saves the login`, async () => {
    const { made, save } = await out();
    deletedElsewhere(made);
    await pressKept(made, await caughtAgain(made));
    await save.answer();
    await unlock(made);
    assert.deepEqual(await whereItIs(made), SAVED);
  });
  test(`${what} has no answer yet when andvari locks, another device deletes the login, and the site sends it again; the answer comes first, and only then is Save pressed on it: the press is kept, and the unlock saves the login`, async () => {
    const { made, save } = await out();
    deletedElsewhere(made);
    const offer = await caughtAgain(made);
    await save.answer();
    assert.equal((await made.w.page(pressOf(offer), TAB, SHOP))?.code, "locked", "the press is kept for the unlock");
    await unlock(made);
    assert.deepEqual(await whereItIs(made), SAVED);
  });
}

test("a new login's save has no answer yet when andvari locks, another device deletes the login, the site sends it again, and Save is pressed on it; the answer comes only after the unlock: the page is asked about the login, and its Save saves it", async () => {
  const { made, save } = await newLoginOut();
  deletedElsewhere(made);
  await pressKept(made, await caughtAgain(made));
  await unlock(made);
  await save.answer();
  assert.deepEqual(await whereItIs(made), { saved: 0, asked: 1, told: 0, atRest: 1 });
  assert.equal((await made.w.page(pressOf(await offerOnPage(made.w, SHOP)), TAB, SHOP))?.ok, true);
  assert.deepEqual(await whereItIs(made), SAVED);
});

for (const [when, order] of [
  ["the answer is lost, and the tab is closed", async (made: any, save: ReturnType<typeof hold>) => {
    await pressKept(made, await caughtAgain(made));
    await save.lose();
  }],
  ["the answer was lost before that press, and the tab is closed after it", async (made: any, save: ReturnType<typeof hold>) => {
    const offer = await caughtAgain(made);
    await save.lose();
    await pressKept(made, offer);
  }],
  ["before that press the browser had stopped andvari and the site had sent the login once more, and the tab is closed after it", async (made: any) => {
    await caughtAgain(made);
    await restart(made);
    await pressKept(made, await caughtAgain(made));
  }],
  ["the answer comes, and the tab is closed", async (made: any, save: ReturnType<typeof hold>) => {
    await pressKept(made, await caughtAgain(made));
    await save.answer();
  }],
] as const) {
  test(`a new login's save has no answer yet when andvari locks, another device deletes the login, the site sends it again, and Save is pressed on it; ${when}: after the next unlock the popup says that it was lost`, async () => {
    const { made, save } = await newLoginOut();
    deletedElsewhere(made);
    await order(made, save);
    closeTab(made.world, TAB);
    await settle(40);
    await unlock(made);
    assert.deepEqual(await whereItIs(made), { saved: 0, asked: 0, told: 1, atRest: 1 });
  });
}

test("a new login's save has no answer yet when andvari locks, another device deletes the login, and the site sends it again; the answer comes, and nobody presses Save again: after the unlock the page is asked, and nothing is saved by itself", async () => {
  const { made, save } = await newLoginOut();
  deletedElsewhere(made);
  await caughtAgain(made);
  await save.answer();
  const pushes = made.server.pushes.length;
  await unlock(made);
  assert.deepEqual([putsSince(made.server, pushes).length, await whereItIs(made)], [0, { saved: 0, asked: 1, told: 0, atRest: 0 }]);
});

// ---- nobody deletes it; a press that can't be counted; an unlock that is reading the vault meanwhile ----

for (const [what, out] of roads) {
  for (const [when, order] of [
    ["comes while locked", async (made: any, save: ReturnType<typeof hold>) => {
      await save.answer();
      await unlock(made);
    }],
    ["comes after the unlock", async (made: any, save: ReturnType<typeof hold>) => {
      await unlock(made);
      await save.answer();
    }],
    ["is lost", async (made: any, save: ReturnType<typeof hold>) => {
      await save.lose();
      await unlock(made);
    }],
  ] as const) {
    test(`control: ${what} has no answer yet when andvari locks, the site sends the login again, and Save is pressed on it; the answer ${when}, and the vault is read again: the login is in its vault once, and nothing is asked or told`, async () => {
      const { made, save } = await out();
      await pressKept(made, await caughtAgain(made));
      await order(made, save);
      await made.w.alarm("resync");
      await settle(200);
      assert.deepEqual(await whereItIs(made), SAVED);
    });
  }
}

test("control: a new login's save has no answer yet when andvari locks, and the site sends the login again; the answer comes, and nobody presses Save again: the unlock asks nothing and saves nothing", async () => {
  const { made, save } = await newLoginOut();
  await caughtAgain(made);
  await save.answer();
  const pushes = made.server.pushes.length;
  await unlock(made);
  assert.deepEqual([putsSince(made.server, pushes).length, await whereItIs(made)], [0, SAVED]);
});

for (const deleted of [true, false]) {
  test(`a new login's save has no answer yet when andvari locks, ${deleted ? "another device deletes the login, " : ""}the site sends it again, and Save is pressed on it, but the browser doesn't store the mark of that press: the page says that this login isn't kept for the unlock`, async () => {
    const { made, save } = await newLoginOut();
    if (deleted) deletedElsewhere(made);
    const offer = await caughtAgain(made);
    made.world.idbFault = (db: string, op: string, key: unknown) => db === "andvari-trusted" && op === "put" && String(key).includes(RECORD);
    const said = await made.w.page(pressOf(offer), TAB, SHOP);
    made.world.idbFault = null;
    assert.equal(saveErrorCopy(said?.code), SAVE_NEEDS_UNLOCK_FIRST, JSON.stringify(said));
    await save.answer();
    await unlock(made);
    assert.deepEqual(await whereItIs(made), { saved: deleted ? 0 : 1, asked: 0, told: 0, atRest: 0 });
  });
}

test("a new login's save has no answer yet when andvari locks, another device deletes the login, the site sends it again, Save is pressed on it, and the next unlock reads the vault; then the answer comes, before that vault is open: the unlock saves the login", async () => {
  const { made, save } = await newLoginOut();
  deletedElsewhere(made);
  await pressKept(made, await caughtAgain(made));
  const next = await unlockReading(made);
  await save.answer();
  await next.open();
  assert.deepEqual(await whereItIs(made), SAVED);
});

test("the first save lands once the next unlock has read the vault, another device deletes the login, the site sends it again, and Save is pressed on it; then the answer comes, before that vault is open: the unlock saves the login", async () => {
  const { made, save } = await newLoginOut(true);
  const next = await unlockReading(made);
  await save.land();
  deletedElsewhere(made);
  await pressKept(made, await caughtAgain(made));
  await save.answer();
  await next.open();
  assert.deepEqual(await whereItIs(made), SAVED);
});

test("control: the site sends the login again, Save is pressed on it, and the next unlock reads the vault; then the first save lands and its answer comes, before that vault is open: the login is in it once, and nothing is asked or told", async () => {
  const { made, save } = await newLoginOut(true);
  await pressKept(made, await caughtAgain(made));
  const next = await unlockReading(made);
  await save.land();
  await save.answer();
  await next.open();
  assert.deepEqual(await whereItIs(made), SAVED);
});

// ---- the vault that opens was read before the first save landed ----

/** The next unlock has opened the vault. Then the first save lands, and another device deletes the login. */
async function landedAfterTheRead(): Promise<{ made: any; save: ReturnType<typeof hold> }> {
  const { made, save } = await newLoginOut(true);
  await unlock(made);
  await save.land();
  deletedElsewhere(made);
  return { made, save };
}

for (const pressed of [true, false]) {
  test(`with the vault open, the first save lands, another device deletes the login, and the site sends it again${pressed ? ", and Save is pressed on it" : ""}; then the first save's answer comes: the page is still asked, and its Save saves the login`, async () => {
    const { made, save } = await landedAfterTheRead();
    const offer = await caughtAgain(made);
    if (pressed) await made.w.page(pressOf(offer), TAB, SHOP);
    await save.answer();
    assert.deepEqual(await whereItIs(made), { saved: 0, asked: 1, told: 0, atRest: 0 });
    assert.equal((await made.w.page(pressOf(await offerOnPage(made.w, SHOP)), TAB, SHOP))?.ok, true);
    assert.deepEqual(await whereItIs(made), SAVED);
  });
}

for (const old of [true, false]) {
  test(`the site sends the login again while locked, before the next unlock reads the vault${old ? ", too late for the first press to save it by itself" : ""}; with that vault open the first save lands, another device deletes the login, and Save is pressed on the login; then the first save's answer comes: the page is still asked, and its Save saves it`, async () => {
    const { made, save } = await newLoginOut(true);
    const offer = await caughtAgain(made);
    if (old) passTime(11 * MIN);
    const from = made.world.tabMessages.length;
    await unlock(made);
    await save.land();
    deletedElsewhere(made);
    await made.w.page(pressOf(offersSince(made.world, from).at(-1) ?? offer), TAB, SHOP);
    await save.answer();
    assert.equal((await whereItIs(made))["asked"], 1);
    assert.equal((await made.w.page(pressOf(await offerOnPage(made.w, SHOP)), TAB, SHOP))?.ok, true);
    assert.deepEqual(await whereItIs(made), SAVED);
  });
}

test("a Save made on the page is on its way when andvari locks, and another device adds that login with an older password; the next unlock reads the vault, the save lands, the login that it made is deleted, and the site sends it again and Save is pressed on it, still locked; the vault opens and asks for the Update, and then the save's answer comes: the page is still asked", async () => {
  const made = await lockedWorld();
  keepsItems(made.server, made.acct);
  await unlock(made);
  const first = await caughtAgain(made);
  const save = hold(made, undefined, true);
  void made.w.page(pressOf(first), TAB, SHOP);
  await settle(120);
  await reached(() => save.came, "rig: on its way");
  await idleLock(made);
  const older = made.acct.addItem(made.acct.personalVaultId, shopItem(OLD_PW));
  const next = await unlockReading(made);
  await save.land();
  const [landed] = live(made).filter((i: any) => i.itemId !== older);
  assert.ok(landed, "rig: it landed");
  Object.assign(landed, { deleted: true, rev: ++made.acct.rev });
  const from = made.world.tabMessages.length;
  await pressKept(made, await caughtAgain(made));
  await next.open();
  assert.equal(offersSince(made.world, from).at(-1)?.updatesItemId, older, "rig: the open vault asks for the Update");
  await save.answer();
  const { asked, atRest: counted } = await whereItIs(made);
  assert.deepEqual([asked, counted], [1, 1]);
});

test("the site sends the login again before the next unlock reads the vault; the first save lands, another device deletes the login, and Save is pressed; the first save's answer comes and the vault opens while the press is being counted: the login is saved", async () => {
  const { made, save } = await newLoginOut(true);
  const offer = await caughtAgain(made);
  const next = await unlockReading(made);
  await save.land();
  deletedElsewhere(made);
  const count = holdCount(made);
  const pressed = made.w.page(pressOf(offer), TAB, SHOP);
  await settle(60);
  await save.answer();
  await next.open();
  count.release();
  await pressed;
  await settle(200);
  assert.deepEqual(await whereItIs(made), SAVED);
});

test("the next unlock has read the vault, the first save lands, another device deletes the login, and the clock is set back; the site sends the login again and Save is pressed on it, still locked; then the first save's answer comes, before the vault is open: the unlock saves the login", async () => {
  const { made, save } = await newLoginOut(true);
  const next = await unlockReading(made);
  await save.land();
  deletedElsewhere(made);
  passTime(-5 * MIN);
  try {
    await pressKept(made, await caughtAgain(made));
    await save.answer();
    await next.open();
    assert.deepEqual(await whereItIs(made), SAVED);
  } finally {
    passTime(5 * MIN);
  }
});

test("control: with the vault open, the first save lands, and the site sends the login again; nobody deletes it, and the first save's answer comes: once the vault is read again, the login is in it once, and the popup counts it neither as unsaved nor as lost", async () => {
  const { made, save } = await newLoginOut(true);
  await unlock(made);
  await save.land();
  await caughtAgain(made);
  await save.answer();
  await made.w.alarm("resync");
  await settle(200);
  assert.deepEqual(await whereItIs(made), SAVED);
});

// ---- at another address, and two presses in a row ----

test("the site sends the login again while locked, Save is pressed on it, and a copy of the server at another address is chosen; then the first save's answer comes: the unlock there asks about the login, and saves nothing by itself", async () => {
  const { made, save } = await newLoginOut();
  await pressKept(made, await caughtAgain(made));
  const { server, there } = copyOfTheServer(made);
  keepsItems(server, there);
  await chooseServer(made, OTHER);
  await save.answer();
  await unlock(made);
  assert.deepEqual([there.items.length, await held(made)], [0, 1]);
});

for (const [what, out] of [["", async () => ({ made: await lockedWorld() })], [", while an earlier save of that login has no answer yet", () => newLoginOut()]] as const) {
  test(`${what === "" ? "" : "control: "}Save is pressed twice in a row${what}, and the site sends the login again while the press is being counted: each press is told that the unlock finishes it, and after the unlock the login is in its vault once`, async () => {
    const { made, save } = (await out()) as { made: any; save?: ReturnType<typeof hold> };
    if (save === undefined) keepsItems(made.server, made.acct);
    const offer = await caughtAgain(made);
    const count = holdCount(made);
    const presses = [1, 2].map(() => made.w.page(pressOf(offer), TAB, SHOP));
    await settle(60);
    await caughtAgain(made);
    count.release();
    assert.deepEqual((await Promise.all(presses)).map((r: any) => r?.code), ["locked", "locked"]);
    await save?.answer();
    await unlock(made);
    assert.deepEqual(await whereItIs(made), SAVED);
  });
}

for (const stopped of [false, true]) {
  test(`the site sends the login again while locked, Save is pressed on it, and the first save's answer comes; ${stopped ? "the browser stops andvari and starts it again; " : ""}then a copy of the server at another address is chosen: the unlock there asks about the login, and saves nothing by itself`, async () => {
    const { made, save } = await newLoginOut();
    await pressKept(made, await caughtAgain(made));
    await save.answer();
    if (stopped) await restart(made);
    const { server, there } = copyOfTheServer(made);
    keepsItems(server, there);
    await chooseServer(made, OTHER);
    await unlock(made);
    assert.deepEqual([there.items.length, await held(made)], [0, 1]);
  });
}

// ---- the vault was read before the login is sent again, or before its Save is pressed again ----

/** The first save has landed, and its answer is still out. The next unlock has read the vault, which holds the login; then another
 *  device deletes it, and the site sends it again: the offer of its banner, still locked. */
async function sentAfterTheRead(first: (made: any) => Promise<void> = async () => {}): Promise<{ made: any; save: ReturnType<typeof hold>; next: Awaited<ReturnType<typeof unlockReading>>; offer: any }> {
  const { made, save } = await newLoginOut();
  await first(made);
  const next = await unlockReading(made);
  deletedElsewhere(made);
  return { made, save, next, offer: await caughtAgain(made) };
}

for (const [when, end] of [
  ["comes, and the vault opens", async (save: any, next: any) => (await save.answer(), await next.open())],
  ["is lost, and the vault opens", async (save: any, next: any) => (await save.lose(), await next.open())],
] as const) {
  test(`the next unlock has read the vault, with the login in it; another device deletes it, the site sends it again, and Save is pressed on it, still locked; the first save's answer ${when}: the unlock saves the login`, async () => {
    const { made, save, next, offer } = await sentAfterTheRead();
    await pressKept(made, offer);
    await end(save, next);
    await settle(200);
    assert.deepEqual(await whereItIs(made), SAVED);
  });
}

test("the next unlock has read the vault, with the login in it; another device deletes it, and the site sends it again, still locked; the first save's answer comes, and nobody presses Save again: the page is asked, and nothing is saved by itself", async () => {
  const { made, save, next } = await sentAfterTheRead();
  await save.answer();
  await next.open();
  await settle(200);
  const { saved, asked } = await whereItIs(made);
  assert.deepEqual([saved, asked], [0, 1]);
});

test("the vault held the login all along, which andvari can't know while locked, since the browser has no key store; the next unlock has read the vault, another device deletes the login, the site sends it, and Save is pressed on it, still locked: the unlock saves the login", async () => {
  const made = await lockedWorld({
    setup: (ctx: any) => {
      noKeyStore(ctx);
      ctx.acct.addItem(ctx.acct.personalVaultId, shopItem(PW));
    },
  });
  keepsItems(made.server, made.acct);
  const next = await unlockReading(made);
  deletedElsewhere(made);
  await pressKept(made, await caughtAgain(made));
  await next.open();
  await settle(200);
  assert.deepEqual(await whereItIs(made), SAVED);
});

test("the next unlock has read the vault, with the login in it; another device deletes it, the site sends it again, and Save is pressed on it, still locked; the vault opens, and only then the first save's answer comes: the page is asked, as for any login that waited for an earlier save of its tab, and the press still counts", async () => {
  const { made, save, next, offer } = await sentAfterTheRead();
  await pressKept(made, offer);
  await next.open();
  await save.answer();
  await settle(200);
  assert.deepEqual(await whereItIs(made), WAITS);
});

const send = (made: any): Promise<any> => made.w.page({ type: "capturedCredential", username: "sam", password: PW }, TAB, SHOP);
/** As sentAfterTheRead, with Save pressed or not, and the first save's answer comes. The vault opens, but the server
 *  lets nobody read it again until `readable` is called: the page is asked. */
async function notReadOnceMore(pressed: boolean): Promise<{ made: any; readable: () => void; waits: Record<string, unknown> }> {
  const { made, save, next, offer } = await sentAfterTheRead();
  if (pressed) await pressKept(made, offer);
  await save.answer();
  made.server.override = (method: string, path: string) => (method === "GET" && path.includes("/sync") ? new Response("{}", { status: 503 }) : null);
  await next.open();
  for (let i = 0; i < 200 && (await offerOnPage(made.w, SHOP)) === null; i++) await settle(20);
  const waits = { ...WAITS, atRest: pressed ? 1 : 0 };
  assert.deepEqual(await whereItIs(made), waits, "the page is asked");
  return { made, readable: () => void (made.server.override = null), waits };
}

/** Save is pressed on the banner that stands: its answer. */
const pressStanding = async (made: any): Promise<any> => made.w.page(pressOf(await offerOnPage(made.w, SHOP)), TAB, SHOP);

for (const pressed of [true, false]) for (const stopped of [false, true]) {
  test(`the next unlock has read the vault, with the login in it; another device deletes it, and the site sends it again${pressed ? " and Save is pressed on it" : ""}, still locked; the vault opens and can't be read once more${stopped ? ", and the browser stops andvari and starts it again" : ""}: until it can, the login isn't taken for saved, neither when the site sends it again nor when Save is pressed; then Save saves it`, async () => {
    const { made, readable, waits } = await notReadOnceMore(pressed);
    if (stopped) await restart(made);
    if (stopped) assert.equal((await made.w.popup({ type: "status" }))?.unlocked, true, "rig: the vault is still open");
    await send(made);
    await settle(80);
    assert.deepEqual(await whereItIs(made), waits, "the site sent it again");
    const first = await pressStanding(made);
    assert.deepEqual([first?.ok, first?.code], [false, "failed"], "Save, with no read");
    assert.deepEqual(await whereItIs(made), waits, "after that Save");
    readable();
    assert.equal((await pressStanding(made))?.ok, true);
    assert.deepEqual(await whereItIs(made), SAVED);
  });
}

test("the vault opens and can't be read once more, so the page is asked about a login; another site's login is saved: the popup still counts the first one among those that a lock deletes", async () => {
  const { made } = await notReadOnceMore(false);
  const other = (await made.w.page({ type: "capturedCredential", username: "sam", password: NEWS_PW }, NEWS_TAB, NEWS))?.pending;
  assert.equal((await made.w.page(pressOf(other), NEWS_TAB, NEWS))?.ok, true, "rig: the other login is saved");
  assert.equal(await held(made), 1);
});

test("Save was pressed on the logins of two sites, and the vault opens and has to be read once more for one of them: the other is saved without waiting for that read", async () => {
  const { made, save, next, offer } = await sentAfterTheRead((m) => pressedWhileLocked(m, NEWS_PW, NEWS_TAB, NEWS));
  await pressKept(made, offer);
  await save.answer();
  const slow = holdVaultAnswer(made);
  await next.open();
  for (let i = 0; i < 100 && live(made).length === 0; i++) await settle(20);
  assert.deepEqual([slow.asked, live(made).length], [true, 1]);
  slow.release();
  for (let i = 0; i < 100 && live(made).length === 1; i++) await settle(20);
  assert.equal(live(made).length, 2);
});

test("the site sends the login again while locked, the first save's answer comes, the site sends the login once more, and Save is pressed on it, still locked; then a copy of the server at another address is chosen: the unlock there asks about the login, and saves nothing by itself", async () => {
  const { made, save } = await newLoginOut();
  await caughtAgain(made);
  await save.answer();
  await pressKept(made, await caughtAgain(made));
  const { server, there } = copyOfTheServer(made);
  keepsItems(server, there);
  await chooseServer(made, OTHER);
  await unlock(made);
  assert.deepEqual([there.items.length, await held(made)], [0, 1]);
});

/** From here on, until andvari is started again, what the open vault holds is never stored. */
function itemsNotStored(): void {
  const area = (globalThis as any).chrome.storage.session;
  const set = area.set;
  area.set = (items: Record<string, unknown>) => (Object.keys(items).includes("session") ? new Promise<void>(() => {}) : set.call(area, items));
}

for (const pressed of [true, false]) {
  test(`the vault opens and can't be read once more, so the page is asked about a login that another device deleted${pressed ? ", whose Save was pressed" : ""}; a later read finds it gone, and the browser stops andvari before that is stored, and starts it again: Save on the banner saves the login`, async () => {
    const { made, readable, waits } = await notReadOnceMore(pressed);
    readable();
    itemsNotStored();
    await made.w.alarm("resync");
    await settle(200);
    await restart(made);
    assert.equal((await made.w.popup({ type: "status" }))?.unlocked, true, "rig: the vault is still open");
    assert.deepEqual(await whereItIs(made), waits, "the page is asked, by the worker started since too");
    assert.equal((await pressStanding(made))?.ok, true);
    assert.deepEqual(await whereItIs(made), SAVED);
  });

  for (const [what, username, origin] of [["with no user name", "", SHOP], ["from another host of that site", "sam", "https://forum.example.com"]] as const) {
    test(`the vault opens and can't be read once more, so the page is asked about a login that another device deleted${pressed ? ", whose Save was pressed" : ""}; the site sends the same password ${what}: the page is still asked, and Save on its banner saves the login`, async () => {
      const { made, readable, waits } = await notReadOnceMore(pressed);
      await made.w.page({ type: "capturedCredential", username, password: PW }, TAB, origin);
      await settle(80);
      assert.deepEqual(await whereItIs(made), waits);
      readable();
      assert.equal((await pressStanding(made))?.ok, true);
      assert.deepEqual(await whereItIs(made), SAVED);
    });
  }
}

for (const stopped of [false, true]) {
  test(`the vault is open and the page is asked about a login; another device saves it, a read brings that, and the login is deleted there again${stopped ? "; the browser stops andvari and starts it again" : ""}: Save on the banner saves the login`, async () => {
    const made = await lockedWorld();
    keepsItems(made.server, made.acct);
    await unlock(made);
    await caughtAgain(made);
    made.acct.addItem(made.acct.personalVaultId, shopItem(PW));
    await made.w.alarm("resync");
    await settle(200);
    deletedElsewhere(made);
    if (stopped) await restart(made);
    assert.equal((await pressStanding(made))?.ok, true);
    await settle(80);
    assert.deepEqual(await whereItIs(made), SAVED);
  });
}

for (const stopped of [false, true]) {
  test(`Save was pressed on a login while andvari was locked, and more than ten minutes later the vault at a copy of its server is opened, which asks about it; another device saves the login there, a read brings that, and the login is deleted there again${stopped ? "; the browser stops andvari and starts it again" : ""}: Save on the banner saves the login there`, async () => {
    const made = await lockedWorld();
    const { server, there } = copyOfTheServer(made);
    keepsItems(server, there);
    await pressedWhileLocked(made);
    await chooseServer(made, OTHER);
    passTime(11 * MIN); // the press doesn't save by itself any more
    await unlock(made, there);
    const liveThere = (): any[] => there.items.filter((i: any) => !i.deleted);
    assert.equal(liveThere().length, 0, "rig: nothing is saved by itself");
    there.addItem(there.personalVaultId, shopItem(PW));
    await made.w.alarm("resync");
    await settle(200);
    Object.assign(liveThere()[0], { deleted: true, rev: ++there.rev });
    if (stopped) await restart(made);
    assert.equal((await pressStanding(made))?.ok, true);
    await settle(80);
    assert.deepEqual({ saved: liveThere().length, told: await toldCount(made) }, { saved: 1, told: 0 });
  });
}

test("control: the next unlock has read the vault, with the login in it; nobody deletes it, the site sends it again, Save is pressed on it, still locked, and the first save's answer comes: the login is in its vault once, and nothing is asked or told", async () => {
  const { made, save } = await newLoginOut();
  const next = await unlockReading(made);
  await pressKept(made, await caughtAgain(made));
  await save.answer();
  await next.open();
  await settle(200);
  assert.deepEqual(await whereItIs(made), SAVED);
});

// ---- Save is pressed with the vault open, on a login that the vault held when it was last read ----

/** The page is asked about a login; another device saves it, a read brings that, and then a device deletes it again. */
async function savedAndDeletedElsewhere(): Promise<any> {
  const made = await savedElsewhere();
  deletedElsewhere(made);
  return made;
}
async function savedElsewhere(): Promise<any> {
  const made = await lockedWorld();
  keepsItems(made.server, made.acct);
  await unlock(made);
  await caughtAgain(made);
  made.acct.addItem(made.acct.personalVaultId, shopItem(PW));
  await readAgain(made);
  return made;
}
async function readAgain(made: any): Promise<void> {
  await made.w.alarm("resync");
  await settle(80);
}
/** Every read of the vault is refused, until what this hands back is called. */
function unreadable(made: any): () => void {
  made.server.override = (method: string, path: string) => (method === "GET" && path.includes("/sync") ? new Response("{}", { status: 503 }) : null);
  return () => void (made.server.override = null);
}
const lostNow = async (made: any): Promise<number> => (await made.w.popup({ type: "status", takeLost: true }))?.capturesLost;
/** The browser stops andvari and starts it again; its vault is still open, and can be read again. */
async function startedAgain(made: any): Promise<void> {
  await restart(made);
  made.server.override = null;
  assert.equal((await made.w.popup({ type: "status" }))?.unlocked, true, "rig: the vault is still open");
}

for (const [what, press] of [
  ["the vault can't be read, so the page is told that it failed, and then", async (made: any) => {
    unreadable(made);
    assert.equal((await pressStanding(made))?.ok, false, "rig: it failed");
  }],
  ["while the vault is being read for it", async (made: any) => {
    const read = holdVaultAnswer(made);
    void pressStanding(made).catch(() => {});
    await reached(() => read.asked, "rig: the vault is being read for the press");
  }],
] as const) {
  test(`the vault was read, another device deleted the login since, and Save is pressed; ${what} the browser stops andvari and starts it again, the site sends the login once more, and the vault is read again: the page is still asked about it`, async () => {
    const made = await savedAndDeletedElsewhere();
    await press(made);
    await startedAgain(made);
    await send(made);
    await readAgain(made);
    assert.equal((await offerOnPage(made.w, SHOP))?.username, "sam");
  });
}

test("the vault was read, another device deleted the login since, Save is pressed, and the vault can't be read: the popup counts the login among those that a lock deletes, and once andvari has locked by itself, it says that the login was lost", async () => {
  const made = await savedAndDeletedElsewhere();
  unreadable(made);
  assert.equal((await pressStanding(made))?.ok, false, "rig: it failed");
  const unsaved = await held(made);
  await idleLock(made);
  assert.deepEqual({ unsaved, lost: await lostNow(made) }, { unsaved: 1, lost: 1 });
});

test("the vault was read, another device deleted the login since, Save is pressed in the popup, and andvari locks by itself while the vault is being read for it: the popup says that the login was lost", async () => {
  const made = await savedAndDeletedElsewhere();
  const read = holdVaultAnswer(made);
  const pressing = made.w.popup(pressOf(await offerOnPage(made.w, SHOP)));
  await reached(() => read.asked, "rig: the vault is being read for the press");
  await idleLock(made);
  read.release();
  assert.equal((await pressing)?.ok, false, "rig: it wasn't saved");
  assert.equal(await lostNow(made), 1);
});

test("control: the vault still holds the login when Save is pressed, and andvari locks by itself after that: nothing is said of a loss", async () => {
  const made = await savedElsewhere();
  assert.equal((await pressStanding(made))?.ok, true);
  await idleLock(made);
  assert.deepEqual({ lost: await lostNow(made), items: live(made).length }, { lost: 0, items: 1 });
});

test("the next unlock has read the vault, with the login in it; another device deletes it, and the site sends it and Save is pressed on it, still locked; the vault opens, and Save is pressed again while it is read once more: the page is told what became of the login", async () => {
  const made = await lockedWorld();
  keepsItems(made.server, made.acct);
  made.acct.addItem(made.acct.personalVaultId, shopItem(PW));
  const unlocking = await unlockReading(made);
  deletedElsewhere(made);
  await pressedWhileLocked(made);
  let reads = 0;
  let free: () => void = () => {};
  const freed = new Promise<void>((r) => (free = r));
  made.server.override = (method: string, path: string, body: unknown, headers: unknown, raw: unknown, at: unknown) =>
    method === "GET" && path.startsWith("/api/v1/sync") ? (reads++, freed.then(() => made.server.handle(method, path, body, headers, raw, at))) : null;
  await unlocking.open();
  await reached(() => reads > 0, "rig: the vault is read once more");
  const pressing = pressStanding(made);
  await reached(() => reads > 1, "rig: and once more for the press");
  free();
  made.server.override = null;
  const told = (await pressing)?.ok;
  await settle(200);
  assert.deepEqual([live(made).length, (await offerOnPage(made.w, SHOP))?.username], told === true ? [1, undefined] : [0, "sam"], `told ${told}`);
});

for (const deleted of [true, false]) {
  test(`${deleted ? "" : "control: "}the site sends a new password with no user name, so the page is asked to update the site's one login; another device replaces that login by one with this password, and a read brings that${deleted ? "; then that one is deleted too" : ""}: Save ${deleted ? "saves it" : "writes nothing, since the vault holds it"}`, async () => {
    let old = "";
    const made = await lockedWorld({ setup: ({ acct }: any) => void (old = acct.addItem(acct.personalVaultId, shopItem(OLD_PW))) });
    keepsItems(made.server, made.acct);
    await unlock(made);
    assert.equal((await made.w.page({ type: "capturedCredential", username: "", password: PW }, TAB, SHOP))?.pending?.updatesItemId, old, "rig: asked as an update of it");
    deletedElsewhere(made);
    made.acct.addItem(made.acct.personalVaultId, shopItem(PW));
    await readAgain(made);
    if (deleted) deletedElsewhere(made);
    const from = made.server.pushes.length;
    assert.deepEqual([(await pressStanding(made))?.ok, live(made).length, putsSince(made.server, from).map(({ doc }) => doc?.login?.password)], [true, 1, deleted ? [PW] : []]);
  });
}

test("the vault holds the site's login with an older password, so the page is asked to update it; another device saves the new one as a login of its own, a read brings that, and it is deleted again. Save is pressed, the vault can't be read, and the site sends the login once more: the popup still counts it among those that a lock deletes, and once andvari has locked by itself, it says that the login was lost", async () => {
  const made = await lockedWorld({ setup: ({ acct }: any) => void acct.addItem(acct.personalVaultId, shopItem(OLD_PW)) });
  keepsItems(made.server, made.acct);
  await unlock(made);
  assert.ok((await caughtAgain(made)).updatesItemId, "rig: asked as an update");
  const id = made.acct.addItem(made.acct.personalVaultId, shopItem(PW));
  await readAgain(made);
  Object.assign(made.acct.items.find((i: any) => i.itemId === id), { deleted: true, rev: ++made.acct.rev });
  unreadable(made);
  assert.equal((await pressStanding(made))?.ok, false, "rig: it failed");
  await send(made);
  const unsaved = await held(made);
  await idleLock(made);
  assert.deepEqual({ unsaved, lost: await lostNow(made) }, { unsaved: 1, lost: 1 });
});

for (const pressed of [true, false]) {
  test(`the vault opens and can't be read once more, so the page is asked about a login that another device deleted${pressed ? ", whose Save was pressed" : ""}; a later read finds that, the site sends the login again, and the browser stops andvari before that read is stored; then the site sends it once more: the question still stands, and Save on it saves the login`, async () => {
    const { made, readable, waits } = await notReadOnceMore(pressed);
    readable();
    itemsNotStored();
    await made.w.alarm("resync");
    await settle(200);
    await send(made);
    await settle(80);
    await restart(made);
    assert.equal((await made.w.popup({ type: "status" }))?.unlocked, true, "rig: the vault is still open");
    await send(made);
    await settle(80);
    assert.deepEqual(await whereItIs(made), waits, "after the second time");
    assert.equal((await pressStanding(made))?.ok, true);
    assert.deepEqual(await whereItIs(made), SAVED);
  });
}

// ---- the browser stops andvari and starts it again, with items that are older than the question ----

test("the vault holds a login; another device deletes it, a read finds that, and the site sends the login, so the page is asked about it; the browser stops andvari before that read is stored, and starts it again; then the site sends the login once more: the page is still asked, and Save saves it", async () => {
  const made = await lockedWorld();
  keepsItems(made.server, made.acct);
  made.acct.addItem(made.acct.personalVaultId, shopItem(PW));
  await unlock(made);
  assert.equal((await send(made))?.pending, undefined, "rig: the vault holds it, so the page isn't asked");
  deletedElsewhere(made);
  itemsNotStored();
  await readAgain(made);
  await caughtAgain(made);
  await settle(80);
  await startedAgain(made);
  await send(made);
  await settle(80);
  assert.deepEqual(await whereItIs(made), { saved: 0, asked: 1, told: 0, atRest: 0 }, "after the second time");
  assert.equal((await pressStanding(made))?.ok, true);
  assert.deepEqual(await whereItIs(made), SAVED);
});

test("the vault was read, another device deleted the login since, and Save is pressed; the browser has no room to store that press, and the vault can't be read, so the page is told that it failed; the browser stops andvari and starts it again, and the site sends the login once more: the page is still asked, and Save saves it", async () => {
  const made = await savedAndDeletedElsewhere();
  const store = refuseTabsWrite();
  const readable = unreadable(made);
  assert.equal((await pressStanding(made))?.ok, false, "rig: it failed");
  assert.ok(store.times() > 0, "rig: the press isn't stored");
  await restart(made);
  assert.equal((await made.w.popup({ type: "status" }))?.unlocked, true, "rig: the vault is still open");
  assert.equal((await offerOnPage(made.w, SHOP))?.username, "sam", "rig: the question from before the press stands");
  await send(made);
  await settle(80);
  assert.equal((await offerOnPage(made.w, SHOP))?.username, "sam", "after the second time");
  readable();
  assert.equal((await pressStanding(made))?.ok, true);
  assert.deepEqual(await whereItIs(made), SAVED);
});

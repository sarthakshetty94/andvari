// node --test. Each Save pressed while locked is counted by a mark of its own, so it is settled once, whatever comes twice: a
// Dismiss at another address and the save's own record at home, a followed move and a stop of the worker, Not now and a lost
// answer. None of that may hide another login that was lost. The real background.ts, driven through testing/bgharness.ts.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { passTime, reached, settle } from "./testing/bgharness.ts";
import { originKeyFor } from "./serverurl.ts";
import { pressOf } from "./testing/lockedsaveseam.ts";
import { changedElsewhere, offerOnPage, putsSince, SHOP, TAB } from "./testing/lockedsavekit.ts";
import {
  atRest,
  chooseServer,
  closeTab,
  copyOfTheServer,
  dismissOf,
  held,
  holdCount,
  holdSave,
  keepsItems,
  lockAgain,
  lockedWorld,
  type Lost,
  loseAnswer,
  MIN,
  MOVED,
  NEWS,
  NEWS_PW,
  NEWS_TAB,
  notNowOn,
  opensLate,
  OTHER,
  pressedWhileLocked,
  PW,
  RECORD,
  refuseTabsWrite,
  restart,
  serverMoves,
  told,
  toldCount,
  unlock,
} from "./testing/lockedtoldkit.ts";

const SENT = "sentSave:"; // the record of a save at rest: this, then the account's id and the save's own
const THIRD = "https://third.example";
const THIRD_TAB = 6;
const backHome = (made: any): Promise<void> => chooseServer(made, made.server.origin);
async function typeNewAddress(made: any): Promise<void> {
  serverMoves(made);
  await chooseServer(made, MOVED);
}
/** The person follows the server's move, which its card tells. */
async function follow(made: any): Promise<void> {
  const followed = await made.w.popup({ type: "followServerChange", hash: made.chain.newest.hash });
  assert.equal(followed?.ok, true, `rig: the move is followed: ${JSON.stringify(followed)}`);
}
/** Save pressed on the news site while locked, and its tab closed: that login is lost, and has to be told. */
async function loseTheNewsLogin(made: any): Promise<void> {
  await pressedWhileLocked(made, NEWS_PW, NEWS_TAB, NEWS);
  closeTab(made.world, NEWS_TAB);
  await settle(40);
}
/** The shop's login is told lost, or the news one: how many the open popup tells now, after a pull, and at the next unlock. */
async function assertToldThroughout(made: any, count: number, why: string): Promise<void> {
  const first = await toldCount(made);
  await made.w.alarm("resync");
  await settle(120);
  const pulled = await toldCount(made);
  await lockAgain(made);
  await unlock(made);
  assert.deepEqual([first, pulled, await toldCount(made)], [count, count, count], why);
}

// ---- its own server has it, but the answer never came; the same account is open at a copy of that server meanwhile ----

for (const [what, dismissed, stop, browserToo, another] of [
  ["dismissed there", true, false, false, true],
  ["dismissed there, and the browser stops andvari before the way back", true, true, false, true],
  ["dismissed there, after the browser was closed while that save was on its way", true, false, true, true],
  ["left standing there", false, false, false, true],
  ["left standing there", false, false, false, false],
] as const) {
  test(`the answer to a login's save is lost at its own server, and a copy of that server tells the login as lost, which is ${what}; back at its own server ${another ? "another login is lost: that one is told" : "no login is lost: nothing is told"}`, async () => {
    const made = await lockedWorld();
    const { there } = copyOfTheServer(made);
    keepsItems(made.server, made.acct);
    await pressedWhileLocked(made);
    const save = browserToo ? holdSave(made, true) : loseAnswer(made);
    await unlock(made);
    await reached(() => save.came, "rig: the save is on its way, and lands");
    if (browserToo) await restart(made, true);
    else {
      save.release();
      await settle(200);
      assert.deepEqual([await held(made), await toldCount(made)], [1, 0], "rig: nobody knows yet whether it landed, so nothing is told");
      await lockAgain(made);
    }
    await chooseServer(made, OTHER);
    await unlock(made, there);
    const line = await told(made);
    assert.equal(line?.length, 1, "rig: the copy lacks it, and tells it");
    if (dismissed) await made.w.popup(dismissOf(line!));
    await lockAgain(made);
    if (stop) await restart(made);
    await backHome(made);
    if (another) await loseTheNewsLogin(made);
    await unlock(made);
    await made.w.alarm("resync");
    await settle(120);
    await assertToldThroughout(made, another ? 1 : 0, another ? "the news login was pressed, and no vault holds it" : "the vault holds the only one that was pressed");
  });
}

// ---- one Save, settled twice ----

for (const stop of [true, false]) {
  test(`${stop ? "" : "control: "}a login was lost, another one's save is on its way when the person follows the server's move, and it lands${stop ? "; then the browser stops andvari" : ""}: the lost one is told at the new address`, async () => {
    const made = await lockedWorld();
    keepsItems(made.server, made.acct);
    await pressedWhileLocked(made);
    await loseTheNewsLogin(made);
    const n = made.server.pushes.length;
    const save = holdSave(made, true);
    await unlock(made);
    await reached(() => save.came, "rig: on its way");
    serverMoves(made);
    await made.w.popup({ type: "chooseServer", choice: "own", origin: made.server.origin });
    await follow(made);
    save.release();
    await settle(200);
    assert.equal(putsSince(made.server, n).length, 1, "rig: it landed");
    if (stop) await restart(made);
    await unlock(made);
    await assertToldThroughout(made, 1, "the lost one was pressed, and no vault holds it");
  });

  test(`${stop ? "" : "control: "}a login was lost; andvari locks while another one's save is on its way, the site sends that login again and Not now is pressed on it, and the save's answer is lost${stop ? "; then the browser stops andvari" : ""}: the lost one is told`, async () => {
    const made = await lockedWorld();
    keepsItems(made.server, made.acct);
    await pressedWhileLocked(made);
    await loseTheNewsLogin(made);
    const save = loseAnswer(made);
    await unlock(made);
    await reached(() => save.came, "rig: on its way");
    await lockAgain(made);
    const again = await made.w.page({ type: "capturedCredential", username: "sam", password: PW }, TAB, SHOP);
    assert.ok(again?.pending, "rig: asked again while locked");
    assert.equal((await made.w.page({ type: "resolvePendingSave", action: "dismiss", offerSeq: again.pending.offerSeq }, TAB, SHOP))?.ok, true, "rig: Not now");
    await settle(80);
    save.release();
    await settle(200);
    if (stop) await restart(made);
    await unlock(made);
    await assertToldThroughout(made, 1, "the lost one was pressed, and no vault holds it");
  });
}

// ---- a line drawn before something else is lost ----

/** The next read of what is counted at the login's own server waits for [release], and answers what stood when it began. */
function holdCountRead(made: any): { hit: () => boolean; release: () => void } {
  let free: () => void = () => {};
  let hit = false;
  const freed = new Promise<void>((r) => (free = r));
  const name = `ns.${originKeyFor(made.server.origin)}.${RECORD}${made.acct.userId}`;
  made.world.idbHold = (db: string, op: string, key: unknown) => {
    if (hit || db !== "andvari-trusted" || op !== "get" || String(key) !== name) return null;
    hit = true;
    return freed;
  };
  return {
    hit: () => hit,
    release: () => {
      made.world.idbHold = null;
      free();
    },
  };
}

test("one login is held at the typed address, and another one lands there while the popup reads the counts: the saved one isn't told, and the held one is once it is lost, whatever was dismissed before", async () => {
  const made = await lockedWorld();
  keepsItems(made.server, made.acct);
  await pressedWhileLocked(made, NEWS_PW, NEWS_TAB, NEWS); // too old a press at the unlock: asked again, and held
  passTime(11 * MIN);
  await pressedWhileLocked(made); // the unlock finishes it
  await typeNewAddress(made);
  const save = holdSave(made, true);
  await unlock(made);
  assert.deepEqual([save.came, await held(made)], [true, 2], "rig: one is on its way, and both are held");
  const read = holdCountRead(made);
  const opening = made.w.popup({ type: "status", takeLost: true });
  await reached(read.hit, "rig: the popup's read is out");
  save.release();
  for (let i = 0; i < 400 && (await held(made)) !== 1; i++) await new Promise<void>((r) => setImmediate(r));
  assert.equal(await held(made), 1, "rig: it landed while the read was out");
  read.release();
  const line = ((await opening)?.heldSavesLost ?? null) as Lost | null;
  await settle(80);
  if (line !== null) await made.w.popup(dismissOf(line));
  closeTab(made.world, NEWS_TAB);
  await settle(40);
  assert.deepEqual([line?.length ?? 0, await toldCount(made)], [0, 1], "nothing is said of the saved one, and the lost one is told");
});

test("the line is drawn at the login's own server, and dismissed once a copy of that server is open: a login lost by that switch is told", async () => {
  const made = await lockedWorld();
  const { there } = copyOfTheServer(made);
  made.world.tabs.set(THIRD_TAB, { id: THIRD_TAB, url: `${THIRD}/login`, active: false });
  await pressedWhileLocked(made); // lands in the copy
  await loseTheNewsLogin(made);
  await chooseServer(made, OTHER);
  await unlock(made, there);
  assert.equal(await toldCount(made), 1, "rig: the lost one only");
  await lockAgain(made);
  await backHome(made);
  await pressedWhileLocked(made, "Third-pw-9", THIRD_TAB, THIRD);
  passTime(11 * MIN);
  await unlock(made);
  assert.equal(await held(made), 1, "rig: the third one is held");
  const line = await told(made);
  assert.equal(line?.length, 2, "rig: the lost one, and the one that only the copy holds");
  await chooseServer(made, OTHER); // the switch locks andvari, and takes the third one
  await unlock(made, there);
  assert.equal(await toldCount(made), 2, "rig: the first lost one, and the third");
  await made.w.popup(dismissOf(line!));
  assert.equal(await toldCount(made), 1, "the third one was lost after that line was drawn");
});

// ---- a save on its way while its server moves or is forgotten, and an answer lost at another address ----

test("a login was lost; another one's save is on its way to the typed address when that server moves on and the person follows: the newest address tells the lost one only", async () => {
  const made = await lockedWorld();
  await pressedWhileLocked(made);
  await loseTheNewsLogin(made);
  await typeNewAddress(made);
  const save = holdSave(made, true);
  await unlock(made);
  await reached(() => save.came, "rig: on its way");
  const NEWEST = "https://newest.smith.example";
  made.world.servers.set(NEWEST, made.server);
  made.chain.add({ origin: NEWEST });
  await chooseServer(made, MOVED);
  await follow(made);
  save.release();
  await settle(200);
  await unlock(made);
  assert.equal(await toldCount(made), 1);
});

test("control: 'Forget this server' at a copy of the server while a save is on its way there, which then lands: nothing at rest names the copy's address", async () => {
  const made = await lockedWorld();
  const { server, there } = copyOfTheServer(made);
  await pressedWhileLocked(made);
  await chooseServer(made, OTHER);
  const save = holdSave({ server }, true);
  await unlock(made, there);
  await reached(() => save.came, "rig: on its way to the copy");
  assert.deepEqual(await made.w.popup({ type: "forgetServer" }), { ok: true });
  await settle(80);
  save.release();
  await settle(200);
  const naming = [...(made.world.trusted() as Map<string, unknown>)].filter(([k, v]) => `${k} ${JSON.stringify(v)}`.includes(originKeyFor(OTHER)));
  assert.deepEqual(naming.map(([k]) => k), []);
});

test("control: the answer to a login's save is lost at the typed address, and andvari locks before a pull: nothing is told there, since that vault holds it", async () => {
  const made = await lockedWorld();
  keepsItems(made.server, made.acct);
  await pressedWhileLocked(made);
  await typeNewAddress(made);
  const save = loseAnswer(made);
  await unlock(made);
  await reached(() => save.came, "rig: on its way");
  save.release();
  await settle(200);
  assert.equal(await held(made), 1, "rig: nobody knows yet whether it landed");
  await lockAgain(made);
  await unlock(made);
  await assertToldThroughout(made, 0, "the vault that is open holds it");
});

// ---- the number shown before a lock is about the logins of this address ----

for (const [what, passwords, number] of [
  ["under an older password and under this one, so the number leaves it out", ["Alice-old-shop-pw-1", PW], 1],
  ["under an older password only, so the number counts it", ["Alice-old-shop-pw-1"], 2],
] as const) for (const [type, does] of [["lock", "locks andvari"], ["signOut", "signs out"]] as const) {
  test(`control: Save was pressed on a login, a copy of its server is open, and the site sends that login again; then the person ${does} after the popup showed how many logins that deletes. The copy holds it ${what}: its own server tells it`, async () => {
    const made = await lockedWorld();
    await pressedWhileLocked(made);
    const { there } = copyOfTheServer(made);
    for (const password of passwords) there.addItem(there.personalVaultId, { type: "login", name: "Shop", login: { username: "sam", password, uris: [`${SHOP}/`] } });
    await chooseServer(made, OTHER);
    passTime(11 * MIN);
    await unlock(made, there);
    assert.ok((await made.w.page({ type: "capturedCredential", username: "sam", password: NEWS_PW }, NEWS_TAB, NEWS))?.pending, "rig: another login waits, and nobody pressed Save on it");
    assert.ok((await made.w.page({ type: "capturedCredential", username: "sam", password: PW }, TAB, SHOP))?.pending, "rig: the first one is asked about again");
    assert.equal(await held(made), number, "rig: the number the popup shows");
    assert.equal((await made.w.popup({ type, unsavedShown: true }))?.ok, true);
    await settle(80);
    await backHome(made);
    await unlock(made);
    await assertToldThroughout(made, 1, "its own server's vault lacks it");
  });
}

// ---- a login that waits at another address, whose vault held it for a while ----

const shopItem = (password: string): any => ({ type: "login", name: "Shop", login: { username: "sam", password, uris: [`${SHOP}/`] } });
const pull = async (made: any): Promise<void> => {
  await made.w.alarm("resync");
  await settle(120);
};
/** The person typed the server's new address and unlocked too late for the Save to finish: the login waits there, and a pull
 *  finds it in a shared vault. After [before], [lose] takes it out of that vault, or changes it. */
async function heldForAWhile(lose: (made: any, team: string, id: string) => void, before: (made: any) => unknown = () => {}): Promise<any> {
  let team = "";
  const made = await lockedWorld({ setup: ({ acct }: any) => void (team = acct.addSharedVault({ role: "writer" })) });
  await pressedWhileLocked(made);
  await typeNewAddress(made);
  passTime(11 * MIN);
  await unlock(made);
  const id = made.acct.addItem(team, shopItem(PW));
  await pull(made);
  assert.equal(await toldCount(made), 0, "rig: the vault holds it, and nothing is told");
  await before(made);
  lose(made, team, id);
  await pull(made);
  assert.equal(await held(made), 1, "rig: the login still waits in its tab");
  return made;
}
/** andvari locks by itself, which drops the login from its tab. */
async function idleLock(made: any): Promise<number> {
  await made.w.alarm("autolock");
  await settle(80);
  const locked = await made.w.popup({ type: "status", takeLost: true });
  assert.equal(locked?.unlocked, false, "rig: locked by itself");
  return locked.capturesLost;
}
const offTheVault = (made: any, team: string): void => void (made.acct.grants = made.acct.grants.filter((g: any) => g.vaultId !== team));

for (const [what, lose] of [
  ["the account is taken off that vault", offTheVault],
  ["a member gives that login a newer password", (made: any, _team: string, id: string) => changedElsewhere(made.acct, id, shopItem("Newest-shop-pw-9"))],
] as const) {
  test(`Save was pressed on a login at the server's old address, and it waits at the new one, where a shared vault holds it; then ${what}, and andvari locks by itself: the next unlock tells it`, async () => {
    const made = await heldForAWhile(lose);
    assert.equal(await idleLock(made), 0, "the locked popup leaves it to the unlock");
    await unlock(made);
    await assertToldThroughout(made, 1, "no vault holds it, and its tab doesn't either");
  });
}

test("the same, and the site sends that login again there before the account is taken off that vault, and andvari locks by itself: the locked popup says it, and the next unlock tells the Save", async () => {
  const made = await heldForAWhile(offTheVault, async (m: any) => {
    m.acct.addItem(m.acct.personalVaultId, shopItem("Alice-old-shop-pw-1")); // so that the page is asked about it
    await pull(m);
    assert.ok((await m.w.page({ type: "capturedCredential", username: "sam", password: PW }, TAB, SHOP))?.pending, "rig: the page asks about it");
  });
  assert.equal(await idleLock(made), 1, "it was caught here, and nobody pressed Save on it");
  await unlock(made);
  await assertToldThroughout(made, 1, "no vault holds it, and its tab doesn't either");
});

/** The browser had stopped andvari, and the alarm of its lock starts it again. */
async function lockOfAStoppedWorker(made: any): Promise<void> {
  const { world } = made, { install } = world;
  let life: any = null;
  world.install = function (l: any): unknown {
    life = l;
    return install.call(this, l);
  };
  const starting = world.start();
  await reached(() => life?.onAlarm?.listeners?.length > 0, "rig: the next worker listens");
  for (const heard of life.onAlarm.listeners) heard({ name: "autolock" });
  world.install = install;
  made.w = await starting;
  await settle(120);
  assert.equal((await made.w.popup({ type: "status" }))?.unlocked, false, "rig: locked by itself");
}
// One line too many at the copy, whose vault holds the login by then. Named as held there while it only waits, it could be lost there unsaid.
for (const [how, goes] of [
  ["its tab is closed", async (made: any) => closeTab(made.world, TAB)],
  ["andvari locks by itself", async (made: any) => assert.equal(await idleLock(made), 0, "the locked popup leaves it to the unlock")],
  ["andvari locks by itself, started for it after a stop", lockOfAStoppedWorker],
] as const) {
  test(`a login waits at a copy of its server, and another device saves it there; ${how}: the copy tells it, and so does its own server`, async () => {
    const made = await lockedWorld();
    await pressedWhileLocked(made);
    const { there } = copyOfTheServer(made);
    await chooseServer(made, OTHER);
    passTime(11 * MIN);
    await unlock(made, there);
    assert.equal(await held(made), 1, "rig: held, and asked again");
    there.addItem(there.personalVaultId, shopItem(PW));
    await pull(made);
    await goes(made);
    await settle(80);
    if ((await made.w.popup({ type: "status" }))?.unlocked !== true) await unlock(made, there);
    assert.equal(await toldCount(made), 1);
    await lockAgain(made);
    await backHome(made);
    await unlock(made);
    assert.equal(await toldCount(made), 1, "its own server's vault lacks it");
  });
}

test("a copy of the server is open and the login waits there; another device saves it at the copy and deletes it again, and andvari locks by itself: the copy tells it, and so does its own server", async () => {
  const made = await lockedWorld();
  await pressedWhileLocked(made);
  const { there } = copyOfTheServer(made);
  await chooseServer(made, OTHER);
  passTime(11 * MIN);
  await unlock(made, there);
  const id = there.addItem(there.personalVaultId, shopItem(PW));
  await pull(made);
  assert.equal(await toldCount(made), 0, "rig: the copy holds it");
  Object.assign(there.items.find((i: any) => i.itemId === id), { deleted: true, rev: ++there.rev });
  await pull(made);
  assert.equal(await idleLock(made), 0, "the locked popup leaves it to the unlock");
  await unlock(made, there);
  assert.equal(await toldCount(made), 1, "the copy lacks it");
  await lockAgain(made);
  await backHome(made);
  await unlock(made);
  assert.equal(await toldCount(made), 1, "and so does its own server");
});

// ---- the browser refuses to store what andvari read last, and stops it: an older record stands ----
// Would catch: a lock, or its question, that goes by that record alone. It still says that the vault holds the login, which another device has deleted since.

const NOTE = "unstoredLogins"; // the trusted store's note of such logins
const sendShop = (made: any): Promise<any> => made.w.page({ type: "capturedCredential", username: "sam", password: PW }, TAB, SHOP);
/** The vault is open, a page asks about a login, and nobody answers; then [before]. Another device saves it, and a read finds it: the server's row of it. */
async function vaultHoldsIt(before: () => void = () => {}): Promise<{ made: any; row: any }> {
  const made = await lockedWorld();
  keepsItems(made.server, made.acct);
  await unlock(made);
  assert.ok((await sendShop(made))?.pending, "rig: the page is asked about it");
  await settle(40);
  before();
  const id = made.acct.addItem(made.acct.personalVaultId, shopItem(PW));
  await pull(made);
  assert.equal(await held(made), 0, "rig: the vault holds it");
  return { made, row: made.acct.items.find((i: any) => i.itemId === id) };
}
const inTheTrash = (made: any, row: any): void => void Object.assign(row, { deleted: true, rev: ++made.acct.rev });
const deletedForever = (made: any, row: any): void => void Object.assign(row, { deleted: true, blob: null, rev: ++made.acct.rev });
/** The browser stops andvari, and the alarm of its lock starts it again: how many logins the locked popup says are lost. */
async function saidAfterItsLock(made: any): Promise<number> {
  await settle(80); // what the stopping worker was still writing is written
  await lockOfAStoppedWorker(made);
  return (await made.w.popup({ type: "status", takeLost: true })).capturesLost;
}
/** From here on the browser refuses the tabs' record, in the next worker's life too, until [release] or the end of the case. With [never] it doesn't answer at
 *  all, and with [session] the session's record isn't stored either. */
function refuses(t: any, made: any, { never = false, session = false } = {}): { times: () => number; release: () => void } {
  const { world } = made, { install } = world;
  let [on, times] = [true, 0];
  const wrap = (): void => {
    const area = (globalThis as any).chrome.storage.session, { set } = area;
    area.set = (items: Record<string, unknown>) => {
      if (on && "tabs" in items) return times++, never ? new Promise(() => {}) : Promise.reject(new Error("QUOTA_BYTES quota exceeded"));
      return on && session && "session" in items ? new Promise(() => {}) : set.call(area, items);
    };
  };
  world.install = function (life: any): unknown {
    const installed = install.call(this, life);
    wrap();
    return installed;
  };
  wrap();
  const release = (): void => void (on = false);
  t.after(release);
  return { times: () => times, release };
}
/** The trusted store takes until [release] over what [picks] names, in the next worker's life too. */
function holdsTrusted(made: any, picks: (op: string, key: unknown) => boolean): { asked: () => boolean; release: () => void } {
  let asked = false;
  let free: () => void = () => {};
  const freed = new Promise<void>((r) => (free = r));
  made.world.idbHold = (db: string, op: string, key: unknown) => (db === "andvari-trusted" && picks(op, key) ? ((asked = true), freed) : null);
  return { asked: () => asked, release: () => ((made.world.idbHold = null), free()) };
}
/** From here on the browser takes the tabs' record at once, and its answer never comes. It ends with the worker's life. */
function takesWithoutAnswer(): { taken: () => number } {
  const area = (globalThis as any).chrome.storage.session, { set } = area;
  let taken = 0;
  area.set = (items: Record<string, unknown>) => ("tabs" in items ? set.call(area, items).then(() => (taken++, new Promise(() => {}))) : set.call(area, items));
  return { taken: () => taken };
}
/** The trusted store can't say whether such a note stands, [times] times. */
function noteCantBeRead(made: any, times = Infinity): { failed: () => number } {
  let failed = 0;
  made.world.idbFault = (db: string, op: string, key: unknown) => db === "andvari-trusted" && op === "get" && key === NOTE && failed < times && ++failed > 0;
  return { failed: () => failed };
}
/** The alarm of its lock starts andvari: how many logins the locked popup says are lost, and how many more once [then] is over. */
async function saidInTheEnd(made: any, then: () => Promise<void>): Promise<[number, number]> {
  const first = await saidAfterItsLock(made);
  await then();
  return [first, (await made.w.popup({ type: "status", takeLost: true })).capturesLost];
}

for (const [where, goes] of [["puts it in the trash", inTheTrash], ["deletes it forever", deletedForever]] as const) {
  test(`the vault holds the login that a page asks about, and another device ${where}; the browser refuses to store that, stops andvari and starts it for its own lock: the locked popup says that 1 is lost`, async (t) => {
    const { made, row } = await vaultHoldsIt();
    const refused = refuses(t, made);
    goes(made, row);
    await pull(made);
    assert.deepEqual([await held(made), refused.times() > 0], [1, true], "rig: read, and not stored");
    assert.equal(await saidAfterItsLock(made), 1);
  });
}
test("the same, and the site sends that login again before the browser stops andvari: the locked popup says that 1 is lost", async (t) => {
  const { made, row } = await vaultHoldsIt();
  refuses(t, made);
  inTheTrash(made, row);
  await pull(made);
  assert.ok((await sendShop(made))?.pending, "rig: the page is asked about it again");
  assert.equal(await saidAfterItsLock(made), 1);
});
test("another device deletes the login that a page asks about, and the browser stores nothing more from then on, stops andvari and starts it for the popup: the page still asks, the question at Lock counts it, and so does its own lock", async (t) => {
  const { made, row } = await vaultHoldsIt();
  refuses(t, made, { session: true });
  inTheTrash(made, row);
  await pull(made);
  assert.equal(await held(made), 1, "rig: read");
  await restart(made);
  assert.deepEqual([await held(made), (await offerOnPage(made.w, SHOP))?.username, await idleLock(made)], [1, "sam", 1]);
});
test("another device deletes the login that a page asks about, and the browser stops andvari before it has answered the write of that, and starts it for its own lock: the locked popup says that 1 is lost", async (t) => {
  const { made, row } = await vaultHoldsIt();
  const writes = refuses(t, made, { never: true });
  inTheTrash(made, row);
  await pull(made);
  assert.deepEqual([await held(made), writes.times() > 0], [1, true], "rig: read, and asked to be stored");
  assert.equal(await saidAfterItsLock(made), 1);
});
test("the browser refuses to store that another device deleted the login, stops andvari and starts it for its own lock, and the trusted store takes longer to answer than that lock waits: the locked popup says once that 1 is lost", async (t) => {
  const { made, row } = await vaultHoldsIt();
  refuses(t, made);
  inTheTrash(made, row);
  await pull(made);
  await settle(80);
  const slow = holdsTrusted(made, (op, key) => op === "get" && key === NOTE);
  const [first, then] = await saidInTheEnd(made, async () => {
    slow.release();
    await settle(80);
  });
  assert.equal(first + then, 1);
});
for (const [which, first] of [["the record that says that the vault holds a login", true], ["one more record after the one that says that the vault holds a login", false]] as const) {
  test(`the browser takes ${which}, but its answer doesn't come; another device deletes the login, and the browser stops andvari before the record of that is stored, and starts it for its own lock: the locked popup says that 1 is lost`, async () => {
    let browser: { taken: () => number } | undefined;
    const { made, row } = await vaultHoldsIt(() => void (first && (browser = takesWithoutAnswer())));
    if (browser === undefined) {
      await settle(40);
      browser = takesWithoutAnswer();
      await made.w.page({ type: "capturedCredential", username: "kim", password: "" }, NEWS_TAB, NEWS); // a sign-in's first step, on another site: no question
    }
    await reached(() => browser!.taken() === 1, "rig: the browser took it");
    inTheTrash(made, row);
    await pull(made);
    assert.deepEqual([await held(made), browser.taken()], [1, 1], "rig: read, and its record waits for that answer");
    assert.equal(await saidAfterItsLock(made), 1);
  });
}
test("the browser refuses to store that another device deleted the login, stops andvari and starts it for its own lock, and the note of it can't be read: the locked popup says that 1 is lost", async (t) => {
  const { made, row } = await vaultHoldsIt();
  refuses(t, made);
  inTheTrash(made, row);
  await pull(made);
  await settle(80);
  const note = noteCantBeRead(made);
  assert.deepEqual([await saidAfterItsLock(made), note.failed() > 0], [1, true]);
});
for (const again of [false, true]) {
  test(`another device deletes the login that a page asks about, and the browser stores nothing more from then on, stops andvari and starts it for the popup, and the note of it can't be read this once; no read of the vault comes before ${again ? "it stops andvari again and starts it for its own lock" : "andvari locks by itself"}: the question at Lock counts it, and so does that lock`, async (t) => {
    const { made, row } = await vaultHoldsIt();
    refuses(t, made, { session: true });
    inTheTrash(made, row);
    await pull(made);
    await settle(80);
    const note = noteCantBeRead(made, 1);
    made.server.override = (method: string, path: string) => (method === "GET" && path.includes("/sync") ? new Response("{}", { status: 503 }) : null);
    await restart(made);
    const asked = await held(made);
    assert.deepEqual([asked, note.failed(), again ? await saidAfterItsLock(made) : await idleLock(made)], [1, 1, 1]);
  });
}
// The price of that: the popup can say one login too many.
test("the vault holds the login that a page asks about, and that is stored; the browser stops andvari and starts it for its own lock, and the trusted store can't say whether a note stands: the locked popup says that 1 is lost, since that record may not be the newest", async () => {
  const { made } = await vaultHoldsIt();
  await settle(80);
  noteCantBeRead(made);
  assert.equal(await saidAfterItsLock(made), 1);
});
test("control: the same, and the browser starts it for the popup: once the vault has been read again, the question at Lock doesn't count the login that the vault holds, nor does its own lock", async () => {
  const { made } = await vaultHoldsIt();
  await settle(80);
  noteCantBeRead(made, 1);
  await restart(made);
  await pull(made);
  assert.deepEqual([await held(made), await idleLock(made)], [0, 0]);
});
for (const again of [false, true]) {
  test(`Save is pressed on a login that the vault held at the last read, no new read comes, and the browser refuses to store that press and stops andvari${again ? "; the site then sends the login again" : ""}: the question at Lock counts it, and so does its own lock`, async (t) => {
    const { made, row } = await vaultHoldsIt();
    inTheTrash(made, row);
    refuses(t, made);
    made.server.override = (method: string, path: string) => (method === "GET" && path.includes("/sync") ? new Response("{}", { status: 503 }) : null);
    assert.notEqual((await made.w.page(pressOf(await offerOnPage(made.w, SHOP)), TAB, SHOP))?.ok, true, "rig: without a read, nothing is saved");
    await restart(made);
    if (again) await sendShop(made);
    assert.deepEqual([await held(made), await idleLock(made)], [1, 1]);
  });
}
test("control: the vault holds one login, the browser refuses to store what a page sends about another one, stops andvari and starts it for its own lock: the locked popup says that 1 is lost, not 2", async (t) => {
  const { made } = await vaultHoldsIt();
  const news = (): Promise<any> => made.w.page({ type: "capturedCredential", username: "kim", password: NEWS_PW }, NEWS_TAB, NEWS);
  assert.ok((await news())?.pending, "rig: stored, and asked about");
  await settle(40);
  const refused = refuses(t, made);
  await news();
  await settle(40);
  assert.ok(refused.times() > 0, "rig: refused");
  assert.equal(await saidAfterItsLock(made), 1);
});
for (const [what, then] of [
  ["another device saves it again", async (made: any) => (made.acct.addItem(made.acct.personalVaultId, shopItem(PW)), pull(made))],
  ["the person presses Not now", async (made: any) => assert.equal((await made.w.page(notNowOn(await offerOnPage(made.w, SHOP)), TAB, SHOP))?.ok, true, "rig: Not now")],
] as const) {
  test(`control: the browser refuses to store that a login was deleted elsewhere; then ${what}, which isn't stored either, and the browser stops andvari and starts it for its own lock: the locked popup says nothing`, async (t) => {
    const { made, row } = await vaultHoldsIt();
    refuses(t, made);
    inTheTrash(made, row);
    await pull(made);
    await then(made);
    assert.equal(await held(made), 0, "rig: nothing is left to lose");
    assert.equal(await saidAfterItsLock(made), 0);
  });
}
test("control: the browser refuses to store that a login was deleted elsewhere, and takes the next record: no note is left, and after its own lock the locked popup says that 1 is lost", async (t) => {
  const { made, row } = await vaultHoldsIt();
  const refused = refuses(t, made);
  inTheTrash(made, row);
  await pull(made);
  refused.release();
  await sendShop(made);
  await settle(80);
  assert.equal((made.world.trusted() as Map<string, unknown>).has(NOTE), false, "the record says it by itself now");
  assert.equal(await saidAfterItsLock(made), 1);
});
for (const [how, start] of [
  ["starts it for its own lock: the locked popup says nothing", saidAfterItsLock],
  ["starts it for the popup: the question at Lock counts nothing", async (made: any) => (await restart(made), held(made))],
] as const) {
  for (const stopped of [false, true]) {
    test(`control: the browser refuses to store that a login was deleted elsewhere, and takes records again; the note of it stays, since ${stopped ? "the browser stops andvari before it's removed" : "the trusted store refuses its removal"}; another device has saved the login again by then, which is stored; the browser stops andvari and ${how}`, async (t) => {
      const { made, row } = await vaultHoldsIt();
      const refused = refuses(t, made);
      inTheTrash(made, row);
      await pull(made);
      refused.release();
      const removal = (db: string, op: string, key: unknown): boolean => db === "andvari-trusted" && op === "delete" && key === NOTE;
      if (stopped) made.world.idbHold = (db: string, op: string, key: unknown) => (removal(db, op, key) ? new Promise(() => {}) : null);
      else made.world.idbFault = removal;
      made.acct.addItem(made.acct.personalVaultId, shopItem(PW));
      await pull(made);
      assert.equal(await held(made), 0, "rig: the vault holds it again");
      if (stopped) {
        await settle(80);
        made.world.idbHold = null;
      }
      assert.equal(await start(made), 0);
    });
  }
}
for (const [what, ends] of [
  ["the person locks", (made: any) => lockAgain(made)],
  ["the person signs out", (made: any) => made.w.popup({ type: "signOut" })],
  ["andvari locks by itself, started for it", (made: any) => saidAfterItsLock(made)],
] as const) {
  test(`control: the browser goes on refusing the record that a login was deleted elsewhere, and ${what}: no note is left`, async (t) => {
    const { made, row } = await vaultHoldsIt();
    refuses(t, made);
    inTheTrash(made, row);
    await pull(made);
    await ends(made);
    await settle(80);
    assert.equal((made.world.trusted() as Map<string, unknown>).has(NOTE), false);
  });
}
test("control: andvari is locked, the browser starts it, and the trusted store doesn't answer a question about such a note: the popup is answered", async () => {
  const made = await lockedWorld();
  await settle(80);
  const slow = holdsTrusted(made, (op, key) => op === "get" && key === NOTE);
  const starting = made.world.start(); // it asks for the server, as the popup does
  const first = await Promise.race([starting.then(() => "answered"), new Promise((r) => setTimeout(() => r("still waiting"), 1200))]);
  slow.release();
  made.w = await starting;
  assert.equal(first, "answered");
});
test("control: such a note is left over from before the browser was closed, since the trusted store refused its removal; the vault holds the login that a page asks about now: after its own lock the locked popup says nothing", async (t) => {
  const { made, row } = await vaultHoldsIt();
  const refused = refuses(t, made);
  inTheTrash(made, row);
  await pull(made);
  refused.release();
  made.world.idbFault = (db: string, op: string, key: unknown) => db === "andvari-trusted" && op === "delete" && key === NOTE;
  await restart(made, true);
  await unlock(made);
  assert.ok((await sendShop(made))?.pending, "rig: the page is asked again");
  made.acct.addItem(made.acct.personalVaultId, shopItem(PW)); // another device saves it again
  await pull(made);
  assert.equal(await held(made), 0, "rig: the vault holds it again");
  assert.equal(await saidAfterItsLock(made), 0);
});

/** The browser stops andvari, and [msg] from the popup is the first thing that the next worker hears, while the trusted store doesn't answer a question about
 *  such a note: whether it answers within a second. */
async function answersAtOnce(made: any, msg: object): Promise<boolean> {
  await settle(80);
  const { world } = made, { install } = world;
  const slow = holdsTrusted(made, (op, key) => op === "get" && key === NOTE);
  let life: any = null;
  world.install = function (l: any): unknown {
    life = l;
    return install.call(this, l);
  };
  const starting = world.start();
  await reached(() => life?.onMessage?.listeners?.length > 0, "rig: the next worker listens");
  const answer = new Promise<boolean>((r) => {
    for (const heard of life.onMessage.listeners) heard(msg, { url: "chrome-extension://harness/popup.html", id: "harness" }, () => r(true));
  });
  const first = await Promise.race([answer, new Promise<boolean>((r) => setTimeout(() => r(false), 1000))]);
  world.install = install;
  slow.release();
  made.w = await starting;
  return first;
}
for (const [what, msg] of [["Lock", { type: "lock" }], ["Sign out", { type: "signOut" }]] as const) {
  test(`control: the vault holds the login that a page asks about; the browser stops andvari, and ${what} is the first thing pressed after that, while the trusted store doesn't answer a question about such a note: andvari answers within a second`, async () => {
    const { made } = await vaultHoldsIt();
    assert.equal(await answersAtOnce(made, msg), true);
  });
}
// ---- andvari is started for its own lock, and the browser's stores are slow ----
// Would catch: a lock that erases a login which nobody answered and doesn't count it, since the key that opens the record came later than the lock waits.
for (const [what, takes] of [["at once", 0], ["later than that lock waits", 3500]] as const) {
  test(`${takes === 0 ? "control: " : ""}a page asks about a login that no vault holds; the browser stops andvari and starts it for its own lock, and the trusted store opens ${what}: the locked popup says once that 1 is lost`, async () => {
    const made = await lockedWorld();
    await unlock(made);
    assert.ok((await sendShop(made))?.pending, "rig: the page is asked about it");
    await settle(80);
    const locks = opensLate(made, takes);
    const [first, then] = await saidInTheEnd(made, () => settle(takes > 0 ? 1500 : 200));
    assert.deepEqual([locks(), first + then], [true, 1]);
  });
}
// Would catch: a lock that removes the note before the late count has read it.
test("the browser refuses to store that another device deleted the login, stops andvari and starts it for its own lock, and the trusted store takes a second and a half for each answer: the locked popup says once that 1 is lost", async (t) => {
  const { made, row } = await vaultHoldsIt();
  refuses(t, made);
  inTheTrash(made, row);
  await pull(made);
  await settle(80);
  const { world } = made, { start } = world;
  world.start = function (): unknown {
    world.idbOpenHold = (db: string) => (db === "andvari-trusted" ? new Promise((r) => setTimeout(r, 1500)) : null);
    return start.call(this);
  };
  const [first, then] = await saidInTheEnd(made, () => settle(2500));
  world.idbOpenHold = null;
  assert.equal(first + then, 1);
});
test("a page that draws no Save press sends a login that no vault holds; the browser stops andvari and starts it for its own lock, and the trusted store opens later than that lock waits: the locked popup says once that 1 is lost, and that tab doesn't say so again", async () => {
  const made = await lockedWorld();
  await unlock(made);
  assert.equal((await made.w.page({ type: "capturedCredential", username: "sam", password: PW, toolbarOnly: true }, TAB, SHOP))?.ok, true, "rig: sent");
  await settle(80);
  opensLate(made, 3500);
  const [first, then] = await saidInTheEnd(made, () => settle(1500));
  assert.deepEqual([first + then, (await made.w.popup({ type: "pendingSave" }))?.notKept], [1, undefined]);
});

// ---- a pull finds a save whose answer was lost, while its login still waits in its tab ----

const changes: [string, (made: any, id: string) => void][] = [
  ["deletes that login", (made, id) => void Object.assign(made.acct.items.find((i: any) => i.itemId === id), { deleted: true, rev: ++made.acct.rev })],
  ["gives that login a newer password", (made, id) => changedElsewhere(made.acct, id, shopItem("Newest-shop-pw-9"))],
];
/** Save pressed while locked, then the vault opened at [there]: its save lands and the answer is lost. The login's item id. */
async function answerLost(there: "its own server" | "the typed address"): Promise<{ made: any; id: string }> {
  const made = await lockedWorld();
  keepsItems(made.server, made.acct);
  await pressedWhileLocked(made);
  if (there === "the typed address") await typeNewAddress(made);
  const save = loseAnswer(made);
  await unlock(made);
  await reached(() => save.came, "rig: on its way");
  save.release();
  await settle(200);
  assert.equal(await held(made), 1, "rig: nobody knows yet whether it landed");
  const mine = made.acct.items.filter((i: any) => i.vaultId === made.acct.personalVaultId);
  assert.equal(mine.length, 1, "rig: it landed");
  return { made, id: mine[0].itemId };
}
for (const [what, change] of changes) {
  test(`the answer to a login's save is lost at the typed address, and another device ${what} before the first pull there; then andvari locks by itself: the next unlock tells it`, async () => {
    const { made, id } = await answerLost("the typed address");
    change(made, id);
    await pull(made);
    assert.equal(await held(made), 1, "it still waits in its tab, since that vault doesn't hold it");
    assert.equal(await idleLock(made), 0, "the locked popup leaves it to the unlock");
    await unlock(made);
    await assertToldThroughout(made, 1, "no vault holds it, and its tab doesn't either");
  });
  test(`control: the answer to a login's save is lost at its own server, a pull finds the save, and another device ${what}; then andvari locks by itself: the locked popup says it`, async () => {
    const { made, id } = await answerLost("its own server");
    await pull(made);
    change(made, id);
    await pull(made);
    assert.equal(await idleLock(made), 1);
  });
  for (const [there, told] of [["its own server", 0], ["the typed address", 1]] as const) {
    test(`control: the answer to a login's save is lost at ${there}, another device ${what}, and andvari locks by itself before a pull: it is ${told === 0 ? "not told, since that vault took it" : "told"}`, async () => {
      const { made, id } = await answerLost(there);
      change(made, id);
      const line = await idleLock(made);
      await unlock(made);
      assert.equal(line + (await toldCount(made)), told, "said by the locked popup or at the next unlock, once, or not at all");
      if (told === 0) assert.deepEqual(atRest(made), {}, "and its Save is settled, not only left unsaid while that is written");
    });
  }
}
test("the answer to a login's save is lost at the typed address, and a pull finds it in the vault there: the login leaves its tab, as after any save", async () => {
  const { made } = await answerLost("the typed address");
  await pull(made);
  assert.deepEqual([await held(made), await toldCount(made)], [0, 0]);
});

// Would catch: an answer that is being written hidden at the address that is open only, so that another one tells a login its own vault holds.
test("control: the answer to a login's save is lost at its own server, andvari locks while the browser refuses the tabs' record, and a pull finds the save; then a copy of the server opens: nothing is told there", async () => {
  const { made } = await answerLost("its own server");
  const { there } = copyOfTheServer(made);
  const refused = refuseTabsWrite();
  try {
    assert.ok((await made.w.page({ type: "capturedCredential", username: "sam", password: NEWS_PW }, NEWS_TAB, NEWS))?.pending, "rig: another login is caught, so the tabs are written");
    await settle(40);
    await lockAgain(made);
    await unlock(made);
    await pull(made);
    assert.equal(await toldCount(made), 0, "rig: found");
    await chooseServer(made, OTHER);
    await unlock(made, there);
    assert.equal(await toldCount(made), 0, "its own server's vault holds it");
    assert.ok(refused.times() > 0, "rig: the browser refused that record");
  } finally {
    refused.release();
  }
});

// ---- the same login caught again while its save is on its way at another address ----

const another = [["the server's new address, typed by hand", MOVED], ["a copy of the server", OTHER]] as const;
/** The same account at [where]: its server and its vault there. */
function elsewhere(made: any, where: string): { server: any; there: any } {
  if (where === OTHER) {
    const c = copyOfTheServer(made);
    keepsItems(c.server, c.there);
    return c;
  }
  serverMoves(made);
  keepsItems(made.server, made.acct);
  return { server: made.server, there: made.acct };
}
/** The next save lands at once, and its answer waits for [release], whatever becomes of the item meanwhile. */
function holdAnswer(server: any): { came: boolean; release: () => void } {
  const handle = server.handle;
  let free: () => void = () => {};
  const freed = new Promise<void>((r) => (free = r));
  const hold = { came: false, release: () => free() };
  server.handle = (method: string, path: string, ...rest: unknown[]) => {
    const answer = handle(method, path, ...rest);
    if (hold.came || method !== "POST" || !path.endsWith("/sync/push")) return answer;
    hold.came = true;
    return freed.then(() => answer);
  };
  return hold;
}
/** Another device deletes the one login of [there]. */
function deletedElsewhere(there: any): void {
  const mine = there.items.filter((i: any) => i.vaultId === there.personalVaultId && !i.deleted);
  assert.equal(mine.length, 1, "rig: that vault holds it");
  Object.assign(mine[0], { deleted: true, rev: ++there.rev });
}
const caughtAgain = async (made: any): Promise<void> => assert.ok((await made.w.page({ type: "capturedCredential", username: "sam", password: PW }, TAB, SHOP))?.pending, "rig: caught again at home, still locked");
for (const [what, where] of another) {
  test(`control: a login's save is on its way at ${what}, andvari locks, and the site sends the login again at its own server; that vault loses the login, andvari locks by itself while the one caught again waits there, and only then the save is answered: it is told`, async () => {
    const made = await lockedWorld();
    await pressedWhileLocked(made);
    const { server, there } = elsewhere(made, where);
    await chooseServer(made, where);
    const save = holdAnswer(server);
    await unlock(made, there);
    await reached(() => save.came, "rig: on its way");
    await idleLock(made);
    await backHome(made);
    await caughtAgain(made);
    deletedElsewhere(there);
    await chooseServer(made, where);
    passTime(11 * MIN);
    await unlock(made, there);
    assert.equal(await held(made), 1, "rig: it waits there");
    const line = await idleLock(made);
    save.release();
    await settle(200);
    await unlock(made, there);
    assert.equal(line + (await toldCount(made)), 1, "said by the locked popup or at the next unlock, once");
  });
  test(`control: Save was pressed on a login's banner at ${what}, and while it is on its way andvari locks twice, and the site sends the login again at its own server each time; the first one is found in that vault, which then loses it, and the second one waits there until andvari locks by itself: it is told`, async () => {
    const made = await lockedWorld();
    await pressedWhileLocked(made);
    const { server, there } = elsewhere(made, where);
    await chooseServer(made, where);
    passTime(11 * MIN);
    await unlock(made, there);
    const offer = await offerOnPage(made.w, SHOP);
    assert.ok(offer, "rig: offered there");
    const save = holdAnswer(server);
    const pressed = made.w.page(pressOf(offer), TAB, SHOP);
    await settle(120);
    await reached(() => save.came, "rig: on its way");
    await idleLock(made);
    await backHome(made);
    await caughtAgain(made);
    await chooseServer(made, where);
    await unlock(made, there);
    assert.equal(await held(made), 0, "rig: that vault holds it, so nothing waits");
    await idleLock(made);
    await backHome(made);
    await caughtAgain(made);
    save.release();
    await pressed;
    await settle(200);
    deletedElsewhere(there);
    await chooseServer(made, where);
    passTime(11 * MIN);
    await unlock(made, there);
    assert.equal(await held(made), 1, "rig: the second one waits there");
    const line = await idleLock(made);
    await unlock(made, there);
    assert.equal(line + (await toldCount(made)), 1, "said by the locked popup or at the next unlock, once");
  });
  test(`control: a login's save is on its way at ${what}, andvari locks, and the site sends the login again at its own server; the save lands, that vault loses the login, and the one caught again waits there until andvari locks by itself: it is told`, async () => {
    const made = await lockedWorld();
    await pressedWhileLocked(made);
    const { server, there } = elsewhere(made, where);
    await chooseServer(made, where);
    const save = holdSave({ server }, true);
    await unlock(made, there);
    await reached(() => save.came, "rig: on its way");
    await idleLock(made);
    await backHome(made);
    assert.ok((await made.w.page({ type: "capturedCredential", username: "sam", password: PW }, TAB, SHOP))?.pending, "rig: caught again, still locked");
    save.release();
    await settle(200);
    const mine = there.items.filter((i: any) => i.vaultId === there.personalVaultId && !i.deleted);
    assert.equal(mine.length, 1, "rig: it landed");
    Object.assign(mine[0], { deleted: true, rev: ++there.rev });
    await chooseServer(made, where);
    passTime(11 * MIN);
    await unlock(made, there);
    assert.equal(await held(made), 1, "rig: it waits there");
    const line = await idleLock(made);
    await unlock(made, there);
    assert.equal(line + (await toldCount(made)), 1, "said by the locked popup or at the next unlock, once");
  });
}

// ---- and an earlier save of it is still on its way at its own server ----

/** The next save to [server] stays on its way until its answer is lost, with [lose]. Only with [lands] did it get there. */
function noAnswer(server: any, lands: boolean): { came: boolean; lose: () => Promise<void> } {
  const handle = server.handle;
  let fail: () => void = () => {};
  const save = { came: false, lose: async () => (fail(), await settle(200)) };
  server.handle = (method: string, path: string, ...rest: unknown[]) => {
    if (save.came || method !== "POST" || !path.endsWith("/sync/push")) return handle(method, path, ...rest);
    save.came = true;
    if (lands) void handle(method, path, ...rest);
    return new Promise((_, no) => (fail = () => no(new TypeError("Failed to fetch"))));
  };
  return save;
}
/** The open vault offers the login on its page, and Save is pressed there: that press's answer, once it comes. */
async function pressedOnThePage(made: any): Promise<{ answer: Promise<any> }> {
  const offer = await offerOnPage(made.w, SHOP);
  assert.ok(offer, "rig: offered");
  const answer = made.w.page(pressOf(offer), TAB, SHOP);
  await settle(120);
  return { answer };
}
/** Save was pressed while locked, and again at the login's own server once it was open: that save stays on its way until [lose] (it got
 *  there only with [lands]), andvari locks by itself, and the site sends the login again. */
async function outAtHome(lands: boolean): Promise<{ made: any; lose: () => Promise<void> }> {
  const made = await lockedWorld();
  await pressedWhileLocked(made);
  keepsItems(made.server, made.acct);
  passTime(11 * MIN);
  await unlock(made);
  const save = noAnswer(made.server, lands);
  await pressedOnThePage(made);
  await reached(() => save.came, "rig: on its way at its own server");
  await idleLock(made);
  await caughtAgain(made);
  return { made, lose: save.lose };
}
/** The vault at [where] loses the login, which waits there until andvari locks by itself; [then] comes before the next unlock there. */
async function lostWhereItWaits(made: any, where: string, there: any, then: () => Promise<void>): Promise<void> {
  deletedElsewhere(there);
  await chooseServer(made, where);
  passTime(11 * MIN);
  await unlock(made, there);
  assert.equal(await held(made), 1, "rig: it waits there");
  const line = await idleLock(made);
  await then();
  await unlock(made, there);
  assert.equal(line + (await toldCount(made)), 1, "said by the locked popup or at the next unlock, once");
}
for (const [what, where] of another) {
  test(`control: a login's save is on its way at its own server, and the one caught again is saved at ${what}, that save's answer still out too; the site sends the login again at its own server, the other vault loses it, and andvari locks by itself while it waits there: it is told`, async () => {
    const { made, lose } = await outAtHome(false);
    const { server, there } = elsewhere(made, where);
    await chooseServer(made, where);
    await unlock(made, there);
    const save = holdAnswer(server);
    const { answer } = await pressedOnThePage(made);
    await reached(() => save.came, "rig: on its way there");
    await idleLock(made);
    await backHome(made);
    await caughtAgain(made);
    await lostWhereItWaits(made, where, there, async () => {
      save.release();
      await answer;
      await lose();
    });
  });
  test(`control: a login's save is on its way at its own server, and the vault at ${what} holds the login; the site sends it again at its own server, the other vault loses it, and andvari locks by itself while it waits there: it is told`, async () => {
    const { made, lose } = await outAtHome(where === MOVED); // the server's new address opens the same vault
    const { there } = elsewhere(made, where);
    if (where === OTHER) there.addItem(there.personalVaultId, shopItem(PW));
    await chooseServer(made, where);
    await unlock(made, there);
    assert.equal(await held(made), 0, "rig: that vault holds it, so nothing waits");
    await idleLock(made);
    await backHome(made);
    await caughtAgain(made);
    await lostWhereItWaits(made, where, there, lose);
  });
  test(`control: a press while locked is still being counted when the login is saved at ${what}, that save's answer still out, and the site sends it again at its own server; the other vault loses it, and andvari locks by itself while it waits there: it is told`, async () => {
    const made = await lockedWorld();
    const caught = await made.w.page({ type: "capturedCredential", username: "sam", password: PW }, TAB, SHOP);
    assert.ok(caught?.pending, "rig: a banner while locked");
    const count = holdCount(made);
    const pressing = made.w.page(pressOf(caught.pending), TAB, SHOP);
    await reached(count.hit, "rig: the count is being written");
    const { server, there } = elsewhere(made, where);
    await chooseServer(made, where);
    await unlock(made, there);
    const save = holdAnswer(server);
    const { answer } = await pressedOnThePage(made);
    await reached(() => save.came, "rig: on its way there");
    await idleLock(made);
    await backHome(made);
    await caughtAgain(made);
    count.release();
    assert.equal((await pressing)?.code, "locked", "rig: the press is kept for the unlock");
    await settle(80);
    await lostWhereItWaits(made, where, there, async () => {
      save.release();
      await answer;
      await settle(200);
    });
  });
}

// ---- the number a lock shows leaves out a login that its own vault holds ----

for (const [how, locks] of [
  ["locked after the number", async (made: any) => {
    assert.ok((await made.w.page({ type: "capturedCredential", username: "sam", password: NEWS_PW }, NEWS_TAB, NEWS))?.pending, "rig: another login waits");
    assert.equal(await held(made), 1, "rig: the number the popup shows leaves the first one out");
    assert.equal((await made.w.popup({ type: "lock", unsavedShown: true }))?.ok, true);
  }],
  ["locked in the popup, which had no number to show", async (made: any) => {
    assert.equal(await held(made), 0, "rig: no login is left to say");
    assert.equal((await made.w.popup({ type: "lock" }))?.ok, true);
  }],
  ["andvari locks by itself", async (made: any) => void (await idleLock(made))],
] as const) {
  test(`${how === "locked after the number" ? "control: " : ""}the press's count is slow to be written, and the vault that opens meanwhile holds that login under a second item: ${how}, nothing is told, since its own vault holds it`, async () => {
    const made = await lockedWorld();
    for (const password of ["Alice-old-shop-pw-1", PW]) made.acct.addItem(made.acct.personalVaultId, shopItem(password));
    const caught = await made.w.page({ type: "capturedCredential", username: "sam", password: PW }, TAB, SHOP);
    assert.ok(caught?.pending, "rig: a banner while locked");
    const count = holdCount(made);
    const pressing = made.w.page(pressOf(caught.pending), TAB, SHOP);
    await reached(count.hit, "rig: the count is being written");
    await unlock(made);
    count.release();
    await pressing;
    await settle(80);
    await locks(made);
    await settle(80);
    await unlock(made);
    await assertToldThroughout(made, 0, "the vault that is open holds it");
  });
}

// ---- "Forget this server" ----

test("\"Forget this server\" while the browser takes no write and still takes a removal: no count of that server is left", async () => {
  const made = await lockedWorld();
  await pressedWhileLocked(made);
  const { there } = copyOfTheServer(made);
  await chooseServer(made, OTHER);
  await unlock(made, there);
  assert.equal(await held(made), 0, "rig: the login landed at the copy, so its mark names that address");
  await lockAgain(made);
  await pressedWhileLocked(made, NEWS_PW, NEWS_TAB, NEWS);
  await settle(40);
  const ofTheCopy = (): string[] => [...(made.world.trusted() as Map<string, unknown>).keys()].filter((k) => k.startsWith(`ns.${originKeyFor(OTHER)}.${RECORD}`));
  assert.equal(ofTheCopy().length, 1, "rig: another Save is counted at the copy");
  let refused = 0;
  made.world.idbFault = (db: string, op: string) => db === "andvari-trusted" && op === "put" && ++refused > 0;
  assert.equal((await made.w.popup({ type: "forgetServer" }))?.ok, true, "rig: forgotten");
  await settle(80);
  assert.ok(refused > 0, "rig: a write was refused");
  assert.deepEqual(ofTheCopy(), []);
});

test("control: a login was saved at a copy of its server, whose tab record the browser refuses to keep: its own server tells it at once", async () => {
  const made = await lockedWorld();
  const { server, there } = copyOfTheServer(made);
  keepsItems(server, there);
  await pressedWhileLocked(made);
  await chooseServer(made, OTHER);
  passTime(11 * MIN);
  await unlock(made, there);
  const offer = await offerOnPage(made.w, SHOP);
  const refused = refuseTabsWrite();
  const area = (globalThis as any).chrome.storage.session, refuses = area.set;
  let writes = 0;
  area.set = (items: Record<string, unknown>) => ("tabs" in items && writes++, refuses(items));
  try {
    assert.equal((await made.w.page(pressOf(offer), TAB, SHOP))?.ok, true, "rig: saved at the copy");
    await settle(80);
    assert.ok(writes > 0, "rig: the record was refused");
    assert.equal(await toldCount(made), 0, "the copy holds it");
    await lockAgain(made);
    await backHome(made);
    await unlock(made);
    assert.equal(await toldCount(made), 1, "its own server's vault doesn't");
  } finally {
    refused.release();
  }
});

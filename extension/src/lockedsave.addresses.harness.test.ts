// node --test. A Save pressed while locked at one address of a server, and the same account opened at another one that the
// person typed by hand: the server's new address, or a copy of the server. A login that is lost is told there too, once,
// and a login that andvari has seen in the vault there isn't. Its count stays with the address where Save was pressed.
// The real background.ts, driven through testing/bgharness.ts.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { passTime, reached, settle } from "./testing/bgharness.ts";
import { originKeyFor } from "./serverurl.ts";
import { pressOf } from "./testing/lockedsaveseam.ts";
import { offerOnPage, putsSince, SHOP, TAB } from "./testing/lockedsavekit.ts";
import {
  chooseServer,
  closeTab,
  copyOfTheServer,
  dismissOf,
  held,
  holdSave,
  keepsItems,
  lockAgain,
  lockedWorld,
  loseAnswer,
  MIN,
  MOVED,
  NEWS,
  NEWS_PW,
  NEWS_TAB,
  notNowOn,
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

/** What is counted at rest, by the address it is counted at. */
function countedAt(made: any): Record<string, number> {
  const out: Record<string, number> = {};
  for (const [k, v] of made.world.trusted() as Map<string, any>)
    for (const origin of [made.server.origin, MOVED, OTHER])
      if (k.startsWith(`ns.${originKeyFor(origin)}.${RECORD}`) && Object.keys(v ?? {}).length > 0) out[origin] = (out[origin] ?? 0) + Object.keys(v).length;
  return out;
}
/** The person types the server's new address by hand; nobody follows a move. */
async function typeNewAddress(made: any): Promise<void> {
  serverMoves(made);
  await chooseServer(made, MOVED);
}
const backHome = (made: any): Promise<void> => chooseServer(made, made.server.origin);
/** Save pressed on two logins at the old address; the second one's tab is closed, so that login is lost. */
async function oneHeldOneLost(made: any): Promise<void> {
  await pressedWhileLocked(made);
  await pressedWhileLocked(made, NEWS_PW, NEWS_TAB, NEWS);
  closeTab(made.world, NEWS_TAB);
  await settle(40);
}
const savedLogin = { type: "login", name: "Shop", login: { username: "sam", password: PW, uris: [`${SHOP}/`] } };
/** The line stands with [count]; dismissed, nothing more is told at this address, not even after another unlock. */
async function assertToldOnceHere(made: any, count: number, why: string): Promise<void> {
  const line = await told(made);
  assert.equal(line?.length ?? 0, count, why);
  if (line === null) return;
  assert.equal((await told(made))?.length, count, "it stands at the next opening of the popup");
  await made.w.popup(dismissOf(line));
  assert.equal(await toldCount(made), 0, "dismissed, nothing more is told");
  await lockAgain(made);
  await unlock(made);
  assert.equal(await toldCount(made), 0, "not at the next unlock either");
}

// ---- lost at the old address ----

test("a Save pressed at the old address and lost, then the new address typed by hand: the vault opened there tells it, once, until it is dismissed", async () => {
  const made = await lockedWorld();
  await pressedWhileLocked(made);
  closeTab(made.world, TAB);
  await settle(40);
  await typeNewAddress(made);
  await unlock(made);
  assert.equal(await toldCount(made), 1);
  await lockAgain(made);
  await unlock(made);
  await assertToldOnceHere(made, 1, "it stands until it is dismissed");
  assert.deepEqual(countedAt(made), {}, "told once: no address has anything left to tell");
});

test("a login held at the old address, and its tab closed at the new one, which was typed by hand: told there", async () => {
  const made = await lockedWorld();
  await pressedWhileLocked(made);
  await typeNewAddress(made);
  passTime(11 * MIN);
  await unlock(made);
  assert.deepEqual([await held(made), await toldCount(made)], [1, 0], "still held, so nothing is lost yet");
  closeTab(made.world, TAB);
  await settle(40);
  await assertToldOnceHere(made, 1, "its tab is gone");
});

test("the browser is closed at the old address, and the new address typed by hand after that: told there", async () => {
  const made = await lockedWorld();
  await pressedWhileLocked(made);
  await restart(made, true);
  await typeNewAddress(made);
  await unlock(made);
  await assertToldOnceHere(made, 1, "the browser's stop took it");
});

test("one login lost at the new address and one at the old: one line tells both, and its Dismiss, sent twice, leaves the login that was lost after the line was drawn", async () => {
  const made = await lockedWorld();
  await pressedWhileLocked(made);
  closeTab(made.world, TAB);
  await settle(40);
  await typeNewAddress(made);
  await unlock(made);
  await lockAgain(made);
  await pressedWhileLocked(made, NEWS_PW, NEWS_TAB, NEWS);
  closeTab(made.world, NEWS_TAB);
  await settle(40);
  await unlock(made);
  const both = await told(made);
  assert.deepEqual([both?.length, countedAt(made)], [2, { [made.server.origin]: 1, [MOVED]: 1 }], "this address's own, and the old one's");
  await lockAgain(made);
  made.world.tabs.set(TAB, { id: TAB, url: `${SHOP}/login`, active: true });
  await pressedWhileLocked(made);
  closeTab(made.world, TAB);
  await settle(40);
  await unlock(made);
  await Promise.all([made.w.popup(dismissOf(both!)), made.w.popup(dismissOf(both!))]);
  await assertToldOnceHere(made, 1, "the one lost since");
  assert.deepEqual(countedAt(made), {}, "nothing is counted anywhere");
});

test("another account opened at the new address is told nothing, and the login's own account is told there after it", async () => {
  const made = await lockedWorld();
  await pressedWhileLocked(made);
  closeTab(made.world, TAB);
  await settle(40);
  await typeNewAddress(made);
  await unlock(made, { email: made.bob.email, password: made.bob.password });
  assert.equal(await toldCount(made), 0, "it isn't that account's");
  await lockAgain(made);
  assert.equal((await made.w.popup({ type: "status", takeLost: true }))?.heldSavesLost ?? null, null, "a locked popup is given no number");
  await unlock(made);
  await assertToldOnceHere(made, 1, "its own account");
});

// ---- one of the two is held by the vault at the new address: only the other one is told there ----

const roads: [string, (made: any) => Promise<void>][] = [
  ["the unlock there finishes it", async (made) => {
    await typeNewAddress(made);
    await unlock(made);
  }],
  ["the unlock there finishes it, and the browser is closed after that", async (made) => {
    await typeNewAddress(made);
    await unlock(made);
    await restart(made, true);
    await unlock(made);
  }],
  ["Save is pressed on the page there", async (made) => {
    await typeNewAddress(made);
    passTime(11 * MIN);
    await unlock(made);
    assert.equal((await made.w.page(pressOf(await offerOnPage(made.w, SHOP) as any), TAB, SHOP))?.ok, true, "rig: saved from the page");
  }],
  ["Save is pressed in the toolbar popup there", async (made) => {
    await typeNewAddress(made);
    passTime(11 * MIN);
    await unlock(made);
    const shown = (await made.w.popup({ type: "pendingSave" }))?.pending;
    assert.equal((await made.w.popup({ type: "resolvePendingSave", action: "save", offerSeq: shown?.offerSeq }))?.ok, true, "rig: saved from the popup");
  }],
  ["the vault there holds it already", async (made) => {
    made.acct.addItem(made.acct.personalVaultId, savedLogin);
    await typeNewAddress(made);
    await unlock(made);
  }],
  ["the vault there gets it from another device, and the site sends it again", async (made) => {
    await typeNewAddress(made);
    passTime(11 * MIN);
    await unlock(made);
    made.acct.addItem(made.acct.personalVaultId, savedLogin);
    await made.w.alarm("resync");
    await settle(80);
    const again = await made.w.page({ type: "capturedCredential", username: "sam", password: PW }, TAB, SHOP);
    assert.deepEqual([again?.ok, again?.pending], [true, undefined], "rig: nothing to ask, the vault holds it");
  }],
  ["andvari locks while its save is on the way there", async (made) => {
    await typeNewAddress(made);
    const hold = holdSave(made, true);
    await unlock(made);
    await reached(() => hold.came, "rig: on the way");
    await lockAgain(made);
    hold.release();
    await settle(200);
    await unlock(made);
  }],
  ["the person goes back to the old address while its save is on the way, and then to the new one again", async (made) => {
    await typeNewAddress(made);
    const hold = holdSave(made, true);
    await unlock(made);
    await reached(() => hold.came, "rig: on the way");
    await backHome(made);
    hold.release();
    await settle(200);
    await chooseServer(made, MOVED);
    await unlock(made);
  }],
  ["its save's answer is lost there, and a pull finds it while it is still held", async (made) => {
    keepsItems(made.server, made.acct);
    await typeNewAddress(made);
    const hold = loseAnswer(made);
    await unlock(made);
    await reached(() => hold.came, "rig: on the way");
    hold.release();
    await settle(200);
    assert.equal(await held(made), 1, "rig: nobody knows yet whether it landed");
    await made.w.alarm("resync");
    await settle(120);
    closeTab(made.world, TAB);
    await settle(40);
  }],
];
for (const [road, take] of roads) {
  test(`two Saves pressed at the old address, one login lost, the new address typed by hand, and ${road}: one is told there, never two`, async () => {
    const made = await lockedWorld();
    await oneHeldOneLost(made);
    await take(made);
    await settle(80);
    assert.equal(await held(made), 0, "rig: nothing is held any more");
    await assertToldOnceHere(made, 1, "the one that was lost");
  });
}

// Would catch: the Save pressed on a login going over to one caught at another address, where a lock could then drop both unsaid.
for (const [end, go] of [
  ["it is saved from its question", async (made: any, offer: any) => assert.equal((await made.w.page(pressOf(offer), TAB, SHOP))?.ok, true, "rig: saved")],
  ["its tab is closed", async (made: any) => closeTab(made.world, TAB)],
] as const) {
  test(`the same login is sent once more at the new address, and ${end}: the Save pressed at the old address is told there, once`, async () => {
    const made = await lockedWorld();
    await pressedWhileLocked(made);
    await typeNewAddress(made);
    passTime(11 * MIN);
    await unlock(made);
    assert.equal(await toldCount(made), 0, "it is still held");
    const again = await made.w.page({ type: "capturedCredential", username: "sam", password: PW }, TAB, SHOP);
    assert.ok(again?.pending, "rig: asked again");
    await go(made, again.pending);
    await settle(40);
    assert.equal(await held(made), 0, "rig: nothing is held any more");
    await assertToldOnceHere(made, 1, "it was pressed once");
  });
}

// ---- the person lets it go at the new address ----

for (const [how, go] of [
  ["Not now is pressed on it there", async (made: any) => {
    const offer: any = await offerOnPage(made.w, SHOP);
    assert.equal((await made.w.page({ type: "resolvePendingSave", action: "dismiss", offerSeq: offer.offerSeq }, TAB, SHOP))?.ok, true);
  }],
  ["Lock is pressed there after the popup showed how many logins that deletes", async (made: any) => {
    await made.w.popup({ type: "lock", unsavedShown: true });
    await settle(80);
    await unlock(made);
  }],
  ["Sign out is pressed there after the popup showed how many logins that deletes", async (made: any) => {
    await made.w.popup({ type: "signOut", unsavedShown: true });
    await settle(80);
    await unlock(made);
  }],
] as const) {
  test(`two Saves pressed at the old address, one login lost, the new address typed by hand, and ${how}: the other one is told, and nothing more at either address`, async () => {
    const made = await lockedWorld();
    await oneHeldOneLost(made);
    await typeNewAddress(made);
    passTime(11 * MIN);
    await unlock(made);
    await go(made);
    await settle(80);
    await assertToldOnceHere(made, 1, "the one the person didn't let go");
    assert.deepEqual(countedAt(made), {}, "nothing is counted anywhere");
  });
}

// ---- a copy of the server: each address keeps what its own vault lacks ----

test("a login saved in a copy of its server, and another one lost: the copy tells the lost one, and the login's own address, whose vault lacks it, then tells the first", async () => {
  const made = await lockedWorld();
  const { server, there } = copyOfTheServer(made);
  await oneHeldOneLost(made);
  await chooseServer(made, OTHER);
  const n = server.pushes.length;
  await unlock(made, there);
  assert.deepEqual(putsSince(server, n).map((p: any) => p.doc.login.password), [PW], "rig: saved in the copy");
  const line = await told(made);
  assert.equal(line?.length, 1, "the lost one only");
  await made.w.popup(dismissOf(line!));
  await lockAgain(made);
  await backHome(made);
  await unlock(made);
  assert.equal(await toldCount(made), 1, "this vault doesn't hold the one that was saved in the copy");
});

for (const own of ["saved there after the copy has it", "let go there with Not now before the copy answers"] as const) {
  test(`one login on its way to a copy of its server, pressed again at its own and ${own}; then another login is lost at its own server: the copy tells that one too`, async () => {
    const made = await lockedWorld();
    keepsItems(made.server, made.acct);
    await pressedWhileLocked(made);
    const { server, there } = copyOfTheServer(made);
    await chooseServer(made, OTHER);
    const hold = holdSave({ server }, true);
    await unlock(made, there);
    await reached(() => hold.came, "rig: on its way to the copy");
    await lockAgain(made);
    await backHome(made);
    const offer = await pressedWhileLocked(made);
    if (own.startsWith("saved")) {
      hold.release();
      await settle(200);
      await unlock(made);
      const again = await offerOnPage(made.w, SHOP);
      if (again !== null) assert.equal((await made.w.page(pressOf(again), TAB, SHOP))?.ok, true, "rig: saved at its own server");
      await settle(80);
      await lockAgain(made);
    } else assert.equal((await made.w.page(notNowOn(offer), TAB, SHOP))?.ok, true, "rig: let go");
    await settle(80);
    assert.deepEqual([countedAt(made), await held(made)], [{}, 0], "rig: it is settled, and nothing is counted");
    await pressedWhileLocked(made, NEWS_PW, NEWS_TAB, NEWS);
    closeTab(made.world, NEWS_TAB);
    await settle(40);
    hold.release();
    await settle(200);
    await chooseServer(made, OTHER);
    await unlock(made, there);
    assert.equal(await toldCount(made), 1, "a mark of the first login must not hide it");
  });
}

// ---- after the new address was typed: what else can happen to the records ----

test("the server at the typed address moves on, and the person follows that move: the login saved there isn't told at the newest address, the lost one is", async () => {
  const made = await lockedWorld();
  await oneHeldOneLost(made);
  await typeNewAddress(made);
  await unlock(made);
  await lockAgain(made);
  const NEWEST = "https://newest.smith.example";
  made.world.servers.set(NEWEST, made.server);
  made.chain.add({ origin: NEWEST });
  await chooseServer(made, MOVED);
  const followed = await made.w.popup({ type: "followServerChange", hash: made.chain.newest.hash });
  assert.equal(followed?.ok, true, `rig: the move is followed: ${JSON.stringify(followed)}`);
  await unlock(made);
  await assertToldOnceHere(made, 1, "the lost one only");
});

test("'Remove data for this server' at the typed address: the login saved there still isn't told there, the lost one is", async () => {
  const made = await lockedWorld();
  await oneHeldOneLost(made);
  await typeNewAddress(made);
  await unlock(made);
  assert.deepEqual(await made.w.popup({ type: "purgeServerData", origin: MOVED }), { ok: true });
  await lockAgain(made);
  await unlock(made);
  await assertToldOnceHere(made, 1, "the lost one only");
});

test("'Forget this server' at a copy of the server: nothing at rest names the copy's address any more, and the login's own address still tells what its vault lacks", async () => {
  const made = await lockedWorld();
  const { there } = copyOfTheServer(made);
  await oneHeldOneLost(made);
  await chooseServer(made, OTHER);
  await unlock(made, there);
  assert.equal(await toldCount(made), 1, "the lost one");
  await lockAgain(made);
  assert.deepEqual(await made.w.popup({ type: "forgetServer" }), { ok: true });
  await settle(80);
  const naming = [...(made.world.trusted() as Map<string, unknown>)].filter(([k, v]) => `${k} ${JSON.stringify(v)}`.includes(originKeyFor(OTHER)));
  assert.deepEqual(naming.map(([k]) => k), []);
  await backHome(made);
  await unlock(made);
  assert.equal(await toldCount(made), 2, "the lost one, and the one that only the copy held");
});

// node --test. What a page hears when Save is pressed on a banner whose login has left the tab: the first press is still being carried out,
// or its login is in a vault by now, or a lock came. The page hears what became of that login, and nothing that names it or its vault,
// since the tab can show another site by now. The real background.ts, driven through testing/bgharness.ts; the words are those that the
// page draws from the answer (saveoffer.ts, errors.ts). A case named "control" held before that too.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { SAVE_CANNOT_TELL, SAVE_FAILED, SAVE_NEEDS_UNLOCK_FIRST, SAVED_IN_OTHER_ACCOUNT, saveErrorCopy } from "./errors.ts";
import { savedToast } from "./saveoffer.ts";
import { originKeyFor } from "./serverurl.ts";
import { reached, settle, signedInWorld } from "./testing/bgharness.ts";
import { BOB, offersSince, putsSince, SHOP, TAB } from "./testing/lockedsavekit.ts";
import { chooseServer, copyOfTheServer, followMove, held, holdSave, holdVaultRead, keepsItems, lockAgain, lockedWorld, loseAnswer, OTHER, unlock } from "./testing/lockedtoldkit.ts";
import { vaultLogRecordName } from "./vaultloghold.ts";

const FRAME = 7; // a sign-in frame of the page
const ELSEWHERE = "https://elsewhere.example";
const SAM = { type: "capturedCredential", username: "sam", password: "Sam-new-pw-1" };
const KIM = { type: "capturedCredential", username: "kim", password: "Kim-newer-pw-2" };
const CARD = { type: "captureCard", fields: { number: "4111222233334448", expMonth: "07", expYear: "2034", cardholderName: "Morgan Quill" } };
const press = (offer: any) => ({ type: "resolvePendingSave", action: "save", offerSeq: offer?.offerSeq });
const cardPress = (offer: any) => ({ type: "resolvePendingCardSave", action: "save", seq: offer?.seq });
const samsItem = (name: string, password: string) => ({ type: "login", name, login: { username: "sam", password, uris: [`${SHOP}/`] } });
/** What the page says after a press on a login's banner. */
const words = (r: any): string => (r?.ok ? (r.otherAccount === true ? SAVED_IN_OTHER_ACCOUNT : savedToast(r)) : saveErrorCopy(r?.code, r?.reason, r?.storageFull));

async function openWorld(): Promise<any> {
  const made = await lockedWorld();
  await unlock(made);
  return made;
}
/** sam signs in, in a frame of the shop's page, and at the next page load the top page asks about sam too. */
async function twoBanners(made: any): Promise<{ frame: any; top: any }> {
  const frame = (await made.w.page(SAM, TAB, SHOP, FRAME))?.pending;
  assert.ok(frame, "rig: sam's banner in the frame");
  const from = made.world.tabMessages.length;
  for (const l of (globalThis as any).chrome.tabs.onUpdated.listeners) l(TAB, { status: "complete" }, { id: TAB });
  await settle(60);
  const top = offersSince(made.world, from).at(-1);
  assert.equal(top?.username, "sam", "rig: the top page asks too");
  return { frame, top };
}
/** The popup's switch names the shared vault Team, and so do sam's two banners. */
async function teamWorld(): Promise<{ made: any; team: string; frame: any; top: any }> {
  let team = "";
  const made: any = await signedInWorld({
    setup: ({ acct }: any) => {
      team = acct.addSharedVault({ role: "writer" });
      acct.vaultNames = new Map([[team, "Team"]]);
    },
  });
  await settle(80);
  made.world.tabs.set(TAB, { id: TAB, url: `${SHOP}/login`, active: true });
  assert.equal((await made.w.popup({ type: "setSaveVault", vaultId: team })).ok, true, "rig: the switch names Team");
  return { made, team, ...(await twoBanners(made)) };
}
/** Team takes no more saves from here on, and a Save into it waits for what this browser keeps of Team, until [free]. */
function teamRefuses(made: any, team: string): { came: () => boolean; free: () => void } {
  const name = vaultLogRecordName(originKeyFor(made.server.origin), made.acct.userId, team);
  made.world.trusted().set(name, { ...(made.world.trusted().get(name) as object), flag: "frozen:2" });
  let [came, free] = [false, () => {}];
  const freed = new Promise<void>((r) => (free = r));
  made.world.idbHold = (_db: string, op: string, key: unknown) => (came || !String(op).startsWith("get") || !String(key).includes(name) ? null : ((came = true), freed));
  return { came: () => came, free: () => ((made.world.idbHold = null), free()) };
}
/** The tab goes to another site, whose own login takes the place. */
async function goesElsewhere(made: any): Promise<void> {
  made.world.tabs.set(TAB, { id: TAB, url: `${ELSEWHERE}/`, active: true });
  assert.ok((await made.w.page(KIM, TAB, ELSEWHERE))?.pending, "rig: the other site's login takes the place");
}
async function lostAnswer(made: any, offer: any): Promise<void> {
  const lost = loseAnswer(made);
  const one = made.w.page(press(offer), TAB, SHOP, FRAME);
  await reached(() => lost.came, "rig: on its way");
  lost.release();
  assert.equal((await one)?.code, "cannot_tell", "rig: its answer is lost");
}

// ---- the tab is at another site by the time the first press is answered ----

/** The other site's page presses under sam's number while sam's Save is being carried out. It hears whether that login was saved, and
 *  nothing that names it: no question of it, and no vault. */
const saysNothingOfIt = (told: any): void => assert.deepEqual([told?.pending, told?.savedIn, told?.alsoMaybeIn, /sam|shop|Team/i.test(JSON.stringify(told))], [undefined, undefined, undefined, false], JSON.stringify(told));

test("a second press on a login waits for the vault, which has that login from another device by now; the tab goes to another site, whose page presses under that login's number: it isn't told the question that comes of it", async () => {
  const made = await openWorld();
  const { frame, top } = await twoBanners(made);
  await lostAnswer(made, frame);
  made.acct.addItem(made.acct.personalVaultId, samsItem("Sam's private shop", "Sam-other-device-pw"));
  const read = holdVaultRead(made);
  const again = made.w.page(press(top), TAB, SHOP);
  await reached(() => read.asked, "rig: the second press waits for the vault");
  await goesElsewhere(made);
  const there = made.w.page(press(frame), TAB, ELSEWHERE);
  await settle(40);
  read.release();
  assert.equal((await again)?.pending?.updatesItemName, "Sam's private shop", "rig: a question comes of it");
  saysNothingOfIt(await there);
});

test("a Save into the shared vault Team is on its way, and the tab goes to another site, whose page presses under that login's number: it hears that the login is saved, and not in which vault", async () => {
  const { made, top } = await teamWorld();
  const save = holdSave(made, true);
  const one = made.w.page(press(top), TAB, SHOP);
  await reached(() => save.came, "rig: on its way");
  await goesElsewhere(made);
  const there = made.w.page(press(top), TAB, ELSEWHERE);
  await settle(40);
  save.release();
  assert.equal((await one)?.savedIn, "Team", "rig: the pressed banner names the vault");
  const told = await there;
  saysNothingOfIt(told);
  assert.equal(told?.ok, true);
});

test("control: a Save into the shared vault Team is being carried out, andvari locks and is opened again, and Team refuses it; the tab is at another site by then, whose page presses under that login's number: it isn't told the question that comes of it", async () => {
  const { made, team, frame } = await teamWorld();
  const hold = teamRefuses(made, team);
  void made.w.page(press(frame), TAB, SHOP, FRAME);
  await reached(hold.came, "rig: being carried out");
  await lockAgain(made);
  await unlock(made);
  made.world.tabs.set(TAB, { id: TAB, url: `${ELSEWHERE}/`, active: true });
  assert.equal((await made.w.page({ type: "pendingSave" }, TAB, ELSEWHERE))?.pending ?? null, null, "rig: nothing is asked there");
  const there = made.w.page(press(frame), TAB, ELSEWHERE);
  await settle(40);
  hold.free();
  saysNothingOfIt(await there);
});

test("a Save on the top page is on its way, a newer login takes the place, and Save is pressed on the first one's banner in its sign-in frame, at the same site: it says that the login is saved, in a shared vault", async () => {
  const { made, frame, top } = await teamWorld();
  const save = holdSave(made, true);
  void made.w.page(press(top), TAB, SHOP);
  await reached(() => save.came, "rig: on its way");
  assert.ok((await made.w.page(KIM, TAB, SHOP, FRAME))?.pending, "rig: a newer login takes the place");
  const second = made.w.page(press(frame), TAB, SHOP, FRAME);
  await settle(40);
  save.release();
  const told = await second;
  assert.deepEqual([told?.ok, told?.savedShared], [true, true]);
});

// ---- a lock came while the save was being carried out ----

for (const reopened of [false, true]) {
  test(`${reopened ? "control: " : ""}the popup's Save into Team is being carried out, Save is pressed in the sign-in frame too, andvari locks${reopened ? ", is opened again, and another login is caught" : ""}, and Team refuses: the page says that the login wasn't saved and that no unlock saves it`, async () => {
    const { made, team, frame } = await teamWorld();
    const hold = teamRefuses(made, team);
    const seq = (await made.w.popup({ type: "pendingSave" }))?.pending?.offerSeq;
    const inPopup = made.w.popup({ type: "resolvePendingSave", action: "save", offerSeq: seq });
    await reached(hold.came, "rig: being carried out");
    const inFrame = made.w.page(press(frame), TAB, SHOP, FRAME);
    await settle(40);
    await lockAgain(made);
    if (reopened) {
      await unlock(made);
      assert.ok((await made.w.page(KIM, TAB, SHOP))?.pending, "rig: another login is caught");
    }
    hold.free();
    await inPopup;
    const told = await inFrame;
    assert.deepEqual([told?.ok, words(told), told?.pending], [false, SAVE_NEEDS_UNLOCK_FIRST, undefined], JSON.stringify(told));
  });
}

test("Save is being carried out, andvari locks, and Team refuses it: the page isn't asked again about a login that the lock took", async () => {
  const { made, team, frame } = await teamWorld();
  const hold = teamRefuses(made, team);
  const one = made.w.page(press(frame), TAB, SHOP, FRAME);
  await reached(hold.came, "rig: being carried out");
  await lockAgain(made);
  hold.free();
  const told = await one;
  assert.deepEqual([told?.pending, words(told)], [undefined, SAVE_NEEDS_UNLOCK_FIRST], JSON.stringify(told));
});

test("Save is being carried out, andvari locks, another account's vault is opened, and Team refuses the Save: the page is told that another account is open, and nothing is written to that one", async () => {
  const { made, team, frame } = await teamWorld();
  made.server.addAccount({ email: BOB.email, password: BOB.password });
  const hold = teamRefuses(made, team);
  const one = made.w.page(press(frame), TAB, SHOP, FRAME);
  await reached(hold.came, "rig: being carried out");
  await lockAgain(made);
  await unlock(made, BOB);
  const from = made.server.pushes.length;
  hold.free();
  const told = await one;
  assert.deepEqual([told?.ok, told?.otherAccount, told?.pending, made.server.pushes.length - from], [false, true, undefined, 0], JSON.stringify(told));
});

test("the answer to a card's save is lost; Save is pressed again in the popup, and on the page while that one waits for the vault; andvari locks: the page says that it can't tell whether the card was saved", async () => {
  const made = await openWorld();
  const first = (await made.w.page(CARD, TAB, SHOP))?.pending;
  const lost = loseAnswer(made);
  const one = made.w.page(cardPress(first), TAB, SHOP);
  await reached(() => lost.came, "rig: on its way");
  lost.release();
  assert.equal((await one)?.code, "cannot_tell", "rig: its answer is lost");
  const view = (await made.w.popup({ type: "pendingCardSaveView" }))?.pending;
  const read = holdVaultRead(made);
  const inPopup = made.w.popup({ type: "resolvePendingCardSave", action: "save", seq: view?.seq });
  await reached(() => read.asked, "rig: the popup's press waits for the vault");
  const onPage = made.w.page(cardPress(first), TAB, SHOP);
  await settle(40);
  await lockAgain(made);
  read.release();
  await inPopup;
  assert.equal(saveErrorCopy((await onPage)?.code), SAVE_CANNOT_TELL);
});

// ---- a vault holds the login of the banner ----

for (const kind of ["login", "card"] as const) {
  test(`${kind === "card" ? "control: " : ""}a ${kind} is saved, and then a copy of that server, with the same account, is chosen and opened: Save on the banner that still stands ${kind === "login" ? "says that the account open now doesn't have it" : "doesn't say that it's saved"}`, async () => {
    const made = await openWorld();
    const { there } = copyOfTheServer(made);
    let message: any;
    if (kind === "login") {
      const { frame, top } = await twoBanners(made);
      assert.equal((await made.w.page(press(frame), TAB, SHOP, FRAME))?.ok, true, "rig: saved in the frame");
      message = press(top);
    } else {
      message = cardPress((await made.w.page(CARD, TAB, SHOP))?.pending);
      assert.equal((await made.w.page(message, TAB, SHOP))?.ok, true, "rig: the card is saved");
    }
    await settle(60);
    await lockAgain(made);
    await chooseServer(made, OTHER);
    await unlock(made, there);
    assert.equal(there.items.length, 0, "rig: the vault open now, at the copy, has nothing");
    const told = await made.w.page(message, TAB, SHOP);
    if (kind === "login") assert.equal(words(told), SAVED_IN_OTHER_ACCOUNT, JSON.stringify(told));
    else assert.deepEqual([told?.ok, saveErrorCopy(told?.code)], [false, SAVE_FAILED]);
  });
}

for (const [how, open] of [["the answer to a login's save is lost, and a pull finds that save", false], ["the answer to a login's save is lost, and a pull finds that save", true], ["another device saves the login that a banner asks about, and a pull brings it", false]] as const) {
  test(`${how}; andvari locks${open ? " and is opened again" : ""}: Save on the banner that still stands says that it's saved, and writes nothing`, async () => {
    const made = await openWorld();
    keepsItems(made.server, made.acct);
    const { frame, top } = await twoBanners(made);
    if (how.startsWith("the answer")) await lostAnswer(made, frame);
    else made.acct.addItem(made.acct.personalVaultId, samsItem("Shop", SAM.password));
    await made.w.alarm("resync");
    await settle(150);
    assert.equal(await held(made), 0, "rig: nothing is unsaved");
    await lockAgain(made);
    if (open) await unlock(made);
    const n = made.server.pushes.length;
    const told = await made.w.page(press(top), TAB, SHOP);
    assert.deepEqual([told, putsSince(made.server, n).length], [{ ok: true }, 0]);
  });
}

test("a login's save is on its way, another login takes its place, and the first is sent again; the save lands: Save on the newest banner says that it's saved, and writes nothing more", async () => {
  const made = await openWorld();
  const { frame } = await twoBanners(made);
  const n = made.server.pushes.length;
  const save = holdSave(made, true);
  const one = made.w.page(press(frame), TAB, SHOP, FRAME);
  await reached(() => save.came, "rig: on its way");
  assert.ok((await made.w.page(KIM, TAB, SHOP, FRAME))?.pending, "rig: another login takes the place");
  const newest = (await made.w.page(SAM, TAB, SHOP, FRAME))?.pending;
  assert.ok(newest, "rig: the first is asked about again");
  save.release();
  assert.equal((await one)?.ok, true, "rig: it landed");
  await settle(60);
  const told = await made.w.page(press(newest), TAB, SHOP, FRAME);
  assert.deepEqual([told, putsSince(made.server, n).map((p: any) => p.doc?.login?.username)], [{ ok: true }, ["sam"]]);
});

for (const first of ["is on its way", "has landed"] as const) {
  test(`a card's Save in the popup ${first} when the person follows the server's move, and the vault is opened at the new address: Save on the card's banner says that it's saved, and writes nothing more`, async () => {
    const made = await openWorld();
    keepsItems(made.server, made.acct);
    const offer = (await made.w.page(CARD, TAB, SHOP))?.pending;
    assert.ok(offer, "rig: the card's banner");
    const view = (await made.w.popup({ type: "pendingCardSaveView" }))?.pending;
    const save = holdSave(made, true);
    const inPopup = made.w.popup({ type: "resolvePendingCardSave", action: "save", seq: view?.seq });
    await reached(() => save.came, "rig: on its way");
    if (first === "has landed") save.release();
    if (first === "has landed") assert.equal((await inPopup)?.ok, true, "rig: it landed");
    await followMove(made);
    await settle(60);
    save.release();
    assert.equal((await inPopup)?.ok, true, "rig: it landed");
    await settle(60);
    await unlock(made);
    const n = made.server.pushes.length;
    const told = await made.w.page(cardPress(offer), TAB, SHOP);
    assert.deepEqual([told, made.server.pushes.length - n], [{ ok: true }, 0]);
  });

  test(`a login's save ${first} when the person forgets the server, and then chooses that server again and opens the same account: Save on the other banner says that it's saved, and writes nothing more`, async () => {
    const made = await openWorld();
    keepsItems(made.server, made.acct);
    const { frame, top } = await twoBanners(made);
    const save = holdSave(made, true);
    const one = made.w.page(press(frame), TAB, SHOP, FRAME);
    await reached(() => save.came, "rig: on its way");
    if (first === "has landed") save.release();
    if (first === "has landed") assert.equal((await one)?.ok, true, "rig: it landed");
    assert.equal((await made.w.popup({ type: "forgetServer" }))?.ok, true, "rig: the server is forgotten");
    await settle(120);
    save.release();
    assert.equal((await one)?.ok, true, "rig: it landed");
    await settle(60);
    await chooseServer(made, made.server.origin);
    await unlock(made);
    const n = made.server.pushes.length;
    const told = await made.w.page(press(top), TAB, SHOP);
    assert.deepEqual([told, made.server.pushes.length - n], [{ ok: true }, 0]);
  });
}

test("control: before anybody presses Save, another device saves the login that a banner asks about, and a pull brings it; andvari locks, and another account's vault is opened: Save on that banner doesn't say that the login was saved", async () => {
  const made = await openWorld();
  const { top } = await twoBanners(made);
  made.acct.addItem(made.acct.personalVaultId, samsItem("Shop", SAM.password));
  await made.w.alarm("resync");
  await settle(150);
  assert.equal(await held(made), 0, "rig: nothing is unsaved");
  await lockAgain(made);
  await unlock(made, BOB);
  const told = await made.w.page(press(top), TAB, SHOP);
  assert.deepEqual([told?.ok, words(told)], [false, SAVE_FAILED], JSON.stringify(told));
});

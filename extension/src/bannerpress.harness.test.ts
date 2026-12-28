// node --test. A press on a banner in the page is for what that banner was drawn for. A newer login or card caught in the same
// tab takes the one place there, and the older banner can still be pressed until the page draws the newer one's; while locked, a
// login andvari knows is held without a banner, so the older one stands on. A press there neither drops nor saves the newer one.
// The real background.ts, driven through testing/bgharness.ts. A case named "control" checks what stays as it was.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { SAVE_CANNOT_TELL, SAVE_FAILED, SAVE_NEEDS_UNLOCK_FIRST, saveErrorCopy } from "./errors.ts";
import { originKeyFor } from "./serverurl.ts";
import { passTime, reached, settle, signedInWorld } from "./testing/bgharness.ts";
import { BOB, captureWhileLocked, offerOnPage, offersSince, putsSince, SHOP, TAB } from "./testing/lockedsavekit.ts";
import { atRest, chooseServer, held, holdSave, holdVaultRead, keepsItems, lockAgain, lockedWorld, loseAnswer, MIN, MOVED, pressedWhileLocked, restart, serverMoves, unlock } from "./testing/lockedtoldkit.ts";
import { vaultLogRecordName } from "./vaultloghold.ts";

type Offer = { offerSeq?: number; seq?: number } | null | undefined;
/** What can be caught in a tab, and what its page sends when a button is pressed on the banner drawn for [offer]. */
const KINDS = {
  login: {
    first: { type: "capturedCredential", username: "sam", password: "Alice-first-pw-1" },
    newer: { type: "capturedCredential", username: "kim", password: "Kim-newer-pw-2" },
    press: (action: string, offer: Offer) => ({ type: "resolvePendingSave", action, offerSeq: offer?.offerSeq }),
    shown: async (made: any): Promise<unknown> => (await offerOnPage(made.w, SHOP))?.username ?? null,
    newerShown: "kim",
  },
  card: {
    first: { type: "captureCard", fields: { number: "4111222233334448", expMonth: "07", expYear: "2034", cardholderName: "Morgan Quill" } },
    newer: { type: "captureCard", fields: { number: "4111111111111111", expMonth: "11", expYear: "2033", cardholderName: "Morgan Quill" } },
    press: (action: string, offer: Offer) => ({ type: "resolvePendingCardSave", action, seq: offer?.seq }),
    shown: async (made: any): Promise<unknown> => (await made.w.popup({ type: "pendingCardSaveView" }))?.pending?.last4 ?? null,
    newerShown: "1111",
  },
} as const;

/** A login of the shop that Alice's vault holds, and the same one as the site gets it now: with another password. */
const KNOWN = { type: "login", name: "Shop", login: { username: "alice", password: "Alice-kept-pw-1", uris: [`${SHOP}/`] } };
const CHANGED = { type: "capturedCredential", username: "alice", password: "Alice-changed-pw-2" };

/** Alice's vault is open, and her shop's page is on show. */
async function openWorld(): Promise<any> {
  const made = await lockedWorld();
  await unlock(made);
  return made;
}
async function caught(made: any, what: object): Promise<Offer> {
  const r = await made.w.page(what, TAB, SHOP);
  assert.ok(r?.pending, `rig: a banner is drawn for it: ${JSON.stringify(r)}`);
  return r.pending;
}
/** The page's press, and how many writes reached the server with it. */
async function pressed(made: any, message: object): Promise<{ said: any; writes: number }> {
  const before = made.server.pushes.length;
  const said = await made.w.page(message, TAB, SHOP);
  await settle(40);
  return { said, writes: made.server.pushes.length - before };
}

for (const [kind, k] of Object.entries(KINDS)) {
  test(`a newer ${kind} is caught in the tab, and Not now comes from the banner of the one before: the newer one is still held and offered`, async () => {
    const made = await openWorld();
    const first = await caught(made, k.first);
    await caught(made, k.newer);
    const { said } = await pressed(made, k.press("dismiss", first));
    assert.deepEqual([await held(made), await k.shown(made)], [1, k.newerShown], JSON.stringify(said));
    assert.deepEqual([said?.ok, said?.pending], [false, undefined], "and that banner is told nothing of the newer one");
  });

  test(`a newer ${kind} is caught in the tab, and Save comes from the banner of the one before: nothing is written, the page says that it couldn't be saved, and the newer one is still held and offered`, async () => {
    const made = await openWorld();
    const first = await caught(made, k.first);
    await caught(made, k.newer);
    const { said, writes } = await pressed(made, k.press("save", first));
    assert.deepEqual([writes, await held(made), await k.shown(made)], [0, 1, k.newerShown], JSON.stringify(said));
    assert.deepEqual([said?.ok, saveErrorCopy(said?.code), said?.pending], [false, SAVE_FAILED, undefined]);
  });

  test(`a Not now that names no offer lets no ${kind} go`, async () => {
    const made = await openWorld();
    await caught(made, k.newer);
    await pressed(made, k.press("dismiss", null));
    assert.deepEqual([await held(made), await k.shown(made)], [1, k.newerShown]);
  });

  for (const [action, does, writes] of [["dismiss", "Not now lets it go", 0], ["save", "Save saves it", 1]] as const) {
    test(`control: a newer ${kind} is caught in the tab, and on its own banner ${does}`, async () => {
      const made = await openWorld();
      await caught(made, k.first);
      const now = await pressed(made, k.press(action, await caught(made, k.newer)));
      assert.deepEqual([now.said?.ok, now.writes, await held(made)], [true, writes, 0]);
    });

    test(`control: the site sends the same ${kind} again, and on its first banner ${does}`, async () => {
      const made = await openWorld();
      const first = await caught(made, k.first);
      passTime(MIN); // the same card twice at once is one press, not two
      const again = await caught(made, k.first);
      const seqs = [first, again].map((o) => o?.offerSeq ?? o?.seq);
      assert.ok(seqs[0] === undefined || seqs[0] !== seqs[1], "rig: it is offered again, under a number of its own");
      const now = await pressed(made, k.press(action, first));
      assert.deepEqual([now.said?.ok, now.writes, await held(made)], [true, writes, 0]);
    });
  }
}

// No banner is drawn for the known one while locked, so the one before it can stand for as long as a banner does.
test("while locked, a login andvari knows is sent with a new password on the same page, and Not now comes from the banner of the one before: the unlock still asks about the known one", async () => {
  const made = await lockedWorld({ setup: ({ acct }: any) => void acct.addItem(acct.personalVaultId, KNOWN) });
  const first = await caught(made, KINDS.login.first);
  assert.equal((await made.w.page(CHANGED, TAB, SHOP))?.pending, undefined, "rig: no banner is drawn for it");
  await pressed(made, KINDS.login.press("dismiss", first));
  await unlock(made);
  assert.equal((await offerOnPage(made.w, SHOP))?.username, "alice");
});

test("while locked, a login andvari knows is sent with a new password on the same page, and Save comes from the banner of the one before: the page is told that no unlock can save that one, and the press isn't kept for the known one", async () => {
  const made = await lockedWorld({ setup: ({ acct }: any) => void acct.addItem(acct.personalVaultId, KNOWN) });
  const first = await caught(made, KINDS.login.first);
  assert.equal((await made.w.page(CHANGED, TAB, SHOP))?.pending, undefined, "rig: no banner is drawn for it");
  const { said } = await pressed(made, KINDS.login.press("save", first));
  assert.deepEqual([said?.ok, saveErrorCopy(said?.code), atRest(made)], [false, SAVE_NEEDS_UNLOCK_FIRST, {}], JSON.stringify(said));
  const before = made.server.pushes.length;
  await unlock(made);
  await settle(40);
  assert.deepEqual([made.server.pushes.length - before, (await offerOnPage(made.w, SHOP))?.username], [0, "alice"], "and the unlock asks about the known one, as without that press");
});

test("control: while locked, Save comes from the banner of the login that is held: the press is kept, and the unlock saves that login", async () => {
  const made = await lockedWorld();
  const { said } = await pressed(made, KINDS.login.press("save", await caught(made, KINDS.login.first)));
  assert.deepEqual([said?.code, Object.values(atRest(made))], ["locked", [1]]);
  const before = made.server.pushes.length;
  await unlock(made);
  await settle(200);
  assert.deepEqual([made.server.pushes.length - before, await held(made)], [1, 0]);
});

// A banner in a frame of the page isn't drawn again when the top page is asked once more.
for (const [action, does, writes] of [["dismiss", "Not now lets it go", 0], ["save", "Save saves it", 1]] as const) {
  test(`control: the unlock asks about a login again, under a new number, and on its first banner ${does}`, async () => {
    const made = await lockedWorld();
    const first = await captureWhileLocked(made.w, SHOP, "sam", "Alice-first-pw-1");
    await unlock(made);
    const again = await offerOnPage(made.w, SHOP);
    assert.ok(again !== null && again.offerSeq !== first.offerSeq, "rig: asked again, under another number");
    const now = await pressed(made, KINDS.login.press(action, first));
    assert.deepEqual([now.said?.ok, now.writes, await held(made)], [true, writes, 0]);
  });
}

test("control: a card caught while the popup saves another with its number is then asked about as that one's update, under a new number, and Not now comes from its first banner: that card goes", async () => {
  const made = await openWorld();
  const card = { ...KINDS.card.first, toolbarOnly: true };
  const view = async (): Promise<any> => (await made.w.popup({ type: "pendingCardSaveView" }))?.pending;
  await caught(made, card);
  const save = holdSave(made, true);
  const saving = made.w.popup({ type: "resolvePendingCardSave", action: "save", seq: (await view()).seq });
  await reached(() => save.came, "rig: the save is on its way");
  passTime(MIN);
  const newer = await caught(made, { ...card, fields: { ...card.fields, cardholderName: "Morgan R Quill" } });
  save.release();
  assert.equal((await saving)?.ok, true, "rig: the first one is saved");
  await settle(40);
  const now = await view();
  assert.ok(now?.update === true && now.seq !== newer?.seq, `rig: asked about as an update, under another number: ${JSON.stringify(now)}`);
  const { said } = await pressed(made, KINDS.card.press("dismiss", newer));
  assert.deepEqual([said?.ok, await held(made)], [true, 0]);
});

// ---- a login that lost its place in the tab while its Save was being carried out is asked about again, after the newer one ----

/** A page that presses only what stands on it: each frame shows one banner, the newest drawn there; a press ends it, an answer
 *  that hands back an offer is drawn in that frame (content.ts offerBanner), and the worker's own offers go to the top page. */
class Page {
  readonly made: any;
  private from: number;
  readonly banners = new Map<number, any>();
  constructor(made: any) {
    this.made = made;
    this.from = made.world.tabMessages.length;
  }
  drawOffers(): void {
    const newest = offersSince(this.made.world, this.from).at(-1);
    this.from = this.made.world.tabMessages.length;
    if (newest !== undefined) this.banners.set(0, newest);
  }
  async signIn(username: string, password: string, frame = 0): Promise<any> {
    const r = await this.made.w.page({ type: "capturedCredential", username, password }, TAB, SHOP, frame);
    this.drawOffers();
    assert.ok(r?.pending, `rig: ${username}'s banner is drawn: ${JSON.stringify(r)}`);
    this.banners.set(frame, r.pending);
    return r.pending;
  }
  async press(action: "save" | "savePersonal" | "dismiss", whose: string, frame = 0): Promise<any> {
    this.drawOffers();
    const banner = this.banners.get(frame);
    assert.equal(banner?.username, whose, `rig: ${whose}'s banner stands in frame ${frame}`);
    this.banners.delete(frame);
    const r = await this.made.w.page({ type: "resolvePendingSave", action, offerSeq: banner.offerSeq }, TAB, SHOP, frame);
    this.drawOffers();
    if (action !== "dismiss" && r?.pending !== undefined && (r.pending.vaultRefused === true || r.code === "shared_vault" || r.pending.updatesItemId !== null)) this.banners.set(frame, r.pending);
    await settle(40);
    return r;
  }
}
async function loaded(): Promise<void> {
  for (const l of (globalThis as any).chrome.tabs.onUpdated.listeners) l(TAB, { status: "complete" }, { id: TAB });
  await settle(60);
}
const popupsLogin = async (made: any): Promise<any> => (await made.w.popup({ type: "pendingSave" }))?.pending ?? null;
const savedInPopup = async (made: any): Promise<any> => made.w.popup({ type: "resolvePendingSave", action: "save", offerSeq: (await popupsLogin(made)).offerSeq });
const FRAME = 7; // a sign-in frame of the page

/** The popup's switch names the shared vault Team, whose log is then frozen. Save is pressed on sam's banner in [frame], and while
 *  it is carried out kim signs in there; the vault refuses sam's, so sam's banner is drawn again over kim's. */
async function refusedWhileNewer(frame: number): Promise<{ made: any; page: Page }> {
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
  const page = new Page(made);
  await page.signIn("sam", "Sam-new-pw-1", frame);
  const name = vaultLogRecordName(originKeyFor(made.server.origin), made.acct.userId, team);
  made.world.trusted().set(name, { ...(made.world.trusted().get(name) as object), flag: "frozen:2" });
  let free: () => void = () => {};
  let came = false;
  const freed = new Promise<void>((r) => (free = r));
  made.world.idbHold = (db: string, op: string) => (came || db !== "andvari-trusted" || !String(op).startsWith("get") ? null : ((came = true), freed));
  const saving = page.press("save", "sam", frame);
  await reached(() => came, "rig: sam's Save is being carried out");
  await page.signIn("kim", "Kim-newer-pw-2", frame);
  made.world.idbHold = null;
  free();
  assert.equal((await saving)?.code, "shared_vault", "rig: the vault refuses it");
  return { made, page };
}

for (const [action, does] of [["dismiss", "Not now there lets go nothing"], ["savePersonal", "\"Save in your personal vault instead\" there saves nothing, and the page says so"]] as const) {
  test(`a shared vault refuses a Save while a newer login is caught, whose own Save in the popup it refuses too; the older login's banner is drawn again, and ${does}: the newer one is still held`, async () => {
    const { made, page } = await refusedWhileNewer(0);
    assert.equal((await savedInPopup(made))?.code, "shared_vault", "rig: refused in the popup too");
    const n = made.server.pushes.length;
    const said = await page.press(action, "sam");
    assert.deepEqual([putsSince(made.server, n).map((p) => p.doc?.login?.username), (await popupsLogin(made))?.username ?? null], [[], "kim"], JSON.stringify(said));
    if (action === "savePersonal") assert.deepEqual([said?.ok, saveErrorCopy(said?.code)], [false, SAVE_FAILED]);
  });
}

test("the same in a sign-in frame, and the popup's switch then goes to the personal vault, so the top page asks about the newer login: Not now on the older one's banner leaves it, and its own banner saves it", async () => {
  const { made, page } = await refusedWhileNewer(FRAME);
  assert.equal((await made.w.popup({ type: "setSaveVault", vaultId: made.acct.personalVaultId })).ok, true, "rig: the switch names the personal vault");
  await settle(60);
  await page.press("dismiss", "sam", FRAME);
  const n = made.server.pushes.length;
  const said = await page.press("save", "kim");
  assert.deepEqual([said?.ok, putsSince(made.server, n).map((p) => p.doc?.login?.username)], [true, ["kim"]]);
});

test("the answer to a Save is lost, and it is pressed again on the next page; a newer login is caught while that press waits for the vault, and the popup makes its Save a question: Not now on the older login's banner leaves the newer one", async () => {
  const made = await openWorld();
  const page = new Page(made);
  await page.signIn("sam", "Sam-new-pw-1");
  const lost = loseAnswer(made);
  const first = page.press("save", "sam");
  await reached(() => lost.came, "rig: it is on its way");
  lost.release();
  assert.equal((await first)?.code, "cannot_tell", "rig: its answer is lost");
  for (const username of ["sam", "kim"]) made.acct.addItem(made.acct.personalVaultId, { type: "login", name: `Shop ${username}`, login: { username, password: `${username}-other-device-pw`, uris: [`${SHOP}/`] } });
  await loaded();
  const read = holdVaultRead(made);
  const again = page.press("save", "sam");
  await reached(() => read.asked, "rig: it waits for the vault");
  await page.signIn("kim", "Kim-newer-pw-2");
  read.release();
  await again;
  assert.equal((await savedInPopup(made))?.pending?.username, "kim", "rig: the popup asks about kim, under a new number");
  await page.press("dismiss", "sam");
  assert.equal((await popupsLogin(made))?.username, "kim");
});

test("while locked the page sends a login, whose look-up is slow, and a frame inside it sends another one: Not now on that one's banner leaves the page's own, which is the one held", async () => {
  const made = await lockedWorld();
  const area = (globalThis as any).chrome.storage.session;
  const get = area.get;
  let free: () => void = () => {};
  let came = false;
  const freed = new Promise<void>((r) => (free = r));
  area.get = (k: unknown) => {
    if (came || !JSON.stringify(k ?? null).includes("knownLogins")) return get.call(area, k);
    came = true;
    return freed.then(() => get.call(area, k));
  };
  const page = new Page(made);
  const slow = made.w.page({ type: "capturedCredential", username: "sam", password: "Sam-new-pw-1" }, TAB, SHOP);
  await reached(() => came, "rig: its look-up is slow");
  const kim = await page.signIn("kim", "Kim-newer-pw-2", FRAME);
  free();
  await slow;
  area.get = get;
  await unlock(made);
  assert.equal((await popupsLogin(made))?.username, "sam", "rig: the page's own is held");
  await pressed(made, KINDS.login.press("dismiss", kim));
  assert.equal((await popupsLogin(made))?.username, "sam");
});

// ---- what a press reaches beside the login that is held ----

for (const other of [false, true]) {
  test(`${other ? "" : "control: "}a Save pressed while locked is on its way after another lock${other ? ", and Not now comes from an older login's banner" : ""}; the site sends that login again, and the server refuses the first save: the press still stands, and the unlock saves it`, async () => {
    const made = await openWorld();
    const older = (await made.w.page({ type: "capturedCredential", username: "kim", password: "Kim-older-pw-2" }, TAB, SHOP)).pending;
    await lockAgain(made);
    const offer = (await made.w.page({ type: "capturedCredential", username: "sam", password: "Sam-new-pw-1" }, TAB, SHOP, FRAME)).pending;
    assert.equal((await made.w.page(KINDS.login.press("save", offer), TAB, SHOP, FRAME))?.code, "locked", "rig: the press is kept");
    const first = holdSave(made, false);
    await unlock(made);
    await reached(() => first.came, "rig: on its way");
    await lockAgain(made);
    if (other) await pressed(made, KINDS.login.press("dismiss", older));
    assert.ok((await made.w.page({ type: "capturedCredential", username: "sam", password: "Sam-new-pw-1" }, TAB, SHOP, FRAME))?.pending, "rig: sent again");
    first.release();
    await settle(200);
    const n = made.server.pushes.length;
    await unlock(made);
    await settle(200);
    assert.deepEqual(putsSince(made.server, n).map((p) => p.doc?.login?.username), ["sam"]);
  });
}

for (const [holds, ready] of [
  ["control: while locked, with a login held", async (made: any) => (await caught(made, KINDS.login.first))!.offerSeq!],
  ["control: while locked, with nothing held", async () => Date.now()],
  ["while locked, with nothing held and a login of that tab saved before", async (made: any) => {
    await unlock(made);
    const first = await caught(made, KINDS.login.first);
    assert.equal((await pressed(made, KINDS.login.press("save", first))).said?.ok, true, "rig: saved");
    await lockAgain(made);
    return first!.offerSeq!;
  }],
] as const) {
  test(`${holds}, a frame that caught nothing presses Save under several numbers: every answer is the same`, async () => {
    const made = await lockedWorld();
    const seq = await ready(made);
    const answers = [];
    for (const n of [seq, seq - 5_000, seq + 5_000]) answers.push(await made.w.page({ type: "resolvePendingSave", action: "save", offerSeq: n }, TAB, SHOP, 9));
    assert.deepEqual([answers[1], answers[2]], [answers[0], answers[0]]);
  });
}

// ---- the clock is set back ----

for (const where of ["page", "popup"] as const) {
  for (const [action, does, writes] of [["dismiss", "Not now lets it go", 0], ["save", "Save saves it", 1]] as const) {
    test(`control: the browser stops the worker, the clock is set back, and a page load asks about the login again: in the ${where}, ${does}`, async () => {
      const made = await openWorld();
      await caught(made, KINDS.login.first);
      await restart(made);
      passTime(-2 * MIN);
      const from = made.world.tabMessages.length;
      await loaded();
      const again = offersSince(made.world, from).at(-1);
      assert.ok(again, "rig: asked again");
      const n = made.server.pushes.length;
      const said = where === "page" ? await made.w.page(KINDS.login.press(action, again), TAB, SHOP) : await made.w.popup(KINDS.login.press(action, again));
      await settle(60);
      assert.deepEqual([said?.ok, made.server.pushes.length - n, await held(made)], [true, writes, 0]);
    });
  }
}

/** Catches [what] while the clock stands at [at]. The offer that is drawn for it. */
async function caughtAt(made: any, at: number, what: object): Promise<Offer> {
  const clock = Date.now;
  Date.now = () => at;
  try {
    return await caught(made, what);
  } finally {
    Date.now = clock;
  }
}
test("the browser stops the worker and the clock is set back, and a newer login is caught at the very time of the older one's offer: Not now on the older banner leaves the newer one", async () => {
  const made = await openWorld();
  const at = Date.now();
  const first = await caughtAt(made, at, KINDS.login.first);
  await restart(made);
  const newer = await caughtAt(made, at, KINDS.login.newer);
  await pressed(made, KINDS.login.press("dismiss", first));
  assert.equal((await popupsLogin(made))?.username, "kim", `offers ${first!.offerSeq} and ${newer!.offerSeq}`);
});

for (const [kind, k] of Object.entries(KINDS)) {
  test(`Not now lets a ${kind} go, the browser stops the worker, the clock is set back, and a newer ${kind} is caught at the very time of the older one's offer: Save on the older banner writes nothing, and the newer one is still held`, async () => {
    const made = await openWorld();
    const at = Date.now();
    const first = await caughtAt(made, at, k.first);
    assert.equal((await pressed(made, k.press("dismiss", first))).said?.ok, true, "rig: Not now");
    await restart(made);
    const newer = await caughtAt(made, at, k.newer);
    const { said, writes } = await pressed(made, k.press("save", first));
    assert.deepEqual([said?.ok, writes, await held(made)], [false, 0, 1], `offers ${JSON.stringify([first, newer])}`);
  });
}

// ---- the same login caught again, with two banners of it on show: the sign-in frame's, and the one a page load draws on the top page ----

const SAM = { type: "capturedCredential", username: "sam", password: "Sam-new-pw-1" };
/** sam signs in in the page's sign-in frame, and a page load asks about that login on the top page too. */
async function twoBanners(made: any): Promise<{ frame: Offer; top: Offer }> {
  const frame = (await made.w.page(SAM, TAB, SHOP, FRAME))?.pending;
  assert.ok(frame, "rig: its banner is drawn in the frame");
  const from = made.world.tabMessages.length;
  await loaded();
  const top = offersSince(made.world, from).at(-1);
  assert.equal(top?.username, "sam", "rig: the top page asks too");
  return { frame, top };
}

test("control: a Save pressed while locked is on its way after another lock, and the site sends that login again; Not now comes from the banner that the top page drew in between: that login goes, and the next unlock saves nothing", async () => {
  const made = await lockedWorld();
  const offer = (await made.w.page(SAM, TAB, SHOP, FRAME))?.pending;
  assert.equal((await made.w.page(KINDS.login.press("save", offer), TAB, SHOP, FRAME))?.code, "locked", "rig: the press is kept");
  const first = holdSave(made, false);
  await unlock(made);
  await reached(() => first.came, "rig: on its way");
  const from = made.world.tabMessages.length;
  await loaded();
  const top = offersSince(made.world, from).at(-1);
  assert.equal(top?.username, "sam", "rig: the top page asks meanwhile");
  await lockAgain(made);
  assert.ok((await made.w.page(SAM, TAB, SHOP, FRAME))?.pending, "rig: sent again");
  await pressed(made, KINDS.login.press("dismiss", top));
  first.release();
  await settle(200);
  const n = made.server.pushes.length;
  await unlock(made);
  await settle(200);
  assert.deepEqual([putsSince(made.server, n).map((p) => p.doc?.login?.username), await held(made)], [[], 0]);
});

for (const [action, does] of [["dismiss", "Not now lets it go"], ["save", "Save is answered with the question of now"]] as const) {
  test(`control: another device saves a login that waits here, with another password, and the site sends it again, now as an update: on the top page's banner from before, ${does}`, async () => {
    const made = await openWorld();
    const { top } = await twoBanners(made);
    made.acct.addItem(made.acct.personalVaultId, { type: "login", name: "Shop", login: { username: "sam", password: "Sam-other-device-pw", uris: [`${SHOP}/`] } });
    await made.w.alarm("resync");
    await settle(120);
    const again = (await made.w.page(SAM, TAB, SHOP, FRAME))?.pending;
    assert.ok(typeof again?.updatesItemId === "string", "rig: it's an update now");
    const { said, writes } = await pressed(made, KINDS.login.press(action, top));
    if (action === "dismiss") assert.deepEqual([said?.ok, await held(made)], [true, 0]);
    else assert.deepEqual([said?.ok, said?.pending?.updatesItemId, writes, await held(made)], [false, again.updatesItemId, 0, 1]);
  });
}

/** A card waits here, another device saves it with another expiry, and the site sends it again, so it's an update of the saved one now. The
 *  first banner's offer, and the newest one's. */
async function cardIsAnUpdateNow(made: any): Promise<{ first: Offer; again: any }> {
  const first = await caught(made, KINDS.card.first);
  made.acct.addItem(made.acct.personalVaultId, { type: "card", name: "Shop", card: { ...KINDS.card.first.fields, expYear: "2031" } });
  await made.w.alarm("resync");
  await settle(120);
  passTime(MIN);
  const again = (await caught(made, KINDS.card.first)) as any;
  assert.ok(typeof again?.updatesItemId === "string", "rig: it's an update now");
  return { first, again };
}
test("control: another device saves a card that waits here, with another expiry, and the site sends it again, now as an update: Not now on its first banner lets it go", async () => {
  const made = await openWorld();
  const { first } = await cardIsAnUpdateNow(made);
  const { said } = await pressed(made, KINDS.card.press("dismiss", first));
  assert.deepEqual([said?.ok, await held(made)], [true, 0]);
});
for (const [what, of] of [["on its first banner", (first: Offer) => first], ["that names no offer", () => null]] as const) {
  test(`another device saves a card that waits here, with another expiry, and the site sends it again, now as an update: Save ${what} writes nothing and is answered with the question of now, and Save there updates the saved card`, async () => {
    const made = await openWorld();
    const { first, again } = await cardIsAnUpdateNow(made);
    const { said, writes } = await pressed(made, KINDS.card.press("save", of(first)));
    assert.deepEqual([said?.ok, said?.offer?.updatesItemId, writes, await held(made)], [false, again.updatesItemId, 0, 1], JSON.stringify(said));
    const now = await pressed(made, KINDS.card.press("save", said.offer));
    assert.deepEqual([now.said?.ok, now.writes, await held(made)], [true, 1, 0]);
  });
}

test("Save is pressed on a login in its sign-in frame, and a newer one is caught there before the answer; Save on the top page's banner of the first gets that press's answer: one login is written, and the newer one is still held", async () => {
  const made = await openWorld();
  const { frame, top } = await twoBanners(made);
  const save = holdSave(made, true);
  const n = made.server.pushes.length;
  const first = made.w.page(KINDS.login.press("save", frame), TAB, SHOP, FRAME);
  await reached(() => save.came, "rig: the save is on its way");
  assert.ok((await made.w.page(KINDS.login.newer, TAB, SHOP, FRAME))?.pending, "rig: a newer login takes the place");
  const second = made.w.page(KINDS.login.press("save", top), TAB, SHOP);
  await settle(40);
  save.release();
  assert.deepEqual([(await first)?.ok, (await second)?.ok], [true, true]);
  await settle(60);
  assert.deepEqual([putsSince(made.server, n).map((p) => p.doc?.login?.username), (await popupsLogin(made))?.username], [["sam"], "kim"]);
});

// ---- the login (card) of the banner is in the vault by now ----

for (const [kind, k] of Object.entries(KINDS)) {
  for (const newer of [false, true]) {
    test(`a ${kind} is saved in the toolbar popup while its banner stands on the page${newer ? `, and a newer ${kind} is caught` : ""}: Save on that banner says that it's saved, and writes nothing${newer ? "; the newer one is still held" : ""}`, async () => {
      const made = await openWorld();
      const first = await caught(made, kind === "card" ? { ...k.first, toolbarOnly: false } : k.first);
      const view = (await made.w.popup({ type: kind === "card" ? "pendingCardSaveView" : "pendingSave" }))?.pending;
      const saved = await made.w.popup(kind === "card" ? { type: "resolvePendingCardSave", action: "save", seq: view?.seq } : { type: "resolvePendingSave", action: "save", offerSeq: view?.offerSeq });
      assert.equal(saved?.ok, true, `rig: saved in the popup: ${JSON.stringify(saved)}`);
      await settle(60);
      if (newer) await caught(made, k.newer);
      const { said, writes } = await pressed(made, k.press("save", first));
      assert.deepEqual([said, writes, await held(made)], [{ ok: true }, 0, newer ? 1 : 0]);
    });
  }
}

for (const waits of [true, false]) {
  test(`${waits ? "" : "control: "}the popup's Save of a sign-in frame's login is being carried out, ${waits ? "and Save is pressed in that frame too" : "Not now is pressed on the top page, and then Save in that frame"}; another login is caught on the top page before the vault refuses the first: that frame is told nothing of the other one`, async () => {
    let team = "";
    const made: any = await signedInWorld({
      setup: ({ acct }: any) => {
        team = acct.addSharedVault({ role: "writer" });
        acct.vaultNames = new Map([[team, "Team"]]);
        acct.addItem(acct.personalVaultId, { type: "login", name: "Kim's private shop", login: { username: "kim", password: "Kim-old-pw-1", uris: [`${SHOP}/`] } });
      },
    });
    await settle(80);
    made.world.tabs.set(TAB, { id: TAB, url: `${SHOP}/login`, active: true });
    assert.equal((await made.w.popup({ type: "setSaveVault", vaultId: team })).ok, true, "rig: the switch names Team");
    const { frame, top } = await twoBanners(made);
    const name = vaultLogRecordName(originKeyFor(made.server.origin), made.acct.userId, team);
    made.world.trusted().set(name, { ...(made.world.trusted().get(name) as object), flag: "frozen:2" });
    let free: () => void = () => {};
    let came = false;
    const freed = new Promise<void>((r) => (free = r));
    const seq = (await popupsLogin(made)).offerSeq;
    made.world.idbHold = (db: string, op: string) => (came || db !== "andvari-trusted" || !String(op).startsWith("get") ? null : ((came = true), freed));
    const inPopup = made.w.popup({ type: "resolvePendingSave", action: "save", offerSeq: seq });
    await reached(() => came, "rig: the popup's Save is being carried out");
    if (!waits) assert.equal((await made.w.page(KINDS.login.press("dismiss", top), TAB, SHOP))?.ok, true, "rig: let go on the top page");
    const inFrame = made.w.page(KINDS.login.press("save", frame), TAB, SHOP, FRAME);
    await settle(40);
    assert.equal((await made.w.page(KINDS.login.newer, TAB, SHOP))?.pending?.updatesItemName, "Kim's private shop", "rig: the other one is asked about on the top page");
    made.world.idbHold = null;
    free();
    assert.equal((await inPopup)?.pending?.username, "kim", "rig: the popup is handed the question that stands now");
    const said = await inFrame;
    assert.deepEqual([said?.ok, saveErrorCopy(said?.code), said?.pending], [false, SAVE_FAILED, undefined]);
  });
}

test("control: the answer to a Save is lost, and it is pressed again; the next page asks too, andvari locks, and the vault is opened again: Save on that page's banner isn't told that an unlock finishes it, and nothing of that login is held", async () => {
  const made = await openWorld();
  const { frame, top } = await twoBanners(made);
  const lost = loseAnswer(made);
  const one = made.w.page(KINDS.login.press("save", frame), TAB, SHOP, FRAME);
  await reached(() => lost.came, "rig: it is on its way");
  lost.release();
  assert.equal((await one)?.code, "cannot_tell", "rig: its answer is lost");
  const read = holdVaultRead(made);
  const again = made.w.page(KINDS.login.press("save", top), TAB, SHOP);
  await reached(() => read.asked, "rig: the second press waits for the vault");
  const from = made.world.tabMessages.length;
  await loaded();
  const next = offersSince(made.world, from).at(-1);
  assert.equal(next?.username, "sam", "rig: the next page asks too");
  await lockAgain(made);
  await unlock(made);
  const other = made.w.page(KINDS.login.press("save", next), TAB, SHOP);
  await settle(40);
  read.release();
  const [first, second] = [await again, await other];
  assert.equal(saveErrorCopy(first?.code), SAVE_CANNOT_TELL, "rig: the pressed banner says that it can't tell");
  assert.ok([SAVE_CANNOT_TELL, SAVE_FAILED].includes(saveErrorCopy(second?.code) as string), JSON.stringify(second));
  await settle(60);
  assert.equal(await held(made), 0);
});

test("Save is pressed in a sign-in frame, andvari locks, and it lands in that account's vault once another account's is open: Save on the top page's banner of that login says that it's saved in the account that was open then, as the pressed one does", async () => {
  const made = await openWorld();
  const { frame, top } = await twoBanners(made);
  const save = holdSave(made, true);
  const first = made.w.page(KINDS.login.press("save", frame), TAB, SHOP, FRAME);
  await reached(() => save.came, "rig: the save is on its way");
  await lockAgain(made);
  await unlock(made, BOB);
  save.release();
  const pressedOne = await first;
  assert.deepEqual([pressedOne?.ok, pressedOne?.otherAccount], [true, true], "rig: the pressed banner says so");
  await settle(60);
  const { said, writes } = await pressed(made, KINDS.login.press("save", top));
  assert.deepEqual([said, writes], [{ ok: true, otherAccount: true }, 0]);
});

test("control: a card is saved, and another account's vault is opened: Save on the card's banner doesn't say that it's saved", async () => {
  const made = await openWorld();
  const first = await caught(made, KINDS.card.first);
  assert.equal((await pressed(made, KINDS.card.press("save", first))).said?.ok, true, "rig: saved");
  await lockAgain(made);
  await unlock(made, BOB);
  const { said, writes } = await pressed(made, KINDS.card.press("save", first));
  assert.deepEqual([said?.ok, saveErrorCopy(said?.code), writes], [false, SAVE_FAILED, 0]);
});

for (const typed of [true, false]) {
  test(`${typed ? "" : "control: "}the answer to a login's save is lost ${typed ? "at the server's new address, typed by hand" : "at its own server"}, and a pull finds the save: Save on the banner that still stands says that it's saved, and writes nothing`, async () => {
    const made = await lockedWorld();
    await pressedWhileLocked(made);
    keepsItems(made.server, made.acct);
    if (typed) {
      serverMoves(made);
      await chooseServer(made, MOVED);
    }
    const save = loseAnswer(made);
    await unlock(made);
    await reached(() => save.came, "rig: on its way");
    save.release();
    await settle(200);
    const banner = await offerOnPage(made.w, SHOP);
    assert.ok(banner, "rig: nobody knows whether it landed, so the page asks");
    await made.w.alarm("resync");
    await settle(120);
    assert.equal(await held(made), 0, "rig: the pull found it");
    const { said, writes } = await pressed(made, KINDS.login.press("save", banner));
    assert.deepEqual([said, writes], [{ ok: true }, 0]);
  });
}

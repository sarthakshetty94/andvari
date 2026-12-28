// node --test. The Safari build adopts the andvari app's server and forgets it once the app has none (spec 03 §13: an
// account deleted in the app leaves the device as a fresh install, with nothing of the account's server). The real
// background.ts built for Safari, its native handler answered by the harness (testing/bgharness.ts).
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { nsKey, originKeyFor } from "./serverurl.ts";
import { reached, settle, World } from "./testing/bgharness.ts";
import { drawPopup } from "./testing/popupkit.ts";

(globalThis as { __ANDVARI_TARGET__?: string }).__ANDVARI_TARGET__ = "safari"; // read by buildtarget.ts at the first start()

const HOME = "https://home.example";
// The trusted store's keys (serverurl.ts SERVER_URL_KEY, device.ts LAST_EMAIL_KEY).
const KEPT_SERVER = "serverUrl";
const KEPT_EMAIL = "lastEmail";

/** A Safari worker whose app first names [HOME]; `app.url` is what the app answers from then on. */
async function adopted() {
  const wd = new World();
  const app: { url: string | null | undefined } = { url: HOME };
  wd.native = async (msg: { type: string }) => {
    if (msg.type !== "appServer") return { ok: true, type: msg.type };
    // undefined: the handler gives no answer (a timeout, no handler)
    return app.url === undefined ? undefined : { ok: true, type: "appServer", url: app.url, nativeSave: false };
  };
  const w = await wd.start();
  assert.deepEqual(await w.popup({ type: "appServer" }), { app: "set" });
  const info = await w.popup({ type: "serverInfo" });
  assert.equal(info.url, HOME, "the app's server is adopted");
  assert.equal(info.block, null);
  assert.equal(wd.trusted().get(KEPT_SERVER), HOME, "and kept");
  return { wd, w, app };
}

test("Safari: once the app says it has no server, the worker forgets the one it adopted: the kept choice and the remembered email", async () => {
  const { wd, w, app } = await adopted();
  wd.trusted().set(KEPT_EMAIL, "alice@example.com");
  app.url = null; // an account deleted in the app: the device is a fresh install, with no server
  // On the code before: { app: "none" } too, but nothing was forgotten.
  assert.deepEqual(await w.popup({ type: "appServer" }), { app: "none" });
  await settle();
  const info = await w.popup({ type: "serverInfo" });
  assert.equal(info.url, "", "no server in effect: not the deleted account's");
  assert.deepEqual(info.block, { kind: "unsettled" }, "the block a first install starts with");
  assert.equal(wd.trusted().has(KEPT_SERVER), false, "the kept choice is gone");
  assert.equal(wd.trusted().has(KEPT_EMAIL), false, "nothing names the account");
  // A new worker life starts where a first install does.
  const again = await wd.start();
  assert.equal((await again.popup({ type: "serverInfo" })).url, "");
  // The app names a server again: it is adopted as on a first install.
  app.url = HOME;
  assert.deepEqual(await again.popup({ type: "appServer" }), { app: "set" });
  assert.equal((await again.popup({ type: "serverInfo" })).url, HOME);
});

test("Safari: an app that gives no answer forgets nothing; the popup's relay of the app's \"none\" forgets as the worker's own ask does", async () => {
  const { wd, w, app } = await adopted();
  app.url = undefined; // no answer from the handler
  assert.notDeepEqual(await w.popup({ type: "appServer" }), { app: "none" });
  assert.equal((await w.popup({ type: "serverInfo" })).url, HOME, "no answer is not the app's word");
  assert.equal(wd.trusted().get(KEPT_SERVER), HOME);
  // The popup asked the app itself and relays its "none".
  assert.deepEqual(await w.popup({ type: "appServerAnswer", url: null, nativeSave: false, askedAt: Date.now() }), { app: "none" });
  const info = await w.popup({ type: "serverInfo" });
  assert.equal(info.url, "");
  assert.deepEqual(info.block, { kind: "unsettled" });
  assert.equal(wd.trusted().has(KEPT_SERVER), false);
});

// ---- a store that doesn't let everything go: the worker says so in the popup's details ----

/** A Safari worker at the app's server, started once every store of this browser had something of that server. */
async function withRecords() {
  const { wd, app } = await adopted();
  const key = originKeyFor(HOME);
  const quick = wd.idb.get("andvari-qu") ?? wd.idb.set("andvari-qu", new Map()).get("andvari-qu");
  const cokeys: Map<string, unknown> = quick.get("cokey") ?? quick.set("cokey", new Map()).get("cokey");
  wd.trusted().set(nsKey(key, "itemHomes:someone"), {});
  wd.trusted().set(nsKey(key, "answeredSaves:someone"), {});
  wd.local.set(nsKey(key, "itemHomes:someone"), {});
  wd.session.set(nsKey(key, "updateCheckedAt"), 1);
  cokeys.set(nsKey(key, "k_nonexp"), "a key");
  const w = await wd.start();
  assert.deepEqual(await w.popup({ type: "appServer" }), { app: "set" });
  /** The records that still name the server, each with its store. */
  const left = (): string[] => {
    const stores: [string, Map<string, unknown>][] = [["trusted", wd.trusted()], ["local", wd.local], ["session", wd.session], ["co-key", cokeys]];
    return stores.flatMap(([store, map]) => [...map.keys()].filter((k) => k.includes(key)).map((k) => `${store}: ${k}`));
  };
  return { wd, w, app, key, left };
}

/** The app has no server any more: what the popup's details say of it, and what is in effect after it. */
async function forgets(w: any): Promise<{ said: string | null; url: string; block: unknown }> {
  assert.deepEqual(await w.popup({ type: "appServer" }), { app: "none" });
  await settle();
  const info = await w.popup({ type: "serverInfo" });
  return { said: (await w.popup({ type: "serverDiag" })).adopt, url: info.url, block: info.block };
}

/** One of the browser's two plain stores refuses [call] wherever [asked] says so of what it's asked for. */
function refuse(store: "local" | "session", call: "get" | "remove", asked: (what: unknown) => boolean): void {
  const area = (globalThis as any).chrome.storage[store];
  const real = area[call];
  area[call] = (what: unknown) => (asked(what) ? Promise.reject(new Error("the browser refuses it")) : real.call(area, what));
}
const naming = (key: string) => (what: unknown): boolean => [what].flat().some((k) => String(k).includes(key));
const everything = (what: unknown): boolean => what === null || what === undefined;

const MAY_BE_LEFT = "the app has no server, but some of what andvari kept for the one before may still be in this browser";

/** What a store can do to the removal, which store that is, and whether a later start of the worker can read the store of what andvari trusts. */
const STORES: [string, string, (wd: any, key: string) => void, boolean?][] = [
  ["the store of what andvari trusts refuses the removal", "trusted", (wd, key) => (wd.idbFault = (db: string, op: string, k: unknown) => db === "andvari-trusted" && op === "delete" && String(k).includes(key))],
  ["the store of what andvari trusts can't be read", "trusted", (wd) => (wd.idbFault = (db: string, op: string) => db === "andvari-trusted" && op.startsWith("getAll"))],
  // The Saves counted while locked are looked for once more then, for one that was being counted meanwhile.
  ["the store of what andvari trusts can't be read any more once the removal there is through", "trusted", (wd, key) => {
    let through = false;
    wd.idbFault = (db: string, op: string, k: unknown) => {
      if (db !== "andvari-trusted") return false;
      through ||= op === "delete" && String(k).includes(key);
      return through && op.startsWith("get");
    };
  }, false],
  ["the store of the PIN's key refuses the removal", "co-key", (wd) => (wd.idbFault = (db: string, op: string) => db === "andvari-qu" && op === "delete")],
  ["the browser's local storage refuses the removal", "local", (_wd, key) => refuse("local", "remove", naming(key))],
  ["the browser's local storage can't be read", "local", () => refuse("local", "get", everything)],
  ["the browser's session storage refuses the removal", "session", (_wd, key) => refuse("session", "remove", naming(key))],
  ["the browser's session storage can't be read", "session", () => refuse("session", "get", everything)],
];
for (const [what, store, breaks] of STORES) {
  test(`Safari: the app has no server any more, and ${what}: the details say that something may be left, never that the server is forgotten`, async () => {
    const { wd, w, app, key, left } = await withRecords();
    breaks(wd, key);
    app.url = null;
    assert.deepEqual(await forgets(w), { said: MAY_BE_LEFT, url: "", block: { kind: "unsettled" } });
    assert.deepEqual(left().filter((name) => !name.startsWith(`${store}: `)), [], "what the other stores had of it is gone all the same");
  });
}

test("control: Safari: the app has no server any more, and every store takes the removal: the details say that the server is forgotten, and nothing names it", async () => {
  const { w, app, left } = await withRecords();
  assert.ok(left().length >= 5, `rig: every store has something of it: ${left().join(", ")}`);
  app.url = null;
  assert.deepEqual([await forgets(w), left()], [{ said: "forgotten: the app has no server", url: "", block: { kind: "unsettled" } }, []]);
});

// ---- and the popup says so, until it's dismissed or all of it is gone ----

const LINE = "Some of what andvari kept for a server you used before may still be in this browser.";
const NEXT = "https://next.example";

/** The popup, opened at the worker [w]: `says` is its line about a server the app had before, null once the worker has answered that there is nothing
 *  to say, undefined where the popup never asked; `dismiss` presses the line's Dismiss. `message` is what the popup's message line says over the view
 *  that offers to unlock, undefined where that view doesn't stand. */
async function opened(w: any): Promise<{ says: string | null | undefined; message: string | undefined; dismiss: () => Promise<void> }> {
  let answered = false;
  let waiting = 0;
  const worker = async (msg: any): Promise<unknown> => {
    waiting++;
    const answer = await w.popup(msg);
    waiting--;
    if (msg.type === "serverLeftovers") answered = true;
    return answer;
  };
  const p: any = await drawPopup(worker, "../popup.ts", { define: { __ANDVARI_TARGET__: JSON.stringify("safari") } });
  try {
    // The popup asks for its state last. With no server it doesn't ask, and the card stands instead.
    await p.drawnWhen(() => p.sent.some((m: any) => m.type === "status") || !p.byId("confirm-server").hidden, "the popup has its view");
    const asked = p.sent.some((m: any) => m.type === "serverLeftovers");
    if (asked) await p.drawnWhen(() => answered && waiting === 0, "the popup has the worker's answer about what may be left, and every other one");
    await p.settle(0);
    assert.deepEqual(p.errors, [], "rig: the popup loaded");
    const box = p.byId("server-leftovers");
    const press = box.children[0];
    return {
      says: !box.hidden && box.textContent !== "" ? box.textContent : asked ? null : undefined,
      message: p.byId("app-locked").hidden ? undefined : String(p.byId("msg").textContent ?? ""),
      dismiss: async () => {
        if (press === undefined) return; // it says nothing, as the case then claims
        await press.fire("click");
        await p.drawnWhen(() => box.hidden, "the line goes at once");
      },
    };
  } finally {
    p.dispose();
  }
}
/** A worker at the app's server with records in every store, of which [breaks] keeps some once the app has no server any more. */
async function keeps(breaks: (wd: any, key: string) => void) {
  const at = await withRecords();
  breaks(at.wd, at.key);
  at.app.url = null;
  assert.deepEqual(await at.w.popup({ type: "appServer" }), { app: "none" });
  await settle();
  return at;
}
/** The app has the server [url] now, and the worker uses it. */
async function uses(w: any, app: { url: string | null | undefined }, url: string): Promise<void> {
  app.url = url;
  assert.deepEqual([await w.popup({ type: "appServer" }), (await w.popup({ type: "serverInfo" })).url], [{ app: "set" }, url], "rig: the app's server is in use");
}
/** The store of what andvari trusts refuses to remove whatever [asked] says so of. */
const keepsKey = (asked: (key: string) => boolean) => (db: string, op: string, k: unknown): boolean => db === "andvari-trusted" && op === "delete" && asked(String(k));
const trustedRefuses = (wd: any, key: string): void => void (wd.idbFault = keepsKey((k) => k.includes(key)));
/** The record of what may be left, in the store of what andvari trusts. */
const NOTED = "serverLeftovers";

for (const [what, , breaks] of STORES) {
  test(`Safari: the app has no server any more, and ${what}: the popup says that something may still be here`, async () => {
    const { w } = await keeps(breaks);
    assert.equal((await opened(w)).says, LINE);
  });
}

for (const [what, , breaks, readable] of STORES) {
  if (readable === false) continue; // then a later worker can't read either what this one noted
  test(`Safari: the app has no server any more, and ${what}: the popup still says so once the worker was started again`, async () => {
    const { wd, key } = await keeps(breaks);
    const again = await wd.start();
    breaks(wd, key);
    assert.equal((await opened(again)).says, LINE);
  });
}

test("Safari: what may be left can't even be noted: the popup says so for as long as this worker lives", async () => {
  const { w } = await keeps((wd, key) => (wd.idbFault = (db: string, op: string, k: unknown) => db === "andvari-trusted" && ((op === "delete" && String(k).includes(key)) || k === NOTED)));
  assert.equal((await opened(w)).says, LINE);
});

test("Safari: no store of what andvari trusts opened at this worker's start, and later it keeps the choice made before: the details and the popup say that something may be left", async () => {
  const { wd, app } = await adopted();
  wd.idbUnavailable = true;
  const w = await wd.start();
  await uses(w, app, HOME);
  wd.idbUnavailable = false;
  wd.idbFault = keepsKey((k) => k === KEPT_SERVER);
  app.url = null;
  const { said } = await forgets(w);
  assert.deepEqual([said, (await opened(w)).says, wd.trusted().get(KEPT_SERVER)], [MAY_BE_LEFT, LINE, HOME]);
});

test("Safari: the store keeps the choice, so the server can't be forgotten: the popup says that something may still be here", async () => {
  const { w } = await keeps((wd) => (wd.idbFault = keepsKey((k) => k === KEPT_SERVER)));
  assert.equal((await opened(w)).says, LINE);
});

test("Safari: the app has another server by now: the popup still says that something may be left of the one before", async () => {
  const { w, app } = await keeps(trustedRefuses);
  app.url = NEXT;
  assert.deepEqual([(await opened(w)).says, (await w.popup({ type: "serverInfo" })).url], [LINE, NEXT]);
});

test("Safari: the line is dismissed: it isn't said again, not after a new start of the worker either", async () => {
  const { wd, w } = await keeps(trustedRefuses);
  const first = await opened(w);
  await first.dismiss();
  assert.deepEqual([first.says, (await opened(w)).says, (await opened(await wd.start())).says], [LINE, null, null]);
});

test("Safari: the line is dismissed while the server still can't be forgotten: it isn't said again at the app's next answer", async () => {
  const { w } = await keeps((wd) => (wd.idbFault = keepsKey((k) => k === KEPT_SERVER)));
  const first = await opened(w);
  await first.dismiss();
  assert.deepEqual([first.says, (await opened(w)).says], [LINE, null]);
});

test("Safari: the line is dismissed, and then another server is forgotten and all of that one goes: the line isn't said again", async () => {
  const { w, app } = await keeps(trustedRefuses);
  const first = await opened(w);
  await first.dismiss();
  await uses(w, app, NEXT);
  app.url = null;
  assert.deepEqual([first.says, (await opened(w)).says], [LINE, null]);
});

test("Safari: something may be left of two servers: one line, and one Dismiss for both", async () => {
  const { wd, w, app } = await keeps(trustedRefuses);
  await uses(w, app, NEXT);
  wd.trusted().set(nsKey(originKeyFor(NEXT), "itemHomes:someone"), {});
  wd.idbFault = keepsKey((k) => k.startsWith("ns."));
  app.url = null;
  const first = await opened(w);
  await first.dismiss();
  assert.deepEqual([first.says, (await opened(w)).says], [LINE, null]);
});

test("Safari: a Dismiss of an older line leaves the one that stands now", async () => {
  const { w } = await keeps(trustedRefuses);
  await w.popup({ type: "dismissServerLeftovers", tell: "the mark of an older line" });
  assert.equal((await opened(w)).says, LINE);
});

test("Safari: the store lets go by the popup's next opening: the rest is gone then, and nothing is said any more", async () => {
  const { wd, w, left } = await keeps(trustedRefuses);
  const before = (await opened(w)).says;
  wd.idbFault = null;
  assert.deepEqual([before, (await opened(w)).says, left(), wd.trusted().has(NOTED)], [LINE, null, [], false]);
});

test("Safari: the store lets go once the app has another server: the rest of the one before is gone at the popup's next opening", async () => {
  const { wd, w, app, left } = await keeps(trustedRefuses);
  await uses(w, app, NEXT);
  const before = left();
  wd.idbFault = null;
  assert.deepEqual([(await opened(w)).says, before.length > 0, left(), wd.trusted().has(NOTED)], [null, true, [], false]);
});

test("Safari: the store lets go after the line was dismissed: the rest goes all the same", async () => {
  const { wd, w, left } = await keeps(trustedRefuses);
  await (await opened(w)).dismiss();
  wd.idbFault = null;
  await opened(w);
  assert.deepEqual([left(), wd.trusted().has(NOTED)], [[], false]);
});

test("Safari: the worker is stopped before everything is gone: the popup's next opening removes the rest, and says nothing", async () => {
  const { wd, w, app, key, left } = await withRecords();
  let stopped = false;
  wd.idbHold = (db: string, op: string, k: unknown) => (db === "andvari-trusted" && op === "delete" && String(k).includes(key) ? ((stopped = true), new Promise(() => {})) : null);
  app.url = null;
  void w.popup({ type: "appServer" });
  await reached(() => stopped, "the removal is under way");
  const kept = left().length;
  wd.idbHold = null;
  const { says } = await opened(await wd.start());
  assert.deepEqual([kept > 0, says, left()], [true, null, []]);
});

for (const [what, refuses] of [
  ["something may be left of that one too", true],
  ["all of that one goes", false],
] as const) {
  test(`Safari: another server is forgotten while the note of an earlier one can't be read, and ${what}: the earlier one stays noted, and goes once the store allows it`, async () => {
    const { wd, key, app, left } = await keeps(trustedRefuses);
    // From this worker's start on, so that it never reads the note.
    const refused = keepsKey((k) => k.includes(key) || (refuses && k.startsWith("ns.")));
    wd.idbFault = (db: string, op: string, k: unknown) => refused(db, op, k) || (op === "get" && k === NOTED);
    const w = await wd.start();
    await uses(w, app, NEXT);
    wd.trusted().set(nsKey(originKeyFor(NEXT), "itemHomes:someone"), {});
    app.url = null;
    await forgets(w);
    const noted = JSON.stringify(wd.trusted().get(NOTED) ?? null).includes(key);
    wd.idbFault = null;
    await opened(w);
    assert.deepEqual([noted, left(), wd.trusted().has(NOTED)], [true, [], false]);
  });
}

test("control: Safari: the app has no server any more, and every store takes the removal: the popup says nothing, and nothing is noted", async () => {
  const { wd, w, left } = await keeps(() => {});
  assert.deepEqual([(await opened(w)).says, left(), wd.trusted().has(NOTED)], [null, [], false]);
});

// ---- the app names that server again: what is kept for it from then on stays ----

test("Safari: the app names the same server again: the line still stands, until it's dismissed, and nothing kept for that server goes", async () => {
  const { wd, w, app, key, left } = await keeps(trustedRefuses);
  wd.idbFault = null;
  await uses(w, app, HOME);
  wd.trusted().set(nsKey(key, "answeredSaves:someone"), { count: 1, tell: "a mark" });
  const kept = left();
  const first = await opened(w);
  await first.dismiss();
  assert.deepEqual([first.says, (await opened(w)).says, left(), kept.length > 0, wd.trusted().has(NOTED)], [LINE, null, kept, true, false]);
});

for (const [what, start] of [
  ["in the same worker", async (_wd: any, w: any) => w],
  ["once the worker was started again", async (wd: any) => await wd.start()],
] as const) {
  test(`Safari: the app names the same server again and then another one: nothing kept for the first goes, and the line still stands, ${what}`, async () => {
    const { wd, w, app, key, left } = await keeps(trustedRefuses);
    wd.idbFault = null;
    await uses(w, app, HOME);
    wd.trusted().set(nsKey(key, "answeredSaves:someone"), { count: 1, tell: "a mark" });
    await uses(w, app, NEXT);
    await settle();
    const kept = left();
    assert.deepEqual([(await opened(await start(wd, w))).says, left(), kept.length > 0], [LINE, kept, true]);
  });
}

test("Safari: the app names the same server again while the store refuses to change the note, and then another one: nothing kept for the first goes, and the line still stands", async () => {
  const { wd, w, app, key, left } = await keeps(trustedRefuses);
  wd.idbFault = (db: string, op: string, k: unknown) => db === "andvari-trusted" && op === "put" && k === NOTED;
  await uses(w, app, HOME);
  await settle();
  wd.idbFault = null;
  await opened(w); // the note is changed at the next chance
  wd.trusted().set(nsKey(key, "answeredSaves:someone"), { count: 1, tell: "a mark" });
  app.url = NEXT;
  const again = await wd.start();
  await uses(again, app, NEXT);
  const kept = left();
  assert.deepEqual([(await opened(again)).says, left(), kept.length > 0], [LINE, kept, true]);
});

test("Safari: the server couldn't be forgotten, and the app names it again and then another one: nothing kept for the first goes, and the line still stands", async () => {
  const { wd, w, app, key, left } = await keeps((wd) => (wd.idbFault = keepsKey((k) => k === KEPT_SERVER)));
  wd.idbFault = null;
  await uses(w, app, HOME);
  wd.trusted().set(nsKey(key, "answeredSaves:someone"), { count: 1, tell: "a mark" });
  await uses(w, app, NEXT);
  const kept = left();
  assert.deepEqual([(await opened(w)).says, left(), kept.length > 0], [LINE, kept, true]);
});

/** What keeps the note of a server from changing when the app names that server again, each with the worker that the app's answer then reaches. */
const changesTheNote = (db: string, op: string, k: unknown): boolean => db === "andvari-trusted" && (op === "put" || op === "delete") && k === NOTED;
const UNCHANGED: [string, (wd: any, w: any) => Promise<any>][] = [
  ["while the store refuses to change the note", async (wd, w) => ((wd.idbFault = changesTheNote), w)],
  ["while the note can't be read", async (wd) => ((wd.idbFault = (db: string, op: string, k: unknown) => db === "andvari-trusted" && op === "get" && k === NOTED), await wd.start())],
  ["and the worker is stopped before it could change the note", async (wd, w) => {
    wd.idbFault = null;
    wd.idbHold = (db: string, op: string, k: unknown) => (changesTheNote(db, op, k) ? new Promise(() => {}) : null);
    return w;
  }],
];
/** [first]'s server is named again as [breaks] has it, and once the worker was started again the app has another one: what of the first one is here
 *  before the popup is opened, what the popup says, and what is here after it. */
async function movesOn(first: Awaited<ReturnType<typeof keeps>>, breaks: (wd: any, w: any) => Promise<any>): Promise<{ kept: string[]; says: unknown; after: string[] }> {
  const { wd, w, app, key, left } = first;
  await uses(await breaks(wd, w), app, HOME);
  wd.trusted().set(nsKey(key, "answeredSaves:someone"), { count: 1, tell: "a mark" });
  await settle();
  wd.idbFault = wd.idbHold = null;
  app.url = NEXT;
  const later = await wd.start();
  await uses(later, app, NEXT);
  const kept = left();
  return { kept, says: (await opened(later)).says, after: left() };
}

for (const [what, breaks] of UNCHANGED) {
  test(`Safari: the app names the same server again ${what}, and another one once the worker was started again: nothing kept for the first goes, and the line still stands`, async () => {
    const { kept, says, after } = await movesOn(await keeps(trustedRefuses), breaks);
    assert.deepEqual([says, after, kept.length > 0], [LINE, kept, true]);
  });
}

test("Safari: the server couldn't be forgotten, the app names it again while the store refuses to change the note, and another one once the worker was started again: nothing kept for the first goes, and the line still stands", async () => {
  const { kept, says, after } = await movesOn(await keeps((wd) => (wd.idbFault = keepsKey((k) => k === KEPT_SERVER))), UNCHANGED[0]![1]);
  assert.deepEqual([says, after, kept.length > 0], [LINE, kept, true]);
});

for (const [what, breaks] of UNCHANGED) {
  test(`Safari: the line is dismissed, the app names the same server again ${what}, and once the worker was started again it has none: the popup says anew that something may still be here`, async () => {
    const { wd, w, app, key } = await keeps(trustedRefuses);
    const first = await opened(w);
    await first.dismiss();
    await uses(await breaks(wd, w), app, HOME);
    await settle();
    wd.idbHold = null;
    trustedRefuses(wd, key);
    app.url = null;
    assert.deepEqual([first.says, (await opened(await wd.start())).says], [LINE, LINE]);
  });
}

test("Safari: the line is dismissed, the app names the same server again, and later it has none: the popup says anew that something may still be here", async () => {
  const { w, app } = await keeps(trustedRefuses);
  const first = await opened(w);
  await first.dismiss();
  await uses(w, app, HOME);
  app.url = null;
  assert.deepEqual([first.says, (await opened(w)).says], [LINE, LINE]);
});

/** The store of what andvari trusts doesn't keep the choice of a server: the worker only uses it. */
const choiceRefused = (wd: any): void => void (wd.idbFault = (db: string, op: string, k: unknown) => db === "andvari-trusted" && op === "put" && k === KEPT_SERVER);

test("Safari: the app names the same server again, but the store doesn't keep that choice, and once the worker was started again the app has none: what was left of that server goes, and nothing is said", async () => {
  const { wd, w, app, left } = await keeps(trustedRefuses);
  choiceRefused(wd);
  await uses(w, app, HOME);
  await settle();
  wd.idbFault = null;
  app.url = null;
  const { says } = await opened(await wd.start());
  assert.deepEqual([says, left(), wd.trusted().has(NOTED)], [null, [], false]);
});

test("Safari: the app names the same server again, but the store doesn't keep that choice, and then another one: nothing kept for the first goes while this worker lives", async () => {
  const { wd, w, app, key, left } = await keeps(trustedRefuses);
  choiceRefused(wd);
  await uses(w, app, HOME);
  wd.trusted().set(nsKey(key, "answeredSaves:someone"), { count: 1, tell: "a mark" });
  wd.idbFault = null;
  await uses(w, app, NEXT);
  const kept = left();
  assert.deepEqual([(await opened(w)).says, left(), kept.length > 0], [LINE, kept, true]);
});

test("Safari: the line is dismissed, the app names the same server again, but the store doesn't keep that choice, and later the app has none: the popup says anew that something may still be here", async () => {
  const { wd, w, app, key } = await keeps(trustedRefuses);
  const first = await opened(w);
  await first.dismiss();
  choiceRefused(wd);
  await uses(w, app, HOME);
  await settle();
  trustedRefuses(wd, key);
  app.url = null;
  assert.deepEqual([first.says, (await opened(w)).says], [LINE, LINE]);
});

test("control: Safari: the app names a server that was never to be forgotten: nothing is stored about that", async () => {
  const { wd } = await withRecords();
  assert.deepEqual([wd.trusted().get(KEPT_SERVER), [...wd.trusted().keys()].filter((k) => k === NOTED || String(k).endsWith(".namedAgain"))], [HOME, []]);
});

test("Safari: the store keeps the choice, so the server can't be forgotten: the popup doesn't say that this extension uses the app's server", async () => {
  const { w } = await keeps((wd) => (wd.idbFault = keepsKey((k) => k === KEPT_SERVER)));
  const { says, message } = await opened(w);
  assert.deepEqual([says, message], [LINE, ""]);
});

test("Safari: the app names the same server again, and later it has none: that server is forgotten once more, all of it goes, and the line with it", async () => {
  const { wd, w, app, left } = await keeps(trustedRefuses);
  wd.idbFault = null;
  await uses(w, app, HOME);
  const before = (await opened(w)).says;
  app.url = null;
  assert.deepEqual([before, (await opened(w)).says, left(), wd.trusted().has(NOTED)], [LINE, null, [], false]);
});

test("Safari: the app has no server any more: its logins leave the popup before the worker waits for a store", async () => {
  const { wd, w, app } = await withRecords();
  const answers = wd.native;
  wd.native = async (msg: { type: string }) =>
    msg.type === "vaultOpen"
      ? { ok: true, type: "vaultOpen", state: "open", ticket: "a".repeat(64), email: "alice@example.com", items: [{ itemId: "one", name: "Bank", username: "alice", uris: ["https://bank.example"], hasTotp: false }], cards: [] }
      : answers(msg);
  assert.equal((await w.popup({ type: "appUnlock" })).ok, true, "rig: the app's vault opens");
  let waits = false;
  let goOn = (): void => {};
  const slow = new Promise<void>((r) => (goOn = r));
  wd.idbHold = (db: string) => (db === "andvari-trusted" ? ((waits = true), slow) : null);
  app.url = null;
  const forgotten = w.popup({ type: "appServer" });
  await reached(() => waits, "the worker waits for a store");
  const closed = wd.nativeLog.some((m: { type: string }) => m.type === "vaultClose");
  goOn();
  await forgotten;
  assert.equal(closed, true);
});

test("Safari: the line has the look and the place of the popup's other notices above both views, with one press at its end", () => {
  const page = (name: string): string => readFileSync(new URL(`../${name}`, import.meta.url), "utf8");
  const [html, css] = [page("popup.html"), page("popup.css")];
  const at = (id: string): number => html.indexOf(`id="${id}"`);
  const rules = (id: string): string[] => css.split("\n").filter((line) => line.includes(id)).map((line) => line.slice(line.indexOf(id)).replace(id, ""));
  assert.deepEqual(
    [html.includes('<div id="server-leftovers" class="must-change-strip grants-waiting" role="status" hidden></div>'), at("held-saves-lost") < at("server-leftovers"), at("server-leftovers") < at("locked"), at("server-leftovers") < at("unlocked"), rules("#server-leftovers").length],
    [true, true, true, true, 3],
  );
});

test("control: Safari: the store takes the note of a server only at the second time, and everything kept for that server goes: nothing of it is left here", async () => {
  let refused = false;
  const once = (db: string, op: string, k: unknown): boolean => db === "andvari-trusted" && op === "put" && k === NOTED && !refused && (refused = true);
  const { wd, left } = await keeps((wd) => (wd.idbFault = once));
  assert.deepEqual([left(), wd.trusted().has(NOTED)], [[], false]);
});

test("control: Safari: an older line is dismissed while the next server is being forgotten, and everything kept for that one goes: nothing of it is left here", async () => {
  const { wd, w, app } = await keeps(trustedRefuses);
  const older = await opened(w);
  await uses(w, app, NEXT);
  let last = false;
  let goOn = (): void => {};
  const slow = new Promise<void>((r) => (goOn = r));
  // The store that the removal comes to last.
  wd.idbHold = (db: string, op: string) => (db === "andvari-qu" && op === "delete" ? ((last = true), slow) : null);
  app.url = null;
  const forgotten = w.popup({ type: "appServer" });
  await reached(() => last, "the removal has come to its last store");
  await older.dismiss();
  goOn();
  await forgotten;
  await settle();
  assert.deepEqual([...wd.trusted().keys()].filter((k) => String(k).includes(originKeyFor(NEXT))), []);
});

test("Safari: the app has no server any more, and only the count of Saves pressed while locked can't be removed: the details and the popup say that something may be left", async () => {
  const { w, left } = await keeps((wd) => (wd.idbFault = keepsKey((k) => k.includes("answeredSaves:"))));
  assert.deepEqual([(await w.popup({ type: "serverDiag" })).adopt, (await opened(w)).says], [MAY_BE_LEFT, LINE]);
  assert.deepEqual(left().filter((name) => !name.includes("answeredSaves:")), [], "everything else is gone all the same");
});

// node --test. What the page sends when a banner is pressed: the number of the offer that very banner was drawn with, so that
// the press is for that login or card only (bannerpress.harness.test.ts). content.ts itself runs here, bundled, with the drawing
// (content-ui.ts) replaced by a recorder of what each banner was given; on a page with no host it wires nothing else.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { fileURLToPath } from "node:url";
import * as esbuild from "esbuild";
import * as E from "./errors.ts";
import type { PendingCardSave, PendingSave } from "./messages.ts";

type Drawn = { by: string; notNow: () => void; press?: () => Promise<unknown> };
const drawn: Drawn[] = [];
const sent: Record<string, unknown>[] = [];
let engine = true; // whether this engine can confirm that a banner is visible when pressed
let answer: unknown; // what the worker answers
const g = globalThis as Record<string, unknown>;
g.window = g;
g.self = g;
g.top = g;
g.location = { hostname: "" };
g.HTMLInputElement = class {
  set value(_v: string) {}
};
g.HTMLSelectElement = class {
  set selectedIndex(_n: number) {}
};
g.chrome = { runtime: { sendMessage: async (m: Record<string, unknown>) => (sent.push(m), answer) } };
g.recorded = {
  inPageActivationSupported: () => engine,
  showSaveBanner: (_p: unknown, press: () => Promise<unknown>, notNow: () => void) => void drawn.push({ by: "banner", press, notNow }),
  showCardSaveBanner: (_p: unknown, press: () => Promise<unknown>, notNow: () => void) => void drawn.push({ by: "banner", press, notNow }),
  showToolbarLine: (_kind: string, notNow: () => void) => void drawn.push({ by: "toolbar line", notNow }),
  cardOfferParts: (p: PendingCardSave) => [{ text: p.updatesItemName ?? p.cardSubtitle, hl: true }, { text: "?", hl: false }],
};

const srcDir = fileURLToPath(new URL(".", import.meta.url));
const page = readFileSync(new URL("./content.ts", import.meta.url), "utf8");
const drawing = page.slice(page.indexOf("import {"), page.indexOf('} from "./content-ui";')).split("{")[1]!.split(",").map((n) => n.trim()).filter((n) => n !== "" && !n.startsWith("type "));
const built = await esbuild.build({
  stdin: { contents: `${page}\nexport { offerBanner, offerCardBanner };\n`, resolveDir: srcDir, loader: "ts", sourcefile: "content.ts" },
  bundle: true,
  write: false,
  format: "esm",
  platform: "browser",
  logLevel: "silent",
  define: { __ANDVARI_CARDFILL__: "false", __ANDVARI_UITEST_PROVIDER__: '""' },
  plugins: [
    {
      name: "recorder",
      setup(b) {
        b.onResolve({ filter: /^\.\/content-ui$/ }, () => ({ path: "content-ui", namespace: "recorder" }));
        b.onLoad({ filter: /.*/, namespace: "recorder" }, () => ({ contents: drawing.map((n) => `export const ${n} = (...a) => globalThis.recorded.${n}?.(...a);`).join("\n") }));
      },
    },
  ],
});
const content = (await import(`data:text/javascript;base64,${Buffer.from(built.outputFiles[0]!.text).toString("base64")}`)) as { offerBanner: (p: PendingSave) => void; offerCardBanner: (p: PendingCardSave) => void };

const login = (offerSeq: number, more: Partial<PendingSave> = {}): PendingSave => ({ host: "shop.example", username: "sam", updatesItemId: null, updatesItemName: null, updatesItemUsername: null, offerSeq, ...more }) as PendingSave;
const card = (seq: number): PendingCardSave => ({ host: "shop.example", cardSubtitle: "Visa ••4448", seq });
/** The login lives in a shared vault that andvari can't change from here: a notice with one button, and Not now. */
const notice = { updatesItemId: "item", updatesItemName: "Shop", vaultName: "Family", vaultShared: true };

for (const [what, supported, offer, message] of [
  ["a login's banner", true, (n: number) => content.offerBanner(login(n)), (n: number) => ({ type: "resolvePendingSave", action: "dismiss", offerSeq: n })],
  ["the notice about a login in a shared vault", true, (n: number) => content.offerBanner(login(n, notice)), (n: number) => ({ type: "resolvePendingSave", action: "dismiss", offerSeq: n })],
  ["a login's toolbar line", false, (n: number) => content.offerBanner(login(n)), (n: number) => ({ type: "resolvePendingSave", action: "dismiss", offerSeq: n })],
  ["a card's banner", true, (n: number) => content.offerCardBanner(card(n)), (n: number) => ({ type: "resolvePendingCardSave", action: "dismiss", seq: n })],
  ["a card's toolbar line", false, (n: number) => content.offerCardBanner(card(n)), (n: number) => ({ type: "resolvePendingCardSave", action: "dismiss", seq: n })],
] as const) {
  test(`Not now on ${what} names the offer it was drawn for, also once a newer one is drawn`, () => {
    engine = supported;
    drawn.length = sent.length = 0;
    offer(41);
    offer(57);
    assert.deepEqual(drawn.map((d) => d.by), Array(2).fill(supported ? "banner" : "toolbar line"), "rig: each offer is drawn");
    for (const d of drawn) d.notNow();
    assert.deepEqual(sent, [message(41), message(57)]);
  });
}

test("the button of the notice about a login in a shared vault names its offer too", async () => {
  engine = true;
  drawn.length = sent.length = 0;
  content.offerBanner(login(41, notice));
  await drawn[0]!.press!();
  assert.deepEqual(sent, [{ type: "resolvePendingSave", action: "dismiss", offerSeq: 41 }]);
});

for (const [what, more, line] of [
  ["another account's vault is open", { otherAccount: true }, "SAVE_OTHER_ACCOUNT"],
  ["control: andvari is locked", {}, "SAVE_NEEDS_UNLOCK_FIRST"],
] as const) {
  test(`${what.startsWith("control: ") ? "control: " : ""}Save on a login's banner came too late, and ${what.replace("control: ", "")}: the page has a line of its own for that, and it stays for 20 seconds`, async () => {
    engine = true;
    drawn.length = sent.length = 0;
    content.offerBanner(login(41));
    answer = { ok: false, code: "locked_not_kept", ...more };
    const shown = (await drawn[0]!.press!()) as { ok: boolean; text: string; stayMs?: number };
    answer = undefined;
    assert.deepEqual(shown, { ok: false, text: (E as Record<string, unknown>)[line], stayMs: 20_000 });
  });
}

test("Save on a card's banner is answered with another question about that card: the page draws that one, and its Save names that one's offer", async () => {
  engine = true;
  drawn.length = sent.length = 0;
  content.offerCardBanner(card(41));
  answer = { ok: false, code: "failed", offer: { ...card(57), updatesItemId: "saved", updatesItemName: "Shop" } };
  const shown = (await drawn[0]!.press!()) as { ok: boolean; text: string };
  answer = undefined;
  assert.deepEqual([drawn.length, shown.ok, shown.text], [2, false, "Shop?"], "the banner becomes that question");
  await drawn[1]!.press!();
  assert.deepEqual(sent.map((m) => m.seq), [41, 57]);
});

for (const [what, offer, message] of [
  ["a card's banner", (n: number) => content.offerCardBanner(card(n)), (n: number) => ({ type: "resolvePendingCardSave", action: "save", seq: n })],
  ["control: a login's banner", (n: number) => content.offerBanner(login(n)), (n: number) => ({ type: "resolvePendingSave", action: "save", offerSeq: n })],
] as const) {
  test(`${what.startsWith("control: ") ? "control: " : ""}Save on ${what.replace("control: ", "")} names the offer it was drawn for, also once a newer one is drawn`, async () => {
    engine = true;
    drawn.length = sent.length = 0;
    offer(41);
    offer(57);
    for (const d of drawn) await d.press!();
    assert.deepEqual(sent, [message(41), message(57)]);
  });
}

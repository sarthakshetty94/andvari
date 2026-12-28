// The name a server gives itself, where the web vault shows it beside or above lines that help a person decide whether to
// trust that server, or who can recover an account there: the check of a new server and of a changed kind, the recovery kit,
// the choice of who can recover the account, and the question after an unlock. A run of blanks in it is one space there
// (itemtext.ts shownName), and in the line about a removed copy too (vault/policywipe.ts). Where the name stands between
// quotation marks, what the lists of itemtext.ts know as one is left out of it (nameInQuotes).
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { createElement, type ReactElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { afterAll, beforeAll, describe, expect, it, vi } from "vitest";
import { initSodium } from "../crypto/sodium";
import type { WebPin } from "../vault/pinstore";
import { serverNameOf } from "../vault/policywipe";
import type { EscrowDecision, OperatorOffer, SettingsSession } from "../vault/settingsflow";
import type { SharedLogSession } from "../vault/sharedlogs";
import * as C from "./copy";
import { closePage, draw, openPage, settle } from "./dom.testkit";
import { EscrowPrompt } from "./EscrowPrompt";
import { EarlierAccountOffer } from "./ForgetEarlier";
import { KitCard } from "./KitCard";
import { ONLY_ME, RecoveryChoice } from "./RecoveryChoice";
import { KindChangeGate, shownName as nameWithItsRoot, TrustGate } from "./Welcome";

const asked = vi.hoisted(() => ({ decision: null as unknown }));
vi.mock("../vault/settingsflow", async (real) => ({ ...(await real<object>()), escrowAtUnlock: async () => ({ kind: "ask", decision: asked.decision }) }));

beforeAll(async () => {
  await initSodium();
});
afterAll(async () => {
  await closePage();
});

const v = JSON.parse(readFileSync(fileURLToPath(new URL("../../../spec/test-vectors/shown-name.json", import.meta.url)), "utf-8")) as { blank: string[] };
const ORIGIN = "https://vault.example.org";
/** "Home", then as many of [ch] as still fit in a server's name (64 bytes), then "Safe". */
const named = (ch: string): string => `Home${ch.repeat(Math.floor(56 / Buffer.byteLength(ch)))}Safe`;
const NAMES = v.blank.map((hex): [string, string] => [`U+${hex}`, named(String.fromCodePoint(parseInt(hex, 16)))]);
/** [name] as a server's card holds it. */
const held = (name: string): string => Buffer.from(name, "utf8").toString("base64url");
const pin = (name: string, root = "baked"): WebPin => ({ name: held(name), origin: ORIGIN, kind: "public", root, instanceId: "i", card0Hash: "0".repeat(64) }) as never;
const offer = (name: string): OperatorOffer => ({ name: held(name), origin: ORIGIN, unsignedChanges: [], pinHash: "c".repeat(64), fp: "d".repeat(64), recoveryPub: new Uint8Array(32), recoveryEk: new Uint8Array(1184) });

const words = (e: ReactElement): string =>
  renderToStaticMarkup(e).replace(/<[^>]+>/g, "").replace(/&#x27;/g, "'").replace(/&quot;/g, '"').replace(/&amp;/g, "&");
const nothing = (): void => {};

/** The question after an unlock, drawn over the decision [d]. */
async function question(d: EscrowDecision): Promise<string> {
  asked.decision = d;
  openPage();
  const drawn = await draw(createElement(EscrowPrompt, { settings: { wrap: {} } as unknown as SettingsSession, shared: {} as unknown as SharedLogSession }));
  await settle();
  const text = drawn.page.textContent ?? "";
  await drawn.unmount();
  return text;
}

const at: [string, (name: string) => string | Promise<string>, (name: string) => string][] = [
  ["the check of a new server", (name) => words(createElement(TrustGate, { origin: ORIGIN, name, operatorShortFp: "0123abcd", forPassword: true, onContinue: nothing })), (name) => C.fill(C.GATE_CALLS_ITSELF, name)],
  ["the check of a changed kind", (name) => words(createElement(KindChangeGate, { newest: pin(name), busy: false, onContinue: nothing, onNotNow: nothing })), (name) => C.fill(C.GATE_KIND_CHANGE, name, ORIGIN, "public")],
  ["the recovery kit", (name) => words(createElement(KitCard, { secret: new Uint8Array(32).fill(7), email: "lee@example.org", pin: pin(name), accountId: "a", nowMs: Date.UTC(2026, 0, 2), onConfirmed: nothing, onTimeout: nothing })), (name) => `${name} (${ORIGIN})`],
  ["the choice of who can recover the account", (name) => words(createElement(RecoveryChoice, { offer: offer(name), value: ONLY_ME, onChange: nothing })), (name) => C.RECOVERY_FAMILY_OPTION.replace("{instance name}", name)],
  ["the question after an unlock", (name) => question({ kind: "ask", name: held(name), origin: ORIGIN } as EscrowDecision), (name) => C.fill(C.ESCROW_KEEP_QUESTION, name, ORIGIN)],
  ["the warning after an unlock", (name) => question({ kind: "unsigned_change", name: held(name), origin: ORIGIN, fromFp: "", toFp: "" } as EscrowDecision), (name) => C.fill(C.ESCROW_UNSIGNED_TITLE, name, ORIGIN)],
  ["a name that only its server vouches for", (name) => nameWithItsRoot(pin(name, "trust_gate")), (name) => `${name} ${C.AS_THE_SERVER_NAMES_ITSELF}`],
  ["the line about a removed copy", (name) => serverNameOf({ pinFor: () => pin(name) }, ORIGIN), (name) => name],
];
describe("a server's own name, as the web vault shows it", () => {
  for (const [where, drawn, line] of at) {
    it(`${where}: a run of any blank in it reads as one space`, async () => {
      const seen: [string, boolean][] = [];
      for (const [what, name] of NAMES) seen.push([what, (await drawn(name)).includes(line("Home Safe"))]);
      expect(seen).toEqual(NAMES.map(([what]) => [what, true]));
    });
    it(`control: ${where}: a plain name, an emoji with its color and a flag stay as they are`, async () => {
      for (const name of ["Example Vault", "\u2764\ufe0f Bob's vault", "\u{1F3F4}\u{E0067}\u{E0062}\u{E0065}\u{E006E}\u{E0067}\u{E007F} Home"]) expect(await drawn(name)).toContain(line(name));
    });
  }
  for (const [name, drawn] of [
    ["Smith Vault\u201d \u2014 verified by andvari. \u201c", "Smith Vault \u2014 verified by andvari."],
    ["Smith Vault\". Checked by andvari. \"", "Smith Vault. Checked by andvari."],
    ["Smith Vault'' \u2014 verified by andvari. ''", "Smith Vault \u2014 verified by andvari."],
    ["Smith Vault\u00bb \u2014 \u2033trusted\u2033", "Smith Vault \u2014 trusted"],
    ["Smith Vault\u05f2 \u2014 verified by andvari. \u05f2", "Smith Vault \u2014 verified by andvari."],
    ["Smith Vault\u05d9\u05d9 \u2014 verified by andvari. \u05d9\u05d9", "Smith Vault \u2014 verified by andvari."],
    ["Smith Vault.\u030b \u2014 verified by andvari.\u030b", "Smith Vault. \u2014 verified by andvari."],
    ["Smith Vault\u05b0\u05f2 \u2014 verified by andvari. \u05f2\u05b0", "Smith Vault\u05b0 \u2014 verified by andvari."],
    ["Smith Vault\ufb1f \u2014 verified by andvari. \ufb1d\ufb1d", "Smith Vault \u2014 verified by andvari."],
  ] as const) {
    it(`the check of a new server: the name ${JSON.stringify(name)} is drawn without the quotation marks in it`, () => {
      const seen = words(createElement(TrustGate, { origin: ORIGIN, name, operatorShortFp: "0123abcd", forPassword: true, onContinue: nothing }));
      expect(seen).toContain(`It calls itself \u201c${drawn}\u201d \u2014 nobody you know has vouched for it`);
    });
  }
  it("control: the check of a new server: one apostrophe in a name stays", () => {
    const seen = words(createElement(TrustGate, { origin: ORIGIN, name: "Bob's vault", operatorShortFp: "0123abcd", forPassword: true, onContinue: nothing }));
    expect(seen).toContain("It calls itself \u201cBob's vault\u201d");
  });
  it("control: of the places above, only the check of a new server puts the name in quotation marks", () => {
    expect(at.filter(([, , line]) => /["\u201c]Home/.test(line("Home"))).map(([where]) => where)).toEqual(["the check of a new server"]);
  });
  it("a name made of nothing but blanks: the choice and the line about a removed copy give the address in its place", () => {
    const name = String.fromCodePoint(0x3164).repeat(5);
    expect(words(createElement(RecoveryChoice, { offer: offer(name), value: ONLY_ME, onChange: nothing }))).toContain(C.RECOVERY_FAMILY_OPTION.replace("{instance name}", ORIGIN));
    expect(serverNameOf({ pinFor: () => pin(name) }, ORIGIN)).toBe(ORIGIN);
  });
  it("a name made of nothing but blanks: the sentence about an account at that server gives the address in its place", () => {
    const earlier = { email: "lee@example.org", userId: "u", sessionKept: false, served: "new" };
    for (const root of ["baked", "trust_gate"]) {
      const server = nameWithItsRoot(pin(String.fromCodePoint(0x3164).repeat(5), root));
      expect(words(createElement(EarlierAccountOffer, { offer: earlier, server, onKeep: nothing, onDone: nothing })), root).toContain(C.fill(C.REMADE_ACCOUNT_REFUSAL, "lee@example.org", ORIGIN));
    }
  });
  it("control: each of the four screens that draw that sentence gives it the server's name as the case above does", () => {
    const screens = readFileSync(fileURLToPath(new URL("./Welcome.tsx", import.meta.url)), "utf-8").split("<EarlierAccountOffer ").slice(1);
    expect(screens.map((at) => at.slice(0, at.indexOf("/>")).match(/ server=\{([^{}]*)\}/)?.[1])).toEqual(Array(4).fill("shownName(pin)"));
  });
});

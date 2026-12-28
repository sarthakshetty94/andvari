// node --test. The name a server gives itself, where the extension shows it beside or above lines that help a person decide
// whether to trust that server: the popup's two notices about a server's new card, and the options page's check of a new
// server. A run of blanks in it is one space there (itemtext.ts shownName). The real pages, drawn by testing/popupkit.ts.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import * as T from "./copy.ts";
import { fillApproved } from "./errors.ts";
import { drawPopup, lockedStatus, textOf } from "./testing/popupkit.ts";
import { TRUST_GATE_CARD_LINE } from "./trustgate.ts";

const v = JSON.parse(readFileSync(new URL("../../spec/test-vectors/shown-name.json", import.meta.url), "utf-8")) as { blank: string[] };
const FROM = "https://vault.example";
const TO = "https://other.example";

/** "Home", then as many of [ch] as still fit in a server's name (64 bytes), then "Safe". */
const named = (ch: string): string => `Home${ch.repeat(Math.floor(56 / Buffer.byteLength(ch)))}Safe`;
const NAMES = v.blank.map((hex): [string, string] => [`U+${hex}`, named(String.fromCodePoint(parseInt(hex, 16)))]);

/** The popup's notice about the card [n], as it is drawn. */
async function notice(n: Record<string, unknown>): Promise<string> {
  const p = await drawPopup((msg) => {
    if (msg.type === "serverInfo") return { url: FROM, trustedStore: true, block: null };
    return msg.type === "status" ? { ...lockedStatus, cardNotice: n } : undefined;
  });
  try {
    await p.drawnWhen(() => p.byId("card-notice").hidden === false, "rig: the notice stands");
    return String(p.byId("card-notice-text").textContent);
  } finally {
    p.dispose();
  }
}

/** The options page's check of the server at TO, which calls itself [name]: the line that says so, as it is drawn. */
async function check(name: string): Promise<string> {
  const p = await drawPopup((msg) => {
    if (msg.type === "serverInfo") return { url: FROM, trustedStore: true, block: null };
    if (msg.type === "status") return lockedStatus;
    if (msg.type !== "chooseServer") return undefined;
    return msg.look === true ? { ok: true, atOnce: false } : { ok: true, gate: { origin: TO, name, operatorShortFp: "", hash: "h0", switching: true } };
  }, "../options.ts");
  try {
    await p.settle();
    p.byId("server-input").value = TO;
    p.clock.now += 2_000;
    await p.byId("continue").fire("click");
    await p.drawnWhen(() => p.byId("trust-gate").hidden === false, "rig: the check stands");
    return textOf(p.byId("gate-card"));
  } finally {
    p.dispose();
  }
}

const moved = (name: string): string => fillApproved(T.SERVER_MOVED_NOTICE, name, FROM, TO);
const kind = (name: string): string => fillApproved(T.KIND_CHANGE_NOTICE, name, FROM, "public");
const calls = (name: string): string => TRUST_GATE_CARD_LINE.replace("{0}", name);
// Would catch: the marks taken out after the rule has run, so that what stood between a mark and a space parts two spaces.
test("the options page's check of a new server: quotation marks and what isn't meant to be seen, by turns with spaces in a server's name, leave one space", async () => {
  for (const between of ['"\u034f ', '"\u{E0067} ', '\u201d\ufe0f ']) {
    const name = `Home${between.repeat(8)}Safe`;
    assert.ok(Buffer.byteLength(name) <= 64, "rig: a server's name can be this long");
    const seen = (await check(name)).replace(/\p{Default_Ignorable_Code_Point}/gu, ""); // one such character stays, with the letter before it
    assert.equal(seen, calls("Home Safe"), JSON.stringify(name));
  }
});

const at: [string, (name: string) => Promise<string>, (name: string) => string][] = [
  ["the popup's notice that a server moved", (name) => notice({ kind: "move", name, from: FROM, to: TO, hash: "h1" }), moved],
  ["the popup's notice that a server is now of another kind", (name) => notice({ kind: "kind", name, origin: FROM, to: "public", hash: "h1" }), kind],
  ["the options page's check of a new server", check, calls],
];
for (const [where, drawn, line] of at) {
  test(`${where}: a server's name with a run of any blank in it reads with one space there`, async () => {
    const seen: [string, string][] = [];
    for (const [what, name] of NAMES) seen.push([what, await drawn(name)]);
    assert.deepEqual(seen, NAMES.map(([what]) => [what, line("Home Safe")]));
  });
  test(`control: ${where}: a plain name, an emoji with its color and a flag stay as they are`, async () => {
    for (const name of ["Example Vault", "\u2764\ufe0f Bob's vault", "\ud83c\udff4\udb40\udc67\udb40\udc62\udb40\udc65\udb40\udc6e\udb40\udc67\udb40\udc7f Home"]) assert.equal(await drawn(name), line(name));
  });
}

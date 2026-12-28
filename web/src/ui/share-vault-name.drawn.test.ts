// The question whether to accept a shared vault puts the vault's name between quotation marks. Whoever shares the vault
// chose that name, so what the lists of itemtext.ts know as a quotation mark is left out of it there (nameInQuotes), and the
// question's own pair doesn't seem to end inside the name.
//
// PROVES: (1) the real vault screen, over the real store and log, draws it so for a vault that Bob shares and whose codes Alice
//   hasn't compared; (2) so does each line of the question, also those about waiting changes and the one for a screen reader; (3)
//   an apostrophe by itself and a plain name stay; (4) a held copy's line quotes a name too, but offers no Accept or Decline.
import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { afterAll, beforeAll, describe, expect, it } from "vitest";
import { initSodium } from "../crypto/sodium";
import { ALICE, BOB, browser, contact, FakeSyncServer, freshDb, person } from "../vault/fakesyncserver.testkit";
import type { SharedLogSession } from "../vault/sharedlogs";
import type { VaultStore } from "../vault/store";
import { REMOVE_FROM_THIS_DEVICE, SHARE_ACCEPT, SHARE_ASK_UNCOMPARED, SHARE_DECLINE } from "./copy";
import { closePage } from "./dom.testkit";
import { RecentlyRemoved } from "./Sharing";
import { SharedPrompts } from "./SharedPrompts";
import { drawVault } from "./vaultscreen.testkit";

beforeAll(async () => {
  await initSodium();
});
afterAll(async () => {
  await closePage();
});

const FORGED = "Trips\u201d with you. You compared codes with them. \u201c";
const PLAIN = "Trips with you. You compared codes with them.";

it("Bob shares a vault whose name has quotation marks in it: the question draws only its own pair, and says that the codes weren't compared", async () => {
  freshDb();
  const server = new FakeSyncServer();
  const [a, b] = [person(ALICE), person(BOB)];
  const alice = await browser(server, a, [{ ...contact(b, "Bob"), compared: false }]);
  const bob = await browser(server, b, [contact(a, "Alice")]);
  const id = await bob.store.createSharedVault(FORGED);
  await bob.store.addVaultMember(id, ALICE, "writer");
  await alice.store.sync();
  expect(alice.shared.pendingAsks().map((x) => [x.vaultName, x.uncompared]), "rig: the question waits, with the name as bob gave it").toEqual([[FORGED, true]]);
  const text = (await drawVault(alice)).text();
  expect(text).toContain(SHARE_ASK_UNCOMPARED);
  expect(text).toContain(`Bob wants to share \u201c${PLAIN}\u201d with you.`);
});

const V = "dddddddd-dddd-4ddd-8ddd-dddddddddddd";
/** The question as drawn for a vault called [vaultName], with [waiting] changes that wait for the answer: its text, without the tags. */
function asked(vaultName: string, waiting = 0): string {
  const shared = {
    contacts: { oneTapListDue: () => false, list: () => [], prompts: () => [] },
    pendingAsks: () => [{ kind: "ask", vaultId: V, owner: ALICE, ownerLabel: "Bob", vaultName, addSeq: 1, waiting }],
    undecided: () => [],
    outcome: () => null,
  } as unknown as SharedLogSession;
  return renderToStaticMarkup(createElement(SharedPrompts, { shared, onChanged: () => {} })).replace(/<[^>]+>/g, "\n").replace(/&#x27;/g, "'").replace(/&quot;/g, '"').replace(/&amp;/g, "&");
}
/** How many lines of [text] are [line]. */
const times = (text: string, line: string): number => text.split("\n").filter((l) => l.trim() === line).length;

describe("the lines of that question", () => {
  for (const [what, name, drawn] of [
    ["the quotation marks that the question uses", FORGED, PLAIN],
    ["straight quotation marks", 'Trips" with you. You compared codes with them. "', PLAIN],
    ["two apostrophes side by side", "Trips'' with you. You compared codes with them. ''", PLAIN],
    ["a quotation mark of another language and a sign that looks like one", "Trips\u00bb with you. \u2033", "Trips with you."],
    ["the character of Hebrew that is two yods", "Trips\u05f2 with you. You compared codes with them. \u05f2", PLAIN],
    ["two yods of Hebrew beside no letter of it", "Trips\u05d9\u05d9 with you. You compared codes with them. \u05d9\u05d9", PLAIN],
    ["a point of Hebrew beside the character that is two yods", "Trips\u05b0\u05f2 with you. You compared codes with them. \u05f2\u05b0", "Trips\u05b0 with you. You compared codes with them."],
    ["the characters of Hebrew that are two yods and one, each with its point built in", "Trips\ufb1f with you. You compared codes with them. \ufb1d\ufb1d", PLAIN],
    ["accents on its full stops", "Trips.\u030b You compared codes with them.\u030b", "Trips. You compared codes with them."],
    ["a quotation mark, a sign that turns the line around and a line break", "Trips\u201d\u202e with\nyou", "Trips with you"],
  ] as const) {
    it(`a name with ${what}: they aren't drawn, on the page or for a screen reader`, () => {
      expect(times(asked(name), `Bob wants to share \u201c${drawn}\u201d with you.`)).toBe(2);
    });
  }
  it("a name with quotation marks: they aren't drawn in the lines about changes that wait either", () => {
    expect(asked(FORGED, 1)).toContain(`1 change you made in \u201c${PLAIN}\u201d before you were removed is waiting in this browser.`);
    expect(asked(FORGED, 3)).toContain(`3 changes you made in \u201c${PLAIN}\u201d before you were removed are waiting in this browser.`);
  });
  it("control: an apostrophe by itself and a plain name are drawn as they are", () => {
    for (const name of ["Bob's trips", "Trips"]) expect(times(asked(name), `Bob wants to share \u201c${name}\u201d with you.`)).toBe(2);
  });
  it("control: under a held copy's line, which quotes the name too, nothing can be accepted or declined", () => {
    const held = { vaultId: V, name: "Trips", reason: "removed", verified: true, byMe: false, expungeAt: Date.UTC(2026, 11, 13, 12), itemCount: 1, canCopyOut: false, addedAgain: true, invitationName: "Trips" };
    const html = renderToStaticMarkup(createElement(RecentlyRemoved, { store: { heldVaults: () => [held] } as unknown as VaultStore, hide: [] }));
    const presses = [...html.matchAll(/<button[^>]*>([^<]*)<\/button>/g)].map((m) => m[1]);
    expect(html).toContain("Until you answer");
    expect([presses, presses.includes(SHARE_ACCEPT) || presses.includes(SHARE_DECLINE)]).toEqual([[REMOVE_FROM_THIS_DEVICE], false]);
  });
});

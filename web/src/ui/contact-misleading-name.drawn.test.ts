// A contact chooses the name they go by. One that reads as the person who is signed in, or is the account's own address, is
// never drawn as given: andvari's words stand in its place, wherever the web names a contact.
//
// PROVES: alice's browser keeps bob as a contact under such a name, and names bob by those words (1) among the members of a
//   vault of hers, where her own row still says "You", and in the control for bob's role there, (2) among the contacts she can
//   add to a vault, (3) in the question whether to take in a vault that bob shares, and (4) in the question about a contact
//   that was made on another device. A name that doesn't read as alice's is drawn in all four, whatever stands in it: a
//   question's own slots, or what a text's replacement would read as a code. Those words are long, and so can a name be: the
//   control to choose the vault's next owner is held to the width of its card.
import { createElement } from "react";
import { afterAll, beforeAll, describe, expect, it, onTestFinished } from "vitest";
import type { ApiClient } from "../api/client";
import { initSodium } from "../crypto/sodium";
import { ALICE, BOB, type Browser, browser, contact, FakeSyncServer, freshDb, listed, person } from "../vault/fakesyncserver.testkit";
import { closePage, draw, openPage, settle } from "./dom.testkit";
import { MemberPanel } from "./Sharing";
import { drawVault } from "./vaultscreen.testkit";

beforeAll(async () => {
  await initSodium();
});
afterAll(async () => {
  await closePage();
});

const ADDRESS = "alice@example.org";
const WORDS = "a contact with a misleading name";

/** Alice owns "Family", with bob as a writer, and "Garden", which is hers alone; bob goes by [name] and offers her "Work". */
async function world(name: string): Promise<{ alice: Browser; family: string; garden: string; work: string }> {
  freshDb();
  const server = new FakeSyncServer();
  const [a, b] = [{ ...person(ALICE), address: ADDRESS }, person(BOB)];
  const alice = await browser(server, a, [contact(b, name)]);
  const bob = await browser(server, b, [contact(a, "Alice")]);
  const family = await alice.store.createSharedVault("Family");
  await alice.store.addVaultMember(family, BOB, "writer");
  const garden = await alice.store.createSharedVault("Garden");
  const work = await bob.store.createSharedVault("Work");
  await bob.store.addVaultMember(work, ALICE, "writer");
  await alice.store.sync();
  for (const id of [family, garden]) expect(listed(alice.store, id), "rig: alice's own vaults").toBe(true);
  expect(alice.shared.pendingAsks().map((x) => x.vaultId), "rig: bob's vault waits for an answer").toEqual([work]);
  return { alice, family, garden, work };
}

/** The panel of the vault [vaultId] over alice's own store; the server's member list gives bob another name. */
async function panel(alice: Browser, vaultId: string) {
  openPage();
  const client = { vaultMembers: async () => [{ userId: BOB, displayName: "Robert" }] } as unknown as ApiClient;
  const d = await draw(
    createElement(MemberPanel, {
      vault: alice.store.vaults().find((v) => v.vaultId === vaultId)!,
      store: alice.store,
      client,
      onChanged: () => {},
      onBackup: () => {},
      copying: null,
      setCopying: () => {},
      copiedNote: "",
      setCopiedNote: () => {},
      onDeletedNote: () => {},
      onMovedNote: () => {},
    }),
  );
  await settle();
  onTestFinished(() => d.unmount());
  return d.page;
}

for (const [name, says] of [["Bob", "Bob"], ["y\u200aou", "y ou"], ["You", WORDS], ["y\u043eu", WORDS], [ADDRESS, WORDS], ["alic\u0435@example.org", WORDS], [`${ADDRESS}(you)`, WORDS], ["you since May", WORDS], ["Your friend", WORDS], ["Bob, your friend", "Bob, your friend"], ["\u3164\u2800", WORDS], ["You\u00b9", WORDS], [`${ADDRESS}\u2460`, WORDS], ["Yo$`u", "Yo$`u"], ["{vault}", "{vault}"]] as const) {
  const drawn = says === WORDS ? "andvari's words" : says === name ? "that name" : "that name's shown line, which is what is judged";
  describe(`a contact who goes by ${JSON.stringify(name)} is drawn as ${drawn}`, () => {
    it("among a vault's members, and in the control for their role", async () => {
      const w = await world(name);
      const page = await panel(w.alice, w.family);
      const names = [...page.querySelectorAll(".attach-name")].map((e) => e.textContent);
      const role = [...page.querySelectorAll("select")].map((s) => s.getAttribute("aria-label")).filter((l) => l?.startsWith("Role for "));
      expect({ names, role }).toEqual({ names: ["You", says], role: [`Role for ${says}`] });
    });

    it("among the contacts she can add to a vault", async () => {
      const w = await world(name);
      const page = await panel(w.alice, w.garden);
      const radios = [...page.querySelectorAll('input[type="radio"]')].filter((r) => (r as HTMLInputElement).value === BOB || r.closest("label")?.textContent?.includes(says));
      expect(radios.map((r) => r.closest("label")?.querySelector(".attach-name, .member-line-name")?.textContent)).toEqual([says]);
    });

    it("in the question whether to take in a vault they share", async () => {
      const w = await world(name);
      const screen = await drawVault(w.alice);
      expect(screen.text()).toContain(`${says} wants to share “Work” with you.`);
    });

    it("in the question about a contact that was made on another device", async () => {
      const w = await world(name);
      w.alice.shared.currency.drop(BOB);
      w.alice.shared.currency.setSessionHow("registered"); // a browser that made the account asks about each contact by itself
      const screen = await drawVault(w.alice);
      expect({ asked: screen.text().includes(`${says} was added as a contact on another of your devices.`), listed: w.alice.shared.contacts.list().map((c) => c.labelText) }).toEqual({ asked: true, listed: [says] });
    });
  });
}

it("the control to choose a vault's next owner is held to the width of its card, however long a name in it is", async () => {
  const w = await world("You");
  const page = await panel(w.alice, w.family);
  const control = page.querySelector('select[aria-label="Make someone else the owner"]') as HTMLSelectElement;
  expect(control.options.length, "rig: somebody can be chosen").toBeGreaterThan(1);
  expect({ maxWidth: control.style.maxWidth, textOverflow: control.style.textOverflow }).toEqual({ maxWidth: "100%", textOverflow: "ellipsis" });
});

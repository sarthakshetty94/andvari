// Who owns a vault, in the Sharing list and in the list of what a backup holds: a contact chooses the name they go by, so it
// stands in quotes there, as in the vault pickers, and never reads as the page's own words.
//
// PROVES: bob, a contact, shares "Work" with alice under each of these names, and carol, whom she isn't connected with,
//   shares "Garden". In both lists the line of bob's vault gives that name in quotes, without what the lists of itemtext.ts
//   know as a quotation mark, or andvari's words without quotes where that name reads as alice. Carol's says the fixed words,
//   and alice's own "Yours". And in the backup's list a vault goes by its whole name, with what tells two alike apart after
//   it. Nothing of a name is drawn outside its own box there (styles.css).
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { createElement } from "react";
import { afterAll, beforeAll, describe, expect, it } from "vitest";
import { initSodium } from "../crypto/sodium";
import { buttonNamed, click, closePage, draw, openPage, settle } from "./dom.testkit";
import { ExportPanel } from "./ExportPanel";
import { type VaultRow, world } from "./vaultpicker.testkit";

beforeAll(async () => {
  await initSodium();
});
afterAll(async () => {
  await closePage();
});

const VAULTS: readonly VaultRow[] = [{ by: "alice", name: "Family" }, { by: "bob", name: "Work" }, { by: "carol", name: "Garden" }];
type Lists = Record<"Sharing" | "backup", Map<string, string>>;

/** The owner's line of each vault in both lists, by the vault's name as it is drawn there. */
async function drawn(bob: string, vaults: readonly VaultRow[] = VAULTS): Promise<Lists> {
  const w = await world(vaults, true, bob);
  await click(buttonNamed(w.screen.page, "Sharing"));
  await settle();
  const sharing = new Map([...w.screen.page.querySelectorAll(".list .item.static")].map((r) => [r.querySelector(".name")?.textContent ?? "", r.querySelector(".sub.owner")?.textContent ?? ""]));
  await w.screen.unmount();
  openPage();
  const d = await draw(createElement(ExportPanel, { mode: "backup", account: w.alice.account, store: w.alice.store, policy: null, onClose: () => {}, onLock: () => {} } as never));
  await settle();
  const backup = new Map([...d.page.querySelectorAll(".export-vault")].map((r) => [(r.querySelector(".attach-title")?.textContent ?? "").replace("Shared: ", ""), r.querySelector(".attach-sub")?.textContent ?? ""]));
  await d.unmount();
  return { Sharing: sharing, backup };
}

describe("whose a vault is, in the Sharing list and the backup list", () => {
  for (const [bob, line] of [
    ["Bob", "Owned by your contact “Bob”"],
    ["Bob, your friend", "Owned by your contact “Bob, your friend”"],
    ["you since May", "Owned by a contact with a misleading name"],
    ["this account", "Owned by your contact “this account”"],
    ["Bob\u2019\u2019, not \u2018\u2018Eve", "Owned by your contact “Bob, not Eve”"],
    ["someone you're not connected with", "Owned by your contact “someone you're not connected with”"],
    ["You", "Owned by a contact with a misleading name"],
  ] as const) {
    it(`a contact who goes by ${JSON.stringify(bob)}: their vault's line says ${line}, in both`, async () => {
      const lists = await drawn(bob);
      const says = (vault: string) => [lists.Sharing.get(vault), lists.backup.get(vault)];
      expect({ his: says("Work"), hers: says("Family"), strangers: says("Garden") }).toEqual({
        his: [line, line],
        hers: ["Yours", "Yours"],
        strangers: ["Owned by someone you're not connected with", "Owned by someone you're not connected with"],
      });
    });
  }

  const START = "Everything we need for the house and the garden in the summer of ";
  it("in the backup's list two of the person's vaults whose names start with the same 60 characters are drawn with their whole names", async () => {
    const names = [`${START}2026`, `${START}2027`];
    const { backup } = await drawn("Bob", names.map((name) => ({ by: "alice", name })));
    expect([...backup.keys()].filter((name) => name.startsWith("Everything")).sort()).toEqual(names);
  });

  it("in the backup's list two vaults with one long name say which of the two each is, after the whole name", async () => {
    const { backup } = await drawn("Bob", [{ by: "alice", name: `${START}2026` }, { by: "bob", name: `${START}2026` }]);
    expect([...backup.keys()].filter((name) => name.startsWith("Everything")).sort()).toEqual([1, 2].map((n) => `${START}2026 (${n} of 2 with this name)`));
  });

  it("nothing of a vault's name is drawn outside its own box in the backup's list, and the name wraps", () => {
    const css = readFileSync(fileURLToPath(new URL("./styles.css", import.meta.url)), "utf8");
    const rules = [...css.matchAll(/^\.attach-name\.two-line\.export-vault \.attach-title \{([^}]*)\}$/gm)].map((m) => m[1]);
    expect(rules.length).toBe(1);
    expect(rules[0]).toMatch(/(^|[ ;])overflow: hidden;/);
    expect(rules[0]).toMatch(/(^|[ ;])white-space: normal;/);
  });
});

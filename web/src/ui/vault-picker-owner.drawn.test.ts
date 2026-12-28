// Where a vault is chosen (for a new item, a move, a copy, an import), the page says whose the vault is, in words that no
// vault's name can push out of sight or be taken for.
//
// PROVES: alice has her personal vault and two shared ones; bob, a contact, shares "Work" with her; carol, whom she isn't
//   connected with, shares "Garden" and a vault whose name is 200 letters long and begins "Family", a middle dot, "Yours".
//   In each of the four places: (1) an option is the vault's name, a long one cut at 60 letters, with no owner's words;
//   (2) the open list has one group for each owner's line, alice's own first with her personal vault at its head, and a
//   contact's name stands in quotes there; (3) the line under the control is the owner's line of the vault that is chosen,
//   whole, and it is the control's description, a status, and one element before and after a choice; (4) while no vault is chosen the control names none and the
//   line is empty; (5) names that start the same say when each vault was made, and names the cut leaves the same say
//   their place. For a move or a copy the picker has a row of its own. While a move, a copy or an import runs, the
//   control is greyed and the line keeps its words. The page is the real vault screen (vaultpicker.testkit.ts).
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { afterAll, beforeAll, describe, expect, it, vi } from "vitest";
import { initSodium } from "../crypto/sodium";
import type { VaultInfo, VaultStore } from "../vault/store";
import { buttonNamed, click, closePage, settle } from "./dom.testkit";
import { Editor } from "./Vault";
import { madeWhen } from "./vaultlabel";
import { ADDRESS, choose, HOME, lineOf, listOf, openPicker, picker, PLACES, pressOf, type VaultRow, world } from "./vaultpicker.testkit";

beforeAll(async () => {
  await initSodium();
});
afterAll(async () => {
  await closePage();
});

const YOURS = "Yours";
const BOBS = "Owned by your contact “Bob”";
const STRANGERS = "Owned by someone you're not connected with";
const POSING = `Family \u00b7 Yours for the house, ${"the garden and the boat, ".repeat(8)}`.slice(0, 200);
const VAULTS: readonly VaultRow[] = [{ by: "alice", name: "Family" }, { by: "bob", name: "Work" }, { by: "carol", name: POSING }, { by: "carol", name: "Garden" }];

/** Two names of one start (their first 24 letters), and two that differ only after their first 60. */
const LAKE = ["Holiday house by the lake, bills", "Holiday house by the lake, keys"] as const;
const LONG = ["bills", "keys"].map((w) => `Everything we keep for the summer house, its garden and the boat: ${w}`) as [string, string];
const MADE = [Date.UTC(2026, 10, 3, 12, 5), Date.UTC(2026, 10, 9, 18, 40)] as const;

/** [name] as an option holds it: its first 60 letters and an ellipsis. */
const cut = (name: string): string => `${name.slice(0, 60).trimEnd()}\u2026`;
const dated = (name: string, at: number): string => `Shared: ${name} (made ${madeWhen(at)})`;
const placed = (shown: string, place: number, of: number): string => `Shared: ${shown} (${place} of ${of} with this name)`;
const textIn = (select: HTMLSelectElement, vaultId: string) => [...select.querySelectorAll("option")].find((o) => o.value === vaultId)?.textContent;

for (const where of PLACES) {
  const moved = where === "a move" || where === "a copy";
  describe(`the vault picker of ${where}`, () => {
    it("an option is the vault's name, a long one cut at 60 letters, with no owner's words", async () => {
      const w = await world(VAULTS);
      const select = await openPicker(w.screen, where);
      expect([POSING, "Garden", "Work", "Family", "Personal"].map((n) => textIn(select, w.id(n)))).toEqual([`Shared: ${cut(POSING)}`, "Shared: Garden", "Shared: Work", "Shared: Family", "Personal"]);
    });

    it("the open list has one group for each owner: her own first, the personal vault at its head, then the contact's, then the strangers'", async () => {
      const w = await world(VAULTS);
      const select = await openPicker(w.screen, where);
      expect(listOf(select).map((g) => [g.label, g.options.map((o) => w.name(o.value))])).toEqual([
        [YOURS, ["Personal", ...(moved ? [] : [HOME]), "Family"]],
        [BOBS, ["Work"]],
        [STRANGERS, [POSING, "Garden"]],
      ]);
    });

    it("the line under the control says, whole, whose the chosen vault is: the control's description, a status, one element throughout", async () => {
      const w = await world(VAULTS);
      const select = await openPicker(w.screen, where);
      const line = lineOf(select);
      const says: Record<string, string | null | undefined> = { "at the start": line?.textContent };
      for (const name of [POSING, "Work", "Garden", "Family"]) {
        await choose(w.screen, picker(w.screen, where), w.id(name));
        const now = picker(w.screen, where);
        says[name] = now.value === w.id(name) ? lineOf(now)?.textContent : "the rig: not chosen";
      }
      expect({ says, role: line?.getAttribute("role"), under: line !== null && select.nextElementSibling === line, oneElement: line !== null && lineOf(picker(w.screen, where)) === line }).toEqual({
        says: { "at the start": YOURS, [POSING]: STRANGERS, Work: BOBS, Garden: STRANGERS, Family: YOURS },
        role: "status",
        under: true,
        oneElement: true,
      });
    });

    it("while no vault is chosen, the control names none and the line is there, empty; the next choice fills it", async () => {
      // A new item starts with none where the server lists no personal vault. Elsewhere the chosen vault is taken away.
      const w = await world(VAULTS, where !== "a new item");
      let select = await openPicker(w.screen, where);
      if (where !== "a new item") {
        await choose(w.screen, select, w.id(POSING));
        await w.takenOut(POSING);
        select = picker(w.screen, where);
      }
      const line = lineOf(select);
      const none = { value: select.value, control: [...select.querySelectorAll("option")].find((o) => o.selected)?.textContent, line: line?.textContent, role: line?.getAttribute("role") };
      await choose(w.screen, select, w.id("Work"));
      const next = lineOf(picker(w.screen, where));
      expect({ none, next: next?.textContent, oneElement: line !== null && next === line }).toEqual({
        none: { value: "", control: where === "an import" ? "\u2014" : "Choose a vault for this item.", line: "", role: "status" },
        next: BOBS,
        oneElement: true,
      });
    });

    it("names that start the same say when each vault was made; names the cut leaves the same say their place", async () => {
      const w = await world([
        { by: "alice", name: LAKE[0], at: MADE[0] },
        { by: "carol", name: LAKE[1], at: MADE[1] },
        { by: "alice", name: LONG[0] },
        { by: "carol", name: LONG[1] },
      ]);
      const select = await openPicker(w.screen, where);
      const first = w.id(LONG[0]) < w.id(LONG[1]) ? 0 : 1;
      expect([...LAKE, ...LONG].map((n) => textIn(select, w.id(n)))).toEqual([
        dated(LAKE[0], MADE[0]),
        dated(LAKE[1], MADE[1]),
        placed(cut(LONG[0]), first === 0 ? 1 : 2, 2),
        placed(cut(LONG[1]), first === 1 ? 1 : 2, 2),
      ]);
    });

    if (where === "a new item") return;

    it("while it runs, the control is greyed and the line under it keeps its words", async () => {
      const w = await world(VAULTS);
      await choose(w.screen, await openPicker(w.screen, where), w.id(POSING));
      // The store's answer never comes, so the page stays as it is while it waits.
      const waits = () => new Promise<never>(() => {});
      Object.assign(w.alice.store, { runGesture: waits, importDocs: waits });
      await click(pressOf(w.screen, where));
      const select = picker(w.screen, where);
      expect({ greyed: select.disabled, line: lineOf(select)?.textContent }).toEqual({ greyed: true, line: STRANGERS });
    });

    if (where === "an import") return;

    it("the picker has a row of its own, as wide as the page gives it; the presses stand in one row below", async () => {
      const w = await world(VAULTS);
      const select = await openPicker(w.screen, where);
      const row = pressOf(w.screen, where).parentElement!;
      expect({ shared: row.contains(select), width: select.style.width, cancelBeside: buttonNamed(row, "Cancel").parentElement === row, below: (select.compareDocumentPosition(row) & 4) === 4 }).toEqual({ shared: false, width: "", cancelBeside: true, below: true });
    });

    it("once the chosen vault is taken away, the press waits for another choice", async () => {
      const w = await world(VAULTS);
      await choose(w.screen, await openPicker(w.screen, where), w.id(POSING));
      const waits = () => pressOf(w.screen, where).disabled;
      const before = waits();
      await w.takenOut(POSING);
      const none = waits();
      await choose(w.screen, picker(w.screen, where), w.id("Work"));
      expect({ before, none, after: waits() }).toEqual({ before: false, none: true, after: false });
    });
  });
}

describe("a vault picker where little is left to choose from", () => {
  for (const bob of ["you", "You", "yours", "yourself", "y\u043eu", "\u0443ou", ADDRESS, ADDRESS.replace("example", "\u0435xample"), `${ADDRESS}(you)`, ADDRESS.replace(".", "\ua4f8"), "you\ua4f8", "Your friend", "\u3164\u2800"]) {
    it(`a contact who goes by ${JSON.stringify(bob)} is named by andvari's words, without quotes: over their group and under the control`, async () => {
      const w = await world([{ by: "bob", name: "Family" }, { by: "carol", name: "Garden" }], true, bob);
      await choose(w.screen, await openPicker(w.screen, "a new item"), w.id("Family"));
      const select = picker(w.screen, "a new item");
      const line = "Owned by a contact with a misleading name";
      expect([listOf(select).map((g) => g.label), lineOf(select)?.textContent]).toEqual([[YOURS, line, STRANGERS], line]);
    });
  }

  it("a contact who goes by the page's words for a stranger, or with quotation marks of their own, is named in quotes and has a group of their own", async () => {
    for (const [bob, line] of [["someone you're not connected with", "Owned by your contact “someone you're not connected with”"], ["Bob” (yours) “", "Owned by your contact “Bob (yours)”"], ["Bob\u2019\u2019, not \u2018\u2018Eve", "Owned by your contact “Bob, not Eve”"], ["Bob\u275e, not \u275dEve", "Owned by your contact “Bob, not Eve”"]] as const) {
      const w = await world([{ by: "bob", name: "Family" }, { by: "carol", name: "Garden" }], true, bob);
      await choose(w.screen, await openPicker(w.screen, "a new item"), w.id("Family"));
      const select = picker(w.screen, "a new item");
      expect([listOf(select).map((g) => g.label), lineOf(select)?.textContent]).toEqual([[YOURS, line, STRANGERS], line]);
    }
  });

  it("a contact whose name is nothing but quotation marks is still called a contact, by the page's words", async () => {
    const w = await world([{ by: "bob", name: "Family" }], true, "”\u0022＂");
    await choose(w.screen, await openPicker(w.screen, "a new item"), w.id("Family"));
    expect(lineOf(picker(w.screen, "a new item"))?.textContent).toBe("Owned by a contact with a misleading name");
  });

  it("a move and a copy open on a vault of her own, also where a stranger's stands first; where only a stranger's is offered none is chosen, and the press waits for a choice", async () => {
    const seen = [];
    for (const where of ["a move", "a copy"] as const) {
      const both = await world([{ by: "carol", name: " Cabin" }, { by: "alice", name: "Cabin" }], false);
      const first = await openPicker(both.screen, where);
      seen.push([where, first.value === both.id("Cabin"), lineOf(first)?.textContent, pressOf(both.screen, where).disabled]);
      const one = await world([{ by: "carol", name: "Family" }], false);
      const select = await openPicker(one.screen, where);
      const before = [select.value, lineOf(select)?.textContent, pressOf(one.screen, where).disabled];
      await choose(one.screen, select, one.id("Family"));
      seen.push([where, before, lineOf(select)?.textContent, pressOf(one.screen, where).disabled]);
    }
    expect(seen).toEqual((["a move", "a copy"] as const).flatMap((where) => [[where, true, YOURS, false], [where, ["", "", true], STRANGERS, false]]));
  });

  it("the only vault offered to a new item is a stranger's: once it is chosen, the picker and its line are still there", async () => {
    const w = await world([{ by: "carol", name: "Family" }], false);
    w.homeClosed();
    await choose(w.screen, await openPicker(w.screen, "a new item"), w.id("Family"));
    const select = picker(w.screen, "a new item");
    expect([textIn(select, w.id("Family")), select.value === w.id("Family"), lineOf(select)?.textContent]).toEqual(["Shared: Family", true, STRANGERS]);
  });

  for (const [left, close] of [["several vaults are", false], ["only the personal vault is", true]] as const) {
    it(`an import's vault can only be read from now on, and ${left} left to choose: none is chosen, the page says why, and the press waits for a choice`, async () => {
      const w = await world([{ by: "carol", name: "Family" }]);
      if (close) w.homeClosed();
      await choose(w.screen, await openPicker(w.screen, "an import"), w.id("Family"));
      const before = pressOf(w.screen, "an import").disabled;
      await w.readsOnly("Family");
      const select = picker(w.screen, "an import");
      const now = [select.value, lineOf(select)?.textContent, w.screen.text().includes("That vault isn't available anymore"), pressOf(w.screen, "an import").disabled];
      await choose(w.screen, select, w.id("Personal"));
      expect([before, now, pressOf(w.screen, "an import").disabled]).toEqual([false, ["", "", true, true], false]);
    });
  }
});

describe("an import whose vault can only be read once it has started", () => {
  /** An import into carol's "Family" whose push ends as [push] says; then the vault can only be read. */
  async function started(push: () => Promise<never>, renamed = false) {
    const w = await world([{ by: "carol", name: "Family" }]);
    await choose(w.screen, await openPicker(w.screen, "an import"), w.id("Family"));
    let pushes = 0;
    Object.assign(w.alice.store, { importDocs: () => (pushes++, push()) });
    await click(pressOf(w.screen, "an import"));
    await settle();
    if (renamed) await w.renamed("Family", "Holidays");
    await w.readsOnly("Family");
    const select = picker(w.screen, "an import");
    const seen = { chosen: textIn(select, select.value), greyed: select.disabled, line: lineOf(select)?.textContent, asksForAnother: w.screen.text().includes("Pick another destination") };
    return { seen, pushes: () => pushes, screen: w.screen };
  }
  const KEPT = { chosen: "Shared: Family", greyed: true, line: STRANGERS, asksForAnother: false };

  it("while it runs, the picker still says which vault it goes to and whose that is, and nobody is asked for another", async () => {
    expect((await started(() => new Promise<never>(() => {}))).seen).toEqual(KEPT);
  });

  it("where the vault was given another name in the meantime, the picker says that one", async () => {
    expect((await started(() => new Promise<never>(() => {}), true)).seen).toEqual({ ...KEPT, chosen: "Shared: Holidays" });
  });

  it("after it was cut off too, and Retry is for that vault again", async () => {
    const w = await started(() => Promise.reject(new TypeError("cut off")));
    expect({ seen: w.seen, pushes: w.pushes() }).toEqual({ seen: KEPT, pushes: 1 });
    await click(buttonNamed(w.screen.page, "Retry"));
    await settle();
    expect(w.pushes()).toBe(2);
  });
});

describe("what tells two names apart in an option", () => {
  /** The new item's picker over a store that lists [vaults], their ids in this order: each option's text. */
  function options(vaults: readonly { name: string; createdAt?: number }[]): string[] {
    const all = vaults.map((v, i) => ({ vaultId: `${i}0000000-0000-4000-8000-000000000000`, type: "shared", role: "writer", ...v }) as VaultInfo);
    const store = { vaults: () => all } as unknown as VaultStore;
    const html = renderToStaticMarkup(createElement(Editor, { initial: { type: "login", name: "" }, policy: null, vaultChoices: all, ownsTarget: () => true, onSave: async () => {}, onCancel: () => {}, store }));
    return [...html.matchAll(/<option value="[^"]+"[^>]*>([^<]*)<\/option>/g)].map((m) => m[1]!.replace(/&#x27;/g, "'"));
  }

  it("names that start the same say when each was made only where that is known for all; nothing says that they are one name", () => {
    const [bills, keys] = LAKE;
    expect([
      options([{ name: bills, createdAt: MADE[0] }, { name: keys, createdAt: MADE[1] }]),
      options([{ name: bills, createdAt: MADE[0] }, { name: keys }]),
    ]).toEqual([
      [dated(bills, MADE[0]), dated(keys, MADE[1])],
      [`Shared: ${bills}`, `Shared: ${keys}`],
    ]);
  });

  it("one name written with characters that aren't seen or read the same: each option shows it clean and says when the vault was made", () => {
    for (const other of ["Family\u200b", "Family\u00a0", "Family\u200f", "\u2066Family\u2069"]) {
      expect(options([{ name: "Family", createdAt: MADE[0] }, { name: other, createdAt: MADE[1] }]), JSON.stringify(other)).toEqual([dated("Family", MADE[0]), dated("Family", MADE[1])]);
    }
    expect(options([{ name: "Family", createdAt: MADE[0] }, { name: "\uff26amily", createdAt: MADE[1] }])).toEqual([dated("Family", MADE[0]), dated("\uff26amily", MADE[1])]);
    expect(options([{ name: "Fam\u200bily\u202e", createdAt: MADE[0] }, { name: "Work", createdAt: MADE[1] }])).toEqual(["Shared: Family", "Shared: Work"]);
  });

  it("many vaults whose names start the same: their made times are worked out a few times each, not once for every other vault", () => {
    const many = Array.from({ length: 60 }, (_, i) => ({ name: `${LAKE[0]} ${i}`, createdAt: MADE[0] + i * 60_000 }));
    const formats = vi.spyOn(Date.prototype, "toLocaleString");
    try {
      const texts = options(many);
      expect([texts.length, new Set(texts).size, formats.mock.calls.length <= 5 * many.length], String(formats.mock.calls.length)).toEqual([60, 60, true]);
    } finally {
      formats.mockRestore();
    }
  });

  it("a long name, the same name with an unseen character in it (which moves the cut), and one the cut leaves the same: each says its place among all three", () => {
    const unseen = LONG[0].replace("Every", "Every\u034f");
    const third = `${unseen.slice(0, 60)}rest`;
    expect(options([{ name: LONG[0] }, { name: unseen }, { name: third }])).toEqual([placed(cut(LONG[0]), 1, 3), placed(cut(unseen), 2, 3), placed(cut(third), 3, 3)]);
  });
});

describe("the pickers in the stylesheet", () => {
  const css = readFileSync(fileURLToPath(new URL("./styles.css", import.meta.url)), "utf8").split("\n");
  /** The rule at the outer level whose selector is [selector], on its one line. */
  const rule = (selector: string): string => css.filter((l) => l.startsWith(`${selector} {`)).join("\n");

  it("the owner's line wraps and is never cut, in an ink contrast.test.ts checks, and no other rule touches it; a long name is cut at the control's edge", () => {
    expect({ line: rule(".vault-owner-line"), rules: css.filter((l) => l.includes(".vault-owner-line")).length, control: rule(".vault-pick") }).toEqual({
      line: ".vault-owner-line { margin-top: 6px; font-size: 13px; color: var(--ink-dim); overflow-wrap: anywhere; }",
      rules: 1,
      control: ".vault-pick { min-width: 0; text-overflow: ellipsis; }",
    });
  });

  it("a long name doesn't widen the vault filter above the list: it is cut at the control's edge", () => {
    const filter = rule(".listctl select");
    expect({ widest: filter.includes("max-width: min(100%, 22em);"), cut: filter.includes("text-overflow: ellipsis;") }).toEqual({ widest: true, cut: true });
  });
});

// spec/test-vectors/shown-name.json, the file the extension checks too: a name another person chose is one line, and a run
// of what a font draws as a blank is one space in it, so no run of blanks can push the line under it out of sight.
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";
import * as itemtext from "./itemtext";

const repo = fileURLToPath(new URL("../../../", import.meta.url));
const v = JSON.parse(readFileSync(repo + "spec/test-vectors/shown-name.json", "utf-8")) as {
  blank: string[];
  unseen: string[];
  cases: { what: string; name: string; shown: string }[];
  self: string[];
  looks: Record<string, string[]>;
  signs: string[];
  quotes: string[];
  apostrophes: string[];
  misleading: { address: string; cases: { what: string; name: string; address?: string; self: boolean }[] };
  quoted: { what: string; name: string; shown: string }[];
};
const { nameFold, shownName } = itemtext;
/** The code points of a list of ranges ("FE00-FE0F") and single ones. */
const pointsOf = (list: string[]): number[] =>
  list.flatMap((r) => {
    const [from, to] = r.split("-").map((h) => parseInt(h, 16));
    return Array.from({ length: (to ?? from!) - from! + 1 }, (_, i) => from! + i);
  });

describe("shown-name.json: a name as it is drawn", () => {
  it("the list of blanks is the fixture's, no more and no fewer", () => {
    expect(itemtext.BLANK?.map((c) => c.toString(16).toUpperCase().padStart(4, "0"))).toEqual(v.blank);
  });

  it("what draws nothing stays with the letter it follows, and is dropped after a space and at the start", () => {
    const wrong = pointsOf(v.unseen).filter((c) => {
      const ch = String.fromCodePoint(c);
      return shownName(`${ch}Family${ch} ${ch} ${ch}${ch}name${ch}`) !== `Family${ch} name${ch}`;
    });
    expect(wrong.map((c) => c.toString(16))).toEqual([]);
  });

  for (const hex of v.blank) {
    const ch = String.fromCodePoint(parseInt(hex, 16));
    it(`a run of U+${hex} is one space in the name, and nothing at its end`, () => {
      expect(shownName(`Personal${ch.repeat(17)}Yours${ch.repeat(300)}`)).toBe("Personal Yours");
    });
    it(`a name with U+${hex} is compared as it is drawn`, () => {
      expect(nameFold(`Fam${ch}ily`)).toBe(nameFold("Fam ily"));
      expect(nameFold(`${ch}Family${ch}`)).toBe(nameFold("Family"));
    });
  }

  for (const c of v.cases) it(c.what, () => expect(shownName(c.name)).toBe(c.shown));

  it("the extension's copy of itemtext.ts is this one, byte for byte", () => {
    expect(readFileSync(repo + "extension/src/itemtext.ts", "utf-8")).toBe(readFileSync(repo + "web/src/ui/itemtext.ts", "utf-8"));
  });

  // The file is read as the web vault starts, and Safari can't read such a pattern before 16.4: nothing would start there.
  it("no pattern in it looks behind", () => {
    expect(readFileSync(repo + "web/src/ui/itemtext.ts", "utf-8")).not.toMatch(/\(\?<[!=]/);
  });
});

describe("shown-name.json: a contact's name that reads as the person who is signed in", () => {
  /** Read by name, so that each case below fails for itself where the rule isn't there. */
  const rule = itemtext as {
    SELF_WORDS?: readonly string[];
    LOOKS?: Readonly<Record<string, readonly number[]>>;
    SIGNS?: readonly number[];
    QUOTES?: readonly number[];
    APOSTROPHES?: readonly number[];
    readsAsSelf?: (name: string, address: string) => boolean;
    nameInQuotes?: (text: string, max?: number) => string;
  };
  const hex = (list?: readonly number[]) => list?.map((c) => c.toString(16).toUpperCase().padStart(4, "0"));

  it("the words and the lists of look-alikes are the fixture's, no more and no fewer", () => {
    expect(rule.SELF_WORDS).toEqual(v.self);
    expect(rule.LOOKS && Object.fromEntries(Object.entries(rule.LOOKS).map(([letter, list]) => [letter, hex(list)]))).toEqual(v.looks);
    expect({ signs: hex(rule.SIGNS), quotes: hex(rule.QUOTES), apostrophes: hex(rule.APOSTROPHES) }).toEqual({ signs: v.signs, quotes: v.quotes, apostrophes: v.apostrophes });
  });

  for (const c of v.misleading.cases) it(`${c.what}: ${c.self ? "reads as the person" : "is another's name"}`, () => expect(rule.readsAsSelf?.(c.name, c.address ?? v.misleading.address)).toBe(c.self));

  it("with no address known, the words still count and no address does", () => {
    expect([rule.readsAsSelf?.("you", ""), rule.readsAsSelf?.("eve@example.org", ""), rule.readsAsSelf?.("@", "")]).toEqual([true, false, false]);
  });

  for (const c of v.quoted) it(`between quotation marks, ${c.what}`, () => expect(rule.nameInQuotes?.(c.name)).toBe(c.shown));
});

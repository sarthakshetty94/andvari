// node --test. spec/test-vectors/shown-name.json, the file the web vault checks too: a name another person chose is one
// line, and a run of what a font draws as a blank is one space in it, so no run of blanks can push the line under it out
// of sight.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import * as T from "./copy.ts";
import * as itemtext from "./itemtext.ts";
import { rowLines } from "./savevault.ts";

const v = JSON.parse(readFileSync(new URL("../../spec/test-vectors/shown-name.json", import.meta.url), "utf-8")) as {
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

test("the list of blanks is the fixture's, no more and no fewer", () => {
  const list = (itemtext as { BLANK?: readonly number[] }).BLANK;
  assert.deepEqual(list?.map((c) => c.toString(16).toUpperCase().padStart(4, "0")), v.blank);
});

/** The tag characters, with which the flags of England, Scotland and Wales are spelled. */
const isTag = (c: number): boolean => c >= 0xe0000 && c <= 0xe007f;
const isFormat = (c: number): boolean => /\p{Cf}/u.test(String.fromCodePoint(c));
const every = Array.from({ length: 0x110000 }, (_, c) => c);
test("control: what isn't meant to be seen is the fixture's list: Unicode's default-ignorable characters, less the blanks and the format characters that are always dropped", () => {
  const blank = pointsOf(v.blank);
  const all = every.filter((c) => /\p{Default_Ignorable_Code_Point}/u.test(String.fromCodePoint(c)));
  assert.deepEqual(pointsOf(v.unseen), all.filter((c) => !blank.includes(c) && !(isFormat(c) && !isTag(c))));
});
test("a format character goes wherever it stands, whatever its plane; only a tag character stays, with the letter it follows", () => {
  const drawn = every.filter(isFormat).map((c): [number, string] => [c, shownName(`Fam${String.fromCodePoint(c)}ily ${String.fromCodePoint(c)} name`)]);
  assert.deepEqual(drawn.filter(([c, name]) => name !== (isTag(c) ? `Fam${String.fromCodePoint(c)}ily name` : "Family name")).map(([c]) => c.toString(16)), []);
});
test("what draws nothing stays with the letter it follows, and is dropped after a space and at the start", () => {
  const wrong = pointsOf(v.unseen).filter((c) => {
    const ch = String.fromCodePoint(c);
    return shownName(`${ch}Family${ch} ${ch} ${ch}${ch}name${ch}`) !== `Family${ch} name${ch}`;
  });
  assert.deepEqual(wrong.map((c) => c.toString(16)), []);
});

for (const hex of v.blank) {
  const ch = String.fromCodePoint(parseInt(hex, 16));
  test(`a run of U+${hex} is one space in the name, and nothing at its end`, () => {
    assert.equal(shownName(`Personal${ch.repeat(17)}Yours${ch.repeat(300)}`), "Personal Yours");
  });
  test(`a name with U+${hex} is compared as it is drawn`, () => {
    assert.equal(nameFold(`Fam${ch}ily`), nameFold("Fam ily"));
    assert.equal(nameFold(`${ch}Family${ch}`), nameFold("Family"));
  });
  test(`${["115F", "1160", "3164", "FFA0"].includes(hex) ? "control: " : ""}two rows whose names differ only in a U+${hex} at the end are told apart`, () => {
    const a = { vaultId: "vault-a", personal: false, name: "Family", reason: "writer" as const };
    const b = { vaultId: "vault-b", personal: false, name: `Family${ch}`, reason: "writer" as const };
    assert.notEqual(rowLines(a, [a, b]).second, rowLines(b, [a, b]).second);
    assert.notEqual(rowLines(a, [a, b]).second, T.VAULT_ROW_WRITER);
  });
}

for (const c of v.cases) test(c.what, () => assert.equal(shownName(c.name), c.shown));

// A contact's name that reads as the person who is signed in. Read by name, so that each case fails for itself where the rule isn't there.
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
test("the words for oneself and the lists of look-alikes are the fixture's, no more and no fewer", () => {
  assert.deepEqual(rule.SELF_WORDS, v.self);
  assert.deepEqual(rule.LOOKS && Object.fromEntries(Object.entries(rule.LOOKS).map(([letter, list]) => [letter, hex(list)])), v.looks);
  assert.deepEqual({ signs: hex(rule.SIGNS), quotes: hex(rule.QUOTES), apostrophes: hex(rule.APOSTROPHES) }, { signs: v.signs, quotes: v.quotes, apostrophes: v.apostrophes });
});
for (const c of v.misleading.cases) test(`${c.what}: ${c.self ? "reads as the person" : "is another's name"}`, () => assert.equal(rule.readsAsSelf?.(c.name, c.address ?? v.misleading.address), c.self));
for (const c of v.quoted) test(`between quotation marks, ${c.what}`, () => assert.equal(rule.nameInQuotes?.(c.name), c.shown));

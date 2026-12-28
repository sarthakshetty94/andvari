// A name another person chose, as it is shown. The web keeps this file at web/src/ui/itemtext.ts and the extension at
// extension/src/itemtext.ts; the two files are the same byte for byte, with no imports, so that each package uses its own
// copy and both show and compare a name by one rule.

/** How much of a name is shown, in UTF-16 units; a longer one is cut there, and an ellipsis follows. */
export const LABEL_MAX_CHARS = 200;

/** White space, the line and paragraph separators (Unicode Zs, Zl, Zp) and control characters (Cc): each run
 *  becomes one space. */
const SPACE = /[\p{Zs}\p{Zl}\p{Zp}\p{Cc}]/u;
/** Characters that some fonts draw as an empty space with a width of its own, though Unicode doesn't class them as spaces:
 *  the four Hangul fillers, the Khitan filler, the blank Braille pattern, the object replacement character, the two blank
 *  hieroglyphs, the null notehead, and five places among the Hebrew letters that Unicode leaves unassigned. Each run becomes
 *  one space, as white space does. Every copy of this list is checked against the one in spec/test-vectors/shown-name.json. */
export const BLANK: readonly number[] = [0x115f, 0x1160, 0x2800, 0x3164, 0xfb37, 0xfb3d, 0xfb3f, 0xfb42, 0xfb45, 0xffa0, 0xfffc, 0x13441, 0x13442, 0x16fe4, 0x1d159];
/** Format characters (Cf): the direction embeddings, overrides, isolates and marks, zero-width spaces and joiners,
 *  the word joiner, the byte order mark, the soft hyphen. Dropped, except for a tag character that follows anything but a
 *  space: the flags of England, Scotland and Wales are spelled with those. */
const FORMAT = /\p{Cf}/u;
/** Not meant to be seen, whatever its class: a variation selector, a tag character, the combining grapheme joiner. It stays
 *  with the character before it; after a space, or at the start, it is dropped. */
const UNSEEN = /\p{Default_Ignorable_Code_Point}/u;

const isTag = (c: number): boolean => c >= 0xe0000 && c <= 0xe007f;
const isHigh = (c: number): boolean => c >= 0xd800 && c <= 0xdbff;
const isLow = (c: number): boolean => c >= 0xdc00 && c <= 0xdfff;

/** The ellipsis that ends a cut name (U+2026), as core writes it. */
const ELLIPSIS = String.fromCharCode(0x2026);

/**
 * [text] as one safe line: each run of control characters, white space, line and paragraph separators and what a font
 * draws as a blank ({@link BLANK}) becomes one space, none at the start or the end; format characters are dropped, except
 * for a tag character that follows anything but a space; what isn't meant to be seen ({@link UNSEEN}) is dropped at the
 * start and after a space, where it would part two spaces that are then drawn as one wide gap; a lone surrogate half is
 * dropped; a line longer than [max] UTF-16 units is cut there, never inside a surrogate pair, trimmed, and an ellipsis
 * follows. So a name cannot reverse what follows it, break the line it is in, or push the rest out of sight with blanks. A
 * long name can still take several lines: keeping the line under it in sight is up to the place that draws it. Only what is
 * shown changes: the name as written stays as it is everywhere else.
 */
export function shownName(text: string, max: number = LABEL_MAX_CHARS): string {
  let out = "";
  let lastSpace = true;
  let cut = false;
  let i = 0;
  while (i < text.length) {
    const c = text.codePointAt(i)!;
    const ch = String.fromCodePoint(c);
    i += ch.length;
    if (isHigh(c) || isLow(c)) {
      // A lone surrogate half is not a character: dropped, so no cut ever splits a pair into one.
    } else if (SPACE.test(ch) || BLANK.includes(c)) {
      if (!lastSpace) {
        out += " ";
        lastSpace = true;
      }
    } else if (!(lastSpace && UNSEEN.test(ch)) && (isTag(c) || !FORMAT.test(ch))) {
      out += ch;
      lastSpace = false;
    }
    if (out.length > max) {
      cut = true;
      break;
    }
  }
  if (!cut) return out.replace(/ +$/, "");
  let end = max;
  if (end > 0 && isHigh(out.charCodeAt(end - 1))) end--;
  return out.slice(0, end).replace(/ +$/, "") + ELLIPSIS;
}

/**
 * [text] as two names are compared: its shown line, NFKC-folded, with every character a screen draws as nothing taken
 * out (default-ignorable and format characters, by code point, so those outside the first plane too: a combining
 * grapheme joiner, a variation selector, a tag character), each run of spaces as one, trimmed and in lower case. Two
 * names with the same fold read as one name on the screen, so a list shows each with something that tells them apart.
 */
export function nameFold(text: string): string {
  return shownName(text)
    .normalize("NFKC")
    .replace(/[\p{Default_Ignorable_Code_Point}\p{Cf}]/gu, "")
    .replace(/\s+/gu, " ")
    .trim()
    .toLowerCase();
}

/** What a person calls themselves on their own screen, andvari's own "You" and "Yours" among it. Not "mine": andvari never
 *  says it, and Mine is a given name. */
export const SELF_WORDS: readonly string[] = ["you", "your", "yours", "yourself", "me", "myself"];
/**
 * Characters that are drawn as a letter a-z or its capital, or as a digit, by that letter or digit: from Unicode's
 * confusables (UTS #39), with the Latin small capitals, the letters in brackets, in a filled circle or in a box, the letters that
 * spell flags, and an o, an e and a y with a stroke. An i, an l, a 1 and an upright stroke are one letter here, and so are an o and
 * a 0. Every copy of the lists here is checked against the ones in spec/test-vectors/shown-name.json. No list has every
 * look-alike: the line that says who owns a vault says itself that the name is a contact's.
 */
export const LOOKS: Readonly<Record<string, readonly number[]>> = {
  2: [0x1a7, 0x3e8, 0x10c7, 0x14bf, 0x1616, 0x1cb7, 0xa644, 0xa6ef, 0xa75a],
  3: [
    0x1b7, 0x21c, 0x417, 0x4e0, 0x545, 0x969, 0xae9, 0x1702, 0x1c95, 0x2c9c, 0x2cc4, 0x2ccc, 0xa76a, 0xa7ab, 0x118ca, 0x16f3b,
    0x1d206,
  ],
  4: [0x13ce, 0xab9e, 0x118af, 0x16e82],
  5: [0x1bc, 0x118bb],
  6: [0x3ec, 0x431, 0x13ee, 0x2cd2, 0x2cd3, 0x2cdc, 0xa543, 0xabbe, 0x118d5],
  7: [0x172a, 0x1c84, 0x104d2, 0x118c6, 0x16e8a, 0x1d1fe, 0x1d212],
  8: [0x222, 0x223, 0x9ea, 0xa6a, 0xb03, 0xa589, 0x1031a, 0x11445, 0x169fe, 0x1e8cb],
  9: [0x9ed, 0xa67, 0xb68, 0xd6d, 0x2cca, 0x2ccb, 0xa76e, 0xa76f, 0x118ac, 0x118cc, 0x118d6, 0x169c1, 0x1e2f2],
  a: [
    0x251, 0x391, 0x3b1, 0x410, 0x430, 0x13aa, 0x15c5, 0x1d00, 0x237a, 0x249c, 0xa4ee, 0xab64, 0xab7a, 0x102a0, 0x16f40,
    0x1df5a, 0x1df6a, 0x1f110, 0x1f150, 0x1f170, 0x1f1e6,
  ],
  b: [
    0x184, 0x299, 0x392, 0x412, 0x42c, 0x432, 0x7d5, 0x13cf, 0x13f4, 0x13fc, 0x1472, 0x15af, 0x15f7, 0x249d, 0x2c82, 0x2c83,
    0xa4d0, 0xa557, 0xa7b4, 0x10282, 0x102a1, 0x10301, 0x1031c, 0x16eb6, 0x1d207, 0x1f111, 0x1f151, 0x1f171, 0x1f1e7,
  ],
  c: [
    0x3f2, 0x3f9, 0x421, 0x441, 0x1004, 0x105a, 0x13df, 0x1c83, 0x1d04, 0x249e, 0x2ca4, 0x2ca5, 0xa4da, 0xabaf, 0x102a2,
    0x10302, 0x10415, 0x1043d, 0x1051b, 0x118e9, 0x118f2, 0x1d134, 0x1f112, 0x1f152, 0x1f172, 0x1f1e8, 0x1f74c,
  ],
  d: [
    0x501, 0x13a0, 0x13e7, 0x146f, 0x15de, 0x15ea, 0x1d05, 0x249f, 0xa4d2, 0xa4d3, 0xab70, 0x1018b, 0x1f113, 0x1f153, 0x1f173,
    0x1f1e9,
  ],
  e: [
    0x246, 0x247, 0x395, 0x415, 0x435, 0x4bd, 0x13ac, 0x1d07, 0x212e, 0x22ff, 0x24a0, 0x2d39, 0xa4f0, 0xa5cb, 0xab32, 0xab7c,
    0x10286, 0x118a6, 0x118ae, 0x1df81, 0x1f114, 0x1f154, 0x1f174, 0x1f1ea,
  ],
  f: [
    0x192, 0x284, 0x3dc, 0x584, 0x7d3, 0x15b4, 0x1e9d, 0x24a1, 0xa4dd, 0xa730, 0xa798, 0xa799, 0xab35, 0x1017e, 0x10287,
    0x102a5, 0x10525, 0x118a2, 0x118c2, 0x1d213, 0x1f115, 0x1f155, 0x1f175, 0x1f1eb,
  ],
  g: [
    0x18d, 0x261, 0x262, 0x50c, 0x50d, 0x581, 0x13c0, 0x13f3, 0x13fb, 0x1d83, 0x24a2, 0xa4d6, 0xab90, 0x1f116, 0x1f156,
    0x1f176, 0x1f1ec,
  ],
  h: [
    0x29c, 0x397, 0x41d, 0x43d, 0x4ba, 0x4bb, 0x570, 0x10b9, 0x13bb, 0x13c2, 0x157c, 0x24a3, 0x2c8e, 0x2c8f, 0xa4e7, 0xab8b,
    0x102cf, 0x1f117, 0x1f157, 0x1f177, 0x1f1ed,
  ],
  j: [
    0x237, 0x37f, 0x3f3, 0x408, 0x458, 0x575, 0x13ab, 0x148d, 0x1d0a, 0x24a5, 0xa4d9, 0xa7b2, 0xab7b, 0x1f119, 0x1f159,
    0x1f179, 0x1f1ef,
  ],
  k: [
    0x138, 0x39a, 0x3ba, 0x41a, 0x43a, 0x13e6, 0x16d5, 0x1d0b, 0x24a6, 0x2c94, 0x2c95, 0xa4d7, 0xabb6, 0x10518, 0x1f11a,
    0x1f15a, 0x1f17a, 0x1f1f0,
  ],
  l: [
    0x31, 0x49, 0x69, 0x7c, 0xa1, 0x130, 0x131, 0x196, 0x1c0, 0x269, 0x26a, 0x29f, 0x399, 0x3b9, 0x406, 0x456, 0x4c0, 0x4cf,
    0x582, 0x5c0, 0x5d5, 0x5df, 0x627, 0x661, 0x6f1, 0x7ca, 0x964, 0x104a, 0x13a5, 0x13de, 0x14aa, 0x16c1, 0x16d0, 0x21bf,
    0x2223, 0x2373, 0x23fd, 0x24a4, 0x24a7, 0x2502, 0x2503, 0x2c92, 0x2c93, 0x2cd0, 0x2cd1, 0x2d4a, 0x2d4f, 0xa4e1, 0xa4f2,
    0xa56f, 0xa647, 0xa781, 0xa7ae, 0xa7fe, 0xa830, 0xa8ce, 0xaa5d, 0xab75, 0xabae, 0xfe31, 0x1028a, 0x10309, 0x10320, 0x1041b,
    0x10443, 0x1050e, 0x10526, 0x10926, 0x10c3e, 0x10ca5, 0x10cfa, 0x11047, 0x110c0, 0x11141, 0x111c5, 0x113d4, 0x1144b,
    0x115c5, 0x11641, 0x118a3, 0x118b2, 0x118c3, 0x11c41, 0x11dda, 0x11de1, 0x16d63, 0x16eaa, 0x16f16, 0x16f28, 0x1d100,
    0x1d22a, 0x1d377, 0x1e141, 0x1e8c7, 0x1ed01, 0x1f118, 0x1f11b, 0x1f158, 0x1f15b, 0x1f178, 0x1f17b, 0x1f1ee, 0x1f1f1,
  ],
  m: [
    0x28d, 0x39c, 0x3fa, 0x3fb, 0x41c, 0x43c, 0x560, 0x13b7, 0x15f0, 0x16d6, 0x1d0d, 0x24a8, 0x2c98, 0x2c99, 0xa4df, 0xab87,
    0x102b0, 0x10311, 0x10c21, 0x11700, 0x118e3, 0x1f11c, 0x1f15c, 0x1f17c, 0x1f1f2,
  ],
  n: [0x274, 0x39d, 0x578, 0x57c, 0x24a9, 0x2c9a, 0x2c9b, 0xa4e0, 0x10513, 0x11abe, 0x1f11d, 0x1f15d, 0x1f17d, 0x1f1f3],
  o: [
    0x30, 0xd8, 0xf8, 0x19f, 0x275, 0x39f, 0x3bf, 0x3c3, 0x3ed, 0x41e, 0x43e, 0x4e8, 0x4e9, 0x555, 0x585, 0x5e1, 0x647, 0x665,
    0x6be, 0x6c1, 0x6d5, 0x6f5, 0x7c0, 0x7cb, 0x840, 0x966, 0x9e6, 0xa66, 0xae6, 0xb20, 0xb66, 0xbe6, 0xc02, 0xc66, 0xc82,
    0xce6, 0xd02, 0xd20, 0xd66, 0xd82, 0xe50, 0xed0, 0x101d, 0x1040, 0x10ff, 0x110b, 0x11bc, 0x12d0, 0x17e0, 0x1a45, 0x1a80,
    0x1a90, 0x1bea, 0x1c82, 0x1cbf, 0x1d0f, 0x1d11, 0x24aa, 0x2c9e, 0x2c9f, 0x2d54, 0x3007, 0xa4f3, 0xab3d, 0x10292, 0x102ab,
    0x1030f, 0x10404, 0x1042c, 0x104c2, 0x104ea, 0x10516, 0x1092c, 0x10c17, 0x10d07, 0x11124, 0x11302, 0x114d0, 0x118b5,
    0x118c8, 0x118d7, 0x118e0, 0x11de0, 0x16ae9, 0x1e140, 0x1e2f0, 0x1f11e, 0x1f15e, 0x1f17e, 0x1f1f4,
  ],
  p: [
    0xfe, 0x1bf, 0x3a1, 0x3c1, 0x3f8, 0x420, 0x440, 0x13e2, 0x146d, 0x1d18, 0x1d29, 0x2374, 0x24ab, 0x2ca2, 0x2ca3, 0x2cce,
    0x2ccf, 0xa4d1, 0xabb2, 0x10295, 0x1f11f, 0x1f15f, 0x1f17f, 0x1f1f5,
  ],
  q: [0x51a, 0x51b, 0x563, 0x566, 0x24ac, 0x2d55, 0xa7af, 0x1f120, 0x1f160, 0x1f180, 0x1f1f6],
  r: [
    0x1a6, 0x24c, 0x280, 0x433, 0x13a1, 0x13d2, 0x1587, 0x1d26, 0x24ad, 0x2c85, 0xa4e3, 0xab47, 0xab48, 0xab71, 0xab81, 0xaba2,
    0x104b4, 0x16a19, 0x16f35, 0x1d216, 0x1f121, 0x1f161, 0x1f181, 0x1f1f7,
  ],
  s: [
    0x1bd, 0x405, 0x455, 0x54f, 0xd1f, 0x10bd, 0x10fd, 0x13d5, 0x13da, 0x1cbd, 0x24ae, 0xa4e2, 0xa576, 0xa731, 0xabaa, 0x10296,
    0x10420, 0x10448, 0x118c1, 0x16ad6, 0x16f3a, 0x1f122, 0x1f162, 0x1f182, 0x1f1f8,
  ],
  t: [
    0x3a4, 0x3c4, 0x422, 0x442, 0x7e0, 0x13a2, 0x1d1b, 0x22a4, 0x24af, 0x27d9, 0x2ca6, 0x2ca7, 0x3112, 0x4e05, 0xa4d4, 0xa50b,
    0xa68d, 0xab72, 0x10297, 0x102b1, 0x10315, 0x118bc, 0x16f0a, 0x1d373, 0x1f123, 0x1f163, 0x1f183, 0x1f1f9, 0x1f768,
  ],
  u: [
    0x28b, 0x3c5, 0x54d, 0x57d, 0x1200, 0x144c, 0x1d1c, 0x222a, 0x22c3, 0x24b0, 0xa4f4, 0xa79f, 0xab4e, 0xab52, 0x104ce,
    0x104f6, 0x118b8, 0x118d8, 0x16f42, 0x1f124, 0x1f164, 0x1f184, 0x1f1fa,
  ],
  v: [
    0x3bd, 0x474, 0x475, 0x5d8, 0x667, 0x6f7, 0x13d9, 0x142f, 0x1d20, 0x2228, 0x22c1, 0x24b1, 0x2d38, 0xa4e6, 0xa6df, 0xaba9,
    0x1051d, 0x10c1f, 0x11706, 0x118a0, 0x118c0, 0x16f08, 0x1cefc, 0x1d20d, 0x1e145, 0x1f125, 0x1f165, 0x1f185, 0x1f1fb,
  ],
  w: [
    0x26f, 0x448, 0x461, 0x51c, 0x51d, 0x561, 0x13b3, 0x13d4, 0x1d21, 0x24b2, 0x29e2, 0x2cbd, 0xa4ea, 0xa7fa, 0xab83, 0xaba4,
    0x1170a, 0x1170e, 0x1170f, 0x118e6, 0x118ef, 0x1d20c, 0x1df7d, 0x1f126, 0x1f166, 0x1f186, 0x1f1fc,
  ],
  x: [
    0xd7, 0x3a7, 0x425, 0x445, 0x1541, 0x157d, 0x166d, 0x166e, 0x16b7, 0x1763, 0x1bec, 0x1cf5, 0x24b3, 0x2573, 0x292b, 0x292c,
    0x2a2f, 0x2cac, 0x2d5d, 0xa4eb, 0xa7b3, 0x10290, 0x102b4, 0x10317, 0x10322, 0x10527, 0x10c13, 0x10c82, 0x10cc2, 0x10cfc,
    0x118ec, 0x1f127, 0x1f167, 0x1f187, 0x1f1fd,
  ],
  y: [
    0x24e, 0x24f, 0x263, 0x28f, 0x3a5, 0x3b3, 0x423, 0x443, 0x4ae, 0x4af, 0x7cc, 0x10e7, 0x13a9, 0x13bd, 0x1d8c, 0x1eff,
    0x24b4, 0x2ca8, 0x2ca9, 0x311a, 0x4e2b, 0xa4ec, 0xab5a, 0x102b2, 0x10c20, 0x118a4, 0x118c4, 0x118dc, 0x16f43, 0x1f128,
    0x1f168, 0x1f188, 0x1f1fe,
  ],
  z: [
    0x396, 0x10cd, 0x13c3, 0x1d22, 0x24b5, 0x2c6b, 0x2c6c, 0x2c8c, 0x2c8d, 0x2d2d, 0xa4dc, 0xa6c9, 0xab93, 0x102f5, 0x10507,
    0x118a9, 0x118e5, 0x11abc, 0x1f129, 0x1f169, 0x1f189, 0x1f1ff,
  ],
};
/** Letters and digits that are drawn as a sign, such as a full stop, a dash, an exclamation mark or an apostrophe (from the same
 *  table, and a few more): where a name is read, they are signs. */
export const SIGNS: readonly number[] = [
  0x1c3, 0x241, 0x242, 0x294, 0x2b9, 0x2ba, 0x2bb, 0x2bc, 0x2bd, 0x2be, 0x2bf, 0x2c6, 0x2c8, 0x2ca, 0x2cb, 0x2d0, 0x2d1, 0x2ee, 0x374, 0x586, 0x5d9,
  0x5f2, 0x640, 0x660, 0x6f0, 0x7f4, 0x7f5, 0x7fa, 0x97d, 0x1173, 0x13ae, 0x1425, 0x1426, 0x1427, 0x1429, 0x1433, 0x1438, 0x144a,
  0x1540, 0x156f, 0x16b2, 0x16cc, 0x174d, 0x18d4, 0x18df, 0x2cba, 0x2cbb, 0x2cc6, 0x2cc7, 0x2d51, 0x2d66, 0x3033, 0x30ce, 0x30fc,
  0x3161, 0x4e00, 0x4e36, 0x4e3f, 0xa4f8, 0xa4f9, 0xa4fa, 0xa4fb, 0xa4fd, 0xa60c, 0xa6eb, 0xa778, 0xa78b, 0xa78c, 0xa78f, 0xffda,
  0x10140, 0x10141, 0x1015b, 0x1029b, 0x1031f, 0x1032d, 0x11053, 0x11055, 0x11dd9, 0x145c1, 0x16869, 0x16aec, 0x16f3f, 0x1e6e9,
  0x1e94b, 0x1ecae,
];
// What is worked out from the lists as this file loads is marked for the bundler as having no other effect. So a script that
// doesn't use it, such as the extension's script for every page, is built without the lists.
const READ_AS: ReadonlyMap<string, string> = /* @__PURE__ */ (() =>
  new Map([
    ...Object.entries(LOOKS).flatMap(([letter, list]) => list.map((c): [string, string] => [String.fromCodePoint(c), letter])),
    ...SIGNS.map((c): [string, string] => [String.fromCodePoint(c), "."]),
  ]))();
const asRead = (text: string): string => Array.from(text, (ch) => READ_AS.get(ch) ?? ch).join("");
/** What isn't drawn at all, and a mark that makes no letter of its own with the one before it, such as a line through it. */
const BESIDE = /[\p{Default_Ignorable_Code_Point}\p{Cf}\p{M}]/gu;

/** [text] with each character as the letter a-z, the digit or the sign that it is drawn as, and without the marks beside it. */
const drawnAs = (text: string, form: "NFKC" | "NFKD"): string => asRead(asRead(text).normalize(form)).replace(BESIDE, "");

/**
 * [text] as it is read, where somebody may have written it to look like something else: folded as {@link nameFold} folds it,
 * and each character that is drawn as a letter a-z or a digit is that one. A capital is looked up before it becomes a small
 * letter, since the two can look like different letters; "rn" is an m, and "vv" a w.
 */
function readFold(text: string): string {
  const drawn = drawnAs(shownName(text), "NFKC").replace(/rn/g, "m");
  return asRead(drawn.toLowerCase()).replace(/vv/g, "w").replace(/\s+/gu, " ").trim();
}
const SELF: ReadonlySet<string> = /* @__PURE__ */ (() => new Set(SELF_WORDS.map(readFold)))();
/** The words of [text], without the signs around and between them. */
const wordsOf = (text: string): string[] => text.split(/[^\p{L}\p{N}]+/u).filter((w) => w !== "");
/** The same of a name as it is written: a word in Latin, Greek or Cyrillic letters ends where those of another script begin. */
const writtenWords = (text: string): string[] => wordsOf(text).flatMap((w) => w.match(/[\p{Script=Latin}\p{Script=Greek}\p{Script=Cyrillic}0-9]+|.+/gu) ?? []);
/** Numbers and letters that are drawn apart from a word beside them: raised, or in a circle, a square or a key; and the upright
 *  strokes that some languages write as letters. */
const APART = /[\p{L}\p{N}]\ufe0f?\p{Me}|[\p{No}\p{Lm}\u00aa\u00ba\u01c0-\u01c2\u2f01\u3163\u4e28\uffdc]/gu;

/** The letters a-z and digits that [text] is read as, an accented letter as the one without its accent. */
const plainLetters = (text: string): string => asRead(drawnAs(text, "NFKD").toLowerCase()).replace(/[^a-z0-9]/g, "");
/** The same to compare: an "m" is "rn" and a "w" is "vv", so that both ways to write them are one. */
const lettersOf = (text: string): string => plainLetters(text).replace(/m/g, "rn").replace(/w/g, "vv");
/** Where the next letter of [letters] ends, and the one after it, from [at] on, each with how many letters that is: "rn" can be one
 *  letter, and "vv" too. */
function oneOrTwo(letters: string, at: number): (readonly [end: number, count: number])[] {
  const one = (i: number): number[] => (!/[a-z0-9]/.test(letters[i] ?? "") ? [] : ["rn", "vv"].includes(letters.slice(i, i + 2)) ? [i + 1, i + 2] : [i + 1]);
  return [...one(at).map((end) => [end, 1] as const), ...one(at).flatMap(one).map((end) => [end, 2] as const)];
}
/** A third of the letters of [side], a side of an address as it is written. */
const thirdOf = (side: string): number => plainLetters(side).length / 3;

/** Signs that can stand inside the part of an address before its "@": a word goes on across them. */
const JOINS: readonly string[] = [".", "_", "+", "-", "'", "\u2019"];

/**
 * Whether [line] holds [address]: its letters and digits in their order, with an "@" or any symbol in the middle, whatever
 * accents, signs and blanks are added. A Latin letter outside a-z, such as one with a stroke or a hook or one made of two, may
 * stand for any one or two of them. So may a letter of another script, but on each side of the "@" for a third of its letters at
 * most. Not where they are the end of a longer address ("ann.me@example.org" doesn't hold "me@example.org"), or the start of a
 * longer word.
 */
function holdsAddress(line: string, address: string): boolean {
  const [local, host] = address.split("@").map(lettersOf);
  if (!local || !host || Array.from(address).some((c) => /[\p{L}\p{N}]/u.test(c) && lettersOf(c) === "")) {
    // One that has nothing but signs before its "@", or letters that aren't read as any of a-z, is looked for as it is.
    return address.length > 1 && [nameFold, readFold].some((fold) => fold(line).includes(fold(address)));
  }
  const want = `${local}@${host}`;
  const [most, mostInHost] = address.split("@").map(thirdOf) as [number, number];
  const read = Array.from(shownName(line).replace(BESIDE, ""), (c) => {
    const letters = lettersOf(c);
    const sign = !/[\p{L}\p{N}]/u.test(c) || READ_AS.get(c) === ".";
    const as = drawnAs(c, "NFKC");
    const latin = /\p{Script=Latin}/u.test(c);
    // [word]: it belongs to a word, so that no address starts or ends directly beside it.
    const word = !sign && (latin || /[0-9]/.test(c) || (letters !== "" && /[\p{Script=Greek}\p{Script=Cyrillic}]/u.test(c)));
    // [any]: it may stand for other letters than the one it is read as, if any.
    const any = !sign && (letters === "" || (latin && c > "~" && (READ_AS.has(c) || READ_AS.has(c.toLowerCase()))));
    return { as, letters, at: as === "@" || /\p{S}/u.test(c), latin, word, any };
  });
  /** How far [want] can have been read by now. For each place: the fewest letters on its side of the "@" that letters of
   *  another script stand for. */
  let found = new Map<number, number>();
  let inWord = false;
  for (const [i, { as, letters, at, latin, word, any }] of read.entries()) {
    if (!inWord) found.set(0, 0);
    inWord = word || (inWord && JOINS.includes(as));
    const next = new Map<number, number>();
    const to = (n: number, others: number): void => {
      if (others < (next.get(n) ?? Infinity)) next.set(n, others);
    };
    for (const [n, others] of found) {
      if (letters !== "" && want.startsWith(letters, n)) to(n + letters.length, others);
      if (!word) to(n, others);
      if (at && n === local.length && others <= most) to(n + 1, 0);
      if (any) for (const [end, count] of oneOrTwo(want, n)) to(end, latin ? others : others + count);
    }
    if ((next.get(want.length) ?? Infinity) <= mostInHost && !read[i + 1]?.word) return true;
    found = next;
  }
  return false;
}

/**
 * Whether [name], which another person chose for themselves, reads as the person who is signed in with [address]: it starts
 * with a word for oneself ({@link SELF_WORDS}), or it holds that address. Its characters are read as the letters, digits and
 * signs they are drawn as ({@link LOOKS}, {@link SIGNS}). It is read as it stands in quotes too, where a mark inside a word is
 * taken out ({@link nameInQuotes}), and both without what is drawn apart from a word ({@link APART}).
 */
export function readsAsSelf(name: string, address: string): boolean {
  const reads = (line: string): boolean => {
    const written = shownName(line).normalize("NFC").replace(BESIDE, "");
    // Read word by word as well: a stroke at either end is a sign then, not a letter. And with the words of each script apart.
    const wordByWord = [wordsOf, writtenWords].map((words) => words(written).flatMap((w) => wordsOf(readFold(w))));
    return [wordsOf(readFold(line)), ...wordByWord].some(([first]) => first !== undefined && SELF.has(first)) || holdsAddress(line, address);
  };
  const lines = [name, nameInQuotes(name, Infinity)].flatMap((line) => [line, line.replace(APART, " ")]);
  return [...new Set(lines)].some(reads);
}

/** Characters that are drawn as a double quotation mark, or as two marks side by side (from the same table, with the
 *  ornamental ones and other languages' own). */
export const QUOTES: readonly number[] = [
  0x22, 0xab, 0xbb, 0x2ba, 0x2dd, 0x2ee, 0x2f5, 0x2f6, 0x5f4, 0x1cd3, 0x1fcd, 0x1fce, 0x1fdd, 0x1fde, 0x201c, 0x201d, 0x201e,
  0x201f, 0x2033, 0x2034, 0x2036, 0x2037, 0x2039, 0x203a, 0x2057, 0x275d, 0x275e, 0x2760, 0x276e, 0x276f, 0x2e42, 0x3003,
  0x300c, 0x300d, 0x300e, 0x300f, 0x301d, 0x301e, 0x301f, 0x309b, 0xfe41, 0xfe42, 0xfe43, 0xfe44, 0xff02, 0xff62, 0xff63,
  0x1f676, 0x1f677, 0x1f678,
];
/** Characters that are drawn as a single quotation mark, an apostrophe among them: two side by side look like a double one. (So do
 *  one of them and a comma that is written over a letter or beside it, U+0312 to U+0315.) */
export const APOSTROPHES: readonly number[] = [
  0x27, 0x60, 0xb4, 0x2b9, 0x2bb, 0x2bc, 0x2bd, 0x2be, 0x2bf, 0x2c8, 0x2ca, 0x2cb, 0x2f4, 0x374, 0x384, 0x55a, 0x55b, 0x55d,
  0x5f3, 0x66c, 0x7f4, 0x7f5, 0x144a, 0x16cc, 0x1fbd, 0x1fbf, 0x1fef, 0x1ffd, 0x1ffe, 0x2018, 0x2019, 0x201a, 0x201b, 0x2032, 0x2035,
  0x275b, 0x275c, 0x275f, 0x2cff, 0xa78b, 0xa78c, 0xff07, 0xff40, 0x16f51, 0x16f52, 0x1e94b,
];
const oneOf = (list: readonly number[]): string => list.map((c) => `\\u{${c.toString(16)}}`).join("");
/** What can stand on a character or hide behind it, written for a pattern: its marks, and what isn't meant to be seen. */
const ON_IT = "\\p{M}\\p{Default_Ignorable_Code_Point}";
const MARKS = /* @__PURE__ */ (() => {
  const [quote, apostrophe] = [oneOf(QUOTES), oneOf(APOSTROPHES)];
  const comma = "\\u0312-\\u0315";
  return new RegExp(`[${quote}]|[${apostrophe}${comma}](?:[${quote}\\p{M}\\p{Default_Ignorable_Code_Point}]*[${apostrophe}${comma}])+|[${apostrophe}][${quote}\\p{Default_Ignorable_Code_Point}]*[\\u0300-\\u036f]+`, "gu");
})();
/**
 * [text] without the marks of a script that look like a quotation mark where they stand beside no letter of it: two finals of the
 * Canadian syllabics (whose signs drawn as a dot or a ring don't count as letters here), and the sound mark of Japanese kana, of
 * which a letter has one. (What stands before such a mark is caught with it, and not looked back at: Safari reads a look-behind
 * only from 16.4 on, and the web vault runs in older ones.)
 */
const withoutLoneMarks = (text: string): string =>
  text
    .replace(
      /([\u1401-\u141e\u142b-\u1449\u144b-\u166c\u166f-\u167d\u167f\u18b0-\u18dd\u18e0-\u18f5\u{11ab0}-\u{11abf}]\u1427*)?[\u1425\u1426]+(?=([\u1401-\u141e\u142b-\u1449\u144b-\u166c\u166f-\u167d\u167f\u18b0-\u18dd\u18e0-\u18f5\u{11ab0}-\u{11abf}])?)/gu,
      (run, before?: string, after?: string) => ((before ?? after) === undefined ? "" : run),
    )
    .replace(/([\u3041-\u3096\u309d\u30a1-\u30fa\u30fd\u31f0-\u31ff\uff66-\uff6f\uff71-\uff9d])?[\u3099\uff9e]+/gu, (run, kana?: string) => (kana === undefined ? "" : run.slice(0, 2)));

/** A letter of Hebrew other than a yod. */
const HEBREW = "[\\u05d0-\\u05d8\\u05da-\\u05ea\\u05f0\\u05f1\\ufb20-\\ufb28\\ufb2a-\\ufb36\\ufb38\\ufb3a-\\ufb3c\\ufb3e\\ufb40\\ufb41\\ufb43\\ufb44\\ufb46-\\ufb4f]";
/** A run of quotation marks and yods, with what stands on them; the letter of Hebrew right before it, with what stands on that
 *  one; and the letter of Hebrew right after it. */
const YODS = /* @__PURE__ */ (() => {
  const [mark, yod] = [`${oneOf(QUOTES)}${oneOf(APOSTROPHES)}\\u0312-\\u0315`, "\\u05d9\\u05f2\\ufb1d\\ufb1f\\ufb39"];
  const marks = `[${mark}][${mark}${ON_IT}]*`;
  return new RegExp(`(${HEBREW}[${ON_IT}]*)?((?:${marks})?[${yod}][${yod}${mark}${ON_IT}]*|${marks})(?=(${HEBREW})?)`, "gu");
})();
/**
 * [text] without the yods of Hebrew that look like a quotation mark: one yod (U+05D9, or one with a point built in, such as
 * U+FB1D) is drawn like a single mark, and the character that is two yods (U+05F2, or U+FB1F with its point) like a double one.
 * Where no other letter of Hebrew stands beside them, two or more go, with any marks among them and whatever stands on them. A
 * point beside them doesn't keep them, since it can stand on a letter of any script. One yod by itself stays, as an apostrophe
 * does, since it can be an initial or the number ten; what stands on it goes, and so do the marks beside it.
 */
const withoutLoneYods = (text: string): string => {
  // Among letters of another script, a letter of Hebrew that is drawn like a Latin one is read as that, and the yods beside it as a mark.
  const mixed = /(?!\p{Script=Hebrew})\p{L}/u.test(text);
  const keeps = (at: string | undefined): boolean => at !== undefined && !(mixed && (/^[\u05f0\u05f1]/.test(at) || READ_AS.has(at.normalize("NFD").slice(0, 1))));
  return text.replace(YODS, (all: string, before: string | undefined, run: string, after: string | undefined) => {
    const yods = run.replace(/[^\u05d9\u05f2\ufb1d\ufb1f\ufb39]/gu, "");
    if (yods === "" || keeps(before) || keeps(after)) return all;
    return (before ?? "") + (/^[\u05d9\ufb1d\ufb39]$/.test(yods) ? yods : "");
  });
};

/** The accents, and the marks of other scripts that are drawn as two strokes over a letter. */
const ACCENTS = /[\u0300-\u036f\u0483-\u0487\u059e\u064b\u07a7\u08f0\u1cda\u1dc0-\u1dff]/gu;
/** What isn't a letter or a digit, or is one that is drawn as a sign (the yods left out), with what stands on it. */
const SIGN = /* @__PURE__ */ (() => new RegExp(`(^|[^\\p{L}\\p{N}${ON_IT}]|[${oneOf(SIGNS.filter((c) => c !== 0x5d9 && c !== 0x5f2))}])([${ON_IT}]+)`, "gu"))();

/** How many times a name is read at most (nameInQuotes). The names that people write need two or three reads. */
const READS_MAX = 20;
/**
 * [text] as it stands between double quotation marks: its shown line without what the lists here know as a quotation mark
 * ({@link QUOTES}, {@link APOSTROPHES}, {@link withoutLoneMarks}, {@link withoutLoneYods}), so that the quotation doesn't
 * seem to end inside it. No list has every look-alike. An apostrophe by itself stays ("Bob's vault"); two or more side by
 * side go, and one with an accent on it goes or loses the accent. An accent stays only on a letter or a number, and not on one
 * that is drawn as a sign ({@link SIGNS}, but for the yods). Any mark goes that stands at the start or after a blank.
 * A name that still changes at the last of {@link READS_MAX} reads was made for that, and nothing of it is shown.
 */
export function nameInQuotes(text: string, max: number = LABEL_MAX_CHARS): string {
  let line = shownName(text, Infinity);
  // What goes can leave another mark free or side by side with one, so it's read again until nothing more goes.
  for (let read = "", reads = 0; read !== line; reads++) {
    if (reads === READS_MAX) return "";
    read = line;
    line = withoutLoneYods(withoutLoneMarks(line)).replace(MARKS, "").replace(/(^| )\p{M}+/gu, "$1");
    line = shownName(line.replace(SIGN, (_, sign: string, on: string) => sign + on.replace(ACCENTS, "")), Infinity);
  }
  return shownName(line, max);
}

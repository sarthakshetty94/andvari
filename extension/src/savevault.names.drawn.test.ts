// node --test. Where a new login is saved: a shared vault's owner chose its name, and the line that says who owns it stands
// right under it in the toolbar popup's switch and on the options page, whatever that name is made of. The real pages
// (testing/popupkit.ts) against the real worker (testing/bgharness.ts). How a name wraps is up to the stylesheet.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { settle, signedInWorld } from "./testing/bgharness.ts";
import { drawPopup } from "./testing/popupkit.ts";
import * as T from "./copy.ts";
import { madeWhen, rowLines } from "./savevault.ts";

type El = Record<string, unknown>;
const v = JSON.parse(readFileSync(new URL("../../spec/test-vectors/shown-name.json", import.meta.url), "utf-8")) as { blank: string[] };
const OWNER = T.VAULT_ROW_OWNED_BY.replace("{0}", T.VAULT_ROW_OWNER_NOT_A_CONTACT);

/** What the row of the shared vault named [name] draws, line by line, on the page [entry]: the words, or with [of] another field. */
async function rowOf(name: string, entry: string, of = "textContent"): Promise<string[]> {
  let team = "";
  const made = (await signedInWorld({
    setup: ({ acct }: { acct: { addSharedVault(o?: object): string; vaultNames?: Map<string, string> } }) => {
      team = acct.addSharedVault({ role: "writer" });
      acct.vaultNames = new Map([[team, name]]);
    },
  })) as unknown as { w: { popup(m: object): Promise<any> } };
  await settle(80);
  const p = await drawPopup((msg) => made.w.popup(msg), entry);
  try {
    const row = (): El | undefined => ((p.byId("save-vault-rows").children as El[] | undefined) ?? []).find((e) => (e.dataset as El | undefined)?.vaultId === team);
    await p.drawnWhen(() => row() !== undefined, "rig: the shared vault's row");
    return (row()!.children as El[]).map((e) => String(e[of]));
  } finally {
    p.dispose();
  }
}

const NAMES: [string, string][] = [
  ["line breaks", "Personal\nYours\n\n\n\n\n\n\n\n\n\n"],
  ...v.blank.map((hex): [string, string] => {
    const ch = String.fromCodePoint(parseInt(hex, 16));
    return [`U+${hex}`, `Personal${ch.repeat(17)}Yours${ch.repeat(300)}`];
  }),
];
for (const [page, entry] of [["the popup's switch", "../popup.ts"], ["the options page", "../options.ts"]] as const) {
  for (const [what, name] of NAMES) {
    test(`${what === "line breaks" ? "control: " : ""}${page}: a vault named "Personal", ${what}, "Yours" and many more of them reads on one line, with its owner's line next`, async () => {
      assert.deepEqual((await rowOf(name, entry)).slice(0, 2), ["Personal Yours", OWNER]);
    });
  }
  test(`control: ${page}: a direction mark goes from the name, and an emoji keeps its color`, async () => {
    assert.deepEqual((await rowOf("Personal\u202eYours", entry)).slice(0, 2), ["PersonalYours", OWNER]);
    assert.deepEqual((await rowOf("\u2764\ufe0f Family", entry)).slice(0, 2), ["\u2764\ufe0f Family", OWNER]);
  });
}

// ---- a row shows two lines of a name, and two vaults must not look the same in them ----

const LONG = "Family and household accounts for the house by the lake and everyone who stays there in the summer, with ";
const long = (vaultId: string, name: string, createdAt?: number) => ({ vaultId, personal: false, name, reason: "writer" as const, ...(createdAt === undefined ? {} : { createdAt }) });
const kinds = (...rows: ReturnType<typeof long>[]): (string | null)[] => rows.map((r) => rowLines(r, rows).second);
test("two long names that differ only where a row may cut them are told apart by when each vault was made", () => {
  const [a, b] = kinds(long("vault-a", `${LONG}the bills`, Date.UTC(2026, 10, 3, 12)), long("vault-b", `${LONG}the school`, Date.UTC(2026, 10, 9, 12)));
  assert.notEqual(a, b);
  for (const line of [a, b]) assert.ok(line!.startsWith(T.VAULT_ROW_SAME_NAME_MADE.replace("{0}", T.VAULT_ROW_WRITER).split("{1}")[0]!), line!);
});
test("control: where nobody knows when they were made, no row says that another one has its name", () => {
  assert.deepEqual(kinds(long("vault-a", `${LONG}the bills`), long("vault-b", `${LONG}the school`)), [T.VAULT_ROW_WRITER, T.VAULT_ROW_WRITER]);
});
test("control: two long names that are the same, beside a third that only starts so and whose time nobody knows: the two say when they were made, or their place, and the third says neither", () => {
  const [one, two] = [Date.UTC(2026, 10, 3, 12), Date.UTC(2026, 10, 9, 12)].map((at) => T.VAULT_ROW_SAME_NAME_MADE.replace("{0}", T.VAULT_ROW_WRITER).replace("{1}", madeWhen(at)));
  const third = long("vault-c", `${LONG}the school`);
  assert.deepEqual(kinds(long("vault-a", `${LONG}the bills`, Date.UTC(2026, 10, 3, 12)), long("vault-b", `${LONG}the bills`, Date.UTC(2026, 10, 9, 12)), third), [one, two, T.VAULT_ROW_WRITER]);
  const place = (n: string): string => T.VAULT_ROW_SAME_NAME_NTH.replace("{0}", T.VAULT_ROW_WRITER).replace("{1}", n).replace("{2}", "2");
  assert.deepEqual(kinds(long("vault-b", `${LONG}the bills`), third, long("vault-a", `${LONG}the bills`)), [place("2"), T.VAULT_ROW_WRITER, place("1")]);
});
test("control: long names that differ at their start, and a name that its row shows whole beside a longer one that starts with it, get no such line", () => {
  const at = Date.UTC(2026, 10, 3, 12);
  assert.deepEqual(kinds(long("vault-a", `${LONG}the bills`, at), long("vault-b", `Our ${LONG}the bills`, 2 * at)), [T.VAULT_ROW_WRITER, T.VAULT_ROW_WRITER]);
  assert.deepEqual(kinds(long("vault-a", LONG.slice(0, 24), at), long("vault-b", LONG, 2 * at)), [T.VAULT_ROW_WRITER, T.VAULT_ROW_WRITER]);
});
test("names of wide letters, of which a row shows fewer, are told apart too", () => {
  const wide = `Our ${"\uff37".repeat(22)}`;
  const [a, b] = kinds(long("vault-a", `${wide}A${"\uff37".repeat(5)}`, Date.UTC(2026, 10, 3, 12)), long("vault-b", `${wide}B${"\uff37".repeat(5)}`, Date.UTC(2026, 10, 9, 12)));
  assert.notEqual(a, b);
});

/** The rules of the stylesheet [css] whose last part names an element of [tag] with [classes] by its tag, its classes or "*", whatever
 *  stands before that part: each its selector and its declarations, without "!important". The strongest last, by their selectors
 *  alone: what "!important" adds isn't weighed. States (":hover") are read as if they held, except "[hidden]": that is how the page
 *  takes an element away on purpose. A rule that finds the element in another way isn't read: by its id, by a list in ":not()" or ":is()",
 *  by ":has()" with a selector of its own, or by "[class~=...]"; nor is one for a part of it ("::before"). */
function rulesFor(css: string, tag: string, classes: readonly string[]): { of: string; gives: [string, string][] }[] {
  const flat = css.replace(/\/\*[\s\S]*?\*\//g, "").replace(/@[^{}]*\{((?:[^{}]*\{[^{}]*\})*)[^{}]*\}/g, "$1");
  const weight = (of: string): number => (of.match(/#/g)?.length ?? 0) * 10_000 + (of.match(/[.[]|(?<!:):(?!:)/g)?.length ?? 0) * 100 + (of.match(/(?:^|[\s>+~])[a-z]/gi)?.length ?? 0);
  return [...flat.matchAll(/([^{}]+)\{([^{}]*)\}/g)]
    .flatMap((m) => m[1]!.split(",").map((of) => ({ of: of.trim(), gives: m[2]!.split(";").map((d) => [d.slice(0, d.indexOf(":")).trim(), d.slice(d.indexOf(":") + 1).replace(/!\s*important\s*$/i, "").trim()] as [string, string]).filter(([p, to]) => p !== "" && to !== "") })))
    .filter(({ of }) => {
      if (/\[hidden\][^\s>+~]*$/.test(of) && !/:not\([^)]*\[hidden\]/.test(of)) return false;
      const last = of.split(/[\s>+~]+/).at(-1)!.replace(/::?[\w-]+(?:\([^()]*\))?|\[[^\]]*\]/g, "");
      const [name, ...has] = last.split(".");
      return !of.includes("::") && !last.includes("#") && (name === "" || name === "*" || name === tag) && has.every((c) => classes.includes(c));
    })
    .sort((a, b) => weight(a.of) - weight(b.of));
}
/** What of these rules cuts an element short, keeps it on one line or hides it, by the properties named here. */
const cuts = (rules: ReturnType<typeof rulesFor>): string[] =>
  rules.flatMap(({ of, gives }) =>
    gives.filter(([p, to]) => /^(-webkit-line-clamp|line-clamp|(max-)?(height|block-size)|text-overflow|clip|clip-path|text-indent|opacity|visibility|content-visibility)$/.test(p) || (/^overflow(-x|-y)?$/.test(p) && to !== "visible") || (p === "white-space" && to !== "normal") || (p === "display" && to === "none")).map(([p, to]) => `${of} { ${p}: ${to} }`),
  );
test("a rig check: a property named above is found through every rule that names the line by its tag or its classes, also with !important, and a plain look isn't", () => {
  const line = (css: string): string[] => cuts(rulesFor(css, "span", ["vault-row-line", "muted"]));
  assert.deepEqual(line(".muted { color: red; max-height: 1.45em; } .muted { overflow: hidden }"), [".muted { max-height: 1.45em }", ".muted { overflow: hidden }"]);
  assert.deepEqual(line(".vault-row > span.muted, .x { -webkit-line-clamp: 1 } @media (max-width: 9px) { span { white-space: nowrap } }"), ["span { white-space: nowrap }", ".vault-row > span.muted { -webkit-line-clamp: 1 }"]);
  assert.deepEqual(line(".muted { display: none !important } [hidden] { display: none !important } .muted[hidden] { display: none }"), [".muted { display: none }"]);
  assert.deepEqual(line(".vault-row-line { overflow-wrap: anywhere } .muted { font-size: 11px } .muted.other { overflow: hidden } .vault-row { height: 1px }"), []);
});

test("a vault's name takes two lines at most in its row, then an ellipsis; no rule for its owner's line cuts that one short", async () => {
  const file = (name: string): string => readFileSync(new URL(`../${name}`, import.meta.url), "utf-8");
  // All the styles that each page loads: popup.css, then popup.safari.css in Safari's popup (build.mjs) and the options page's own.
  const [popup, options] = [file("popup.html"), file("options.html")];
  const linked = (html: string): (string | undefined)[] => [...html.matchAll(/<link\b[^>]*\brel="stylesheet"[^>]*>/g)].map((m) => m[0].match(/\bhref="([^"]*)"/)?.[1]);
  const own = (html: string): string[] => [...html.matchAll(/<style\b[^>]*>([\s\S]*?)<\/style>/g)].map((m) => m[1]!);
  assert.deepEqual([linked(popup), own(popup).length, linked(options), own(options).length], [["popup.css"], 0, ["popup.css"], 1]);
  const styles = { "../popup.ts": file("popup.css") + file("popup.safari.css"), "../options.ts": file("popup.css") + own(options)[0]! };
  const rule = (css: string, of: string): Record<string, string> =>
    Object.fromEntries([...css.replace(/\/\*[\s\S]*?\*\//g, "").matchAll(/([^{}]+)\{([^{}]*)\}/g)].filter((m) => m[1]!.trim() === of).flatMap((m) => m[2]!.split(";").map((d) => d.split(":").map((x) => x.trim())).filter((d) => d.length === 2) as [string, string][]));
  for (const entry of ["../popup.ts", "../options.ts"] as const) {
    const css = styles[entry];
    const name = rule(css, ".vault-row-name");
    assert.deepEqual([name.display, name["-webkit-box-orient"], name["-webkit-line-clamp"], name.overflow, name["overflow-wrap"]], ["-webkit-box", "vertical", "2", "hidden", "anywhere"], entry);
    // Room for the marks over and under a letter, taken back by the margin, so that nothing moves.
    assert.deepEqual([name.padding, name.margin], ["4px 2px 2px", "-4px -2px -2px"], entry);
    // The owner's line, by the class names that the page draws it with: none of the rules read here cuts it, and 11 px is its size.
    const classes = (await rowOf("Family", entry, "className")).map((c) => c.split(" "));
    assert.ok(classes[0]!.includes("vault-row-name") && classes[1]!.includes("vault-row-line"), entry);
    const line = rulesFor(css, "span", classes[1]!);
    // Of the row itself, only the rules that ask for nothing around it: one that does (".row button") isn't read, nor what the row
    // takes over from the elements around it.
    const row = rulesFor(css, "button", ["vault-row"]).filter(({ of }) => !/[\s>+~]/.test(of));
    assert.deepEqual([cuts(line), cuts(row)], [[], []], entry);
    assert.equal(line.flatMap((r) => r.gives).findLast(([p]) => p === "font-size" || p === "font")?.[1], "11px", entry);
    assert.equal(line.flatMap((r) => r.gives).findLast(([p]) => p === "overflow-wrap")?.[1], "anywhere", entry);
  }
});

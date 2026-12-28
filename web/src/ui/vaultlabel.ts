import type { VaultInfo, VaultStore } from "../vault/store";
import { fill, SAME_NAME_MADE, SAME_NAME_NTH, SAME_NAME_UNDATED } from "./copy";
import { nameFold, shownName } from "./itemtext";

/**
 * Whether another vault in [all] reads as [v]'s name: the two names are equal once each is cleaned as it is shown
 * (itemtext.ts shownName) and NFKC-folded (nameFold), so a zero-width space, a direction mark, a no-break
 * space or fullwidth letters never make a look-alike name pass for a different one.
 */
export function sharesName(v: Pick<VaultInfo, "vaultId" | "name">, all: readonly Pick<VaultInfo, "vaultId" | "name">[]): boolean {
  const fold = nameFold(v.name);
  return all.some((o) => o.vaultId !== v.vaultId && nameFold(o.name) === fold);
}

/**
 * Two vaults of one name in one list (a move's fresh vault beside the one from an earlier try, two vaults a person named
 * alike, a vault another owner named to look like one of the person's): each is shown with when it was made, so that
 * "the one from the earlier try" can be told apart and named. Where the made times cannot tell the group apart (one of
 * them is not known, or two read the same minute), every vault of the group is shown with its place among the group
 * ordered by vault id, and how many (the extension's savevault.ts rowLines does the same), so no two read alike and each
 * keeps its number however the list is ordered. A name no other vault in [all] shares is shown as it is shown
 * everywhere (shownName); the same-name check is {@link sharesName}. [all] is every vault the device lists (the store's
 * whole list), not only the choices drawn beside it, so a look-alike of a vault the person cannot choose there is told
 * apart too.
 */
export function vaultLabel(v: Pick<VaultInfo, "vaultId" | "name" | "createdAt">, all: readonly Pick<VaultInfo, "vaultId" | "name" | "createdAt">[]): string {
  if (!sharesName(v, all)) return shownName(v.name);
  const fold = nameFold(v.name);
  const group = [v, ...all.filter((o) => o.vaultId !== v.vaultId && nameFold(o.name) === fold)];
  const made = group.map((o) => (knownMade(o.createdAt) ? madeWhen(o.createdAt) : null));
  if (made.every((m) => m !== null) && new Set(made).size === group.length) {
    return fill(SAME_NAME_MADE, shownName(v.name), madeWhen(v.createdAt));
  }
  const byId = group.map((o) => o.vaultId).sort((a, b) => (a < b ? -1 : a > b ? 1 : 0));
  return fill(SAME_NAME_NTH, shownName(v.name), String(byId.indexOf(v.vaultId) + 1), String(group.length));
}

/** How much of a vault's name a picker's option and the import's sentence hold, in UTF-16 units. */
export const VAULT_NAME_CHARS = 60;
/** How many characters two longer names share at their start before an option tells them apart (the extension's
 *  savevault.ts ROW_NAME_SEEN). */
const NAME_START_SEEN = 24;

/**
 * Every vault's name in a vault picker's option and in the backup's list, by id: cut at [max], with what tells it from the
 * others of [all] after it, whole. An option is one line; the backup's list has room for more. Names that start the same
 * (their first {@link NAME_START_SEEN} characters, folded, as the extension's savevault.ts rowFold compares them) say when
 * each vault was made, where that is known for all of them and differs. Where it isn't, only what reads as one name in the
 * list is told apart, as {@link vaultLabel} does it: vaults of one name, and longer names that this cut leaves the same.
 */
export function vaultOptionLabels(all: readonly Pick<VaultInfo, "vaultId" | "name" | "createdAt">[], max: number = VAULT_NAME_CHARS): Map<string, string> {
  const rows = all.map(({ vaultId, name, createdAt }): OptionRow => {
    const shown = shownName(name, max);
    const fold = nameFold(name);
    return { vaultId, createdAt, shown, fold, cut: nameFold(shown), start: fold.length > NAME_START_SEEN ? `${fold.slice(0, NAME_START_SEEN)}\n` : fold };
  });
  const labels = new Map(rows.map((v) => [v.vaultId, v.shown]));
  for (const same of groupsOf(rows, (v) => [`name ${v.fold}`, `cut ${v.cut}`])) if (!sayMade(labels, same)) sayPlace(labels, same);
  for (const alike of groupsOf(rows, (v) => [v.start])) sayMade(labels, alike);
  return labels;
}

/** A vault among the options: its name as shown there, and what of it can read the same as another's: the whole name folded, its
 *  cut form folded, and its start. */
interface OptionRow extends Pick<VaultInfo, "vaultId" | "createdAt"> {
  readonly shown: string;
  readonly fold: string;
  readonly cut: string;
  readonly start: string;
}

/** [rows] in groups of two or more: rows that share one of their [keys], directly or through others, are in one group, so that no
 *  two that read alike count different groups. */
function groupsOf(rows: readonly OptionRow[], keys: (v: OptionRow) => readonly string[]): OptionRow[][] {
  const groups = new Map<OptionRow, OptionRow[]>();
  const first = new Map<string, OptionRow>();
  for (const v of rows) {
    groups.set(v, [v]);
    for (const key of keys(v)) {
      const into = groups.get(first.get(key) ?? v)!;
      const mine = groups.get(v)!;
      if (!first.has(key)) first.set(key, v);
      if (into === mine) continue;
      into.push(...mine);
      for (const o of mine) groups.set(o, into);
    }
  }
  return [...new Set(groups.values())].filter((g) => g.length > 1);
}

/** Each vault of [group] says in [labels] when it was made, if that is known for all of them and differs. Whether they say it. */
function sayMade(labels: Map<string, string>, group: readonly OptionRow[]): boolean {
  if (!group.every((v) => knownMade(v.createdAt))) return false;
  const made = group.map((v) => madeWhen(v.createdAt));
  if (new Set(made).size !== group.length) return false;
  group.forEach((v, i) => labels.set(v.vaultId, fill(SAME_NAME_MADE, v.shown, made[i]!)));
  return true;
}

/** Each vault of [group] says in [labels] its place among them, ordered by vault id, and how many they are. */
function sayPlace(labels: Map<string, string>, group: readonly OptionRow[]): void {
  const byId = [...group].sort((a, b) => (a.vaultId < b.vaultId ? -1 : a.vaultId > b.vaultId ? 1 : 0));
  byId.forEach((v, i) => labels.set(v.vaultId, fill(SAME_NAME_NTH, v.shown, String(i + 1), String(byId.length))));
}

/** A made time a date can hold: a time past the year 275760 is as good as none. */
function knownMade(ms: number | undefined): ms is number {
  return !!ms && Number.isFinite(new Date(ms).getTime());
}

/** Every vault's label, by id ({@link vaultLabel}). */
export function vaultLabels(all: readonly Pick<VaultInfo, "vaultId" | "name" | "createdAt">[]): Map<string, string> {
  return new Map(all.map((v) => [v.vaultId, vaultLabel(v, all)] as const));
}

/** The label of [vaultId] among the store's vaults, or [name] as shown when the store does not list it (a name the move kept). */
export function storeVaultLabel(store: Pick<VaultStore, "vaults">, vaultId: string | null, name: string): string {
  const all = store.vaults();
  const v = vaultId === null ? undefined : all.find((x) => x.vaultId === vaultId);
  return v === undefined ? shownName(name) : vaultLabel({ ...v, name }, all);
}

/** "November 16, 9:31 PM": the day and the minute, since the vault from an earlier try is often made the same day. */
export function madeWhen(ms: number | undefined): string {
  if (!ms) return SAME_NAME_UNDATED;
  return new Date(ms).toLocaleString(undefined, { month: "long", day: "numeric", hour: "numeric", minute: "2-digit" });
}

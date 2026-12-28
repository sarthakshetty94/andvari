// The names the tests of how the web vault shows a name another person chose (a vault's, an item's, a member's) take
// from the product. Only the right-hand side of an entry may be replaced, by a call that keeps what the entry says it
// MEANS; nothing else in this file changes without a written review. An entry never cleans, folds or cuts a name on the
// test's behalf: what the product does is its answer.
import type { VaultInfo } from "../vault/store";
import { vaultLabel } from "./vaultlabel";

/**
 * A name as the web shows it: one safe line. The product's own function (itemtext.ts shownName, which says what it does
 * to a name), here as a vault's label gives it.
 */
export const shownName: (raw: string) => string = (raw) => vaultLabel({ vaultId: "", name: raw }, []);

/**
 * The label of vault [v] among [all] as every vault list shows it: the shown name, and,
 * where another vault in [all] has the same name once both are cleaned and NFKC-folded, the made-date form
 * (SAME_NAME_MADE). Today: vaultLabel (vaultlabel.ts), whose same-name check is plain string equality.
 */
export const sameNameLabel: (v: Pick<VaultInfo, "vaultId" | "name" | "createdAt">, all: readonly Pick<VaultInfo, "vaultId" | "name">[]) => string = vaultLabel;

/**
 * The words that mark a shared vault in the new-item vault picker, exactly as they appear in an option's text. Today:
 * "(shared)" (Vault.tsx writes " (shared)" after the vault's label). If the words change, this entry follows them.
 */
export const SHARED_MARKER: string = "Shared:";

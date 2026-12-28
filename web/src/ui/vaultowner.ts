import type { VaultInfo, VaultStore } from "../vault/store";
import { CONTACT_NAME_MISLEADING, fill, VAULT_OWNED_BY, VAULT_OWNED_BY_CONTACT, VAULT_OWNER_NOT_A_CONTACT, VAULT_OWNER_YOURS } from "./copy";
import { nameInQuotes } from "./itemtext";

/**
 * The owner of a vault drawn beside it wherever a vault is chosen or listed, so that a vault another person named to look
 * like one of the person's own never passes for it: the person's own vaults say they are theirs, another owner is named
 * only by this browser's own label for a current contact (cleaned as every shown name is), and anyone else by fixed words.
 * The owner comes from the vault's verified log as the store's member roster reads it (SharedLogSession.roster: the log's
 * owner, whose key in the log is the log's owner key, labelled only by ContactBook.currentFor), never the server's member
 * list, a display name, a role or the vault's own name.
 */

/**
 * Who owns a vault, as this browser knows it: the person's own ("yours": the personal vault, or a shared vault whose
 * verified log names this account its owner); another person this browser keeps as a current contact for the very owner
 * key the log names ("contact", with the name they chose, as this browser shows it); or anyone else ("stranger": not a
 * current contact here for that key, or no verified log held).
 */
export type VaultOwner = { readonly kind: "yours" } | { readonly kind: "contact"; readonly label: string } | { readonly kind: "stranger" };

/** Who owns vault [v] by [store]'s roster of its verified log; a store or a log that cannot tell is never taken to say a
 *  shared vault is the person's own. */
export function ownerOf(store: Pick<VaultStore, "memberRoster"> | null | undefined, v: Pick<VaultInfo, "vaultId" | "type">): VaultOwner {
  if (v.type === "personal") return { kind: "yours" };
  const roster = typeof store?.memberRoster === "function" ? store.memberRoster(v.vaultId) : null;
  const owner = Array.isArray(roster?.rows) ? roster.rows.find((r) => r.role === "owner") : undefined;
  if (owner === undefined) return { kind: "stranger" };
  if (owner.self) return { kind: "yours" };
  return owner.label === null ? { kind: "stranger" } : { kind: "contact", label: owner.label };
}

/**
 * The owner's own line, "Owned by …" or "Yours": under the vault's name (the Sharing list, the backup list), under a vault
 * picker's control for the vault that is chosen, and over each group of its open list. The words in front of a contact's name say
 * whose it is, and it stands in quotes, so that free text the owner chose doesn't pass for the page's own words. The fixed words,
 * among them those for a contact whose name would mislead (contactbook.ts) or is nothing but quotation marks, stand without quotes.
 */
export function ownerLine(o: VaultOwner): string {
  if (o.kind === "yours") return VAULT_OWNER_YOURS;
  if (o.kind === "stranger") return fill(VAULT_OWNED_BY, VAULT_OWNER_NOT_A_CONTACT);
  const label = o.label === CONTACT_NAME_MISLEADING ? "" : nameInQuotes(o.label);
  return label === "" ? fill(VAULT_OWNED_BY, CONTACT_NAME_MISLEADING) : fill(VAULT_OWNED_BY_CONTACT, label);
}

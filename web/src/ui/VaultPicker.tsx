import { useId } from "react";
import type { VaultInfo, VaultStore } from "../vault/store";
import { VAULT_OPTION_SHARED } from "./copy";
import { vaultOptionLabels } from "./vaultlabel";
import { ownerLine, ownerOf } from "./vaultowner";

/**
 * A vault picker. The control and its options show a vault's name and no owner; the line under the control says who owns
 * the vault that is chosen, whole, and the open list is grouped by owner. So no name can push the owner's words out of
 * the control or be taken for them. The line is the control's description (aria-describedby) and a status, so that a
 * screen reader can say it when the choice changes.
 *
 * [value] is the id of the vault that is chosen. Where [choices] do not hold it, none is: the control shows [none], never
 * the name of another vault, and the line is empty. [label] names the control where no Field does (a Field gives [id]).
 */
export function VaultPicker({ id, label, store, choices, value, none, disabled, onPick }: { id?: string; label?: string; store: VaultStore | undefined; choices: readonly VaultInfo[]; value: string | undefined; none: string; disabled?: boolean; onPick: (vaultId: string) => void }) {
  const lineId = useId();
  // The names are told apart among every vault this device lists, not only those offered here.
  const names = vaultOptionLabels([...choices, ...(store?.vaults() ?? []).filter((o) => !choices.some((v) => v.vaultId === o.vaultId))]);
  const rows = choices.map((vault) => ({ vault, owner: ownerLine(ownerOf(store, vault)) }));
  const chosen = rows.find((r) => r.vault.vaultId === value);
  // One group for each owner's line, so owners with the same line share one: the person's own vaults first (the store lists
  // the personal one at their head), then the contacts', then everyone else's.
  const yours = ownerLine({ kind: "yours" });
  const strangers = ownerLine({ kind: "stranger" });
  const contacts = rows.map((r) => r.owner).filter((o) => o !== yours && o !== strangers);
  const owners = [...new Set([yours, ...contacts, strangers])].filter((o) => rows.some((r) => r.owner === o));
  return (
    <>
      <select id={id} className="vault-pick" aria-label={label} aria-describedby={lineId} value={chosen?.vault.vaultId ?? ""} disabled={disabled} onChange={(e) => onPick(e.target.value)}>
        {chosen === undefined && <option value="">{none}</option>}
        {owners.map((owner) => (
          <optgroup key={owner} label={owner}>
            {rows.filter((r) => r.owner === owner).map(({ vault }) => (
              <option key={vault.vaultId} value={vault.vaultId}>
                {`${vault.type === "personal" ? "" : `${VAULT_OPTION_SHARED} `}${names.get(vault.vaultId)}`}
              </option>
            ))}
          </optgroup>
        ))}
      </select>
      <div id={lineId} className="vault-owner-line" role="status">{chosen?.owner ?? ""}</div>
    </>
  );
}

// The page the vault pickers' tests look at: alice's vault screen over real stores and the fake sync server
// (vaultscreen.testkit.ts, fakesyncserver.testkit.ts), with vaults of her own, of bob (a contact) and of carol (someone
// she isn't connected with), and the four places where she chooses a vault, each opened as a person opens it.
import { act } from "react";
import { expect } from "vitest";
import { ALICE, BOB, browser, contact, FakeSyncServer, freshDb, listed, person } from "../vault/fakesyncserver.testkit";
import { buttonNamed, click, settle } from "./dom.testkit";
import { openItem, winOf } from "./removal.testkit";
import { drawVault, type DrawnVault } from "./vaultscreen.testkit";

const CAROL = "cccccccc-cccc-4ccc-8ccc-cccccccccccc";
const ITEM = "Bank";
/** The address alice signs in with. */
export const ADDRESS = "alice@example.org";
/** One more shared vault of alice's own. It holds the item to move or copy, so it is never among that item's targets. */
export const HOME = "Attic";

/** A vault of alice's own, or one shared with her. [at]: when the server says it was made (left out: it doesn't say). */
export interface VaultRow {
  readonly by: "alice" | "bob" | "carol";
  readonly name: string;
  readonly at?: number;
}

/** Alice's screen over [vaults] and {@link HOME}. [personalRow]: whether the server lists her personal vault. [bob]: the name
 *  the contact goes by. */
export async function world(vaults: readonly VaultRow[], personalRow = true, bob = "Bob") {
  freshDb();
  const server = new FakeSyncServer();
  const [a, b, c] = [{ ...person(ALICE), address: ADDRESS }, person(BOB), person(CAROL)];
  const alice = await browser(server, a, [contact(b, bob), contact(c, "Carol")]);
  const makers = { alice, bob: await browser(server, b, [contact(a, "Alice")]), carol: await browser(server, c, [contact(a, "Alice")]) };
  const personal = alice.account.personalVaultId!;
  const ids: { name: string; id: string; at: number }[] = [{ name: "Personal", id: personal, at: 0 }];
  for (const v of [{ by: "alice", name: HOME } as VaultRow, ...vaults]) {
    const id = await makers[v.by].store.createSharedVault(v.name);
    if (v.by !== "alice") await makers[v.by].store.addVaultMember(id, ALICE, "writer");
    ids.push({ name: v.name, id, at: v.at ?? 0 });
  }
  server.tamper = (r, _since, userId) => {
    if (userId !== ALICE) return r;
    const row = { vaultId: personal, type: "personal", rev: r.rev, metaBlob: "", createdAt: 0 } as (typeof r.vaults)[number];
    return { ...r, vaults: [...(personalRow ? [row] : []), ...r.vaults].map((v) => ({ ...v, createdAt: ids.find((x) => x.id === v.vaultId)?.at ?? 0 })) };
  };
  await alice.store.sync();
  for (let guard = 0; alice.shared.pendingAsks().length > 0 && guard < 20; guard++) {
    expect((await alice.shared.answer(alice.shared.pendingAsks()[0]!, true)).kind).toBe("adopted");
    await alice.store.sync();
  }
  await alice.store.save(null, { type: "login", name: ITEM, login: { username: "u", password: "pw" } }, [], undefined, ids[1]!.id);
  // Carol is no longer marked as a contact in this browser: her vaults are those of someone alice isn't connected with.
  alice.shared.currency.drop(CAROL);
  await alice.store.sync();
  for (const v of ids) expect(listed(alice.store, v.id), v.name).toBe(personalRow || v.id !== personal);
  const screen = await drawVault(alice);
  const id = (name: string): string => ids.find((v) => v.name === name)!.id;
  return {
    alice,
    screen,
    id,
    /** The name the vault [vaultId] was given, as its owner wrote it. */
    name: (vaultId: string): string => ids.find((v) => v.id === vaultId)?.name ?? vaultId,
    /** Carol takes alice out of her vault [name], and alice's screen hears of it. */
    takenOut: async (name: string): Promise<void> => {
      await makers.carol.store.removeVaultMember(id(name), ALICE);
      await makers.carol.store.sync();
      await screen.bell();
      expect(listed(alice.store, id(name)), name).toBe(false);
    },
    /** Carol lets alice only read her vault [name] from now on, and alice's screen hears of it. */
    readsOnly: async (name: string): Promise<void> => {
      await makers.carol.store.setMemberRole(id(name), ALICE, "reader");
      await makers.carol.store.sync();
      await screen.bell();
      expect(alice.store.vaults().find((v) => v.vaultId === id(name))?.role, name).toBe("reader");
    },
    /** Carol calls her vault [name] [to] from now on, and alice's screen hears of it. */
    renamed: async (name: string, to: string): Promise<void> => {
      await makers.carol.store.renameVault(id(name), to);
      await screen.bell();
      expect(alice.store.vaults().find((v) => v.vaultId === id(name))?.name, name).toBe(to);
    },
    /** No new item may go into {@link HOME} anymore. */
    homeClosed: (): void => {
      const may = alice.store.mayWrite.bind(alice.store);
      Object.assign(alice.store, { mayWrite: (v: string) => v !== id(HOME) && may(v) });
    },
  };
}

/** Each place where a vault is chosen, with the words over its picker. */
const LABEL = { "a new item": "Vault", "a move": "Move to another vault", "a copy": "Copy to another vault", "an import": "Import into" } as const;
export type Place = keyof typeof LABEL;
export const PLACES = Object.keys(LABEL) as Place[];

/** The picker of [where] as it is drawn now, found as a screen reader names it: by its aria-label, or the label that points at it. */
export function picker(screen: DrawnVault, where: Place): HTMLSelectElement {
  const labels = [...screen.page.querySelectorAll("label")];
  const named = (s: Element): string | null | undefined => s.getAttribute("aria-label") ?? labels.find((l) => l.getAttribute("for") === s.id)?.textContent;
  const select = [...screen.page.querySelectorAll("select")].find((s) => named(s) === LABEL[where]);
  if (!select) throw new Error(`no control named "${LABEL[where]}" in ${screen.text().slice(0, 600)}`);
  return select as HTMLSelectElement;
}

/** The press that carries out the choice made in [where]'s picker: Move, Copy or Import. */
export function pressOf(screen: DrawnVault, where: Exclude<Place, "a new item">): HTMLButtonElement {
  if (where === "an import") return buttonNamed(screen.page, "Import 1 item");
  return buttonNamed(picker(screen, where).closest(".field")!, where === "a move" ? "Move" : "Copy");
}

/** Opens [where]'s picker from the list of items. */
export async function openPicker(screen: DrawnVault, where: Place): Promise<HTMLSelectElement> {
  if (where === "a new item") await click(buttonNamed(screen.page, "+ Login"));
  else if (where === "an import") {
    await click([...screen.page.querySelectorAll("button")].find((b) => b.getAttribute("aria-label") === "Import")!);
    const win = winOf(screen);
    const input = screen.page.querySelector('input[aria-label="Choose a CSV file to import"]') as HTMLInputElement;
    const file = new win.File(["name,url,username,password\nNew row,https://row.example.org,row-user,row-pw-61\n"], "browser.csv", { type: "text/csv" });
    await act(async () => {
      Object.defineProperty(input, "files", { configurable: true, value: [file] });
      input.dispatchEvent(new win.Event("change", { bubbles: true }));
    });
    await screen.bell();
  } else {
    await openItem(screen, ITEM);
    await click(buttonNamed(screen.page, where === "a move" ? "Move to vault\u2026" : "Copy to vault\u2026"));
  }
  return picker(screen, where);
}

/** Chooses the vault [vaultId] in [select]. */
export async function choose(screen: DrawnVault, select: HTMLSelectElement, vaultId: string): Promise<void> {
  const win = winOf(screen);
  await act(async () => {
    select.value = vaultId;
    select.dispatchEvent(new win.Event("change", { bubbles: true }));
  });
  await settle();
}

/** The element the control names as its description (aria-describedby), or null. */
export function lineOf(select: HTMLSelectElement): HTMLElement | null {
  const id = select.getAttribute("aria-describedby");
  return id === null ? null : (select.ownerDocument.getElementById(id) as HTMLElement | null);
}

/** The open list from its top: each group with its label, or an option that stands in no group (label null) by itself. */
export function listOf(select: HTMLSelectElement): { label: string | null; options: HTMLOptionElement[] }[] {
  return [...select.children].map((c) =>
    c.tagName === "OPTGROUP" ? { label: c.getAttribute("label"), options: [...c.children] as HTMLOptionElement[] } : { label: null, options: [c as HTMLOptionElement] },
  );
}

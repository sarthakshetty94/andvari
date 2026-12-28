// Saves pressed while andvari was locked, each kept by a mark until it is settled.
//
// A press while locked is a promise: the next unlock lands that login. Many things can take the login away first (its
// bound, a closed tab, a newer login caught in the same tab, another account's unlock, a stopped worker, a closed
// browser), and not all of them run any code of ours. So no road that drops a login is asked to say so. The press itself
// is counted, at rest, by a random mark of its own, and the mark goes only when that Save is settled: it landed, a read
// of the vault made after the press showed the login there, the person said Not now, the person pressed Save again on
// that login once this Save may have gone out (that press has a mark of its own), the person locked or signed out after
// the popup had counted its login among those that this deletes, or the person was told and dismissed the line. It also
// goes with its account or its server, once either is forgotten here, and where another mark stands for the same login.
// What is counted and no longer held was lost.
//
// The same account can open at another address too: its server's new one typed by hand, or a copy of the server. A Save
// counted at one address whose login was saved to the vault at another one stays counted, since its own vault may lack the
// login. Its mark then names that other address, and it isn't told there. A login that only waits in a tab at that other
// address names nothing, nor does one that the site sent again at its own address while its save to the other one was on
// its way: that vault can lose it again before the tab does. If the mark named that address all the same, the loss would
// be told nowhere once the login's own address can't be opened any more.
//
// One record per account and server in the worker's trusted store: the marks, each with the keys of such addresses. Nothing
// of any login. No browser API here: background.ts wires it.
import { nsKey } from "./serverurl.ts";
import { type KvArea } from "./trustedkv.ts";
import { isUuid } from "./wireids.ts";

const RECORD = "answeredSaves:";
/** The record's name for one account, before the server's namespace. */
export const heldSavesRecord = (userId: string): string => `${RECORD}${userId}`;
/** Whether [name], a name before the server's namespace, is such a record's. */
export const isHeldSavesRecord = (name: string): boolean => name.startsWith(RECORD);

const SERVER_KEY = /^[0-9a-f]{16}$/;
/** The server's key and the name before its namespace, of the full name of such a record; null for any other name. */
function partsOf(full: string): { readonly server: string; readonly name: string } | null {
  const parts = /^ns\.([0-9a-f]{16})\.(.+)$/.exec(full);
  return parts !== null && isHeldSavesRecord(parts[2]!) ? { server: parts[1]!, name: parts[2]! } : null;
}

/** A record: each mark, with the keys of the other servers whose vault holds that Save's login. */
type Marks = Map<string, Set<string>>;
/** The marks a stored value holds: none for anything this module did not write. */
function readMarks(v: unknown): Marks {
  const known = v !== null && typeof v === "object" && !Array.isArray(v) ? Object.entries(v).filter(([mark]) => isUuid(mark)) : [];
  return new Map(known.map(([mark, at]) => [mark, new Set((Array.isArray(at) ? at : []).filter((key): key is string => typeof key === "string" && SERVER_KEY.test(key)))]));
}
const stored = (marks: Marks): unknown => (marks.size > 0 ? Object.fromEntries([...marks].map(([mark, at]) => [mark, [...at]])) : undefined);

/** Every [server], [from], [to] and [at] is a server's key, and every [record] a name before the namespace. */
export interface HeldSavesStore {
  /** A Save pressed while locked at [server] is counted there by [mark]. False where it could not be kept: that press is
   *  then not kept either. */
  add(server: string, record: string, mark: string): Promise<boolean>;
  /** The Saves [marks] are settled, or the person dismissed the line that told them: they are counted no more, at whatever
   *  address. Where the write fails they stay: a line too many later, never one too few. */
  settle(marks: readonly string[]): Promise<void>;
  /** The vault at [at] holds the login of the Save [mark]. That settles it where it was counted there; else its mark names
   *  that address from here on, unless another device has changed or deleted the item there since ([replaced]). */
  savedAt(mark: string, at: string, replaced?: boolean): Promise<void>;
  /** The account's Saves that aren't settled, each by its mark and the key of the server it is counted at, whatever address
   *  that is, without those whose login the vault at [at] holds; null where the store does not answer. */
  open(record: string, at: string): Promise<{ readonly mark: string; readonly server: string }[] | null>;
  /** The server [from] is followed to its new address [to]: what is counted there goes along, and every mark that names it
   *  names the new one. A Save whose login the vault at that address holds already is settled then. Where the store refuses
   *  that write, or the worker stops before it, the marks stay where they are, and the new address tells them from there
   *  (open). One whose login lands at the new address after that names it (savedAt), and is still told at any other. */
  carry(from: string, to: string): Promise<void>;
  /** The account's record at [server] is removed, once what was being written there is written: a removal beside this queue
   *  can fall between a read and its write, which then puts the record back. */
  forget(server: string, record: string): Promise<void>;
  /** The server is forgotten: every account's record there goes, and its key goes from every mark elsewhere. The answer is the
   *  marks that those records held. The records go first, by a removal: a browser with no room left refuses every write but
   *  still takes that. The key then stays in the marks elsewhere. Where the removal is refused, a write empties the records. */
  forgetServer(server: string): Promise<string[]>;
  /** Whether a record here still has the key of [server] in its name, emptied or not, or a mark elsewhere names it. Rejects where the store
   *  does not answer. */
  stillNames(server: string): Promise<boolean>;
}

export function heldSavesStore(area: KvArea): HeldSavesStore {
  // One read and its write at a time: of two presses at once, neither writes over the other's mark, and a press is counted
  // before the counts go to a new address or after it, never while they do.
  let turn: Promise<unknown> = Promise.resolve();
  const next = <T>(work: () => Promise<T>): Promise<T> => {
    const run = turn.then(work);
    turn = run.catch(() => undefined);
    return run;
  };
  /** The full names of the records. They are listed from the whole store once in a worker's life, since only this module
   *  makes one, and not for a press, which needs its own record alone. */
  const names = new Set<string>();
  let listed = false;
  const read = async (only?: string): Promise<{ readonly raw: Record<string, unknown>; readonly records: Map<string, Marks> }> => {
    if (only === undefined && !listed) {
      for (const full of Object.keys(await area.get(null))) if (partsOf(full) !== null) names.add(full);
      listed = true;
    }
    const of = only !== undefined ? [only] : [...names];
    const raw = of.length > 0 ? await area.get(of) : {};
    return { raw, records: new Map(of.map((full) => [full, readMarks(raw[full])])) };
  };
  /** [work] changes the records ([only] one of them), and what it changed is written at once: a worker that stops before or
   *  after that write leaves each mark in one record. A record with no mark left goes. */
  const write = async <T>(work: (records: Map<string, Marks>) => T, only?: string): Promise<T> => {
    const { raw, records } = await read(only);
    const answer = work(records);
    const kept: Record<string, unknown> = {};
    const gone: string[] = [];
    for (const [full, marks] of records) {
      const now = stored(marks);
      if (JSON.stringify(now) === JSON.stringify(raw[full])) continue;
      names.add(full);
      if (now === undefined) gone.push(full);
      else kept[full] = now;
    }
    if (Object.keys(kept).length > 0) await area.set({ ...kept, ...Object.fromEntries(gone.map((full) => [full, null])) });
    if (gone.length > 0) await area.remove(gone);
    return answer;
  };
  const change = <T>(work: (records: Map<string, Marks>) => T, only?: string): Promise<T> => next(() => write(work, only));
  const at = (records: Map<string, Marks>, server: string, record: string): Marks => {
    const full = nsKey(server, record);
    const marks = records.get(full) ?? new Map();
    records.set(full, marks);
    return marks;
  };
  return {
    add: (server, record, mark) =>
      change((records) => {
        const marks = at(records, server, record);
        if (!marks.has(mark)) marks.set(mark, new Set());
      }, nsKey(server, record)).then(
        () => true,
        () => false,
      ),
    settle: (gone) =>
      change((records) => {
        for (const marks of records.values()) for (const mark of gone) marks.delete(mark);
      }).catch(() => undefined),
    savedAt: (mark, server, replaced = false) =>
      change((records) => {
        for (const [full, marks] of records) {
          if (partsOf(full)!.server === server) marks.delete(mark);
          else if (!replaced) marks.get(mark)?.add(server);
        }
      }).catch(() => undefined),
    open: (record, server) =>
      next(async () => {
        const mine = [...(await read()).records].filter(([full]) => partsOf(full)!.name === record);
        return mine.flatMap(([full, marks]) => [...marks].filter(([, saved]) => !saved.has(server)).map(([mark]) => ({ mark, server: partsOf(full)!.server })));
      }).catch(() => null),
    carry: (from, to) =>
      change((records) => {
        const now = (server: string): string => (server === from ? to : server);
        for (const [full, marks] of [...records]) {
          const { server, name } = partsOf(full)!;
          const moved = [...marks].map(([mark, saved]) => [mark, new Set([...saved].map(now))] as const);
          marks.clear();
          const into = at(records, now(server), name);
          for (const [mark, saved] of moved) if (!saved.has(now(server))) into.set(mark, saved);
        }
      }).catch(() => undefined),
    forget: (server, record) => change((records) => at(records, server, record).clear(), nsKey(server, record)),
    forgetServer: (server) =>
      next(async () => {
        const own = [...(await read()).records].filter(([full]) => partsOf(full)!.server === server);
        const held = own.flatMap(([, marks]) => [...marks.keys()]);
        const full = own.map(([name]) => name);
        if (full.length > 0) await area.remove(full).catch(() => area.set(Object.fromEntries(full.map((name) => [name, null]))));
        await write((records) => {
          for (const marks of records.values()) for (const saved of marks.values()) saved.delete(server);
        }).catch(() => undefined);
        return held;
      }),
    stillNames: (server) =>
      next(async () => {
        const { raw, records } = await read();
        return Object.keys(raw).some((full) => partsOf(full)!.server === server) || [...records.values()].some((marks) => [...marks.values()].some((saved) => saved.has(server)));
      }),
  };
}

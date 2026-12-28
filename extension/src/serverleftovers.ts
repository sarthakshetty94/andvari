// What may be left in this browser of a server that andvari was to forget, because its app had none any more (the Safari
// build: background.ts forgetAppServer). Everything kept for that server is removed then. A store can refuse that, and the
// worker can be stopped halfway. So the server is noted before anything goes from a store, and struck out once all of it is
// gone. Until then, each time the popup opens, the worker first tries once more to remove the rest, where it can, and the
// popup has a line that says that something may still be here. That line stands until the person dismisses it, or until all
// of it is gone.
//
// Once the app names such a server again, what is kept for it from then on has to stay. So nothing of it is removed any
// more, not after the app has gone on to another server either. That is stored together with the choice of that server, in
// one write, so a later worker finds both or neither. Where the store takes neither, the server is only used for as long as
// this worker lives, and a later one goes on removing what is left, unless the app names it again first. Its line stands
// until it is dismissed, or until that server was forgotten once more and all of it is gone.
//
// The note is one record in the worker's trusted store, outside every server's own records. It holds no address, only the
// key that stands for one (serverurl.ts originKeyFor). That the app has named a noted server again stands among that
// server's own records. No browser API here: background.ts wires it.
import { nsKey } from "./serverurl.ts";
import type { KvArea } from "./trustedkv.ts";

/** The note's name in the trusted store. */
export const LEFTOVERS_KEY = "serverLeftovers";
/** The name, among the records of the server [key], of the one that says whether the app has named it again since it was noted. */
export const namedAgainKey = (key: string): string => nsKey(key, "namedAgain");

/** A server of which something may be left. */
interface Left {
  readonly key: string;
  /** Whether the next opening of the popup tries once more to remove it. Not once the app has named it again. */
  readonly tried: boolean;
  /** A random mark of the line that speaks of it; null once the person dismissed that line. */
  readonly tell: string | null;
}
type Change = (noted: readonly Left[]) => readonly Left[];

/** What [area] holds, the newest server last; nothing for no note, and for anything that this module didn't write. */
async function readLeftovers(area: KvArea): Promise<readonly Left[]> {
  const v = (await area.get(LEFTOVERS_KEY))[LEFTOVERS_KEY];
  const kept = (Array.isArray(v) ? v : []).flatMap((e: unknown) => {
    if (e === null || typeof e !== "object") return [];
    const { key, tell } = e as { key?: unknown; tell?: unknown };
    if (typeof key !== "string" || !/^[0-9a-f]{16}$/.test(key)) return [];
    return [{ key, tell: typeof tell === "string" && tell !== "" ? tell : null }];
  });
  if (kept.length === 0) return [];
  const named = await area.get(kept.map((s) => namedAgainKey(s.key)));
  return kept.map((s) => ({ ...s, tried: named[namedAgainKey(s.key)] !== true }));
}

export interface ServerLeftovers {
  /** The server [key] is to be forgotten: from now on something of it may be left, and a line says so. It's a new line, unless
   *  that server was still to be forgotten: then its line stays as it is, dismissed or not. */
  add(key: string): Promise<void>;
  /** Nothing of the server [key] is left. Its note goes, and its line with it. Where the store doesn't let go of the note, both
   *  stand; where the note couldn't be read yet, the line goes at once, and the note once it can. */
  gone(key: string): Promise<void>;
  /** Whether the server [key] is still to be forgotten; true, too, where the note can't be read. */
  stillToForget(key: string): Promise<boolean>;
  /** The app has named the server [key], and [keep] stores that choice, with what it is given in the same write. Once it has,
   *  nothing of that server is tried any more; its line stays. Rejects where [keep] does, and then nothing has changed. */
  chosen(key: string, keep: (also: Record<string, unknown>) => Promise<unknown>): Promise<void>;
  /** The app has named the server [key], and it is used without being kept: nothing of it is tried while this worker lives. */
  used(key: string): void;
  /** Tries once more to remove what may be left. Answers the mark of the line that still stands, or null for none. */
  again(): Promise<string | null>;
  /** The person dismissed the line [tell]. One that came since stands. What the dismissed one was about is still tried. */
  dismiss(tell: string): Promise<void>;
}

/** [remove] removes everything kept for one server and answers whether all of it went; false, too, where nothing could be
 *  tried. No call below rejects, but for [ServerLeftovers.chosen]. */
export function serverLeftovers(area: KvArea, newTell: () => string, remove: (key: string) => Promise<boolean>): ServerLeftovers {
  // What this worker knows. It stands where the store doesn't keep it, too: then for as long as the worker lives.
  let noted: readonly Left[] = [];
  /** Whether the store has it so. Where it refused a change, every later call tries to write it once more. */
  let stored = true;
  /** The changes made while the note couldn't be read; null once it was. Until then nothing is written over it, since that
   *  would take away what an earlier worker noted: the changes are made to its note at the first read that succeeds. */
  let unread: Change[] | null = [];
  /** The servers that this worker uses, or has used, without keeping them. */
  const unkept = new Set<string>();
  // One at a time, so that no older state is written over a newer one.
  let turn: Promise<unknown> = Promise.resolve();
  const inTurn = <T>(run: () => Promise<T>): Promise<T> => {
    const next = turn.then(run);
    turn = next.catch(() => {});
    return next;
  };
  /** Writes the note, and in the same write, for each server that is still tried, that the app hasn't named it again. */
  const write = (next: readonly Left[]): Promise<boolean> =>
    (next.length === 0
      ? area.remove(LEFTOVERS_KEY)
      : area.set({
          ...Object.fromEntries(next.filter((s) => s.tried).map((s) => [namedAgainKey(s.key), false])),
          [LEFTOVERS_KEY]: next.map(({ key, tell }) => ({ key, tell })),
        })
    ).then(() => true, () => false);
  /** [change] made to [to]. A server that is no longer tried and has no line goes from the note. */
  const made = (change: Change, to: readonly Left[]): readonly Left[] => change(to).filter((s) => s.tried || s.tell !== null);

  /** Reads the note if that hasn't succeeded yet, and writes what the store doesn't have yet. */
  const catchUp = async (): Promise<void> => {
    if (unread !== null) {
      let kept: readonly Left[];
      try {
        kept = await readLeftovers(area);
      } catch {
        return;
      }
      noted = unread.reduce((s, change) => made(change, s), kept);
      stored = unread.length === 0;
      unread = null;
    }
    if (!stored) stored = await write(noted);
  };
  /** Makes [change]. [forgotten] is the server whose note goes with it, because nothing of that server is left. The record
   *  among its own that belongs to the note goes first then: a write of the note can have brought it back since the removal.
   *  Where the store refuses either, nothing changes. */
  const make = (change: Change, forgotten: string | null = null): Promise<void> =>
    inTurn(async () => {
      await catchUp();
      if (forgotten !== null && !(await area.remove(namedAgainKey(forgotten)).then(() => true, () => false))) return;
      const next = made(change, noted);
      if (unread !== null) unread.push(change);
      else if (JSON.stringify(next) !== JSON.stringify(noted)) {
        const taken = await write(next);
        if (forgotten !== null && !taken) return;
        stored = taken;
      }
      noted = next;
    });
  const gone = (key: string): Promise<void> => make((all) => all.filter((s) => s.key !== key), key);
  /** Whether the server [key] is still tried; yes, too, for any server while the note couldn't be read. */
  const mayBeTried = (key: string): boolean => unread !== null || noted.some((s) => s.key === key && s.tried);

  return {
    add: (key) => {
      const fresh: Left = { key, tried: true, tell: newTell() };
      // One that is still tried keeps its line, or its Dismiss: it's the same forgetting, which hasn't come to its end. Not
      // where this worker has used that server since.
      const since = unkept.delete(key);
      return make((all) => (!since && all.some((s) => s.key === key && s.tried) ? all : [...all.filter((s) => s.key !== key), fresh]));
    },
    gone,
    stillToForget: (key) =>
      inTurn(async () => {
        await catchUp();
        return mayBeTried(key);
      }),
    chosen: (key, keep) =>
      inTurn(async () => {
        await keep(mayBeTried(key) ? { [namedAgainKey(key)]: true } : {});
        const named: Change = (all) => all.map((s) => (s.key === key ? { ...s, tried: false } : s));
        unread?.push(named);
        const next = made(named, noted);
        if (next.length < noted.length) stored = false; // its line was dismissed before: the note goes at the next call
        noted = next;
      }),
    used: (key) => void unkept.add(key),
    again: async () => {
      await inTurn(catchUp);
      for (const { key, tried } of noted) if (tried && !unkept.has(key) && (await remove(key).catch(() => false))) await gone(key);
      return noted.filter((s) => s.tell !== null).at(-1)?.tell ?? null;
    },
    dismiss: (tell) =>
      // One line stands for all of them, so the servers noted before that one are dismissed with it.
      make((all) => {
        const last = all.findIndex((s) => s.tell === tell);
        return all.map((s, i) => (i <= last ? { ...s, tell: null } : s));
      }),
  };
}

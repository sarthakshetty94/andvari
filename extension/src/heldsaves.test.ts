// node --test. The marks at rest of Saves pressed while andvari was locked (heldsaves.ts), on a store in memory: what a followed
// move, a Dismiss, an answered Save and "Forget this server" leave of each record, also where a write fails.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { heldSavesRecord, heldSavesStore } from "./heldsaves.ts";
import { nsKey } from "./serverurl.ts";
import type { KvArea } from "./trustedkv.ts";

const [OLD, NEW, THIRD] = ["a".repeat(16), "b".repeat(16), "c".repeat(16)] as const;
const [M1, M2, M3, M4] = [1, 2, 3, 4].map((n) => `3a0c0a52-7c0e-4a52-9d3f-2f4f7f1b7a1${n}`) as [string, string, string, string];
const NAME = heldSavesRecord("u1");
const at = (server: string, user = "u1"): string => nsKey(server, heldSavesRecord(user));
/** The marks alone of what the store hands out, in one order; null where it did not answer. */
const marks = (open: { mark: string }[] | null): string[] | null => open?.map(({ mark }) => mark).sort() ?? null;

/** A store holding [records]; [log] keeps each write and each read. Writes and removals are refused while [refuse] is set,
 *  writes alone while [full] is, and removals alone while [stuck] is. */
function world(records: Record<string, unknown>) {
  const kept = new Map<string, unknown>(Object.entries(structuredClone(records)));
  const log: { set?: Record<string, unknown>; remove?: string[]; get?: string[] | null }[] = [];
  const w = { refuse: false, full: false, stuck: false, mute: false };
  const area: KvArea = {
    get: async (keys) => {
      if (w.mute) throw new Error("no answer");
      const of = keys === null ? null : typeof keys === "string" ? [keys] : [...keys];
      log.push({ get: of });
      return Object.fromEntries((of ?? [...kept.keys()]).filter((k) => kept.has(k)).map((k) => [k, structuredClone(kept.get(k))]));
    },
    set: async (items) => {
      if (w.refuse || w.full) throw new Error("no room");
      log.push({ set: structuredClone(items) });
      for (const [k, v] of Object.entries(items)) kept.set(k, structuredClone(v));
    },
    remove: async (keys) => {
      if (w.refuse || w.stuck) throw new Error("no room");
      const gone = typeof keys === "string" ? [keys] : [...keys];
      log.push({ remove: gone });
      for (const k of gone) kept.delete(k);
    },
  };
  return { w, log, store: heldSavesStore(area), now: () => Object.fromEntries([...kept].sort(([a], [b]) => (a < b ? -1 : 1))) };
}

test("a followed move: each account's marks go to the new address, a mark that names the old one names the new, and it is one write", async () => {
  const { store, log, now } = world({
    [at(OLD)]: { [M1]: [], [M2]: [THIRD] },
    [at(OLD, "u2")]: { [M3]: [] },
    [at(THIRD)]: { [M4]: [OLD] },
    [nsKey(OLD, "something else")]: { kept: true },
  });
  await store.carry(OLD, NEW);
  assert.deepEqual(now(), {
    [at(NEW)]: { [M1]: [], [M2]: [THIRD] },
    [at(NEW, "u2")]: { [M3]: [] },
    [at(THIRD)]: { [M4]: [NEW] },
    [nsKey(OLD, "something else")]: { kept: true },
  });
  // A worker that stops after that write finds each mark in one record: the write that brings the new ones empties the old.
  assert.equal(log.filter((l) => l.set !== undefined).length, 1);
  assert.deepEqual([log.find((l) => l.set)?.set?.[at(OLD)], log.find((l) => l.set)?.set?.[at(OLD, "u2")]], [null, null]);
});

test("a followed move to an address that has marks already: they stand side by side, and a Save whose login the vault there holds is settled", async () => {
  const { store, now } = world({ [at(OLD)]: { [M1]: [], [M2]: [NEW] }, [at(NEW)]: { [M3]: [OLD], [M4]: [THIRD] } });
  await store.carry(OLD, NEW);
  assert.deepEqual(now(), { [at(NEW)]: { [M1]: [], [M4]: [THIRD] } });
});

test("a followed move whose write is refused leaves every mark where it was, and the new address still reads them", async () => {
  const before = { [at(OLD)]: { [M1]: [] }, [at(THIRD)]: { [M2]: [OLD] } };
  const { store, w, now } = world(before);
  w.refuse = true;
  await store.carry(OLD, NEW);
  assert.deepEqual(now(), before);
  assert.deepEqual(marks(await store.open(NAME, NEW)), [M1, M2]);
});

test("a Save counted while the marks are carried: before the move it goes along, after it it stands at the new address", async () => {
  const { store, now } = world({});
  const first = store.add(OLD, NAME, M1);
  const carried = store.carry(OLD, NEW);
  const second = store.add(NEW, NAME, M2);
  assert.deepEqual([await first, await second], [true, true]);
  await carried;
  assert.deepEqual(now(), { [at(NEW)]: { [M1]: [], [M2]: [] } });
});

test("the vault at another address holds the login: the Save stays counted, and that address reads it no more; the vault at its own address settles it", async () => {
  const { store, now } = world({ [at(OLD)]: { [M1]: [], [M2]: [] } });
  await store.savedAt(M1, NEW);
  await store.savedAt(M1, NEW);
  assert.deepEqual(now(), { [at(OLD)]: { [M1]: [NEW], [M2]: [] } }, "named once");
  assert.deepEqual([marks(await store.open(NAME, NEW)), marks(await store.open(NAME, OLD))], [[M2], [M1, M2]]);
  await store.savedAt(M1, OLD);
  await store.savedAt(M2, OLD);
  assert.deepEqual(now(), {}, "the last one settled takes the record with it");
  await store.savedAt(M1, NEW);
  assert.deepEqual(now(), {}, "no record is made for a Save that is counted no more");
});

test("the login landed, and another device has changed or deleted it there since: that settles the Save at its own address, and names no other one", async () => {
  const { store, now } = world({ [at(OLD)]: { [M1]: [], [M2]: [] } });
  await store.savedAt(M1, NEW, true);
  assert.deepEqual(now(), { [at(OLD)]: { [M1]: [], [M2]: [] } }, "the other address isn't named, so the Save is told there");
  await store.savedAt(M1, OLD, true);
  assert.deepEqual(now(), { [at(OLD)]: { [M2]: [] } });
});

test("a Dismiss settles the marks its line told, at whatever address, and no other; said twice it takes nothing more", async () => {
  const { store, now } = world({ [at(OLD)]: { [M1]: [], [M2]: [] }, [at(NEW)]: { [M3]: [] }, [at(NEW, "u2")]: { [M4]: [] } });
  await store.settle([M1, M3]);
  await store.settle([M1, M3]);
  assert.deepEqual(now(), { [at(NEW, "u2")]: { [M4]: [] }, [at(OLD)]: { [M2]: [] } });
});

test("a mark that could not be taken off stays: told once too often, never once too few", async () => {
  const { store, w, now } = world({ [at(OLD)]: { [M1]: [] } });
  w.refuse = true;
  await store.settle([M1]);
  await store.savedAt(M1, OLD);
  assert.deepEqual(now(), { [at(OLD)]: { [M1]: [] } });
  assert.equal(await store.add(OLD, NAME, M2), false, "and a press that can't be kept says so");
  w.refuse = false;
  await store.settle([M1]);
  assert.deepEqual(now(), {});
});

test("the marks of one account are read from every address it opened at, each with the address it is counted at, and those of no other account; a store that doesn't answer reads as null", async () => {
  const { store, w } = world({ [at(OLD)]: { [M1]: [] }, [at(NEW)]: { [M2]: [] }, [at(OLD, "u2")]: { [M3]: [] } });
  const mine = await store.open(NAME, THIRD);
  assert.deepEqual(new Map(mine?.map(({ mark, server }) => [mark, server])), new Map([[M1, OLD], [M2, NEW]]));
  assert.deepEqual([mine?.length, marks(await store.open(heldSavesRecord("u2"), OLD)), marks(await store.open(heldSavesRecord("u3"), OLD))], [2, [M3], []]);
  w.mute = true;
  assert.equal(await store.open(NAME, OLD), null);
});

test("\"Forget the earlier account\": its record at that address goes, also a mark being written just then; its marks elsewhere and other accounts' stay", async () => {
  const { store, now } = world({ [at(OLD)]: { [M1]: [] }, [at(NEW)]: { [M2]: [] }, [at(OLD, "u2")]: { [M3]: [] } });
  const counted = store.add(OLD, NAME, M4);
  await store.forget(OLD, NAME);
  assert.equal(await counted, true);
  assert.deepEqual(now(), { [at(NEW)]: { [M2]: [] }, [at(OLD, "u2")]: { [M3]: [] } });
});

test("\"Forget this server\": every account's marks there go and are named in the answer, that address goes from the marks elsewhere, and nothing else does", async () => {
  const { store, now } = world({
    [at(OLD)]: { [M1]: [] },
    [at(OLD, "u2")]: { [M2]: [THIRD] },
    [at(NEW)]: { [M3]: [OLD, THIRD] },
    [nsKey(OLD, "something else")]: { kept: true },
  });
  assert.deepEqual((await store.forgetServer(OLD)).sort(), [M1, M2]);
  assert.deepEqual(now(), { [at(NEW)]: { [M3]: [THIRD] }, [nsKey(OLD, "something else")]: { kept: true } });
});

test("\"Forget this server\" in a browser with no room left: its records go all the same, by a removal; only the marks elsewhere still hold its key", async () => {
  const { w, store, now } = world({ [at(OLD)]: { [M1]: [], [M2]: [NEW] }, [at(OLD, "u2")]: { [M3]: [] }, [at(NEW)]: { [M4]: [OLD] } });
  w.full = true;
  assert.deepEqual((await store.forgetServer(OLD)).sort(), [M1, M2, M3]);
  assert.deepEqual(now(), { [at(NEW)]: { [M4]: [OLD] } });
  w.full = false;
  assert.deepEqual(await store.forgetServer(OLD), []);
  assert.deepEqual(now(), { [at(NEW)]: { [M4]: [] } });
});

test("\"Forget this server\" where the browser refuses the removal and takes a write: that write empties its records, and that address goes from the marks elsewhere", async () => {
  const { w, store, now } = world({ [at(OLD)]: { [M1]: [], [M2]: [NEW] }, [at(OLD, "u2")]: { [M3]: [] }, [at(NEW)]: { [M4]: [OLD] } });
  w.stuck = true;
  assert.deepEqual((await store.forgetServer(OLD)).sort(), [M1, M2, M3]);
  assert.deepEqual(now(), { [at(OLD)]: null, [at(OLD, "u2")]: null, [at(NEW)]: { [M4]: [] } });
  assert.deepEqual(marks(await store.open(NAME, OLD)), [M4]);
  const alone = world({ [at(OLD)]: { [M1]: [] } });
  alone.w.stuck = true;
  assert.deepEqual(await alone.store.forgetServer(OLD), [M1]);
  assert.deepEqual([alone.now(), await alone.store.open(NAME, OLD)], [{ [at(OLD)]: null }, []], "also where no other record changes");
});

test("a value this module did not write reads as no mark, and what isn't a mark or an address is left out", async () => {
  const { store, now } = world({ [at(OLD)]: { count: 2, tell: "t1", [M1]: "sealed", [M2]: [3, "nowhere", NEW] }, [at(NEW)]: "sealed", [at(THIRD)]: [M3] });
  assert.deepEqual([marks(await store.open(NAME, OLD)), marks(await store.open(NAME, NEW))], [[M1, M2], [M1]]);
  await store.add(NEW, NAME, M4);
  assert.deepEqual(now()[at(NEW)], { [M4]: [] });
});

test("a press reads and writes its own record alone; the whole store is listed once, at the first read that needs every address", async () => {
  const { store, log } = world({ [at(NEW)]: { [M2]: [] }, [nsKey(OLD, "something else")]: { kept: true } });
  await store.add(OLD, NAME, M1);
  assert.deepEqual([log.map((l) => l.get ?? null), log.filter((l) => l.set !== undefined).map((l) => Object.keys(l.set!))], [[[at(OLD)], null], [[at(OLD)]]]);
  log.length = 0;
  assert.deepEqual(marks(await store.open(NAME, THIRD)), [M1, M2]);
  await store.settle([M1]);
  assert.equal(log.filter((l) => l.get === null).length, 1);
});

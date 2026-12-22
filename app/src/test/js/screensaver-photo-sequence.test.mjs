// Hundreds of random folder changes through the real scheduler.js and modes.js, with the host's side modelled as
// PhotoListRefresh.engineUpdate does it. A small recorded run (resources/photoframe/engine_refresh_trace.json) ties
// that model to the Kotlin one: PhotoListRefreshTest replays it. Re-record on purpose with RECORD=1.
import { readFileSync, writeFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { dirname, join } from "node:path";
import vm from "node:vm";
import test from "node:test";
import assert from "node:assert/strict";

const here = dirname(fileURLToPath(import.meta.url));
const root = join(here, "../../main/assets/screensaver");
const TRACE = join(here, "../resources/photoframe/engine_refresh_trace.json");
const read = name => readFileSync(join(root, name), "utf8");

function random(seed) {
  let a = seed;
  return () => { a = (a + 0x6D2B79F5) | 0; let t = Math.imul(a ^ (a >>> 15), 1 | a);
    t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t; return ((t ^ (t >>> 14)) >>> 0) / 4294967296; };
}
const isJunk = name => name.startsWith("junk");

/** PhotoListRefresh.engineUpdate, with an identity shuffle. */
function engineUpdate(deck, folder, cap) {
  if (!folder.length) return null;
  const listed = new Set(folder), junk = new Set(deck.junk);
  const pick = (from, room) => {
    const good = [];
    for (const name of from) { if (good.length >= room) break; if (isJunk(name)) junk.add(name); else good.push(name); }
    return good;
  };
  const removed = deck.pool.filter(n => !listed.has(n));
  const front = pick(folder.filter(n => !deck.known.has(n)), cap);
  const taken = new Set([...deck.pool, ...front]), left = deck.pool.length - removed.length;
  const back = pick(folder.filter(n => !taken.has(n) && !junk.has(n)), cap - left - front.length);
  if (left + front.length + back.length === 0) return null;
  return { removed, front, back, known: listed, junk: new Set([...junk].filter(n => listed.has(n))) };
}

function element() {
  const names = new Set();
  return { style: { setProperty() {} }, offsetWidth: 0, className: "", appendChild() {}, remove() {}, getAnimations: () => [],
    classList: { add: n => names.add(n), remove: (...n) => n.forEach(x => names.delete(x)), contains: n => names.has(n) } };
}

/** The real page scripts on a virtual clock. [mode] "shuffle" beats from the scheduler; "push" loops inside its mode. */
function page(mode, pool, next) {
  let now = 0, ids = 0;
  const timers = new Map(), asked = [];
  const later = (fn, ms = 0) => { timers.set(++ids, { fn, at: now + ms }); return ids; };
  const catalog = pool.slice();
  const photos = pool.map((seed, id) => ({ id, seed, w: 1600, h: 1067, pw: next() }));
  const window = { PHOTOS: photos, shuffled: a => a.slice(), photoUrl: p => { asked.push(p.seed); return p.seed; },
    Android: { isWatching: () => next() < .5 } };
  class VirtualDate extends Date { static now() { return now; } }
  // The scripts pick styles at random too: the same seed must always give the same run.
  const seeded = Object.assign(Object.create(Math), { random: next });
  const sandbox = { window, Date: VirtualDate, Math: seeded, document: { createElement: element }, innerWidth: 1920, innerHeight: 1280,
    screen: { width: 1920, height: 1280 }, addEventListener() {}, removeEventListener() {}, console: { info() {}, warn() {} },
    setTimeout: later, clearTimeout: id => timers.delete(id), requestAnimationFrame: fn => later(fn, 16),
    cancelAnimationFrame: id => timers.delete(id) };
  vm.createContext(sandbox);
  vm.runInContext(read("modes.js"), sandbox);
  const SS = window.SS;
  const run = (ctx, deck) => {
    let loop = null, live = true;
    const step = () => { const p = SS.take(deck, ctx.cursor, ["any"])[0]; ctx.url(p, 1000); };
    step();
    if (mode !== "shuffle") { const again = () => { if (!live) return; step(); loop = later(again, ctx.photoMs); }; loop = later(again, ctx.photoMs); }
    return Object.assign(() => { live = false; timers.delete(loop); }, { ready: Promise.resolve(true), pause() {}, resume() {} });
  };
  SS.MODES = Object.fromEntries(SS.MODE_IDS.map(id => [id, { name: id, run }]));
  vm.runInContext(read("scheduler.js"), sandbox);
  const engine = SS.startEngine({ stage: element(), mode, intervalSec: 30 });
  const settle = () => new Promise(resolve => setImmediate(resolve));
  return {
    engine, asked, timers, settle, SS,
    async advance(ms) {
      const end = now + ms;
      for (;;) {
        await settle();
        const due = [...timers].filter(([, t]) => t.at <= end).sort((a, b) => a[1].at - b[1].at || a[0] - b[0])[0];
        if (!due) break;
        timers.delete(due[0]); now = Math.max(now, due[1].at); due[1].fn();
      }
      now = end;
    },
    /** What the controller does with an update: number the photos, ask, and read the answer back. */
    update(u, max) {
      const admit = names => names.map(seed => {
        let id = catalog.indexOf(seed);
        if (id < 0) id = catalog.push(seed) - 1;
        return photos[id] || (photos[id] = { id, seed, w: 1600, h: 1067, pw: next() });
      });
      const answer = engine.update({ front: admit(u.front), back: admit(u.back), removed: u.removed, max });
      return Array.from(answer, id => catalog[id]);
    },
  };
}

async function sequence({ mode, seed, steps, cap, most, start }) {
  const next = random(seed), int = n => Math.floor(next() * n);
  let made = 0;
  const make = n => Array.from({ length: n }, () => `${next() < .08 ? "junk" : "p"}${made++}`);
  let folder = make(start);
  if (!folder.some(n => !isJunk(n))) folder.push(`p${made++}`);
  const pool = folder.filter(n => !isJunk(n)).slice(0, cap);
  let deck = { pool, known: new Set(folder), junk: new Set(folder.filter(isJunk)) };
  const trace = { cap, pool, known: folder.slice(), junk: [...deck.junk], steps: [] };
  const deleted = [], p = page(mode, pool, next);
  await p.advance(100);
  for (let i = 0; i < steps; i++) {
    const roll = next(), size = next() < .5 ? int(6) : int(most + 1);
    if (roll < .35) folder = folder.concat(make(size));
    else if (roll < .65) { const at = int(folder.length + 1); deleted.push(...folder.splice(at, size)); }
    else if (roll < .75) { deleted.push(...folder); folder = make(size); }                    // replaced outright
    else if (roll < .85) folder = folder.concat(deleted.splice(0, size));                      // put back
    else if (roll < .9 && p.asked.length) folder = folder.filter(n => n !== p.asked.at(-1));   // the one on screen
    else if (roll < .95 && folder.length) folder = [folder[int(folder.length)]];
    if (folder.length > most) deleted.push(...folder.splice(most));
    const where = `${mode} seed ${seed} step ${i}`;
    const u = engineUpdate(deck, folder, cap), step = { folder: folder.slice(), asked: !!u };
    if (u) {
      deck = { pool: p.update(u, cap), known: u.known, junk: u.junk };
      Object.assign(step, { removed: u.removed, front: u.front, back: u.back, page: deck.pool });
      const usable = folder.filter(n => !isJunk(n));
      assert.equal(new Set(deck.pool).size, deck.pool.length, `${where}: a photo is listed twice`);
      assert.equal(deck.pool.length, Math.min(cap, usable.length), `${where}: the page holds what the folder can fill`);
      assert.ok(deck.pool.every(n => folder.includes(n)), `${where}: only photos that exist`);
    }
    trace.steps.push(step);
    const again = p.engine.update({ front: [], back: [], removed: [], max: cap });
    assert.equal(again.length, deck.pool.length, `${where}: both sides agree`);
    assert.ok(again.length > 0, `${where}: never empty`);
    assert.ok(p.timers.size > 0, `${where}: something is due`);
    const from = p.asked.length;
    await p.advance(int(4) * 31_000 + int(2_000));
    assert.ok(p.timers.size > 0, `${where}: something is still due`);
    for (let k = Math.max(1, from); k < p.asked.length; k++) {
      if (deck.pool.length > 1) assert.notEqual(p.asked[k], p.asked[k - 1], `${where}: the same photo twice in a row`);
      assert.ok(deck.pool.includes(p.asked[k]), `${where}: a deleted photo`);
    }
    if (i % 10 === 9) { const count = p.asked.length; await p.advance(95_000); assert.ok(p.asked.length > count, `${where}: the show goes on`); }
  }
  return trace;
}

for (const mode of ["shuffle", "push"]) for (const seed of [1, 2, 3]) {
  test(`300 random changes of 0-600 photos (${mode}, seed ${seed})`, () =>
      sequence({ mode, seed, steps: 300, cap: 300, most: 600, start: 350 }));
}
for (const mode of ["shuffle", "push"]) for (const seed of [11, 12, 13, 14]) {
  test(`400 random changes of a handful of photos (${mode}, seed ${seed})`, () =>
      sequence({ mode, seed, steps: 400, cap: 5, most: 9, start: 4 }));
}

test("an album that came and went leaves the originals playing", async () => {
  const names = (prefix, n) => Array.from({ length: n }, (_, i) => `${prefix}${i}`);
  const originals = names("p", 300), album = names("album", 300);
  const p = page("shuffle", originals, random(5));
  let deck = { pool: originals, known: new Set(originals), junk: new Set() };
  for (const folder of [originals.concat(album), originals]) {
    const u = engineUpdate(deck, folder, 300);
    deck = { pool: p.update(u, 300), known: u.known, junk: u.junk };
  }
  assert.deepEqual(new Set(deck.pool), new Set(originals));
});

test("a change that would leave nothing is not taken, and the show goes on", async () => {
  const p = page("shuffle", ["a", "b"], random(6));
  await p.advance(100);
  assert.equal(p.update({ front: [], back: [], removed: ["a", "b"] }, 300).length, 2);
  const count = p.asked.length;
  await p.advance(65_000);
  assert.ok(p.asked.length > count);
});

test("an idle show whose timer was lost starts again at the next read", async () => {
  const p = page("shuffle", ["a", "b", "c"], random(7));
  await p.advance(5_000);
  // The beat fires, and choosing the next style fails: its clock is spent and nothing replaced it.
  const pick = p.SS.pickNextMode;
  p.SS.pickNextMode = () => { throw new Error("lost beat"); };
  await assert.rejects(p.advance(60_000), /lost beat/);
  p.SS.pickNextMode = pick;
  const count = p.asked.length;
  await p.advance(120_000);
  assert.equal(p.timers.size, 0, "really idle");
  assert.equal(p.asked.length, count, "really idle");
  p.update({ front: [], back: [], removed: [] }, 300);
  assert.ok(p.timers.size > 0, "a beat is due again");
  await p.advance(65_000);
  assert.ok(p.asked.length > count, "the show goes on");
});

test("an empty show keeps a beat due and starts when photos arrive", async () => {
  const p = page("shuffle", [], random(8));
  await p.advance(20_000);
  assert.ok(p.timers.size > 0, "still looking");
  p.update({ front: ["a", "b"], back: [], removed: [] }, 300);
  await p.advance(6_000);
  assert.ok(p.asked.length > 0, "the new photos show");
});

test("the host's model still matches the recording PhotoListRefreshTest replays", async () => {
  const trace = await sequence({ mode: "shuffle", seed: 21, steps: 120, cap: 12, most: 30, start: 15 });
  const text = JSON.stringify(trace) + "\n";
  if (process.env.RECORD === "1") writeFileSync(TRACE, text);
  assert.ok(readFileSync(TRACE, "utf8") === text, "the page or the model changed: re-record with RECORD=1");
});

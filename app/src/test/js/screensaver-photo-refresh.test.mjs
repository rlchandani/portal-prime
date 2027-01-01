// The running engine page takes a changed photo list in place (scheduler.js update, modes.js mergeDeck).
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { dirname, join } from "node:path";
import vm from "node:vm";
import test from "node:test";
import assert from "node:assert/strict";

const root = join(dirname(fileURLToPath(import.meta.url)), "../../main/assets/screensaver");
const read = name => readFileSync(join(root, name), "utf8");
const photo = (seed, pw = 0) => ({ seed, w: 1600, h: 1067, pw });
const seeds = list => Array.from(list, p => p.seed).join("");

function element() {
  const names = new Set();
  return { style: { setProperty() {} }, offsetWidth: 0, className: "", children: [], removed: false,
    classList: { add: n => names.add(n), remove: (...n) => n.forEach(x => names.delete(x)), contains: n => names.has(n) },
    appendChild(child) { this.children.push(child); }, remove() { this.removed = true; }, getAnimations: () => [] };
}

/** The real scheduler over a one-photo mode; `show()` asks for the next photo as a mode does. */
async function engine(photos, watching = false, mode = "kenBurns") {
  const runs = [], urls = [];
  const window = { PHOTOS: photos, shuffled: a => a.slice(), photoUrl: p => { urls.push(p.seed); return p.seed; },
    Android: { isWatching: () => watching } };
  const sandbox = { window, document: { createElement: element }, innerWidth: 1920, innerHeight: 1280,
    screen: { width: 1920, height: 1280 }, addEventListener() {}, removeEventListener() {}, console: { info() {}, warn() {} },
    requestAnimationFrame: fn => setImmediate(fn), cancelAnimationFrame: clearImmediate,
    setTimeout: () => 0, clearTimeout() {} };
  vm.createContext(sandbox);
  vm.runInContext(read("modes.js"), sandbox);
  const SS = window.SS;
  SS.MODES = { [mode]: { name: "t", run(ctx, deck) {
    const run = { ctx, deck, show: () => { const p = SS.take(deck, ctx.cursor, ["any"])[0]; ctx.url(p, 1000); return p.seed; } };
    runs.push(run);
    return Object.assign(() => {}, { ready: Promise.resolve(true), pause() {}, resume() {} });
  } } };
  vm.runInContext(read("scheduler.js"), sandbox);
  const stage = element();
  const running = SS.startEngine({ stage, mode, intervalSec: 30 });
  await new Promise(resolve => setTimeout(resolve, 20));
  return { SS, running, runs, stage, change: c => running.update({ front: [], back: [], removed: [], max: 300, ...c }) };
}

test("new photos come next, shown stay shown, deleted drop out, order is kept", async () => {
  const e = await engine([..."abcdef"].map(s => photo(s)));
  const run = e.runs[0];
  assert.equal(run.show() + run.show(), "ab");
  const layers = e.stage.children.length;
  assert.equal(e.change({ front: [photo("x"), photo("y")], removed: ["a", "d"] }).length, 6, "answers with its list");
  assert.equal(e.stage.children.length, layers, "no new composition");
  assert.equal(e.stage.children.at(-1).removed, false, "the visible one stays");
  assert.equal([1, 2, 3, 4, 5, 6].map(run.show).join(""), "xycefb");
});

test("a new photo still comes first when faces lead the deck", async () => {
  const e = await engine([photo("a", .9), photo("b", .8), photo("c", .1)], true);
  assert.equal(e.runs[0].show(), "a");
  e.change({ front: [photo("x")] });
  e.running.next();
  assert.equal(e.runs[1].show(), "x");
  assert.equal(e.runs[1].show(), "b");
});

test("backfill waits at the end and an empty change changes nothing", async () => {
  const e = await engine([..."abc"].map(s => photo(s)));
  e.runs[0].show();
  e.change({});
  assert.equal(seeds(e.runs[0].deck), "abc");
  e.change({ removed: ["b"], back: [photo("z")] });
  assert.equal(seeds(e.runs[0].deck), "acz");
});

test("a strip that is running is dealt again from the day's photos, which come in front", async () => {
  const e = await engine([..."abcdef"].map(s => photo(s)), false, "filmstrip");
  assert.equal(e.runs.length, 1);
  e.change({ removed: ["a", "b", "c", "d"], front: [..."uvwx"].map(s => photo(s)), max: 6 });
  assert.equal(e.runs.length, 2, "a new strip");
  assert.equal([1, 2, 3, 4].map(e.runs[1].show).join(""), "uvwx");
  e.change({ removed: ["u"], back: [photo("z")], max: 6 });
  assert.equal(e.runs.length, 2, "a photo that only fills up doesn't disturb it");
});

test("over the cap the photos shown longest ago leave first", async () => {
  const { SS } = await engine([photo("a")]);
  const next = SS.mergeDeck([..."abcde"].map(s => photo(s)), 7, [photo("x"), photo("y")], [], 5);
  assert.equal(seeds(next.deck), "xycde");
  assert.equal(next.cursor, 0);
});

test("a remembered place follows its photo, or the next one left", async () => {
  const { SS } = await engine([photo("a")]);
  const before = [..."abcd"].map(s => photo(s)), after = [..."xacd"].map(s => photo(s));
  assert.equal(SS.remapStart(before, after, 0), 1);
  assert.equal(SS.remapStart(before, after, 1), 2);
  assert.equal(SS.remapStart(before, after, 6), 2);
});

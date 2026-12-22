// Swiping photos with a finger (scheduler.js swipe / swipeEnd): the photo follows, the neighbour slides in.
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { dirname, join } from "node:path";
import vm from "node:vm";
import test from "node:test";
import assert from "node:assert/strict";

const root = join(dirname(fileURLToPath(import.meta.url)), "../../main/assets/screensaver");
const read = name => readFileSync(join(root, name), "utf8");
const photo = seed => ({ seed, w: 1600, h: 1067, pw: 0 });
/** Lets queued frames and promises finish: turns of the event loop, since on a busy Mac 20 ms alone can pass before them. */
const settle = async () => {
  await new Promise(resolve => setTimeout(resolve, 20));
  for (let turn = 0; turn < 20; turn++) await new Promise(resolve => setImmediate(resolve));
};
const W = 1000;

function element() {
  const names = new Set();
  const node = { style: { setProperty() {} }, offsetWidth: 0, children: [], removed: false,
    classList: { add: (...n) => n.forEach(x => names.add(x)), remove: (...n) => n.forEach(x => names.delete(x)), contains: n => names.has(n) },
    appendChild(child) { this.children.push(child); }, remove() { this.removed = true; }, getAnimations: () => [] };
  Object.defineProperty(node, "className", { get: () => [...names].join(" "),
    set: v => { names.clear(); v.split(" ").filter(Boolean).forEach(n => names.add(n)); } });
  return node;
}

/** The real scheduler over a one-photo mode, with a hand-driven clock. */
async function engine(seeds, { mode = "kenBurns", enabledModes, hold = false, modes = ["kenBurns"], onPhotos } = {}) {
  const runs = [], timers = new Map();
  let ids = 0, gate = null, fail = false, late = 0;
  const window = { PHOTOS: [...seeds].map(photo), shuffled: a => a.slice(), photoUrl: p => p.seed, Android: {} };
  const sandbox = { window, document: { createElement: element }, innerWidth: W, innerHeight: 700,
    screen: { width: W, height: 700 }, addEventListener() {}, removeEventListener() {}, console: { info() {}, warn() {} },
    requestAnimationFrame: fn => setImmediate(fn), cancelAnimationFrame: clearImmediate,
    Date: class extends Date { static now() { return Date.now() + late; } },
    setTimeout: (fn, ms) => { timers.set(++ids, { fn, ms }); return ids; }, clearTimeout: id => timers.delete(id) };
  vm.createContext(sandbox);
  vm.runInContext(read("modes.js"), sandbox);
  const SS = window.SS;
  const run = id => ({ name: id, run(ctx, deck) {
    const start = ctx.cursor.i, p = SS.take(deck, ctx.cursor, ["any"])[0];
    ctx.url(p, 1000);
    if (ctx.shown) ctx.shown([p]);
    const scene = { id, seed: p.seed, layer: ctx.root, ctx, deck, paused: false, gone: false };
    runs.push(scene);
    if (ctx.record) ctx.record(start);
    const ok = !fail;
    const ready = gate ? gate.then(() => ok) : Promise.resolve(ok);
    return Object.assign(() => { scene.gone = true; }, { ready, pause() { scene.paused = true; }, resume() { scene.paused = false; } });
  } });
  SS.MODES = Object.fromEntries(modes.map(id => [id, run(id)]));
  vm.runInContext(read("scheduler.js"), sandbox);
  const stage = element();
  const running = SS.startEngine({ stage, mode, enabledModes, intervalSec: 30, onPhotos });
  await settle();
  let open = () => {};
  const e = { SS, running, runs, stage, timers,
    slow() { gate = new Promise(resolve => { open = resolve; }); }, open: async () => { open(); gate = null; await settle(); },
    failing(on) { fail = on; }, tick(ms) { late += ms; },
    /** Runs the pending timer of [ms] or less (the settle), oldest first. */
    fire(max = 400) { for (const [id, t] of [...timers]) if (t.ms <= max) { timers.delete(id); t.fn(); } },
    beat: () => [...timers.values()].filter(t => t.ms > 10000),
    x: scene => { const m = /translate3d\((-?[\d.]+)px/.exec(scene.layer.style.transform || ""); return m ? Number(m[1]) : null; } };
  return e;
}
const live = e => e.runs.filter(r => !r.gone).map(r => r.seed).join("");

test("the photo follows the finger with the next one beside it, and slides forwards", async () => {
  const e = await engine("abc");
  assert.equal(e.running.swipe(-.05), true);
  await settle();
  e.running.swipe(-.4);
  const [a, b] = e.runs;
  assert.equal(b.seed, "b");
  assert.equal(e.x(a), -400);
  assert.equal(e.x(b), 600);
  assert.equal(a.layer.style.overflow + b.layer.style.overflow, "hiddenhidden", "a pan never covers the other photo");
  assert.equal(a.paused, true, "the photo's own motion rests under the finger");
  e.running.swipeEnd("next", .001);
  assert.equal(e.x(a), -W);
  assert.equal(e.x(b), 0);
  assert.match(b.layer.style.transition, /^transform \d+ms/);
  assert.equal(a.layer.removed, false);
  e.fire();
  assert.equal(a.gone, true);
  assert.equal(live(e), "b");
});

test("dragging right brings the previous photo from the left", async () => {
  const e = await engine("abc");
  e.running.next(); await settle(); e.fire(2000);
  assert.equal(live(e), "b");
  e.running.swipe(.05); await settle(); e.running.swipe(.3);
  const back = e.runs.at(-1);
  assert.equal(back.seed, "a");
  assert.equal(e.x(back), -700);
  e.running.swipeEnd("previous", 0); e.fire();
  assert.equal(live(e), "a");
  e.running.next(); await settle(); e.fire(2000);
  assert.equal(live(e), "b", "history goes on from there");
});

test("letting go early settles back and skips nothing", async () => {
  const e = await engine("abc");
  e.running.swipe(-.05); await settle(); e.running.swipe(-.2);
  e.running.swipeEnd("", 0);
  assert.equal(e.x(e.runs[0]), 0);
  assert.equal(e.x(e.runs[1]), W);
  e.fire();
  assert.equal(live(e), "a");
  assert.equal(e.runs[0].paused, false, "it moves again");
  e.running.next(); await settle(); e.fire(2000);
  assert.equal(live(e), "b", "the neighbour is still next");
});

test("turning round under the finger swaps the neighbour", async () => {
  const e = await engine("abcd");
  e.running.next(); await settle(); e.fire(2000);
  e.running.swipe(-.2); await settle();
  assert.equal(e.runs.at(-1).seed, "c");
  e.running.swipe(.2); await settle();
  assert.equal(e.runs.at(-1).seed, "a");
  assert.equal(live(e), "ba", "never more than one neighbour");
  e.running.swipeEnd("", 0); e.fire();
  e.running.next(); await settle(); e.fire(2000);
  assert.equal(live(e), "c");
});

test("the first photo only gives a little, and one photo has no neighbours", async () => {
  const e = await engine("abc");
  e.running.swipe(.5); await settle(); e.running.swipe(.6);
  assert.equal(e.runs.length, 1);
  assert.ok(e.x(e.runs[0]) > 0 && e.x(e.runs[0]) < W * .13);
  e.running.swipeEnd("previous", .01); e.fire();
  assert.equal(live(e), "a");
  const one = await engine("a");
  one.running.swipe(-.5); await settle();
  assert.equal(one.runs.length, 1);
  one.running.swipeEnd("next", .01); one.fire();
  assert.equal(live(one), "a");
});

test("a photo that is still loading arrives by the usual dissolve", async () => {
  const e = await engine("abc");
  e.slow();
  e.running.swipe(-.1); e.running.swipe(-.5);
  assert.ok(e.x(e.runs[0]) > -W * .13, "never drags half a black screen in");
  e.running.swipeEnd("next", .001);
  assert.equal(e.x(e.runs[0]), 0);
  assert.equal(live(e), "ab");
  await e.open();
  const b = e.runs[1].layer;
  assert.equal(b.classList.contains("on"), true);
  assert.equal(b.style.transform, "");
  assert.equal(b.style.opacity, "");
  e.fire(2000);
  assert.equal(live(e), "b");
});

test("it takes hold when the photo becomes ready mid-drag", async () => {
  const e = await engine("abc");
  e.slow();
  e.running.swipe(-.1); e.running.swipe(-.5);
  await e.open();
  assert.equal(e.x(e.runs[0]), -500);
  assert.equal(e.x(e.runs[1]), 500);
});

test("a photo that fails to load leaves the current one and the show going", async () => {
  const e = await engine("abc", { mode: "shuffle", enabledModes: ["kenBurns"] });
  const beats = e.beat().length;
  e.failing(true);
  e.running.swipe(-.1); await settle(); e.running.swipe(-.5);
  assert.equal(live(e), "a");
  e.running.swipeEnd("", 0); e.fire();
  assert.equal(live(e), "a");
  assert.equal(e.beat().length, beats, "the shuffle beat is back");
});

test("the list can change under the finger", async () => {
  const e = await engine("abcd");
  e.running.swipe(-.1); await settle(); e.running.swipe(-.3);
  const layers = e.stage.children.length;
  assert.ok(e.running.update({ front: [photo("x")], back: [], removed: ["d"], max: 300 }));
  assert.equal(e.stage.children.length, layers, "nothing on screen moves");
  assert.equal(e.x(e.runs[1]), 700);
  e.running.swipeEnd("next", 0); e.fire();
  assert.equal(live(e), "b");
  e.running.next(); await settle(); e.fire(2000);
  assert.equal(live(e), "x");
});

test("a cancelled swipe over a changed list goes on with a photo not yet seen", async () => {
  const e = await engine("abcd");
  e.running.swipe(-.1); await settle(); e.running.swipe(-.2);
  e.running.update({ front: [photo("x")], back: [], removed: ["c"], max: 300 });
  e.running.swipeEnd("", 0); e.fire();
  const seen = [];
  for (let i = 0; i < 3; i++) { e.running.next(); await settle(); e.fire(2000); seen.push(live(e)); }
  assert.deepEqual(seen.slice().sort(), ["b", "d", "x"]);
});

test("a host pause, a turn or a stop drops the swipe at once", async () => {
  const e = await engine("abc");
  e.running.swipe(-.1); await settle(); e.running.swipe(-.4);
  e.running.pause();
  assert.equal(e.x(e.runs[0]), 0);
  assert.equal(live(e), "a");
  assert.equal(e.runs[0].paused, true);
  assert.equal(e.running.swipe(-.5), false, "a hidden frame takes no swipe");
  e.running.resume();
  assert.equal(e.runs[0].paused, false);
  e.running.swipe(-.1); await settle();
  e.running.stop();
  assert.equal(live(e), "");
});

test("auto-advance waits for the finger and keeps its remaining time", async () => {
  const e = await engine("abc", { mode: "shuffle", enabledModes: ["kenBurns"] });
  assert.equal(e.beat().length, 1);
  e.running.swipe(-.1); await settle();
  assert.equal(e.beat().length, 0);
  e.running.swipeEnd("", 0); e.fire();
  assert.equal(e.beat().length, 1);
});

test("without a swipe in progress the end of one is the ordinary change", async () => {
  const e = await engine("abc");
  e.running.swipeEnd("next", 0); await settle(); e.fire(2000);
  assert.equal(live(e), "b");
  assert.equal(e.runs[1].layer.style.transform, undefined, "a dissolve, as before");
  e.running.swipeEnd("", 0); await settle();
  assert.equal(live(e), "b");
});

test("filmstrip keeps its own way of moving", async () => {
  const e = await engine("abc", { mode: "filmstrip", modes: ["filmstrip"] });
  assert.equal(e.running.swipe(-.3), false);
  assert.equal(e.runs.length, 1);
});

test("the photos on screen are reported, for the capture date", async () => {
  const shown = [];
  const e = await engine("abc", { onPhotos: ps => shown.push(Array.from(ps, p => p.seed).join("")) });
  assert.deepEqual(shown, ["a"]);
  e.running.swipe(-.1); await settle(); e.running.swipe(-.4);
  assert.deepEqual(shown, ["a", ""], "no date while two photos are in view");
  e.running.swipeEnd("", 0); e.fire();
  assert.deepEqual(shown.splice(0), ["a", "", "a"]);
  e.running.swipe(-.1); await settle(); e.running.swipe(-.4);
  e.running.swipeEnd("next", 0);
  assert.deepEqual(shown, ["", "b"]);
  const off = await engine("abc");
  assert.equal(off.runs[0].ctx.shown, undefined, "nothing is reported with the setting off");
});

test("a neighbour that cannot be built at all is dropped quietly", async () => {
  const e = await engine("abc");
  const run = e.SS.MODES.kenBurns.run;
  e.SS.MODES.kenBurns.run = () => { throw new Error("no"); };
  e.running.swipe(-.1); await settle(); e.running.swipe(-.5);
  assert.ok(e.x(e.runs[0]) > -W * .13);
  e.SS.MODES.kenBurns.run = run;
  e.running.swipeEnd("next", 0); e.fire();
  assert.equal(live(e), "a");
  e.running.next(); await settle(); e.fire(2000);
  assert.equal(live(e), "b");
});

// ---- Every way a drag can end, or not end -------------------------------------------------------
const lost = e => { for (const [id, t] of [...e.timers]) if (t.ms === 10000) { e.timers.delete(id); t.fn(); } };
const dragged = async (options = {}) => {
  const e = await engine("abcd", options);
  e.running.swipe(-.1); await settle(); e.running.swipe(-.4);
  return e;
};
const runsAgain = async (e, shown = "a") => {
  assert.equal(live(e), shown);
  assert.equal(e.runs.filter(r => !r.gone).at(-1).paused, false, "the photo moves again");
  assert.equal(e.x(e.runs.filter(r => !r.gone)[0]) || 0, 0);
  e.running.next(); await settle(); e.fire(2000);
  assert.equal(live(e).length, 1); assert.notEqual(live(e), shown);
};

test("a finger whose end is never told is let go after ten seconds", async () => {
  for (const mode of ["kenBurns", "shuffle"]) {
    const e = await dragged({ mode, enabledModes: ["kenBurns"] });
    assert.equal([...e.timers.values()].filter(t => t.ms === 10000).length, 1, "one watchdog, not one per move");
    lost(e);
    if (mode === "shuffle") assert.equal(e.beat().length, 1, "and the show's clock is back");
    await runsAgain(e);
  }
});

test("a watchdog that was lost too is made good by the next photo-list read", async () => {
  const e = await dragged({ mode: "shuffle", enabledModes: ["kenBurns"] });
  e.timers.clear();
  e.tick(9000);
  e.running.update({ front: [], back: [], removed: [], max: 300 });
  assert.equal(live(e), "ab", "a finger that may still be there keeps the photo");
  e.tick(1500);
  e.running.update({ front: [], back: [], removed: [], max: 300 });
  assert.equal(e.beat().length, 1);
  await runsAgain(e);
});

test("a settle whose timer was lost is finished by the next photo-list read", async () => {
  const e = await dragged();
  e.running.swipeEnd("", 0); e.timers.clear(); e.tick(11000);
  e.running.update({ front: [], back: [], removed: [], max: 300 });
  await runsAgain(e);
});

test("each ending leaves a moving photo and no watchdog", async () => {
  const endings = {
    released: e => { e.running.swipeEnd("", 0); e.fire(); },
    "released the other way": e => { e.running.swipeEnd("previous", 0); e.fire(); },
    paused: e => { e.running.pause(); e.running.resume(); },
    "host command": e => { e.running.swipeEnd("", 0); e.running.swipeEnd("", 0); e.fire(); },
    "end told twice": e => { e.running.swipeEnd("", 0); e.fire(); e.running.swipeEnd("", 0); },
  };
  for (const [name, end] of Object.entries(endings)) {
    const e = await dragged();
    end(e);
    assert.equal([...e.timers.values()].filter(t => t.ms === 10000).length, 0, name);
    await runsAgain(e);
  }
  const gone = await dragged();
  gone.running.swipeEnd("next", .001); gone.fire();
  assert.equal([...gone.timers.values()].filter(t => t.ms === 10000).length, 0);
  await runsAgain(gone, "b");
});

test("a finger that comes back after the watchdog takes hold again", async () => {
  const e = await dragged();
  lost(e);
  e.running.swipe(-.3); await settle(); e.running.swipe(-.5);
  e.running.swipeEnd("next", 0); e.fire();
  assert.equal(live(e), "b");
});

test("a neighbour that isn't ready yet is hidden without a fade when the photo is let go", async () => {
  const e = await engine("abc");
  e.slow();
  e.running.swipe(-.1); e.running.swipe(-.5);
  const layer = e.runs[1].layer, log = [];
  const style = new Proxy(layer.style, { set(o, k, v) { o[k] = v; log.push(k + "=" + v); return true; } });
  Object.defineProperty(layer, "style", { value: style });
  Object.defineProperty(layer, "offsetWidth", { get: () => { log.push("layout"); return 0; } });
  e.running.swipeEnd("next", .001);
  const at = what => log.indexOf(what);
  assert.ok(at("opacity=") >= 0 && at("opacity=") < at("layout"), log.join(" "));
  assert.ok(at("layout") < at("transition="), "the fade comes back only after the layer is hidden: " + log.join(" "));
  assert.ok(at("transform=") > at("opacity="), "never in place while still opaque");
  await e.open();
});

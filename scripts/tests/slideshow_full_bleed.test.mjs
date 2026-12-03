/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
// Owner review 2026-12-01: paper styles use the whole screen. Framed stands full height like Whole
// photo when that clears the clock; the gallery wall and Polaroid table use the space above the
// clock. Every layout still keeps clear of the clock and calendar reservations.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import vm from 'node:vm';
import { createSceneFixture } from './helpers/slideshow_scene_fixture.mjs';

const assets = new URL('../../app/src/main/assets/screensaver/', import.meta.url);
function load(bounds) {
  const context = vm.createContext({
    Android: { getPhotos: () => '[]', getPhotoLayoutBounds: bounds ? () => JSON.stringify(bounds) : undefined },
    document: { createElement: () => ({ style: {} }) }, innerWidth: 1920, innerHeight: 1280 });
  context.window = context;
  for (const file of ['photos.js', 'lib-engine.js', 'modes.js'])
    vm.runInContext(readFileSync(new URL(file, assets), 'utf8'), context, { filename: file });
  return context.SS;
}
const near = (a, b, eps = 1e-6) => assert.ok(Math.abs(a - b) < eps, `${a} != ${b}`);
const ctxOf = (W, H) => ({ root: { clientWidth: W, clientHeight: H }, W, H });
const plain = value => JSON.parse(JSON.stringify(value));
// The Portal+ (1920 x 1280 CSS px) with the Hearthpane clock bottom-left, published in window px.
const PORTAL = { width: 2160, height: 1440, occupied: [{ left: 22, top: 1188, right: 330, bottom: 1388 }] };
const CLOCK_CSS = { x: 22 / 1.125, y: 1188 / 1.125, right: 330 / 1.125, bottom: 1388 / 1.125 };

test('photoOccupied: null without a host snapshot, else the reservations in CSS px', () => {
  assert.equal(load(null).photoOccupied(ctxOf(1920, 1280)), null);
  const [clock] = load(PORTAL).photoOccupied(ctxOf(1920, 1280));
  for (const k of ['x', 'y', 'right', 'bottom']) near(clock[k], CLOCK_CSS[k]);
});

test('freeRects: an untouched area stays whole; a corner clock leaves beside-it and above-it regions', () => {
  const SS = load(null), area = { x: 0, y: 0, w: 1920, h: 1280 };
  assert.deepEqual(plain(SS.freeRects(area, [])), [area]);
  assert.deepEqual(plain(SS.freeRects(area, null)), [area]);
  const regions = SS.freeRects(area, [CLOCK_CSS]);
  near(regions[0].x, CLOCK_CSS.right); near(regions[0].w, 1920 - CLOCK_CSS.right); near(regions[0].h, 1280);
  assert.ok(regions.some(r => r.x === 0 && r.w === 1920 && Math.abs(r.h - CLOCK_CSS.y) < 1e-6),
    'the full width above the clock is a free region');
  for (let i = 1; i < regions.length; i++)
    assert.ok(regions[i - 1].w * regions[i - 1].h >= regions[i].w * regions[i].h, 'largest first');
});

test('photoLayoutArea keeps its shipped geometry: the largest free region inset by the paper pad', () => {
  const SS = load(PORTAL), area = SS.photoLayoutArea(ctxOf(1920, 1280)), pad = 1280 * .028;
  near(area.x, CLOCK_CSS.right + pad); near(area.y, pad);
  near(area.w, 1920 - CLOCK_CSS.right - pad * 2); near(area.h, 1280 - pad * 2);
  // Before the host has measured its overlays the shipped lower strip stays reserved.
  const standalone = load(null).photoLayoutArea(ctxOf(1920, 1280));
  near(standalone.y + standalone.h + pad, 1280 - 180);
});

test('photoLayoutAreas lists several padded regions, the first being photoLayoutArea', () => {
  const SS = load(PORTAL), ctx = ctxOf(1920, 1280), areas = SS.photoLayoutAreas(ctx, 3);
  assert.ok(areas.length >= 2);
  assert.deepEqual(plain(areas[0]), plain(SS.photoLayoutArea(ctx)));
  assert.ok(areas.some(a => a.x < CLOCK_CSS.right && a.y + a.h <= CLOCK_CSS.y), 'a region above the clock');
});

test('photoLayoutScreen: the whole screen less a 16 px pad once the host has measured, else null', () => {
  assert.equal(load(null).photoLayoutScreen(ctxOf(1920, 1280)), null);
  const screen = load(PORTAL).photoLayoutScreen(ctxOf(1920, 1280));
  assert.deepEqual(plain(screen.area), { x: 16, y: 16, w: 1888, h: 1248 });
  assert.equal(screen.occupied.length, 1);
});

test('touchesReserved and largestFree', () => {
  const SS = load(null), clock = [CLOCK_CSS];
  assert.equal(SS.touchesReserved({ x: 0, y: 900, w: 300, h: 300 }, clock), true);
  assert.equal(SS.touchesReserved({ x: 300, y: 900, w: 300, h: 300 }, clock), false, 'edges may meet');
  assert.equal(SS.touchesReserved({ x: 0, y: 0, w: 10, h: 10 }, null), false);
  const cell = { x: 0, y: 640, w: 640, h: 640 }, free = SS.largestFree(cell, clock);
  assert.equal(SS.touchesReserved(free, clock), false);
  near(free.y, 640); near(free.h, CLOCK_CSS.y - 640); near(free.w, 640);
  assert.deepEqual(plain(SS.largestFree({ x: 900, y: 0, w: 100, h: 100 }, clock)), { x: 900, y: 0, w: 100, h: 100 });
});

// ---- Scenes on the Portal+ with the clock bottom-left -------------------------------------
const W = 2160, H = 1440, CLOCK = { left: 22, top: 1188, right: 330, bottom: 1388 };
const portraits = Array.from({ length: 12 }, (_, i) => ({ seed: 'p' + i, w: 1200, h: 1600 }));
const landscapes = Array.from({ length: 12 }, (_, i) => ({ seed: 'l' + i, w: 1600, h: 1000 }));
function scene(mode, photos, occupied = [CLOCK], random = .5) {
  return createSceneFixture({ mode, photos, W, H, random,
    configureWindow(window) {
      window.Android = { getPhotoLayoutBounds: () => JSON.stringify({ width: W, height: H, occupied }) };
    } });
}
const px = v => parseFloat(v);
const clear = (box, areas) => areas.every(a => box.right <= a.left || box.left >= a.right ||
  box.bottom <= a.top || box.top >= a.bottom);
const live = r => r.prints().filter(image => image.style.backgroundImage?.startsWith('url('));

function framedBox(r) {
  const print = live(r).at(-1), edge = print.parent.parent.parent;
  const d = Math.min(6, W * .08, H * .08), w = px(print.style.width), h = px(print.style.height);
  return { left: px(edge.style.left), top: px(edge.style.top),
    right: px(edge.style.left) + w + d * 2, bottom: px(edge.style.top) + h + d * 2, w, h };
}

test('Framed: a portrait print stands the full height, centred, clear of the clock', async () => {
  const r = scene('framed', portraits);
  try {
    assert.equal(await r.cleanup.ready, true);
    const box = framedBox(r);
    near(box.top, 0); near(box.bottom, H);
    near((box.left + box.right) / 2, W / 2);
    assert.ok(clear(box, [CLOCK]), 'the print stays beside the clock');
  } finally { r.cleanup(); }
});

test('Framed: a print that would run into the clock keeps the largest free area', async () => {
  const r = scene('framed', landscapes);
  try {
    assert.equal(await r.cleanup.ready, true);
    const box = framedBox(r);
    assert.ok(clear(box, [CLOCK]), 'a wide print never covers the clock');
    assert.ok(box.left >= CLOCK.right, 'it sits beside the clock');
  } finally { r.cleanup(); }
});

function wallCells(r) {
  return live(r).map(image => {
    const c = image.parent, left = px(c.style.left), top = px(c.style.top);
    return { left, top, right: left + px(c.style.width), bottom: top + px(c.style.height),
      area: px(c.style.width) * px(c.style.height) };
  });
}

test('Gallery wall: uses the space above the clock and shows the photos larger', async () => {
  const notched = scene('galleryWall', portraits);
  // The same photos with a full-height left panel can only use the region beside the clock.
  const panel = scene('galleryWall', portraits, [{ left: 0, top: 0, right: CLOCK.right, bottom: H }]);
  try {
    assert.equal(await notched.cleanup.ready, true);
    assert.equal(await panel.cleanup.ready, true);
    const cells = wallCells(notched), beside = wallCells(panel);
    assert.equal(cells.length, 10);
    for (const c of cells) {
      assert.ok(c.left >= 0 && c.top >= 0 && c.right <= W && c.bottom <= H, 'on screen');
      assert.ok(clear(c, [CLOCK]), 'no tile covers the clock');
    }
    assert.ok(Math.min(...cells.map(c => c.left)) < CLOCK.right, 'a tile sits above the clock');
    const total = list => list.reduce((s, c) => s + c.area, 0);
    assert.ok(total(cells) > total(beside), 'the wall is larger than beside-the-clock only');
  } finally { notched.cleanup(); panel.cleanup(); }
});

function polaroidBox(card) {
  const w = px(card.style.width), h = px(card.style.height);
  const angle = Math.abs(Number(/rotate\(([-\d.]+)deg\)/.exec(card.style.transform)[1])) * Math.PI / 180;
  const bw = w * Math.cos(angle) + h * Math.sin(angle), bh = w * Math.sin(angle) + h * Math.cos(angle);
  const cx = px(card.style.left) + w / 2, cy = px(card.style.top) + h / 2;
  return { left: cx - bw / 2, top: cy - bh / 2, right: cx + bw / 2, bottom: cy + bh / 2, area: w * h };
}

test('Polaroid: prints use the space above the clock, stay clear of it and about one size', async () => {
  const r = scene('polaroid', portraits, [CLOCK], .99);
  try {
    assert.equal(await r.cleanup.ready, true);
    const boxes = live(r).filter(image => !r.slot(image).classList.contains('retired'))
      .map(image => polaroidBox(r.slot(image)));
    assert.equal(boxes.length, 6);
    for (const b of boxes) {
      assert.ok(b.left >= 0 && b.top >= 0 && b.right <= W && b.bottom <= H, 'on screen');
      assert.ok(clear(b, [CLOCK]), 'no print covers the clock');
    }
    assert.ok(Math.min(...boxes.map(b => b.left)) < CLOCK.right, 'a print sits above the clock');
    const areas = boxes.map(b => b.area);
    assert.ok(Math.min(...areas) / Math.max(...areas) > .6, 'no print is shrunk beside the others');
  } finally { r.cleanup(); }
});

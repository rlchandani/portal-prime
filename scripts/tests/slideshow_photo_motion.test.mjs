/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { GALLERY_DOODLE, VECTOR_DOODLES, createSceneFixture } from './helpers/slideshow_scene_fixture.mjs';

const steadyModes = ['kenBurns', 'diptych', 'framed', 'push', 'memories',
  'panorama', 'mosaic', 'cinema', 'heroSidebar'];
const allModes = [...steadyModes, 'galleryWall', 'polaroid', 'filmstrip'];
const photographs = () => Array.from({ length: 16 }, (_, i) => ({
  seed: 'motion-' + i,
  w: i % 3 === 0 ? 10000 : i % 3 === 1 ? 400 : 1600,
  h: i % 3 === 1 ? 16000 : 1000,
}));
const fixture = (mode, options) => createSceneFixture({ mode, photos: photographs(), ...options });
const photoClasses = ['ss-hero', 'ss-img', 'ss-print', 'ss-pan', 'ss-ph'];
const photos = r => r.nodes().filter(node =>
  photoClasses.some(name => node.classList.contains(name)) &&
  node.style.backgroundImage?.startsWith('url('));
function scene(image) {
  let node = image;
  while (node.parent && !node.classList.contains('on')) node = node.parent;
  return node;
}
function still(r, image) {
  const style = r.computed(image);
  assert.equal(style.animation || 'none', 'none', 'A steady photo must not run a transform animation');
  assert.equal(style['will-change'] || 'auto', 'auto', 'A still photo must not request a compositor layer');
}
function snapshot(r) {
  return {
    nodes: r.nodes().map(node => ({ classes: node.className, style: { ...node.style },
      computed: r.computed(node), opacity: node.opacity() })),
    cursor: r.cursor.i,
    resources: r.resolutions.map(({ photo, edge, url }) => ({ seed: photo.seed, edge, url })),
    loads: r.loads.map(load => load.url),
    timers: [...r.pending.values()].map(task => task.at),
  };
}

// Snapshots reviewed with the vector doodles: each tile value maps back to the vector it replaced, so
// a hash still matches only if nothing but the doodle source changed.
function vectorDoodleSnapshot(r) {
  const state = snapshot(r);
  const legacy = value => typeof value !== 'string' ? value
    : VECTOR_DOODLES.reduce((text, [tile, vector]) => text.replaceAll(tile, vector), value);
  for (const node of state.nodes) {
    node.style = Object.fromEntries(Object.entries(node.style).map(([k, v]) => [k, legacy(v)]));
    node.computed = Object.fromEntries(Object.entries(node.computed).map(([k, v]) => [k, legacy(v)]));
  }
  return state;
}

// Polaroid was reviewed with its live box-shadow and paper on the print. Both now sit on the print's
// pseudo layers, and only prints under 224 px a side (these 10:1 and 1:40 photos) keep the live
// shadow by class (slideshow_polaroid_shadow.test.mjs), so map the print's declarations back.
const PRINT_SHADOW = '0 30px 64px -16px rgba(0,0,0,0.75)';
function printShadowSnapshot(r) {
  const state = vectorDoodleSnapshot(r);
  for (const node of state.nodes) {
    const classes = node.classes.split(/\s+/);
    if (!classes.includes('ss-polaroid')) continue;
    assert.equal(node.computed.isolation, 'isolate');
    if (classes.includes('ss-live-shadow')) assert.equal(node.computed['box-shadow'], PRINT_SHADOW);
    else assert.equal(node.computed['box-shadow'], undefined);
    node.classes = classes.filter(name => name !== 'ss-live-shadow').join(' ');
    node.computed = Object.fromEntries(Object.entries(node.computed).flatMap(([key, value]) =>
      key === 'isolation' ? [['background', '#fbfaf6']]
        : key === 'border-radius' ? [[key, value], ['box-shadow', PRINT_SHADOW]]
          : key === 'box-shadow' ? [] : [[key, value]]));
  }
  return state;
}

function galleryGoldenSnapshot(r) {
  const state = snapshot(r);
  for (const node of state.nodes) {
    const classes = node.classes.split(/\s+/);
    if (classes.includes('gallery-wall') || classes.includes('ss-gcell')) {
      assert.equal(node.computed.background, '#1c1b19', 'Gallery matte must remain opaque');
      assert.equal(node.computed['background-image'], GALLERY_DOODLE);
      assert.equal(node.computed['background-size'], '480px 360px');
      delete node.computed['background-image'];
      delete node.computed['background-size'];
    }
    if (!classes.includes('gallery-photo')) continue;
    assert.equal(node.computed['background-color'], '#1c1b19',
      'The incoming matte must cover outgoing-photo margins before retirement');
    if (node.style.backgroundSize === undefined) {
      assert.equal(node.style.backgroundImage, 'none', 'Only unused slots lack composed backgrounds');
      continue;
    }
    assert.equal(node.style.backgroundSize, 'contain, 480px 360px');
    assert.equal(node.style.backgroundPosition, 'center, left top');
    assert.equal(node.style.backgroundRepeat, 'no-repeat, repeat');
    assert.equal(node.computed['background-image'], node.style.backgroundImage);
    assert.equal(node.computed['background-size'], node.style.backgroundSize);
    assert.equal(node.computed['background-position'], node.style.backgroundPosition);
    assert.equal(node.computed['background-repeat'], node.style.backgroundRepeat);
    if (node.style.backgroundImage !== 'none') {
      const suffix = ', ' + GALLERY_DOODLE, value = node.style.backgroundImage;
      const composed = value.endsWith(suffix) && /^url\("([^"]+)"\)$/.exec(value.slice(0, -suffix.length));
      assert.ok(composed, 'The prepared photo must be first and the fixed doodle tile second');
      assert.ok(state.resources.some(resource => resource.url === composed[1]));
      node.style.backgroundImage = `url("${composed[1]}")`;
      node.computed['background-image'] = node.style.backgroundImage;
    }
    node.style.backgroundSize = node.computed['background-size'] = 'contain';
    node.style.backgroundPosition = node.computed['background-position'] = 'center';
    node.style.backgroundRepeat = node.computed['background-repeat'] = 'no-repeat';
  }
  return state;
}

// Captured by executing the current source before adding the preference gates.
// Pin geometry, publication order, CSS inputs and timers; matching two new paths alone
// would miss a common regression in both. Coercions count the existing random selections.
// Paper Framed/Mosaic intentionally update geometry, motion and CSS inputs; unrelated snapshots stay pinned.
// Cinematic doodles change only background-image/size; normalized traces retain the prior hashes.
// Cinematic border children are decorative; removing them retains the previous scene trace.
// Sidebar doodles change only matte background-image/size; normalized traces retain the prior hash.
// Diptych/Memories/Panorama reuse those matte fields; their normalized traces also remain pinned.
// Cinema matte fields preserve the previous normalized trace; its pseudo-frame needs native visual checks.
// Polaroid now fits the existing reserved photo area; rotation, random draws, resources and timers stay pinned.
// Gallery validates its exact composed backgrounds before removing only the added decorative fields.
// Screensaver polish (mock screensaver-polish-20261121): Ken Burns, Push and Memories singles fill or
// sit whole over a pre-blurred copy (portraits paired); Memories' collage and Hero + Sidebar use the
// exact-fit trio grid. Their hashes were re-pinned; random draw counts are unchanged.
const legacyOutput = [
  ['kenBurns', 30, '0f06d7c0d1ba46ee777f377bf7457db0b30d756f413855bb473d55aa4fe1fde2'],
  // Diptych re-reviewed 2026-12-01: no outer frame padding (owner review), cells span the screen.
  ['diptych', 12, '80326103e953700bacf3e34ae0de7a28b00197d2c4f07a5d8129232b52ae0b52'],
  ['framed', 6, '95a97824d4030098e30c1d421b25d87e7611aae3115062474e9b72d1c7190551'],
  ['push', 0, 'b8299e5ba2a9a119551141f429f059476021b72f2cad4fe5239db19ad6c0cb58'],
  ['memories', 0, '3e40dbd4634be50102dc0cc04c198f3f158cfb01263a2ffdaafba21d638a24e0'],
  ['panorama', 0, '64d5d2036eb082a85bab62c7718b97da2bb9289836eda98220a05a1c3b9ec0cd'],
  ['mosaic', 5, '5bcac3423cd4bb7973e4727270c64e614f7b97aa91faddc197a07443e5b22434'],
  ['cinema', 0, '05ab8f802f34a45f48a16ea90a0f485df8647abceb1f2226fc32abc62fa868d1'],
  ['heroSidebar', 0, '92c2ee82719e017df5af299581efe21834f10996d0620d3f43ae81ac63880a96'],
  ['galleryWall', 5, '239aa48e016a8c83876cd308e2183b9002e89c4ff286519e57b6ec8fddc95ac9'],
  ['polaroid', 44, '9265a46eae766e341903322fedaf76800aa12e1a6c708499a338fd0489994598'],
  ['filmstrip', 0, 'e55bbd40fc31709d71052f73d61ea3de6333fa2b804527a014cb5d79bde5e677'],
];
for (const [mode, selections, output] of legacyOutput) {
  test(`${mode}: default output matches its reviewed snapshot without extra random selections`, async () => {
    for (const photoMotion of [undefined, true, false]) {
      let draws = 0;
      const r = fixture(mode, { photoMotion, random: { valueOf() { draws++; return .5; } } });
      try {
        await r.cleanup.ready;
        const hash = createHash('sha256');
        for (const time of [0, 3500, 5000, 7500, 10000, 15000, 27500]) {
          await r.advanceTo(time);
          hash.update(JSON.stringify(mode === 'galleryWall' ? galleryGoldenSnapshot(r)
            : mode === 'polaroid' ? printShadowSnapshot(r) : vectorDoodleSnapshot(r)));
        }
        assert.equal(draws, selections, 'Motion must not change random selection order');
        if (photoMotion !== false) assert.equal(hash.digest('hex'), output);
      } finally { r.cleanup(); }
    }
  });
}

// Catches a missing gate in any mode, including reused outgoing slots and Mosaic spotlight beats.
for (const mode of steadyModes) {
  test(`${mode}: photoMotion=false leaves prepared photos steady across replacement beats`, async () => {
    const r = fixture(mode, { photoMotion: false });
    try {
      assert.equal(await r.cleanup.ready, true);
      assert.ok(photos(r).length > 0);
      for (const time of [0, 3500, 5000, 7500, 10000, 15000, 25000, 27500]) {
        await r.advanceTo(time);
        photos(r).forEach(image => still(r, image));
        if (mode === 'mosaic') {
          const cells = r.nodes().filter(node => node.classList.contains('ss-mcell'));
          assert.ok(cells.every(cell => !cell.classList.contains('spot')),
            'The roaming spotlight must not scale steady photos');
        }
      }
      assert.ok(r.resolutions.length > 1, 'Turning motion off must retain photo changes');
    } finally { r.cleanup(); }
  });
}

// Catches treating an absent preference as false, or changing true-mode geometry/resources/timers.
for (const mode of allModes) {
  test(`${mode}: explicit true and the legacy undefined default produce identical output`, async () => {
    const legacy = fixture(mode), enabled = fixture(mode, { photoMotion: true });
    try {
      assert.equal(await legacy.cleanup.ready, true);
      assert.equal(await enabled.cleanup.ready, true);
      for (const time of [0, 3500, 5000, 7500, 10000, 15000, 27500]) {
        await legacy.advanceTo(time); await enabled.advanceTo(time);
        assert.deepEqual(snapshot(enabled), snapshot(legacy), `Unchanged output at ${time}ms`);
      }
    } finally { legacy.cleanup(); enabled.cleanup(); }
  });
}

// Independent legacy expectations prevent both sides of the default comparison becoming still.
for (const [mode, animation] of [
  ['kenBurns', /^kb var\(--motion-duration, 32400ms\) linear forwards$/],
  ['push', /^cinematicDrift 5400ms linear forwards$/],
  ['memories', /^cinematicDrift 5400ms linear forwards$/],
  ['panorama', /^dolly 5000ms linear forwards$/],
  ['cinema', /^cinematicDrift 5400ms linear forwards$/],
]) {
  test(`${mode}: the legacy default retains its existing photo animation`, async () => {
    const r = fixture(mode);
    try {
      await r.cleanup.ready;
      assert.match(r.computed(photos(r)[0]).animation, animation);
      assert.ok(photos(r).some(image => r.computed(image)['will-change'] === 'transform'));
    } finally { r.cleanup(); }
  });
}

test('still Panorama centers its bounded crop on matte and preserves cached face anchors', async () => {
  for (const W of [640, 2160]) {
    for (const focal of [undefined, 0, .25, .5, .8, 1]) {
      const r = fixture('panorama', { photoMotion: false, W, H: 1440,
        photos: [{ seed: 'wide', w: 10000, h: 1000,
          ...(focal === undefined ? {} : { fx: focal, fy: .4 }) }] });
      try {
        await r.cleanup.ready;
        const image = photos(r)[0], width = parseFloat(image.style.width), height = parseFloat(image.style.height);
        const percent = Number(/translateX\(([^)]+)%\)/.exec(image.style.transform)?.[1]);
        const shift = percent * width / 100;
        still(r, image);
        assert.equal(width, W * 2);
        assert.equal(image.style.backgroundSize, 'contain');
        assert.equal(image.style.backgroundPosition, 'center');
        assert.equal(parseFloat(image.style.top), (1440 - height) / 2);
        assert.equal(r.computed(scene(image)).background, '#1c1b19');
        if (focal === undefined) assert.equal(shift, (W - width) / 2);
        else {
          const face = width * focal + shift;
          assert.ok(face >= -.001 && face <= W + .001, 'The cached face remains inside the viewport');
        }
      } finally { r.cleanup(); }
    }
  }
});

test('still Mosaic contains complete photos while replacement proportions reflow', async () => {
  const r = fixture('mosaic', { photoMotion: false });
  try {
    await r.cleanup.ready;
    const cells = r.nodes().filter(node => node.classList.contains('ss-mcell'));
    assert.equal(cells.length, 6);
    for (const image of photos(r)) {
      const cell = image.parent.parent, W = parseFloat(cell.style.width), H = parseFloat(cell.style.height);
      const width = parseFloat(image.style.width), height = parseFloat(image.style.height);
      const left = parseFloat(image.style.left), top = parseFloat(image.style.top);
      assert.ok(left >= 0 && top >= 0 && left + width <= W && top + height <= H);
      assert.equal(image.style.backgroundSize, 'contain');
      assert.equal(r.computed(cell).background, 'transparent');
      assert.equal(image.style.transform, 'none');
      still(r, image);
    }
    await r.advanceTo(7500);
    assert.ok(cells.every(cell => parseFloat(cell.style.width) > 0 && parseFloat(cell.style.height) > 0));
  } finally { r.cleanup(); }
});

test('still Mosaic retains edge face points inside complete contained photos', async () => {
  for (const [w, h] of [[10000, 1000], [400, 16000]]) {
    for (const focal of [0, .25, .5, .8, 1]) {
      const r = fixture('mosaic', { photoMotion: false,
        photos: [{ seed: 'face', w, h, fx: focal, fy: focal }] });
      try {
        await r.cleanup.ready;
        const image = photos(r)[0], W = parseFloat(image.style.width), H = parseFloat(image.style.height);
        const scale = Math.min(W / w, H / h);
        const left = parseFloat(image.style.left) + (W - w * scale) / 2;
        const top = parseFloat(image.style.top) + (H - h * scale) / 2;
        const x = left + w * scale * focal, y = top + h * scale * focal;
        assert.ok(left >= 0 && top >= 0 && left + w * scale <= 2160 && top + h * scale <= 1440);
        assert.ok(x >= 0 && x <= 2160 && y >= 0 && y <= 1440);
        assert.equal(image.style.backgroundSize, 'contain');
        assert.equal(image.style.transform, 'none');
        still(r, image);
      } finally { r.cleanup(); }
    }
  }
});

test('still Framed Print keeps the complete upright portrait centered inside its slim mat', async () => {
  const r = fixture('framed', { photoMotion: false,
    photos: [{ seed: 'portrait', w: 1000, h: 1600 }] });
  try {
    await r.cleanup.ready;
    const image = photos(r)[0];
    assert.ok(Math.abs(parseFloat(image.style.width) - 729.6) < .001);
    assert.ok(Math.abs(parseFloat(image.style.height) - 1167.36) < .001);
    assert.equal(image.style.backgroundSize, 'contain');
    assert.equal(image.style.backgroundPosition, 'center');
    assert.equal(r.computed(image.parent.parent).padding, '4px');
    assert.equal(r.computed(image.parent.parent.parent).padding, '2px');
    assert.equal(scene(image).style.transform, undefined);
    still(r, image);
  } finally { r.cleanup(); }
});

// Catches accidentally disabling scene opacity transitions or advancing timers while paused.
for (const [mode, fadeMs] of [
  ['kenBurns', 2200], ['diptych', 1800], ['framed', 2400], ['push', 2200],
  ['memories', 2000], ['panorama', 1800], ['mosaic', 1100], ['cinema', 2200], ['heroSidebar', 1100],
]) {
  test(`${mode}: still photos keep decode readiness, dissolves, pause/resume, and terminal cleanup`, async () => {
    const r = fixture(mode, { photoMotion: false, deferLoad: true });
    try {
      let ready = false;
      r.cleanup.ready.then(() => { ready = true; });
      await r.flush(); await r.advanceTo(20000);
      assert.equal(ready, false);
      assert.equal(photos(r).length, 0, 'Readiness must still wait for decode');
      assert.equal(r.pending.size, 0);
      r.finishLoad(); await r.flush();
      assert.equal(await r.cleanup.ready, true);
      assert.ok(photos(r).every(image => scene(image).opacity() === 1));
      await r.advanceTo(25000);
      const incoming = photos(r).find(image => scene(image).opacity() === 0);
      assert.ok(incoming, 'The photo cadence still admits a dissolving replacement');
      const incomingScene = scene(incoming);
      await r.advanceTo(25000 + fadeMs / 2);
      const held = incomingScene.opacity();
      assert.ok(held > 0 && held < 1);
      const urls = photos(r).map(image => image.style.backgroundImage), requests = r.resolutions.length;
      r.cleanup.pause(); await r.advanceTo(50000);
      assert.equal(incomingScene.opacity(), held);
      assert.equal(r.pending.size, 0);
      assert.equal(r.resolutions.length, requests);
      assert.deepEqual(photos(r).map(image => image.style.backgroundImage), urls);
      photos(r).forEach(image => still(r, image));
      r.cleanup.resume(); await r.advanceTo(50000 + fadeMs / 2 + 100);
      assert.equal(incomingScene.opacity(), 1);
      photos(r).forEach(image => still(r, image));
      const callbacks = [...r.pending.values()].map(task => task.fn);
      r.cleanup();
      const writes = r.writes.length;
      for (const callback of callbacks) { await callback(); await r.flush(); }
      r.cleanup.resume(); await r.advanceTo(70000);
      assert.equal(r.pending.size, 0);
      assert.equal(r.writes.length, writes, 'Closed owners reject stale callbacks');
      assert.equal(photos(r).length, 0);
      assert.ok(r.loads.every(load => load.signal.aborted));
    } finally { r.cleanup(); }
  });
}

// Catches broad CSS/scene suppression affecting modes whose movement represents navigation.
for (const mode of ['galleryWall', 'polaroid', 'filmstrip']) {
  test(`${mode}: photoMotion=false preserves existing photo changes and navigation output`, async () => {
    const legacy = fixture(mode), disabled = fixture(mode, { photoMotion: false });
    try {
      await legacy.cleanup.ready; await disabled.cleanup.ready;
      for (const time of [0, 3500, 5000, 7500, 10000, 15000]) {
        await legacy.advanceTo(time); await disabled.advanceTo(time);
        assert.deepEqual(snapshot(disabled), snapshot(legacy));
        photos(disabled).forEach(image => still(disabled, image));
      }
      assert.ok(disabled.resolutions.length > 1);
      if (mode === 'filmstrip') {
        const track = () => disabled.nodes().find(node => node.classList.contains('ss-track'));
        const before = track().style.transform;
        assert.equal(await disabled.cleanup.next(), true);
        assert.notEqual(track().style.transform, before);
        assert.equal(await disabled.cleanup.previous(), true);
        assert.equal(track().style.transform, before);
        disabled.cleanup.pause();
        const paused = track().style.transform, requests = disabled.resolutions.length;
        await disabled.advanceTo(50000);
        assert.equal(track().style.transform, paused);
        assert.equal(disabled.resolutions.length, requests);
        disabled.cleanup.resume(); await disabled.advanceTo(55000);
        assert.notEqual(track().style.transform, paused);
      }
    } finally { legacy.cleanup(); disabled.cleanup(); }
  });
}

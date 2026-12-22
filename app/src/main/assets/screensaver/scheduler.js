// One visible composition, one preparing composition, and one bounded outgoing dissolve.
// Modes return a cleanup function with ready/pause/resume; readiness includes load AND decode.
(function () {
  const SS = window.SS;
  let sceneSequence = 0, handoffSequence = 0;
  const handoffs = new Map();
  const nextHandoffId = () => { handoffSequence = handoffSequence % 2147483647 + 1; return handoffSequence; };
  SS.nativeFilmstripHandoffDone = (id, ok) => {
    const request = handoffs.get(id);
    if (request) request.reply(ok === true);
  };
  SS.startEngine = function (opts) {
    const stage = opts.stage, deck = window.shuffled(window.PHOTOS.slice()), cursor = { i: 0 };
    const intervalMs = Math.min(600, Math.max(5, Number(opts.intervalSec) || 30)) * 1000;
    const XFADE_MS = 1600, MOTION_OVERLAP_MS = 2400;
    // A beat that will dissolve over the current one is built at .001 opacity (.ss-beat.prewarm,
    // below one 8-bit step), so Chromium rasterises and uploads it while it is laid out, not in the
    // dissolve's first frames. Once it is ready, the dissolve waits this many frames: a commit waits
    // for the previous tree's raster, so the last of them lands only after the beat is rasterised.
    const PREWARM_FRAMES = 3;
    // Modes where a layered, prewarmed beat is measured as a win on the Portal+ (bench
    // screensaver-pinned, docs/perf/portal-perf-2026-11-21.md). Every other mode keeps the plain beat:
    // Gallery Wall's fade-end frames rose with it.
    const LAYERED_MODES = new Set(["polaroid"]);
    // Rotation mid-show (mock): hold the beat, dim to 20 %, wait 400 ms, re-lay the same beat for
    // the new screen, then reveal over 500 ms. ScreensaverLayout.ROTATION_* holds the native values.
    const ROTATION_DIM = 0.2, ROTATION_DIM_MS = 400, ROTATION_REVEAL_MS = 500;
    let relayPending = false, dimmed = false;
    const windowClass = () => typeof SS.layoutClass === "function" ? SS.layoutClass(innerWidth, innerHeight) : "L";
    let current = null, incoming = null, outgoing = null, prev = null;
    let stopped = false, paused = false, queued = null, promotionFrame = null, handoff = null;
    let history = [], historyIndex = -1;
    // Photos added while running that no beat has asked for yet: they stay next in line.
    const fresh = new Map();
    let lastAsked = null;
    const held = new Set();
    const shuffles = !opts.mode || opts.mode === "shuffle";
    const clocks = { beat: null, fade: null, resize: null, handoff: null, relay: null, swipe: null, finger: null };
    // A finger dragging the photo (the host's "Swipe photos" setting); null whenever no finger does.
    let swipe = null;
    // The dim lands at once, under the system's own rotation animation, so the old layout is
    // never seen stretched to the new window; the re-laid beat then reveals over 500 ms.
    function dim(on) {
      if (dimmed === on) return;
      dimmed = on;
      stage.style.transition = on ? "none" : "opacity " + ROTATION_REVEAL_MS + "ms ease";
      stage.style.opacity = on ? String(ROTATION_DIM) : "";
    }
    const pausedAnimations = new Set();
    function arm(key, fn, ms) {
      disarm(key);
      const clock = { fn, remaining: ms, due: Date.now() + ms, id: null };
      clocks[key] = clock;
      if (!paused) clock.id = setTimeout(() => { clocks[key] = null; fn(); }, ms);
    }
    function disarm(key) { if (clocks[key]) clearTimeout(clocks[key].id); clocks[key] = null; }
    function dispose(scene) {
      if (!scene) return;
      scene.live = false;
      if (scene.cleanup) { try { scene.cleanup(); } catch (_) {} }
      scene.layer.remove();
    }
    function remember(scene, start) {
      scene.start = start;
      if (scene !== current) return;
      history = history.slice(0, historyIndex + 1);
      history.push({ modeId: scene.modeId, start });
      if (history.length > 32) history.shift();
      historyIndex = history.length - 1;
    }
    function finishFade() {
      if (SS.fades) SS.fades.end(outgoing);
      dispose(outgoing); outgoing = null;
      if (current && current.slideMs) { current.layer.style.transition = "none"; current.slideMs = 0; }
      if (current && opts.onSettled) opts.onSettled(current.modeId);
      if (queued && !stopped && !paused) {
        const direction = queued; queued = null; advance(direction);
      }
    }
    function commit(scene) {
      incoming = null;
      outgoing = current; current = scene;
      if (scene.historyIndex != null) historyIndex = scene.historyIndex;
      else remember(scene, scene.start);
      prev = scene.modeId;
      if (outgoing) {
        outgoing.layer.classList.add("freeze");
        outgoing.cleanup.pause();
      }
      // The first decoded composition has no predecessor to dissolve over: it fades up from the
      // black stage as a soft entry reveal (.ss-entry). A rotation re-lay replaces the same beat
      // under the dimmed stage without a dissolve, so it still hard-cuts (.first-scene).
      if (scene.relay) scene.layer.classList.add("first-scene");
      else if (!outgoing) scene.layer.classList.add("ss-entry");
      // Any scene laid out after a turn (the re-lay, or a navigation that replaced it) reveals.
      dim(false);
      if (scene.slideMs) {
        // Both layers are already drawn and only move: the finger's photo leaves, its neighbour arrives.
        slide(outgoing.layer, scene.side * -innerWidth, scene.slideMs);
        slide(scene.layer, 0, scene.slideMs);
      }
      scene.layer.classList.remove("freeze", "prewarm");
      scene.layer.classList.add("on");
      try { console.info("photo_beat " + scene.modeId); } catch (_) {}
      if (opts.onMode) opts.onMode(SS.MODES[scene.modeId].name, scene.modeId);
      if (opts.onReady) opts.onReady();
      if (opts.onPhotos) opts.onPhotos(scene.photos || []);
      // Photo bands (SS.paintStrips) wait for this dissolve to end.
      if (outgoing) { if (SS.fades) SS.fades.begin(outgoing); arm("fade", finishFade, scene.slideMs ? scene.slideMs + 40 : XFADE_MS + 100); }
      else if (opts.onSettled) opts.onSettled(scene.modeId);
      if (shuffles) {
        arm("beat", () => advance("auto"), Math.max(SS.BEAT[scene.modeId] || intervalMs, intervalMs));
      }
      if (!outgoing && queued) { const direction = queued; queued = null; navigate(direction); }
      // A turn that landed while this beat was loading: it was laid out for the old screen.
      else if (stale(scene)) { if (paused) relayPending = true; else startRelay(); }
    }
    function cancelHandoff() {
      if (!handoff) return;
      const request = handoff;
      handoffs.delete(request.id); disarm("handoff"); handoff = null;
      if (request.restoreWait && request.restoreWait.cancel) request.restoreWait.cancel();
    }
    function promote(scene) {
      if (stopped || paused || incoming !== scene || !scene.live || !scene.ready) return;
      if (handoff) {
        if (handoff.scene === scene && handoff.previous === current && handoff.restored === true) {
          handoff.rollback(); return;
        }
        if (handoff.scene === scene && handoff.previous === current && handoff.ok === true) {
          cancelHandoff(); commit(scene);
        }
        return;
      }
      const previous = current;
      const incomingToken = scene.cleanup.nativeToken || "";
      const outgoingToken = previous && previous.cleanup.nativeToken || "";
      if (!incomingToken && !outgoingToken) { commit(scene); return; }
      const host = window.Android;
      const request = { id: nextHandoffId(), scene, previous, ok: null, accepted: null, early: null };
      handoff = request;
      if (previous) { previous.layer.classList.add("freeze"); previous.cleanup.pause(); }
      // Native sits above WV. An opaque successor underneath one native alpha fade
      // avoids multiplying two fades and exposing the black page through their product.
      const oldTransition = scene.layer.style.transition, oldOpacity = scene.layer.style.opacity;
      if (!incomingToken) { scene.layer.style.transition = "none"; scene.layer.style.opacity = "1"; void scene.layer.offsetWidth; }
      const ownsHandoff = () => handoff === request && !stopped && incoming === scene && scene.live &&
        current === previous && (!previous || previous.live);
      request.rollback = () => {
        if (!ownsHandoff() || paused) return;
        cancelHandoff();
        scene.layer.style.transition = oldTransition; scene.layer.style.opacity = oldOpacity;
        dispose(scene); incoming = null;
        if (previous) { previous.layer.classList.remove("freeze"); previous.cleanup.resume(); }
        try { console.warn("native_filmstrip_handoff_failed"); } catch (_) {}
        arm("beat", () => { const direction = queued || "auto"; queued = null; advance(direction); }, Math.min(intervalMs, 5000));
      };
      request.finish = (ok, uncertain = false) => {
        if (!ownsHandoff() || request.recovering) return;
        handoffs.delete(request.id); disarm("handoff");
        request.ok = ok;
        if (ok) { if (!paused) promote(scene); return; }
        if (uncertain && outgoingToken) {
          // A lost start ACK may have completed either native fade. Retain the
          // successor until the host acknowledges an opaque, immediate restore.
          request.recovering = true;
          scene.cleanup.pause();
          const restored = ok => {
            if (!ownsHandoff() || request.recoverySettled) return;
            request.recoverySettled = true; disarm("handoff");
            request.restored = ok === true;
            if (request.restored) { request.rollback(); return; }
            if (request.restoreWait && request.restoreWait.cancel) request.restoreWait.cancel();
            // Neither owner is safe to release without an opaque restoration.
            // Hold both, queue navigation, and let stop/reload release the owners.
            try { console.warn("native_filmstrip_restore_failed"); } catch (_) {}
          };
          // The outgoing mode is frozen; the engine owns the pausable deadline.
          arm("handoff", () => restored(false), 8000);
          try { request.restoreWait = previous.cleanup.restore(); }
          catch (_) { restored(false); return; }
          Promise.resolve(request.restoreWait).then(restored, () => restored(false));
          return;
        }
        // Definite rejection, or a WV predecessor, needs no native restoration.
        if (paused) { request.restored = true; return; }
        request.rollback();
      };
      request.reply = ok => {
        if (request.accepted === null) request.early = ok;
        else request.finish(request.accepted && ok);
      };
      if (handoffs.size >= 3) { request.finish(false); return; }
      handoffs.set(request.id, request);
      arm("handoff", () => request.finish(false, true), 8000);
      try { request.accepted = !!host && typeof host.promoteNativeFilmstrip === "function" &&
          host.promoteNativeFilmstrip(incomingToken, outgoingToken, request.id) === true; }
      catch (_) { request.accepted = false; }
      if (!request.accepted) request.finish(false);
      else if (request.early !== null) request.finish(request.early);
    }
    function present(scene) {
      if (promotionFrame != null) cancelAnimationFrame(promotionFrame);
      // A native Filmstrip handoff keeps its own timing and fades; its WebView beat is not prewarmed.
      const native = !!(scene.cleanup && scene.cleanup.nativeToken) ||
        !!(current && current.cleanup && current.cleanup.nativeToken);
      if (native) scene.layer.classList.remove("prewarm");
      let frames = scene.layer.classList.contains("prewarm") ? PREWARM_FRAMES : 1;
      const step = () => {
        if (--frames > 0) { promotionFrame = requestAnimationFrame(step); return; }
        promotionFrame = null; promote(scene);
      };
      promotionFrame = requestAnimationFrame(step);
    }
    function beatDeck(replay) {
      let watching = false;
      try { watching = !!(window.Android && window.Android.isWatching && window.Android.isWatching()); } catch (_) {}
      const view = SS.peopleDeck(deck, watching);
      if (replay) return view;
      let next = fresh.size ? SS.mergeDeck(view, cursor.i, [...fresh.values()], [], Infinity) : { deck: view, cursor: cursor.i };
      next = SS.notAgain(next.deck, next.cursor, lastAsked);
      cursor.i = next.cursor;
      return next.deck === view ? view : refill(view, next.deck);
    }
    // Modes hold their deck for as long as they run, so it is changed in place.
    function refill(list, photos) { const next = photos.slice(); list.length = 0; next.forEach(p => list.push(p)); return list; }
    // The photo list changed: nothing on screen moves, the next photo to load comes from the new list. This page
    // owns the list; the answer is what it holds now (photo ids), which the host works from next time. A change that
    // would leave nothing to show is not taken.
    function update(change) {
      if (stopped) return false;
      dropLostSwipe();
      const removed = new Set(change.removed), scenes = [current, incoming].filter(Boolean);
      const active = scenes.length ? scenes[scenes.length - 1].view : deck;
      const before = active.slice(), at = cursor.i, max = change.max || Infinity;
      let next = SS.mergeDeck(before, at, change.front, removed, max);
      const have = new Set(next.deck.map(p => p.seed));
      const back = change.back.filter(p => !have.has(p.seed)).slice(0, Math.max(0, max - next.deck.length));
      next = SS.notAgain(next.deck.concat(back), next.cursor, lastAsked);
      if (next.deck.length) {
        const kept = new Set(next.deck.map(p => p.seed));
        new Set([deck, ...scenes.map(scene => scene.view)]).forEach(list => {
          if (list === active) { refill(list, next.deck); return; }
          // Another order of the same photos (faces first while someone watches).
          const own = SS.mergeDeck(list, at, change.front, removed, Infinity).deck.filter(p => kept.has(p.seed));
          const listed = new Set(own.map(p => p.seed));
          refill(list, own.concat(next.deck.filter(p => !listed.has(p.seed))));
        });
        cursor.i = next.cursor;
        if (cursor.ahead) cursor.ahead = cursor.ahead.filter(seed => kept.has(seed));
        change.front.forEach(p => fresh.set(p.seed, p));
        [...fresh.keys()].forEach(seed => { if (!kept.has(seed)) fresh.delete(seed); });
        new Set([...history, ...scenes, ...held]).forEach(entry => {
          entry.start = SS.remapStart(before, active, entry.start); entry.moved = true;
        });
        // A strip is dealt once and loops; the next one takes the new photos.
        if (opts.mode === "filmstrip" && change.front.length && current) advance("auto");
      }
      keepGoing();
      return deck.map(p => p.id);
    }
    // Whatever happened to the list, a show with no beat on its way gets one.
    function keepGoing() {
      if (stopped || swipe || incoming || outgoing || handoff || clocks.beat || clocks.relay) return;
      if (!current || shuffles || !deck.length) arm("beat", () => advance("auto"), Math.min(intervalMs, 5000));
    }
    function advance(direction = "next") {
      if (stopped || (paused && direction === "auto")) return false;
      dropSwipe();
      if (!deck.length) { keepGoing(); return false; }
      if (outgoing || handoff) { queued = direction; return true; }
      disarm("beat");
      const navigationIndex = incoming && incoming.historyIndex != null ?
          incoming.historyIndex : historyIndex;
      if (incoming) { dispose(incoming); incoming = null; }
      if (promotionFrame != null) { cancelAnimationFrame(promotionFrame); promotionFrame = null; }
      let targetIndex = historyStep(direction, navigationIndex);
      let target = targetIndex != null ? history[targetIndex] : null;
      if (direction === "previous" && !target && current) target = { modeId: current.modeId, start: Math.max(0, current.start - 1) };
      const relay = direction === "relay" && !!current;
      if (relay) { target = { modeId: current.modeId, start: current.start }; targetIndex = historyIndex; }
      stageScene(target, targetIndex, relay, scene => {
        if (scene.ready) { if (!paused) present(scene); return; }
        if (scene.relay) dim(false);
        dispose(scene); incoming = null;
        // Keep the last decoded scene while a source fails; retry without a tight loop.
        arm("beat", () => advance("auto"), Math.min(intervalMs, 5000));
      });
      return true;
    }
    // Where [direction] leads in the shows so far; null when it leads somewhere new.
    function historyStep(direction, from) {
      if (direction === "previous" && from > 0) return from - 1;
      if (direction === "next" && from >= 0 && from + 1 < history.length) return from + 1;
      return null;
    }
    // Builds the next composition behind the visible one. [settled] runs once: scene.ready, or it failed.
    function stageScene(target, targetIndex, relay, settled, enabled = opts.enabledModes || SS.MODE_IDS) {
      // A host page without the layout helpers keeps the shipped ("L") behaviour.
      const cls = typeof SS.layoutClass === "function" ? SS.layoutClass(innerWidth, innerHeight) : "L";
      let modeId = target ? target.modeId : opts.mode && opts.mode !== "shuffle" ?
          opts.mode : SS.pickNextMode(enabled, deck, prev, cls);
      if (typeof SS.modeFor === "function") modeId = SS.modeFor(cls, modeId);
      if (!SS.MODES[modeId]) modeId = "kenBurns";
      // Replaying a beat replays its deck order, early-shown pair photos included.
      if (target) { cursor.i = target.start; cursor.ahead = []; }
      const view = beatDeck(!!target);
      const layer = document.createElement("div");
      const layered = LAYERED_MODES.has(modeId);
      layer.className = "ss-beat freeze" + (layered ? " layered" : "") + (layered && current ? " prewarm" : "");
      layer.style.setProperty("--motion-duration", (intervalMs + MOTION_OVERLAP_MS) + "ms");
      stage.appendChild(layer);
      const scene = { layer, view, modeId, start: cursor.i, historyIndex: targetIndex, live: true, ready: false,
        nativeToken: "ss-" + (++sceneSequence), relay, cls, landscape: innerWidth > innerHeight };
      incoming = scene;
      const ctx = {
        root: layer, deck, cursor, W: innerWidth, H: innerHeight, cls, nativeToken: scene.nativeToken,
        url: askedFor(photoSizer(cls)),
        photoMs: intervalMs, microMs: intervalMs, motionMs: intervalMs + MOTION_OVERLAP_MS,
        photoMotion: opts.photoMotion !== false,
        ambientMs: Math.min(9000, Math.max(3500, Math.round(intervalMs / 4))),
        hold: () => { const place = { start: cursor.i }; held.add(place); return place; },
        release: place => { held.delete(place); },
        record: start => { if (scene.live) remember(scene, start); },
        // What a one-photo composition shows; modes with several photos report none.
        shown: opts.onPhotos ? photos => {
          if (!scene.live) return;
          scene.photos = photos;
          if (scene === current) opts.onPhotos(photos);
        } : undefined,
        done: () => { if (scene === current && scene.live) advance("auto"); },
      };
      try {
        scene.cleanup = SS.MODES[modeId].run(ctx, view);
        if (paused) scene.cleanup.pause();
        Promise.resolve(scene.cleanup.ready).then(ok => {
          if (!scene.live || stopped || incoming !== scene) return;
          scene.ready = !!ok;
          settled(scene);
        });
      } catch (_) { settled(scene); }
      return scene;
    }

    // ---- Swiping with a finger ---------------------------------------------------------------
    // The host sends how far the finger has moved, as a share of the screen, at most once a frame
    // (swipe), then where it let go (swipeEnd). The visible beat follows by transform and its
    // neighbour, prepared like any next beat, moves beside it: the same two layers a dissolve
    // holds, never a third. Until the neighbour is decoded, or when there is none, the photo only
    // gives a little. A swipe that is let go puts the deck back, so nothing is skipped.
    // A finger the host stops telling us about (its window went, the end was never delivered) lets go
    // by itself after SWIPE_LOST_MS without a move; the photo is held still for no longer than that.
    const SWIPE_LOST_MS = 10000;
    const SWIPE_GIVE = .12, SWIPE_TURN = .02, SWIPE_JOIN_MS = 140, SLIDE_MIN_MS = 160, SLIDE_MAX_MS = 320;
    const moveTo = (layer, x) => { layer.style.transform = "translate3d(" + Math.round(x * 10) / 10 + "px,0,0)"; };
    function slide(layer, x, ms) {
      void layer.offsetWidth; // The move starts from where the finger left it.
      layer.style.transition = "transform " + ms + "ms cubic-bezier(.22,1,.36,1)";
      moveTo(layer, x);
    }
    // As fast as the finger was going, within limits: [left] in screens, [speed] in screens per ms.
    const slideTime = (left, speed) => Math.round(Math.max(SLIDE_MIN_MS,
      Math.min(SLIDE_MAX_MS, speed > 0 ? left / speed * 2 : SLIDE_MAX_MS)));
    const swipeSide = direction => direction === "next" ? 1 : -1;
    function placeSwipe() {
      const { dx, side, scene } = swipe, joined = !!(scene && scene.ready) && Math.sign(dx) !== side;
      const most = SWIPE_GIVE * innerWidth, pulled = Math.abs(dx) * innerWidth;
      const x = joined ? Math.max(-1, Math.min(1, dx)) * innerWidth :
        Math.sign(dx) * most * (1 - Math.exp(-pulled / (most * 2)));
      moveTo(current.layer, x);
      if (scene) moveTo(scene.layer, x + side * innerWidth);
    }
    function swipeBy(dx) {
      if (stopped || paused || !Number.isFinite(dx)) return false;
      if (swipe && swipe.settling) return true;
      if (!swipe && !(dx && beginSwipe(dx < 0 ? "next" : "previous"))) return false;
      if (Math.abs(dx) > SWIPE_TURN && Math.sign(dx) === swipe.side) {
        releaseNeighbour();
        prepareNeighbour(dx < 0 ? "next" : "previous");
      }
      swipe.dx = dx; swipe.movedAt = Date.now();
      placeSwipe();
      arm("finger", letGo, SWIPE_LOST_MS);
      return true;
    }
    function beginSwipe(direction) {
      // The strip has its own way of moving, and native layers cannot follow the page.
      if (!current || incoming || outgoing || handoff || clocks.relay || promotionFrame != null ||
          current.modeId === "filmstrip" || current.cleanup.nativeToken) return false;
      const place = { start: cursor.i }, beat = clocks.beat;
      swipe = { dx: 0, side: 0, direction, scene: null, settling: false, place,
        ahead: cursor.ahead, asked: lastAsked, fresh: new Map(fresh),
        beat: beat && { fn: beat.fn, left: Math.max(0, beat.due - Date.now()) } };
      held.add(place);
      disarm("beat");
      current.layer.classList.add("freeze");
      current.cleanup.pause();
      current.layer.style.transition = "none";
      // Kept until this beat goes: dropping it would redraw the whole screen once more.
      current.layer.style.willChange = "transform";
      // A pan or a zoom runs past the screen's edge, which now is the edge between two photos.
      current.layer.style.overflow = "hidden";
      // With two photos in view, what is said about one of them would be read as the other's.
      if (opts.onPhotos) opts.onPhotos([]);
      prepareNeighbour(direction);
      return true;
    }
    function prepareNeighbour(direction) {
      const mine = swipe;
      mine.direction = direction; mine.side = swipeSide(direction);
      if (deck.length < 2) return;
      const index = historyStep(direction, historyIndex);
      let target = index != null ? history[index] : null;
      if (direction === "previous" && !target) {
        if (!(current.start > 0)) return;
        target = { modeId: current.modeId, start: current.start - 1 };
      }
      if (target && target.modeId === "filmstrip") return;
      const enabled = (opts.enabledModes || SS.MODE_IDS).filter(id => id !== "filmstrip");
      let building = true;
      const scene = stageScene(target, index, false, ready => {
        if (!building && (!swipe || swipe.scene !== ready)) {
          // Let go before it had loaded: it arrives by the usual dissolve.
          if (ready.ready) { if (!paused) present(ready); return; }
          dispose(ready); incoming = null;
          arm("beat", () => advance("auto"), Math.min(intervalMs, 5000));
          return;
        }
        if (!ready.ready) { mine.scene = ready; releaseNeighbour(); placeSwipe(); return; }
        if (swipe.settling) return;
        // From giving a little to following the finger: one short catch-up, then one to one.
        [current.layer, ready.layer].forEach(layer => { layer.style.transition = "transform " + SWIPE_JOIN_MS + "ms ease-out"; });
        placeSwipe();
        arm("swipe", () => {
          if (swipe) [current.layer, ready.layer].forEach(layer => { layer.style.transition = "none"; });
        }, SWIPE_JOIN_MS);
      }, enabled);
      building = false;
      if (!scene.live) return;
      swipe.scene = scene; scene.side = swipe.side;
      Object.assign(scene.layer.style, { transition: "none", opacity: "1", willChange: "transform", overflow: "hidden" });
    }
    // The deck goes back to where it was, wherever a list change has moved that place since.
    function releaseNeighbour() {
      const s = swipe;
      if (s.scene) { dispose(s.scene); if (incoming === s.scene) incoming = null; s.scene = null; }
      const listed = new Set(deck.map(p => p.seed));
      cursor.i = s.place.start;
      cursor.ahead = (s.ahead || []).filter(seed => listed.has(seed));
      lastAsked = s.asked;
      s.fresh.forEach((p, seed) => { if (listed.has(seed)) fresh.set(seed, p); });
    }
    // The photo is back in place: its motion and the show's own clock go on.
    function endSwipe(keepBeat) {
      const s = swipe;
      swipe = null; disarm("swipe"); disarm("finger"); held.delete(s.place);
      if (!current) return;
      current.layer.style.transition = "none";
      current.layer.classList.remove("freeze");
      current.cleanup.resume();
      if (opts.onPhotos) opts.onPhotos(current.photos || []);
      if (keepBeat && s.beat) arm("beat", s.beat.fn, s.beat.left);
    }
    function letGo() { dropSwipe(); keepGoing(); }
    // Without its own timer (each list read asks): a swipe nobody has moved or finished for that long.
    function dropLostSwipe() {
      if (swipe && Date.now() - swipe.movedAt > SWIPE_LOST_MS) dropSwipe();
    }
    function dropSwipe() {
      if (!swipe) return;
      releaseNeighbour();
      if (current) moveTo(current.layer, 0);
      endSwipe(true);
    }
    function swipeEnd(direction, speed) {
      if (!swipe) return direction === "next" || direction === "previous" ? navigate(direction) : false;
      if (swipe.settling) return false;
      const s = swipe, wanted = direction === s.direction && !!s.scene;
      if (wanted && s.scene.ready) {
        s.scene.slideMs = slideTime(1 - Math.min(1, Math.abs(s.dx)), speed);
        swipe = null; disarm("swipe"); disarm("finger"); held.delete(s.place);
        commit(s.scene);
        return true;
      }
      const ms = SLIDE_MIN_MS + 60;
      if (wanted) {
        // Back to an ordinary beat still loading. It was opaque off screen: hidden first, and only then
        // given its fade and its place back, or it would fade out over the photo as a flash.
        const layer = s.scene.layer;
        layer.style.transition = "none"; layer.style.opacity = "";
        void layer.offsetWidth;
        Object.assign(layer.style, { transform: "", willChange: "", overflow: "" });
        void layer.offsetWidth;
        layer.style.transition = "";
        s.scene.side = 0;
        endSwipe(false);
        slide(current.layer, 0, ms);
        return true;
      }
      s.settling = true; disarm("finger");
      slide(current.layer, 0, ms);
      if (s.scene) slide(s.scene.layer, s.side * innerWidth, ms);
      arm("swipe", () => { releaseNeighbour(); endSwipe(true); keepGoing(); }, ms + 20);
      return true;
    }
    function askedFor(sizer) {
      return (photo, edge, drawn) => { fresh.delete(photo.seed); lastAsked = photo.seed; return sizer(photo, edge, drawn); };
    }
    // Compact screens (the Mini) decode at most what is drawn: the display's long edge in device
    // pixels, or the size a mode says it draws (a pan or a cover crop runs past the screen). The
    // Portal+ ("L") decodes what a mode says it draws, never more than its request used to
    // deliver (SS.largeEdge); a request without a drawn size is unchanged.
    function photoSizer(cls) {
      const dpr = Number(window.devicePixelRatio);
      if (cls === "L") {
        if (typeof SS.largeEdge !== "function") return (photo, edge) => window.photoUrl(photo, edge);
        return (photo, edge, drawn) => window.photoUrl(photo, SS.largeEdge(edge, drawn, dpr));
      }
      if (typeof SS.compactEdge !== "function") return (photo, edge) => window.photoUrl(photo, edge);
      const W = innerWidth, H = innerHeight;
      return (photo, edge, drawn) => window.photoUrl(photo, SS.compactEdge(edge, drawn, W, H, dpr));
    }
    // The window turned: re-lay the visible beat for the new screen once the dim has landed.
    // The native Filmstrip lays itself out again in place, so it is left alone.
    // A beat is stale when the window's class or orientation is no longer the one it was laid
    // out for. The boot-time degenerate window keeps its own recovery (onResize) instead.
    function stale(scene) {
      if (!scene || !(innerWidth > 0 && innerHeight > 0) || (bootDegenerate && !recovered)) return false;
      if (scene.cleanup && scene.cleanup.nativeToken) return false;
      return scene.cls !== windowClass() || scene.landscape !== (innerWidth > innerHeight);
    }
    function onRotate() {
      if (stopped || !current || clocks.relay || !stale(current)) return;
      if (paused) { relayPending = true; return; }
      startRelay();
    }
    function startRelay() {
      relayPending = false;
      dim(true);
      arm("relay", () => { if (!stopped) advance("relay"); }, ROTATION_DIM_MS);
    }
    function pause() {
      if (paused || stopped) return;
      dropSwipe();
      paused = true;
      Object.values(clocks).filter(Boolean).forEach(clock => {
        if (clock.id != null) { clock.remaining = Math.max(0, clock.due - Date.now()); clearTimeout(clock.id); clock.id = null; }
      });
      [current, incoming, outgoing].filter(Boolean).forEach(scene => {
        scene.cleanup.pause();
        // CSS transitions where supported; timers and admission pause on every supported engine.
        try {
          scene.layer.getAnimations({ subtree: true }).forEach(animation => {
            // CSS owns paused/freeze/retired. API play() would override those later rules.
            const cssAnimation = typeof animation.animationName === "string" ||
                (typeof CSSAnimation !== "undefined" && animation instanceof CSSAnimation);
            if (!cssAnimation && animation.playState === "running") {
              animation.pause(); pausedAnimations.add(animation);
            }
          });
        } catch (_) {}
        scene.layer.classList.add("paused");
      });
    }
    function resume() {
      if (!paused || stopped) return;
      paused = false;
      pausedAnimations.forEach(animation => { try { animation.play(); } catch (_) {} }); pausedAnimations.clear();
      [current, incoming].filter(Boolean).forEach(scene => {
        scene.layer.classList.remove("paused");
        if (!handoff || (!handoff.recovering && scene !== handoff.previous)) scene.cleanup.resume();
      });
      if (outgoing) outgoing.layer.classList.remove("paused");
      Object.keys(clocks).forEach(key => {
        const clock = clocks[key];
        if (clock) arm(key, clock.fn, clock.remaining);
      });
      if (incoming && incoming.ready) present(incoming);
      if (relayPending && current && stale(current)) startRelay();
      relayPending = false;
    }
    let recovered = false;
    const bootDegenerate = innerWidth < screen.width * .6 || innerHeight < screen.height * .6;
    function onResize() {
      if (stopped || recovered || !bootDegenerate) return;
      arm("resize", () => {
        if (innerWidth >= screen.width * .8 && innerHeight >= screen.height * .8 && !outgoing) {
          recovered = true; advance("auto");
        }
      }, 300);
    }
    addEventListener("resize", onResize);
    addEventListener("resize", onRotate);
    advance();
    function navigate(direction) {
      if (stopped) return false;
      if (current && !incoming && !outgoing && current.cleanup[direction]) return current.cleanup[direction]();
      return advance(direction);
    }
    return {
      advance: () => navigate("next"), next: () => navigate("next"), previous: () => navigate("previous"),
      pause, resume, update, swipe: swipeBy, swipeEnd,
      stop() {
        if (stopped) return;
        dropSwipe();
        stopped = true; queued = null; cancelHandoff();
        // A turn that lands just before the frame closes must not leave the stage dimmed.
        relayPending = false; dimmed = false; stage.style.transition = "none"; stage.style.opacity = "";
        Object.keys(clocks).forEach(disarm);
        if (promotionFrame != null) cancelAnimationFrame(promotionFrame);
        removeEventListener("resize", onResize); removeEventListener("resize", onRotate);
        if (SS.fades) SS.fades.end(outgoing);
        [incoming, current, outgoing].forEach(dispose); incoming = current = outgoing = null;
        pausedAnimations.clear(); stage.innerHTML = "";
      },
    };
  };
})();

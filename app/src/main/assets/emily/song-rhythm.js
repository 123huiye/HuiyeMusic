/* SONG media-clock rhythm arbitration. GPL-3.0-only.
 * Inputs are real map/live/native analyses; this module never invents a beat,
 * advances a clock, opens audio, or replaces the original camera/pulse curves.
 */
(function () {
  'use strict';
  var callbacks = { camera: function () {}, pulse: function () {} }, lookahead = .075;
  var mergeWindow = .070, onsetLimit = .060, lateLimit = .120, futureLimit = 4, history = .300, capacity = 256;
  var epoch = null, seekRevision = null, now = 0, playing = false, nextId = 0;
  var groups = [], nativeFrames = [];
  var counts = { submitted: 0, merged: 0, hits: 0, camera: 0, pulse: 0,
    invalid: 0, oldEpoch: 0, paused: 0, late: 0, future: 0, overflow: 0, duplicates: 0, sustainedOnly: 0,
    identified: 0, identityMerges: 0 };
  function number(value, fallback) { return typeof value === 'number' && isFinite(value) ? value : fallback; }
  function unit(value) { return Math.max(0, Math.min(1, number(value, 0))); }
  function validEpoch(value) { return typeof value === 'string' || typeof value === 'number' && isFinite(value); }
  function sourceInteger(value) { return typeof value === 'number' && isFinite(value) && value >= 0 && value <= 9007199254740991 && Math.floor(value) === value; }
  function attackIdentity(beat, decision) {
    if (!beat || !sourceInteger(beat.attackId) || beat.attackId === 0 ||
        !sourceInteger(beat.onsetFrame) || !sourceInteger(beat.sourceFrame) || beat.onsetFrame > beat.sourceFrame ||
        typeof beat.onsetTime !== 'number' || !isFinite(beat.onsetTime) || beat.onsetTime < 0 ||
        beat.onsetTime > decision + 1e-9 || decision - beat.onsetTime > onsetLimit + 1e-9 ||
        beat.decisionTime != null && (typeof beat.decisionTime !== 'number' || !isFinite(beat.decisionTime) ||
          Math.abs(beat.decisionTime - decision) > 1e-6)) return null;
    // An observer reset can reuse an ID; its actual onset frame disambiguates it.
    return { key: beat.attackId + ':' + beat.onsetFrame, time: beat.onsetTime };
  }
  function configure(value) {
    value = value || {};
    if (typeof value.camera === 'function') callbacks.camera = value.camera;
    if (typeof value.pulse === 'function') callbacks.pulse = value.pulse;
    if (number(value.lookahead, -1) >= 0) lookahead = Math.min(.120, value.lookahead);
  }
  function reset(value) {
    value = value || {};
    epoch = validEpoch(value.epoch) ? value.epoch : null;
    seekRevision = value.seekRevision == null ? null : value.seekRevision;
    now = Math.max(0, number(value.time, 0)); playing = value.playing === true;
    groups.length = 0; nativeFrames.length = 0;
  }
  function transport(value) {
    if (!value || !validEpoch(value.epoch) || typeof value.time !== 'number' || !isFinite(value.time)) return false;
    if (value.epoch !== epoch || value.seekRevision != null && value.seekRevision !== seekRevision ||
        value.time < now - .100 || value.time > now + .750) { reset(value); return true; }
    if (playing && value.playing !== true) groups.forEach(function (group) {
      // The original camera clears scheduled envelopes on pause. Rearm only an
      // unheard future peak; an already delivered pulse/hit must never replay.
      var committed = group.canonical || group.camera;
      if (group.camera && group.cameraDone && !group.pulseDone && committed.time > value.time + 1e-9)
        group.cameraDone = false;
    });
    now = Math.max(0, value.time); playing = value.playing === true;
    return true;
  }
  function score(source, beat, options) {
    var supplied = options.confidence == null ? typeof beat === 'object' && beat ? beat.confidence : null : options.confidence;
    var confidence = supplied == null ? .72 : unit(supplied);
    return source === 'map' && (options.timingLocked === true || confidence >= .85) ? 3 + confidence :
      (source === 'native' ? 1.5 : 1) + confidence;
  }
  function candidate(beat, source, options, time) {
    return { beat: beat, source: source, time: time, priority: score(source, beat, options) };
  }
  function choose(current, next) { return !current || next.priority > current.priority ? next : current; }
  function prune(time) {
    groups = groups.filter(function (group) {
      var last = Math.max(group.maxTime, group.camera ? group.camera.time : 0, group.pulse ? group.pulse.time : 0);
      return time - last <= history;
    });
    nativeFrames = nativeFrames.filter(function (frame) { return time - frame.time <= .500; });
  }
  function submit(beat, source, options) {
    options = options || {};
    if (options.epoch !== epoch || epoch === null) { counts.oldEpoch++; return false; }
    if (!playing && source !== 'native') { counts.paused++; return false; }
    if (source !== 'map' && source !== 'live' && source !== 'native') { counts.invalid++; return false; }
    var decision = typeof beat === 'number' ? beat : beat && beat.time;
    if (typeof decision !== 'number' || !isFinite(decision) || decision < 0) { counts.invalid++; return false; }
    var native = source === 'native', identity = native ? attackIdentity(beat, decision) : null;
    var time = identity ? identity.time : decision;
    if (!playing && time < now - 1e-9) { counts.paused++; return false; }
    if (time < now - lateLimit) { counts.late++; return false; }
    if (time > now + futureLimit) { counts.future++; return false; }
    counts.submitted++;
    if (identity) counts.identified++;
    if (native) {
      var lo = unit(beat.lowImpact), wide = unit(beat.wideImpact), hi = unit(beat.highImpact);
      nativeFrames.push({ time: decision, lowImpact: lo, wideImpact: wide, highImpact: hi,
        sustainedLow: unit(beat.sustainedLow), confidence: unit(beat.confidence) });
      nativeFrames.sort(function (a, b) { return a.time - b.time; });
      if (nativeFrames.length > capacity) { nativeFrames.pop(); counts.overflow++; }
      // Sustained bass is a timbre, not another attack. High-only activity is
      // exposed to the existing treble/lyric response, never a large stage hit.
      if (!(lo > .16 || wide > .30 && lo > .08)) { counts.sustainedOnly++; return true; }
    }
    var camera = options.pulseOnly !== true, pulse = options.cameraOnly !== true;
    if (!camera && !pulse) { counts.invalid++; return false; }
    prune(now);
    var group = null, distance = Infinity;
    var observation = source + ':' + (identity ? identity.key : decision);
    // Exact source identity/time is stable across lane notices and reordering.
    for (var i = 0; i < groups.length; i++) {
      var existing = groups[i];
      if (identity && existing.nativeIdentity === identity.key) { group = existing; counts.identityMerges++; break; }
      if (existing.observations[observation]) { group = existing; break; }
    }
    if (!group) for (var i = 0; i < groups.length; i++) {
      var g = groups[i], span = Math.max(g.maxTime, time) - Math.min(g.minTime, time);
      // Two observed rise episodes are distinct even inside the legacy 70ms
      // uncertainty window. Unidentified sources can join one group, never fuse two.
      if (identity && g.nativeIdentity && identity.key !== g.nativeIdentity) continue;
      var delta = Math.abs(time - (g.nativeIdentity ? g.nativeTime : g.time));
      if (span <= mergeWindow && delta < distance) { distance = delta; group = g; }
    }
    if (!group) {
      group = { id: ++nextId, time: time, minTime: time, maxTime: time,
        camera: null, pulse: null, canonical: null, cameraDone: false, pulseDone: false, emitted: false, sources: {},
        observations: {}, observationOrder: [], nativeIdentity: null, nativeTime: 0 };
      groups.push(group);
    } else { counts.merged++; group.minTime = Math.min(group.minTime, time); group.maxTime = Math.max(group.maxTime, time); }
    group.sources[source] = true;
    if (!group.observations[observation]) {
      group.observations[observation] = true;
      group.observationOrder.push(observation);
      if (group.observationOrder.length > 32) delete group.observations[group.observationOrder.shift()];
    }
    if (identity) { group.nativeIdentity = identity.key; group.nativeTime = identity.time; }
    var next = candidate(beat, source, options, time);
    if (camera) { if (group.cameraDone) counts.duplicates++; else group.camera = choose(group.camera, next); }
    if (pulse) { if (group.pulseDone) counts.duplicates++; else group.pulse = choose(group.pulse, next); }
    groups.sort(function (a, b) { return a.time - b.time; });
    if (groups.length > capacity) { groups.pop(); counts.overflow++; }
    return true;
  }
  var actionFields = ('time strength confidence primary impact low body snap mass sharpness sourceTimed songRouted ' +
    'preview dj combo index step introPattern songPulse decisionTime onsetTime sourceFrame onsetFrame attackId').split(' ');
  var actionFieldSet = Object.create(null);
  actionFields.forEach(function (key) { actionFieldSet[key] = true; });
  function scalar(value) {
    return value == null || typeof value === 'number' || typeof value === 'string' || typeof value === 'boolean' ? value : null;
  }
  function freezeData(value, depth, budget, ancestors) {
    if (budget.left-- <= 0 || depth > 8) return null;
    if (!value || typeof value !== 'object') return scalar(value);
    if (ancestors.has(value) || budget.nodes >= 64) return null;
    var array = Array.isArray(value);
    if (!array && Object.prototype.toString.call(value) !== '[object Object]') return null;
    budget.nodes++;
    var copy = array ? [] : Object.create(null), count = 0;
    ancestors.add(value);
    if (array) {
      for (var i = 0; i < Math.min(value.length, 64) && budget.left > 0; i++)
        copy.push(freezeData(value[i], depth + 1, budget, ancestors));
    } else for (var key in value) {
      if (count >= 64 || budget.left-- <= 0) break;
      if (!Object.prototype.hasOwnProperty.call(value, key)) continue;
      count++;
      copy[key] = freezeData(value[key], depth + 1, budget, ancestors);
    }
    ancestors.delete(value);
    return Object.freeze(copy);
  }
  function payload(value) {
    // Leaving numeric strength absent preserves each original consumer's own
    // default (camera .72, pulse .42) without creating two different beat values.
    var source = typeof value.beat === 'number' ? { confidence: .72 } : value.beat;
    var beat = Object.create(null), budget = { left: 256, nodes: 1 }, count = 0;
    // Action scalars are copied first, even when optional metadata precedes them.
    actionFields.forEach(function (key) {
      if (Object.prototype.hasOwnProperty.call(source, key)) { beat[key] = scalar(source[key]); budget.left--; count++; }
    });
    if (!Object.prototype.hasOwnProperty.call(beat, 'time')) count++;
    if (!Object.prototype.hasOwnProperty.call(beat, 'songRouted')) count++;
    beat.songRouted = true;
    beat.time = value.time;
    var ancestors = new WeakSet();
    ancestors.add(source);
    for (var key in source) {
      if (count >= 64 || budget.left-- <= 0) break;
      if (!Object.prototype.hasOwnProperty.call(source, key) || actionFieldSet[key]) continue;
      count++;
      beat[key] = freezeData(source[key], 1, budget, ancestors);
    }
    return Object.freeze(beat);
  }
  function winner(group) {
    return group.canonical || (group.camera && group.pulse ? choose(group.camera, group.pulse) : group.camera || group.pulse);
  }
  function commit(group) {
    if (!group.canonical) {
      var value = winner(group);
      group.canonical = Object.freeze({ source: value.source, time: value.time, beat: payload(value) });
    }
    return group.canonical;
  }
  function dispatch(group, phase) {
    var value = commit(group);
    group[phase + 'Done'] = true;
    if (!group.emitted) { group.emitted = true; counts.hits++; }
    counts[phase]++;
    callbacks[phase](value.beat, value.source, { epoch: epoch, id: group.id,
      time: value.time, sources: Object.keys(group.sources) });
  }
  function tick(time) {
    if (!playing || typeof time !== 'number' || !isFinite(time)) return sample(time);
    if (time < now - .100) { reset({ epoch: epoch, time: time, playing: playing, seekRevision: seekRevision }); return sample(time); }
    now = Math.max(0, time); prune(now);
    groups.forEach(function (group) {
      ['camera', 'pulse'].forEach(function (phase) {
        if (!group[phase] || group[phase + 'Done']) return;
        var value = winner(group);
        if (value.time < now - lateLimit) { group[phase + 'Done'] = true; counts.late++; return; }
        if (value.time <= now + (phase === 'camera' ? lookahead : 0) + 1e-9) dispatch(group, phase);
      });
    });
    return sample(now);
  }
  function sample(time) {
    var result = { lowImpact: 0, wideImpact: 0, highImpact: 0, sustainedLow: 0, confidence: 0 };
    if (!playing || typeof time !== 'number' || !isFinite(time)) return result;
    var latest = null;
    nativeFrames.forEach(function (frame) {
      var age = time - frame.time;
      if (age < -1e-9 || age > .500) return;
      result.lowImpact = Math.max(result.lowImpact, frame.lowImpact * Math.exp(-age / .110));
      result.wideImpact = Math.max(result.wideImpact, frame.wideImpact * Math.exp(-age / .090));
      result.highImpact = Math.max(result.highImpact, frame.highImpact * Math.exp(-age / .065));
      result.confidence = Math.max(result.confidence, frame.confidence * Math.exp(-age / .110));
      if (!latest || frame.time > latest.time) latest = frame;
    });
    if (latest) result.sustainedLow = latest.sustainedLow * Math.exp(-Math.max(0, time - latest.time - .030) / .220);
    return result;
  }
  function state() {
    return { epoch: epoch, playing: playing, mediaTime: now, queued: groups.length,
      featureQueued: nativeFrames.length, capacity: capacity, lookahead: lookahead,
      mergeWindow: mergeWindow, maxLateness: lateLimit, maxFuture: futureLimit,
      counts: Object.assign({}, counts), features: sample(now) };
  }
  window.EmilyRhythm = { configure: configure, transport: transport, reset: reset,
    submit: submit, tick: tick, sample: sample, state: state };
})();

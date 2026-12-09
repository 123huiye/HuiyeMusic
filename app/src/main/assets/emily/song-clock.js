/* SONG host clock mapping. The native monotonic and JS performance clocks have
 * different origins. Only a synchronous read bracket maps them; receipt of a
 * transport/PCM packet is never its sampling instant. No timer or player lives here. */
(function () {
  'use strict';
  function create(options) {
    options = options || {};
    var now = options.now || function () { return performance.now(); };
    var active = false, disposed = false, reader = null, point = null, rate = 1, rateUncertainty = .001;
    var lastProbe = -Infinity, lastAttempt = -Infinity, epoch = null, watermark = -Infinity, sequence = -1;
    var counts = { probes: 0, reads: 0, rejectedProbes: 0, resets: 0, accepted: 0, older: 0, stale: 0, future: 0, unsynced: 0, legacy: 0, oldTransport: 0 };
    function finite(n) { return typeof n === 'number' && isFinite(n); }
    function clearMapping() { point = null; rate = 1; rateUncertainty = .001; lastProbe = -Infinity; lastAttempt = -Infinity; }
    function observe(nativeMs, before, after) {
      if (!active || disposed || !finite(nativeMs) || !finite(before) || !finite(after) || after < before || after - before > 40) {
        counts.rejectedProbes++; return false;
      }
      var next = { native: nativeMs, js: (before + after) / 2, uncertainty: (after - before) / 2 };
      if (point && next.js <= point.js) { counts.rejectedProbes++; return false; }
      if (point && next.js - point.js >= 5000) {
        var measuredRate = (next.native - point.native) / (next.js - point.js);
        // A sleep/clock discontinuity is a new mapping, never a huge media-time correction.
        if (measuredRate >= .998 && measuredRate <= 1.002) {
          rate = measuredRate;
          rateUncertainty = Math.max(.00002, (point.uncertainty + next.uncertainty) / (next.js - point.js));
        } else { rate = 1; rateUncertainty = .001; watermark = -Infinity; counts.resets++; }
      }
      point = next; lastProbe = after; lastAttempt = after; counts.probes++; return true;
    }
    function sync(force) {
      if (!active || disposed || !reader || !force && now() - lastAttempt < (point ? 30000 : 1000)) return !!point;
      lastAttempt = now();
      var best = null, rounds = force || !point ? 3 : 1;
      for (var i = 0; i < rounds; i++) {
        var before = now(), nativeMs;
        counts.reads++;
        try { nativeMs = reader(); } catch (ignored) { counts.rejectedProbes++; continue; }
        var after = now();
        if (finite(nativeMs) && finite(before) && finite(after) && after >= before && after - before <= 40 &&
            (!best || after - before < best.after - best.before)) best = { native: nativeMs, before: before, after: after };
      }
      return best ? observe(best.native, best.before, best.after) : false;
    }
    function resume(readNative) {
      if (disposed) return false;
      if (typeof readNative === 'function') reader = readNative;
      if (active) return !!point;
      active = true; clearMapping(); epoch = null; watermark = -Infinity;
      return sync(true);
    }
    function suspend() { active = false; clearMapping(); epoch = null; watermark = -Infinity; }
    function reset(nextEpoch) { epoch = nextEpoch; watermark = -Infinity; }
    function acceptTransport(value) {
      if (disposed) return false;
      var next = value && value.transportSequence;
      if (!finite(next)) return true; // Original Demo/older read-only fixtures have no native sequence.
      if (next < sequence) { counts.oldTransport++; return false; }
      sequence = next; return true; // Equal-sequence seeded lifecycle replay is idempotent.
    }
    function resolve(value) {
      value = value || {};
      if (disposed) return { accepted: false, reason: 'disposed' };
      if (value.epoch !== epoch) reset(value.epoch);
      var t = now(), stamp = value.sampledAtMs;
      var timestamped = value.timestamped == null ? Object.prototype.hasOwnProperty.call(value, 'sampledAtMs') : value.timestamped === true;
      if (!timestamped) { counts.legacy++; return { accepted: true, legacy: true, jsSampleAtMs: t, ageMs: 0, uncertaintyMs: null }; }
      if (!active || disposed || !point || t - lastProbe > 60000) { counts.unsynced++; return { accepted: false, reason: 'unsynced' }; }
      if (!finite(stamp) || stamp < 0) return { accepted: false, reason: 'invalid' };
      if (stamp < watermark) { counts.older++; return { accepted: false, reason: 'older' }; }
      var at = point.js + (stamp - point.native) / rate;
      // This is an estimate (bracket + measured slope uncertainty), not a claim
      // of zero physical latency. Before a second spaced probe use a1000ppm guard.
      var uncertainty = point.uncertainty + Math.abs(stamp - point.native) / rate * rateUncertainty +
        Math.max(0, Number(value.sampleUncertaintyMs) || 0) / rate;
      var age = t - at;
      if (age < -uncertainty - 2) { counts.future++; return { accepted: false, reason: 'future' }; }
      if (value.playing && age > 250 + uncertainty) { counts.stale++; return { accepted: false, reason: 'stale', ageMs: age, uncertaintyMs: uncertainty }; }
      watermark = stamp; counts.accepted++;
      return { accepted: true, legacy: false, jsSampleAtMs: Math.min(t, at), ageMs: Math.max(0, age), uncertaintyMs: uncertainty };
    }
    function state() { return { active: active, calibrated: !!point && now() - lastProbe <= 60000, rate: rate,
      estimatedRateUncertaintyPpm: rateUncertainty * 1000000, syncAgeMs: point ? Math.max(0, now() - lastProbe) : null,
      syncBracketUncertaintyMs: point ? point.uncertainty : null, epoch: epoch, counters: Object.assign({}, counts) }; }
    function dispose() { suspend(); reader = null; disposed = true; }
    return { resume: resume, suspend: suspend, reset: reset, sync: sync, observe: observe, resolve: resolve,
      acceptTransport: acceptTransport, state: state, dispose: dispose };
  }
  window.EmilySongClock = create();
  window.EmilySongClock.create = create;
})();

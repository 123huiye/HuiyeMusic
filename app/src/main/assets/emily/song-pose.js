/* SONG front-facing host pose, 2026-11-01. GPL-3.0-only.
 * The original camera/gesture functions remain unchanged. This production
 * adapter changes the neutral target and removes only authored non-musical
 * sine drift; real beat analysis, impulses and original smoothing still run.
 */
(function () {
  'use strict';
  var initialized = false, recenterEvents = 0, cinemaFrames = 0;
  var removed = { theta: 0, phi: 0, radius: 0 };
  var originalUpdateCinema = typeof updateCinema === 'function' ? updateCinema : null;
  var originalUpdateCamera = typeof updateCamera === 'function' ? updateCamera : null;

  // 40% is the previous zero-extra-pulse picture on SONG's calibrated ruler.
  // Below it, attenuate only the original music-driven zoom; above it the
  // unmodified stage-motion module supplies the additional pulse.
  function jumpGain() {
    var level = typeof fx !== 'undefined' && fx ? Number(fx.songStageJumpStrength) : NaN;
    return Math.max(0, Math.min(1, (isFinite(level) ? level : 0.2) / .4));
  }

  function nativeProfile() {
    if (!initialized || !window.EmilySongLayout) return false;
    if (typeof EmilySongLayout.hasNativeProfile === 'function') return EmilySongLayout.hasNativeProfile();
    return !!(EmilySongLayout.state && EmilySongLayout.state().enabled);
  }
  function target() {
    if (typeof orbit === 'undefined' || !orbit) return false;
    orbit.baselineTheta = 0; orbit.baselinePhi = 0; orbit.baselineRadius = 6.6;
    return true;
  }
  if (originalUpdateCinema) updateCinema = function (dt) {
    var result = originalUpdateCinema.apply(this, arguments);
    removed.theta = removed.phi = removed.radius = 0;
    if (!nativeProfile() || !fx) return result;
    if (!fx.cinema) {
      var tailGain = jumpGain();
      if (tailGain < 1) orbit.cineRadius *= Math.pow(tailGain, emilyFrameScale(dt));
      return result;
    }
    // Exactly the idle terms in the retained updateCinema(), evaluated after
    // its cinemaT advance, beat update, rotating damp and DJ/shake selection.
    var damp = orbit.rotating ? .25 : 1;
    var dj = !!(typeof djMode !== 'undefined' && djMode.active);
    var shake = Math.max(0, Math.min(1.8, Number(fx.cinemaShake) || 0));
    var idleDamp = damp * (dj ? .72 : 1) * shake;
    removed.theta = Math.sin(cinemaT * .08) * .012 * idleDamp;
    removed.phi = Math.sin(cinemaT * .06 + 1) * .010 * idleDamp;
    removed.radius = Math.sin(cinemaT * .04 + 2) * .080 * idleDamp;
    orbit.cineTheta -= removed.theta;
    orbit.cinePhi -= removed.phi;
    orbit.cineRadius -= removed.radius;
    var gain = jumpGain();
    if (gain < 1) orbit.cineRadius *= gain;
    cinemaFrames++;
    return result;
  };

  if (originalUpdateCamera) updateCamera = function (dt) {
    var gain = nativeProfile() ? jumpGain() : 1;
    if (gain >= 1) return originalUpdateCamera.apply(this, arguments);
    // Capture before upstream decays camPunch. Keep its orbit, gestures,
    // recenter, roll and easing; replace only the music-driven FOV lens.
    var previousFov = camera.fov;
    var shake = Math.max(0, Math.min(1.8, Number(fx.cinemaShake) || 0));
    var punch = Math.max(camPunch * .55, beatCam.punch * .54 + beatCam.radiusKick * .16) * shake;
    var dj = !!(typeof djMode !== 'undefined' && djMode.active);
    var targetFov = BASE_FOV - punch * (dj ? 2.62 : 2.35) * gain;
    var ease = targetFov < previousFov ? .24 : .12;
    var result = originalUpdateCamera.apply(this, arguments);
    camera.fov = previousFov + (targetFov - previousFov) * emilyFrameBlend(ease, dt);
    camera.updateProjectionMatrix();
    return result;
  };

  function init() {
    if (initialized) return state();
    if (!target()) return state();
    initialized = true;
    // The first visible frame uses the new neutral pose. Subsequent recenter
    // requests are delegated to the original interruptible gesture path.
    orbit.userTheta = orbit.theta = 0;
    orbit.userPhi = orbit.phi = 0;
    orbit.userRadius = orbit.radius = 6.6;
    orbit.cineTheta = orbit.cinePhi = orbit.cineRadius = 0;
    orbit.centerLocked = true; orbit.recentering = false; orbit.recenterStartedAt = 0;
    if (orbit.lookAt && orbit.lookAt.set) orbit.lookAt.set(0, 0, 0);
    if (orbit.focus) orbit.focus.active = false;
    if (typeof clearCenteredViewOffsets === 'function') clearCenteredViewOffsets();
    if (typeof particles !== 'undefined' && particles && particles.rotation) particles.rotation.set(0, 0, 0);
    if (typeof camera !== 'undefined' && camera) {
      camera.position.set(0, 0, 6.6); camera.lookAt(0, 0, 0);
      camera.rotation.z = 0;
      camera.updateMatrixWorld(true); camera.updateProjectionMatrix();
    }
    return state();
  }
  function recenter() {
    if (!initialized) init();
    target(); recenterEvents++;
    // No direct current/user pose writes here: keep original distance-aware
    // easing, momentum damping, pointer clearing and cancellation semantics.
    if (window.EmilyGestures && typeof EmilyGestures.recenter === 'function') EmilyGestures.recenter();
    return state();
  }
  function state() {
    var o = typeof orbit !== 'undefined' && orbit;
    var c = typeof camera !== 'undefined' && camera;
    return { initialized: initialized, nativeProfile: nativeProfile(), recenterEvents: recenterEvents,
      jumpBaselineGain: jumpGain(), jumpReference: .4,
      cinemaFrames: cinemaFrames, removedIdle: { theta: removed.theta, phi: removed.phi, radius: removed.radius },
      baseline: o ? { theta: o.baselineTheta, phi: o.baselinePhi, radius: o.baselineRadius } : null,
      user: o ? { theta: o.userTheta, phi: o.userPhi, radius: o.userRadius } : null,
      actual: o ? { theta: o.theta, phi: o.phi, radius: o.radius, recentering: o.recentering, centerLocked: o.centerLocked } : null,
      camera: c ? { position: c.position.toArray(), quaternion: c.quaternion.toArray(), rotation: [c.rotation.x, c.rotation.y, c.rotation.z] } : null };
  }
  window.EmilySongPose = { init: init, recenter: recenter, state: state };
})();

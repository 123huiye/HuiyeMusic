/*
 * Mineradio Emily pointer / particle inertia port — GPL-3.0-only.
 * Copyright (C) 2026 XxHuberrr (upstream portions).
 * Upstream: https://github.com/XxHuberrr/Mineradio-paused
 * Revision: d43de565acabfdc1a9c9820a27e81a98ccbebcef
 * Port changes (2026-11-01): extracted original functions unchanged; added
 * Android host / PointerEvent adapters. No new visual modes are introduced.
 * 2026-11-16: elapsed-time response retains the authored 60 Hz inertia and follow.
 */

// Original pointer state and raycast constants.

// ============================================================
var mouseWorld = new THREE.Vector3(-999, -999, 0);
var mouseActive = false;
var mouseDownAt = { x: 0, y: 0, t: 0, hadDrag: false };
var particlePointerSpin = { active: false, lastX: 0, lastY: 0, lastT: 0 };
var particlePointerRay = new THREE.Raycaster();
var particlePointerNdc = new THREE.Vector2();
var particlePointerPlane = new THREE.Plane();
var particlePointerPlanePoint = new THREE.Vector3();
var particlePointerPlaneNormal = new THREE.Vector3();
var particlePointerWorldHit = new THREE.Vector3();
var particlePointerLocalHit = new THREE.Vector3();
var particlePointerQuat = new THREE.Quaternion();
var particlePointerFrame = { dirty: false, ndcX: 0, ndcY: 0 };
var CLICK_THRESHOLD = 6;  // 像素, 拖动 > 6px 视为 drag
var UI_HIT_SELECTOR = '#search-area,#upload-panel,#top-right,#fullscreen-diy-zone,#fx-panel,#fx-fab,#fx-fab-hide-btn,#playlist-panel,#bottom-bar,#thumb-wrap,#empty-home,#visual-guide,#trial-banner,#source-fallback-notice,.modal-mask,#toast,#ai-depth-chip,#beat-chip,#drop-overlay';

// Original non-camera hand / inertia state; camera tracking remains disabled.

var gestureActive = false;
var handLmSmooth = null;
var handLmLastSeen = 0;
var pinchState = { active: false, lastX: 0, lastY: 0, lastT: 0 };
var particleSpin = { vx: 0, vy: 0, damping: 0.90 };
var gestureRotation = { x: 0, y: 0 };
var gestureGrip = { value: 0, target: 0, openness: 1, lastState: 'open', pulse: 0 };
var PARTICLE_POINTER_SPIN_X = 0.0032;
var PARTICLE_POINTER_SPIN_Y = 0.0034;
var PARTICLE_SPIN_MAX = 6.2;

var pointerParallax = { x: 0, y: 0 };
var pointerTarget = { x: 0, y: 0 };
var headParallax = { x: 0, y: 0, active: false };
var headNeutral = null;

// Optional desktop-only layers are absent in this host. A later lyric module
// can replace stageLyrics with its real original scene group.
if (typeof bloomParticles === 'undefined') window.bloomParticles = null;
if (typeof floatGroup === 'undefined') window.floatGroup = null;
if (typeof backCoverGroup === 'undefined') window.backCoverGroup = null;
if (typeof skullParticleGroup === 'undefined') window.skullParticleGroup = null;
if (typeof stageLyrics === 'undefined') window.stageLyrics = {group:null};
if (typeof markRenderInteraction !== 'function') window.markRenderInteraction = function () {};
if (typeof idleGuidePointerDown !== 'function') window.idleGuidePointerDown = function () {};

function isPointerOverUi(e) {
  if (!e) return false;
  var el = document.elementFromPoint(e.clientX, e.clientY);
  return !!(el && el.closest && el.closest(UI_HIT_SELECTOR));
}

function particleLocalPointFromNdc(ndcX, ndcY, out) {
  particlePointerNdc.set(ndcX, ndcY);
  particlePointerRay.setFromCamera(particlePointerNdc, camera);
  if (particles) {
    particles.updateMatrixWorld(true);
    particles.getWorldPosition(particlePointerPlanePoint);
    particles.getWorldQuaternion(particlePointerQuat);
    particlePointerPlaneNormal.set(0, 0, 1).applyQuaternion(particlePointerQuat).normalize();
    if (Math.abs(particlePointerPlaneNormal.dot(particlePointerRay.ray.direction)) < 0.16) return false;
    particlePointerPlane.setFromNormalAndCoplanarPoint(particlePointerPlaneNormal, particlePointerPlanePoint);
    if (particlePointerRay.ray.intersectPlane(particlePointerPlane, particlePointerWorldHit)) {
      out.copy(particlePointerWorldHit);
      particles.worldToLocal(out);
      return isFinite(out.x) && isFinite(out.y) && Math.abs(out.x) < 8.5 && Math.abs(out.y) < 8.5;
    }
  }
  particlePointerPlaneNormal.set(0, 0, 1);
  particlePointerPlane.set(particlePointerPlaneNormal, 0);
  if (particlePointerRay.ray.intersectPlane(particlePointerPlane, particlePointerWorldHit)) {
    out.copy(particlePointerWorldHit);
    return isFinite(out.x) && isFinite(out.y) && Math.abs(out.x) < 8.5 && Math.abs(out.y) < 8.5;
  }
  return false;
}

function queueParticlePointerFrame(clientX, clientY) {
  var mx = (clientX / innerWidth) * 2 - 1;
  var my = -(clientY / innerHeight) * 2 + 1;
  pointerTarget.x = mx; pointerTarget.y = my;
  particlePointerFrame.ndcX = mx;
  particlePointerFrame.ndcY = my;
  particlePointerFrame.dirty = true;
}

function updateParticlePointerFrame() {
  if (!particlePointerFrame.dirty) return;
  particlePointerFrame.dirty = false;
  if (particleLocalPointFromNdc(particlePointerFrame.ndcX, particlePointerFrame.ndcY, particlePointerLocalHit)) {
    mouseWorld.x = particlePointerLocalHit.x;
    mouseWorld.y = particlePointerLocalHit.y;
    mouseActive = true;
  } else {
    mouseWorld.set(-999, -999, 0);
    mouseActive = false;
  }
}

function beginParticlePointerDrag(e) {
  if (e.button === 2) return;
  if (isPointerOverUi(e)) return;
  markRenderInteraction('canvas-drag', 1200);
  idleGuidePointerDown(e);
  orbit.rotating = true; orbit.last.x = e.clientX; orbit.last.y = e.clientY;
  particlePointerSpin.active = true;
  particlePointerSpin.lastX = e.clientX;
  particlePointerSpin.lastY = e.clientY;
  particlePointerSpin.lastT = performance.now();
  if (typeof particleSpin !== 'undefined') particleSpin.vx = particleSpin.vy = 0;
  mouseDownAt.x = e.clientX; mouseDownAt.y = e.clientY;
  mouseDownAt.t = performance.now(); mouseDownAt.hadDrag = false;
}

function clampParticleSpinVelocity(v) {
  if (!isFinite(v)) return 0;
  return Math.max(-PARTICLE_SPIN_MAX, Math.min(PARTICLE_SPIN_MAX, v));
}

function applyParticleSpinDrag(dx, dy, dt) {
  var rx = dy * PARTICLE_POINTER_SPIN_X;
  var ry = dx * PARTICLE_POINTER_SPIN_Y;
  gestureRotation.x += rx;
  gestureRotation.y += ry;
  if (dt > 0) {
    particleSpin.vx = clampParticleSpinVelocity(rx / dt * 0.46);
    particleSpin.vy = clampParticleSpinVelocity(ry / dt * 0.46);
  }
}

function resetParticleRotationTarget(syncVisual) {
  gestureRotation.x = 0;
  gestureRotation.y = 0;
  particleSpin.vx = 0;
  particleSpin.vy = 0;
  if (syncVisual && particles) {
    particles.rotation.set(0, 0, 0);
    if (bloomParticles) bloomParticles.rotation.set(0, 0, 0);
    if (floatGroup) floatGroup.rotation.set(0, 0, 0);
    if (backCoverGroup) backCoverGroup.rotation.set(0, 0, 0);
  }
}

function rebaseParticleRotationAxis(axis) {
  var limit = Math.PI * 10;
  if (Math.abs(gestureRotation[axis]) < limit) return;
  var offset = Math.round(gestureRotation[axis] / (Math.PI * 2)) * Math.PI * 2;
  gestureRotation[axis] -= offset;
  if (particles) particles.rotation[axis] -= offset;
  if (bloomParticles) bloomParticles.rotation[axis] -= offset;
  if (floatGroup) floatGroup.rotation[axis] -= offset;
  if (backCoverGroup) backCoverGroup.rotation[axis] -= offset;
  if (skullParticleGroup) skullParticleGroup.rotation[axis] -= offset;
  if (stageLyrics.group) stageLyrics.group.rotation[axis] -= offset;
}

function rebaseParticleRotationIfNeeded() {
  rebaseParticleRotationAxis('x');
  rebaseParticleRotationAxis('y');
}

function tickGestureRotation(dt) {
  var spinDecay = Math.pow(particleSpin.damping, emilyFrameScale(dt));
  var spinTravel = particleSpin.damping === 1 ? dt :
    (1 - spinDecay) / ((1 - particleSpin.damping) * 60);
  if (Math.abs(particleSpin.vx) > 0.0001 || Math.abs(particleSpin.vy) > 0.0001) {
    var rx = particleSpin.vx * spinTravel;
    var ry = particleSpin.vy * spinTravel;
    gestureRotation.x += rx;
    gestureRotation.y += ry;
    rebaseParticleRotationIfNeeded();
  }
  particleSpin.vx *= spinDecay;
  particleSpin.vy *= spinDecay;
  if (Math.abs(particleSpin.vx) < 0.01) particleSpin.vx = 0;
  if (Math.abs(particleSpin.vy) < 0.01) particleSpin.vy = 0;
  gestureGrip.value += (gestureGrip.target - gestureGrip.value) * emilyFrameBlend((gestureGrip.target > gestureGrip.value ? 0.18 : 0.10), dt);
  gestureGrip.pulse *= Math.pow(0.84, dt * 60);
  if (uniforms.uGestureGrip) uniforms.uGestureGrip.value = clampRange(gestureGrip.value + gestureGrip.pulse * 0.16, 0, 1);
  // hand active 自然衰减 (无手时)
  if (gestureActive && handLmSmooth && performance.now() - handLmLastSeen > 200) {
    uniforms.uHandActive.value *= Math.pow(0.94, emilyFrameScale(dt));
    gestureGrip.target *= Math.pow(0.92, emilyFrameScale(dt));
    if (uniforms.uHandActive.value < 0.02) uniforms.uHandActive.value = 0;
  }
}

function unlockCenteredView() {
  orbit.centerLocked = false;
}

function clearCenteredViewOffsets() {
  pointerTarget.x = 0;
  pointerTarget.y = 0;
  pointerParallax.x = 0;
  pointerParallax.y = 0;
  mouseWorld.set(-999, -999, 0);
  mouseActive = false;
  headParallax.x = 0;
  headParallax.y = 0;
  headParallax.active = false;
  headNeutral = null;
  if (typeof gestureRotation !== 'undefined') {
    gestureRotation.x = 0;
    gestureRotation.y = 0;
  }
  if (typeof particleSpin !== 'undefined') {
    particleSpin.vx = 0;
    particleSpin.vy = 0;
  }
  if (typeof pinchState !== 'undefined') pinchState.active = false;
  if (typeof particlePointerSpin !== 'undefined') particlePointerSpin.active = false;
  if (typeof resetParticleRotationTarget === 'function') resetParticleRotationTarget(false);
  if (typeof uniforms !== 'undefined' && uniforms.uHandActive) {
    uniforms.uHandActive.value = 0;
    uniforms.uHandXY.value.set(-999, -999);
    if (uniforms.uGestureGrip) uniforms.uGestureGrip.value = 0;
  }
}

function dampCameraImpulseForRecenter(strength) {
  var damp = clampRange(strength == null ? 0.36 : strength, 0, 1);
  orbit.cineTheta *= damp;
  orbit.cinePhi *= damp;
  orbit.cineRadius *= damp;
  camPunch *= damp;
  if (typeof beatCam !== 'undefined' && beatCam) {
    beatCam.thetaKick *= damp;
    beatCam.phiKick *= damp;
    beatCam.radiusKick *= damp;
    beatCam.rollKick *= damp;
    beatCam.punch *= damp;
  }
}

// PointerEvent/touch glue. NDC is computed from the actual displayed canvas;
// the original queue function still receives its original viewport coordinates.
(function () {
  'use strict';
  var canvas = null;
  var active = new Map();
  var listeners = [];
  var pinchDistance = 0;
  var lastTapAt = 0, lastTapX = 0, lastTapY = 0;
  function queuePoint(x, y) {
    if (!canvas) return;
    var rect = canvas.getBoundingClientRect();
    if (!rect.width || !rect.height) return;
    queueParticlePointerFrame((x - rect.left) / rect.width * innerWidth,
      (y - rect.top) / rect.height * innerHeight);
  }
  function clearPointer() {
    particlePointerFrame.dirty = false;
    mouseWorld.set(-999, -999, 0);
    mouseActive = false;
  }
  function cancel() {
    active.clear(); pinchDistance = 0;
    orbit.rotating = false; particlePointerSpin.active = false;
    particleSpin.vx = particleSpin.vy = 0;
    clearPointer();
  }
  function zoomByWheel(deltaY) {
    // Original preset-0 wheel branch: 00-pointer-cover-particles.js:171-173.
    unlockCenteredView();
    orbit.userRadius = Math.max(orbit.minRadius, Math.min(orbit.maxRadius, orbit.userRadius + deltaY * 0.005));
    if (orbit.recentering) orbit.recentering = false;
  }
  function distance() {
    var points = Array.from(active.values());
    return points.length < 2 ? 0 : Math.hypot(points[0].x - points[1].x, points[0].y - points[1].y);
  }
  function down(event) {
    if (event.button === 2) return;
    event.preventDefault();
    active.set(event.pointerId, {x:event.clientX,y:event.clientY});
    try { canvas.setPointerCapture(event.pointerId); } catch (_) {}
    if (active.size === 1) {
      beginParticlePointerDrag(event);
      queuePoint(event.clientX,event.clientY);
    } else {
      pinchDistance = distance();
      orbit.rotating = false; particlePointerSpin.active = false;
      particleSpin.vx = particleSpin.vy = 0;
      mouseDownAt.hadDrag = true;
      clearPointer();
    }
  }
  function move(event) {
    if (active.has(event.pointerId)) active.set(event.pointerId, {x:event.clientX,y:event.clientY});
    if (active.size > 1) {
      event.preventDefault();
      var nextDistance = distance();
      if (pinchDistance > 0) zoomByWheel(pinchDistance - nextDistance);
      pinchDistance = nextDistance;
      return;
    }
    if (orbit.rotating && active.has(event.pointerId)) {
      event.preventDefault();
      // Original mousedown/mousemove branch, with its original coefficients.
      unlockCenteredView();
      var dx = event.clientX - orbit.last.x, dy = event.clientY - orbit.last.y;
      if (particlePointerSpin.active) {
        var nowSpin = performance.now();
        var spinDt = Math.max(1 / 120, Math.min(0.08, (nowSpin - particlePointerSpin.lastT) / 1000 || 1 / 60));
        applyParticleSpinDrag(dx, dy, spinDt);
        particlePointerSpin.lastX = event.clientX;
        particlePointerSpin.lastY = event.clientY;
        particlePointerSpin.lastT = nowSpin;
      }
      orbit.last.x = event.clientX; orbit.last.y = event.clientY;
      var totalDx = event.clientX - mouseDownAt.x, totalDy = event.clientY - mouseDownAt.y;
      if (Math.sqrt(totalDx * totalDx + totalDy * totalDy) > CLICK_THRESHOLD) mouseDownAt.hadDrag = true;
      if (orbit.recentering) orbit.recentering = false;
    }
    if (event.pointerType === 'mouse' || active.has(event.pointerId)) queuePoint(event.clientX,event.clientY);
  }
  function recenter() {
    // Original Emily branch of recenterCamera(), excluding absent desktop UI.
    orbit.centerLocked = true;
    orbit.recentering = true;
    orbit.recenterStartedAt = performance.now();
    dampCameraImpulseForRecenter(0.32);
    clearCenteredViewOffsets();
    orbit.focus.active = false;
  }
  function up(event) {
    var wasActive = active.has(event.pointerId);
    active.delete(event.pointerId);
    orbit.rotating = false; particlePointerSpin.active = false;
    pinchDistance = 0;
    // Android double tap maps to the original desktop double-click recenter.
    if (wasActive && active.size === 0 && !mouseDownAt.hadDrag && event.pointerType !== 'mouse') {
      var now = performance.now();
      if (lastTapAt && now - lastTapAt < 320 && Math.hypot(event.clientX-lastTapX,event.clientY-lastTapY) < 24) {
        recenter(); lastTapAt = 0;
      } else { lastTapAt=now;lastTapX=event.clientX;lastTapY=event.clientY; }
    }
    if (event.pointerType !== 'mouse') clearPointer();
    try { canvas.releasePointerCapture(event.pointerId); } catch (_) {}
  }
  function wheel(event) { event.preventDefault(); zoomByWheel(event.deltaY); }
  function leave() { if (!active.size) clearPointer(); }
  function add(type, fn) { canvas.addEventListener(type,fn,{passive:false});listeners.push([type,fn]); }
  function init(element) {
    if (canvas) for (var i=0;i<listeners.length;i++) canvas.removeEventListener(listeners[i][0],listeners[i][1]);
    cancel(); listeners=[];
    canvas=element || renderer.domElement;
    canvas.style.touchAction='none';
    add('pointerdown',down); add('pointermove',move); add('pointerup',up);
    add('pointercancel',cancel); add('pointerleave',leave); add('wheel',wheel);
    add('dblclick',recenter);
  }
  function step(dt) {
    if (!canvas || !particles || !uniforms) return;
    updateParticlePointerFrame();
    uniforms.uMouseXY.value.set(mouseWorld.x,mouseWorld.y);
    uniforms.uMouseActive.value = mouseActive ? 1 : 0;
    tickGestureRotation(dt);
    // Original main-loop particle rotation and layer synchronization.
    var targetRotY = orbit.centerLocked ? 0 : (headParallax.active ? headParallax.x * 0.5 : 0) + gestureRotation.y;
    var targetRotX = orbit.centerLocked ? 0 : (headParallax.active ? -headParallax.y * 0.35 : 0) + gestureRotation.x;
    particles.rotation.y += (targetRotY - particles.rotation.y) * emilyFrameBlend(0.055, dt);
    particles.rotation.x += (targetRotX - particles.rotation.x) * emilyFrameBlend(0.055, dt);
    if (bloomParticles) bloomParticles.rotation.copy(particles.rotation);
    if (floatGroup) floatGroup.rotation.copy(particles.rotation);
    if (backCoverGroup) backCoverGroup.rotation.copy(particles.rotation);
  }
  window.EmilyGestures={init:init,step:step,cancel:cancel,recenter:recenter};
})();

/* Android host boundary. Visual values are loaded from Mineradio's bundled default archive. */
'use strict';
var fx = {};
var playing = false;
var pointerDown = false;
var mouseWorld = {x:-999,y:-999};
var mouseActive = false;
var handGestureState = {active:false,grip:0};
var SKULL_PRESET_INDEX = 6;
function clamp01(v){return Math.max(0,Math.min(1,Number(v)||0));}
function clampRange(v,min,max){return Math.max(min,Math.min(max,Number(v)||0));}
function lerp(a,b,t){return a+(b-a)*t;}
function visualEase(t){return t*t*(3-2*t);}

// Preserve the authored 60 Hz response while drawing on every display frame.
function emilyFrameScale(dt) {
  var seconds = Number(dt);
  return Number.isFinite(seconds) ? Math.max(0, Math.min(.1, seconds)) * 60 : 1;
}
function emilyFrameBlend(weight, dt) {
  return 1 - Math.pow(1 - Math.max(0, Math.min(1, weight)), emilyFrameScale(dt));
}
function emilyFrameDampedFollow(current, target, weight, retention, dt) {
  // Solve the original follow-then-decay step as one affine response.
  var remainder = retention * (1 - weight);
  var equilibrium = target * retention * weight / (1 - remainder);
  return equilibrium + (current - equilibrium) * Math.pow(remainder, emilyFrameScale(dt));
}
function showToast(){}
function isDeepBackgroundMode(){return document.hidden;}
function isDesktopShelfMode(){return false;}
function isShelfVisible(){return false;}
function isAnyPanelOpen(){return false;}
function isRenderInteractionActive(){return false;}
function runtimeAnalysisStride(){return 1;}
function runtimePerfBudgetLevel(){return 2;}
function hasVisibleTrack(){return true;}
function isWallpaperModeEnabled(){return false;}
function reportEmilyError(error){
  var msg=String(error&&error.message||error);
  console.error('Emily: '+msg);
  if(window.Android&&Android.onError)Android.onError(msg);
}
window.addEventListener('error',function(e){reportEmilyError(e.error||e.message);});
window.addEventListener('unhandledrejection',function(e){reportEmilyError(e.reason);});

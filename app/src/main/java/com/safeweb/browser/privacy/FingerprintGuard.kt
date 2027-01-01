package com.safeweb.browser.privacy

import android.webkit.WebView
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.security.SecureRandom

/**
 * Fingerprinting reduction for a WebView, which has no platform switch for any of this:
 * one injected script that farbles the readbacks fingerprinters use and normalizes the
 * cheap navigator/screen values, in the spirit of Brave's farbling rather than a blocker
 * that breaks pages.
 *
 * What it does, and the shape of each choice:
 * - Canvas: `getImageData`, `toDataURL` and `toBlob` readbacks get a deterministic
 *   ±1 nudge on a sparse set of pixels. The nudge is seeded per session AND per site, so
 *   the same site re-reading its canvas in one session sees the same answer (nothing that
 *   compares two reads of its own canvas breaks), a different site sees a different one,
 *   and the next launch differs again. Large canvases are left alone: copying a
 *   multi-megapixel export to noise it costs real memory, and fingerprint canvases are
 *   small. That is a stated gap, not an oversight.
 * - WebGL: the unmasked vendor/renderer strings answer with generic values, the debug
 *   renderer extension is hidden, and `readPixels` gets the same sparse ±1 treatment.
 *   Extensions a page needs to render are untouched, so games and maps keep working;
 *   a site may pick a lower quality tier than the GPU deserves, which is the honest cost.
 * - Audio: analyser readbacks get tiny deterministic noise. `AudioBuffer.getChannelData`
 *   is deliberately NOT touched — it hands back the live samples a page is about to play,
 *   and writing into them to fool an offline-render fingerprint would alter real audio.
 *   The offline-audio fingerprint therefore still works; that residual is documented in
 *   the settings summary rather than hidden.
 * - Fonts: `measureText` widths are rounded to the nearest half pixel, which blurs the
 *   width table font enumeration builds. `document.fonts.check` is left truthful: lying
 *   there breaks icon-font fallbacks on ordinary pages for very little gain.
 * - Navigator/screen: `hardwareConcurrency` and `deviceMemory` answer with common
 *   values, `languages` is capped at two (the first stays his, so in-page language
 *   choice is unchanged), `maxTouchPoints` is capped, colour depth answers 24, the
 *   battery API is removed, connection speed/RTT are bucketed, and
 *   `userAgentData.getHighEntropyValues` returns the reduced set Chrome itself is moving
 *   to (no model, no platform version). Screen size, timezone and `navigator.language`
 *   are NOT faked: pages lay out, schedule and localize from them, and a lie there breaks
 *   calendars and AI chats — the exact sites this must not break.
 *
 * Timing, honestly: where the WebView supports document-start scripts the guard is
 * installed before any page script runs, in every frame. Where it does not, the caller
 * evaluates it at page start, and a page script that ran first read the unguarded values.
 * There is no third option in WebView; the fallback is still worth having because most
 * fingerprinting runs after load, from tag managers.
 *
 * The guard never touches the network, storage or the DOM the policy inspector reads, so
 * it cannot weaken porn/proxy blocking: the gate decides before this script exists, and
 * this script has no way to ask it for anything.
 */
object FingerprintGuard {

    /**
     * One seed per process, never stored. Normal and private tabs run in different
     * processes, so they never share a seed; a relaunch is a new seed. Storing it would
     * turn the noise into a stable identifier, which is the thing being prevented.
     */
    private val sessionSeed: Long = SecureRandom().nextLong()

    /** The script for this session. Pure apart from the seed, so tests can pin its shape. */
    fun script(): String = script(sessionSeed)

    fun script(seed: Long): String = SCRIPT.replace(SEED_PLACEHOLDER, seed.toString())

    /**
     * Installs the guard as a document-start script when the WebView supports it and
     * returns the handler so the caller can remove it when the setting is turned off.
     * Returns null when unsupported or refused — the caller then falls back to evaluating
     * [script] at page start. Never throws: a privacy nicety must not take a tab down.
     */
    fun install(webView: WebView): ScriptHandler? {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            return null
        }
        return runCatching {
            WebViewCompat.addDocumentStartJavaScript(webView, script(), setOf("*"))
        }.getOrNull()
    }

    private const val SEED_PLACEHOLDER = "__SAFEWEB_FP_SEED__"

    // Written as one literal so what is reviewed is byte-for-byte what runs in the page.
    // Every wrap is individually guarded: a WebView missing one API loses that one
    // protection, not the rest, and never throws into page code.
    private val SCRIPT = """
        (function () {
          'use strict';
          try {
            if (window.__safewebPrivacyGuard) return;
            Object.defineProperty(window, '__safewebPrivacyGuard', {
              value: true, configurable: false, enumerable: false
            });
          } catch (e) { return; }

          var SEED = __SAFEWEB_FP_SEED__;
          function hashStr(s) {
            var h = 2166136261 >>> 0;
            for (var i = 0; i < s.length; i++) {
              h ^= s.charCodeAt(i);
              h = Math.imul(h, 16777619);
            }
            return h >>> 0;
          }
          // Per site as well as per session: two sites cannot compare notes, and one
          // site re-reading in the same session gets a stable answer.
          var originSeed = (SEED ^ hashStr(String(location.hostname || ''))) >>> 0;
          function rand(n) {
            var x = (originSeed ^ Math.imul((n | 0) + 1, 2654435761)) >>> 0;
            x ^= x >>> 15;
            x = Math.imul(x, 2246822519);
            x ^= x >>> 13;
            return (x >>> 0) / 4294967296;
          }
          function def(obj, prop, value) {
            try {
              Object.defineProperty(obj, prop, {
                get: function () { return value; }, configurable: true, enumerable: true
              });
            } catch (e) {}
          }

          // Wrapped functions answer Function.prototype.toString like native ones, so the
          // guard is not itself a one-bit fingerprint ("this browser farbles").
          var masked = [];
          function mask(fn, name) {
            try { masked.push([fn, 'function ' + (name || fn.name || '') + '() { [native code] }']); } catch (e) {}
            return fn;
          }
          try {
            var nativeToString = Function.prototype.toString;
            var toString = function toString() {
              for (var i = 0; i < masked.length; i++) {
                if (masked[i][0] === this) return masked[i][1];
              }
              return nativeToString.call(this);
            };
            mask(toString, 'toString');
            Function.prototype.toString = toString;
          } catch (e) {}

          // ---- Canvas -------------------------------------------------------------
          function noisePixels(data, salt) {
            if (!data || data.length < 4) return;
            var pixels = Math.floor(data.length / 4);
            var stride = Math.max(1, Math.floor(pixels / 64));
            for (var p = 0; p < pixels; p += stride) {
              var channel = Math.floor(rand(salt + p * 3) * 3);
              var idx = p * 4 + channel;
              var delta = rand(salt + p * 3 + 1) < 0.5 ? -1 : 1;
              var next = data[idx] + delta;
              if (next < 0) next = 1;
              if (next > 255) next = 254;
              data[idx] = next;
            }
          }
          try {
            var ctxProto = window.CanvasRenderingContext2D && CanvasRenderingContext2D.prototype;
            if (ctxProto && ctxProto.getImageData) {
              var origGetImageData = ctxProto.getImageData;
              ctxProto.getImageData = mask(function getImageData() {
                var img = origGetImageData.apply(this, arguments);
                try {
                  var c = this.canvas;
                  noisePixels(img.data, (c ? (c.width * 131 + c.height) : 0) + img.width);
                } catch (e) {}
                return img;
              }, 'getImageData');
            }
            if (ctxProto && ctxProto.measureText) {
              var origMeasureText = ctxProto.measureText;
              ctxProto.measureText = mask(function measureText() {
                var metrics = origMeasureText.apply(this, arguments);
                try {
                  Object.defineProperty(metrics, 'width', {
                    value: Math.round(metrics.width * 2) / 2, configurable: true
                  });
                } catch (e) {}
                return metrics;
              }, 'measureText');
            }
            var canvasProto = window.HTMLCanvasElement && HTMLCanvasElement.prototype;
            if (canvasProto) {
              var noisedCopy = function (canvas) {
                try {
                  if (!canvas.width || !canvas.height) return canvas;
                  if (canvas.width * canvas.height > 4000000) return canvas;
                  var copy = document.createElement('canvas');
                  copy.width = canvas.width;
                  copy.height = canvas.height;
                  var copyCtx = copy.getContext('2d');
                  if (!copyCtx) return canvas;
                  copyCtx.drawImage(canvas, 0, 0);
                  // The wrapped getImageData above applies the noise; writing it back
                  // makes the encoded copy differ while the page's canvas is untouched.
                  var img = copyCtx.getImageData(0, 0, copy.width, copy.height);
                  copyCtx.putImageData(img, 0, 0);
                  return copy;
                } catch (e) {
                  // A tainted canvas throws here exactly as the original call would.
                  return canvas;
                }
              };
              if (canvasProto.toDataURL) {
                var origToDataURL = canvasProto.toDataURL;
                canvasProto.toDataURL = mask(function toDataURL() {
                  return origToDataURL.apply(noisedCopy(this), arguments);
                }, 'toDataURL');
              }
              if (canvasProto.toBlob) {
                var origToBlob = canvasProto.toBlob;
                canvasProto.toBlob = mask(function toBlob() {
                  return origToBlob.apply(noisedCopy(this), arguments);
                }, 'toBlob');
              }
            }
          } catch (e) {}

          // ---- WebGL --------------------------------------------------------------
          function wrapGL(proto) {
            if (!proto) return;
            try {
              if (proto.getParameter) {
                var origGetParameter = proto.getParameter;
                proto.getParameter = mask(function getParameter(pname) {
                  if (pname === 37445) return 'Google Inc.'; // UNMASKED_VENDOR_WEBGL
                  if (pname === 37446) return 'ANGLE (Generic, Generic GPU, OpenGL ES 3.2)';
                  if (pname === 7936) return 'WebKit'; // VENDOR
                  if (pname === 7937) return 'WebKit WebGL'; // RENDERER
                  return origGetParameter.call(this, pname);
                }, 'getParameter');
              }
              if (proto.getExtension) {
                var origGetExtension = proto.getExtension;
                proto.getExtension = mask(function getExtension(name) {
                  if (name && String(name).toLowerCase() === 'webgl_debug_renderer_info') return null;
                  return origGetExtension.call(this, name);
                }, 'getExtension');
              }
              if (proto.getSupportedExtensions) {
                var origExtensions = proto.getSupportedExtensions;
                proto.getSupportedExtensions = mask(function getSupportedExtensions() {
                  var list = origExtensions.call(this);
                  if (!list) return list;
                  return list.filter(function (n) { return n !== 'WEBGL_debug_renderer_info'; });
                }, 'getSupportedExtensions');
              }
              if (proto.readPixels) {
                var origReadPixels = proto.readPixels;
                proto.readPixels = mask(function readPixels() {
                  var result = origReadPixels.apply(this, arguments);
                  try {
                    var pixels = arguments[6];
                    if (pixels && pixels.length && pixels.BYTES_PER_ELEMENT === 1) {
                      noisePixels(pixels, 7919);
                    }
                  } catch (e) {}
                  return result;
                }, 'readPixels');
              }
            } catch (e) {}
          }
          try {
            wrapGL(window.WebGLRenderingContext && WebGLRenderingContext.prototype);
            wrapGL(window.WebGL2RenderingContext && WebGL2RenderingContext.prototype);
          } catch (e) {}

          // ---- Audio (analyser readbacks only; live samples are never touched) -----
          try {
            var analyserProto = window.AnalyserNode && AnalyserNode.prototype;
            if (analyserProto) {
              var wrapAnalyser = function (name, salt, amplitude) {
                var orig = analyserProto[name];
                if (!orig) return;
                analyserProto[name] = mask(function () {
                  var result = orig.apply(this, arguments);
                  try {
                    var data = arguments[0];
                    if (data && data.length) {
                      var stride = Math.max(1, Math.floor(data.length / 64));
                      for (var i = 0; i < data.length; i += stride) {
                        data[i] = data[i] + (rand(salt + i) - 0.5) * amplitude;
                      }
                    }
                  } catch (e) {}
                  return result;
                }, name);
              };
              wrapAnalyser('getFloatFrequencyData', 104729, 0.0001);
              wrapAnalyser('getFloatTimeDomainData', 1299709, 0.000001);
              wrapAnalyser('getByteFrequencyData', 15485863, 1);
              wrapAnalyser('getByteTimeDomainData', 32452843, 1);
            }
          } catch (e) {}

          // ---- Navigator / screen normalization -----------------------------------
          try {
            var nav = window.navigator;
            if (nav) {
              def(nav, 'hardwareConcurrency', 4);
              if ('deviceMemory' in nav) def(nav, 'deviceMemory', 4);
              try {
                if (nav.platform && String(nav.platform).indexOf('Linux') === 0) {
                  def(nav, 'platform', 'Linux armv8l');
                }
              } catch (e) {}
              try {
                if (nav.languages && nav.languages.length > 2) {
                  def(nav, 'languages', Array.prototype.slice.call(nav.languages, 0, 2));
                }
              } catch (e) {}
              try {
                if (nav.maxTouchPoints > 5) def(nav, 'maxTouchPoints', 5);
              } catch (e) {}
              if ('getBattery' in nav) def(nav, 'getBattery', undefined);
              try {
                var connection = nav.connection;
                if (connection) {
                  if (typeof connection.downlink === 'number') {
                    def(connection, 'downlink', Math.min(10, Math.max(1, Math.round(connection.downlink))));
                  }
                  if (typeof connection.rtt === 'number') {
                    def(connection, 'rtt', Math.round(connection.rtt / 50) * 50);
                  }
                }
              } catch (e) {}
              try {
                var uaData = nav.userAgentData;
                if (uaData && uaData.getHighEntropyValues) {
                  var origHighEntropy = uaData.getHighEntropyValues;
                  Object.defineProperty(uaData, 'getHighEntropyValues', {
                    configurable: true,
                    value: mask(function getHighEntropyValues(hints) {
                      return origHighEntropy.call(uaData, hints).then(function (values) {
                        try {
                          values.model = '';
                          values.platformVersion = '';
                          values.architecture = '';
                          values.bitness = '';
                          if (values.uaFullVersion) {
                            values.uaFullVersion = String(values.uaFullVersion).split('.')[0] + '.0.0.0';
                          }
                          if (values.fullVersionList) {
                            values.fullVersionList = values.fullVersionList.map(function (entry) {
                              return {
                                brand: entry.brand,
                                version: String(entry.version).split('.')[0] + '.0.0.0'
                              };
                            });
                          }
                        } catch (e) {}
                        return values;
                      });
                    }, 'getHighEntropyValues')
                  });
                }
              } catch (e) {}
            }
            if (window.screen) {
              def(window.screen, 'colorDepth', 24);
              def(window.screen, 'pixelDepth', 24);
            }
          } catch (e) {}
        })();
    """.trimIndent()
}

// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.web.cdp

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.math.roundToInt

/** One brand and version the engine reports about itself (one version form each for UA-CH brands / fullVersionList). */
data class Brand(val brand: String, val major: String, val full: String)

/**
 * Identity for desktop web pages: Linux desktop UA and UA-CH, with the engine version truthfully taken from this phone's WebView, and the brands taken from the engine itself (minus Android WebView).
 * Everything a page can read must match this identity: UA / UA-CH / navigator.platform and the viewport, screen and pixel ratio are set by emulation ([userAgentOverride],
 * [metricsOverride], [emulationCalls]); what emulation cannot set (touch capability, pointer and hover media queries, window frame, WebView-specific traces)
 * is filled in by [identityScript], injected at document start. The time zone is untouched, this phone's is kept; the language also defaults to this phone's, and when the user picked a language in Mika,
 * the request header and navigator.language(s) switch to that one (see [PageLanguage]).
 * Mobile sites are never changed; they use this phone's real mobile identity.
 */
object DesktopProfile {
    /** Viewport width of the desktop version (CSS pixels). */
    const val WIDTH = 1280
    const val FALLBACK_HEIGHT = 800
    /** Host display for desktop tabs: draws the desktop viewport at 1 CSS pixel to 1 pixel. */
    const val HOST_WIDTH = WIDTH
    const val HOST_HEIGHT = 800
    const val HOST_DPI = 160
    const val NAVIGATOR_PLATFORM = "Linux x86_64"
    const val PLATFORM = "Linux"
    /** Height of the part of a desktop browser window outside the page (tab bar, address bar): the window frame is this much taller than the page viewport. */
    const val WINDOW_CHROME_PX = 85
    private const val WEBVIEW_BRAND = "Android WebView"
    private val CHROME = Regex("""Chrome/(\d+)((?:\.\d+)*)""")

    /** Take the version from the engine's default UA: (major version, full version). */
    fun version(defaultUa: String): Pair<String, String>? =
        CHROME.find(defaultUa)?.let { m -> m.groupValues[1] to (m.groupValues[1] + m.groupValues[2]) }

    /** By convention the version in the UA has only the major version (the rest are 0). */
    fun userAgent(major: String): String =
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$major.0.0.0 Safari/537.36"

    /** The engine's brands minus Android WebView; when unavailable, use Chromium plus a placeholder brand. */
    fun brands(engine: List<Brand>?, major: String, full: String): List<Brand> =
        engine?.filter { it.brand != WEBVIEW_BRAND }?.takeIf { l -> l.any { it.brand == "Chromium" } }
            ?: listOf(Brand("Chromium", major, full), Brand("Not_A Brand", "24", "24.0.0.0"))

    /**
     * Parameters of `Emulation.setUserAgentOverride`. No acceptLanguage here: when following the system, the language stays the user's;
     * when the user picked a language in Mika, [PageLanguage.withLanguage] adds it.
     */
    fun userAgentOverride(major: String, full: String, brands: List<Brand>): JsonObject = buildJsonObject {
        put("userAgent", userAgent(major))
        put("platform", NAVIGATOR_PLATFORM)
        put("userAgentMetadata", metadata(brands, full, PLATFORM, "", "x86", "", mobile = false, bitness = "64", wow64 = false))
    }

    /** CDP `Emulation.UserAgentMetadata` (UA-CH); shared by the desktop identity and the mobile default identity ([PageLanguage.mobileOverride]). */
    fun metadata(
        brands: List<Brand>, fullVersion: String, platform: String, platformVersion: String,
        architecture: String, model: String, mobile: Boolean, bitness: String, wow64: Boolean,
    ): JsonObject = buildJsonObject {
        put("brands", JsonArray(brands.map { b -> buildJsonObject { put("brand", b.brand); put("version", b.major) } }))
        put("fullVersionList", JsonArray(brands.map { b -> buildJsonObject { put("brand", b.brand); put("version", b.full) } }))
        put("fullVersion", fullVersion)
        put("platform", platform)
        put("platformVersion", platformVersion)
        put("architecture", architecture)
        put("model", model)
        put("mobile", mobile)
        put("bitness", bitness)
        put("wow64", wow64)
    }

    /** The viewport height scales the host's aspect ratio up to the desktop width, so the whole page exactly fills the host; 800 when the host size is unknown. */
    fun height(viewW: Int, viewH: Int): Int =
        if (viewW > 0 && viewH > 0) (WIDTH.toDouble() * viewH / viewW).roundToInt() else FALLBACK_HEIGHT

    /**
     * Scale of the emulated frame: unscaled, 1 CSS pixel takes [density] (the page's devicePixelRatio without emulation) view pixels,
     * and a desktop-width page may show only a strip on the left; scaled so the full page [WIDTH] exactly fills the view width, the ratio of view pixels to CSS pixels is viewW / WIDTH
     * (screen reading converts with it). On the desktop host the view width is [WIDTH], one to one.
     */
    fun fitScale(viewW: Int, density: Float): Double? =
        if (viewW > 0 && density > 0f) viewW / (WIDTH * density.toDouble()) else null

    /**
     * Parameters of `Emulation.setDeviceMetricsOverride`: desktop width, pixel ratio 1, not mobile; [scale] shrinks the whole page to display within the host width.
     * The screen is taken as "window fills the whole screen": width equals the viewport, height is the viewport plus the browser window frame ([WINDOW_CHROME_PX]), matching the outerHeight the script gives.
     */
    fun metricsOverride(viewW: Int, viewH: Int, scale: Double?): JsonObject = buildJsonObject {
        val h = height(viewW, viewH)
        put("width", WIDTH)
        put("height", h)
        put("deviceScaleFactor", 1)
        put("mobile", false)
        put("screenWidth", WIDTH)
        put("screenHeight", h + WINDOW_CHROME_PX)
        put("screenOrientation", buildJsonObject {
            val landscape = WIDTH >= h + WINDOW_CHROME_PX
            put("type", if (landscape) "landscapePrimary" else "portraitPrimary")
            put("angle", 0)
        })
        scale?.let { put("scale", it) }
    }

    /**
     * Emulation commands the desktop version sends besides UA and viewport (method, params): no touch emulation, the mouse does not generate touch events,
     * pointer and hover report as mouse (when the engine does not recognize these media features this one has no effect, and [identityScript] is the catch-all).
     * Each is sent separately; one being rejected does not affect the others.
     */
    fun emulationCalls(): List<Pair<String, JsonObject>> = listOf(
        "Emulation.setTouchEmulationEnabled" to buildJsonObject { put("enabled", false) },
        "Emulation.setEmitTouchEventsForMouse" to buildJsonObject { put("enabled", false) },
        "Emulation.setEmulatedMedia" to buildJsonObject {
            put("features", JsonArray(DESKTOP_MEDIA.map { (n, v) -> buildJsonObject { put("name", n); put("value", v) } }))
        },
    )

    /**
     * Which viewport command the desktop version uses: an Agent tab uses emulation to fit the whole [WIDTH] page into the view ([metricsOverride]; screen reading and input coordinates convert by [scale]);
     * a tab the user views and taps by hand ([handOperated]) gets no viewport emulation (that one is cleared), leaving it to the WebView's own wide viewport and overview mode:
     * on open the whole page fits the screen and can be pinch-zoomed; emulation fixes the zoom, so it could not be zoomed. UA, UA-CH and the identity patch are the same for both kinds of tab.
     */
    fun viewportCall(handOperated: Boolean, viewW: Int, viewH: Int, scale: Double?): Pair<String, JsonObject> =
        if (handOperated) "Emulation.clearDeviceMetricsOverride" to JsonObject(emptyMap())
        else "Emulation.setDeviceMetricsOverride" to metricsOverride(viewW, viewH, scale)

    /** When switching back to mobile, clear the media features changed in [emulationCalls] (an empty list clears them). */
    fun clearMediaCall(): Pair<String, JsonObject> =
        "Emulation.setEmulatedMedia" to buildJsonObject { put("features", JsonArray(emptyList())) }

    private val DESKTOP_MEDIA = listOf("pointer" to "fine", "any-pointer" to "fine", "hover" to "hover", "any-hover" to "hover")

    /**
     * Patch the desktop version injects at the start of every document (frames included), filling in only what emulation cannot set:
     * - Touch: navigator.maxTouchPoints is 0, the ontouch* handler properties are removed, `document.createEvent('TouchEvent')` reports unsupported as on desktop;
     * - Pointer and hover: pointer / any-pointer / hover / any-hover in matchMedia answer as mouse (the rest goes to the engine unchanged),
     *   and the returned object's media is still the page's original text (changed on the prototype getter, so the object gains no own property);
     * - Window frame: outerWidth = innerWidth, outerHeight = innerHeight + [WINDOW_CHROME_PX];
     * - navigator.platform is [NAVIGATOR_PLATFORM] (matching the UA even without DevTools); navigator.webdriver is false;
     *   navigator.connection loses the mobile-only type; when window.chrome is missing an empty object is added (a desktop browser always has it).
     * Replaced getters call the original first (still throwing Illegal invocation for a wrong receiver) and then give the new value; replaced methods keep the original length;
     * their source shows like a built-in function, and toString from another window sees the same (every window's patch has the same source, recognized by source).
     * Same-origin frames created by page scripts (about:blank, srcdoc) do not always go through document-start injection: the first time one is reached via contentWindow / contentDocument,
     * the same patch is applied in the frame's own realm (falling back to this realm when the frame forbids eval). A window already reporting 0 touch points is not patched again.
     * UA, language, time zone and hardware parameters are not touched.
     */
    fun identityScript(): String = IDENTITY_SCRIPT
        .replace("__PLATFORM__", NAVIGATOR_PLATFORM)
        .replace("__CHROME_PX__", WINDOW_CHROME_PX.toString())

    private val IDENTITY_SCRIPT = """
(function desktopIdentity(W) {
  'use strict';
  try { if (!W.navigator || W.navigator.maxTouchPoints === 0) return; } catch (e) { return; }
  var FP = W.Function.prototype, readSource = FP.toString, ours = new Set(), lists = new WeakMap();
  function ownFn(fn) { ours.add(readSource.call(fn)); return fn; }
  function accessor(target, prop, answer) {
    var old = target && Object.getOwnPropertyDescriptor(target, prop);
    if (!old || typeof old.get !== 'function' || !old.configurable) return;
    var realGet = old.get;
    var get = ownFn(Object.getOwnPropertyDescriptor({ get [prop]() { return answer(realGet.call(this), this); } }, prop).get);
    Object.defineProperty(target, prop, { get: get, set: old.set, enumerable: old.enumerable, configurable: true });
  }
  function method(target, prop, body) {
    var old = target && Object.getOwnPropertyDescriptor(target, prop);
    if (!old || typeof old.value !== 'function' || !old.configurable) return;
    var real = old.value;
    var fn = ownFn({ [prop]() { return body.call(this, real, arguments); } }[prop]);
    Object.defineProperty(fn, 'length', { value: real.length, configurable: true });
    Object.defineProperty(target, prop, { value: fn, writable: old.writable, enumerable: old.enumerable, configurable: true });
  }
  function constant(v) { return function () { return v; }; }

  method(FP, 'toString', function (real, args) {
    var text = real.apply(this, args);
    return ours.has(text) ? 'function ' + this.name + '() { [native code] }' : text;
  });

  var nav = W.Navigator && W.Navigator.prototype;
  accessor(nav, 'maxTouchPoints', constant(0));
  accessor(nav, 'platform', constant('__PLATFORM__'));
  accessor(nav, 'webdriver', constant(false));

  [W, W.Document && W.Document.prototype, W.Element && W.Element.prototype,
   W.HTMLElement && W.HTMLElement.prototype, W.SVGElement && W.SVGElement.prototype].forEach(function (o) {
    if (!o) return;
    ['ontouchstart', 'ontouchend', 'ontouchmove', 'ontouchcancel'].forEach(function (p) {
      var d = Object.getOwnPropertyDescriptor(o, p);
      if (d && d.configurable) delete o[p];
    });
  });
  method(W.Document && W.Document.prototype, 'createEvent', function (real, args) {
    if (args.length && /^\s*touchevents?\s*${'$'}/i.test(String(args[0]))) {
      throw new W.DOMException("Failed to execute 'createEvent' on 'Document': The provided event type ('" + args[0] + "') is invalid.", 'NotSupportedError');
    }
    return real.apply(this, args);
  });

  var FEATURE = /\(\s*(any-)?(pointer|hover)\s*(?::\s*([a-z-]+)\s*)?\)/gi;
  var TRUE_Q = '(min-width: 0px)', FALSE_Q = '(max-width: 0px) and (min-width: 1px)';
  function asMouse(all, any, feature, value) {
    if (!value) return TRUE_Q;
    value = value.toLowerCase();
    return (feature.toLowerCase() === 'pointer' ? value === 'fine' : value === 'hover') ? TRUE_Q : FALSE_Q;
  }
  method(W, 'matchMedia', function (real, args) {
    if (!args.length) return real.apply(this, args);
    var query = String(args[0]);
    FEATURE.lastIndex = 0;
    if (!FEATURE.test(query)) return real.apply(this, args);
    var list = real.call(this, query.replace(FEATURE, asMouse));
    lists.set(list, real.call(this, query).media);
    return list;
  });
  accessor(W.MediaQueryList && W.MediaQueryList.prototype, 'media', function (v, self) { return lists.has(self) ? lists.get(self) : v; });

  accessor(W, 'outerWidth', function () { return W.innerWidth; });
  accessor(W, 'outerHeight', function () { return W.innerHeight + __CHROME_PX__; });

  var conn = W.NetworkInformation && W.NetworkInformation.prototype;
  ['type', 'ontypechange'].forEach(function (p) {
    var d = conn && Object.getOwnPropertyDescriptor(conn, p);
    if (d && d.configurable) delete conn[p];
  });

  if (!('chrome' in W)) Object.defineProperty(W, 'chrome', { value: {}, writable: true, enumerable: true, configurable: true });

  // 脚本里新建的 about:blank / srcdoc 框架不一定经过文档开始注入:第一次被取到时补上同一份
  var self = desktopIdentity, source = readSource.call(self);
  function adopt(child) {
    try { if (!child || child === W || child.navigator.maxTouchPoints === 0) return; } catch (e) { return; }
    try { child.Function('W', 'return (' + source + ')(W);')(child); } catch (e) { try { self(child); } catch (e2) {} }
  }
  var frame = W.HTMLIFrameElement && W.HTMLIFrameElement.prototype;
  accessor(frame, 'contentWindow', function (v) { adopt(v); return v; });
  accessor(frame, 'contentDocument', function (v) { if (v) adopt(v.defaultView); return v; });
})(window);
"""
}

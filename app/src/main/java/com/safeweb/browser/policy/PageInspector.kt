package com.safeweb.browser.policy

import org.json.JSONObject

/**
 * Reads a page the way it renders, not the way it was written.
 *
 * Two things only exist after the page has run: the text it actually shows, and where the
 * code that produced that text came from. The HTTP gate sees the second half (which hosts
 * were asked for) and this sees the first (how much text the page wrote for itself).
 *
 * The rules built on this are shape tests, because painted text cannot be read at all:
 *
 *  - CLOAKED SHELL: almost no text of its own, and it pulls scripts or frames from a host
 *    that is not on the allowlist. That is a page whose content was fetched and rendered
 *    by somebody else's code, which is the shape of the windows.net leak.
 *  - PAINTED: almost no text of its own, most of the screen covered by canvas or images,
 *    and the same off-allowlist scripts or frames. The page draws its content instead of
 *    writing it, so there is no text to read and the shape is all that is left.
 *
 * A page the allowlist or the essentials carry is never closed by either rule, whatever it
 * looks like: the tables are the decision, and shape is only for pages that got in another
 * way (a password, the wait).
 *
 * The unlisted-scripts condition is what keeps galleries, comic readers and maps alive:
 * those are picture-heavy with little text, but their scripts and frames come from their
 * own host or from a CDN the allowlist already carries.
 *
 * The thresholds are guesses that the first real measurements will correct. They are in
 * one place so they can be changed without touching the rules.
 */
/**
 * How long the inspection actually takes, measured on his phone rather than argued about in a
 * design review. The last twenty readings, and a plain label so a number means something:
 * under 60 ms is quick, and only past 300 ms is it worth cutting a rule for.
 */
object InspectionCost {

    private const val KEEP = 20
    private val samples = ArrayDeque<Long>()

    fun record(millis: Long) {
        synchronized(samples) {
            samples.addLast(millis)
            while (samples.size > KEEP) samples.removeFirst()
        }
    }

    fun average(): Long {
        synchronized(samples) {
            if (samples.isEmpty()) return -1L
            return samples.sum() / samples.size
        }
    }

    /** "8 م.ث · سريع", or empty when nothing has been measured yet. */
    fun label(): String {
        val avg = average()
        if (avg < 0) return ""
        // A page with a heavy DOM takes over a hundred milliseconds to read, and that is the
        // page's cost, not a fault: the round trip to the page is most of the number. So the
        // bands sit where a real fault would show, not where a fast page happens to land.
        val verdict = when {
            avg <= 60 -> "سريع"
            avg <= 300 -> "مقبول"
            else -> "بطيء"
        }
        return "$avg م.ث · $verdict"
    }
}

object PageInspector {

    /**
     * The proxy library's own global, when the page defined one.
     *
     * The one narrowing that matters: a page the tables allow is never closed for defining a
     * global, because a real site can ship a library with one of these names and closing it
     * would take a site he uses with no password route back. The allowlist and the essentials
     * are the decision; this rule only reads pages that got in another way.
     */
    /**
     * The globals are decisive on their own, including on a page the tables allow. A
     * single-file proxy served from an allowlisted CDN is exactly that case, and no ordinary
     * page defines `__uv$config`, `__scramjet_controller`, `__get$` or `__bareMux`, so the
     * yield that used to sit here bought nothing and left the whole static-host family open.
     * The parameter is kept so callers do not have to change.
     */
    fun proxyGlobalReason(verdict: Verdict, pageAllowed: Boolean): NavBlockReason? {
        if (verdict.proxyGlobal.isEmpty()) return null
        return NavBlockReason.PROXY
    }

    /** A page that writes less than this is not a page, it is a frame for someone else's. */
    const val SHELL_TEXT_MAX = 200

    /** Above this share of the viewport painted, the page is showing pictures, not words. */
    const val PAINTED_AREA_MIN = 0.60

    /** How many times a page may ask to be looked at again before the answer stands. */
    const val MAX_RECHECKS = 6

    /** The least time between two looks, so a page that changes constantly cannot spin us. */
    const val RECHECK_MIN_INTERVAL_MS = 1500L

    class Verdict(
        val url: String,
        val textLength: Int,
        val scriptHosts: List<String>,
        val frameHosts: List<String>,
        val canvasCount: Int,
        val paintedRatio: Double,
        val formCount: Int,
        /** The rendered text, truncated, for the word scorer. Never used to decide alone. */
        val text: String = "",
        /** Title, metadata and the address' own words: a page names itself in these. */
        val title: String = "",
        val meta: String = "",
        /** What the browser says it rendered: text/html for a page, anything else for a file. */
        val contentType: String = "",
        /** A proxy library's own global, when the page defined one. Survives renames. */
        val proxyGlobal: String = "",
        /** schema.org types the page declares, JSON-LD and microdata, as written. */
        val schemaTypes: List<String> = emptyList(),
        /** Same-page links to a vetted namespace: what a public body links to. */
        val vettedLinks: List<String> = emptyList(),
        /** og:site_name, the name the page gives itself. */
        val siteName: String = "",
        /** Same-host link paths, for the shapes that live in a site's own navigation. */
        val paths: List<String> = emptyList(),
        /**
         * The largest share of the viewport covered by one opaque frame: an iframe or
         * frame whose document has no address the tables can judge (`about:blank`,
         * `about:srcdoc`, a `srcdoc` attribute, `data:` or `blob:`). 0 when there is
         * none. Small ones are ordinary plumbing; a fullscreen one is a page hiding
         * inside another page.
         */
        val opaqueFrameRatio: Double = 0.0,
        /** Hosts of frames nested inside a readable opaque frame (about:blank, srcdoc, blob:). */
        val opaqueNestedHosts: List<String> = emptyList(),
    ) {
        val empty: Boolean get() = textLength == 0 && scriptHosts.isEmpty() &&
            frameHosts.isEmpty() && opaqueFrameRatio == 0.0 && proxyGlobal.isEmpty()

        /** True when what arrived is a web page, which is what a bucket should never be. */
        val html: Boolean get() = contentType.contains("html", ignoreCase = true)
    }

    /**
     * The script that produces a [Verdict]. It reads the rendered text, walks open shadow
     * roots, and lists the hosts behind every script and frame, which is what the Kotlin
     * side compares against the tables. It never decides anything itself.
     */
    fun script(): String = """
(function(){
  try {
    var d = document;
    var text = '';
    if (d.body) { text = d.body.innerText || ''; }
    if (text.length < 40000) {
      var els = d.querySelectorAll('*');
      var limit = els.length < 3000 ? els.length : 3000;
      for (var i = 0; i < limit; i++) {
        var sr = els[i].shadowRoot;
        if (sr) { try { text += ' ' + (sr.textContent || ''); } catch (e) {} }
        if (text.length > 40000) { break; }
      }
    }
    function hostsOf(selector) {
      var out = [];
      var list = d.querySelectorAll(selector);
      for (var i = 0; i < list.length && i < 200; i++) {
        var src = list[i].src || list[i].getAttribute('src') || '';
        if (!src) { continue; }
        try { out.push(new URL(src, d.baseURI).hostname.toLowerCase()); } catch (e) {}
      }
      return out;
    }
    var canvasCount = 0, canvasArea = 0;
    var cs = d.querySelectorAll('canvas');
    for (var i = 0; i < cs.length && i < 100; i++) {
      canvasCount++;
      try { canvasArea += (cs[i].clientWidth || 0) * (cs[i].clientHeight || 0); } catch (e) {}
    }
    var imgArea = 0;
    var ims = d.querySelectorAll('img, video, picture');
    for (var i = 0; i < ims.length && i < 300; i++) {
      try { imgArea += (ims[i].clientWidth || 0) * (ims[i].clientHeight || 0); } catch (e) {}
    }
    var viewport = (window.innerWidth || 0) * (window.innerHeight || 0);
    if (viewport <= 0) { viewport = 1; }
    var painted = (canvasArea + imgArea) / viewport;
    if (painted > 1) { painted = 1; }
    var forms = 0;
    var fms = d.querySelectorAll('form');
    for (var i = 0; i < fms.length && i < 50; i++) {
      if (fms[i].querySelector('input[type=text],input[type=search],input[type=url],textarea')) { forms++; }
    }
    // Opaque frames: a document with no address of its own. about:blank and srcdoc
    // inherit this page's origin, so the opener can write a whole proxied page into
    // one and the address bar, the tables and the text reader all keep seeing the
    // outer page. data: and blob: frames are the same shape with the document
    // carried in the address or minted in memory. Only the size and what is nested
    // inside are reported; small opaque frames are editors, payment widgets and ad
    // slots doing ordinary work, and the Kotlin side decides what is a cloak.
    var opaqueRatio = 0;
    var opaqueNested = [];
    try {
      var frs = d.querySelectorAll('iframe,frame');
      for (var i = 0; i < frs.length && i < 100; i++) {
        var fr = frs[i];
        var rawSrc = (fr.getAttribute('src') || fr.src || '').trim().toLowerCase();
        var opaque = fr.hasAttribute('srcdoc') || rawSrc === '' ||
          rawSrc.indexOf('about:') === 0 || rawSrc.indexOf('data:') === 0 ||
          rawSrc.indexOf('blob:') === 0;
        if (!opaque) { continue; }
        var area = (fr.clientWidth || 0) * (fr.clientHeight || 0);
        var ratio = area / viewport;
        if (ratio > opaqueRatio) { opaqueRatio = ratio; }
        // about:blank, srcdoc and blob: documents are same-origin, so what was
        // written into them can be read. A data: document cannot, which is why its
        // size has to speak for it.
        try {
          var inner = fr.contentDocument;
          if (inner) {
            var nested = inner.querySelectorAll('iframe[src],frame[src],object[data],embed[src]');
            for (var j = 0; j < nested.length && j < 20; j++) {
              var nsrc = nested[j].src || nested[j].data || nested[j].getAttribute('src') || '';
              try {
                var nh = new URL(nsrc, d.baseURI).hostname.toLowerCase();
                if (nh) { opaqueNested.push(nh); }
              } catch (e) {}
            }
          }
        } catch (e) {}
      }
    } catch (e) {}
    if (opaqueRatio > 1) { opaqueRatio = 1; }
    // SafeWeb: no peer connection. The permission row stops a site asking for the camera,
    // but the connection itself is what leaks an address, and it needs no permission at all.
    try { delete window.RTCPeerConnection; } catch (e) {}
    try { delete window.webkitRTCPeerConnection; } catch (e) {}
    try { window.RTCPeerConnection = undefined; window.webkitRTCPeerConnection = undefined; } catch (e) {}
    try { delete window.RTCDataChannel; } catch (e) {}
    var contentType = d.contentType || '';
    // The rule that survives a rename: the front end can call its files anything it likes,
    // but the library it loads still publishes these globals on window.
    var proxyGlobal = '';
    try {
      if (window.__uv${'$'}config) { proxyGlobal = '__uv${'$'}config'; }
      else if (window.__scramjet_controller) { proxyGlobal = '__scramjet_controller'; }
      else if (window.__scramjet_controller_channel) { proxyGlobal = '__scramjet_controller_channel'; }
      else if (window.__get${'$'}) { proxyGlobal = '__get${'$'}'; }
      else if (window.__set${'$'}) { proxyGlobal = '__set${'$'}'; }
      else if (window.__proc${'$'}Script) { proxyGlobal = '__proc${'$'}Script'; }
      else if (window.__bareMux) { proxyGlobal = '__bareMux'; }
    } catch (e) {}
    // What kind of site says it is. Anyone can write this, which is why a type alone is
    // never enough: the caller requires a second signal beside it.
    var ld = [];
    try {
      var lds = d.querySelectorAll('script[type="application/ld+json"]');
      for (var i = 0; i < lds.length && i < 8; i++) {
        try {
          var j = JSON.parse(lds[i].textContent || '{}');
          var stack = [j];
          var guard = 0;
          while (stack.length && guard++ < 300) {
            var node = stack.pop();
            if (!node || typeof node !== 'object') { continue; }
            if (Object.prototype.toString.call(node) === '[object Array]') {
              for (var k = 0; k < node.length; k++) { stack.push(node[k]); }
              continue;
            }
            var t = node['@type'];
            if (typeof t === 'string') { ld.push(t); }
            else if (t && t.length) { for (var k2 = 0; k2 < t.length; k2++) { ld.push(String(t[k2])); } }
            if (node['@graph']) { stack.push(node['@graph']); }
          }
        } catch (e) {}
      }
    } catch (e) {}
    var md = [];
    try {
      var its = d.querySelectorAll('[itemtype]');
      for (var i = 0; i < its.length && i < 60; i++) {
        md.push(its[i].getAttribute('itemtype') || '');
      }
    } catch (e) {}
    var vl = [];
    var pp = [];
    try {
      var own = location.hostname.toLowerCase();
      var as = d.querySelectorAll('a[href]');
      for (var i = 0; i < as.length && i < 400; i++) {
        try {
          var uu = new URL(as[i].href, d.baseURI);
          var hh = uu.hostname.toLowerCase();
          if (/(^|\.)(gov|edu)$/.test(hh) || /\.(gov|edu|ac|sci|mil)\.eg$/.test(hh)) { vl.push(hh); }
          if (pp.length < 60 && (hh === own || hh.endsWith('.' + own))) { pp.push(uu.pathname.toLowerCase()); }
        } catch (e) {}
      }
    } catch (e) {}
    var siteName = '';
    try {
      var snm = d.querySelector('meta[property="og:site_name"]');
      if (snm) { siteName = snm.content || ''; }
    } catch (e) {}
    var title = d.title || '';
    var meta = '';
    var ms = d.querySelectorAll('meta[name=description],meta[name=keywords],meta[property="og:title"],meta[property="og:description"],meta[name="twitter:description"]');
    for (var m = 0; m < ms.length && m < 12; m++) { meta += ' ' + (ms[m].content || ''); }
    return JSON.stringify({
      u: location.href,
      t: text.length,
      tx: text.length > 40000 ? text.substring(0, 40000) : text,
      ct: contentType,
      px: proxyGlobal,
      ld: ld.slice(0, 40),
      md: md,
      vl: vl.slice(0, 40),
      sn: siteName.substring(0, 200),
      pp: pp,
      ti: title.substring(0, 500),
      me: meta.substring(0, 2000),
      s: hostsOf('script[src]'),
      f: hostsOf('iframe[src],frame[src]'),
      c: canvasCount,
      p: painted,
      forms: forms,
      of: opaqueRatio,
      on: opaqueNested.slice(0, 20)
    });
  } catch (e) { return JSON.stringify({ err: String(e) }); }
})()
""".trim()

    /** Parses the script's answer. A broken or missing answer is an empty verdict. */
    fun parse(url: String, raw: String?): Verdict {
        if (raw == null || raw == "null") return emptyVerdict(url)
        return try {
            val value = org.json.JSONTokener(raw).nextValue()
            val text = when (value) {
                is String -> value
                else -> return emptyVerdict(url)
            }
            val json = JSONObject(text)
            Verdict(
                url = json.optString("u", url),
                textLength = json.optInt("t", 0),
                scriptHosts = strings(json, "s"),
                frameHosts = strings(json, "f"),
                canvasCount = json.optInt("c", 0),
                paintedRatio = json.optDouble("p", 0.0),
                formCount = json.optInt("forms", 0),
                text = json.optString("tx", ""),
                title = json.optString("ti", ""),
                meta = json.optString("me", ""),
                contentType = json.optString("ct", ""),
                proxyGlobal = json.optString("px", ""),
                schemaTypes = strings(json, "ld") + strings(json, "md"),
                vettedLinks = strings(json, "vl"),
                siteName = json.optString("sn", ""),
                paths = strings(json, "pp"),
                opaqueFrameRatio = json.optDouble("of", 0.0),
                opaqueNestedHosts = strings(json, "on"),
            )
        } catch (e: Exception) {
            emptyVerdict(url)
        }
    }

    private fun strings(json: JSONObject, name: String): List<String> {
        val array = json.optJSONArray(name) ?: return emptyList()
        val out = ArrayList<String>(array.length())
        for (i in 0 until array.length()) {
            val host = array.optString(i, "").lowercase().trimEnd('.')
            if (host.isNotEmpty()) out.add(host)
        }
        return out
    }

    private fun emptyVerdict(url: String) =
        Verdict(url, 0, emptyList(), emptyList(), 0, 0.0, 0)

    /**
     * The rule. Returns the reason to close the page, or null when the page is a page.
     *
     * [allowed] answers "is this host on the allowlist or the essentials", and
     * [sameSite] answers "is this the page's own host or under it", because a site's own
     * scripts are never the problem.
     */
    fun shellReason(
        verdict: Verdict,
        pageHost: String?,
        pageAllowed: Boolean,
        allowed: (String) -> Boolean,
    ): NavBlockReason? {
        // A page the tables allow is never closed for its shape. This is the whole narrowing:
        // a bank, a government portal or any other allowed site renders from JavaScript, writes
        // little text at first paint and pulls its scripts from CDNs, which is exactly the
        // shape this rule was built to catch. It closed the National Bank of Egypt's page on
        // his phone, and that is a worse failure than the leak it was meant to stop.
        if (pageAllowed) return null
        if (verdict.textLength >= SHELL_TEXT_MAX) return null
        // A page with a form on it is asking him for something, so it is the destination, not
        // a frame drawn around content fetched somewhere else.
        if (verdict.formCount > 0) return null

        val ownHost = pageHost?.lowercase()?.trimEnd('.')
        fun foreign(host: String): Boolean =
            !(ownHost != null && (host == ownHost || host.endsWith(".$ownHost"))) && !allowed(host)

        val offScripts = verdict.scriptHosts.filter(::foreign)
        val offFrames = verdict.frameHosts.filter(::foreign)
        val foreignHosts = (offScripts + offFrames).distinct().size
        if (foreignHosts == 0) return null

        // Pictures instead of words, with code from somewhere else: one foreign host is enough,
        // because a page that paints its content has no text to read at all.
        if (verdict.paintedRatio >= PAINTED_AREA_MIN && foreignHosts >= 1) return NavBlockReason.SHELL

        // Little text and nothing of its own running: at least two foreign hosts and no script
        // from the page's own host. A single CDN script on an otherwise quiet page is a normal
        // page and is left alone.
        if (foreignHosts >= 2 && verdict.scriptHosts.none { !foreign(it) }) return NavBlockReason.SHELL
        return null
    }

    /** An opaque frame covering this much of the screen is the page, not part of it. */
    const val OPAQUE_FRAME_RATIO_MIN = 0.85

    /** A nested frame inside an opaque one counts from this share of the screen up. */
    const val OPAQUE_NESTED_RATIO_MIN = 0.50

    /**
     * The cloaking frame: `about:blank`, `srcdoc`, `data:` or `blob:` stretched over
     * the whole screen, with the real content written or minted inside it.
     *
     * The narrowing is size, because the schemes themselves are ordinary: editors,
     * payment widgets, PDF viewers and ad slots all build small opaque frames, and
     * closing those would break pages the tables allow. What none of them do is cover
     * the screen with a document that has no address. Two shapes close:
     *
     *  - a fullscreen opaque frame on a page the tables do not allow. The page he is
     *    reading is not the page in the address bar, and nothing in it can be judged:
     *    a `data:` document cannot even be read from outside.
     *  - an opaque frame, at half the screen or more, with a frame nested inside it
     *    pointing at a host nobody vetted. Hiding a frame inside an opaque one is how
     *    it escapes the frame rule, so this one does not yield to the allowlist: a
     *    direct frame to that host would already have been refused.
     *
     * A fullscreen opaque frame on an allowed page is left alone. That is the cost of
     * not breaking the allowed web, and it is the same yield the shell rule makes.
     */
    fun opaqueFrameReason(
        verdict: Verdict,
        pageHost: String?,
        pageAllowed: Boolean,
        allowed: (String) -> Boolean,
    ): NavBlockReason? {
        if (verdict.opaqueFrameRatio < OPAQUE_NESTED_RATIO_MIN) return null
        val ownHost = pageHost?.lowercase()?.trimEnd('.')
        fun foreign(host: String): Boolean =
            !(ownHost != null && (host == ownHost || host.endsWith(".$ownHost"))) && !allowed(host)
        if (verdict.opaqueNestedHosts.any(::foreign)) return NavBlockReason.PROXY
        if (!pageAllowed && verdict.opaqueFrameRatio >= OPAQUE_FRAME_RATIO_MIN) {
            return NavBlockReason.PROXY
        }
        return null
    }

    /**
     * A page that titles itself with another site's name.
     *
     * The shell found on 2026-12-15 titled itself "Study.com" while being served from a school
     * district domain, and the second family cloaked itself as "calculator - Google Search".
     * The test is deliberately exact: the whole title has to be a domain name, that domain has
     * to be one the tables already trust, and it has to be a different site from the one
     * serving the page. A title that merely mentions a brand does not fire, because real pages
     * do that constantly and a false positive here costs him the password prompt on a page he
     * uses.
     *
     * It does not yield to the allowlist, because an allowlisted host serving a proxy is the
     * case it was built for. The cost is that it acts after the page has loaded: it closes the
     * page, it does not stop the first fetch.
     */
    fun brandTitleReason(verdict: Verdict, pageHost: String?, allowed: (String) -> Boolean): String? {
        val host = pageHost?.lowercase()?.trimEnd('.') ?: return null
        val title = verdict.title.trim().trim(' ', '.', ',', '|', '-', '_', ':', ';', '"', '\'').lowercase()
        if (title.isEmpty() || title.length > 120) return null
        if (!DOMAIN_TITLE.matches(title)) return null
        val claimed = registrableDomain(title) ?: return null
        if (claimed == registrableDomain(host)) return null
        return if (allowed(claimed)) claimed else null
    }

    /**
     * The shell's own navigation: /partners.html and /extras.html on the same host, both of
     * them. Structural rather than a word, so editing the page's text does not defeat it.
     */
    fun partnersExtrasReason(verdict: Verdict): String? {
        val paths = verdict.paths.map { it.substringBefore('?').substringBefore('#') }.toSet()
        return if ("/partners.html" in paths && "/extras.html" in paths) "partners-extras" else null
    }

    private val DOMAIN_TITLE = Regex("^[a-z0-9][a-z0-9-]*(\\.[a-z0-9-]+)*\\.[a-z]{2,}$")

    private val SECOND_LEVEL = setOf(
        "co", "com", "net", "org", "gov", "edu", "ac", "or", "ne", "go", "mil", "sch", "ltd",
    )

    /** The registrable domain, close enough for comparing two hostnames. */
    private fun registrableDomain(host: String): String? {
        val labels = host.trimEnd('.').split('.')
        if (labels.size < 2) return null
        if (labels.size >= 3 && labels[labels.size - 2] in SECOND_LEVEL && labels.last().length == 2) {
            return labels.takeLast(3).joinToString(".")
        }
        return labels.takeLast(2).joinToString(".")
    }

    /**
     * Installs the change watcher. A page that injects its content after load is looked at
     * again, up to [MAX_RECHECKS] times and no more often than
     * [RECHECK_MIN_INTERVAL_MS], by calling the bridge. Nothing the page can send travels
     * back: the page asks to be looked at, and the app does the looking.
     */
    fun watchScript(): String = """
(function(){
  try {
    if (window.__safewebWatch) { return 'already'; }
    if (!window.SafeWeb || !window.SafeWeb.recheck) { return 'no-bridge'; }
    window.__safewebWatch = true;
    var timer = null;
    var obs = new MutationObserver(function(){
      if (timer) { clearTimeout(timer); }
      timer = setTimeout(function(){ try { window.SafeWeb.recheck(); } catch (e) {} }, 600);
    });
    obs.observe(document.documentElement || document, { childList: true, subtree: true, characterData: true });
    return 'watching';
  } catch (e) { return 'error'; }
})()
""".trim()

    /**
     * Wraps the three ways a page can reach the network without a request the WebView
     * reports: websockets, workers and service workers. Each one asks the app whether the
     * host is allowed, and refuses when it is not. The check is the same table the HTTP
     * gate uses, so a tunnel and a fetch cannot disagree.
     */
    fun networkGuardScript(): String = """
(function(){
  try {
    if (window.__safewebGuard) { return 'already'; }
    if (!window.SafeWeb || !window.SafeWeb.allowed) { return 'no-bridge'; }
    window.__safewebGuard = true;
    var allowed = window.SafeWeb.allowed;
    function hostOf(u) {
      try { return new URL(String(u), location.href).hostname.toLowerCase(); } catch (e) { return ''; }
    }
    var RealWS = window.WebSocket;
    if (RealWS) {
      var GuardedWS = function(url, protocols) {
        var host = hostOf(url);
        if (host && !allowed(host)) { throw new Error('SafeWeb: websocket host not allowed'); }
        // The tunnel a proxy keeps open is a socket on its own host, which the host check
        // above has already allowed. The path is the part a rename does not change.
        var path = '';
        try { path = new URL(String(url), location.href).pathname || ''; } catch (e) { path = ''; }
        if (path && window.SafeWeb && window.SafeWeb.blockedPath && window.SafeWeb.blockedPath(path)) {
          throw new Error('SafeWeb: proxy tunnel refused');
        }
        return protocols === undefined ? new RealWS(url) : new RealWS(url, protocols);
      };
      GuardedWS.prototype = RealWS.prototype;
      GuardedWS.CONNECTING = 0; GuardedWS.OPEN = 1; GuardedWS.CLOSING = 2; GuardedWS.CLOSED = 3;
      window.WebSocket = GuardedWS;
    }
    // The bare-server transport names its destination in x-bare-* headers, whatever
    // path the endpoint sits on. The HTTP gate reads the same headers, but a WebView
    // does not promise to report every custom header it sends, so the request is
    // refused here as well, before it leaves the page. Only that prefix is read: a
    // fetch with ordinary headers is untouched.
    function bareHeader(names) {
      for (var i = 0; i < names.length; i++) {
        if (String(names[i]).toLowerCase().indexOf('x-bare-') === 0) { return true; }
      }
      return false;
    }
    var RealFetch = window.fetch;
    if (RealFetch) {
      window.fetch = function(input, init) {
        try {
          var names = [];
          var collect = function(h) {
            if (!h) { return; }
            if (typeof Headers !== 'undefined' && h instanceof Headers) {
              h.forEach(function(v, k) { names.push(k); });
            } else if (Object.prototype.toString.call(h) === '[object Array]') {
              for (var i = 0; i < h.length; i++) { if (h[i]) { names.push(h[i][0]); } }
            } else {
              for (var k in h) { if (Object.prototype.hasOwnProperty.call(h, k)) { names.push(k); } }
            }
          };
          if (init) { collect(init.headers); }
          if (input && typeof input === 'object' && input.headers) { collect(input.headers); }
          if (bareHeader(names)) { throw new Error('SafeWeb: bare-server transport refused'); }
        } catch (e) {
          if (e && String(e.message || e).indexOf('SafeWeb:') === 0) { throw e; }
        }
        return RealFetch.apply(this, arguments);
      };
    }
    if (window.XMLHttpRequest && XMLHttpRequest.prototype.setRequestHeader) {
      var realSetHeader = XMLHttpRequest.prototype.setRequestHeader;
      XMLHttpRequest.prototype.setRequestHeader = function(name, value) {
        if (bareHeader([name])) { throw new Error('SafeWeb: bare-server transport refused'); }
        return realSetHeader.apply(this, arguments);
      };
    }
    var RealWorker = window.Worker;
    if (RealWorker) {
      window.Worker = function(url, options) {
        var host = hostOf(url);
        if (host && !allowed(host)) { throw new Error('SafeWeb: worker host not allowed'); }
        return options === undefined ? new RealWorker(url) : new RealWorker(url, options);
      };
      window.Worker.prototype = RealWorker.prototype;
    }
    if (navigator.serviceWorker && navigator.serviceWorker.register) {
      var realRegister = navigator.serviceWorker.register.bind(navigator.serviceWorker);
      try {
        navigator.serviceWorker.register = function(url, options) {
          var host = hostOf(url);
          if (host && !allowed(host)) {
            return Promise.reject(new Error('SafeWeb: service worker host not allowed'));
          }
          return realRegister(url, options);
        };
      } catch (e) {}
    }
    return 'guarded';
  } catch (e) { return 'error'; }
})()
""".trim()
}

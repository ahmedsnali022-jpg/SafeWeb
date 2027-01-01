package com.safeweb.browser.speed

import android.content.Context
import android.net.Uri
import android.webkit.WebView
import com.cookiegames.smartcookie.preference.UserPreferences
import com.safeweb.browser.policy.PolicyGate
import com.safeweb.browser.policy.Speculative
import org.json.JSONObject

/**
 * Warming the next page, fenced by the policy gate.
 *
 * Every candidate — a link under his finger, the top address-bar suggestion, a homepage
 * shortcut — goes through the same door in the same order:
 *
 *  1. incognito never speculates (a warmed origin is a trace, and a prefetched page is a
 *     cache entry the private tab promised not to leave);
 *  2. the host must pass [PolicyGate.isHostAllowed] and the full navigation verdict, so a
 *     blocked, unlisted, suspect or proxy-shaped address is never even DNS-looked-up;
 *  3. [SpeedPolicy.decide] applies the user's switches, the connection and the
 *     action/download/login exclusions.
 *
 * What survives is either a preconnect (handshake only) or, on an unmetered link to the
 * same HTTPS host, a `<link rel="prefetch">` the WebView fetches into its HTTP cache.
 * That fetch still passes `shouldInterceptRequest` and the gate like any other request,
 * so the injection cannot smuggle anything past the policy — and a page that rewrites
 * the element's href afterwards only gets the gate's ordinary answer for the new host.
 *
 * Rate caps live here, not in the page script, because the bridge can be called by any
 * page script that finds it: a hostile page can waste at most a handful of handshakes
 * and prefetches of already-allowed same-host pages per minute.
 */
object Speculation {

    private const val PRECONNECT_COOLDOWN_MS = 60_000L
    private const val PREFETCH_COOLDOWN_MS = 10 * 60_000L
    private const val WINDOW_MS = 60_000L
    private const val MAX_PRECONNECTS_PER_WINDOW = 20
    private const val MAX_PREFETCHES_PER_WINDOW = 6

    private val lock = Any()
    private val lastPreconnectAt = HashMap<String, Long>()
    private val lastPrefetchAt = HashMap<String, Long>()
    private val preconnectTimes = ArrayDeque<Long>()
    private val prefetchTimes = ArrayDeque<Long>()

    /** True when data saver is in force right now, for this connection and these choices. */
    fun dataSaverActive(context: Context, preferences: UserPreferences): Boolean =
        SpeedPolicy.dataSaverActive(
            mode = preferences.dataSaverMode,
            network = NetworkState.kind(context),
            systemRestricted = NetworkState.systemRestricted(context),
            legacySaveDataHeader = preferences.saveDataEnabled,
        )

    /**
     * Consider warming [url]. Returns the decision that was acted on, so callers and
     * tests never have to guess whether anything happened.
     */
    fun consider(
        view: WebView,
        context: Context,
        preferences: UserPreferences,
        gate: PolicyGate,
        incognito: Boolean,
        url: String?,
        currentUrl: String?,
        hints: LinkHints = LinkHints(),
        allowPrefetch: Boolean = true,
    ): SpeculationDecision {
        if (incognito || url.isNullOrBlank()) return SpeculationDecision.NONE
        val host = runCatching { Uri.parse(url).host }.getOrNull()
            ?.lowercase()?.trimEnd('.') ?: return SpeculationDecision.NONE
        // The gate first, always. isHostAllowed is the strict table answer (no
        // provisional, no countdown, no pass except a suspect host he already opened);
        // the navigation verdict then catches proxy shapes on an allowed host. The
        // short-circuit matters: the verdict is only asked about hosts already allowed,
        // so it can never start a provisional load for a hovered unlisted link.
        val policyAllowed = gate.isHostAllowed(host) && gate.navigationVerdict(url) == null
        val network = NetworkState.kind(context)
        val decision = SpeedPolicy.decide(
            url = url,
            currentUrl = currentUrl,
            hints = hints,
            network = network,
            dataSaverActive = SpeedPolicy.dataSaverActive(
                mode = preferences.dataSaverMode,
                network = network,
                systemRestricted = NetworkState.systemRestricted(context),
                legacySaveDataHeader = preferences.saveDataEnabled,
            ),
            preconnectEnabled = preferences.preconnectEnabled,
            // Typing and shortcuts are weaker intent than a finger on a link: those
            // callers pass allowPrefetch = false and get a handshake at most.
            prefetchEnabled = preferences.prefetchEnabled && allowPrefetch,
            policyAllowed = policyAllowed,
        )
        val now = System.currentTimeMillis()
        return when (decision) {
            SpeculationDecision.NONE -> decision
            SpeculationDecision.PRECONNECT -> {
                val origin = originOf(url) ?: return SpeculationDecision.NONE
                if (!claim(lastPreconnectAt, preconnectTimes, origin, now,
                        PRECONNECT_COOLDOWN_MS, MAX_PRECONNECTS_PER_WINDOW)
                ) {
                    return SpeculationDecision.NONE
                }
                if (!Speculative.preconnectAllowed(view, origin)) {
                    // No Profile.preconnect on this WebView: the link element asks the
                    // same of the page's own network stack.
                    injectLink(view, "preconnect", origin)
                }
                decision
            }
            SpeculationDecision.PREFETCH -> {
                if (!claim(lastPrefetchAt, prefetchTimes, url, now,
                        PREFETCH_COOLDOWN_MS, MAX_PREFETCHES_PER_WINDOW)
                ) {
                    return SpeculationDecision.NONE
                }
                injectLink(view, "prefetch", url)
                decision
            }
        }
    }

    private fun claim(
        lastAt: HashMap<String, Long>,
        window: ArrayDeque<Long>,
        key: String,
        now: Long,
        cooldownMs: Long,
        maxPerWindow: Int,
    ): Boolean = synchronized(lock) {
        val last = lastAt[key]
        if (last != null && now - last < cooldownMs) return false
        while (window.isNotEmpty() && now - window.first() >= WINDOW_MS) {
            window.removeFirst()
        }
        if (window.size >= maxPerWindow) return false
        window.addLast(now)
        lastAt[key] = now
        if (lastAt.size > 512) {
            lastAt.entries.removeAll { now - it.value >= cooldownMs }
        }
        true
    }

    private fun originOf(url: String): String? {
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        val host = uri.host ?: return null
        val port = if (uri.port > 0) ":${uri.port}" else ""
        return "$scheme://$host$port/"
    }

    private fun injectLink(view: WebView, rel: String, href: String) {
        val asDocument = if (rel == "prefetch") "l.as='document';" else ""
        val script = "(function(){try{" +
            "var l=document.createElement('link');" +
            "l.rel=${JSONObject.quote(rel)};" +
            asDocument +
            "l.href=${JSONObject.quote(href)};" +
            "l.setAttribute('data-safeweb-speculation','1');" +
            "(document.head||document.documentElement).appendChild(l);" +
            "}catch(e){}})();"
        view.post { runCatching { view.evaluateJavascript(script, null) } }
    }

    /**
     * Hover / touch intent: the moment a finger lands on a link, or a pointer rests on
     * it, the address is offered to the app. The page decides nothing — it only reports
     * the href, its rel and whether it is a download; the gate and [SpeedPolicy] decide.
     */
    fun hoverScript(): String = """
        (function(){
          if (window.__safewebSpeculate) return;
          window.__safewebSpeculate = true;
          var seen = {};
          function offer(e){
            try {
              var t = e.target;
              var a = t && t.closest ? t.closest('a[href]') : null;
              if (!a || !a.href) return;
              var now = Date.now();
              if (seen[a.href] && now - seen[a.href] < 5000) return;
              seen[a.href] = now;
              if (window.SafeWeb && SafeWeb.speculate) {
                SafeWeb.speculate(a.href, a.getAttribute('rel') || '',
                  a.hasAttribute('download'), a.getAttribute('target') || '');
              }
            } catch (err) {}
          }
          document.addEventListener('touchstart', offer, {passive:true, capture:true});
          document.addEventListener('pointerover', offer, {passive:true, capture:true});
          document.addEventListener('mouseover', offer, {passive:true, capture:true});
        })();
    """.trimIndent()

    /**
     * Media discipline. With data saver on: images are deferred behind a tap (the
     * smallest srcset candidate is what loads then), video/audio never preload or
     * autoplay, and posters — pictures by another name — are held back too. The native
     * side also sets blockNetworkImage, so an image the observer is late for still
     * costs no data; the tap asks the app to lift that for the one picture chosen.
     *
     * With data saver off this only marks below-the-fold images lazy, which is the
     * caching-adjacent half: the browser fetches them when they are near, not before.
     */
    fun mediaScript(dataSaver: Boolean, tapLabel: String): String {
        val label = JSONObject.quote(tapLabel)
        return if (dataSaver) """
        (function(){
          if (window.__safewebDataSaver) return;
          window.__safewebDataSaver = true;
          var label = $label;
          function smallest(img){
            var set = img.getAttribute('data-safeweb-srcset');
            if (!set) return null;
            var best = null, bestW = Infinity;
            set.split(',').forEach(function(part){
              var bits = part.trim().split(/\s+/);
              if (!bits[0]) return;
              var w = bits[1] && /w${'$'}/.test(bits[1]) ? parseInt(bits[1], 10) : 0;
              if (w > 0 && w < bestW) { bestW = w; best = bits[0]; }
              else if (!best) { best = bits[0]; }
            });
            return best;
          }
          function defer(img){
            if (!img || img.__safewebDeferred) return;
            var src = img.getAttribute('src');
            var set = img.getAttribute('srcset');
            if ((!src && !set) || (src && src.indexOf('data:') === 0)) return;
            img.__safewebDeferred = true;
            if (src) img.setAttribute('data-safeweb-src', src);
            if (set) img.setAttribute('data-safeweb-srcset', set);
            img.removeAttribute('src');
            img.removeAttribute('srcset');
            img.setAttribute('loading', 'lazy');
            img.title = label;
            img.style.background = 'rgba(128,128,128,0.18)';
            if (!img.style.minHeight) img.style.minHeight = '48px';
          }
          function tame(media){
            try {
              media.removeAttribute('autoplay');
              media.setAttribute('preload', 'none');
              if (media.poster) {
                media.setAttribute('data-safeweb-poster', media.poster);
                media.removeAttribute('poster');
              }
              if (!media.paused) media.pause();
            } catch (err) {}
          }
          function scan(root){
            if (!root || !root.querySelectorAll) return;
            root.querySelectorAll('img').forEach(defer);
            root.querySelectorAll('video, audio').forEach(tame);
          }
          document.addEventListener('click', function(e){
            var img = e.target && e.target.closest ? e.target.closest('img') : null;
            if (!img || !img.__safewebDeferred) return;
            e.preventDefault();
            e.stopPropagation();
            try { if (window.SafeWeb && SafeWeb.allowImages) SafeWeb.allowImages(); } catch (err) {}
            var src = smallest(img) || img.getAttribute('data-safeweb-src');
            img.__safewebDeferred = false;
            img.style.minHeight = '';
            if (src) img.setAttribute('src', src);
          }, true);
          scan(document);
          new MutationObserver(function(mutations){
            mutations.forEach(function(m){
              m.addedNodes.forEach(function(node){
                if (node.nodeType !== 1) return;
                if (node.tagName === 'IMG') defer(node);
                else if (node.tagName === 'VIDEO' || node.tagName === 'AUDIO') tame(node);
                else scan(node);
              });
            });
          }).observe(document.documentElement, {childList:true, subtree:true});
        })();
        """.trimIndent() else """
        (function(){
          if (window.__safewebLazy) return;
          window.__safewebLazy = true;
          function mark(root){
            if (!root || !root.querySelectorAll) return;
            root.querySelectorAll('img').forEach(function(img){
              try {
                if (img.hasAttribute('loading')) return;
                var r = img.getBoundingClientRect();
                if (r.top > window.innerHeight * 1.5) {
                  img.setAttribute('loading', 'lazy');
                  img.setAttribute('decoding', 'async');
                }
              } catch (err) {}
            });
          }
          mark(document);
          new MutationObserver(function(mutations){
            mutations.forEach(function(m){
              m.addedNodes.forEach(function(node){
                if (node.nodeType === 1) mark(node.parentNode || document);
              });
            });
          }).observe(document.documentElement, {childList:true, subtree:true});
        })();
        """.trimIndent()
    }
}

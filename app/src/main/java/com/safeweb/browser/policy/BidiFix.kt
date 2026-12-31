package com.safeweb.browser.policy

import android.webkit.WebView
import java.util.Collections
import java.util.WeakHashMap

/**
 * Arabic/English direction fixing, the way the AI-chat RTL extensions do it: per block, never
 * a whole-page flip.
 *
 * A paragraph, heading, list item, table cell or blockquote whose text is at least ~30%
 * RTL-script (Arabic/Hebrew ranges), or whose first strong character is RTL with real RTL
 * content behind it, gets `dir="rtl"`, `text-align:start` and `unicode-bidi:plaintext` on that
 * block only. A predominantly Latin block inside an RTL page gets `dir="ltr"` the same way.
 * Menus, buttons and layout are not touched, a page that already declares the right direction
 * is left alone, and an explicit `dir` set by the page is respected.
 *
 * Code, pre, inline code and math (KaTeX/MathJax/`math`) are isolated LTR so formulas and code
 * never reverse inside Arabic text; links inside an RTL block are isolated so a URL keeps its
 * own order. The composer follows the first strong character typed, like the extensions.
 *
 * Streaming answers are handled by a debounced MutationObserver (including open shadow roots),
 * batched so a token-by-token reply does not rescan the page per token. Turning the setting
 * off restores every element this script changed.
 *
 * The detection thresholds live in [detect] so they are unit-tested; the injected script
 * mirrors them. This is presentation only: it reads text already rendered and changes
 * direction attributes, so it cannot weaken the policy gate, which decides before load.
 */
object BidiFix {

    enum class Direction { RTL, LTR, NEUTRAL }

    /** Share of strong characters that must be RTL-script for a block to count as RTL. */
    const val RTL_THRESHOLD = 0.30

    private fun isRtlChar(c: Char): Boolean =
        c in '\u0590'..'\u05FF' || // Hebrew
            c in '\u0600'..'\u06FF' || // Arabic
            c in '\u0750'..'\u077F' || // Arabic Supplement
            c in '\u08A0'..'\u08FF' || // Arabic Extended-A
            c in '\uFB50'..'\uFDFF' || // Arabic Presentation Forms-A
            c in '\uFE70'..'\uFEFF' // Arabic Presentation Forms-B

    private fun isLtrChar(c: Char): Boolean =
        c in 'A'..'Z' || c in 'a'..'z' || c in '\u00C0'..'\u024F'

    /** The direction a block of text should be laid out in, from its strong characters. */
    fun detect(text: String): Direction {
        var rtl = 0
        var ltr = 0
        var first: Direction? = null
        for (c in text) {
            when {
                isRtlChar(c) -> {
                    rtl++
                    if (first == null) first = Direction.RTL
                }
                isLtrChar(c) -> {
                    ltr++
                    if (first == null) first = Direction.LTR
                }
            }
        }
        if (rtl == 0 && ltr == 0) return Direction.NEUTRAL
        if (rtl > 0 && rtl.toDouble() / (rtl + ltr) >= RTL_THRESHOLD) return Direction.RTL
        // A sentence that opens in Arabic but quotes a long English term stays RTL.
        if (first == Direction.RTL && rtl >= 2) return Direction.RTL
        return if (ltr > 0) Direction.LTR else Direction.NEUTRAL
    }

    /** Direction for a composer, from the first strong character typed. */
    fun composerDirection(text: String): Direction {
        for (c in text) {
            if (isRtlChar(c)) return Direction.RTL
            if (isLtrChar(c)) return Direction.LTR
        }
        return Direction.NEUTRAL
    }

    /** Every WebView this process has created, weakly, so a toggle reaches open pages. */
    private val open = Collections.newSetFromMap(WeakHashMap<WebView, Boolean>())

    fun remember(view: WebView) {
        open.add(view)
    }

    /** Applies or removes the fix on every open page, without a reload. */
    fun applyToOpenPages(on: Boolean) {
        for (view in open.toList()) {
            runCatching { view.evaluateJavascript(if (on) script() else restoreScript(), null) }
        }
    }

    fun restoreScript(): String =
        "(function(){if(window.__safewebBidiRestore)window.__safewebBidiRestore();})();"

    fun script(): String = SCRIPT

    private val SCRIPT = """
(function(){
  if (window.__safewebBidi) { window.__safewebBidi.scan(document); return; }
  var BLOCKS = 'p,h1,h2,h3,h4,h5,h6,li,td,th,blockquote,figcaption,dt,dd,summary,caption';
  var ISOLATE = 'code,pre,kbd,samp,math,.katex,.katex-display,.MathJax,.MathJax_Display,mjx-container';
  var INPUTS = 'textarea,input[type="text"],input[type="search"],input:not([type]),[contenteditable=""],[contenteditable="true"]';
  var changed = new Set();
  var originals = new WeakMap();
  var observedRoots = new WeakSet();
  var queue = new Set();
  var timer = null;

  var style = document.createElement('style');
  style.id = 'safeweb-bidi-style';
  style.textContent =
    '[data-safeweb-bidi]{unicode-bidi:plaintext}' +
    '[data-safeweb-bidi="rtl"] a,[data-safeweb-bidi="rtl"] code{unicode-bidi:isolate}' +
    'code,pre,kbd,samp,math,.katex,.MathJax,mjx-container{unicode-bidi:isolate}';
  (document.head || document.documentElement).appendChild(style);

  function isRtl(c){var n=c.charCodeAt(0);
    return (n>=0x0590&&n<=0x05FF)||(n>=0x0600&&n<=0x06FF)||(n>=0x0750&&n<=0x077F)||
           (n>=0x08A0&&n<=0x08FF)||(n>=0xFB50&&n<=0xFDFF)||(n>=0xFE70&&n<=0xFEFF);}
  function isLtr(c){var n=c.charCodeAt(0);
    return (n>=65&&n<=90)||(n>=97&&n<=122)||(n>=0x00C0&&n<=0x024F);}
  function detect(text){
    var rtl=0,ltr=0,first=null;
    for (var i=0;i<text.length;i++){var c=text[i];
      if (isRtl(c)){rtl++; if(!first)first='rtl';}
      else if (isLtr(c)){ltr++; if(!first)first='ltr';}}
    if (!rtl && !ltr) return null;
    if (rtl>0 && rtl/(rtl+ltr) >= 0.30) return 'rtl';
    if (first==='rtl' && rtl>=2) return 'rtl';
    return ltr>0 ? 'ltr' : null;
  }
  function firstStrong(text){
    for (var i=0;i<text.length;i++){
      if (isRtl(text[i])) return 'rtl';
      if (isLtr(text[i])) return 'ltr';
    }
    return null;
  }
  function remember(el){
    if (!originals.has(el)) {
      originals.set(el,{dir:el.getAttribute('dir'),
        align:el.style?el.style.textAlign:'', bidi:el.style?el.style.unicodeBidi:''});
      changed.add(el);
    }
  }
  function applyDir(el,dir){
    if (el.getAttribute('data-safeweb-bidi')===dir && el.getAttribute('dir')===dir) return;
    remember(el);
    el.setAttribute('dir',dir);
    el.setAttribute('data-safeweb-bidi',dir);
    if (el.style){
      var align = window.getComputedStyle(el).textAlign;
      if (align!=='center') el.style.textAlign='start';
      el.style.unicodeBidi='plaintext';
    }
  }
  function explicitDir(el){
    var d = el.getAttribute && el.getAttribute('dir');
    return d && d!=='auto' && !el.hasAttribute('data-safeweb-bidi') ? d : null;
  }
  function fixBlock(el){
    if (!el || el.nodeType!==1) return;
    if (el.closest('pre,code,nav,header,footer,button,[role="button"],[role="menu"],[role="menubar"]')) return;
    if (explicitDir(el)) return;
    var text = (el.innerText || el.textContent || '').trim();
    if (text.length < 2) return;
    var want = detect(text);
    if (!want) return;
    var current = window.getComputedStyle(el).direction;
    if (want==='rtl' && current!=='rtl') applyDir(el,'rtl');
    else if (want==='ltr' && current==='rtl') applyDir(el,'ltr');
    else if (want==='rtl' && current==='rtl' && !el.hasAttribute('data-safeweb-bidi')) {
      // Already RTL by the page: only add plaintext so embedded English orders correctly.
      remember(el); el.setAttribute('data-safeweb-bidi','rtl');
      if (el.style) el.style.unicodeBidi='plaintext';
    }
    // A list whose items went RTL should carry its markers on the right.
    if (want==='rtl' && el.tagName==='LI'){
      var list = el.closest('ul,ol');
      if (list && !explicitDir(list) && window.getComputedStyle(list).direction!=='rtl')
        applyDir(list,'rtl');
    }
  }
  function fixIsolate(el){
    if (explicitDir(el)) return;
    remember(el);
    el.setAttribute('dir','ltr');
    if (el.style){ el.style.unicodeBidi='isolate'; el.style.textAlign='left'; }
  }
  function fixInput(el){
    if (el.__safewebBidiInput) return;
    el.__safewebBidiInput = true;
    var update = function(){
      var value = ('value' in el) ? el.value : (el.innerText || el.textContent || '');
      var dir = firstStrong(value || '');
      if (!dir) return;
      remember(el);
      el.setAttribute('dir',dir);
      if (el.style) el.style.textAlign='start';
    };
    el.addEventListener('input',update);
    el.addEventListener('keyup',update);
    update();
  }
  function scan(root){
    if (!root || !root.querySelectorAll) return;
    if (root.nodeType===1){
      if (root.matches && root.matches(BLOCKS)) fixBlock(root);
      if (root.matches && root.matches(ISOLATE)) fixIsolate(root);
      if (root.matches && root.matches(INPUTS)) fixInput(root);
    }
    root.querySelectorAll(BLOCKS).forEach(fixBlock);
    root.querySelectorAll(ISOLATE).forEach(fixIsolate);
    root.querySelectorAll(INPUTS).forEach(fixInput);
    // Open shadow roots (some AI chat UIs render answers inside them).
    root.querySelectorAll('*').forEach(function(el){
      if (el.shadowRoot){ scan(el.shadowRoot); observe(el.shadowRoot); }
    });
  }
  function flush(){
    timer = null;
    var nodes = Array.from(queue); queue.clear();
    nodes.forEach(function(node){
      if (node.nodeType===3){
        var block = node.parentElement && node.parentElement.closest(BLOCKS);
        if (block) fixBlock(block);
      } else if (node.nodeType===1){
        scan(node);
        var parentBlock = node.closest && node.closest(BLOCKS);
        if (parentBlock) fixBlock(parentBlock);
      }
    });
  }
  function schedule(node){
    queue.add(node);
    if (timer) return;
    timer = setTimeout(function(){
      if (window.requestIdleCallback) requestIdleCallback(flush,{timeout:300});
      else flush();
    },150);
  }
  var observer = new MutationObserver(function(mutations){
    mutations.forEach(function(m){
      if (m.type==='characterData') schedule(m.target);
      m.addedNodes.forEach(schedule);
    });
  });
  function observe(root){
    if (!root || observedRoots.has(root)) return;
    observedRoots.add(root);
    observer.observe(root,{childList:true,subtree:true,characterData:true});
  }
  window.__safewebBidi = {scan:scan};
  window.__safewebBidiRestore = function(){
    observer.disconnect();
    if (timer) clearTimeout(timer);
    changed.forEach(function(el){
      var o = originals.get(el);
      if (!o) return;
      if (o.dir===null) el.removeAttribute('dir'); else el.setAttribute('dir',o.dir);
      el.removeAttribute('data-safeweb-bidi');
      if (el.style){ el.style.textAlign=o.align; el.style.unicodeBidi=o.bidi; }
    });
    changed.clear();
    var s = document.getElementById('safeweb-bidi-style');
    if (s) s.remove();
    delete window.__safewebBidi;
    delete window.__safewebBidiRestore;
  };
  scan(document);
  observe(document.documentElement || document);
})();
""".trimIndent()
}

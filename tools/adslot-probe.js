/*
 * Finds a site's own ad containers and proves the rule before it ships.
 *
 * Run it in a page the browser has already loaded (the cloud browser's execute-js takes this
 * file's contents as the script). It returns JSON with the candidate rules and, for each, the
 * verdict from applying it: PASS only when the ad container is gone and the article is still
 * there, the same length, and the page has not collapsed.
 *
 * The rule that hides the article is worse than the ad, which is why nothing here is shipped on
 * the strength of a selector looking right.
 *
 * Usage, per site:
 *   1. load the page, wait for it to settle
 *   2. run this script, keep the JSON
 *   3. copy the PASS rules into assets/policy/cosmetic-hide.txt as "host##selector"
 *   4. run it again on a second article page of the same site before trusting it
 */
(function () {
  var TOKEN = /(^|[^a-z])(ad|ads|adv|advert|adslot|adunit|sponsor|sponsored|promoted|gpt|dfp|banner|promo)([^a-z]|$)/i;

  function mainContent() {
    var best = null, bestLen = 0;
    var candidates = document.querySelectorAll('article, main, [role=main], .article, .post, .story, .content');
    for (var i = 0; i < candidates.length; i++) {
      var len = (candidates[i].innerText || '').length;
      if (len > bestLen) { best = candidates[i]; bestLen = len; }
    }
    if (!best) best = document.body;
    return { el: best, len: (best.innerText || '').length };
  }

  function visible(el) {
    var r = el.getBoundingClientRect();
    return r.width > 0 && r.height > 0 && el.offsetParent !== null;
  }

  // Every element whose class or id carries an ad token, grouped by its nearest ad-named parent.
  var found = [];
  var all = document.querySelectorAll('*');
  for (var i = 0; i < all.length; i++) {
    var el = all[i];
    var cls = (el.className && el.className.toString()) || '';
    var id = el.id || '';
    var tokens = cls.split(/\s+/).concat(id ? [id] : []).filter(function (t) {
      return t && TOKEN.test(t);
    });
    if (!tokens.length) continue;
    found.push({ el: el, tokens: tokens });
  }

  var before = mainContent();
  var beforeHeight = document.body.scrollHeight;
  var results = [];
  var style = document.createElement('style');
  style.id = 'sw-probe';
  (document.head || document.documentElement).appendChild(style);

  // Test one candidate at a time, restoring between tests so each verdict stands alone.
  var seen = {};
  for (var j = 0; j < found.length && results.length < 40; j++) {
    var entry = found[j];
    var token = entry.tokens[0];
    var selector = entry.el.id ? '[id="' + entry.el.id + '"]' : '.' + token;
    if (seen[selector]) continue;
    seen[selector] = true;

    var hiddenBefore = entry.el.getBoundingClientRect().height;
    style.textContent = selector + '{display:none!important}';
    var article = mainContent();
    var height = document.body.scrollHeight;
    style.textContent = '';

    var pass =
      hiddenBefore > 0 &&
      !visible(entry.el) &&
      article.len === before.len &&
      height >= beforeHeight * 0.7;

    results.push({
      selector: selector,
      token: token,
      hiddenPx: Math.round(hiddenBefore),
      articleChars: article.len,
      pageHeightPct: Math.round((height / beforeHeight) * 100),
      verdict: pass ? 'PASS' : 'FAIL'
    });
  }

  return JSON.stringify({
    url: location.href,
    articleChars: before.len,
    pageHeight: beforeHeight,
    pass: results.filter(function (r) { return r.verdict === 'PASS'; }),
    fail: results.filter(function (r) { return r.verdict === 'FAIL'; }).length,
    all: results
  }, null, 1);
})();

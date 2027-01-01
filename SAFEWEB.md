# SafeWeb

A fork of SmartCookieWeb (MPL-2.0) with a strict allowlist, a hard-block class that
cannot be bypassed, enforced SafeSearch, and a block page with no one-tap proceed.

## What is different from upstream

- `app/src/main/java/com/safeweb/browser/policy/` is the whole policy:
  - `SafeDomainTable.kt` the hash-table lookup (FNV-1a 64, unsigned binary search,
    parent-suffix walk so a bare TLD entry grants or blocks everything under it).
  - `DomainPolicy.kt` loads the tables named by `assets/policy/classes.json`, copies them
    out of assets once, memory-maps them, and fails closed if they will not load.
  - `PolicyGate.kt` the single decision point, called from
    `SmartCookieWebClient.shouldInterceptRequest` for every request.
  - `SafeSearch.kt` forces the strict parameter per engine and rewrites links that try to
    turn it off.
  - `ProxyClass.kt` translator, cache/archive, IPFS and URL-box detection.
  - `LockState.kt` countdown and password state, mirrored outside app-private storage so
    "clear storage" cannot reset a wait.
  - `BlockPage.kt` the block page (no proceed button; links go to the `safeweb://` scheme).
  - `AiUnlock.kt` the hook for the AI route out; nothing implements it yet.
- Downloads are checked against the no-exception table too, because DownloadManager does
  not go through `shouldInterceptRequest`.
- A finished download never opens itself. The notification tap and the downloads-list tap
  both run `DownloadSafety` first: extension against the server's claimed MIME type against
  the file's magic bytes (an APK is told from a plain zip by AndroidManifest.xml in the zip
  tail), with double extensions and disguises called out, the source domain shown, and open /
  cancel / delete as the choices. Apps, programs and mismatched files always ask; the Browser
  settings toggle (on by default) may quiet only the script warnings.
- Two upstream bypasses are closed: the proceed button is gone, and the
  `lastBlockedDomain` shortcut that let a second visit to the same host load is removed.

## Tables

`app/src/main/assets/policy/` holds `classes.json`, `MANIFEST.txt` and four `.bin`
tables (N x 8 bytes, FNV-1a 64-bit of the lowercased domain, little-endian, sorted
ascending as unsigned). `classes.json` names which file is which class:

- `noException` blocked on every request, never offered a countdown or password
- `allow` may open as a page
- `essentials` allowed even though not popular
- `sharedHosting` never a page, still loads as a subresource

A rebuilt table with the same file names needs no code change. A table with a different
size is re-copied automatically; a new class is a `classes.json` edit.

## Build

    ./gradlew :app:assembleBetaDebug        # applicationId com.safeweb.browser.beta
    ./gradlew :app:assembleScMainDebug      # applicationId com.safeweb.browser

Debug builds are unsigned and install with `adb install`. GitHub Actions
(`.github/workflows/android.yml`) builds both, attaches them to a GitHub Release and
writes the build log tail to a `ci-status` branch.

## Ads and trackers

Ad blocking is on by default and needs no network. The built-in list is
`app/src/main/assets/hosts.txt`, generated from HaGeZi's Multi PRO mini
(`dnsmasq/pro.mini.txt`, 123,452 domains, GPL-3.0, snapshot 2026-12-11, source
sha256 recorded in the file header). PRO mini is HaGeZi's own pick for browser and
mobile ad blockers: only domains that appear on the Top 1M/10M popularity lists, so
false positives stay rare. The upstream engine (bloom filter plus a SQLite table)
is unchanged apart from a bulk insert and an index on the host column, which a
six-figure list needs. Settings > Ad blocking still allows a local or remote hosts
file and a per-site opt-out.

## Lookalike sites, HTTPS, certificates

An address that imitates a well-known site asks before it opens: a misspelling one or
two edits from a brand, swapped lookalike characters (`paypa1`, `g00gle`, `rnicrosoft`),
letters from two alphabets in one name, a brand in front of or inside a stranger's
domain, a brand on an ending it does not use, credentials hiding in front of an `@`.
Punycode (`xn--`) is shown decoded. The brand list is small and local
(`PhishingGuard.kt`); the warning is in Arabic or English with the reasons listed, and
opening anyway approves that one address once — the "don't warn again" box is per site
and per session, and nothing is stored. The policy gate runs first, so a blocked host
never reaches the warning and proceeding never opens what the gate closed. A shortened
link is resolved first and its destination judged the same way; if the destination
cannot be read, that is asked about instead of followed blind. Server redirect chains
that land on a lookalike are caught when the page starts. Internal pages and local
addresses are never warned about. Settings → Privacy → "Warn about lookalike sites",
on by default.

HTTP navigations are upgraded to HTTPS before they start (local and intranet addresses
excepted, so the router page still works). If the secure version does not answer, or
the site bounces the browser back to HTTP, that is a question with a back button, not a
silent fall back and not a loop; continuing over HTTP is one explicit choice for that
one address. "Never fall back to HTTP" removes even that choice. Mixed content — HTTP
parts inside an HTTPS page — is refused by default and always in incognito; turning it
off only relaxes to the platform compatibility mode, never allow-all.

A certificate error is never bypassed silently. The dialog names the site, the errors
and the certificate's issuer and expiry, with Back and Proceed anyway; remembering the
choice is per site, per session, and only when the box is ticked. Turning the
certificate switch off blocks the site instead of asking.

## Pop-ups

A page cannot open a window on its own: `javaScriptCanOpenWindowsAutomatically=false`,
so `window.open()` without a tap is dropped. A window the user's own tap asked for is
turned into an ordinary tab through the presenter, so the address bar, the tab list,
back and the policy on what may load all work as they do anywhere else. Five windows per
tab is the cap; a page that wants more is not signing anybody in.

## Privacy: cookies, fingerprinting, private tabs

`app/src/main/java/com/safeweb/browser/privacy/` holds the three pieces; all of them
sit behind the policy gate, never in front of it, so none of them can let a blocked
host load.

- Third-party cookies are blocked by default (`PrivacyRules.kt`). WebView has no
  partitioned cookie jar, so the honest choices are block or share one jar; the
  per-site exception list in Privacy settings re-allows them only while the excepted
  site is the top-level page, which is the only granularity
  `CookieManager.setAcceptThirdPartyCookies` has.
- Fingerprinting reduction (`FingerprintGuard.kt`) is on by default: canvas/WebGL/
  audio-analyser readbacks get small deterministic noise seeded per session and per
  site, the WebGL renderer answers generically, and navigator values (cores, memory,
  languages, client hints) are normalized. Timezone, language and screen size stay
  truthful so calendars and AI chats keep working; offline-audio rendering and
  `document.fonts.check` are documented residuals. Installed as a document-start
  script where the WebView supports it, evaluated at page start where it does not.
- Private tabs already ran in their own `:incognito` process with, on API 28+, their
  own WebView data directory, no history recording and no saved tab state.
  `PrivateSession.kt` now wipes cookies, cache, DOM storage, form data, HTTP-auth
  and SSL state when the last private tab closes or the window exits, and again on
  entry in case the previous session was killed before it could wipe. Closed private
  tabs no longer enter recent-tabs, private hosts are not recorded by page timing or
  warmed speculatively, private URLs stay out of the crash breadcrumb, autofill is
  off, and a private download always confirms with a warning that the file, its
  Downloads entry and its notification survive the session. Screenshots work in a
  private tab — no `FLAG_SECURE` — because he needs to be able to photograph a bug;
  the recents thumbnail showing the last private page is the accepted cost. Below API 28 the stores are shared with normal tabs, so isolation there
  is refusal plus the wipe, as documented in `PrivateSession.kt`.

## Desktop mode

Per site, from the page menu: the item reads "Desktop mode" or "Desktop mode is on for
this site", and tapping it switches the tab's user agent to a desktop one, writes the
choice against that site and reloads the page in place. `DesktopMode.kt` holds the
choice; the desktop agent copies the WebView's own Chrome version instead of a frozen
string. The site key folds a leading `www.` and nothing else. A page that has no choice
of its own follows the default at the end of the Browser settings page, which is off
until he turns it on.

## Speed and data saver

`app/src/main/java/com/safeweb/browser/speed/` holds the decisions; the policy gate
still decides first. Nothing speculative touches a host the gate does not allow —
blocked, unlisted and suspect hosts are not even DNS-looked-up, and incognito never
speculates.

- **Preconnect** (off by default; his call, on a metered bundle): a link under his finger, a homepage shortcut, the
  top address-bar suggestion and the last site he was on get their DNS/TLS handshake
  early, through the WebKit profile API where present and a `<link rel="preconnect">`
  where not.
- **Prefetch** (off by default, Wi-Fi only when he turns it on): a same-host HTTPS link he is about to tap
  is fetched into the HTTP cache as `<link rel="prefetch">`, so the request still
  passes `shouldInterceptRequest` and the gate. Never on mobile/metered data, never
  cross-origin, never a download, login, logout, checkout or other action-shaped
  link, and rate-capped natively so a page cannot spend his data by calling the
  bridge in a loop.
- **Caching**: online the server's Cache-Control decides (`LOAD_DEFAULT`), so images
  and fonts with sane headers are reused and `no-store` is not second-guessed;
  offline the cache answers instead of an error page; incognito writes no disk cache.
  Below-the-fold images are marked lazy. The cache size is shown in Settings with a
  tap to clear, and a cache over 512 MB is cleared at startup at most once a week.
  Response headers are not rewritten: fetching subresources natively to re-cache them
  would route around the WebView's own cookie/TLS handling, so that trade was refused.
- **Data saver** (off by default; on, or auto on mobile data / Android Data Saver):
  pictures are deferred behind a tap (the smallest srcset candidate loads then, and
  `blockNetworkImage` covers images the observer is late for), video/audio never
  preload or autoplay and posters are held back, webfont downloads are skipped so
  pages fall back to a system font, and the `Save-Data: on` header is sent. A badge
  in the address bar says it is in force. Speculation stops entirely while it is on.
## Opaque documents and the bare transport

## Frozen background tabs

Three shapes that make no http request the gate can judge, or hide the destination
inside one it can:

- A bare-server request names its destination in `x-bare-*` headers, whatever path
  the endpoint was moved to. `ProxyClass.headerHit` is asked on every request in
  `PolicyGate.intercept` before any allowance, and the in-page network guard refuses
  `fetch`/`XMLHttpRequest` calls carrying those headers, for the custom headers a
  WebView may not report to the gate.
- An opaque frame (`about:blank`, `srcdoc`, `data:`, `blob:`) stretched over the
  screen is a page hiding inside another page. The inspector measures the largest
  one and the hosts nested inside a readable one; `PageInspector.opaqueFrameReason`
  closes a fullscreen one on a page the tables do not allow, and one at half the
  screen or more hiding a frame to a host nobody vetted, on any page. Small opaque
  frames (editors, payment widgets, PDF viewers) are untouched, and so is a
  fullscreen one on an allowed page with nothing foreign nested in it.
- A `data:` or `blob:` document as the page itself was already refused for tapped
  links and typed addresses; `onPageStarted` now refuses it on the routes neither
  of those is asked about (a server redirect, a popup's first load). As a
  subresource both schemes still load. A top-level `about:blank` tab is inspected
  like a page, because an opener can write into it, and an empty one is re-checked
  a few times on a timer inside the usual re-check budget.

## Reader mode

"Reader mode" in the page menu extracts the article from the page already loaded in the
tab — no fetch and no second request, so a blocked page, which never loaded its content,
has nothing to extract, and the app's own pages are refused outright. The extractor is our
own scoring over the DOM (paragraph prose against link density, semantic article/main
ahead, sidebar/related/share chrome counted against), parsed with the jsoup already in the
app. The result is sanitized to reading matter: no scripts, frames, forms or handlers,
links only http/https/mailto, images resolved and lazy. Arabic articles render `dir=rtl`,
from the page's declaration or from the letters themselves. The reader screen is its own
activity with JavaScript off, light/dark/sepia themes and five font sizes (both
remembered); the extracted document is self-contained and reads offline, leaving returns
to the untouched page, and a tapped link goes back through the browser as an ordinary
navigation. An incognito article's cache file is deleted when the reader closes.

## Ad and tracker lists you update yourself

The shipped ad table is the floor and the only thing that blocks with no network at all.
On top of it, `com.safeweb.browser.filter.RemoteFilterLists` can add a fresher table on
demand: Settings > Ad blocking > "Update lists now" downloads HaGeZi Multi PRO and
EasyPrivacy, compiles the whole-host rules into the same hash-table format as the shipped
tables, and stores the result in app-private storage next to the previous copy. Nothing
fetches on its own — there is no daily job and no background download — because the phone
is on a metered bundle and a 16 MB pull nobody asked for is not his to pay for. The update
is a button, and it says what it is about to download.

Only whole-host network rules are read (`||host^`, hosts-file and plain-domain forms);
cosmetic, path, option-carrying and regex rules are left out rather than widened, so a
rule written for one page cannot become a block on a whole host. Exceptions in a list
subtract their host.

The downloaded table is asked after the policy gate, for subresources only, under the
same global switch (on by default) and the same per-site opt-out as the shipped table,
and a host on the allowlist or the essentials is never refused by it. Navigating to a
listed host as a destination remains the gate's decision.

A download replaces the list in use only after it parses, clears a per-source host floor,
does not shrink to less than half of the list in use, and compiles into a table that
loads. Anything else — offline, truncated, oversized, a redirect off the two known source
hosts, a source host the hard block refuses — keeps the list already on the phone working,
and the previous table is kept for rollback. Fetches are https only and every redirect hop
is re-checked against the policy, so a list update cannot become a way around the gate.
Settings > Ad blocking shows the host count and the last update, and a switch drops the
downloaded table and goes back to the shipped one.

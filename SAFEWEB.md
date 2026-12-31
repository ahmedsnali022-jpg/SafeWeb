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

## Pop-ups

A page cannot open a window on its own: `javaScriptCanOpenWindowsAutomatically=false`,
so `window.open()` without a tap is dropped. A window the user's own tap asked for is
turned into an ordinary tab through the presenter, so the address bar, the tab list,
back and the policy on what may load all work as they do anywhere else. Five windows per
tab is the cap; a page that wants more is not signing anybody in.

## Desktop mode

Per site, from the page menu: the item reads "Desktop mode" or "Desktop mode is on for
this site", and tapping it switches the tab's user agent to a desktop one, writes the
choice against that site and reloads the page in place. `DesktopMode.kt` holds the
choice; the desktop agent copies the WebView's own Chrome version instead of a frozen
string. The site key folds a leading `www.` and nothing else. A page that has no choice
of its own follows the default at the end of the Browser settings page, which is off
until he turns it on.

## Frozen background tabs

A background tab left untouched for 20 minutes (5/10/20/30/60 in Settings > Browser,
where the whole thing can also be turned off) gives its WebView back: the renderer and the
page's memory are discarded, and what is kept is a snapshot — the state bundle with the
back/forward history, the URL, title and favicon, the scroll position and the form values.
The tab list reads the same, and coming back rebuilds the WebView and restores the page
where it was left. Memory pressure from the system freezes quiet tabs at once instead of
waiting out the timeout, longest-untouched first. A tab is never frozen while it is on
screen, still loading, playing media, holding form input that was typed and not sent, or
downloading from its site; the page itself is probed for the media and form cases, and no
answer from the page means the tab stays alive. A thaw goes through the same navigation
refusal as any load, so a site blocked while its tab sat frozen stays blocked.
`TabFreeze.kt` holds the decision as pure logic; `SmartCookieView` holds the snapshot.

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

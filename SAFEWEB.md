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

## Opaque documents and the bare transport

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

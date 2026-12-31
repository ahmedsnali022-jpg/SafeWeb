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

## Desktop mode

Per site, from the page menu: the item reads "Desktop mode" or "Desktop mode is on for
this site", and tapping it switches the tab's user agent to a desktop one, writes the
choice against that site and reloads the page in place. `DesktopMode.kt` holds the
choice; the desktop agent copies the WebView's own Chrome version instead of a frozen
string. The site key folds a leading `www.` and nothing else. A page that has no choice
of its own follows the default at the end of the Browser settings page, which is off
until he turns it on.

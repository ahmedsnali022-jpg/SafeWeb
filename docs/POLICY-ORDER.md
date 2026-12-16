# The policy order, in one place

## The five rules, and the order they are applied in

These come from him in his own words and they outrank any convenience below. The rest of this
document is how they are implemented; if a change cannot be squared with one of these, the
change is wrong.

1. **Nothing opens without the password unless its parsed host is already trusted, and the URL
   has passed the proxy checks first.** The vetted namespaces and the essentials are the only
   automatic routes, the proxy checks run before either of them, and the host is parsed from
   the URL rather than taken from the page.
2. **Nothing the page says about itself can open it.** The schema type, the title, a link to a
   vetted domain and any other self-declared kind are hints for the UI only. `SiteKindRule`
   reads them to label a page, never to open one: automatic opening depends on
   `SiteKindRule.hostIsVetted` alone.
3. **A trusted host does not make a trusted URL.** A URL that carries another URL in a
   parameter, a scheme inside a path segment, a known redirect shape, a translate shape, or a
   known proxy path is a proxy whatever the host is, including our own and including Google's.
   The proxy checks are therefore never relaxed for an allowed host: the carrier allowance that
   used to skip the URL-box test for an allowed host was removed on 2026-12-12, because it let
   an allowed domain fetch anything through `?u=`, `?url=`, `?_proxurl=` or `?quest=`.
4. **Only a verified password writes the allow list.** `LockState.allowHost` takes a
   `PasswordProof` and refuses to write without one. Dismissing a card writes nothing. Opening
   something for the session (`revealForThisSession`) writes nothing and does not survive a
   restart. No rule, no page and no inspector verdict may write an allow.
5. **The same refusal always produces the same surface.** One refusal, one surface, and it is
   the options page. Two surfaces for one decision is how a card came to be shown over a site
   that opened anyway on 2026-12-12. The card is gone: `BlockPage.noticeJs` was deleted, every
   refusal now navigates to `BlockPage.html`, and the `safeweb://details` route that loaded the
   refused URL when he tapped "Why" on the card was deleted with it. Nothing in the app loads a
   URL because a page the app drew asked it to.

### The order the code runs it in

`BrowserPolicy.decide` and `navigationDecision` answer in this order, and
`NavigationOrderTest` fails if a step moves below a step it must beat:

1. the hard block, on every request, navigation or subresource, with no override;
2. the generated-label rule and the bait-word rule, asked only about a host that nothing
   else knows, so a listed service that hands out subdomains under its own domain is never
   touched;
3. shared hosting, asked about the navigation only: a page host is never a page, whatever
   the allowlist or the essentials say about the domain above it, and a script, font or
   image from the same host still loads;
4. the curated adult tiers, the suspect table and then the name rule;
5. the allowlists, in the order essentials, the Arabic child-safe list, the allowlist;
6. the known table, the popularity layer, which decides only the default;
7. his own stored allow;
8. default deny, which is the password surface rather than an automatic open.

Steps 1 to 3 are mechanism. They outrank every list, including his own allow: a stored
allow opens a site on no list and does not open a host that a mechanism rule has closed.

### Redirectors are not proxies, and the difference is the address

A host that sends the browser to a new address is a redirector, and a redirector is not a
proxy: the destination becomes a navigation of its own, so the gate checks it there and he
cannot land on a blocked page through one. The bing and youtube result redirectors are
deliberately not treated as proxies for exactly this reason.

A host that fetches the destination itself and renders it is a proxy, because the destination
never gets an address of its own for the gate to check. The translate, cache and archive shapes
are that second kind, and they are caught by host and path: `.translate.goog`, the translator
hosts, `translate.google.com` carrying an address in `u=`, the cache hosts, and a Wayback
playback path.

This is why no list of redirect endpoints is shipped. Closing them would close working sites
and buy nothing, and the class that has to be closed is already closed.

### What is closed on purpose, and what is a known category

**The platform a proxy is built on is closed, as a page.** `ProxyPlatformRule` refuses a
navigation to a host that serves proxies as files, and to the free-subdomain and dynamic-DNS
providers the lists rotate through. It is asked on the navigation only: a script, font or image
that a real site loads from one of those hosts still loads, because an asset is not the
platform being opened and closing it would break the page he is reading for no gain. A proxy
served from such a host is already unreachable, because its document cannot be opened.

**YouTube front ends are a known category, not a hole.** Invidious instances, yewtu.be and the
rest fetch YouTube's own content rather than an arbitrary page, so none of the proxy shapes
here describes them. Closing them would be a different policy with a different cost, and it is
not this one.

**Four frameworks have no shape of their own, and no rule was invented for them.** Ramjet has
nothing verified in the research, Alloy is recall only, and Nebula and Selenite are Ultraviolet
descendants whose own prefixes nobody verified. For those four, the platform rule and the
globals rule are the answer, not a name.

### The acceptance test for every automatic route

Before any route that opens a page without a password is added, ask whether allowing that
domain could be a proxy door. If it could, the route is wrong, however trusted the name is.
Google Translate is the standing example: `translate.goog` is a real Google service that
renders an arbitrary page, so "the host is vetted" was never the whole rule.

| Rule | Enforced in | State |
| --- | --- | --- |
| 1 | `PolicyGate.navigationVerdict`, `SmartCookieWebClient` vetted auto-open | enforced |
| 2 | `SiteKindRule.hostIsVetted`, `SiteKindRule.publicService` | enforced |
| 3 | `ProxySignatureRule`, `ProxyClass.classify` | enforced for named parameters, scheme-in-path, translate and known proxy paths |
| 4 | `LockState.allowHost(proof)`, `revealForThisSession` | enforced |
| 5 | `SmartCookieWebClient.showPolicyPage` is the only surface | enforced 2026-12-12: the card and the `safeweb://details` load are gone |


This is the decision chain as it runs, in the order it runs, written down so the next change
does not have to be reconstructed from the code. `SafeDomainTable.navigationDecision` is the
function that implements it; `PolicyGate.navigationVerdict` is what calls it for a top-level
navigation.

## Top-level navigation

Asked in this order. The first line that answers decides the page.

1. **The user's own block list** (`UserBlockList`). His word outranks everything below.
2. **The hard-block table** (`hard-block-h64.bin`). Adult, gambling, scam and known-bad hosts.
   No password, no wait, no exception, and no popularity entry can reopen one.
3. **Adult suspect** (`adult-suspect-h64.bin`). Flagged by exactly one adult source.
4. **The adult name rule** (`adult-name-terms.txt`). The host name itself says what it is.
5. **The random-subdomain rule** (`RandomSubdomainRule`). A generated leftmost label on a
   domain no other table carries: the shape of a rotating proxy front. Permanent.
6. **The proxy class** (`ProxyClass`). Known proxy hosts and the paths every proxy library
   asks for (`/uv/uv.config.js`, `/bare/v3/`, and the rest), on the page and on its files.
   Permanent.
7. **Blocked words** (`KeywordFilter`). The page text contained a blocked word.
8. **The bait-word rule** (`BaitWordRule`). A bait word (education, help, games, unblocked,
   exams, portal and the rest of the vocabulary) as the leftmost label of a domain that has
   nothing to do with it. Permanent, with the proxy classes, and the reason it is not one of
   the soft rules is the reason the hard classes exist: he holds the password himself, so a
   password route is only a speed bump at the exact moment he is least able to refuse it. A
   legitimate site that trips this goes on the allowlist in the next build. That trade was
   made deliberately. The allowlist, the essentials and the vetted namespaces are asked first,
   so classroom.google.com, help.github.com, learn.microsoft.com and education.gov.eg are
   never touched.
9. **The proxy signature shapes** (`ProxySignatureRule`). A scheme inside a path segment, a
   stock asset path (`/uv/uv.config.js`, `/scramjet/scramjet.js`, `/~/sj/`), a control or
   transport endpoint at the root (`/newsession`, `/bare/v3/`, `/wisp/`), and a named
   parameter or bare query holding an absolute URL. The five shapes the research flagged as
   dangerous are shipped only in their gated form: `?q=` and `?url=` need a value that
   decodes to an absolute http(s) URL, `/main/` and `/gateway` are matched only through the
   scheme-in-path rule, and a bare `/session` is not matched at all. Nothing marked as recall
   in the research is shipped.
   The transport endpoints are the rule expected to live longest, and that is the reason it
   sits this high: a proxy that writes its own transport leaves the TompHTTP and Wisp
   ecosystem entirely, and then no off-the-shelf front end works with its backend, so when
   something gets through this is the rule to defend first.
10. **The object-storage class** (`ObjectStorageRule`). Decided after load, on the response
   content type: a bucket that serves a web page is closed for good, an object download or an
   asset on the same bucket is not touched. Main frame only.
11. **Shared hosting** (`shared-hosting-h64.bin`). A host where anyone can publish, so the
   address alone proves nothing.
12. **The allowlist** (`safe-domains-h64.bin`) and **the essentials** (`essentials-h64.bin`):
   open. The essentials also carry the government and university namespaces in
   `vetted-namespaces.txt`.
13. **The known-sites table** (`known-h64.bin`, built by `tools/build-known.py`): open. This is
    the popularity layer and it decides only the default. It sits below every class above and
    can never reopen one.
14. **Everything else**: blocked at the password page. Opening it with the password writes it
    to the allowlist, so it stays open.

## What a stored allow does, and does not, open

A host on the allowlist, a host he opened with the password, and a host the kind-of-site
detector allowed are the same thing to the policy: a stored allow. It is asked after every
class that must not yield to it, and never before:

- the hard-block table, the adult suspect list and the adult name rule close regardless;
- the proxy signature rule closes regardless, because a proxied address is not the site it
  claims to be;
- shared hosting closes regardless, so an allow cannot open a page on a platform where anyone
  can publish;
- the object-storage rule and the proxy globals close regardless, and they ask the tables
  rather than the stored allow, so a host that forges its way onto the allowlist still cannot
  serve a page out of a bucket or define a proxy library's global;
- the empty-page shape rule is the one rule that yields to the allowlist and the essentials,
  because a bank or a government site can legitimately render empty.

This ordering was wrong until 2026-12-12: the stored allow was a short circuit that ran before
shared hosting and before the object-storage check, so a host he had once allowed would open
even when a class closed it. The allow is now passed into the table and asked at the end of the
chain, after every class.

## Rules that cross the chain

- **The proxy globals.** The inspector reads the library globals after load and closes the
  page when one is defined, because a front end can rename its files but not the library's
  own globals. A page the tables allow is never closed by this.
- **The shape rule yields.** The empty-page shell rule (`PageInspector`) is the only rule that
  yields to the allowlist and the essentials, because a bank or a government site can
  legitimately render empty. It does not yield to anything else and no other class yields.
- **Subresources pass.** A picture, script, font or video is allowed unless the host is in a
  hard class. A page on a known site is never broken because its assets come from somewhere
  else, and the object-storage class applies to the main frame only.
- **Suffix walk.** Every table is matched by walking the host's parent suffixes, so `www.`,
  `m.` and country subdomains of a known registrable domain open with it.
- **Two guards on the walk.** A public suffix is never in a table, so nothing opens on the
  strength of `com` or `com.eg`. And a hit that lands on a shared-hosting host does not open
  the space under it: `blogspot.com`, `wordpress.com`, `github.io`, `netlify.app`,
  `vercel.app`, `pages.dev`, `wixsite.com`, `myshopify.com`, `duckdns.org` and the rest stay
  shut even if a popularity list carries them, because otherwise anyone's free subdomain
  would be a whitelisted site.
- **The allowlist sits below shared hosting.** A host on a shared-hosting platform does not
  open even when he has opened it with the password. That is deliberate.

## State that survives a Clear storage

`LockState` writes its signed state to app-private files, mirrored into `RestoreVault`, an
encrypted file outside app data whose name is derived from the device identifiers. After a
Clear storage the app finds it, checks the tag and restores before the first screen. Any
failure comes up locked rather than open.

## The phone-wide filter, and what it costs him

Route B is a full tunnel. hev-socks5-tunnel turns flows into SOCKS5 requests, `LocalSocks5`
answers them and refuses a blocked name with "not allowed by ruleset", so the failure is
immediate. The hostname arrives per connection, which is why the filter holds whatever the
app's resolver did.

Two costs, written down so they are not discovered:

- **UDP 443 is refused.** That is what forces a browser onto TCP, where the name is readable in
  the CONNECT request. A client that does not fall back to TCP fails rather than passes. In
  practice that is browsers and most apps; a game or a video call that is QUIC-only over UDP
  will not work while the filter is on.
- **The watchdog gives up after one restart.** If the native side stops answering twice in a
  row, the service stops and records "off: could not start". From his side that means: the
  status row says the filter is off, and before lockdown the phone works normally (fail-open),
  after lockdown the phone has no network until the service comes back. The status row is the
  only thing that tells him which of those he is in, which is why it sits at the top of
  Protection.

## Waiting is gone

The unlisted wait and the shorten-the-wait lever are out, because with default deny a wait is a
door that opens itself after a chosen number of hours without a password. `PolicyGate` no
longer starts a wait and no longer honours a stored one, the block page no longer promises
one, and the picker is out of Protection. What remains is the password route, which is
remembered, and the check button, which only appears where it can pass.

<!-- ci probe 2026-12-12T09:08:33Z -->


## Speed, and the one speed feature we refuse

The speculative loading APIs (preconnect, QUIC hints, prefetch, prerender) are allowed only
behind the same decision the navigation would make: a page is never fetched or rendered
speculatively unless the tables already allow that host, the decision is taken before the fetch,
and the guess is cancelled when he opens something else. Speculation is not run on a metered
connection.

The back/forward cache is refused, deliberately. It makes the back button instant, and it
restores a page without a network request, which means a host he blocked after the page was
cached would come back on screen. That is a hole in the block chain bought with speed, and this
build does not make that trade. If someone revisits it later, that sentence is the answer.


## Adding a site's own ad containers

A public cosmetic list cannot know a site's private class names, so a site that draws its own ad
slot needs its own rules. The method is tools/adslot-probe.js, run in a page the browser has
already loaded, and it is a probe with a verdict rather than a generator:

- it collects every element whose class or id carries an ad token (ad, ads, adv, advert, adslot,
  adunit, sponsor, sponsored, promoted, gpt, dfp, banner, promo);
- for each candidate it applies the rule alone, measures, and restores;
- it returns PASS only when the container is actually hidden, the article's text is unchanged,
  and the page height is at least 70 percent of what it was.

A rule that hides the article is worse than the ad it removes, so a FAIL is not shipped, and a
PASS is checked again on a second article page of the same site before it goes into
assets/policy/cosmetic-hide.txt as "host##selector".

package com.safeweb.browser.policy

import java.util.Locale

/**
 * The platforms a proxy is built on, and the free-subdomain providers the lists rotate through.
 *
 * His decision, 2026-12-12: close the site the proxy is built on, not only the proxy. A proxy
 * served as a static file from a developer platform needs no stock path and defines nothing
 * until it runs, so the address of the platform is the only thing left that can be refused
 * before it loads.
 *
 * This blocks pages, not assets. A script, font or image that a real site loads from one of
 * these hosts still loads, because closing the asset would break ordinary pages and buy nothing
 * against a proxy: what has to be refused is the document. The rule is asked on the navigation
 * and nowhere else, which is what keeps those two apart.
 */
object ProxyPlatformRule {

    /**
     * Platforms that host a proxy as a file: a single HTML page, an SVG, a bundle. Each was
     * seen serving one in the 2026-12-12 sweep.
     */
    private val PLATFORMS = listOf(
        // developer playgrounds and static hosts
        "codepen.io", "playcode.io", "codesandbox.io", "codehs.me", "jsdelivr.net",
        "statically.io", "esm.sh", "unpkg.com", "githack.com", "bitbucket.io", "fleek.co",
        "edgeone.app", "canva.site", "supabase.co", "b-cdn.net", "cloudflare.net", "fastly.net",
        "netlify.app", "vercel.app", "pages.dev", "github.io", "gitlab.io", "surge.sh",
        "repl.co", "glitch.me", "onrender.com", "neocities.org", "wixsite.com", "weebly.com",
        "web.app", "firebaseapp.com", "byethost33.com",
        // free subdomain and dynamic-DNS providers the proxy lists rotate through
        "ipv64.net", "ipv64.de", "wan64.de", "nas64.de", "ooguy.com", "free.nf", "us.to",
        "dedyn.io", "dns.navy", "dyndns.berlin", "eu.org", "info.gf", "qzz.io", "segso.net",
        "nip.io", "ipq.co", "local-ip.co", "local-ip.sh", "traefik.me", "devns.me", "qip.sh",
        // Hosts that hand a page to anyone, found carrying forwarding software on 16 December:
        // a SwiperProxy instance on a tilde.team user page, an Outline/Shadowsocks/VLESS key page
        // on alwaysdata.net, and an encrypted relay to OpenAI on modal.run. The allowlist entry
        // for the two that had one comes off in the same change.
        "tilde.team", "alwaysdata.net", "modal.run",
        // The 16 December closing list: remote browsers, cloud testing grids, browser isolation,
        // watch-party cloud browsers, a YouTube front-end and Google's own proxy redirector.
        // Seventeen of these are already in hard-block and are repeated here so one class holds
        // them; the Google redirector is the one this change actually closes. softr.app stays
        // open at his word on 16 December, with no families entry and its allowlist row kept.
        "browserbase.com",
        "steel.dev",
        "anchorbrowser.io",
        "notte.cc",
        "testingbot.com",
        "crossbrowsertesting.com",
        "saucelabs.com",
        "browserstack.com",
        "lambdatest.com",
        "kasmweb.com",
        "authentic8.com",
        "onworks.net",
        "puffin.com",
        "watchparty.me",
        "kosmi.io",
        "piped.kavin.rocks",
        "uberproxy-pen-redirect.corp.google.com",
        "hop.sh", "buglloc.com", "nar0.com", "tcadmin.net", "cprapid.com", "sslip.io",
        "xip.io", "lvh.me", "vcap.me", "localtest.me", "srv.us",
        // The same providers under their own second-level names, all of them seen in the sweep
        // with a proxy on a random subdomain: one company runs the whole 64.de family.
        "home64.de", "vpn64.de", "lan64.de", "iot64.de", "any64.de", "root64.de", "route64.de",
        "api64.de", "dns64.de", "dynipv6.de", "udp64.de", "tcp64.de",
        "camdvr.org", "laviewddns.com", "uk.to", "bsfa.info", "stormkit.dev",
        // The last free-subdomain providers the sweep still found serving a proxy front end.
        "srv64.de", "megasrv.de", "ix.tc", "f5.si", "k.vu", "com.de",
        // A developer platform that hosted a whole proxy app as a public repl.
        "replit.com", "repl.it",
        // Found in the 2026-12-12 expanded sweep: a PaaS and a free website host, both serving
        // a proxy as a static page.
        "easypanel.host", "w3spaces.com",
        // Free-hosting and free-DNS providers the sweep found serving proxy fleets. Each of
        // these hands out subdomains to anyone, which is why the proxy lists rotate through
        // them, and none of them is a destination in its own right.
        "myclarevision.com", "swanndvr.net", "giize.com", "dns.army", "v6.army", "v6.rocks",
        "kozow.com", "ip-ddns.com", "nov.su", "x10.mx", "ct.ws", "us.kg", "one.pl", "l5.ca",
        "duckdns.org", "ddns.net", "dynu.net", "dynv6.net", "no-ip.org", "hopto.org",
        "zapto.org", "sytes.net", "myftp.org", "servebeer.com", "servehttp.com", "afraid.org",
        "myddns.me", "ddo.jp", "remote.it", "giize.com", "prose.com", "field.cftc-devoteam.one.pl",
        // The Byet/iFastNet free-hosting family, confirmed 2026-12-15 by DNS and by each
        // domain's own page: one company with a long tail of reseller domains. Two of them
        // (fwh.is, page.gd) were found serving an open proxy shell on the allowlist.
        "byet.host", "byethost.com", "epizy.com", "rf.gd", "42web.io", "free.nf", "fwh.is",
        "page.gd", "wuaze.com", "kesug.com", "infy.uk", "great-site.net", "10001mb.com",
        "22web.net", "22web.org", "unaux.com", "byethost3.com", "byethost4.com", "byethost5.com",
        "byethost10.com", "byethost11.com", "byethost12.com", "byethost13.com", "byethost14.com",
        "byethost18.com", "byethost22.com", "byethost24.com", "byethost31.com", "byethost32.com",
        "byethost33.com", "infinityfree.net", "infinityfree.com", "ifastnet.com",
        "myownfreehost.net",
        // Free hosting that serves arbitrary files, so a proxy can live on it. None of these
        // is a destination in its own right.
        "freewebhostingarea.com", "x10hosting.com", "awardspace.com", "freehostia.com",
        "heliohost.org", "altervista.org", "cba.pl", "5v.pl", "mobirise.site", "freeddns.org",
        "4everland.app", "stackblitz.com", "stackblitz.io", "is-a.dev",
        // From the 2026-12-15 harvest pass: the DNSHE and Backname reseller tails, the largest
        // free-name services still open, and the two developer platforms that hand out names.
        // None of them is a destination in its own right.
        "ccwu.cc", "easterndns.com", "backname.io", "lovestoblog.com", "hf.space", "deno.net",
        // Verified in a browser 2026-12-15: the apex wildcards to base44.onrender.com and the
        // subdomains serve a browser-in-browser with its own address bar.
        "base44.app",
        // bolt.host hands out names and carried a proxy front (ai-proxy-manager-web-uekw.bolt.host).
        "bolt.host",
        // From the 2026-12-18 harvest: a free DDNS provider with 34 deployments under it, on no
        // other list, so every page under it opened. Its own row closes the whole family.
        "dpdns.org",
    )

    /**
     * Every family this rule refuses, read by AllowlistSubstrateTest: a name in one of these
     * is the substrate a proxy needs, so it must never reach the allowlist either.
     */
    val families: Set<String> = PLATFORMS.toSet()

    /** The platform this host is built on, or null when it is on none of them. */
    fun hit(host: String): String? {
        var h = host.lowercase(Locale.US).trimEnd('.')
        if (h.isEmpty()) return null
        while (true) {
            if (h in PLATFORMS) return h
            val dot = h.indexOf('.')
            if (dot < 0) return null
            h = h.substring(dot + 1)
        }
    }
}

package com.safeweb.browser.policy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The platform rule, and the line it must not cross: it refuses a page, never an asset. The
 * asset half is enforced by where the rule is called, which is the navigation and nowhere else.
 */
class ProxyPlatformRuleTest {

    @Test
    fun aPlatformIsRefusedByItsSubdomainToo() {
        assertEquals("jsdelivr.net", ProxyPlatformRule.hit("cdn.jsdelivr.net"))
        assertEquals("codesandbox.io", ProxyPlatformRule.hit("0cgdkq.sse.codesandbox.io"))
        assertEquals("b-cdn.net", ProxyPlatformRule.hit("biology-homewok.b-cdn.net"))
        assertEquals("codehs.me", ProxyPlatformRule.hit("brainrot-88-17246223.codehs.me"))
        assertEquals("ipv64.net", ProxyPlatformRule.hit("5nwraiqfg7ziv.mathmathmath.ipv64.net"))
        assertEquals("nip.io", ProxyPlatformRule.hit("104.36.85.232.nip.io"))
        assertEquals("codepen.io", ProxyPlatformRule.hit("codepen.io"))
        assertEquals("home64.de", ProxyPlatformRule.hit("apjr.ssssssssssssshadow.home64.de"))
        assertEquals("vpn64.de", ProxyPlatformRule.hit("3m3735fl5f72nv83.hehege.vpn64.de"))
        assertEquals("easypanel.host", ProxyPlatformRule.hit("gitlab.owa.4w9utg.easypanel.host"))
        assertEquals("w3spaces.com", ProxyPlatformRule.hit("bhij.w3spaces.com"))
        // The nine families he asked about, each caught on a subdomain the lists use.
        assertEquals("myclarevision.com", ProxyPlatformRule.hit("rammerhead-1.myclarevision.com"))
        assertEquals("swanndvr.net", ProxyPlatformRule.hit("shark-pan.swanndvr.net"))
        assertEquals("giize.com", ProxyPlatformRule.hit("rammer.giize.com"))
        assertEquals("dns.army", ProxyPlatformRule.hit("lawless-zone.dns.army"))
        assertEquals("kozow.com", ProxyPlatformRule.hit("kozownoprxy.kozow.com"))
        assertEquals("ip-ddns.com", ProxyPlatformRule.hit("math.hamburger.ip-ddns.com"))
        assertEquals("nov.su", ProxyPlatformRule.hit("amp.nov.su"))
        assertEquals("x10.mx", ProxyPlatformRule.hit("pgis.x10.mx"))
        assertEquals("ct.ws", ProxyPlatformRule.hit("grimace-shake.ct.ws"))
    }

    @Test
    fun anOrdinarySiteIsNotAPlatform() {
        assertNull(ProxyPlatformRule.hit("www.kingsschoolegypt.com"))
        assertNull(ProxyPlatformRule.hit("claude.ai"))
        assertNull(ProxyPlatformRule.hit("www.bbc.co.uk"))
        // The boundary is the dot: a domain that merely ends in the letters is not the platform.
        assertNull(ProxyPlatformRule.hit("notjsdelivr.net"))
        assertNull(ProxyPlatformRule.hit(""))
    }
}

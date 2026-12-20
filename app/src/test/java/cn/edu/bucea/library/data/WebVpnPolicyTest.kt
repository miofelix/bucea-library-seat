package cn.edu.bucea.library.data

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test

class WebVpnPolicyTest {
    private val proxy = WebVpnPolicy.BASE
    private val map = """<input id="sysUsername" value="A123"><a href="/seat/logout">退出</a>"""

    @Test fun onlyTheObservedHostsAndHttpsAreAcceptedForAuthentication() {
        assertNotNull(WebVpnPolicy.authUrl(WebVpnPolicy.PORTAL))
        assertNotNull(WebVpnPolicy.authUrl(WebVpnPolicy.MAP))
        assertNotNull(WebVpnPolicy.authUrl("https://sso.bucea.edu.cn/sso/login"))
        listOf(
            "http://door.bucea.edu.cn/", "https://door.bucea.edu.cn:8443/",
            "https://door.bucea.edu.cn.example.org/", "https://other.door.bucea.edu.cn/",
            "https://user@door.bucea.edu.cn/", "file:///seat/map", "intent://door.bucea.edu.cn/",
            "https://http-library-bucea-edu-cn-80.door.bucea.edu.cn/seat/"
        ).forEach { assertNull(it, WebVpnPolicy.authUrl(it)) }
    }

    @Test fun automaticSignInRequiresTheExactDoorCallback() {
        val sso = "https://sso.bucea.edu.cn/sso/login?service="
        val callback = "https://door.bucea.edu.cn/callback/cas/example"
        assertTrue(WebVpnPolicy.isSchoolSignIn((sso + callback).toHttpUrl()))
        listOf("https://other.example/callback/cas/example", "https://door.bucea.edu.cn/",
            "http://door.bucea.edu.cn/callback/cas/example", callback + "&service=" + callback)
            .forEach { assertFalse(WebVpnPolicy.isSchoolSignIn((sso + it).toHttpUrl())) }
    }

    @Test fun onlyTheSelectedProxyAndSupportedOperationsAreRoutable() {
        for (p in listOf("/map", "/mapBook/mapSummary?date=2026-12-21", "/mapBook/getSeatsByRoom?room=1",
            "/freeBook/ajaxGetTime?id=93", "/apiExtend/getEndTime?start=540", "/self", "/history?type=SEAT"))
            assertEquals(proxy + p, WebVpnPolicy.url(p, "GET").toString())
        assertEquals("$proxy/apiExtend/resSpecial", WebVpnPolicy.url("/apiExtend/resSpecial", "POST").toString())
        listOf("//other.example/", "/../map", "/%2e%2e/seat/map", "/map#section", "/user/checkIn",
            "/user/stopUsing", "/checkInFilter/myCheckIn", "/reservation/cancel", "/apiExtend/resSpecial").forEach {
            assertTrue(it, runCatching { WebVpnPolicy.url(it, "GET") }.isFailure)
        }
        listOf("/map", "/history", "/auth/signIn", "/user/checkIn", "/reservation/cancel").forEach {
            assertTrue(it, runCatching { WebVpnPolicy.url(it, "POST") }.isFailure)
        }
    }

    @Test fun loginRedirectsAreNotFollowedInNativeRequestsAndPostsNeverReplay() {
        val target = WebVpnPolicy.MAP.toHttpUrl()
        WebVpnPolicy.redirect("POST", 303, target)
        for (code in listOf(307, 308))
            assertThrows(LoginFailure::class.java) { WebVpnPolicy.redirect("POST", code, target) }
        for (url in listOf(WebVpnPolicy.PORTAL, "https://sso.bucea.edu.cn/sso/login", "$proxy/login"))
            assertThrows(VpnLoginRequired::class.java) { WebVpnPolicy.redirect("GET", 302, url.toHttpUrl()) }
        for (url in listOf(LibraryRepository.BASE_URL + "/map", "https://other.example/seat/map",
            "$proxy/logout", "$proxy/user/leave", "$proxy/apiExtend/resSpecial"))
            assertThrows(LoginFailure::class.java) { WebVpnPolicy.redirect("GET", 302, url.toHttpUrl()) }
    }

    @Test fun webViewCookieCopyIsScopedAndRetainsEqualsInValues() {
        val cookies = WebVpnPolicy.importCookies("session=abc==; door=sample; empty=; invalid; session=other")
        assertEquals(listOf("abc==", "sample"), cookies.map { it.value })
        assertTrue(cookies.all { it.hostOnly && it.secure && it.httpOnly })
        for (c in cookies) {
            assertTrue(c.matches("$proxy/self".toHttpUrl()))
            assertFalse(c.matches(WebVpnPolicy.PORTAL.toHttpUrl()))
            assertFalse(c.matches((LibraryRepository.BASE_URL + "/map").toHttpUrl()))
            assertFalse(c.matches("https://${WebVpnPolicy.LIBRARY_HOST}/seats".toHttpUrl()))
        }
    }

    @Test fun mapAndReservationPreparationRequireTheSelectedStudent() {
        WebVpnPolicy.checkPage("/map", map, "A123")
        WebVpnPolicy.checkPage("/self", map, "A123")
        for (path in listOf("/map", "/self")) {
            assertThrows(VpnIdentityMismatch::class.java) { WebVpnPolicy.checkPage(path, map, "B456") }
            assertThrows(VpnLoginRequired::class.java) { WebVpnPolicy.checkPage(path, "<html/>", "A123") }
            assertThrows(VpnLoginRequired::class.java) { WebVpnPolicy.checkPage(path, "<input type=password>", "A123") }
        }
        WebVpnPolicy.checkPage("/history", """<div id="myReserveList"></div>""", "A123")
        assertThrows(LoginFailure::class.java) { WebVpnPolicy.checkPage("/history", "<html/>", "A123") }
        assertThrows(VpnLoginRequired::class.java) {
            WebVpnPolicy.checkPage("/mapBook/getSeatsByRoom", """<form action="/seat/auth/signIn"></form>""", "A123")
        }
    }
}

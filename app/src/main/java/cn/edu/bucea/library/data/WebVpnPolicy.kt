package cn.edu.bucea.library.data

import okhttp3.Cookie
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException

enum class AccessRoute { CAMPUS, WEB_VPN }

internal class VpnLoginRequired : IOException("WebVPN 登录已过期，请重新登录")
internal class VpnIdentityMismatch : IOException("图书馆身份与所选账号不一致，已停止操作")

/** Authentication may visit the school's identity providers. Native requests never leave the seat proxy. */
internal object WebVpnPolicy {
    const val PORTAL = "https://door.bucea.edu.cn/"
    const val SSO_HOST = "sso.bucea.edu.cn"
    const val LIBRARY_HOST = "https-library-bucea-edu-cn-443.door.bucea.edu.cn"
    const val BASE = "https://$LIBRARY_HOST/seat"
    const val MAP = "$BASE/map"

    private val reads = setOf(
        "/map", "/mapBook/mapSummary", "/mapBook/getSeatsByRoom",
        "/freeBook/ajaxGetRooms", "/freeBook/ajaxSearch", "/freeBook/fav",
        "/user/violations", "/user/viewMoreViolations",
        "/freeBook/ajaxGetTime", "/apiExtend/getEndTime", "/self", "/history",
        "/user/viewMoreHistory", "/view", "/logout", "/cap/checkCaptcha",
    )
    private val bookingPaths = setOf("/apiExtend/resSpecial", "/selfRes")
    const val CANCEL_PATH = "/reservation/cancel"

    /** Return a native route only for an exact relative action or the configured proxy URL. */
    fun bookingAction(value: String): String? = bookingPaths.singleOrNull { matchesAction(value, it) }

    fun matchesAction(value: String, path: String): Boolean {
        val action = value.trim()
        return action == path || action == "/seat$path" || action == "$BASE$path" || action == path.removePrefix("/")
    }

    fun https(url: HttpUrl): Boolean = url.isHttps && url.port == 443 &&
        url.username.isEmpty() && url.password.isEmpty()

    fun isSeatProxy(url: HttpUrl): Boolean = https(url) && url.host == LIBRARY_HOST && url.encodedPath.startsWith("/seat/")

    fun authUrl(value: String): HttpUrl? = value.toHttpUrlOrNull()?.takeIf {
        https(it) && it.host in setOf("door.bucea.edu.cn", SSO_HOST, LIBRARY_HOST)
    }

    fun allowAuthResource(value: String, method: String): Boolean {
        val url = authUrl(value) ?: return false
        if (url.host != LIBRARY_HOST) return method in setOf("GET", "HEAD", "POST", "OPTIONS")
        val path = url.encodedPath.removePrefix("/seat")
        if (method == "POST") return url.encodedPath == "/seat/auth/signIn"
        if (method != "GET" && method != "HEAD") return false
        return path !in bookingPaths && path != "/logout" && !path.startsWith("/reservation/") &&
            !path.startsWith("/user/") && !path.startsWith("/checkInFilter/")
    }

    fun isPortalHome(url: HttpUrl) = url.host == "door.bucea.edu.cn" && url.encodedPath == "/site-nav/home"
    fun isMap(url: HttpUrl) = url.host == LIBRARY_HOST && url.encodedPath == "/seat/map"

    fun isSchoolSignIn(url: HttpUrl): Boolean {
        if (!https(url) || url.host != SSO_HOST || url.encodedPath != "/sso/login") return false
        val service = url.queryParameterValues("service").singleOrNull()?.toHttpUrlOrNull() ?: return false
        return https(service) && service.host == "door.bucea.edu.cn" &&
            service.encodedPath.startsWith("/callback/cas/")
    }

    fun url(path: String, method: String): HttpUrl {
        require(path.startsWith("/") && !path.startsWith("//") && '\\' !in path && '#' !in path) { "功能路径无效" }
        val url = (BASE + path).toHttpUrl()
        require(url.encodedPath == "/seat" + path.substringBefore('?')) { "功能路径无效" }
        checkRequest(url, method)
        return url
    }

    fun checkRequest(url: HttpUrl, method: String) {
        if (!https(url) || url.fragment != null) blocked()
        if (url.host in setOf("door.bucea.edu.cn", SSO_HOST)) throw VpnLoginRequired()
        if (url.host != LIBRARY_HOST || !url.encodedPath.startsWith("/seat/")) blocked()
        val path = url.encodedPath.removePrefix("/seat")
        if (path == "/login" || path == "/auth/signIn") throw VpnLoginRequired()
        when (method) {
            "GET" -> if (path !in reads) blocked()
            "POST" -> if (path !in bookingPaths && !(path == CANCEL_PATH && url.encodedQuery == null) &&
                !path.matches(Regex("/cap/captcha/[A-Za-z0-9._~-]+"))) blocked()
            else -> blocked()
        }
    }

    /** Never replay a reservation POST, including on redirects that preserve the method. */
    fun redirect(fromMethod: String, code: Int, target: HttpUrl) {
        if (fromMethod == "POST" && code !in listOf(301, 302, 303)) blocked()
        checkRequest(target, "GET")
        if (target.encodedPath == "/seat/logout") blocked()
    }

    private fun blocked(): Nothing =
        throw LoginFailure(FailureKind.PROTOCOL, "该操作暂不支持 WebVPN，请切回校园网直连")

    /**
     * Only cookies which Android would send to the exact map URL are imported. The original domain
     * and path are not exposed by CookieManager, so pin this copy to the HTTPS seat service.
     */
    fun importCookies(header: String): List<Cookie> {
        val url = MAP.toHttpUrl()
        return header.split(';').mapNotNull { part ->
            val name = part.substringBefore('=').trim()
            if ('=' !in part || name.isBlank()) return@mapNotNull null
            Cookie.parse(url, part.trim() + "; Path=/seat; Secure; HttpOnly")
                ?.takeIf { it.hostOnly && it.domain == LIBRARY_HOST && it.name == name && it.value.isNotEmpty() }
        }.distinctBy { it.name }
    }

    /** The WebView handoff has no path metadata. Map parent-domain rotations and deletions back
     * to that same local scope, while preserving cookies for narrower paths. */
    fun scopedCookie(cookie: Cookie): Cookie? {
        val domain = cookie.domain
        if (domain != LIBRARY_HOST && (cookie.hostOnly || !LIBRARY_HOST.endsWith(".$domain") ||
                domain != "bucea.edu.cn" && !domain.endsWith(".bucea.edu.cn"))) return null
        val path = when {
            cookie.path in setOf("/", "/seat", "/seat/") -> "/seat"
            cookie.path.startsWith("/seat/") -> cookie.path
            else -> return null
        }
        return Cookie.Builder().name(cookie.name).value(cookie.value).expiresAt(cookie.expiresAt)
            .hostOnlyDomain(LIBRARY_HOST).path(path).secure().httpOnly().build()
    }

    /** The history page lacks #sysUsername. Only map and booking preparation can establish identity. */
    fun checkPage(path: String, text: String, username: String) {
        if (path == "/logout") return
        val fullPage = path == "/map" || path == "/self"
        if (!fullPage && path != "/history" && !text.trimStart().startsWith("<")) return
        val doc = LibraryHtml.parse(text)
        if (LibraryHtml.isLoginPage(doc) || doc.selectFirst("input[type=password]") != null) throw VpnLoginRequired()
        val ids = doc.select("#sysUsername").map { it.attr("value") }.distinct()
        if (ids.any { it != username }) throw VpnIdentityMismatch()
        if (fullPage && ids.singleOrNull() != username) throw VpnLoginRequired()
        if (path == "/map" && !LibraryHtml.authenticated(doc, username)) throw VpnLoginRequired()
        if (path == "/history" && doc.selectFirst(".myReserveList, #myReserveList") == null)
            throw LoginFailure(FailureKind.PROTOCOL, "未能识别预约记录，请稍后核对")
    }
}

package cn.edu.bucea.library.data

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import okhttp3.HttpUrl.Companion.toHttpUrl

/**
 * UI features use independent repositories. They must agree on one verified WebVPN session,
 * including Set-Cookie updates. A stale response must never revive a released account.
 */
internal object WebVpnSessions {
    class Session(val id: String, val jar: SessionCookieJar)
    data class Expiry(val accountId: String, val mismatch: Boolean)
    private val changes = MutableSharedFlow<Expiry>(extraBufferCapacity = 1)
    val expired = changes.asSharedFlow()
    private var current: Session? = null

    private fun key(id: String) = "vpn_$id"

    fun candidate(store: AccountStore, account: SavedAccount, cookieHeader: String?): Session? {
        val jar = SessionCookieJar(store, key(account.id), provisional = true, restore = cookieHeader == null, webVpn = true)
        val map = WebVpnPolicy.MAP.toHttpUrl()
        if (cookieHeader != null) jar.saveFromResponse(map, WebVpnPolicy.importCookies(cookieHeader))
        return if (jar.loadForRequest(map).isEmpty()) null else Session(account.id, jar)
    }

    @Synchronized fun activate(store: AccountStore, session: Session) {
        require(store.route == AccessRoute.WEB_VPN && store.activeAccountId == session.id &&
            !store.isSignedOut(session.id)) { "当前登录已切换，请重试" }
        release()
        session.jar.activate()
        current = session
    }

    @Synchronized fun active(account: SavedAccount): Session =
        current?.takeIf { it.id == account.id && account.route == AccessRoute.WEB_VPN } ?: throw VpnLoginRequired()

    @Synchronized fun release() {
        current?.jar?.invalidate(clearSaved = false)
        current = null
    }

    @Synchronized fun clear(store: AccountStore, id: String) {
        if (current?.id == id) release()
        store.clearCookies(key(id))
    }

    @Synchronized fun expire(store: AccountStore, session: Session, mismatch: Boolean) {
        if (current !== session) return
        clear(store, session.id)
        changes.tryEmit(Expiry(session.id, mismatch))
    }
}

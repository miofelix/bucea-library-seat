package cn.edu.bucea.library

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cn.edu.bucea.library.data.AccountStore
import cn.edu.bucea.library.data.AccessRoute
import cn.edu.bucea.library.data.SessionCookieJar
import cn.edu.bucea.library.data.WebVpnSessions
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class AccountSessionInstrumentedTest {
    private lateinit var context: Context
    private lateinit var preferences: SharedPreferences
    private lateinit var preferenceFile: String
    private val address = "https://library.example.test/seat".toHttpUrl()

    @Before
    fun createIsolatedVault() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        // Instrumentation runs as the target UID, which cannot write the test APK's data
        // directory. Keep the test context, but route preferences to one unique test file.
        // The production library_vault file is never opened, modified or cleared here.
        preferenceFile = "instrumentation_fake_${UUID.randomUUID()}_library_vault"
        context = object : ContextWrapper(instrumentation.context) {
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                require(name == "library_vault")
                return instrumentation.targetContext.getSharedPreferences(preferenceFile, mode)
            }
        }
        assertNotEquals(instrumentation.targetContext.packageName, context.packageName)
        preferences = context.getSharedPreferences("library_vault", Context.MODE_PRIVATE)
        assertTrue(preferences.edit().clear().commit())
    }

    @After
    fun removeOnlyFakeTestAccounts() {
        if (::preferences.isInitialized) {
            assertTrue(preferences.edit().clear().commit())
            InstrumentationRegistry.getInstrumentation().targetContext.deleteSharedPreferences(preferenceFile)
        }
    }

    @Test
    fun webVpnBindingsPreserveCampusCredentialsAndAllowSingleSignOnOnlyAccounts() {
        val store = AccountStore(context)
        assertEquals(AccessRoute.CAMPUS, store.route)
        val campus = store.save("209999990023", "campus-password", "甲")
        store.route = AccessRoute.WEB_VPN
        val linked = store.prepareVpn(campus.username, "sso-username", "vpn-password", "")
        assertTrue(AccountStore(context).accounts().single().vpn == null)
        store.saveVpn(linked)
        assertEquals(campus.id, linked.id)
        assertEquals(campus.password, linked.password)
        val vpnOnly = store.prepareVpn("209999990024", "sso-second", "", "乙")
        assertEquals(1, store.accounts().size)
        store.saveVpn(vpnOnly)
        assertFalse(vpnOnly.summary().hasLibraryPassword)
        val reopened = AccountStore(context)
        assertEquals(AccessRoute.WEB_VPN, reopened.route)
        assertEquals(2, reopened.accounts().size)
        val first = reopened.accounts().first { it.id == campus.id }
        assertEquals("vpn-password", first.vpn?.password)
        assertEquals("sso-username", first.summary().vpnUsername)
        assertFalse(first.toString().contains("password"))
        assertCiphertext("accounts", listOf("sso-username", "sso-second", "campus-password", "vpn-password"))
        reopened.route = AccessRoute.CAMPUS
        val updated = reopened.save(vpnOnly.username, "campus-second", "乙")
        assertEquals(vpnOnly.id, updated.id)
        assertEquals("sso-second", updated.vpn?.username)
        assertEquals(AccessRoute.CAMPUS, updated.route)
    }

    @Test
    fun unverifiedCookiesAreNeverPersistedAndStaleResponsesCannotReviveExpiredSessions() {
        val store = AccountStore(context)
        store.route = AccessRoute.WEB_VPN
        val a = store.prepareVpn("209999990025", "one", "vpn-password", "甲").also(store::saveVpn)
        val target = "https://https-library-bucea-edu-cn-443.door.bucea.edu.cn/seat/map".toHttpUrl()
        val candidate = requireNotNull(WebVpnSessions.candidate(store, a, "vpn=fake-session"))
        assertEquals("[]", store.cookies("vpn_${a.id}"))
        try {
            WebVpnSessions.activate(store, candidate)
            assertCiphertext("cookies_vpn_${a.id}", listOf("fake-session"))
            assertEquals("[]", store.cookies(a.id))
            WebVpnSessions.release()
            val restored = requireNotNull(WebVpnSessions.candidate(store, a, null))
            assertEquals("fake-session", restored.jar.loadForRequest(target).single().value)
            WebVpnSessions.activate(store, restored)
            WebVpnSessions.expire(store, candidate, mismatch = false)
            assertEquals(restored, WebVpnSessions.active(a))
            val b = store.prepareVpn("209999990026", "two", "", "乙").also(store::saveVpn)
            assertTrue(runCatching { WebVpnSessions.active(b) }.isFailure)
            assertTrue(WebVpnSessions.candidate(store, b, null) == null)
            store.delete(a.id)
            restored.jar.saveFromResponse(target, listOf(Cookie.Builder().hostOnlyDomain(target.host)
                .name("test").value("late-response").build()))
            assertEquals("[]", store.cookies("vpn_${a.id}"))
        } finally {
            WebVpnSessions.release()
        }
    }

    @Test
    fun alphanumericStudentNumbersPersistAndUpdateWithoutChangingTheirIdentity() {
        val store = AccountStore(context)
        val numeric = store.save("209999990012", "synthetic-numeric-password", "普通账号")
        val transfer = store.save("2099ZS99001234", "synthetic-transfer-password", "专升本账号")
        val lowerCase = store.save("2099zs99001235", "synthetic-lowercase-password", "小写字母账号")
        val reloaded = AccountStore(context)
        assertEquals(listOf(numeric, transfer, lowerCase), reloaded.accounts())
        assertEquals(lowerCase.id, reloaded.activeAccountId)
        assertCiphertext("accounts", listOf(transfer.username, transfer.password, lowerCase.username))

        val updated = reloaded.save(transfer.username, "synthetic-updated-password", transfer.label)
        assertEquals(transfer.id, updated.id)
        assertEquals(transfer.username, updated.username)
        assertEquals(updated, AccountStore(context).accounts().single { it.id == transfer.id })
        assertEquals(3, AccountStore(context).accounts().size)
        assertEquals(transfer.id, AccountStore(context).activeAccountId)
    }

    @Test
    fun malformedStudentNumbersCannotChangeTheVault() {
        val store = AccountStore(context)
        store.save("209999990013", "synthetic-password", "原账号")
        val before = preferences.all.toMap()
        for (username in listOf("", "123", "2".repeat(31), "2099 ZS99001234", "2099ZS99001234\n",
            "2099-ZS99001234", "２０９９ZS99001234", "2099专升本99001234")) {
            try {
                store.save(username, "synthetic-password", "无效账号")
                org.junit.Assert.fail("Malformed student numbers must fail")
            } catch (_: IllegalArgumentException) { }
            assertEquals(before, preferences.all)
        }
    }

    @Test
    fun labelUpdatePersistsWithoutChangingCredentialsSessionsOrOtherAccount() {
        val store = AccountStore(context)
        val a = store.save("209999990009", "synthetic-password-A", "旧备注")
        val b = store.save("209999990010", "synthetic-password-B", "乙")
        SessionCookieJar(store, a.id).saveFromResponse(address, listOf(sessionCookie("synthetic-A-session")))
        SessionCookieJar(store, b.id).saveFromResponse(address, listOf(sessionCookie("synthetic-B-session")))
        store.setSignedOut(a.id, true)
        store.activeAccountId = b.id
        store.autoLogin = false
        store.autoSwitch = true
        val updated = store.updateLabel(a.id, " 新备注 ")
        val reloaded = AccountStore(context)
        assertEquals(a.copy(label = "新备注"), updated)
        assertEquals(listOf(a.copy(label = "新备注"), b), reloaded.accounts())
        assertEquals(b.id, reloaded.activeAccountId)
        assertFalse(reloaded.autoLogin)
        assertTrue(reloaded.autoSwitch)
        assertTrue(reloaded.isSignedOut(a.id))
        assertFalse(reloaded.isSignedOut(b.id))
        assertEquals(listOf("synthetic-A-session"), SessionCookieJar(reloaded, a.id).loadForRequest(address).map { it.value })
        assertEquals(listOf("synthetic-B-session"), SessionCookieJar(reloaded, b.id).loadForRequest(address).map { it.value })
        assertCiphertext("accounts", listOf("新备注", a.password, b.password))
        store.updateLabel(a.id, " ")
        assertEquals("", AccountStore(context).accounts().first { it.id == a.id }.label)
        assertEquals(a.password, AccountStore(context).accounts().first { it.id == a.id }.password)
    }

    @Test
    fun labelUpdateForMissingIdCannotCreateAccountOrChangeVault() {
        val store = AccountStore(context)
        val account = store.save("209999990011", "synthetic-password", "备注")
        store.saveCookies(account.id, "[]")
        store.setSignedOut(account.id, true)
        val before = preferences.all.toMap()
        try { store.updateLabel("missing-account", "不可创建"); org.junit.Assert.fail("Missing account must fail") }
        catch (_: IllegalArgumentException) { }
        assertEquals(before, preferences.all)
        assertEquals(listOf(account), AccountStore(context).accounts())
    }

    @Test
    fun encryptedAccountsAndSessionsSurviveReloadAndRemainSeparate() {
        val store = AccountStore(context)
        val a = store.save("209999990001", "test-A-password-only!", "测试甲")
        val b = store.save("209999990002", "test-B-password-only!", "测试乙")
        val aToken = "fake-session-for-account-A"
        val bToken = "fake-session-for-account-B"
        val aJar = SessionCookieJar(store, a.id)
        val bJar = SessionCookieJar(store, b.id)
        aJar.saveFromResponse(address, listOf(sessionCookie(aToken)))
        bJar.saveFromResponse(address, listOf(sessionCookie(bToken)))

        store.activeAccountId = a.id
        assertEquals(listOf(aToken), aJar.loadForRequest(address).map { it.value })
        store.activeAccountId = b.id
        assertEquals(listOf(bToken), bJar.loadForRequest(address).map { it.value })
        assertEquals(listOf(aToken), aJar.loadForRequest(address).map { it.value })
        store.autoLogin = false
        store.autoSwitch = true

        assertCiphertext("accounts", listOf(a.username, a.password, a.label, b.username, b.password, b.label))
        assertCiphertext("cookies_${a.id}", listOf(aToken))
        assertCiphertext("cookies_${b.id}", listOf(bToken))

        val reloaded = AccountStore(context)
        assertEquals(listOf(a, b), reloaded.accounts())
        assertEquals(b.id, reloaded.activeAccountId)
        assertFalse(reloaded.autoLogin)
        assertTrue(reloaded.autoSwitch)
        assertEquals(listOf(aToken), SessionCookieJar(reloaded, a.id).loadForRequest(address).map { it.value })
        assertEquals(listOf(bToken), SessionCookieJar(reloaded, b.id).loadForRequest(address).map { it.value })

        reloaded.delete(a.id)
        val afterDeletion = AccountStore(context)
        assertEquals(listOf(b), afterDeletion.accounts())
        assertEquals(b.id, afterDeletion.activeAccountId)
        assertTrue(SessionCookieJar(afterDeletion, a.id).loadForRequest(address).isEmpty())
        assertEquals(listOf(bToken), SessionCookieJar(afterDeletion, b.id).loadForRequest(address).map { it.value })
    }

    @Test
    fun updatedCredentialsClearOnlyTheirOwnSavedSession() {
        val store = AccountStore(context)
        val a = store.save("209999990001", "fake-original-A", "甲")
        val b = store.save("209999990002", "fake-original-B", "乙")
        SessionCookieJar(store, a.id).saveFromResponse(address, listOf(sessionCookie("fake-A-session")))
        SessionCookieJar(store, b.id).saveFromResponse(address, listOf(sessionCookie("fake-B-session")))

        val edited = store.save(a.username, "fake-replaced-A", a.label)
        val reloaded = AccountStore(context)
        assertEquals(a.id, edited.id)
        assertEquals(2, reloaded.accounts().size)
        assertEquals("fake-replaced-A", reloaded.accounts().first { it.id == a.id }.password)
        assertTrue(SessionCookieJar(reloaded, a.id).loadForRequest(address).isEmpty())
        assertEquals(listOf("fake-B-session"), SessionCookieJar(reloaded, b.id).loadForRequest(address).map { it.value })
    }

    @Test
    fun explicitSignOutPersistsPerAccountUntilUserLogsInAgain() {
        val store = AccountStore(context)
        val a = store.save("209999990005", "fake-signout-A", "甲")
        val b = store.save("209999990006", "fake-signout-B", "乙")
        store.setSignedOut(a.id, true)

        assertTrue(AccountStore(context).isSignedOut(a.id))
        assertFalse(AccountStore(context).isSignedOut(b.id))
        store.setSignedOut(a.id, false)
        assertFalse(AccountStore(context).isSignedOut(a.id))
        store.setSignedOut(a.id, true)
        store.delete(a.id)
        assertFalse(AccountStore(context).isSignedOut(a.id))
    }

    @Test
    fun invalidatedJarCannotRestoreSessionFromLateResponse() {
        val store = AccountStore(context)
        val account = store.save("209999990004", "fake-late-response-password", "测试")
        val oldJar = SessionCookieJar(store, account.id)
        oldJar.saveFromResponse(address, listOf(sessionCookie("fake-original-session")))

        oldJar.invalidate()
        oldJar.saveFromResponse(address, listOf(sessionCookie("fake-late-session")))

        assertTrue(oldJar.loadForRequest(address).isEmpty())
        assertTrue(SessionCookieJar(AccountStore(context), account.id).loadForRequest(address).isEmpty())
    }

    @Test
    fun releasingCachedJarPreservesNewerStoredSession() {
        val store = AccountStore(context)
        val account = store.save("209999990005", "fake-web-return-password", "测试")
        val cached = SessionCookieJar(store, account.id)
        cached.saveFromResponse(address, listOf(sessionCookie("fake-native-session")))
        SessionCookieJar(store, account.id).saveFromResponse(address, listOf(sessionCookie("fake-web-session")))
        cached.invalidate(clearSaved = false)
        cached.saveFromResponse(address, listOf(sessionCookie("fake-late-native-session")))
        assertTrue(cached.loadForRequest(address).isEmpty())
        assertEquals(listOf("fake-web-session"), SessionCookieJar(AccountStore(context), account.id).loadForRequest(address).map { it.value })
    }

    @Test
    fun restoredCookiesRespectHostPathSecurityAndServerExpiry() {
        val store = AccountStore(context)
        val account = store.save("209999990003", "fake-scope-password", "测试")
        val jar = SessionCookieJar(store, account.id)
        jar.saveFromResponse(address, listOf(sessionCookie("fake-scoped-session")))
        val restored = SessionCookieJar(AccountStore(context), account.id)

        assertEquals(1, restored.loadForRequest(address).size)
        assertTrue(restored.loadForRequest("http://library.example.test/seat".toHttpUrl()).isEmpty())
        assertTrue(restored.loadForRequest("https://other.example.test/seat".toHttpUrl()).isEmpty())
        assertTrue(restored.loadForRequest("https://library.example.test/account".toHttpUrl()).isEmpty())

        restored.saveFromResponse(address, listOf(sessionCookie("deleted", 1)))
        assertTrue(SessionCookieJar(AccountStore(context), account.id).loadForRequest(address).isEmpty())
    }

    private fun sessionCookie(value: String, expires: Long = System.currentTimeMillis() + 60_000): Cookie =
        Cookie.Builder().name("library_session").value(value)
            .hostOnlyDomain(address.host).path("/seat").secure().httpOnly().expiresAt(expires).build()

    private fun assertCiphertext(key: String, secrets: List<String>) {
        val encoded = requireNotNull(preferences.getString(key, null))
        val bytes = Base64.decode(encoded, Base64.NO_WRAP)
        // Check the saved representation, rather than relying on the store's decryption path.
        assertTrue(bytes.size > 28)
        val binaryText = String(bytes, Charsets.UTF_8)
        for (secret in secrets) {
            assertFalse("Stored $key exposes plaintext", encoded.contains(secret))
            assertFalse("Decoded $key exposes plaintext", binaryText.contains(secret))
        }
    }
}

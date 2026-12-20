package cn.edu.bucea.library

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.system.Os
import android.system.OsConstants
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.WebView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cn.edu.bucea.library.data.*
import cn.edu.bucea.library.data.models.ReservationSelection
import cn.edu.bucea.library.ocr.DdddOcr
import cn.edu.bucea.library.ui.VpnAuthStep
import cn.edu.bucea.library.ui.WebVpnAuthBrowser
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * Optional checks only for the isolated debug app. No user data in instrumentation arguments,
 * bundled fixtures or logs. Test input is read once from an app-private FIFO, never a regular file.
 */
@RunWith(AndroidJUnit4::class)
class LiveWebVpnReadOnlyTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private fun requireOptIn(name: String) {
        assumeTrue("Opt in on the sandbox package only", context.packageName == "cn.edu.bucea.library.sandbox" &&
            InstrumentationRegistry.getArguments().getString(name) == "true")
    }

    @Test fun opensOfficialPortal() = runBlocking {
        requireOptIn("live_vpn_portal")
        val manual = SavedAccount("test", "0000", "", "", WebVpnCredentials("0000", ""), AccessRoute.WEB_VPN)
        assertTrue(openBrowser(manual, portalOnly = true).isEmpty())
    }

    @Test fun verifiesMapSessionRestoresItAndStopsBeforeSubmission() = runBlocking<Unit> {
        requireOptIn("live_vpn_readonly")
        val filename = "vpn_test_" + UUID.randomUUID()
        val vault = AccountStore(object : ContextWrapper(context) {
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                require(name == "library_vault")
                return context.getSharedPreferences(filename, mode)
            }
        })
        try {
            val pipe = File(context.cacheDir, "vpn-test-input")
            check(OsConstants.S_ISFIFO(Os.lstat(pipe.path).st_mode)) { "Expected a private test input pipe" }
            val credentials = pipe.bufferedReader().use {
                WebVpnCredentials(requireNotNull(it.readLine()), requireNotNull(it.readLine()))
            }
            check(pipe.delete())
            vault.route = AccessRoute.WEB_VPN
            // The actual password is only used by this foreground login, never persisted by this test.
            val account = vault.prepareVpn(credentials.username, credentials.username, "", "只读验证")
            val cookies = openBrowser(account.copy(vpn = credentials), portalOnly = false)
            DdddOcr(context).use { ocr ->
                val repo = LibraryRepository(vault, ocr)
                assertNotNull("Map identity was not confirmed", repo.verifyVpn(account, cookies, newBinding = true))
                WebVpnSessions.release()
                assertNotNull("Native session did not restore", repo.restore(account))
                val map = NativeMapRepository(repo)
                val options = map.options(account)
                val date = options.dates.last().value
                val building = options.buildings.first().value
                val floor = map.floors(account, building).first().value
                val rooms = map.rooms(account, date, building, floor)
                assertFalse("School requires additional verification", rooms.verificationRequired)
                val grid = map.layout(account, rooms.rooms.first(), date)
                val seat = grid.cells.firstNotNullOfOrNull { it.seat?.takeIf { s -> s.available && !it.localOnly } }
                assertNotNull("No remote seats available in the first room", seat)
                val functions = LibraryFunctionsRepository(repo::request) { _, _, _ -> error("Writes disabled") }
                val starts = functions.startTimes(account, requireNotNull(seat).id, date)
                val start = starts.options.first { it.value.toIntOrNull() != null }
                val ends = functions.endTimes(account, seat.id, date, start.value)
                val end = ends.options.first { (it.value.toIntOrNull() ?: -1) > start.value.toInt() }
                val form = functions.prepareReservation(account, ReservationSelection(date, seat, start, end))
                assertEquals(AccessRoute.WEB_VPN, form.route)
                assertTrue(form.actionPath in setOf("/apiExtend/resSpecial", "/selfRes"))
                assertTrue(!form.fields["SYNCHRONIZER_TOKEN"].isNullOrEmpty())
                assertEquals("/self", LibraryHtml.schoolPath(form.fields["SYNCHRONIZER_URI"].orEmpty()))
                functions.history(account)
                // There is intentionally no call to reserve, cancel, check in or any seat action.
            }
        } finally {
            WebVpnSessions.release()
            context.deleteSharedPreferences(filename)
        }
    }

    private suspend fun openBrowser(account: SavedAccount, portalOnly: Boolean): String {
        val result = CompletableDeferred<String>()
        val scope = CoroutineScope(Dispatchers.Main.immediate)
        val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as MainActivity
        val ocr = DdddOcr(context)
        val steps = mutableListOf<VpnAuthStep>()
        val auth = WebVpnAuthBrowser(WebVpnSignIn(account, true), scope, ocr::recognize,
            report = { step, host ->
                steps.add(step)
                if (step.manual) {
                    if (portalOnly && host == WebVpnPolicy.SSO_HOST) result.complete("")
                    else result.completeExceptionally(AssertionError("Interactive verification required at $host ($steps)"))
                }
            },
            onMap = { result.complete(it) },
            onError = { result.completeExceptionally(AssertionError("$it ($steps)")) },
        )
        var browser: WebView? = null
        return try {
            instrumentation.runOnMainSync {
                activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                browser = auth.create(activity).apply { alpha = 0f }
                activity.addContentView(browser, ViewGroup.LayoutParams(-1, -1))
            }
            val session = withTimeout(55_000) { result.await() }
            if (portalOnly) {
                val bytes = withContext(Dispatchers.Main) {
                    val view = requireNotNull(browser)
                    val current = requireNotNull(view.url)
                    assertTrue("Unexpected login route", WebVpnPolicy.isSchoolSignIn(requireNotNull(WebVpnPolicy.authUrl(current))))
                    auth.readLoginImage(view, current)
                }
                assertNotNull("No first-party login image found", bytes)
                assertTrue("No four-digit recognition result", ocr.recognize(requireNotNull(bytes)).trim().matches(Regex("[0-9]{4}")))
            }
            session
        } finally {
            instrumentation.runOnMainSync {
                browser?.let { (it.parent as? ViewGroup)?.removeView(it) }
                auth.close()
                scope.cancel()
                activity.finish()
            }
            ocr.close()
        }
    }
}

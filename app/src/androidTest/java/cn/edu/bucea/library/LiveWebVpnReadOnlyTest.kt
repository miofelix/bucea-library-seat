package cn.edu.bucea.library

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.system.Os
import android.system.OsConstants
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.webkit.WebView
import androidx.activity.compose.setContent
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cn.edu.bucea.library.data.*
import cn.edu.bucea.library.data.models.ReservationSelection
import cn.edu.bucea.library.data.models.SeatQuery
import cn.edu.bucea.library.ocr.DdddOcr
import cn.edu.bucea.library.ui.HubSection
import cn.edu.bucea.library.ui.LibraryTheme
import cn.edu.bucea.library.ui.NativeReservationDialog
import cn.edu.bucea.library.ui.NativeSeat
import cn.edu.bucea.library.ui.SeatSearchState
import cn.edu.bucea.library.ui.SeatSelectionScreen
import cn.edu.bucea.library.ui.VpnAuthStep
import cn.edu.bucea.library.ui.WebVpnAuthBrowser
import cn.edu.bucea.library.ui.reservationMapTarget
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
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

    private fun unusedSandbox() = context.packageName == "cn.edu.bucea.library.sandbox.instrumented" &&
        AccountStore(context).accounts().isEmpty() && AccountStore(context).activeAccountId == null

    private fun requireOptIn(name: String) {
        assumeTrue("Opt in on an unused test package only", InstrumentationRegistry.getArguments().getString(name) == "true" &&
            unusedSandbox())
    }

    private fun readOnce(): WebVpnCredentials {
        val pipe = File(context.cacheDir, "vpn-test-input")
        check(OsConstants.S_ISFIFO(Os.lstat(pipe.path).st_mode)) { "Expected a private test input pipe" }
        return pipe.bufferedReader().use {
            check(pipe.delete())
            WebVpnCredentials(requireNotNull(it.readLine()), requireNotNull(it.readLine()))
        }
    }

    @Test fun opensOfficialPortal() = runBlocking {
        requireOptIn("live_vpn_portal")
        val manual = SavedAccount("test", "0000", "", "", WebVpnCredentials("0000", ""), AccessRoute.WEB_VPN)
        withBrowser(manual, portalOnly = true) { session, _ -> assertTrue(session.isEmpty()) }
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
            val credentials = readOnce()
            vault.route = AccessRoute.WEB_VPN
            // The actual password is only used by this foreground login, never persisted by this test.
            val account = vault.prepareVpn(credentials.username, "", "只读验证")
            withBrowser(account.copy(vpn = credentials), portalOnly = false) { cookies, ocr ->
                val repo = LibraryRepository(vault, ocr)
                assertNotNull("Map identity was not confirmed", repo.verifyVpn(account, cookies, newBinding = true))
                WebVpnSessions.release()
                val overview = requireNotNull(repo.restore(account)) { "Native session did not restore" }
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
                checkReservationActions(repo, account, map, functions)
                checkSharedReads(functions, account)
                checkRegionMetrics(repo, account, overview)
                // There is intentionally no call to reserve, cancel, check in or any seat action.
            }
        } finally {
            WebVpnSessions.release()
            context.deleteSharedPreferences(filename)
        }
    }

    /** Read existing reservations only. A missing pending reservation must never create a booking. */
    private suspend fun checkReservationActions(repo: LibraryRepository, account: SavedAccount,
        map: NativeMapRepository, functions: LibraryFunctionsRepository) {
        val history = functions.history(account)
        val pending = history.items.firstOrNull(CurrentReservationDetails::isAwaitingCheckIn)
        if (pending == null) {
            android.util.Log.i("ReadOnly", "No pending reservation to check")
            return
        }
        val page = LibraryHtml.parse(repo.request(account, "/history?type=SEAT"))
        val form = page.select(".myReserveList form, #myReserveList form").singleOrNull {
            it.selectFirst("input[name=id]")?.attr("value") == pending.reservationId &&
                it.attr("action").endsWith("/reservation/cancel")
        }
        if (form != null) assertTrue("School form was not recognized",
            pending.cancelPath == WebVpnPolicy.CANCEL_PATH && pending.cancelMethod == "POST")
        val target = requireNotNull(reservationMapTarget(pending.details, pending.schedule)) { "Missing target" }
        val state = try { map.loadReservation(account, target) }
            catch (_: IllegalStateException) { throw AssertionError("Failed to match the reservation to its layout") }
        assertTrue("Expected one focused seat in the booked room", !state.focusSeatId.isNullOrBlank() &&
            state.focusSeatLabel == target.seatLabel && state.filters["onDate"] == target.date)
        android.util.Log.i("ReadOnly", "pending=true cancelForm=${form != null} reservationFocus=true")
    }

    private suspend fun checkRegionMetrics(repo: LibraryRepository, account: SavedAccount, overview: LibraryOverview) {
        val areas = RegionOverviewRepository(repo).load(account)
        if (!areas.discoveryComplete || areas.error != null) return
        val counts = areas.regions.map { requireNotNull(it.counts) }
        val stats = LibraryUiState(authenticated = true, overview = overview).homeOverview(areas, areas.date)
        val reported = listOf(overview.available, overview.inUse, overview.awaitingSignIn)
        if (reported.all { it == null } && counts.all { it.unknown == 0 }) {
            assertTrue("Complete regions did not produce overview totals", stats.fromRegions)
            assertEquals(counts.sumOf { it.free }, stats.free)
            assertEquals(counts.sumOf { it.inUse }, stats.inUse)
            assertEquals(counts.sumOf { it.reserved }, stats.reserved)
        }
    }

    /** Exercise the same read paths as the campus UI, without printing user data or page content. */
    private suspend fun checkSharedReads(functions: LibraryFunctionsRepository, account: SavedAccount) {
        val options = functions.options(account)
        val building = options.buildings.first { it.value != "null" }
        val room = functions.rooms(account, building.value).first { it.value != "null" }
        val matches = functions.search(account, SeatQuery(options.dates.last().value,
            building = building.value, room = room.value))
        assertFalse("The school requested additional verification", matches.verificationRequired)
        assertTrue("Expected a readable search result", matches.seats.isNotEmpty() || matches.message.isNotBlank())
        val status = functions.userState(account)
        assertTrue("Expected a read-only reservation status", status.status.isNotBlank() && status.actions.isEmpty())
        functions.frequentSeats(account)
        val violations = functions.violations(account)
        assertTrue("No cross-route actions on records", violations.items.all { it.cancelPath == null })
    }

    /** End-to-end Compose handoff. Runs only in an unused sandbox and selects no mutation control. */
    @Test fun nativeAppSignsInOpensLayoutReadsTimesAndRestoresWithoutAPassword() = runBlocking<Unit> {
        requireOptIn("live_vpn_app")
        val store = AccountStore(context)
        assumeTrue("Use a fresh sandbox without personal accounts", store.accounts().isEmpty() && store.activeAccountId == null)
        val previousRoute = store.route
        val fixtureLabel = "只读验证-" + UUID.randomUUID().toString().take(8)
        var activity: MainActivity? = null
        fun launchApp(): MainActivity {
            val next = instrumentation.startActivitySync(Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as MainActivity
            instrumentation.runOnMainSync { next.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) }
            activity = next
            return next
        }
        fun finishApp() {
            instrumentation.runOnMainSync { activity?.finish() }
            instrumentation.waitForIdleSync()
            activity = null
        }
        try {
            val current = launchApp()
            val login = readOnce()
            val main = withContext(Dispatchers.Main) { ViewModelProvider(current)[MainViewModel::class.java] }
            val map = withContext(Dispatchers.Main) { ViewModelProvider(current)[NativeMapViewModel::class.java] }
            val features = withContext(Dispatchers.Main) { ViewModelProvider(current)[LibraryFeatureViewModel::class.java] }
            val regions = withContext(Dispatchers.Main) { ViewModelProvider(current)[RegionOverviewViewModel::class.java] }
            withTimeout(25_000) { main.state.first { it.canChooseRoute } }
            val signIn = withContext(Dispatchers.Main) {
                main.setRoute(AccessRoute.WEB_VPN)
                if (main.state.value.loginPrompt == null) main.login()
                assertEquals(AccessRoute.WEB_VPN, main.state.value.loginPrompt)
                main.submitLogin(login.username, login.password, fixtureLabel, rememberPassword = false)
                requireNotNull(main.vpnSignIn.value)
            }
            val signedIn = withTimeoutOrNull(65_000) {
                main.state.first { it.authenticated || (!it.busy && main.vpnSignIn.value == null) }
            } ?: main.state.value
            assertTrue("Official login did not complete (attempted=${signIn.attempted}, librarySSO=${signIn.selectedSso}, " +
                "interactive=${signIn.manualSso}, timeout=${"超时" in signedIn.status})", signedIn.authenticated && signedIn.viaVpn)
            val stored = store.accounts().single()
            assertTrue("Unexpected identity or saved password", stored.username == login.username &&
                stored.vpn?.password == "" && stored.password.isEmpty())
            val first = withTimeout(40_000) { map.mapState.first { !it.loading && (it.rooms.isNotEmpty() || it.error != null) } }
            check(first.rooms.isNotEmpty()) { "Map did not supply any rooms" }
            val day = first.options.dates.last().value
            if (first.filters["onDate"] != day) withContext(Dispatchers.Main) { map.onFilter("onDate", day) }
            val rooms = withTimeout(25_000) { map.mapState.first { !it.loading && it.filters["onDate"] == day && it.rooms.isNotEmpty() } }
            withContext(Dispatchers.Main) { map.loadRoom(rooms.rooms.first().id) }
            val grid = withTimeout(25_000) { map.mapState.first { !it.loading && it.layout != null } }.layout!!
            val seat = grid.cells.firstNotNullOf { it.seat?.takeIf { seat -> seat.available && !it.localOnly } }
            withContext(Dispatchers.Main) { features.selectMappedSeat(seat, day) }
            val times = withTimeout(25_000) { features.search.first { !it.reservationBusy && it.selectedSeat != null } }
            val start = times.startOptions.first { it.value.toIntOrNull() != null }
            withContext(Dispatchers.Main) { features.selectStart(start.value) }
            val ends = withTimeout(25_000) { features.search.first { !it.reservationBusy && it.endOptions.isNotEmpty() } }
            withContext(Dispatchers.Main) {
                features.selectEnd(ends.endOptions.first { (it.value.toIntOrNull() ?: -1) > start.value.toInt() }.value)
            }
            visible("选择可用时段")
            assertTrue("Native time picker is incomplete", features.search.value.selectedEnd != null)
            // No call to confirmReservation and no interaction with any submit button.
            withContext(Dispatchers.Main) { features.dismissReservation() }
            clickNavigation("自选座位")
            val options = withTimeout(25_000) { features.search.first { !it.loading && (it.options.isNotEmpty() || it.error != null) } }
            assertTrue("Search dates missing", options.options["onDate"].orEmpty().isNotEmpty())
            val building = options.options.getValue("building").first { it.value != "null" }.value
            withContext(Dispatchers.Main) { features.setFilter("building", building) }
            val filters = withTimeout(25_000) { features.search.first { !it.roomsLoading && it.filters["building"] == building } }
            val room = filters.options.getValue("room").first { it.value != "null" }.value
            withContext(Dispatchers.Main) {
                features.setFilter("room", room)
                features.searchSeats()
            }
            val search = withTimeout(40_000) { features.search.first { !it.loading && it.hasSearched } }
            assertTrue("Self search could not read a room", search.error == null && search.resultsComplete)
            clickNavigation("我的")
            visible("我的图书馆")
            visible("我的预约")
            val hub = withTimeout(25_000) { features.hub.first { !it.loading && (it.notice != null || it.records.isNotEmpty() || it.error != null) } }
            assertTrue("Native WebVPN history did not load safely", hub.error == null && hub.actions.isEmpty() &&
                hub.records.filter { it.canCancel }.all { CurrentReservationDetails.isAwaitingCheckIn(it.status) })
            assertNull(store.vpnReview(stored.id))
            hub.currentReservation?.let { record ->
                val target = requireNotNull(reservationMapTarget(record.details, record.schedule)) { "Missing current location" }
                if (record.canCancel) {
                    // Inspect enabled state only. No cancellation action is in the navigation allowlist.
                    var button: AccessibilityNodeInfo? = visible("取消预约")
                    while (button != null && !button.isClickable) button = button.parent
                    assertTrue("Cancellation should be available independently of check-in", button?.isEnabled == true)
                }
                clickNavigation("查看座位位置")
                val located = withTimeout(30_000) {
                    map.mapState.first { it.reservationDate == target.date && !it.loading &&
                        (it.focusSeatId != null || it.error != null || it.verificationRequired) }
                }
                assertTrue("The map should focus the exact reservation", located.focusSeatId != null &&
                    located.focusSeatLabel == target.seatLabel && located.filters["onDate"] == target.date)
                android.util.Log.i("ReadOnly", "currentFocus=true cancelEnabled=${record.canCancel} restricted=${hub.requiresLibraryWifi}")
                clickNavigation("我的")
                visible("我的预约")
                withTimeout(25_000) { features.hub.first { !it.loading } }
            }
            for ((tab, section) in listOf("收藏座位" to HubSection.FAVORITES, "常用座位" to HubSection.FREQUENT,
                "违约记录" to HubSection.VIOLATIONS)) {
                clickNavigation(tab)
                val result = withTimeout(25_000) { features.hub.first { it.section == section && !it.loading } }
                assertTrue("Read-only section failed: $tab", result.error == null && result.records.none { it.canCancel })
            }
            withContext(Dispatchers.Main) { main.setRoute(AccessRoute.CAMPUS) }
            assertEquals(AccessRoute.CAMPUS, main.state.value.loginPrompt)
            visible("登录图书馆")
            withContext(Dispatchers.Main) { main.dismissLogin() }
            assertTrue("Cancelling must preserve the active connection", main.state.value.authenticated &&
                main.state.value.viaVpn && store.route == AccessRoute.WEB_VPN && main.state.value.activeAccountId == stored.id)
            visible("违约记录")
            assertEquals(HubSection.VIOLATIONS, features.hub.value.section)
            clickNavigation("首页")
            visible("当前馆内概况")
            val areas = withTimeout(120_000) {
                regions.state.first { it.date.isNotBlank() && !it.loading && (it.discoveryComplete || it.error != null) }
            }
            val stats = signedIn.homeOverview(areas, areas.date)
            val todayOffered = first.options.dates.any { it.value == areas.date }
            android.util.Log.i("ReadOnly", "home todayOffered=$todayOffered discovery=${areas.discoveryComplete} " +
                "regions=${areas.regions.count { it.counts != null }}/${areas.totalRegions} complete=${areas.error == null} " +
                "unknown=${areas.regions.sumOf { it.counts?.unknown ?: 0 }} totals=${stats.fromRegions}")
            if (todayOffered) assertTrue("Expected readable regions", areas.regions.any { it.counts != null })
            if (todayOffered && areas.error == null && areas.regions.all { it.counts?.unknown == 0 })
                assertNotNull("Complete regions should display seat numbers", stats.free)
            if (stats.fromRegions) visible("按今日各区域汇总，未计入仅限现场的座位。")
            assertNull(store.vpnReview(stored.id))
            finishApp()
            WebVpnSessions.release()
            val fresh = launchApp()
            val restored = withContext(Dispatchers.Main) { ViewModelProvider(fresh)[MainViewModel::class.java] }
            val reopened = withTimeout(35_000) { restored.state.first { it.authenticated } }
            assertTrue("An encrypted session must restore the same account", reopened.viaVpn &&
                reopened.activeAccountId == stored.id && restored.vpnSignIn.value == null)
            visible("布局选座")
        } finally {
            finishApp()
            WebVpnSessions.release()
            store.accounts().singleOrNull { it.label == fixtureLabel }?.let { store.delete(it.id) }
            if (store.accounts().isEmpty()) store.route = previousRoute
        }
    }

    @Test fun findsTimeSheetAndDestinationInSecureComposeWindows() = runBlocking<Unit> {
        assumeTrue(unusedSandbox())
        val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as MainActivity
        val open = mutableStateOf(true)
        try {
            instrumentation.runOnMainSync {
                activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                activity.setContent {
                    LibraryTheme(AppThemeColor.BUCEA_PURPLE) {
                        SeatSelectionScreen(true, {}, {}, searchContent = {}, layoutContent = {
                            TextButton(onClick = {}) { Text("我的") }
                            if (open.value) NativeReservationDialog(SeatSearchState(),
                                NativeSeat("123", "013", "测试区域"), {}, {}, { error("No submission") }, {}, {}, {})
                        })
                    }
                }
            }
            visible("选择可用时段")
            instrumentation.runOnMainSync { open.value = false }
            visible("我的")
            visible("布局选座")
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    private suspend fun clickNavigation(label: String) {
        require(label in setOf("首页", "自选座位", "我的", "收藏座位", "常用座位", "违约记录", "查看座位位置"))
        instrumentation.waitForIdleSync()
        var parent: AccessibilityNodeInfo? = visible(label)
        while (parent != null && !parent.isClickable) parent = parent.parent
        check(parent?.packageName?.toString() == context.packageName && parent.isEnabled &&
            parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)) { "Cannot open $label" }
    }

    private suspend fun visible(label: String): AccessibilityNodeInfo {
        val automation = instrumentation.uiAutomation
        // Compose uses virtual nodes. Android's findAccessibilityNodeInfosByText does not reliably
        // traverse them. Inspect only this test app, never log the window or account text.
        fun find(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            if (node.packageName?.toString() != context.packageName) return null
            if (node.isVisibleToUser && node.text?.toString()?.lines()?.any { it.trim() == label } == true) return node
            for (index in 0 until node.childCount) node.getChild(index)?.let { find(it) }?.let { return it }
            return null
        }
        return withTimeoutOrNull(10_000) {
            var found: AccessibilityNodeInfo? = null
            while (found == null) {
                if (android.os.Build.VERSION.SDK_INT >= 33) automation.clearCache()
                found = automation.rootInActiveWindow?.let(::find)
                if (found == null) delay(150)
            }
            found
        } ?: throw AssertionError("Not visible in the sandbox: $label")
    }

    // Keep the isolated activity in front until native reads finish. On some devices a
    // background instrumentation process is frozen within seconds and loses open sockets.
    private suspend fun withBrowser(account: SavedAccount, portalOnly: Boolean,
        checkSession: suspend (String, DdddOcr) -> Unit) {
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
        try {
            instrumentation.runOnMainSync {
                activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                activity.setContent { LibraryTheme(AppThemeColor.BUCEA_PURPLE) { Text("正在进行只读验证…") } }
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
            checkSession(session, ocr)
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

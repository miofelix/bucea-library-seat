package cn.edu.bucea.library

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.lifecycle.ViewModelStore
import cn.edu.bucea.library.data.LibraryFunctionsRepository
import cn.edu.bucea.library.data.VpnLoginRequired
import cn.edu.bucea.library.data.WebVpnReview
import cn.edu.bucea.library.data.WebVpnPolicy
import cn.edu.bucea.library.data.models.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import cn.edu.bucea.library.data.AccountStore
import cn.edu.bucea.library.data.AccessRoute
import cn.edu.bucea.library.data.SessionCookieJar
import cn.edu.bucea.library.data.WebVpnSessions
import cn.edu.bucea.library.data.SeatFavoritesStore
import cn.edu.bucea.library.ui.HubSection
import cn.edu.bucea.library.ui.NativeSeat
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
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
        val linked = store.prepareVpn(campus.username, "vpn-password", "")
        assertEquals(campus.username, linked.vpn?.username)
        assertTrue(AccountStore(context).accounts().single().vpn == null)
        store.saveVpn(linked)
        assertEquals(campus.id, linked.id)
        assertEquals(campus.password, linked.password)
        val vpnOnly = store.prepareVpn("209999990024", "", "乙")
        assertEquals(vpnOnly.username, vpnOnly.vpn?.username)
        assertEquals(1, store.accounts().size)
        store.saveVpn(vpnOnly)
        assertFalse(vpnOnly.summary().hasLibraryPassword)
        val reopened = AccountStore(context)
        assertEquals(AccessRoute.WEB_VPN, reopened.route)
        assertEquals(2, reopened.accounts().size)
        val first = reopened.accounts().first { it.id == campus.id }
        assertEquals("vpn-password", first.vpn?.password)
        assertTrue(first.summary().hasWebVpn)
        assertFalse(first.toString().contains("password"))
        assertCiphertext("accounts", listOf(campus.username, vpnOnly.username, "campus-password", "vpn-password"))
        reopened.route = AccessRoute.CAMPUS
        val updated = reopened.save(vpnOnly.username, "campus-second", "乙")
        assertEquals(vpnOnly.id, updated.id)
        assertEquals(vpnOnly.username, updated.vpn?.username)
        assertEquals(AccessRoute.CAMPUS, updated.route)
    }

    @Test fun reviewIsEncryptedAccountScopedAndRemovedOnDelete() {
        val store = AccountStore(context)
        store.route = AccessRoute.WEB_VPN
        val a = store.prepareVpn("209999990030", "", "").also(store::saveVpn)
        val pending = WebVpnReview("2030-02-11", "SyntheticRoom", "038B", "10:00", "11:00")
        store.saveVpnReview(a.id, pending)
        assertCiphertext("review_vpn_${a.id}", listOf("SyntheticRoom", pending.date, pending.start))
        val b = store.prepareVpn("209999990031", "", "").also(store::saveVpn)
        assertNull(store.vpnReview(b.id))
        assertEquals(pending, AccountStore(context).vpnReview(a.id))
        assertTrue(runCatching { store.saveVpnReview(a.id, pending) }.isFailure)
        store.delete(a.id)
        assertNull(AccountStore(context).vpnReview(a.id))
    }

    @Test fun vpnUsesOneStudentNumberAndRejectsMismatchedNewCredentialsBeforeSaving() {
        val store = AccountStore(context)
        store.route = AccessRoute.WEB_VPN
        val candidate = store.prepareVpn("AB20301234", "sample", "")
        assertEquals(candidate.username, candidate.vpn?.username)
        val mismatched = candidate.copy(vpn = requireNotNull(candidate.vpn).copy(username = "AB20301235"))
        assertTrue(runCatching { store.saveVpn(mismatched) }.isFailure)
        assertTrue(store.accounts().isEmpty())
        assertNull(store.activeAccountId)
        store.saveVpn(candidate)
        val again = store.prepareVpn(candidate.username, "replacement", "")
        assertEquals(candidate.id, again.id)
        assertEquals(candidate, store.accounts().single())
    }

    @Test fun oneTimeLoginForASavedStudentNeverPromptsForAnotherUsernameOrChangesIdentityOnDismiss() = runBlocking<Unit> {
        withContext(Dispatchers.Main) {
            val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
            val store = AccountStore(context)
            store.route = AccessRoute.WEB_VPN
            val account = store.prepareVpn("209999990071", "", "测试同学").also(store::saveVpn)
            store.setSignedOut(account.id, true)
            val lifecycle = ViewModelStore()
            val vm = MainViewModel(app, store).also { lifecycle.put("one-time-sign-in", it) }
            try {
                vm.login()
                assertEquals(AccessRoute.WEB_VPN, vm.state.value.loginPrompt)
                assertEquals(account.username, vm.state.value.activeAccount?.username)
                vm.submitLogin("209999990072", "fake", "", false)
                assertNull(vm.vpnSignIn.value)
                assertEquals(account.id, store.activeAccountId)
                vm.dismissLogin()
                assertNull(vm.state.value.loginPrompt)
                assertTrue(store.isSignedOut(account.id))
                vm.login()
                vm.submitLogin(account.username, "fake", account.label, false)
                val request = requireNotNull(vm.vpnSignIn.value)
                assertEquals(account.id, request.account.id)
                assertEquals(account.username, request.account.vpn?.username)
                assertEquals("", request.accountToVerify().vpn?.password)
                vm.cancelVpnSignIn(request)
                assertEquals(account, store.accounts().single())
            } finally {
                lifecycle.clear()
            }
        }
    }

    @Test fun sharedEditorPassesTheSelectedStudentsCredentialsToTheRightLoginBeforeSaving() = runBlocking<Unit> {
        withContext(Dispatchers.Main) {
            val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
            val store = AccountStore(context)
            val other = store.save("209999990072", "library-secret", "乙")
            store.route = AccessRoute.WEB_VPN
            val active = store.prepareVpn("209999990073", "", "甲").also(store::saveVpn)
            store.setSignedOut(active.id, true)
            val lifecycle = ViewModelStore()
            val vm = MainViewModel(app, store).also { lifecycle.put("edit-another-account", it) }
            try {
                vm.saveCredentials(other.username, "school-secret", "乙", rememberPassword = true)
                val request = requireNotNull(vm.vpnSignIn.value)
                assertEquals(other.id, request.account.id)
                assertEquals(other.username, request.account.vpn?.username)
                assertEquals("school-secret", request.account.vpn?.password)
                assertEquals("library-secret", request.account.password)
                assertEquals(active.id, store.activeAccountId)
                vm.cancelVpnSignIn(request)
                val unchanged = store.accounts().single { it.id == other.id }
                assertNull(unchanged.vpn)
                assertEquals("library-secret", unchanged.password)
                assertEquals(active.id, store.activeAccountId)
            } finally {
                lifecycle.clear()
            }
        }
    }

    @Test fun webVpnLoginFailuresAndDeletionNeverSelectAnotherStudent() = runBlocking<Unit> {
        withContext(Dispatchers.Main) {
            val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
            val store = AccountStore(context)
            store.route = AccessRoute.WEB_VPN
            store.autoSwitch = true
            val first = store.prepareVpn("209999990033", "first-fake-password", "甲").also(store::saveVpn)
            val second = store.prepareVpn("209999990034", "second-fake-password", "乙").also(store::saveVpn)
            val lifecycle = ViewModelStore()
            // A foreground sign-in request is observed without rendering any WebView or contacting the school.
            val vm = MainViewModel(app, store).also { lifecycle.put("fake-vpn-owner", it) }
            try {
                val automatic = withTimeout(5_000) { vm.vpnSignIn.first { it != null }!! }
                assertEquals(second.id, automatic.account.id)
                vm.cancelVpnSignIn(automatic, "模拟认证失败")
                assertNull(vm.vpnSignIn.value)
                assertEquals(second.id, store.activeAccountId)
                vm.setAutoSwitch(false)
                assertTrue(store.autoSwitch)
                vm.deleteAccount(second.id)
                assertNull(store.activeAccountId)
                assertNull(vm.state.value.activeAccountId)
                assertNull(vm.vpnSignIn.value)
                assertEquals(first.id, vm.state.value.accounts.single().id)
                store.setSignedOut(first.id, true)
                vm.selectAccount(first.id)
                val explicit = requireNotNull(vm.vpnSignIn.value)
                assertEquals(first.id, explicit.account.id)
                vm.cancelVpnSignIn(explicit)
                vm.refresh()
                assertTrue(store.isSignedOut(first.id))
                assertNull(vm.vpnSignIn.value)
                assertFalse(vm.state.value.authenticated)
                assertTrue(vm.state.value.status.contains("已退出"))
            } finally { lifecycle.clear() }
        }
    }

    @Test fun offlineLogoutClearsBothRoutesForOnlyOneStudentAndPausesAutoLogin() = runBlocking<Unit> {
        withContext(Dispatchers.Main) {
            val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
            val store = AccountStore(context)
            val first = store.save("209999990035", "library-example", "甲")
            val second = store.save("209999990036", "library-other", "乙")
            store.route = AccessRoute.WEB_VPN
            store.saveVpn(store.prepareVpn(second.username, "second-fake-password", ""))
            store.saveVpn(store.prepareVpn(first.username, "first-fake-password", ""))
            store.setSignedOut(first.id, true)
            val lifecycle = ViewModelStore()
            val vm = MainViewModel(app, store).also { lifecycle.put("fake-logout", it) }
            try {
                // No activated WebVPN session. The real transport must refuse before network I/O.
                WebVpnSessions.release()
                store.setSignedOut(first.id, false)
                for (id in listOf(first.id, second.id)) {
                    store.saveCookies(id, "fake-campus")
                    store.saveCookies("vpn_$id", "fake-vpn")
                }
                vm.logout()
                withTimeout(5_000) { vm.state.first { !it.busy } }
                assertTrue(store.isSignedOut(first.id))
                assertFalse(store.isSignedOut(second.id))
                assertEquals("[]", store.cookies(first.id))
                assertEquals("[]", store.cookies("vpn_${first.id}"))
                assertEquals("fake-campus", store.cookies(second.id))
                assertEquals("fake-vpn", store.cookies("vpn_${second.id}"))
                assertEquals("first-fake-password", store.accounts().first { it.id == first.id }.vpn?.password)
                vm.refresh()
                assertNull(vm.vpnSignIn.value)
                assertEquals(first.id, store.activeAccountId)
            } finally { lifecycle.clear() }
        }
    }

    @Test fun bothRoutesShareFavoritesAndWebVpnCanUseEveryReadOnlySection() = runBlocking<Unit> {
        withContext(Dispatchers.Main) {
            val store = AccountStore(context)
            val original = store.save("209999990050", "synthetic", "甲")
            store.route = AccessRoute.WEB_VPN
            val account = store.prepareVpn(original.username, "", "").also(store::saveVpn)
            val date = "2030-06-12"
            val seat = """<li id="seat_12" class="free"><dt>038B</dt><dd>二层内环区</dd></li>"""
            val calls = mutableListOf<String>()
            val api = LibraryFunctionsRepository({ owner, path ->
                assertEquals(account.id, owner.id)
                val endpoint = path.substringBefore('?')
                calls += endpoint
                when (endpoint) {
                    "/self" -> """<input id="sysUsername" value="${account.username}">
                        <script>var userInfo = '{"currentReservationStatus":"RESERVE"}';</script>
                        <div id="options_onDate"><a value="$date">明天</a></div>"""
                    "/freeBook/ajaxSearch" -> org.json.JSONObject().put("seatStr", seat).toString()
                    "/freeBook/ajaxGetTime" -> """<a time="600">10:00</a>"""
                    "/freeBook/fav" -> """<ul id="favSeatList">$seat</ul>"""
                    "/user/violations" -> """<div class="myReserveList"><dl><dt>明天</dt><dd>已违约</dd></dl></div>"""
                    "/history" -> """<div class="myReserveList"><dl><dt>$date</dt><dd>位置：二层内环区 038B号座位</dd>
                        <dd><span class="normal">待签到</span><a href="/seat/reservation/cancel?id=19">取消</a></dd></dl></div>"""
                    else -> error("Unexpected endpoint $endpoint")
                }
            }, { _, _, _ -> error("No submissions in read-only sections") })
            val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
            val scope = ViewModelStore()
            val vm = LibraryFeatureViewModel(app, null, store, api).also { scope.put("shared", it) }
            try {
                vm.bindAccount(account.id, true)
                vm.loadSearch()
                vm.searchSeats()
                assertEquals("Search error: ${vm.search.value.error}, calls: $calls", 1, vm.search.value.seats.size)
                val result = vm.search.value.seats.single()
                assertEquals("038B", result.name)
                vm.toggleFavorite(result)
                assertEquals(setOf("12"), vm.favoriteSeatIds.value)
                vm.selectHubSection(HubSection.FAVORITES)
                val saved = vm.hub.value.favorites.single()
                assertTrue(saved.local)
                vm.prepareFavoriteBooking(saved)
                assertTrue(vm.selectFavoriteDate(saved, date))
                vm.rememberVpnSelection(NativeMapState())
                assertEquals("12", vm.vpnDraft?.seatId)
                assertNull(vm.vpnDraft?.roomId)
                vm.dismissReservation()
                vm.selectHubSection(HubSection.FREQUENT)
                assertFalse(vm.hub.value.favorites.single().local)
                vm.selectHubSection(HubSection.VIOLATIONS)
                assertTrue(vm.hub.value.records.single().details.contains("已违约"))
                vm.selectHubSection(HubSection.RESERVATIONS)
                assertEquals("RESERVE", vm.hub.value.currentStatus)
                assertTrue(vm.hub.value.actions.isEmpty())
                assertFalse(vm.hub.value.records.single().canCancel)
                assertTrue(calls.containsAll(listOf("/freeBook/ajaxSearch", "/user/violations", "/freeBook/fav", "/history")))
                store.route = AccessRoute.CAMPUS
                vm.bindAccount(original.id, true, HubSection.FAVORITES)
                assertEquals(HubSection.FAVORITES, vm.hub.value.section)
                assertTrue(vm.hub.value.records.isEmpty())
                assertEquals(setOf("12"), vm.favoriteSeatIds.value)
                assertNull(vm.vpnDraft)
                vm.removeFavorite(vm.hub.value.favorites.single())
                assertTrue(vm.favoriteSeatIds.value.isEmpty())
            } finally {
                scope.clear()
                SeatFavoritesStore(app).clear(account.id)
            }
        }
    }

    @Test fun webVpnCancellationUsesTheConfirmedRecordWhileWifiOnlyActionsStayDisabled() = runBlocking<Unit> {
        withContext(Dispatchers.Main) {
            val store = AccountStore(context).apply { route = AccessRoute.WEB_VPN }
            val account = store.prepareVpn("209999990051", "", "测试").also(store::saveVpn)
            val form = """<form action="/seat/reservation/cancel" method="post">
                <input type="hidden" name="SYNCHRONIZER_TOKEN" value="test-token">
                <input type="hidden" name="SYNCHRONIZER_URI" value="/seat/history">
                <input type="hidden" name="id" value="33"></form>"""
            var posts = 0
            var duplicate = true
            val api = LibraryFunctionsRepository({ owner, path ->
                assertEquals(account.id, owner.id)
                when (path) {
                    "/self" -> """<input id="sysUsername" value="${account.username}">
                        <script>var userInfo = '{"currentReservationStatus":"LOC_RESTRICT"}';</script>"""
                    "/history?type=SEAT" -> {
                        val row = """<dl><dt>明天 08:00 -- 10:00</dt>
                        <dd><a href="/seat/view?id=33&amp;type=SEAT">图书馆2层二层内环区003D号</a></dd>
                        ${if (posts == 0) form else ""}<a class="normal">${if (posts == 0) "已预约" else "已取消"}</a></dl>"""
                        """<div class="myReserveList">${if (duplicate) row + row else row}</div>"""
                    }
                    else -> error("Unexpected read $path")
                }
            }, { owner, path, fields ->
                assertEquals(account.id, owner.id)
                assertEquals(AccessRoute.WEB_VPN, owner.route)
                assertEquals("/reservation/cancel", path)
                assertEquals("33", fields["id"])
                posts++
                """{"status":"success"}"""
            })
            val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
            val scope = ViewModelStore()
            val vm = LibraryFeatureViewModel(app, null, store, api).also { scope.put("cancel", it) }
            try {
                vm.bindAccount(account.id, true)
                vm.refreshHub()
                assertFalse(vm.hub.value.records.single().canCancel)
                assertTrue(vm.hub.value.currentReservation?.canCancel != true)
                duplicate = false
                vm.refreshHub()
                val current = requireNotNull(vm.hub.value.currentReservation)
                assertTrue(current.canCancel)
                assertTrue(vm.hub.value.records.single().canCancel)
                assertTrue(vm.hub.value.requiresLibraryWifi)
                assertTrue(vm.hub.value.actions.isEmpty())
                var located: ReservationMapTarget? = null
                vm.locateRecord(current) { located = it }
                assertEquals("003D", located?.seatLabel)
                vm.cancelRecord(current.copy(title = "已失效的确认"))
                assertEquals(0, posts)
                vm.cancelRecord(current)
                assertEquals(1, posts)
                assertEquals("已取消", vm.hub.value.records.single().status)
                assertFalse(vm.hub.value.records.single().canCancel)
                assertNull(vm.hub.value.currentReservation)
                vm.cancelRecord(current)
                assertEquals(1, posts)
            } finally { scope.clear() }
        }
    }

    @Test fun vpnSelectionRechecksTimesAndRequiresAnotherExplicitConfirmationAfterRenewal() =
        runBookingFixture("renew")

    @Test fun vpnTimeoutSurvivesViewModelRecreationAndNeverReplaysThePost() =
        runBookingFixture("timeout")

    @Test fun vpnLoginPageAfterPostLeadsOnlyToHistory() = runBookingFixture("expired")

    @Test fun vpnGatewayErrorAfterPostRequiresHistoryInsteadOfRetry() = runBookingFixture("gateway")

    @Test fun vpnDuplicateHistoryPreventsASecondSubmission() = runBookingFixture("already")

    @Test fun vpnRepeatedMatchingRecordsAlsoPreventSubmission() = runBookingFixture("repeated")

    @Test fun favoriteTimeoutReturnsToHistoryAndSurvivesRecreationWithoutResubmission() =
        runBookingFixture("timeout", fromFavorites = true)

    @Test fun matchingHistoryFromFavoritesRestoresReservationSectionAndDoesNotPost() =
        runBookingFixture("already", fromFavorites = true)

    @Test fun vpnUnknownHistoryFormatPreventsBookingButRetainsTheChoice() = runBookingFixture("unknown-history")

    @Test fun vpnUnrecognizableHistoryRowsCannotAuthorizeSubmission() = runBookingFixture("invalid-rows")

    @Test fun anExplicitRefusalDoesNotGetReportedAsAnUncertainOrSuccessfulBooking() =
        runBookingFixture("refused")

    /** Real Android view model and vault, fully synthetic transport, no school network access. */
    private fun runBookingFixture(scenario: String, fromFavorites: Boolean = false) = runBlocking<Unit> {
        withContext(Dispatchers.Main) {
            val store = AccountStore(context)
            store.route = AccessRoute.WEB_VPN
            val account = store.prepareVpn("209999990032", "", "").also(store::saveVpn)
            val fake = requireNotNull(WebVpnSessions.candidate(store, account, "session=synthetic"))
            WebVpnSessions.activate(store, fake)
            val seat = LibrarySeat("123", "038B", "二层内环区", "空闲", true)
            val date = "2030-02-11"
            var posts = 0
            var starts = 0
            var historyReads = 0
            var failPreparation = scenario == "renew"
            val existing = """<dl><dt>$date</dt>
                <dd>时间：10:00 - 11:00</dd><dd>位置：二层内环区 038B号座位</dd>
                <dd><span class="normal">待签到</span></dd></dl>"""
            val actions = LibraryFunctionsRepository({ _, path ->
                when (path.substringBefore('?')) {
                    "/freeBook/ajaxGetTime" -> { starts++; """<a time="600">10:00</a>""" }
                    "/apiExtend/getEndTime" -> """<a time="660">11:00</a>"""
                    "/self" -> {
                        if (failPreparation) throw VpnLoginRequired()
                        """<input id="sysUsername" value="${account.username}">
                            <div id="options_onDate"><a value="$date">明天</a></div>
                            <form id="reserveForm" method="post" action="/seat/apiExtend/resSpecial">
                            <input type="hidden" name="SYNCHRONIZER_TOKEN" value="fake-one-use">
                            <input type="hidden" name="SYNCHRONIZER_URI" value="/seat/self"></form>"""
                    }
                    "/history" -> {
                        historyReads++
                        val rows = when (scenario) {
                            "unknown-history" -> "<article>不同的记录格式</article>"
                            "invalid-rows" -> "<dl><dd>无法读取，请稍后再试</dd></dl>"
                            "repeated" -> existing.repeat(2)
                            "already" -> existing
                            "renew" -> if (posts > 0) existing else ""
                            else -> ""
                        }
                        """<div class="myReserveList">$rows</div>"""
                    }
                    else -> error("Unexpected read")
                }
            }, { _, path, fields ->
                posts++
                assertEquals("/apiExtend/resSpecial", path)
                assertEquals("038B", store.vpnReview(account.id)?.seat)
                assertEquals("123", fields["seat"])
                when (scenario) {
                    "timeout" -> throw java.net.SocketTimeoutException()
                    "expired" -> """<form action="/seat/auth/signIn"></form>"""
                    "gateway" -> """<div class="errors">读取预约结果失败</div>"""
                    "refused" -> """<div class="errors">座位已被预约</div>"""
                    else -> "<p>预约成功</p>"
                }
            })
            val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
            val scope = ViewModelStore()
            fun viewModel() = LibraryFeatureViewModel(app, null, store, actions).also {
                scope.put("fake-vpn", it)
                it.bindAccount(account.id, true, if (fromFavorites) HubSection.FAVORITES else HubSection.RESERVATIONS)
            }
            try {
                var vm = viewModel()
                fun select() {
                    vm.selectMappedSeat(seat, date)
                    vm.selectStart("600")
                    vm.selectEnd("660")
                    assertEquals("660", vm.search.value.selectedEnd)
                }
                if (fromFavorites) {
                    assertEquals(HubSection.FAVORITES, vm.hub.value.section)
                    vm.toggleFavorite(NativeSeat(seat.id, seat.label, seat.room))
                    val item = vm.hub.value.favorites.single()
                    vm.prepareFavoriteBooking(item)
                    assertTrue(vm.selectFavoriteDate(item, date))
                    vm.selectStart("600")
                    vm.selectEnd("660")
                    assertEquals("660", vm.search.value.selectedEnd)
                } else select()
                assertEquals(0, posts)
                vm.confirmReservation()
                if (fromFavorites) assertEquals(HubSection.RESERVATIONS, vm.hub.value.section)
                if (scenario in setOf("already", "repeated", "unknown-history", "invalid-rows")) {
                    assertEquals(0, posts)
                    assertNull(store.vpnReview(account.id))
                    assertEquals(1, historyReads)
                    if (scenario == "already" || scenario == "repeated") {
                        assertTrue(vm.reviewRequested.value)
                        assertNull(vm.search.value.selectedSeat)
                    } else {
                        assertTrue(vm.search.value.error.orEmpty().contains("未提交预约"))
                        assertEquals("123", vm.search.value.selectedSeat?.id)
                    }
                    return@withContext
                }
                if (scenario == "refused") {
                    assertEquals(1, posts)
                    assertFalse(vm.reviewRequested.value)
                    assertEquals("座位已被预约", vm.search.value.status)
                    assertNull(store.vpnReview(account.id))
                    return@withContext
                }
                if (scenario == "renew") {
                    assertEquals(0, posts)
                    assertNull(store.vpnReview(account.id))
                    val layout = NativeRoomLayout("2", seat.room, 1, 1, listOf(NativeMapCell(0, 0, seat = seat)))
                    val map = NativeMapState(filters = mapOf("onDate" to date), layout = layout,
                        options = NativeMapOptions(dates = listOf(LibraryOption(date, date))))
                    vm.rememberVpnSelection(map)
                    vm.bindAccount(account.id, false)
                    val draft = requireNotNull(vm.vpnDraft)
                    vm.bindAccount(account.id, true)
                    failPreparation = false
                    vm.resumeVpnSelection(draft, map)
                    assertEquals("660", vm.search.value.selectedEnd)
                    assertTrue(starts >= 3)
                    assertEquals(0, posts)
                    vm.confirmReservation()
                }
                assertEquals(1, posts)
                assertTrue(vm.reviewRequested.value)
                assertNull(vm.search.value.selectedSeat)
                assertNull(vm.vpnDraft)
                vm.confirmReservation()
                assertEquals(1, posts)
                vm = viewModel()
                assertTrue(vm.reviewRequested.value)
                assertEquals(HubSection.RESERVATIONS, vm.hub.value.section)
                vm.reviewOpened()
                val previousReads = historyReads
                vm.refreshHub()
                assertEquals(previousReads + 1, historyReads)
                assertTrue(vm.hub.value.actions.isEmpty())
                if (scenario == "renew") {
                    assertTrue(vm.hub.value.reviewMessage.orEmpty().contains("核对成功"))
                    assertFalse(vm.hub.value.reviewReady)
                } else {
                    assertTrue(vm.hub.value.reviewReady)
                    assertTrue(vm.hub.value.reviewMessage.orEmpty().contains("待核对"))
                    select()
                    vm.confirmReservation()
                    assertTrue(vm.reviewRequested.value)
                    vm.reviewOpened()
                    vm.refreshHub()
                    vm.acknowledgeReview()
                }
                assertNull(store.vpnReview(account.id))
                assertEquals(1, posts)
            } finally {
                scope.clear()
                if (fromFavorites) SeatFavoritesStore(app).clear(account.id)
                WebVpnSessions.release()
            }
        }
    }

    @Test
    fun unverifiedCookiesAreNeverPersistedAndStaleResponsesCannotReviveExpiredSessions() {
        val store = AccountStore(context)
        store.route = AccessRoute.WEB_VPN
        val a = store.prepareVpn("209999990025", "vpn-password", "甲").also(store::saveVpn)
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
            val b = store.prepareVpn("209999990026", "", "乙").also(store::saveVpn)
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

    @Test fun rotatedOrDeletedParentDomainCookiesReplaceTheOriginalWebViewCopy() {
        val store = AccountStore(context)
        store.route = AccessRoute.WEB_VPN
        val student = store.prepareVpn("209999990037", "", "").also(store::saveVpn)
        val map = WebVpnPolicy.MAP.toHttpUrl()
        val candidate = requireNotNull(WebVpnSessions.candidate(store, student, "vpn=initial"))
        try {
            WebVpnSessions.activate(store, candidate)
            val rotated = requireNotNull(Cookie.parse(map, "vpn=fresh; Domain=door.bucea.edu.cn; Path=/"))
            candidate.jar.saveFromResponse(map, listOf(rotated))
            val pinned = candidate.jar.loadForRequest(map).single()
            assertEquals("fresh", pinned.value)
            assertTrue(pinned.hostOnly && pinned.httpOnly && pinned.secure)
            assertTrue(candidate.jar.loadForRequest(WebVpnPolicy.PORTAL.toHttpUrl()).isEmpty())
            assertTrue(candidate.jar.loadForRequest(map.newBuilder().port(8443).build()).isEmpty())
            WebVpnSessions.release()
            val restored = requireNotNull(WebVpnSessions.candidate(store, student, null))
            WebVpnSessions.activate(store, restored)
            assertEquals("fresh", restored.jar.loadForRequest(map).single().value)
            restored.jar.saveFromResponse(map, listOf(requireNotNull(Cookie.parse(map,
                "vpn=expired; Domain=door.bucea.edu.cn; Path=/seat/; Max-Age=0"))))
            assertTrue(restored.jar.loadForRequest(map).isEmpty())
            assertNull(WebVpnSessions.candidate(store, student, null))
        } finally { WebVpnSessions.release() }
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

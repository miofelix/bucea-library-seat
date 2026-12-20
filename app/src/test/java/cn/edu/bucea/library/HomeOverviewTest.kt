package cn.edu.bucea.library

import cn.edu.bucea.library.data.AccessRoute
import cn.edu.bucea.library.data.models.RegionOverviewState
import cn.edu.bucea.library.data.models.RegionSeatCounts
import cn.edu.bucea.library.data.models.RegionSeatOverview
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeOverviewTest {
    private val today = "2030-01-01"
    private val user = LibraryUiState(authenticated = true, overviewStale = false)
    private val counts = RegionSeatCounts(14, free = 6, inUse = 2, reserved = 1, away = 2, unavailable = 1, localOnly = 2)
    private val first = RegionSeatOverview("r1", "北区", "b1", "馆舍", "1", "一层", today, counts, loading = false)
    private val second = first.copy(id = "r2", name = "南区")
    private val complete = RegionOverviewState(date = today, regions = listOf(first, second),
        completedRegions = 2, totalRegions = 2, discoveryComplete = true)

    @Test fun identicalInputsProduceIdenticalMetricsWithBothConnections() {
        AccessRoute.entries.forEach { route ->
            val signedIn = user.copy(route = route)
            assertEquals(HomeOverview(12, 4, 2, fromRegions = true), signedIn.homeOverview(complete, today))
            val partial = signedIn.copy(overview = LibraryOverview(available = 0, awaitingSignIn = 7), overviewStale = true)
            assertEquals(HomeOverview(0, null, 7, stale = true), partial.homeOverview(complete, today))
        }
    }

    @Test fun noPublicNumbersAreInferredFromStalePartialOrInvalidAreas() {
        fun altered(secondRoom: RegionSeatOverview) = complete.copy(regions = listOf(first, secondRoom))
        listOf(
            complete.copy(date = "2029-12-31"), complete.copy(stale = true), complete.copy(loading = true),
            complete.copy(discoveryErrors = listOf("offline")), complete.copy(error = "missing"),
            complete.copy(verificationRequired = true), complete.copy(discoveryComplete = false),
            complete.copy(completedRegions = 1), complete.copy(totalRegions = 3), altered(first),
            altered(second.copy(counts = null)), altered(second.copy(stale = true)), altered(second.copy(loading = true)),
            altered(second.copy(date = "2030-01-02")), altered(second.copy(error = "missing")),
            altered(second.copy(counts = counts.copy(free = -1, inUse = 9))),
            altered(second.copy(counts = counts.copy(total = 13))),
            altered(second.copy(counts = counts.copy(unknown = 1, free = 5))),
            altered(second.copy(counts = RegionSeatCounts(Int.MAX_VALUE, free = Int.MAX_VALUE))),
        ).forEach {
            val metrics = user.homeOverview(it, today)
            assertNull(metrics.free)
            assertNull(metrics.inUse)
            assertNull(metrics.reserved)
            assertFalse(metrics.fromRegions)
        }
        assertTrue(user.homeOverview(complete.copy(loading = true), today).loading)
        assertNull(user.copy(authenticated = false).homeOverview(complete, today).free)
    }

    @Test fun connectionSettingsOnlyAskForMissingCredentials() {
        val campus = AccountSummary("1", "201001", "同学")
        val vpn = campus.copy(hasWebVpn = true, hasLibraryPassword = false)
        val selected = user.copy(activeAccountId = campus.id, accounts = listOf(campus))
        assertTrue(selected.needsCredentials(AccessRoute.WEB_VPN))
        assertFalse(selected.needsCredentials(AccessRoute.CAMPUS))
        assertTrue(selected.copy(accounts = listOf(vpn)).needsCredentials(AccessRoute.CAMPUS))
        assertFalse(selected.copy(accounts = listOf(vpn)).needsCredentials(AccessRoute.WEB_VPN))
        assertFalse(selected.copy(activeAccountId = null).needsCredentials(AccessRoute.WEB_VPN))
        assertTrue(LibraryUiState().needsCredentials(AccessRoute.WEB_VPN))
        assertFalse(selected.copy(loginPrompt = AccessRoute.WEB_VPN).canChooseRoute)
        assertFalse(selected.copy(busy = true).canChooseRoute)
        assertTrue(LibraryUiState(busy = true, campusAccess = CampusAccess.CHECKING).canChooseRoute)
    }
}

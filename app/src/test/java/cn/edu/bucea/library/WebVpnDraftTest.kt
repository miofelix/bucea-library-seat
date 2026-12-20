package cn.edu.bucea.library

import cn.edu.bucea.library.data.*
import cn.edu.bucea.library.data.models.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WebVpnDraftTest {
    private val account = SavedAccount("one", "20201234", "", "", WebVpnCredentials("school", ""), AccessRoute.WEB_VPN)
    private val draft = WebVpnDraft("one", "2030-02-10", "2", "二层", "123", "001A", "600", "660")
    private val seat = LibrarySeat("123", "001A", "二层", "空闲", true)
    private val cell = NativeMapCell(0, 0, seat = seat)
    private val room = NativeRoomLayout("2", "二层", 1, 1, listOf(cell))
    private val map = NativeMapState(options = NativeMapOptions(dates = listOf(LibraryOption(draft.date, draft.date))),
        filters = mapOf("onDate" to draft.date), layout = room)

    @Test fun onlyAnUnchangedRemoteSeatAndAuthenticatedOwnerCanRestoreADraft() {
        assertEquals(seat, draft.recheck(account, map))
        assertNull(draft.recheck(account.copy(id = "two"), map))
        assertNull(draft.recheck(account.copy(route = AccessRoute.CAMPUS), map))
        assertNull(draft.recheck(account, map.copy(layout = null)))
        assertNull(draft.recheck(account, map.copy(options = NativeMapOptions())))
        assertNull(draft.recheck(account, map.copy(filters = mapOf("onDate" to "2030-02-11"))))
        assertNull(draft.recheck(account, map.copy(verificationRequired = true)))
        assertNull(draft.recheck(account, map.copy(error = "expired")))
        for (different in listOf(room.copy(roomName = "一层"), room.copy(roomId = "3"),
            room.copy(cells = listOf(cell, cell)), room.copy(cells = listOf(cell.copy(localOnly = true))),
            room.copy(cells = listOf(cell.copy(seat = seat.copy(available = false)))),
            room.copy(cells = listOf(cell.copy(seat = seat.copy(label = "001B")))),
            room.copy(cells = listOf(cell.copy(seat = seat.copy(id = "456")))))) {
            assertNull(draft.recheck(account, map.copy(layout = different)))
        }
    }

    @Test fun aSearchOrFavoriteDraftRequiresAUniqueRoomAndTheSameOnlineSeat() {
        val searchDraft = draft.copy(roomId = null, room = "大兴图书馆 二层")
        val regions = listOf(NativeMapRoom("1", "一层"), NativeMapRoom("2", "二层"))
        assertEquals(seat, searchDraft.recheck(account, map.copy(rooms = regions)))
        assertNull(searchDraft.recheck(account, map.copy(rooms = regions + NativeMapRoom("3", "二层"))))
        assertNull(searchDraft.recheck(account, map.copy(rooms = listOf(NativeMapRoom("3", "二层")))))
        assertNull(searchDraft.recheck(account, map.copy(rooms = regions,
            layout = room.copy(cells = listOf(cell.copy(localOnly = true))))))
        assertNull(searchDraft.copy(room = "十二层").resolveRoom(regions))
    }

    @Test fun staleTimesAndVerificationResponsesCannotEnableConfirmation() {
        val starts = SeatTimes(listOf(LibraryOption("600", "10:00")))
        val ends = SeatTimes(listOf(LibraryOption("660", "11:00")))
        val start = draft.validStart(starts)
        assertEquals("600", start)
        assertEquals("660", draft.validEnd(start, ends))
        assertNull(draft.validStart(starts.copy(verificationRequired = true)))
        assertNull(draft.validStart(ends))
        assertNull(draft.validEnd(start, ends.copy(verificationRequired = true)))
        assertNull(draft.validEnd("500", ends))
        assertNull(draft.validEnd(null, ends))
        assertNull(draft.validEnd(start, starts))
    }

    @Test fun theCoordinatorReopensTheExactDayAndRoomWithOnlyFreshReads() = runTest {
        val paths = mutableListOf<String>()
        val seats = CompletableDeferred<Unit>()
        val repo = NativeMapRepository { _, path ->
            paths += path
            when (path.substringBefore('?')) {
                "/map" -> """<div class='date-item' data-date='2030-02-09'>昨天</div>
                    <div class='date-item' data-date='2030-02-10'>今天</div>"""
                "/mapBook/mapSummary" -> """[{"roomId":2,"roomName":"二层"}]"""
                "/mapBook/getSeatsByRoom" -> {
                    seats.await()
                    """<div id='viewer'><li id='seat_123' style='position:absolute;left:20px;top:20px;width:20px'>
                        <a local='false'><i class='idle'></i><div class='seat_name'>001A</div></a></li></div>"""
                }
                else -> error("Unexpected operation")
            }
        }
        val coordinator = NativeMapCoordinator(backgroundScope, { repo }, { account }, {}, { "Error" })
        coordinator.bindAccount(account.id, true)
        var selected: LibrarySeat? = null
        coordinator.reopen(draft) { selected = draft.recheck(account, it) }
        runCurrent()
        assertNull(selected)
        assertEquals(listOf("/map", "/mapBook/mapSummary?date=2030-02-10",
            "/mapBook/getSeatsByRoom?room=2&date=2030-02-10"), paths)
        seats.complete(Unit)
        runCurrent()
        assertEquals("001A", selected?.label)
        paths.clear()
        coordinator.reopen(draft.copy(date = "2030-02-08")) { assertNull(it.layout) }
        runCurrent()
        assertTrue(paths.none { it.contains("getSeatsByRoom") })
        paths.clear()
        coordinator.bindAccount("another", true)
        coordinator.reopen(draft) { fail("An unrelated account must not receive the draft") }
        runCurrent()
        assertTrue(paths.isEmpty())
        coordinator.close()
    }
}

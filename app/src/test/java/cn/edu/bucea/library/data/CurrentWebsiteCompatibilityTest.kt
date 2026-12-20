package cn.edu.bucea.library.data

import cn.edu.bucea.library.data.models.*
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class CurrentWebsiteCompatibilityTest {
    private val account = SavedAccount("id", "12345678", "synthetic", "test")
    private val day = "2030-01-15"
    private val map = """
        <div class='date-item active' data-date='2030-01-15'>2030-01-15</div>
        <div class='date-item' data-date='2030-01-16'>2030-01-16</div>
        <input id='onDate' value='2030-01-15'>
        <a class='roomBtn' id='room_1'><div class='roomTitle'>二层内环区</div></a>
    """.trimIndent()
    private val seats = """
        <div id='viewer'>
          <li id='seat_2755' style='position:absolute; left:160px; top:400px; width:30px'>
            <a title='座位空闲' local='false' data='FREE'><i class='idle'></i><div class='seat_name'>038B</div></a>
          </li>
          <li id='seat_3410' style='position:absolute; left:440px; top:320px; width:30px'>
            <a title='座位不可用' local='false' data='FREE'><i class='noUsre'></i><div class='seat_name'>039A</div></a>
          </li>
        </div>
    """.trimIndent()

    @Test fun currentMapProvidesDatesRoomsAndPositionedSeatStatuses() = runTest {
        val calls = mutableListOf<String>()
        val repository = NativeMapRepository { _, path ->
            calls += path
            when {
                path == "/map" || path.startsWith("/map?") -> map
                path.startsWith("/mapBook/mapSummary?") -> """[{"roomId":1,"roomName":"二层内环区","seatsTotal":292}]"""
                path.startsWith("/mapBook/getSeatsByRoom?") -> seats
                else -> error("Unexpected request $path")
            }
        }
        val options = repository.options(account)
        assertEquals(listOf(day, "2030-01-16"), options.dates.map { it.value })
        val building = options.buildings.single().value
        val floor = repository.floors(account, building).single().value
        val room = repository.rooms(account, day, building, floor).rooms.single()
        assertEquals("二层内环区", room.name)
        val layout = repository.layout(account, room, day)
        assertEquals(2, layout.cells.size)
        val free = layout.cells.single { it.seat?.id == "2755" }
        val unavailable = layout.cells.single { it.seat?.id == "3410" }
        assertTrue(free.seat!!.available)
        assertFalse(unavailable.seat!!.available)
        assertTrue(free.row > unavailable.row)
        assertTrue(free.column < unavailable.column)
        assertEquals(1, LibraryFunctionsRepository.parseMapSeats(LibraryHtml.parse(seats), room.name).count { it.available })
    }

    @Test fun currentReservationFormUsesTheValidatedServerAction() = runTest {
        var postPath: String? = null
        val repo = LibraryFunctionsRepository(request = { _, path ->
            assertEquals("/self", path)
            """<form id='reserveForm' method='post' action='/seat/apiExtend/resSpecial'>
                <input type='hidden' name='SYNCHRONIZER_TOKEN' value='test-token'>
                <input type='hidden' name='SYNCHRONIZER_URI' value='/seat/self'>
            </form>"""
        }, post = { _, path, _ -> postPath = path; "<p>预约成功</p>" })
        val selection = ReservationSelection(day, LibrarySeat("2755", "038B", "二层内环区", "座位空闲", true),
            LibraryOption("600", "10:00"), LibraryOption("660", "11:00"))
        val prepared = repo.prepareReservation(account, selection)
        assertEquals("/apiExtend/resSpecial", prepared.actionPath)
        repo.reserve(account, prepared)
        assertEquals("/apiExtend/resSpecial", postPath)
    }

    @Test fun vpnBookingDoesNotCrossRoutesOrResubmitAnUncertainWrite() = runTest {
        val vpn = account.copy(route = AccessRoute.WEB_VPN)
        var posts = 0
        val repo = LibraryFunctionsRepository(request = { _, path ->
            assertEquals("/self", path)
            """<input id="sysUsername" value="${vpn.username}">
                <form id="reserveForm" method="post" action="/seat/apiExtend/resSpecial">
                <input type="hidden" name="SYNCHRONIZER_TOKEN" value="one-use">
                <input type="hidden" name="SYNCHRONIZER_URI" value="/seat/self"></form>"""
        }, post = { _, path, fields ->
            posts++
            assertEquals("/apiExtend/resSpecial", path)
            assertEquals("/seat/self", fields["SYNCHRONIZER_URI"])
            throw java.net.SocketTimeoutException()
        })
        val selection = ReservationSelection(day, LibrarySeat("12", "A12", "阅览室", "座位空闲", true),
            LibraryOption("540", "09:00"), LibraryOption("600", "10:00"))
        val prepared = repo.prepareReservation(vpn, selection)
        assertTrue(runCatching { repo.reserve(account, prepared) }.exceptionOrNull() is IllegalArgumentException)
        assertEquals(0, posts)
        assertTrue(runCatching { repo.reserve(vpn, prepared) }.exceptionOrNull() is java.net.SocketTimeoutException)
        assertTrue(runCatching { repo.reserve(vpn, prepared) }.isFailure)
        assertEquals(1, posts)
    }
}

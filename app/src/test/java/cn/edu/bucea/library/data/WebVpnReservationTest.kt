package cn.edu.bucea.library.data

import cn.edu.bucea.library.data.models.*
import kotlinx.coroutines.test.runTest
import okhttp3.FormBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class WebVpnReservationTest {
    private val account = SavedAccount("example", "student1", "", "", WebVpnCredentials("sso", ""), AccessRoute.WEB_VPN)
    private val day = "2030-01-15"
    private val selection = ReservationSelection(day, LibrarySeat("12", "038B", "二层内环区", "空闲", true),
        LibraryOption("540", "09:00"), LibraryOption("600", "10:00"))
    private val form = """
        <input id="sysUsername" value="student1">
        <form id="reserveForm" method="post" action="/seat/apiExtend/resSpecial">
        <input type="hidden" name="SYNCHRONIZER_TOKEN" value="example-token">
        <input type="hidden" name="SYNCHRONIZER_URI" value="/seat/self"></form>"""
    private val active = LibraryHistoryItem("one", "预约", listOf("位置：大兴图书馆 二层内环区 038B号座位"), "待签到",
        schedule = ReservationSchedule(day, "09:00", "10:00"))

    @Test fun theTransportCannotSerializeTheSameSubmissionTwice() {
        val form = FormBody.Builder().add("date", day).add("seat", "12").build()
        val body = SingleSubmissionBody(form)
        assertTrue(body.isOneShot())
        assertEquals(form.contentType(), body.contentType())
        val wire = Buffer()
        body.writeTo(wire)
        assertEquals(form.contentLength(), wire.size)
        assertThrows(IOException::class.java) { body.writeTo(wire) }
        assertEquals("date=$day&seat=12", wire.readUtf8())
    }

    @Test fun onlyAnUnambiguousActiveHistoryEntryCanConfirmTheSpecificBooking() {
        val review = WebVpnReview.from(selection)
        assertTrue(review.confirmedBy(listOf(active)))
        assertTrue(review.confirmedBy(listOf(active.copy(details = listOf("位置：二层内环区", "座位号：038B")))))
        assertFalse(review.confirmedBy(listOf(active, active.copy(id = "two"))))
        assertFalse(review.confirmedBy(emptyList()))
        for (wrong in listOf(
            active.copy(status = "已取消"), active.copy(status = "结束使用"), active.copy(status = ""),
            active.copy(schedule = active.schedule.copy(date = "2030-01-16")),
            active.copy(schedule = active.schedule.copy(begin = "10:00")),
            active.copy(schedule = active.schedule.copy(end = "11:00")),
            active.copy(details = listOf("位置：二层内环区 038号座位")),
            active.copy(details = listOf("位置：二层内环区 1038B号座位")),
            active.copy(details = listOf("位置：十二层内环区 038B号座位")),
            active.copy(details = listOf("位置：二层内环区", "凭证号：038B")),
            active.copy(details = listOf("位置：二层内环区 038B号", "座位：023A")),
        )) assertFalse(review.confirmedBy(listOf(wrong)))
        assertFalse(WebVpnReview.from(selection.copy(start = LibraryOption("now", "现在"))).confirmedBy(listOf(active)))
    }

    @Test fun repeatedHistoryFloorMatchesOnlyTheBookedMapRoom() {
        val review = WebVpnReview.from(selection)
        val duplicateFloor = active.copy(details = listOf("图书馆2层二层内环区038B号"))
        assertTrue(review.confirmedBy(listOf(duplicateFloor)))
        assertTrue(review.alreadyListed(listOf(duplicateFloor)))
        for (room in listOf("图书馆2层三层内环区", "图书馆十二层内环区", "图书馆2层二层内环区东侧")) {
            assertFalse(review.alreadyListed(listOf(active.copy(details = listOf("$room 038B号")))))
        }
    }

    @Test fun blockingADuplicateDoesNotRequireAnUnambiguousReceipt() {
        val review = WebVpnReview.from(selection)
        val repeated = listOf(active, active.copy(id = "two"))
        assertTrue(review.alreadyListed(repeated))
        assertFalse(review.confirmedBy(repeated))
        val inUse = listOf(active.copy(status = "已签到"))
        assertTrue(review.alreadyListed(inUse))
        assertFalse(review.confirmedBy(inUse))
        assertTrue(review.copy(start = "现在").alreadyListed(listOf(active)))
        assertFalse(review.copy(start = "现在").confirmedBy(listOf(active)))
        assertFalse(review.alreadyListed(listOf(active.copy(status = "已取消"))))
        assertFalse(review.alreadyListed(listOf(active.copy(schedule = active.schedule.copy(end = "10:30")))))
        assertFalse(review.alreadyListed(listOf(active.copy(details = listOf("位置：二层内环区 039B号座位")))))
    }

    @Test fun aHistoryPageMustIdentifyEitherARecordOrAnEmptyList() = runTest {
        suspend fun history(html: String) = LibraryFunctionsRepository({ _, _ -> html },
            { _, _, _ -> error("No writes allowed") }).history(account)
        val empty = """<div class="myReserveList">暂无预约记录</div>"""
        assertTrue(history(empty).items.isEmpty())
        assertTrue(history("""<div id="myReserveList"><dl><dd><span class="normal">已取消</span></dd></dl></div>""").items.isNotEmpty())
        for (invalid in listOf(empty + empty, """<div class="myReserveList"><dl><dd>系统维护中</dd></dl></div>""",
            """<div class="myReserveList"><dl><dd>请稍后重试</dd></dl><dl><dd>时间：09:00 - 11:00</dd></dl></div>""")) {
            assertTrue(runCatching { history(invalid) }.exceptionOrNull() is LoginFailure)
        }
    }

    @Test fun anUnverifiedFormNeverReachesTheDispatchCallback() = runTest {
        for (bad in listOf(form.replace("student1", "student2"), form.replace("sysUsername", "other"),
            form.replace("/seat/self", "/seat/other"), form.replace("example-token", ""),
            form.replace("method=\"post\"", "method=\"get\""), form + form,
            form.replace("action=\"/seat", "action=\"https://invalid.example/seat"),
            form.replace("action=\"/seat", "action=\"${LibraryRepository.BASE_URL}"),
            form.replace("resSpecial", "resSpecial?target=/other"),
            form.replace("resSpecial", "resSpecial#different"))) {
            var sent = false
            val repo = LibraryFunctionsRepository({ _, _ -> bad }, { _, _, _ -> error("No writes allowed") })
            val failure = runCatching { repo.reserve(account, repo.prepareReservation(account, selection)) { sent = true } }
            assertTrue(failure.isFailure)
            assertFalse(sent)
        }
    }

    @Test fun absoluteBookingActionOnTheSelectedProxyIsAcceptedAsARelativePath() = runTest {
        val page = form.replace("action=\"/seat", "action=\"${WebVpnPolicy.BASE}")
        val repo = LibraryFunctionsRepository({ _, _ -> page }, { _, _, _ -> error("No writes allowed") })
        assertEquals("/apiExtend/resSpecial", repo.prepareReservation(account, selection).actionPath)
    }

    @Test fun aMockedSuccessfulSubmissionIsCheckedAgainstHistoryWithoutAnotherPost() = runTest {
        val actions = mutableListOf<String>()
        val repo = LibraryFunctionsRepository({ _, path ->
            actions.add(path)
            when (path) {
                "/self" -> form
                "/history?type=SEAT" -> """<div class="myReserveList"><dl><dt>$day</dt>
                    <dd>时间：09:00 - 10:00</dd><dd>位置：二层内环区 038B号座位</dd>
                    <dd><span class="normal">待签到</span></dd></dl></div>"""
                else -> error("Unexpected read")
            }
        }, { _, path, fields ->
            actions.add(path)
            assertEquals(listOf(day, "12", "540", "600"), listOf("date", "seat", "start", "end").map(fields::get))
            "<p>预约成功</p>"
        })
        val prepared = repo.prepareReservation(account, selection)
        val result = repo.reserve(account, prepared) { actions.add("before-dispatch") }
        assertTrue(result.success)
        assertFalse(result.outcomeUncertain)
        assertTrue(WebVpnReview.from(selection).confirmedBy(repo.history(account).items))
        assertEquals(listOf("/self", "before-dispatch", "/apiExtend/resSpecial", "/history?type=SEAT"), actions)
        assertTrue(runCatching { repo.reserve(account, prepared) { fail() } }.isFailure)
        assertEquals(4, actions.size)
    }

    @Test fun unexpectedHtmlCannotBeMistakenForSuccessOrAConfirmedRejection() {
        fun result(body: String) = LibraryFunctionsRepository.parseReservationResult(LibraryHtml.parse(body))
        assertTrue(result("<html><body>Please wait</body></html>").outcomeUncertain)
        assertTrue(result("<div id='msgBoxDIV'><span class='msg'>正在处理</span></div>").outcomeUncertain)
        assertTrue(result("<div class='errors'>读取预约结果失败，请稍后重试</div>").outcomeUncertain)
        assertTrue(result("<div class='alert-danger'>网关超时</div>").outcomeUncertain)
        assertTrue(result("<div id='msgBoxDIV'><span class='msg'>请求失败</span></div>").outcomeUncertain)
        assertTrue(result("<div class='error'>连接失败</div><p>预约成功</p>").outcomeUncertain)
        val refused = result("<div class='errors'>该座位已被预约</div>")
        assertFalse(refused.success)
        assertFalse(refused.outcomeUncertain)
    }

    @Test fun absoluteHistoryTargetsAreReducedToPathsOnTheSelectedOriginOnly() = runTest {
        fun record(host: String, route: AccessRoute): LibraryHistoryItem {
            val page = """<div class="myReserveList"><dl><dt>明天</dt><dd>
              <a href="$host/view?type=SEAT&amp;id=9876">038B</a></dd>
              <form action="$host/reservation/cancel" method="POST"><input name="id" value="9876"></form>
              <span class="normal">待签到</span></dl></div>"""
            return LibraryFunctionsRepository.parseHistory(LibraryHtml.parse(page), route = route).items.single()
        }
        val direct = record("http://10.1.20.7", AccessRoute.CAMPUS)
        assertEquals("/reservation/cancel", direct.cancelPath)
        assertEquals("/view?type=SEAT&id=9876", direct.detailPath)
        val proxy = record(WebVpnPolicy.BASE, AccessRoute.WEB_VPN)
        assertEquals(direct.detailPath, proxy.detailPath)
        assertEquals(direct.reservationId, proxy.reservationId)
        assertNull(proxy.cancelPath)
        assertNull(proxy.cancelMethod)
        // A form carrying only an ID is not enough to authorize a WebVPN mutation.
        val repo = LibraryFunctionsRepository({ _, _ -> fail("No valid action"); "" },
            { _, _, _ -> fail("Incomplete cancellation form"); "" })
        assertTrue(runCatching { repo.cancelHistory(account, proxy) }.exceptionOrNull() is IllegalArgumentException)
        for (host in listOf("http://10.1.20.7.invalid", "http://10.1.20.7:8000", "http://10.1.20.7@elsewhere.test",
            "http://10.1.20.7/other/..", "http://10.1.20.8", "https://example.org", WebVpnPolicy.BASE)) {
            val item = record(host, AccessRoute.CAMPUS)
            assertNull(item.detailPath)
            assertNull(item.cancelPath)
        }
        assertNull(record("http://10.1.20.7", AccessRoute.WEB_VPN).detailPath)
    }
}

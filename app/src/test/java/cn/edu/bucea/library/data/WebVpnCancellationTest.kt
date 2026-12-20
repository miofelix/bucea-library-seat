package cn.edu.bucea.library.data

import cn.edu.bucea.library.data.models.LibraryHistoryItem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class WebVpnCancellationTest {
    private val account = SavedAccount("fixture", "student", "", "", WebVpnCredentials("student", ""), AccessRoute.WEB_VPN)
    private val self = """<input id="sysUsername" value="student"><script>var userInfo = '{"currentReservationStatus":"LOC_RESTRICT"}';</script>"""
    private val form = """<form action="/seat/reservation/cancel" method="POST">
        <input type="hidden" name="SYNCHRONIZER_TOKEN" value="old">
        <input type="hidden" name="SYNCHRONIZER_URI" value="/seat/history">
        <input type="hidden" name="id" value="23">
        <a class="normal">取消预约</a></form>"""
    private fun row(status: String = "已预约", action: String = form, number: String = "23") =
        """<dl><dt>明天 09:00 -- 10:00</dt><dd><a href="${WebVpnPolicy.BASE}/view?type=SEAT&amp;id=$number">图书馆2层二层内环区007D号</a></dd>
            $action<a class="normal">$status</a></dl>"""
    private fun page(rows: String = row()) = """<div class="myReserveList">$rows</div>"""
    private fun parse(rows: String = row()): LibraryHistoryItem = LibraryFunctionsRepository.parseHistory(
        LibraryHtml.parse(page(rows)), route = AccessRoute.WEB_VPN).items.single()

    @Test fun freshProxyFormIsBoundToTheSelectedAccountAndVerifiedByHistory() = runTest {
        val reads = mutableListOf<String>()
        var posts = 0
        val repo = LibraryFunctionsRepository({ user, path ->
            assertSame(account, user)
            reads += path
            when (path) {
                "/self" -> self
                "/history?type=SEAT" -> if (posts == 0) page(row(action = form.replace("old", "fresh"))) else page(row("已取消", ""))
                else -> error("Unexpected request $path")
            }
        }, { user, path, fields ->
            assertSame(account, user)
            assertEquals("/reservation/cancel", path)
            assertEquals(mapOf("id" to "23", "SYNCHRONIZER_TOKEN" to "fresh", "SYNCHRONIZER_URI" to "/seat/history"), fields)
            posts++
            "<p>请稍候</p>"
        })
        val item = parse()
        assertEquals("/reservation/cancel", item.cancelPath)
        assertEquals("POST", item.cancelMethod)
        assertTrue(repo.cancelHistory(account, item).success)
        assertEquals(1, posts)
        assertEquals(listOf("/self", "/history?type=SEAT", "/history?type=SEAT"), reads)
    }

    @Test fun onlyOneCompleteTrustedPostFormForAnAwaitingSeatPermitsCancellation() {
        for (status in listOf("已取消", "暂离", "使用中", "已签到", "违约", "已完成", "未知", ""))
            assertNull(status, parse(row(status)).cancelPath)
        for (invalid in listOf(
            "", """<a href="/reservation/cancel?id=23">取消</a>""", form + form, form.replace("POST", "GET"),
            form.replace("old", ""), form.replace("23", "99"), form.replace("/seat/history", "/seat/self"),
            form.replace("/seat/history", "https://elsewhere.test/seat/history"),
            form.replace("</form>", """<input type="hidden" name="id" value="23"></form>"""),
            form.replace("</form>", """<input type="hidden" name="SYNCHRONIZER_TOKEN" value="new"></form>"""),
            form.replace("</form>", """<input type="hidden" name="extra" value="x"></form>"""),
        )) assertNull(parse(row(action = invalid)).cancelPath)
        for (bad in listOf("https://library.bucea.edu.cn/seat/reservation/cancel", "//example.org/reservation/cancel",
            "/seat/other/../reservation/cancel", "/seat/reservation/cancel?item=23", "/seat/reservation/cancel#id"))
            assertNull(bad, parse(row(action = form.replace("/seat/reservation/cancel", bad))).cancelPath)
        val absolute = form.replace("/seat/reservation/cancel", WebVpnPolicy.BASE + "/reservation/cancel")
        assertEquals("POST", parse(row("待签到", absolute)).cancelMethod)
    }

    @Test fun changedIdentityMissingPermissionOrDuplicateRecordsStopBeforeSending() = runTest {
        val original = parse()
        for ((identity, history) in listOf(self.replace("student", "other") to page(), "" to page(),
            self to page(row("已取消", "")), self to page(row("已签到")), self to page(row() + row()),
            self to page(row(number = "99")), self to page(row(action = form.replace("old", ""))),
            self to page(row().replace("09:00", "12:00")), self to page(row().replace("007D", "008D")),
            self to page(row().replace("二层内环区", "二层外环区")), self to "<p>维护中</p>")) {
            val repo = LibraryFunctionsRepository({ _, path -> if (path == "/self") identity else history },
                { _, _, _ -> error("No POST allowed") })
            val failure = runCatching { repo.cancelHistory(account, original) }.exceptionOrNull()
            assertTrue(failure is IllegalArgumentException || failure is IOException)
        }
    }

    @Test fun aLostReplyWithoutAReadableRecordCannotBeRetriedWithTheSameToken() = runTest {
        var posts = 0
        var reads = 0
        val repo = LibraryFunctionsRepository({ _, path ->
            if (path == "/self") self else if (++reads == 2) throw IOException("offline") else page()
        }, { _, _, _ -> posts++; throw IOException("timeout") })
        val item = parse()
        val result = repo.cancelHistory(account, item)
        assertFalse(result.success)
        assertTrue(result.outcomeUncertain)
        assertTrue(runCatching { repo.cancelHistory(account, item) }.exceptionOrNull() is IllegalArgumentException)
        assertEquals(1, posts)
    }

    @Test fun aMissingOrDifferentCancellationReceiptDoesNotProveSuccess() = runTest {
        for (after in listOf(page(""), page(row()), page(row("已取消", "", "777")), page(row("未取消", "")))) {
            var posts = 0
            val repo = LibraryFunctionsRepository({ _, path ->
                if (path == "/self") self else if (posts == 0) page() else after
            }, { _, _, _ -> posts++; """{"status":"success","message":"取消成功"}""" })
            val result = repo.cancelHistory(account, parse())
            assertFalse(result.success)
            assertTrue(result.outcomeUncertain)
            assertEquals(1, posts)
        }
    }

    @Test fun explicitRefusalDoesNotLookLikeSuccessOrHideTheReason() = runTest {
        val repo = LibraryFunctionsRepository({ _, path -> if (path == "/self") self else page() },
            { _, _, _ -> """{"status":"fail","message":"不在允许取消的时间内"}""" })
        val result = repo.cancelHistory(account, parse())
        assertFalse(result.success)
        assertFalse(result.outcomeUncertain)
        assertEquals("不在允许取消的时间内", result.message)
    }

    @Test fun concurrentClicksAndLostRepliesCanOnlyReadBackTheSameReservation() = runTest {
        val sent = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        var posts = 0
        val repo = LibraryFunctionsRepository({ _, path ->
            if (path == "/self") self else if (posts == 0) page() else page(row("已取消", ""))
        }, { _, _, _ -> posts++; sent.complete(Unit); finish.await(); throw IOException("timeout") })
        val item = parse()
        val first = async { repo.cancelHistory(account, item) }
        sent.await()
        assertTrue(runCatching { repo.cancelHistory(account, item) }.isFailure)
        finish.complete(Unit)
        assertTrue(first.await().success)
        assertEquals(1, posts)
    }
}

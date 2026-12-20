package cn.edu.bucea.library.data

import cn.edu.bucea.library.data.models.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.io.IOException
import java.security.MessageDigest
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CancellationException

/** Native library functions use the verified session for the selected account and route. */
class LibraryFunctionsRepository(
    private val request: suspend (SavedAccount, String) -> String,
    private val post: suspend (SavedAccount, String, Map<String, String>) -> String,
) {
    constructor(library: LibraryRepository) : this(library::request, library::post)
    private val submittedTokens = mutableSetOf<String>()
    private val cancellationsInFlight = mutableSetOf<String>()
    private data class Catalog(val loadedAt: Long, val seats: List<LibrarySeat>)
    private val catalogs = mutableMapOf<String, Catalog>()
    suspend fun options(account: SavedAccount): SeatSearchOptions =
        parseOptions(authenticatedPage(account, "/self"))

    suspend fun rooms(account: SavedAccount, building: String): List<LibraryOption> =
        parseOptionsFragment(request(account, path("/freeBook/ajaxGetRooms", "id" to building)))

    suspend fun search(account: SavedAccount, query: SeatQuery, offset: Int = 0): SeatPage {
        require(query.onDate.matches(Regex("\\d{4}-\\d{2}-\\d{2}"))) { "请选择预约日期" }
        require(offset >= 0)
        val name = query.name.trim()
        require(name.isEmpty() || name.matches(Regex("[0-9]{1,12}[A-Za-z]?"))) { "请输入座位数字编号，可带一位字母，例如001或001D" }
        if (name.isNotBlank()) return searchCatalog(account, query.copy(name = name))
        val fields = listOf("onDate" to query.onDate, "building" to query.building, "room" to query.room,
            "hour" to query.hour, "power" to query.power, "window" to query.window,
            "startMin" to query.startMin, "endMin" to query.endMin, "offset" to offset.toString())
        val request = path("/freeBook/ajaxSearch", *fields.toTypedArray())
        return parseSeatPage(this.request(account, request))
    }

    private suspend fun searchCatalog(account: SavedAccount, query: SeatQuery): SeatPage {
        // The school's numeric name endpoint misses lettered labels. Use its documented
        // room maps, whose complete catalog exposes label, date availability and local-only flag.
        val choices = if (query.building == "null") options(account).rooms else rooms(account, query.building)
        val selectedRooms = choices.filter { it.value != "null" && (query.room == "null" || it.value == query.room) }
        require(selectedRooms.size <= 20) { "请先选择房间，再按座位号查询" }
        val matches = mutableListOf<LibrarySeat>()
        for (room in selectedRooms) {
            val key = "${account.route}|${account.id}|${query.onDate}|${room.value}"
            val cached = synchronized(catalogs) { catalogs[key]?.takeIf { System.currentTimeMillis() - it.loadedAt < 30_000 } }
            val seats = cached?.seats ?: run {
                val response = request(account, path("/mapBook/getSeatsByRoom", "room" to room.value, "date" to query.onDate))
                if (response.trimStart().startsWith("{")) {
                    val data = json(response)
                    if (data.optBoolean("limit")) return SeatPage(emptyList(), 0, null, true,
                        "查询频率过快，请完成图片验证", data.optString("userId"))
                }
                val document = LibraryHtml.parse(response)
                if (LibraryHtml.isLoginPage(document))
                    throw LoginFailure(FailureKind.CREDENTIALS, "登录已失效，请重新登录")
                if (response.contains("clickVerifyCode(") || response.contains("您操作的频率太快"))
                    return SeatPage(emptyList(), 0, null, true, "查询频率过快，请完成图片验证")
                parseMapSeats(document, room.label).also { parsed ->
                    synchronized(catalogs) {
                        catalogs.entries.removeAll { System.currentTimeMillis() - it.value.loadedAt >= 30_000 }
                        catalogs[key] = Catalog(System.currentTimeMillis(), parsed)
                    }
                }
            }
            matches += seats.filter { seat -> seat.available && matchesName(seat.label, query.name) }
        }
        val seats = matches.distinctBy { it.id }
        return SeatPage(seats, seats.size, null, message = if (seats.isEmpty())
            "没有找到匹配的空闲座位，可换一个编号或房间" else "按编号查询展示所选日期和区域的空闲座位；可用时段请点选确认")
    }

    /** Frequent seats are selected by the school; local bookmarks are stored separately. */
    suspend fun frequentSeats(account: SavedAccount): SeatPage {
        val document = authenticatedPage(account, "/freeBook/fav")
        val list = document.selectFirst("#favSeatList")
        if (account.route == AccessRoute.WEB_VPN && list == null)
            throw LoginFailure(FailureKind.PROTOCOL, "无法读取常用座位，请刷新重试")
        val seats = parseSeats(list?.html().orEmpty())
        return SeatPage(seats, seats.size, null, message = if (seats.isEmpty()) "暂无常用座位" else "")
    }

    suspend fun startTimes(account: SavedAccount, seatId: String, onDate: String): SeatTimes =
        parseTimes(request(account, path("/freeBook/ajaxGetTime", "id" to seatId, "date" to onDate)))

    suspend fun endTimes(account: SavedAccount, seatId: String, onDate: String, start: String): SeatTimes =
        parseTimes(request(account, path("/apiExtend/getEndTime", "seat" to seatId, "date" to onDate, "start" to start)))

    suspend fun history(account: SavedAccount, offset: Int? = null): ReservationHistory {
        if (offset == null) {
            val document = authenticatedPage(account, "/history?type=SEAT")
            val history = parseHistory(document, route = account.route)
            if (account.route == AccessRoute.WEB_VPN && !readableHistory(document, history)) {
                throw LoginFailure(FailureKind.PROTOCOL, "无法识别我的预约，请稍后刷新或切回校园网直连")
            }
            return history
        }
        val json = json(request(account, path("/user/viewMoreHistory", "type" to "SEAT", "offset" to offset.toString())))
        return parseHistory(LibraryHtml.parse(json.optString("resStr")), route = account.route).copy(
            nextOffset = json.optInt("offset", -1).takeIf { it >= 0 && json.optInt("resNum") > 0 },
            message = if (json.optInt("resNum") == 0) "已显示过去一个月的所有记录" else "",
        )
    }

    suspend fun violations(account: SavedAccount, offset: Int? = null): ReservationHistory {
        if (offset != null) {
            val data = json(request(account, path("/user/viewMoreViolations", "offset" to offset.toString())))
            return parseHistory(LibraryHtml.parse(data.optString("violationStr")), route = account.route).copy(
                nextOffset = data.optInt("offset", -1).takeIf { it >= 0 && data.optInt("total") > 0 },
                message = if (data.optInt("total") == 0) "已显示过去60天所有违约记录" else "",
            )
        }
        val document = authenticatedPage(account, "/user/violations")
        if (account.route == AccessRoute.WEB_VPN &&
            document.selectFirst(".myReserveList, #myReserveList, #violationList") == null)
            throw LoginFailure(FailureKind.PROTOCOL, "无法读取违约记录，请刷新重试")
        val parsed = parseHistory(document, route = account.route)
        return parsed.copy(message = if (parsed.items.isEmpty()) "暂无违约记录" else parsed.message)
    }

    suspend fun userState(account: SavedAccount): LibraryUserState {
        val user = parseUserState(authenticatedPage(account, "/self"))
        if (account.route == AccessRoute.CAMPUS) return user
        val guidance = if (user.status in setOf("", "NO_RESERVATION")) user.actionMessage
            else "签到需到馆连接图书馆 Wi-Fi。暂离、返回、结束使用和续约请切回校园网直连。"
        return user.copy(actions = emptyList(), actionMessage = guidance)
    }

    /** A cancellation is offered only when the account's fresh history exposes that exact action. */
    suspend fun cancelHistory(account: SavedAccount, record: LibraryHistoryItem): ReservationResult {
        val operation = "${account.id}|${record.id}"
        synchronized(cancellationsInFlight) {
            require(cancellationsInFlight.add(operation)) { "正在处理这条预约，请等待结果后刷新记录" }
        }
        return try { cancelHistoryOnce(account, record) }
        finally { synchronized(cancellationsInFlight) { cancellationsInFlight.remove(operation) } }
    }

    private suspend fun cancelHistoryOnce(account: SavedAccount, record: LibraryHistoryItem): ReservationResult {
        val action = record.cancelPath ?: throw IllegalArgumentException("这条记录当前不能取消")
        val viaVpn = account.route == AccessRoute.WEB_VPN
        if (viaVpn) {
            require(action == WebVpnPolicy.CANCEL_PATH && record.cancelMethod == "POST" &&
                record.reservationId != null && CurrentReservationDetails.isAwaitingCheckIn(record)) { "这条记录当前不能取消" }
            // /history does not carry the student's number. Recheck it before fetching the form.
            val identity = authenticatedPage(account, "/self").select("#sysUsername").singleOrNull()
            if (identity?.attr("value") != account.username) throw VpnIdentityMismatch()
        }
        val (freshDocument, matched) = findHistoryRecord(account, record)
            ?: throw IllegalArgumentException("预约状态已改变，请同步记录后重试")
        require(matched.cancelPath == action && matched.cancelMethod == record.cancelMethod) {
            "预约状态已改变，请同步记录后重试"
        }
        if (viaVpn) {
            require(matched.reservationId == record.reservationId && matched.schedule.date == record.schedule.date &&
                matched.schedule.begin == record.schedule.begin && matched.schedule.end == record.schedule.end &&
                ReservationHistoryDetails.places(matched.details) == ReservationHistoryDetails.places(record.details)) {
                "预约座位或时段已改变，请同步记录后重试"
            }
            val fields = freshDocument.select("form[action][method]").mapNotNull {
                vpnCancelFields(it, matched.reservationId)
            }.singleOrNull() ?: throw IllegalArgumentException("取消预约校验参数已失效，请刷新记录")
            markSubmitted(account.id, "vpn-cancel", fields.getValue("SYNCHRONIZER_TOKEN"))
            return submitVpnCancellation(account, matched, fields)
        }
        val url = (LibraryRepository.BASE_URL + action).toHttpUrl()
        require(action.startsWith("/") && !action.startsWith("//") && url.host == LibraryRepository.BASE_URL.toHttpUrl().host &&
            url.encodedPath.contains("cancel", ignoreCase = true)) { "取消操作参数异常，请更新记录" }
        val response = if (matched.cancelMethod == "POST") {
            require(LibraryRepository.stripBasePath(url.encodedPath) == "/reservation/cancel" && !matched.reservationId.isNullOrBlank()) { "取消操作参数异常，请更新记录" }
            val form = freshDocument.select("form[action][method]").firstOrNull {
                historyPath(it.attr("action"), account.route, form = true) == action && it.attr("method").equals("post", true) &&
                    it.selectFirst("input[name=id]")?.attr("value") == matched.reservationId
            } ?: throw IllegalArgumentException("预约状态已改变，请同步记录后重试")
            val fields = form.select("input[type=hidden][name]").associate { it.attr("name") to it.attr("value") }
            require(!fields["SYNCHRONIZER_TOKEN"].isNullOrBlank() && LibraryHtml.schoolPath(fields["SYNCHRONIZER_URI"].orEmpty()) == "/history" &&
                fields["id"] == matched.reservationId) { "取消预约校验参数已失效，请刷新记录" }
            markSubmitted(account.id, "cancel", fields.getValue("SYNCHRONIZER_TOKEN"))
            post(account, action, fields)
        } else request(account, action)
        if (response.trimStart().startsWith("{")) {
            val data = json(response)
            return ReservationResult(data.optString("status") == "success", data.optString("message").ifBlank { "取消请求已提交，请同步记录核实" })
        }
        val document = LibraryHtml.parse(response)
        if (LibraryHtml.isLoginPage(document)) throw LoginFailure(FailureKind.CREDENTIALS, "登录已失效，请重新登录")
        val canceled = parseHistory(document).items.firstOrNull { it.id == record.id }
        if (canceled?.status?.contains("取消") == true)
            return ReservationResult(true, "取消预约成功")
        val scripts = document.select("script").joinToString("\n") { it.data() }
        val message = document.selectFirst("#msgBoxDIV .msg, .errors, .error")?.text()?.takeIf { it.isNotBlank() }
            ?: Regex("""flashMsg\s*=\s*['"]([^'"]+)['"]""").find(scripts)?.groupValues?.get(1)
            ?: "取消请求已提交，请同步记录核实结果"
        if (message.trimEnd('！', '!', '。') in setOf("取消成功", "预约已取消", "取消预约成功"))
            return ReservationResult(true, message)
        // The school's POST can redirect to a generic page. Confirm state via a fresh GET,
        // rather than treating an HTTP 200 or a successful submission as cancellation evidence.
        try {
            val confirmed = findHistoryRecord(account, matched)?.second
            if (confirmed?.status?.contains("取消") == true) return ReservationResult(true, "取消预约成功")
        } catch (error: CancellationException) { throw error }
        catch (_: Exception) { /* Preserve the unknown result; never send the mutation again. */ }
        return ReservationResult(false, message)
    }

    /** Submit once. A redirect, generic success or lost reply cannot identify the reservation. */
    private suspend fun submitVpnCancellation(account: SavedAccount, record: LibraryHistoryItem,
        fields: Map<String, String>): ReservationResult {
        val response = try {
            post(account, WebVpnPolicy.CANCEL_PATH, fields)
        } catch (_: IOException) { null }
        val status = try {
            findHistoryRecord(account, record)?.second?.status
        } catch (error: CancellationException) { throw error }
        catch (_: Exception) { null }
        if (status?.trim()?.removePrefix("状态：")?.trim() in setOf("已取消", "取消", "CANCELED", "CANCELLED"))
            return ReservationResult(true, "取消预约成功")
        if (response != null) {
            val refusal = if (response.trimStart().startsWith("{")) {
                runCatching { JSONObject(response) }.getOrNull()?.takeIf { it.optString("status") == "fail" }
                    ?.optString("message")?.ifBlank { "图书馆拒绝了本次取消请求" }
            } else LibraryHtml.parse(response).selectFirst(".errors, .error, .alert-danger")?.text()
            if (!refusal.isNullOrBlank()) return ReservationResult(false, refusal)
        }
        return ReservationResult(false, "取消结果待核对，请刷新「我的预约」确认，勿重复提交", outcomeUncertain = true)
    }

    /** Reads only, including older pages when the reservation is not in the first batch. */
    private suspend fun findHistoryRecord(account: SavedAccount, record: LibraryHistoryItem): Pair<Document, LibraryHistoryItem>? {
        var document = authenticatedPage(account, "/history?type=SEAT")
        var parsed = parseHistory(document, route = account.route)
        if (account.route == AccessRoute.WEB_VPN && !readableHistory(document, parsed)) return null
        val visitedOffsets = mutableSetOf<Int>()
        while (true) {
            val matches = parsed.items.filter {
                if (record.reservationId != null) it.reservationId == record.reservationId else it.id == record.id
            }
            if (matches.isNotEmpty()) return matches.singleOrNull()?.let { document to it }
            val offset = parsed.nextOffset ?: return null
            if (!visitedOffsets.add(offset) || visitedOffsets.size > 10) return null
            val data = json(request(account, path("/user/viewMoreHistory", "type" to "SEAT", "offset" to offset.toString())))
            document = LibraryHtml.parse(data.optString("resStr"))
            parsed = parseHistory(document, route = account.route).copy(nextOffset =
                data.optInt("offset", -1).takeIf { it >= 0 && data.optInt("resNum") > 0 })
        }
    }

    /** Reads only: whether today's seat in use now ends at [end], as the history list shows after 续约. */
    private suspend fun inUseReservationEndsAt(account: SavedAccount, end: String): Boolean {
        val today = LocalDate.now(ZoneId.of("Asia/Shanghai")).toString()
        return history(account).items.any { item ->
            item.status.trim() in setOf("使用中", "已签到") && item.schedule.date == today && item.schedule.end == end
        }
    }

    suspend fun reservationDetails(account: SavedAccount, record: LibraryHistoryItem): LibraryHistoryItem {
        val target = record.detailPath ?: throw IllegalArgumentException("这条记录没有可读取的详情")
        val url = (LibraryRepository.BASE_URL + target).toHttpUrl()
        require(target.startsWith("/") && !target.startsWith("//") && LibraryRepository.stripBasePath(url.encodedPath) == "/view" &&
            url.queryParameter("id") == record.reservationId && url.queryParameter("type") == "SEAT") { "预约详情参数无效" }
        val document = authenticatedPage(account, target)
        val receipt = parseReservationResult(document).receipt
        val details = receipt?.let { listOf("凭证号：${it.number}", "日期：${it.onDate}", "时间：${it.begin} - ${it.end}",
            "位置：${it.location}", "状态：${it.status}") }
            ?: document.select(".receipt dd, #receipt dd, .reserveResult dd, .layoutSeat dd, .myReserveList dd, .reserveTime dd")
                .map { it.text() }.filter { it.isNotBlank() }
        val updatedSchedule = receipt?.let { ReservationSchedules.fromReceipt(it) }
            ?: ReservationSchedules.parse("", details)
        val schedule = updatedSchedule.copy(
            date = if (updatedSchedule.dateLabel != null) updatedSchedule.date else record.schedule.date,
            begin = updatedSchedule.begin ?: record.schedule.begin,
            end = updatedSchedule.end ?: record.schedule.end,
            dateLabel = updatedSchedule.dateLabel ?: record.schedule.dateLabel,
        )
        val resolved = record.copy(details = ReservationHistoryDetails.merge(record.details, details.ifEmpty { record.details }),
            status = receipt?.status?.ifBlank { record.status } ?: record.status, schedule = schedule)
        return if (account.route == AccessRoute.WEB_VPN && !CurrentReservationDetails.isAwaitingCheckIn(resolved))
            resolved.copy(cancelPath = null, cancelMethod = null) else resolved
    }

    suspend fun extensionTimes(account: SavedAccount): ExtensionTimes {
        val response = json(request(account, "/user/getTimeExtend"))
        // A refusal such as “该预约已无法续约” is the school's answer, not a failed request.
        if (response.optString("status") == "fail")
            return ExtensionTimes(emptyList(), response.optString("message").ifBlank { "当前预约无法续约" })
        val times = response.optJSONObject("data")?.optJSONArray("endTimes")
        val options = (0 until (times?.length() ?: 0)).map { index -> times!!.getJSONObject(index).let {
            LibraryOption(it.getString("id"), it.getString("value"))
        } }
        return ExtensionTimes(options, if (options.isEmpty()) "当前没有可续约的时段" else "")
    }

    /** Mutating actions are sent once, after explicit UI confirmation; no automatic retry. */
    suspend fun performAction(account: SavedAccount, action: String, endTime: String? = null): ReservationResult {
        require(action in setOf("checkIn", "leave", "resume", "stopUsing", "extend")) { "预约操作无效" }
        val state = userState(account)
        // After the day's first entry registration, the school checks new reservations in by itself.
        if (action == "checkIn" && state.status in setOf("CHECK_IN", "IN_USE", "USING", "CHECKED_IN"))
            return ReservationResult(false, "当前预约已签到，座位正在使用中")
        if (state.requiresLibraryWifi)
            return ReservationResult(false, state.actionMessage, requiresLibraryWifi = true)
        require(action in state.actions) {
            when {
                state.status.isBlank() -> state.actionMessage
                action == "checkIn" && state.status == "NO_RESERVATION" -> "当前没有可签到的预约，请同步预约记录"
                else -> "当前预约没有此操作，请同步预约状态后重试"
            }
        }
        val endMinutes = endTime?.toIntOrNull()
        val endpoint = if (action == "extend") {
            require(endMinutes != null && endMinutes in 1..1440) { "请选择续约结束时间" }
            require(extensionTimes(account).options.any { it.value == endTime }) { "该续约时段已失效，请重新选择" }
            path("/user/extend", "endTime" to endTime)
        } else if (action == "checkIn") "/checkInFilter/myCheckIn" else "/user/$action"
        val response = request(account, endpoint)
        if (!response.trimStart().startsWith("{")) {
            if (LibraryHtml.isLoginPage(LibraryHtml.parse(response)))
                throw LoginFailure(FailureKind.CREDENTIALS, "登录已失效，请重新登录")
            // The school saves an extension, then redirects /user/extend to its generic error page.
            // Read the outcome back once instead of reporting that page as a failure or a logout.
            if (action != "extend") return ReservationResult(false, "图书馆未返回操作结果，请刷新预约状态核实")
            val end = "%02d:%02d".format(endMinutes!! / 60, endMinutes % 60)
            return if (inUseReservationEndsAt(account, end)) ReservationResult(true, "续约成功，可使用至$end")
                else ReservationResult(false, "续约未生效，请刷新预约状态后重试")
        }
        val data = json(response)
        val success = data.optString("status") == "success"
        val receipt = (data.optJSONObject("data")?.optJSONObject("reservation") ?: data.optJSONObject("data"))
            ?.takeIf { it.has("receipt") }?.let(::parseReceipt)
        val message = data.optString("message").ifBlank {
            if (success) "操作成功" else "操作未成功，请刷新当前预约核实结果"
        }
        val actionStatuses = listOf(data.optString("status"), data.optJSONObject("data")?.optString("status").orEmpty())
            .filter { it.isNotBlank() && it !in setOf("success", "fail") }
        // Older replies may omit the location code. Prefer an explicit code whenever present.
        val locationRestricted = !success && ("LOC_RESTRICT" in actionStatuses ||
            (actionStatuses.isEmpty() && (message.contains("仅在场馆内") || message.contains("馆内网络"))))
        val guidance = if (locationRestricted) {
            "$message；签到等座位操作需连接图书馆 Wi-Fi，连接后请同步预约状态"
        } else message
        return ReservationResult(success, guidance, receipt, requiresLibraryWifi = locationRestricted)
    }

    suspend fun prepareReservation(account: SavedAccount, selection: ReservationSelection): PreparedReservation {
        val document = authenticatedPage(account, "/self")
        if (account.route == AccessRoute.WEB_VPN &&
            document.select("#sysUsername").singleOrNull()?.attr("value") != account.username) throw VpnIdentityMismatch()
        val form = document.selectFirst("form#reserveForm[action]")?.takeIf { it.attr("method").equals("post", true) }
            ?: throw LoginFailure(FailureKind.PROTOCOL, "预约接口已变更，请更新应用后重试")
        val action = form.attr("action")
        val actionPath = when (account.route) {
            AccessRoute.WEB_VPN -> WebVpnPolicy.bookingAction(action)
            AccessRoute.CAMPUS -> LibraryHtml.schoolPath(action)?.takeIf { it in setOf("/selfRes", "/apiExtend/resSpecial") }
        }
            ?: throw LoginFailure(FailureKind.PROTOCOL, "预约接口已变更，请更新应用后重试")
        val fields = form.select("input[type=hidden][name]").associate { it.attr("name") to it.attr("value") }
        if (fields["SYNCHRONIZER_TOKEN"].isNullOrBlank())
            throw LoginFailure(FailureKind.PROTOCOL, "预约页面缺少校验令牌，请重试")
        if (account.route == AccessRoute.WEB_VPN && (document.select("form#reserveForm").size != 1 ||
                form.select("input[name=SYNCHRONIZER_TOKEN]").size != 1 ||
                form.select("input[name=SYNCHRONIZER_URI]").size != 1 ||
                fields["SYNCHRONIZER_URI"] !in setOf("/self", "/seat/self"))) {
            throw LoginFailure(FailureKind.PROTOCOL, "无法确认 WebVPN 预约表单，请切回校园网直连")
        }
        val scripts = document.select("script").joinToString("\n") { it.data() }
        // Verification-enabled installations require a server-validated native challenge.
        val verification = scripts.contains(Regex("""reservationCaptcha[^\n]*(?:\.html|\.append|captcha|Captcha)""")) ||
            form.selectFirst("input[name=authid]")?.attr("value")?.let { it.isNotBlank() && it != "-1" } == true
        return PreparedReservation(selection, fields, verification, account.id, actionPath = actionPath, route = account.route)
    }

    /** Call only after the user confirms the displayed seat, date and times. */
    suspend fun reserve(account: SavedAccount, reservation: PreparedReservation, onDispatch: () -> Unit = {}): ReservationResult {
        require(!reservation.verificationRequired || !reservation.verificationAuthId.isNullOrBlank()) { "请先完成预约图片验证" }
        require(reservation.accountId == account.id) { "账号已切换，请重新选择座位" }
        require(reservation.route == account.route) { "访问方式已切换，请重新选择座位" }
        val selection = reservation.selection
        require(runCatching { LocalDate.parse(selection.onDate) }.isSuccess && selection.seat.id.matches(Regex("[0-9]+"))) {
            "预约日期或座位参数无效，请重新选择"
        }
        val startMinutes = selection.start.value.toIntOrNull()
        val endMinutes = selection.end.value.toIntOrNull()
        val startsNow = selection.start.value == "now"
        val validStart = if (startsNow) selection.onDate == LocalDate.now(ZoneId.of("Asia/Shanghai")).toString()
            else startMinutes != null && startMinutes in 0..1439 && endMinutes != null && startMinutes < endMinutes
        require(validStart && endMinutes != null && endMinutes in 1..1440) { "请选择有效的开始和结束时间" }
        require(selection.seat.available) { "该座位当前不可预约" }
        val fields = reservation.fields + mapOf("date" to selection.onDate, "seat" to selection.seat.id,
            "start" to selection.start.value, "end" to selection.end.value) +
            reservation.verificationAuthId?.let { mapOf("authid" to it) }.orEmpty()
        val token = requireNotNull(fields["SYNCHRONIZER_TOKEN"])
        require(reservation.actionPath in setOf("/selfRes", "/apiExtend/resSpecial")) { "预约接口无效，请重新选择座位" }
        markSubmitted(account.id, "reserve", token)
        onDispatch()
        val response = post(account, reservation.actionPath, fields)
        val document = LibraryHtml.parse(response)
        if (LibraryHtml.isLoginPage(document))
            throw LoginFailure(FailureKind.CREDENTIALS, "登录已失效，请重新登录后预约")
        return parseReservationResult(document)
    }

    private fun markSubmitted(accountId: String, action: String, token: String) {
        require(token.isNotBlank()) { "操作校验令牌无效，请刷新后重试" }
        synchronized(submittedTokens) {
            require(submittedTokens.add("$accountId|$action|$token")) { "此操作已提交，请先查看预约状态" }
        }
    }

    private suspend fun authenticatedPage(account: SavedAccount, path: String): Document {
        val document = LibraryHtml.parse(request(account, path))
        val identity = document.selectFirst("#sysUsername")?.attr("value")
        if (LibraryHtml.isLoginPage(document) || (identity != null && identity != account.username))
            throw LoginFailure(FailureKind.CREDENTIALS, "登录已失效，请重新登录")
        return document
    }

    companion object {
        private val cancelFieldNames = setOf("id", "SYNCHRONIZER_TOKEN", "SYNCHRONIZER_URI")

        /** Only accept the observed three-field school POST. Never follow a cancellation link over WebVPN. */
        private fun vpnCancelFields(form: Element, reservationId: String?): Map<String, String>? {
            if (reservationId == null || !form.attr("method").equals("post", true) ||
                !WebVpnPolicy.matchesAction(form.attr("action"), WebVpnPolicy.CANCEL_PATH)) return null
            val inputs = form.select("input[name]")
            if (inputs.size != cancelFieldNames.size || inputs.any { !it.attr("type").equals("hidden", true) }) return null
            val fields = inputs.associate { it.attr("name") to it.attr("value") }
            if (fields.keys != cancelFieldNames || fields["id"] != reservationId ||
                fields["SYNCHRONIZER_TOKEN"].isNullOrBlank() ||
                !WebVpnPolicy.matchesAction(fields.getValue("SYNCHRONIZER_URI").removeSuffix("?type=SEAT"), "/history")) return null
            return fields
        }

        /** A maintenance notice can reuse the same list and row tags as an actual reservation. */
        private fun readableHistory(document: Document, history: ReservationHistory): Boolean {
            val list = document.select(".myReserveList, #myReserveList").singleOrNull() ?: return false
            if (history.items.isNotEmpty()) return history.items.all { item ->
                item.reservationId != null || item.status in ReservationStatuses.knownLabels ||
                    item.schedule.date != null || (item.schedule.begin != null && item.schedule.end != null)
            }
            val copy = list.clone()
            copy.select("#moreBlock, script, style").remove()
            val text = copy.text().trim()
            return text.isEmpty() || listOf("暂无预约", "没有预约", "暂无记录", "暂无数据", "没有记录").any { it in text }
        }

        /** Extract a relative history path. Neither legacy URLs nor the HTML's host are used for transport. */
        private fun historyPath(target: String, route: AccessRoute, form: Boolean = false): String? {
            val raw = target.trim()
            if (raw.isEmpty() || '\\' in raw || raw.startsWith("//") || raw.any { it.isISOControl() }) return null
            val origin = if (route == AccessRoute.WEB_VPN) WebVpnPolicy.BASE else LibraryRepository.BASE_URL
            val base = "$origin/".toHttpUrl()
            val url = base.resolve(raw) ?: return null
            if (url.username.isNotBlank() || url.password.isNotBlank() || url.fragment != null) return null
            if (url.scheme != base.scheme || url.host != base.host || url.port != base.port) {
                // Some campus history fragments still contain the old fixed IP in these two fields.
                if (route != AccessRoute.CAMPUS || !raw.startsWith("http://10.1.20.7/") ||
                    url.host != "10.1.20.7" || url.port != 80 || url.scheme != "http") return null
                if (form) return "/reservation/cancel".takeIf { raw == "http://10.1.20.7/reservation/cancel" }
                if (!raw.startsWith("http://10.1.20.7/view?") || url.encodedPath != "/view" ||
                    url.querySize != 2 || url.queryParameterNames != setOf("type", "id")) return null
            }
            return LibraryRepository.stripBasePath(url.encodedPath) + (url.encodedQuery?.let { "?$it" } ?: "")
        }

        private fun matchesName(label: String, name: String): Boolean {
            fun number(value: String) = value.takeWhile { it.isDigit() }.trimStart('0').ifEmpty { "0" }
            return number(label) == number(name) &&
                (!name.last().isLetter() || label.last().equals(name.last(), ignoreCase = true))
        }

        fun parseMapSeats(document: Document, room: String): List<LibrarySeat> = document.select("li[id^=seat_]").mapNotNull {
            val link = it.selectFirst("a") ?: return@mapNotNull null
            LibrarySeat(it.id().removePrefix("seat_"), link.text(), room, link.attr("title").ifBlank { link.className() },
                (link.hasClass("idle") || link.selectFirst("i.idle") != null) && link.attr("local") != "true")
        }.filter { it.id.isNotBlank() && it.label.isNotBlank() }

        private fun path(endpoint: String, vararg fields: Pair<String, String>): String {
            val url = (LibraryRepository.BASE_URL + endpoint).toHttpUrl().newBuilder().apply {
                fields.forEach { (name, value) -> addQueryParameter(name, value) }
            }.build()
            return LibraryRepository.stripBasePath(url.encodedPath) + "?" + url.encodedQuery
        }

        private fun json(response: String): JSONObject {
            if (response.trimStart().startsWith("<"))
                throw LoginFailure(FailureKind.CREDENTIALS, "登录已失效，请重新登录")
            return try { JSONObject(response) } catch (_: Exception) {
                throw LoginFailure(FailureKind.PROTOCOL, "图书馆返回的内容无法读取，请重试")
            }
        }

        fun parseOptions(document: Document): SeatSearchOptions {
            fun options(id: String) = parseOptionsFragment(document.selectFirst("#options_$id")?.html().orEmpty())
            return SeatSearchOptions(options("onDate"), options("building"), options("room"), options("hour"),
                options("startMin"), options("endMin"), options("power"), options("window"))
        }

        fun parseOptionsFragment(html: String): List<LibraryOption> = LibraryHtml.parse(html)
            .select("a[value]").map { LibraryOption(it.attr("value"), it.text()) }
            .filter { it.value.isNotBlank() && it.label.isNotBlank() }

        fun parseSeats(html: String): List<LibrarySeat> = LibraryHtml.parse(html).select("li[id^=seat_]").map {
            LibrarySeat(it.id().removePrefix("seat_"), it.selectFirst("dt")?.text().orEmpty(),
                it.selectFirst("dd")?.text().orEmpty(), it.attr("title").ifBlank { it.className() },
                it.hasClass("free"))
        }.filter { it.id.isNotBlank() && it.label.isNotBlank() }

        fun parseSeatPage(response: String): SeatPage {
            val data = json(response)
            val verification = data.optBoolean("limit")
            val seats = if (verification) emptyList() else parseSeats(data.optString("seatStr"))
            return SeatPage(seats, data.optInt("seatNum", seats.size),
                data.optInt("offset", -1).takeIf { it > 0 && seats.isNotEmpty() }, verification,
                data.optString("msg").ifBlank {
                    if (verification) "查询频率过快，请完成图片验证" else if (seats.isEmpty()) "没有符合条件的座位" else ""
                }, data.optString("userId"))
        }

        fun parseTimes(response: String): SeatTimes {
            if (response.trimStart().startsWith("{")) {
                val data = json(response)
                val verification = data.optBoolean("limit")
                return SeatTimes(emptyList(), message = data.optString("msg").ifBlank {
                    if (verification) "查询频率过快，请完成图片验证" else "该座位暂无可用时段"
                }, verificationRequired = verification, verificationUserId = data.optString("userId"))
            }
            val document = LibraryHtml.parse(response)
            if (LibraryHtml.isLoginPage(document))
                throw LoginFailure(FailureKind.CREDENTIALS, "登录已失效，请重新登录")
            val options = document.select("a[time]").filterNot { it.hasClass("disable") || it.hasClass("disabled") ||
                it.parent()?.hasClass("disabled") == true || it.parent()?.hasClass("disable") == true }
                .map { LibraryOption(it.attr("time"), it.text()) }.filter { option ->
                    (option.value == "now" || option.value.toIntOrNull()?.let { it in 0..1440 } == true) && option.label.isNotBlank()
                }
                .distinctBy { it.value }
            return SeatTimes(options, document.selectFirst("#building")?.attr("value").orEmpty(),
                document.selectFirst("#room")?.attr("value").orEmpty(),
                if (options.isEmpty()) document.body().text().ifBlank { "该座位暂无可用时段" } else "",
                response.contains("clickVerifyCode(") || response.contains("您操作的频率太快"))
        }

        fun parseHistory(document: Document, referenceDate: LocalDate = LocalDate.now(ZoneId.of("Asia/Shanghai")),
            route: AccessRoute = AccessRoute.CAMPUS): ReservationHistory {
            val container = document.selectFirst(".myReserveList, #myReserveList") ?: document.body()
            val items = container.select("dl").filterNot { it.id() == "moreBlock" || it.select("dd").isEmpty() }.map { item ->
                val details = item.select("dd").map { it.text() }.filter { it.isNotBlank() }
                val detail = item.select("a[href]").mapNotNull { historyPath(it.attr("href"), route) }.firstOrNull {
                    val url = (LibraryRepository.BASE_URL + it).toHttpUrl()
                    LibraryRepository.stripBasePath(url.encodedPath) == "/view" && url.queryParameter("type") == "SEAT" &&
                        url.queryParameter("id")?.matches(Regex("[0-9]+")) == true
                }
                val detailId = detail?.let { (LibraryRepository.BASE_URL + it).toHttpUrl().queryParameter("id") }
                // The school normally renders each record's status as a .normal anchor,
                // but historical fragments may turn that label into a link (or another
                // element with the same class). Keep the displayed status independent of
                // the link/action shape so terminal labels such as “结束使用” survive.
                val normalLabels = item.select(".normal").filter { it.closest("form") == null && it.text().isNotBlank() }
                val status = normalLabels.lastOrNull { it.text().trim() in ReservationStatuses.knownLabels }?.text()
                    ?: normalLabels.lastOrNull { it.tagName() != "a" || it.attr("href").isBlank() }?.text()
                    ?: details.firstOrNull { it.contains("状态") }
                    ?: item.select("a, span, em, strong, b").lastOrNull {
                        it.closest("form") == null && it.text().trim() in ReservationStatuses.knownLabels
                    }?.text().orEmpty()
                val inactive = ReservationStatuses.isInactive(status)
                val reservationForm = item.select("form[action][method]").singleOrNull {
                    val id = it.selectFirst("input[name=id]")?.attr("value")
                    historyPath(it.attr("action"), route, form = true) == "/reservation/cancel" &&
                        it.attr("method").equals("post", true) && id?.matches(Regex("[0-9]+")) == true &&
                        (detailId == null || id == detailId)
                }
                // A cancellation form also identifies the server record when its detail link is absent.
                val serverId = detailId ?: reservationForm?.selectFirst("input[name=id]")?.attr("value")
                val cancelForm = reservationForm?.takeIf {
                    !inactive && (route == AccessRoute.CAMPUS || (CurrentReservationDetails.isAwaitingCheckIn(status) &&
                        vpnCancelFields(it, serverId) != null))
                }
                val cancel = cancelForm?.let { historyPath(it.attr("action"), route, form = true) }
                    ?: if (inactive || route != AccessRoute.CAMPUS) null else item.select("a[href]").mapNotNull { historyPath(it.attr("href"), route) }
                        .firstOrNull {
                            val url = (LibraryRepository.BASE_URL + it).toHttpUrl()
                            url.encodedPath.contains("cancel", true) &&
                                (serverId == null || url.queryParameter("id") == null || url.queryParameter("id") == serverId)
                        }
                // Older pages omit DOM IDs. Content-based IDs remain stable across pagination.
                val contentId = MessageDigest.getInstance("SHA-256").digest(item.text().toByteArray(Charsets.UTF_8))
                    .joinToString("") { "%02x".format(it) }
                val title = item.selectFirst("dt")?.text().orEmpty()
                LibraryHistoryItem(serverId?.let { "reservation_$it" } ?: item.id().ifBlank { "history_$contentId" },
                    title, details, status, cancel,
                    cancel?.let { if (cancelForm != null) "POST" else "GET" }, serverId, detail,
                    ReservationSchedules.parse(title, details, referenceDate))
            }
            val scripts = document.select("script").joinToString("\n") { it.data() }
            val status = Regex("currentReservationStatus\"\\s*:\\s*\"([^\"]+)\"").find(scripts)?.groupValues?.get(1).orEmpty()
            val message = Regex("showmsg\\(['\"]([^'\"]+)").find(scripts)?.groupValues?.get(1)
                ?: if (items.isEmpty()) "暂无预约记录" else ""
            val moreVisible = document.selectFirst("#moreBlock .more")?.attr("style")?.contains("display: none") != true
            val offset = if (moreVisible) document.selectFirst("#offset")?.attr("value")?.toIntOrNull()?.takeIf { it > 0 } else null
            return ReservationHistory(items, offset, status, message)
        }

        fun parseUserState(document: Document): LibraryUserState {
            val scripts = document.select("script").joinToString("\n") { it.data() }
            val encoded = Regex("""var\s+userInfo\s*=\s*'([^']+)'""").find(scripts)?.groupValues?.get(1)
            val user = try { encoded?.let(::JSONObject) } catch (_: Exception) { null }
            val status = user?.optString("currentReservationStatus").orEmpty()
            val soft = user?.optBoolean("softMode") == true
            val actions = mutableListOf<String>()
            // softMode only shows the school's kiosk button bar; on library Wi-Fi the school
            // accepts these actions with softMode=false. Location is signaled by LOC_RESTRICT.
            if (status != "LOC_RESTRICT") {
                when (status) {
                    "RESERVE" -> actions += "checkIn"
                    "CHECK_IN", "IN_USE", "USING", "CHECKED_IN" -> {
                        actions += "extend"
                        if (user?.optBoolean("wifiAwayStopDisabled", user.optBoolean("wifiAwayDisabled")) != true) actions += "leave"
                        if (user?.optBoolean("wifiStopDisabled") != true) actions += "stopUsing"
                    }
                    "AWAY" -> actions += listOf("resume", "stopUsing")
                    "COMPLETE" -> actions += "stopUsing"
                }
                if (user?.optBoolean("hasPrevUnStoppedReservation") == true && "stopUsing" !in actions) actions += "stopUsing"
            }
            val details = document.select(".receipt dd, #receipt dd, .reserveResult dd, .layoutSeat dd").map { it.text() }.filter { it.isNotBlank() }
            val actionMessage = when {
                status == "LOC_RESTRICT" -> "签到等座位操作需连接图书馆 Wi-Fi，连接后请同步预约状态"
                status == "NO_RESERVATION" -> "当前没有可签到的预约，已预约座位请查看预约记录"
                status.isBlank() -> "暂未读取到当前预约状态，请同步后重试"
                status == "RESERVE" -> "请在预约允许的时间内签到"
                actions.isEmpty() -> "当前预约没有可执行的座位操作，请同步预约状态"
                else -> "座位操作以图书馆系统当前提供的选项为准"
            }
            return LibraryUserState(status, soft, details, actions, actionMessage, status == "LOC_RESTRICT")
        }

        private fun parseReceipt(data: JSONObject): ReservationReceipt = ReservationReceipt(
            data.optString("receipt"), data.optString("onDate"), data.optString("begin"), data.optString("end"),
            data.optString("location"), data.optString("statusDisplay").ifBlank { data.optString("status") })

        fun parseReservationResult(document: Document): ReservationResult {
            val receiptContainer = document.selectFirst(".receipt, #receipt, .reserveResult, .reserveSuccess, .layoutSeat")
            val text = document.body().text()
            var message = document.selectFirst("#msgBoxDIV .msg, .errors, .error, .alert-danger")?.text()?.takeIf { it.isNotBlank() }
                ?: Regex("(?:flashMsg\\s*=\\s*|showmsg\\()\\s*['\"]([^'\"]+)")
                    .find(document.select("script").joinToString("\n") { it.data() })?.groupValues?.get(1)
                ?: if (document.select("p, h1, h2, h3, .resultMessage").any { it.text() in setOf("预约成功", "座位预约成功", "预约成功！", "预约成功!", "预约成功。") })
                    "预约成功" else "已提交预约，请在我的预约中确认结果"
            val successMessages = setOf("预约成功", "座位预约成功", "预约成功！", "预约成功!", "预约成功。")
            val receiptFields = receiptContainer?.select("dd")?.map { it.text() }.orEmpty()
            fun receiptField(label: String) = receiptFields.firstOrNull { it.replace(Regex("[\\s\\u00a0]"), "").startsWith(label) }
                ?.substringAfter('：', "")?.trim()?.ifBlank { null }
            val number = receiptField("凭证号")
            val date = receiptField("日期")?.let { value ->
                Regex("""(\d{4})\s*年\s*(\d{1,2})\s*月\s*(\d{1,2})\s*日""").find(value)?.let { match ->
                    "%s-%02d-%02d".format(match.groupValues[1], match.groupValues[2].toInt(), match.groupValues[3].toInt())
                } ?: value.trim()
            }
            val time = receiptField("时间")?.replace(Regex("[\\s\\u00a0]"), "")?.split('-')
            val receipt = if (!number.isNullOrBlank() && !date.isNullOrBlank() && time?.size == 2)
                ReservationReceipt(number, date, time[0], time[1], receiptField("位置").orEmpty(), receiptField("状态").orEmpty())
                else null
            val inactiveReceipt = receipt?.status?.let(ReservationStatuses::isInactive) == true
            val activeReceipt = receipt != null && receipt.status in setOf("预约", "已预约", "待签到")
            val explicitFailure = document.select(".errors, .error, .alert-danger").any { it.text().isNotBlank() }
            val confirmed = !explicitFailure && !inactiveReceipt && ((activeReceipt && !message.contains("失败")) || message in successMessages)
            if (receipt != null && confirmed && message == "已提交预约，请在我的预约中确认结果") message = "预约成功"
            // A gateway can return an HTTP 200 error page after the school received the POST.
            // Only an explicit booking refusal makes it safe to release the pending review.
            val refused = listOf("不可预约", "无法预约", "不能预约", "已被预约", "已被占用", "该时段已满",
                "预约已满", "预约时间冲突", "时段冲突", "已有预约", "不在预约时间").any { it in message }
            val unknown = !confirmed && (!refused || activeReceipt || inactiveReceipt)
            return ReservationResult(confirmed, message, receipt, outcomeUncertain = unknown)
        }
    }
}

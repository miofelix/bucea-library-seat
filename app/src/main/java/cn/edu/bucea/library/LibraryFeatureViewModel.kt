package cn.edu.bucea.library

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import cn.edu.bucea.library.data.*
import cn.edu.bucea.library.data.models.*
import cn.edu.bucea.library.ocr.DdddOcr
import cn.edu.bucea.library.ui.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.ZoneId

internal object SearchFilterPolicy {
    fun reconcile(previous: Map<String, String>, options: Map<String, List<SeatOption>>): Map<String, String> =
        options.mapValues { (key, values) ->
            previous[key]?.takeIf { old -> values.any { it.value == old } }
                ?: if (key == "onDate") values.firstOrNull()?.value.orEmpty()
                else values.firstOrNull { it.value == "null" }?.value ?: values.firstOrNull()?.value ?: "null"
        } + ("name" to previous["name"].orEmpty())
}

/** Read requests can be controlled independently of account storage and booking mutations. */
internal data class SeatSearchRequests(
    val options: suspend () -> SeatSearchOptions,
    val rooms: suspend (String) -> List<LibraryOption>,
    val search: suspend (SeatQuery, Int) -> SeatPage,
    val userMessage: (Exception) -> String,
)

/** Seat search and booking use only options/times returned by the active account's server. */
class LibraryFeatureViewModel internal constructor(
    application: Application,
    private val searchRequestsOverride: SeatSearchRequests?,
    private val accounts: AccountStore = AccountStore(application),
    functionsOverride: LibraryFunctionsRepository? = null,
) : AndroidViewModel(application) {
    constructor(application: Application) : this(application, null)
    private val favorites = SeatFavoritesStore(application)
    private val ocrResource = lazy { DdddOcr(application) }
    private val repository by lazy { LibraryRepository(accounts, ocrResource.value) }
    private val functions by lazy { functionsOverride ?: LibraryFunctionsRepository(repository) }
    private val searchRequests by lazy { searchRequestsOverride ?: SeatSearchRequests(
        options = { functions.options(account()) },
        rooms = { building -> functions.rooms(account(), building) },
        search = { query, offset -> functions.search(account(), query, offset) },
        userMessage = repository::userMessage,
    ) }
    private val searchState = MutableStateFlow(SeatSearchState())
    val search = searchState.asStateFlow()
    private val hubState = MutableStateFlow(LibraryHubState())
    val hub = hubState.asStateFlow()
    private val openReview = MutableStateFlow(false)
    val reviewRequested = openReview.asStateFlow()
    private val favoriteIdsState = MutableStateFlow<Set<String>>(emptySet())
    val favoriteSeatIds = favoriteIdsState.asStateFlow()
    private val feedbackEvents = Channel<String>(Channel.BUFFERED)
    val feedback: Flow<String> = feedbackEvents.receiveAsFlow()
    private var boundAccountId: String? = null
    private var boundRoute = AccessRoute.CAMPUS
    private val viaVpn get() = boundRoute == AccessRoute.WEB_VPN
    private var authenticated = false
    private var searchJob: Job? = null
    private var optionsJob: Job? = null
    private var roomsJob: Job? = null
    private var timesJob: Job? = null
    private var hubJob: Job? = null
    private var actionJob: Job? = null
    private var detailsJob: Job? = null
    private var locationJob: Job? = null
    private val pages = mutableMapOf<Int, SeatPage>()
    private val pageOffsets = mutableMapOf<Int, Int>()
    private val backendSeats = mutableMapOf<String, LibrarySeat>()
    private var requestedQuery: SeatQuery? = null
    private data class PageRequest(val query: SeatQuery, val index: Int, val offset: Int)
    private var failedPageRequest: PageRequest? = null
    private var requestedRoom: Pair<String, String?>? = null
    private var optionsReadFailed = false
    private var selectedDate: String? = null
    internal var vpnDraft: WebVpnDraft? = null
        private set
    private val extensionState = MutableStateFlow<List<LibraryOption>>(emptyList())
    val extensionTimes = extensionState.asStateFlow()
    private val mutationState = MutableStateFlow(false)
    val mutationBusy = mutationState.asStateFlow()
    private var lastActionMessage: String? = null
    private var optionsDate: LocalDate? = null
    private var pendingFavorite: NativeSeat? = null
    private var actionRefreshRequired = false
    private var verificationProof: VerificationProof? = null
    private val historyItems = mutableMapOf<String, LibraryHistoryItem>()

    fun bindAccount(id: String?, loggedIn: Boolean, initialSection: HubSection = HubSection.RESERVATIONS) {
        val route = accounts.route
        if (route != AccessRoute.WEB_VPN || id != vpnDraft?.accountId ||
            (id != null && accounts.isSignedOut(id))) vpnDraft = null
        if (boundAccountId == id && authenticated == loggedIn && boundRoute == route) {
            val label = accounts.accounts().find { it.id == id }?.let {
                if (it.label.isBlank()) it.username else "${it.label} · ${it.username}"
            }.orEmpty()
            searchState.update { it.copy(accountLabel = label) }
            return
        }
        cancelWork()
        while (feedbackEvents.tryReceive().isSuccess) { /* A new account must not consume the old account's queued notices. */ }
        boundAccountId?.let { repository.releaseSession(it) }
        boundAccountId = id
        boundRoute = route
        authenticated = loggedIn
        favoriteIdsState.value = if (loggedIn && id != null) favorites.seats(id).mapTo(mutableSetOf()) { it.id } else emptySet()
        pages.clear(); pageOffsets.clear(); backendSeats.clear(); requestedQuery = null; failedPageRequest = null
        requestedRoom = null; optionsReadFailed = false
        selectedDate = null; historyOffset = null; extensionState.value = emptyList()
        mutationState.value = false; lastActionMessage = null
        optionsDate = null; pendingFavorite = null; actionRefreshRequired = false
        verificationProof = null; historyItems.clear()
        searchState.value = SeatSearchState(accountLabel = accounts.accounts().find { it.id == id }?.let { "${it.label} · ${it.username}" }.orEmpty())
        val review = if (loggedIn && id != null && viaVpn) accounts.vpnReview(id) else null
        val section = if (loggedIn && review == null) initialSection else HubSection.RESERVATIONS
        hubState.value = LibraryHubState(section = section, reviewMessage = review?.message())
        openReview.value = review != null
        if (review != null) vpnDraft = null
        if (loggedIn && id != null && !viaVpn) refreshHub()
    }

    private fun account(): SavedAccount {
        check(authenticated && accounts.activeAccountId == boundAccountId && accounts.route == boundRoute) { "请先登录当前图书馆账号" }
        return accounts.accounts().find { it.id == boundAccountId }
            ?: throw IllegalStateException("账号已移除，请重新选择账号")
    }

    fun loadSearch(favorite: NativeSeat? = null, force: Boolean = false) {
        if (favorite != null) pendingFavorite = favorite
        if (optionsJob?.isActive == true || searchState.value.reservationBusy) return
        val today = LocalDate.now(ZoneId.of("Asia/Shanghai"))
        if (!force && optionsDate == today && searchState.value.options.isNotEmpty()) {
            pendingFavorite?.also { pendingFavorite = null }?.let(::selectSeat)
            return
        }
        searchJob?.cancel(); roomsJob?.cancel(); timesJob?.cancel()
        failedPageRequest = null
        requestedRoom = null
        optionsReadFailed = false
        val previousFilters = searchState.value.filters
        optionsJob = viewModelScope.launch {
            searchState.update { it.copy(loading = true, error = null, failedPage = null, roomsLoading = false, roomsError = null) }
            try {
                val options = searchRequests.options()
                currentCoroutineContext().ensureActive()
                require(options.dates.isNotEmpty()) { "图书馆暂未开放可预约日期，请稍后刷新" }
                val mapped = mapOf("onDate" to options.dates, "building" to options.buildings, "room" to options.rooms,
                    "hour" to options.durations, "startMin" to options.startTimes, "endMin" to options.endTimes,
                    "power" to options.powers, "window" to options.windows)
                    .mapValues { (_, list) -> list.map { SeatOption(it.value, it.label) } }
                val reconciled = SearchFilterPolicy.reconcile(previousFilters, mapped)
                val building = reconciled["building"].orEmpty()
                val needsRooms = building.isNotBlank() && building != "null"
                val filters = if (needsRooms) reconciled + ("room" to "null") else reconciled
                optionsDate = today
                pages.clear(); pageOffsets.clear(); requestedQuery = null; selectedDate = null
                searchState.update { it.copy(options = if (needsRooms) mapped + ("room" to emptyList()) else mapped,
                    filters = filters, seats = emptyList(), hasSearched = false,
                    page = 0, hasNextPage = false, total = null, resultsComplete = false, selectedSeat = null, startOptions = emptyList(), endOptions = emptyList(),
                    selectedStart = null, selectedEnd = null, verificationRequired = false,
                    reservationOutcomeUncertain = false, status = "可用日期与条件已更新，请查询座位") }
                if (needsRooms) loadRooms(building, previousFilters["room"])
                pendingFavorite?.also { pendingFavorite = null }?.let(::selectSeat)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                optionsReadFailed = true
                searchState.update { it.copy(error = searchRequests.userMessage(e)) }
            }
            finally { if (coroutineContext[Job]?.isActive == true) searchState.update { it.copy(loading = false) } }
        }
    }

    fun refreshSearch() = loadSearch(force = true)

    fun onForeground() {
        if (authenticated && searchState.value.options.isNotEmpty() &&
            optionsDate != LocalDate.now(ZoneId.of("Asia/Shanghai"))) loadSearch(force = true)
    }

    fun setFilter(key: String, value: String) {
        val current = searchState.value
        if (current.reservationBusy || optionsJob?.isActive == true) return
        if (key != "name" && current.options[key].orEmpty().none { it.value == value }) return
        if (key == "room" && (current.roomsLoading || current.roomsError != null)) return
        if (current.filters[key] == value) return
        searchJob?.cancel(); timesJob?.cancel(); pages.clear(); pageOffsets.clear(); requestedQuery = null
        failedPageRequest = null
        searchState.update { it.copy(filters = it.filters + (key to value), seats = emptyList(), hasSearched = false,
            page = 0, hasNextPage = false, total = null, resultsComplete = false, selectedSeat = null, error = null, status = null,
            loading = false, verificationRequired = false, failedPage = null) }
        if (key == "building") {
            loadRooms(value)
        }
    }

    private fun loadRooms(building: String, preferredRoom: String? = null) {
        roomsJob?.cancel()
        requestedRoom = building to preferredRoom
        searchState.update { it.copy(options = it.options + ("room" to emptyList()),
            filters = it.filters + ("room" to "null"), roomsLoading = true, roomsError = null) }
        roomsJob = viewModelScope.launch {
            try {
                val returned = searchRequests.rooms(building).map { SeatOption(it.value, it.label) }
                currentCoroutineContext().ensureActive()
                val rooms = (listOf(SeatOption("null", "不限区域")) + returned.filter { it.value.isNotBlank() && it.value != "null" })
                    .distinctBy { it.value }
                searchState.update { it.copy(options = it.options + ("room" to rooms),
                    filters = it.filters + ("room" to (preferredRoom?.takeIf { value -> rooms.any { it.value == value } } ?: "null"))) }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                searchState.update { it.copy(roomsError = searchRequests.userMessage(e)) }
            }
            finally { if (coroutineContext[Job]?.isActive == true) searchState.update { it.copy(roomsLoading = false) } }
        }
    }

    fun retryRooms() {
        val current = searchState.value
        if (current.reservationBusy || current.roomsLoading || optionsJob?.isActive == true || current.roomsError == null) return
        current.filters["building"]?.let { building ->
            loadRooms(building, requestedRoom?.takeIf { it.first == building }?.second)
        }
    }

    fun retrySearch() {
        if (searchState.value.loading || searchState.value.reservationBusy) return
        if (optionsReadFailed) { loadSearch(force = true); return }
        if (optionsDate != LocalDate.now(ZoneId.of("Asia/Shanghai"))) {
            loadSearch(force = true)
            return
        }
        failedPageRequest?.let { requestPage(it.index, it.offset, it.query); return }
        searchSeats()
    }

    private fun query(): SeatQuery = searchState.value.filters.let { f ->
        fun value(key: String) = f[key].orEmpty().ifBlank { "null" }
        SeatQuery(f["onDate"].orEmpty(), value("building"), value("room"), value("hour"), value("power"),
            value("window"), value("startMin"), value("endMin"), f["name"].orEmpty().trim())
    }

    fun searchSeats() {
        val current = searchState.value
        if (current.loading || current.reservationBusy || current.roomsLoading || current.roomsError != null) return
        val room = current.filters["room"]
        if (!room.isNullOrBlank() && room != "null" && current.options["room"].orEmpty().none { it.value == room }) return
        if (searchState.value.options.isEmpty()) { loadSearch(); return }
        if (optionsDate != LocalDate.now(ZoneId.of("Asia/Shanghai"))) { loadSearch(force = true); return }
        pages.clear(); pageOffsets.clear(); requestedQuery = query()
        searchState.update { it.copy(seats = emptyList(), hasSearched = true, page = 0,
            hasNextPage = true, total = null, resultsComplete = false) }
        requestPage(0, 0)
    }

    /** Follow the server's offsets until every result is in one list. Failed reads
     * retain their exact query/offset and the results already loaded. */
    private fun requestPage(pageIndex: Int, offset: Int, retryQuery: SeatQuery? = null) {
        val currentQuery = retryQuery ?: requestedQuery ?: return
        failedPageRequest = null
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            var request = PageRequest(currentQuery, pageIndex, offset)
            searchState.update { it.copy(loading = true, error = null, status = null, failedPage = null,
                resultsComplete = false, total = null, verificationRequired = false, verificationUserId = "") }
            try {
                while (true) {
                    val result = searchRequests.search(currentQuery, request.offset)
                    currentCoroutineContext().ensureActive()
                    if (result.verificationRequired) {
                        // A verification response is not the end of the result set.
                        failedPageRequest = request
                        searchState.update { it.copy(hasSearched = true, hasNextPage = true,
                            status = result.message.ifBlank { "请完成图片验证后继续加载座位" },
                            verificationRequired = true, verificationUserId = result.verificationUserId,
                            failedPage = request.index) }
                        break
                    }
                    pages[request.index] = result
                    pageOffsets[request.index] = request.offset
                    val loaded = linkedMapOf<String, LibrarySeat>()
                    pages.toSortedMap().values.forEach { page -> page.seats.forEach { loaded[it.id] = it } }
                    backendSeats.putAll(loaded)
                    val favoriteIds = boundAccountId?.let { id -> favorites.seats(id).map { it.id }.toSet() }.orEmpty()
                    val complete = result.nextOffset == null
                    searchState.update { it.copy(seats = loaded.values.map { seat ->
                        NativeSeat(seat.id, seat.label, seat.room, status = seat.status, available = seat.available,
                            localFavorite = seat.id in favoriteIds)
                    }, page = request.index, hasSearched = true, hasNextPage = !complete,
                        total = loaded.size.takeIf { complete }, resultsComplete = complete,
                        status = result.message.takeIf { it.isNotBlank() && (result.seats.isNotEmpty() || loaded.isEmpty()) },
                        verificationRequired = false, verificationUserId = "", error = null, failedPage = null) }
                    if (complete) break
                    val nextOffset = requireNotNull(result.nextOffset)
                    if (nextOffset < 0 || nextOffset in pageOffsets.values) {
                        // Keep the partial results, but never loop on a malformed
                        // cursor or claim that these are all matching seats.
                        searchState.update { it.copy(error = "图书馆返回了重复或异常的座位读取位置，请重新查询以获取完整结果") }
                        break
                    }
                    request = PageRequest(currentQuery, request.index + 1, nextOffset)
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                failedPageRequest = request
                searchState.update { it.copy(error = searchRequests.userMessage(e), failedPage = request.index,
                    hasNextPage = true, resultsComplete = false, total = null) }
            }
            finally { if (coroutineContext[Job]?.isActive == true) searchState.update { it.copy(loading = false) } }
        }
    }

    private fun nativeSeat(seat: LibrarySeat): NativeSeat = NativeSeat(seat.id, seat.label, seat.room,
        status = seat.status, available = seat.available,
        localFavorite = boundAccountId?.let { id -> favorites.seats(id).any { it.id == seat.id } } == true)

    // Kept for callers from older screen fixtures; results no longer paginate.
    fun nextPage() = Unit
    fun previousPage() = Unit

    fun toggleFavorite(seat: NativeSeat) {
        val id = boundAccountId ?: return
        if (!authenticated || accounts.activeAccountId != id || accounts.route != boundRoute) return
        val model = backendSeats[seat.id] ?: LibrarySeat(seat.id, seat.name, seat.location, seat.status, seat.available)
        val wasFavorite = favorites.seats(id).any { it.id == seat.id }
        favorites.toggle(id, model)
        favoriteIdsState.value = favorites.seats(id).mapTo(mutableSetOf()) { it.id }
        searchState.update { it.copy(seats = it.seats.map { shown -> if (shown.id == seat.id) shown.copy(localFavorite = !shown.localFavorite) else shown },
            selectedSeat = it.selectedSeat?.let { shown -> if (shown.id == seat.id) shown.copy(localFavorite = !shown.localFavorite) else shown }) }
        feedbackEvents.trySend(if (wasFavorite) "已取消收藏" else "已收藏座位")
        if (hubState.value.section == HubSection.FAVORITES) refreshHub()
    }

    fun selectSeat(seat: NativeSeat) = selectSeat(seat, null)

    private fun selectSeat(seat: NativeSeat, draft: WebVpnDraft?) {
        if (searchState.value.reservationBusy) return
        if (!seat.available) {
            searchState.update { it.copy(error = "该座位当前不可预约，请刷新后选择其他座位") }
            return
        }
        timesJob?.cancel()
        val onDate = searchState.value.filters["onDate"].orEmpty()
        if (onDate.isBlank()) { loadSearch(); return }
        // Search/options reads can outlive a switch to layout or favorites. Once a
        // seat has been explicitly chosen, only its time flow may update booking UI.
        searchJob?.cancel()
        optionsJob?.cancel()
        failedPageRequest = null
        selectedDate = onDate
        backendSeats.putIfAbsent(seat.id, LibrarySeat(seat.id, seat.name, seat.location, seat.status, seat.available))
        searchState.update { it.copy(selectedSeat = seat, startOptions = emptyList(), endOptions = emptyList(), selectedStart = null,
            selectedEnd = null, reservationBusy = true, loading = false, error = null, status = null,
            verificationRequired = false, verificationUserId = "", failedPage = null,
            reservationOutcomeUncertain = false) }
        timesJob = viewModelScope.launch {
            try {
                val current = account()
                val result = functions.startTimes(current, seat.id, onDate)
                val start = draft?.validStart(result)
                val ends = start?.let { functions.endTimes(current, seat.id, onDate, it) }
                val end = ends?.let { draft.validEnd(start, it) }
                currentCoroutineContext().ensureActive()
                val message = when {
                    result.verificationRequired -> result.message
                    ends?.verificationRequired == true -> ends.message
                    draft == null -> result.message
                    draft.start != start || draft.end != end -> "原时段已变化，请重新选择并确认"
                    else -> "已重新登录并核对座位与时段，请再次确认预约"
                }
                searchState.update { it.copy(startOptions = result.options.map { option -> SeatOption(option.value, option.label) },
                    selectedStart = start, selectedEnd = end,
                    endOptions = ends?.options.orEmpty().map { option -> SeatOption(option.value, option.label) },
                    status = message.ifBlank { null }, verificationRequired = result.verificationRequired || ends?.verificationRequired == true,
                    verificationUserId = ends?.verificationUserId ?: result.verificationUserId) }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { currentCoroutineContext().ensureActive(); searchState.update { it.copy(error = repository.userMessage(e)) } }
            finally { if (coroutineContext[Job]?.isActive == true) searchState.update { it.copy(reservationBusy = false) } }
        }
    }

    fun selectStart(value: String) {
        val state = searchState.value
        val seat = state.selectedSeat ?: return
        if (state.reservationBusy || state.startOptions.none { it.value == value }) return
        val onDate = selectedDate ?: return
        timesJob?.cancel()
        searchState.update { it.copy(selectedStart = value, selectedEnd = null, endOptions = emptyList(), reservationBusy = true, error = null) }
        timesJob = viewModelScope.launch {
            try {
                val result = functions.endTimes(account(), seat.id, onDate, value)
                currentCoroutineContext().ensureActive()
                searchState.update { it.copy(endOptions = result.options.map { option -> SeatOption(option.value, option.label) },
                    status = result.message.ifBlank { null }, verificationRequired = result.verificationRequired,
                    verificationUserId = result.verificationUserId) }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { currentCoroutineContext().ensureActive(); searchState.update { it.copy(error = repository.userMessage(e)) } }
            finally { if (coroutineContext[Job]?.isActive == true) searchState.update { it.copy(reservationBusy = false) } }
        }
    }

    fun selectEnd(value: String) {
        if (searchState.value.endOptions.any { it.value == value }) searchState.update { it.copy(selectedEnd = value) }
    }

    fun dismissReservation() {
        if (searchState.value.reservationBusy) return
        timesJob?.cancel()
        searchState.update { it.copy(selectedSeat = null, status = null, error = null) }
    }

    /** The screen asks for a final confirmation before invoking this mutation. Never auto-retry it. */
    fun confirmReservation() {
        val state = searchState.value
        if (state.reservationBusy || state.verificationRequired || state.reservationOutcomeUncertain) return
        val seat = state.selectedSeat ?: return
        val start = state.startOptions.find { it.value == state.selectedStart } ?: return
        val end = state.endOptions.find { it.value == state.selectedEnd } ?: return
        timesJob = viewModelScope.launch {
            var submitted = false
            searchState.update { it.copy(reservationBusy = true, error = null, status = "正在确认可用时段…") }
            try {
                val current = account()
                if (viaVpn) accounts.vpnReview(current.id)?.let {
                    showReview(it)
                    return@launch
                }
                val onDate = requireNotNull(selectedDate)
                val selection = ReservationSelection(onDate, backendSeats.getValue(seat.id), LibraryOption(start.value, start.label), LibraryOption(end.value, end.label))
                val freshStarts = functions.startTimes(current, seat.id, onDate)
                val freshEnds = functions.endTimes(current, seat.id, onDate, start.value)
                if (freshStarts.verificationRequired || freshEnds.verificationRequired) {
                    searchState.update { it.copy(verificationRequired = true, verificationUserId = freshStarts.verificationUserId.ifBlank { freshEnds.verificationUserId }, status = "正在自动处理学校图片验证") }; return@launch
                }
                require(freshStarts.options.any { it.value == start.value } && freshEnds.options.any { it.value == end.value }) {
                    "该时段已不可预约，请重新选择座位或时间"
                }
                val review = if (viaVpn) WebVpnReview.from(selection) else null
                if (review != null) {
                    searchState.update { it.copy(status = "正在核对已有预约…") }
                    val history = functions.history(current)
                    if (review.alreadyListed(history.items)) {
                        feedbackEvents.trySend("我的预约已有匹配记录，本次未重复提交")
                        searchState.update { it.copy(selectedSeat = null, status = null) }
                        requestReview()
                        return@launch
                    }
                }
                val prepared = functions.prepareReservation(current, selection).let { form ->
                    val proof = verificationProof?.takeIf { it.accountId == current.id && System.currentTimeMillis() - it.validatedAt in 0..120_000 }
                    if (proof != null) form.copy(verificationAuthId = proof.authId) else form
                }
                if (prepared.verificationRequired && prepared.verificationAuthId == null) {
                    searchState.update { it.copy(verificationRequired = true, status = "正在自动处理学校图片验证") }; return@launch
                }
                val result = functions.reserve(current, prepared) {
                    if (review != null) {
                        WebVpnSessions.active(current)
                        accounts.saveVpnReview(current.id, review)
                    }
                    submitted = true
                    feedbackEvents.trySend("正在提交预约…")
                }
                verificationProof = null
                if (review != null) {
                    if (result.success || result.outcomeUncertain) {
                        val pending = review.copy(accepted = result.success)
                        if (pending.accepted) accounts.saveVpnReview(current.id, pending)
                        showReview(pending)
                        return@launch
                    }
                    accounts.clearVpnReview(current.id)
                }
                searchState.update { it.copy(selectedSeat = if (result.success) null else it.selectedSeat, status = result.message,
                    reservationOutcomeUncertain = if (viaVpn) result.outcomeUncertain
                        else !result.success && result.message.contains("确认结果")) }
                feedbackEvents.trySend(if (result.success) "预约成功" else result.message)
                refreshHub()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (submitted && viaVpn) {
                    verificationProof = null
                    val pending = boundAccountId?.let { runCatching { accounts.vpnReview(it) }.getOrNull() }
                    if (pending != null) {
                        showReview(pending)
                        return@launch
                    }
                }
                val message = when {
                    submitted -> repository.userMessage(e) + "。请在我的预约中确认结果，再决定是否重试"
                    viaVpn -> "未提交预约。" + repository.userMessage(e)
                    else -> repository.userMessage(e)
                }
                searchState.update { it.copy(status = null, error = message, reservationOutcomeUncertain = submitted) }
                feedbackEvents.trySend(message)
            }
            finally { if (coroutineContext[Job]?.isActive == true) searchState.update { it.copy(reservationBusy = false) } }
        }
    }

    private fun showReview(review: WebVpnReview) {
        vpnDraft = null
        searchState.update { it.copy(selectedSeat = null, error = null, status = null, reservationOutcomeUncertain = true) }
        requestReview(review.message())
    }

    private fun requestReview(message: String? = null) {
        // Confirmation may have started inside the favorites section of the same tab.
        hubJob?.cancel()
        dismissRecord()
        historyItems.clear()
        historyOffset = null
        hubState.value = LibraryHubState(reviewMessage = message)
        openReview.value = true
    }

    fun reviewOpened() { openReview.value = false }

    fun acknowledgeReview() {
        val id = boundAccountId ?: return
        val state = hubState.value
        if (!viaVpn || !authenticated || state.section != HubSection.RESERVATIONS ||
            state.loading || state.error != null || !state.reviewReady) return
        runCatching { accounts.clearVpnReview(id) }.onSuccess {
            hubState.update { it.copy(reviewReady = false, reviewMessage = null) }
        }.onFailure { feedbackEvents.trySend("无法保存核对状态，请重试") }
    }

    fun refreshHub() {
        if (actionJob?.isActive == true) return
        refreshHub(null)
    }

    fun refreshHome(force: Boolean = false) {
        if (!authenticated || actionJob?.isActive == true || hubState.value.loading) return
        if (force || hubState.value.currentStatus.isBlank()) refreshHub(null, forHome = true)
    }

    private fun refreshHub(retainedError: String?, retainedWifiGuidance: String? = null, forHome: Boolean = false) {
        hubJob?.cancel()
        detailsJob?.cancel()
        locationJob?.cancel()
        val section = hubState.value.section
        hubJob = viewModelScope.launch {
            hubState.update { it.copy(loading = true, error = retainedError,
                actions = if (actionRefreshRequired) emptyList() else it.actions,
                currentReservation = it.currentReservation?.let { record -> if (actionRefreshRequired) record.copy(canCancel = false) else record },
                records = if (actionRefreshRequired) it.records.map { record -> record.copy(canCancel = false) } else it.records,
                selectedRecord = it.selectedRecord?.let { record -> if (actionRefreshRequired) record.copy(canCancel = false) else record },
                detailsLoading = false, detailsError = null) }
            try {
                val current = account()
                var currentHistory: List<LibraryHistoryItem>? = null
                when (section) {
                    HubSection.RESERVATIONS -> {
                        val result = functions.history(current)
                        historyItems.clear()
                        // Fresh records restore cancellation independently of Wi-Fi-only seat actions.
                        actionRefreshRequired = false
                        // Avoid fetching other pages when only a pending submission needs reconciliation.
                        val resolvedItems = if (viaVpn) result.items else resolveHistoryItems(current, result.items)
                        // Keep duplicates for submission reconciliation, but never render duplicate list keys
                        // or authorize a cancellation against an ambiguous server ID.
                        currentHistory = resolvedItems.groupBy { it.id }.values.map { matches ->
                            val item = matches.first()
                            if (matches.size == 1) item else item.copy(cancelPath = null, cancelMethod = null)
                        }
                        val records = currentHistory.map(::hubRecord)
                        val review = if (viaVpn) accounts.vpnReview(current.id) else null
                        val confirmed = review?.confirmedBy(resolvedItems) == true
                        if (confirmed) accounts.clearVpnReview(current.id)
                        hubState.update { it.copy(records = records, hasMore = result.nextOffset != null,
                            reviewMessage = review?.message(confirmed), reviewReady = review != null && !confirmed,
                            selectedRecord = it.selectedRecord?.let { selected -> records.firstOrNull { record -> record.id == selected.id } },
                            currentStatus = result.userStatus, notice = operationNotice(result.message)) }
                        historyOffset = result.nextOffset
                        if (review != null) return@launch
                    }
                    HubSection.FAVORITES -> {
                        val saved = favorites.seats(current.id)
                        saved.forEach { backendSeats[it.id] = it }
                        hubState.update { it.copy(favorites = saved.map { HubFavorite(it.id, it.label, it.room, local = true) },
                            hasMore = false, notice = operationNotice("收藏座位由你手动添加，仅保存在本机，按账号独立管理。")) }
                        historyOffset = null
                    }
                    HubSection.FREQUENT -> {
                        val server = functions.frequentSeats(current)
                        server.seats.forEach { backendSeats[it.id] = it }
                        hubState.update { it.copy(favorites = server.seats.map { HubFavorite(it.id, it.label, it.room) },
                            hasMore = false, notice = operationNotice("常用座位由图书馆系统根据使用记录生成，可在此快速选座。")) }
                        historyOffset = null
                    }
                    HubSection.VIOLATIONS -> {
                        val result = functions.violations(current)
                        historyItems.clear()
                        val records = result.items.map(::hubRecord)
                        hubState.update { it.copy(records = records, hasMore = result.nextOffset != null,
                            selectedRecord = it.selectedRecord?.let { selected -> records.firstOrNull { record -> record.id == selected.id } },
                            notice = operationNotice(result.message)) }
                        historyOffset = result.nextOffset
                    }
                }
                if (viaVpn && section != HubSection.RESERVATIONS && !forHome) return@launch
                val user = functions.userState(current)
                val currentReservation = CurrentReservationDetails.readReservation(user, currentHistory,
                    readHistory = { functions.history(current).items },
                    readDetails = { functions.reservationDetails(current, it) })
                currentCoroutineContext().ensureActive()
                val currentDetails = currentReservation?.let(CurrentReservationDetails::canonicalDetails).orEmpty()
                val currentRecord = currentReservation?.let { item ->
                    hubRecord(item).copy(details = currentDetails,
                        canCancel = item.cancelPath != null && CurrentReservationDetails.isAwaitingCheckIn(item))
                }
                actionRefreshRequired = false
                hubState.update { it.copy(currentStatus = user.status, currentDetails = currentDetails,
                    currentReservation = currentRecord,
                    actions = user.actions.map(::hubAction), actionMessage = retainedWifiGuidance ?: user.actionMessage,
                    requiresLibraryWifi = user.requiresLibraryWifi || retainedWifiGuidance != null, error = retainedError) }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { hubState.update { it.copy(error = listOfNotNull(retainedError, repository.userMessage(e)).joinToString("\n"),
                currentReservation = null, actions = emptyList(), actionMessage = if (viaVpn) "请重新核对预约记录。"
                    else "当前预约状态同步失败，请连接校园网或图书馆 Wi-Fi 后刷新。") } }
            finally { if (coroutineContext[Job]?.isActive == true) hubState.update { it.copy(loading = false) } }
        }
    }

    private var historyOffset: Int? = null
    private fun operationNotice(message: String) = listOfNotNull(lastActionMessage, message.takeIf { it.isNotBlank() }).joinToString("\n").ifBlank { null }

    /**
     * The list endpoint can expose a summary such as “已完成” while the linked
     * detail page carries the explicit user-facing state “结束使用”. Resolve those
     * ambiguous completed records before rendering the collapsed history cards.
     * A detail read failure leaves the original list item intact.
     */
    private suspend fun resolveHistoryItems(account: SavedAccount, items: List<LibraryHistoryItem>): List<LibraryHistoryItem> =
        items.map { item ->
            if (item.detailPath != null && item.status in setOf("", "已完成")) {
                try { functions.reservationDetails(account, item) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { item }
            } else item
        }

    private fun hubRecord(item: LibraryHistoryItem): HubRecord {
        historyItems[item.id] = item
        return HubRecord(item.id, item.title.ifBlank { "座位记录" }, item.status, item.details,
            canCancel = hubState.value.section == HubSection.RESERVATIONS && item.cancelPath != null,
            schedule = item.schedule)
    }

    fun openRecord(record: HubRecord) {
        if (hubState.value.loading || actionJob?.isActive == true) return
        detailsJob?.cancel()
        val item = historyItems[record.id] ?: return
        hubState.update { it.copy(selectedRecord = record, detailsLoading = item.detailPath != null, detailsError = null) }
        if (item.detailPath == null) return
        detailsJob = viewModelScope.launch {
            try {
                val details = functions.reservationDetails(account(), item)
                val resolved = hubRecord(details).let { record ->
                    if (actionRefreshRequired) record.copy(canCancel = false) else record
                }
                hubState.update { state ->
                    state.copy(
                        // Keep the list card in sync with the authoritative detail
                        // response. The list can carry a summary status while the
                        // detail page exposes a distinct state such as “结束使用”.
                        records = state.records.map { record -> if (record.id == resolved.id) resolved else record },
                        selectedRecord = resolved,
                        detailsLoading = false,
                        detailsError = null,
                    )
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { hubState.update { it.copy(detailsError = repository.userMessage(e), detailsLoading = false) } }
        }
    }

    fun dismissRecord() {
        detailsJob?.cancel()
        val locating = locationJob?.isActive == true
        locationJob?.cancel()
        hubState.update { it.copy(selectedRecord = null, detailsLoading = false, detailsError = null,
            loading = if (locating) false else it.loading) }
    }

    /** Only read missing receipt fields; locating a seat never submits a reservation action. */
    fun locateRecord(record: HubRecord, onReady: (ReservationMapTarget) -> Unit) {
        if (hubState.value.loading || actionJob?.isActive == true || locationJob?.isActive == true) return
        val item = historyItems[record.id] ?: return
        val direct = reservationMapTarget(record.details, record.schedule)
        if (direct != null) { onReady(direct); return }
        locationJob = viewModelScope.launch {
            hubState.update { it.copy(loading = true) }
            try {
                val current = account()
                val resolved = if (item.detailPath != null) functions.reservationDetails(current, item) else item
                currentCoroutineContext().ensureActive()
                val target = reservationMapTarget(resolved.details, resolved.schedule)
                if (target == null) feedbackEvents.trySend("这条预约缺少明确的日期、区域或座位号，暂时无法定位，请查看详情")
                else {
                    val updated = hubRecord(resolved)
                    hubState.update { it.copy(loading = false, records = it.records.map { old -> if (old.id == updated.id) updated else old }) }
                    onReady(target)
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { feedbackEvents.trySend(repository.userMessage(e)) }
            finally { if (coroutineContext[Job]?.isActive == true) hubState.update { it.copy(loading = false) } }
        }
    }

    fun selectMappedSeat(seat: LibrarySeat, onDate: String) {
        if (searchState.value.reservationBusy || !seat.available) return
        vpnDraft = null
        backendSeats[seat.id] = seat
        searchState.update { it.copy(filters = it.filters + ("onDate" to onDate)) }
        selectSeat(nativeSeat(seat))
    }

    /** Called once the pending read or reservation has ended. A dispatched POST is never a draft. */
    internal fun rememberVpnSelection(map: NativeMapState) {
        val state = searchState.value
        if (!authenticated || !viaVpn || state.reservationBusy || state.reservationOutcomeUncertain) return
        val id = boundAccountId ?: return
        val seat = state.selectedSeat ?: return
        val date = selectedDate ?: return
        val layout = map.layout?.takeIf { layout ->
            map.filters["onDate"] == date && layout.cells.any { it.seat?.id == seat.id && !it.localOnly }
        }
        // Search results and saved seats carry a room name but may not have loaded a map yet.
        vpnDraft = WebVpnDraft(id, date, layout?.roomId, layout?.roomName ?: seat.location,
            seat.id, seat.name, state.selectedStart, state.selectedEnd)
    }

    internal fun resumeVpnSelection(draft: WebVpnDraft, map: NativeMapState) {
        if (vpnDraft !== draft || !authenticated || !viaVpn || boundAccountId != draft.accountId) return
        vpnDraft = null
        val seat = draft.recheck(account(), map)
        if (seat == null) {
            feedbackEvents.trySend("原日期或座位已不可用，请重新选择")
            return
        }
        backendSeats[seat.id] = seat
        searchState.update { it.copy(filters = it.filters + ("onDate" to draft.date)) }
        selectSeat(nativeSeat(seat), draft)
    }

    fun verificationCompleted(proof: VerificationProof, resumeSearch: Boolean = true) {
        if (proof.accountId != boundAccountId || !authenticated || System.currentTimeMillis() - proof.validatedAt !in 0..120_000) return
        repository.releaseSession(proof.accountId)
        verificationProof = proof
        searchState.update { it.copy(verificationRequired = false, verificationUserId = "", status = "图片验证已自动完成") }
        if (resumeSearch) {
            val current = searchState.value
            when {
                current.selectedSeat == null -> retrySearch()
                current.startOptions.isEmpty() -> selectSeat(current.selectedSeat)
                current.endOptions.isEmpty() && current.selectedStart != null -> selectStart(current.selectedStart)
            }
        }
    }

    fun cancelRecord(record: HubRecord) {
        if (hubState.value.loading || actionJob?.isActive == true || actionRefreshRequired || !record.canCancel) return
        val item = historyItems[record.id] ?: return
        val hub = hubState.value
        if (hub.section != HubSection.RESERVATIONS || item.cancelPath == null ||
            (record != hub.currentReservation && record != hub.selectedRecord && record !in hub.records)) return
        detailsJob?.cancel()
        actionJob = viewModelScope.launch {
            mutationState.value = true
            actionRefreshRequired = true
            hubState.update { it.copy(loading = true, error = null, actions = emptyList(),
                currentReservation = it.currentReservation?.copy(canCancel = false),
                records = it.records.map { record -> record.copy(canCancel = false) }, selectedRecord = null,
                detailsLoading = false, detailsError = null) }
            var error: String? = null
            try {
                val current = account()
                feedbackEvents.trySend("正在取消预约…")
                val result = functions.cancelHistory(current, item)
                lastActionMessage = result.message
                feedbackEvents.trySend(if (result.success) "取消预约成功" else result.message)
            }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                val message = repository.userMessage(e) + "；请同步记录核实取消结果"
                error = message
                feedbackEvents.trySend(message)
            }
            finally { if (coroutineContext[Job]?.isActive == true) { mutationState.value = false; hubState.update { it.copy(loading = false) } } }
            refreshHub(error)
        }
    }

    fun selectHubSection(section: HubSection) {
        if (actionJob?.isActive == true || (hubState.value.loading && hubState.value.section == section)) return
        hubJob?.cancel()
        dismissRecord()
        historyItems.clear(); historyOffset = null
        hubState.update { it.copy(section = section, records = emptyList(), favorites = emptyList(), hasMore = false, notice = null) }
        refreshHub()
    }

    fun loadMoreHistory() {
        if (hubState.value.loading || actionJob?.isActive == true || hubState.value.section in setOf(HubSection.FAVORITES, HubSection.FREQUENT)) return
        val offset = historyOffset ?: return
        val section = hubState.value.section
        hubJob = viewModelScope.launch {
            hubState.update { it.copy(loading = true, error = null) }
            try {
                val current = account()
                val result = if (section == HubSection.VIOLATIONS) functions.violations(current, offset) else functions.history(current, offset)
                historyOffset = result.nextOffset
                val items = if (!viaVpn && section == HubSection.RESERVATIONS) resolveHistoryItems(current, result.items) else result.items
                val records = items.map(::hubRecord).map { record -> if (actionRefreshRequired) record.copy(canCancel = false) else record }
                hubState.update { it.copy(records = (it.records + records).distinctBy { record -> record.id },
                    hasMore = result.nextOffset != null, notice = operationNotice(result.message)) }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { hubState.update { it.copy(error = repository.userMessage(e)) } }
            finally { if (coroutineContext[Job]?.isActive == true) hubState.update { it.copy(loading = false) } }
        }
    }

    fun removeFavorite(item: HubFavorite) {
        if (!item.local || hubState.value.section != HubSection.FAVORITES) return
        val id = boundAccountId ?: return
        if (!authenticated || accounts.activeAccountId != id || accounts.route != boundRoute) return
        val existed = favorites.seats(id).any { it.id == item.id }
        favorites.remove(id, item.id)
        favoriteIdsState.value = favorites.seats(id).mapTo(mutableSetOf()) { it.id }
        if (existed) feedbackEvents.trySend("已取消收藏")
        refreshHub()
    }
    fun favoriteSeat(item: HubFavorite): NativeSeat = nativeSeat(backendSeats[item.id] ?: LibrarySeat(item.id, item.name, item.location,
        if (item.local) "收藏座位" else "常用座位", true))

    /** Fetch the current account's valid dates; choosing a favorite never changes destinations. */
    fun prepareFavoriteBooking(item: HubFavorite) {
        if (searchState.value.reservationBusy) return
        pendingFavorite = null
        searchJob?.cancel()
        failedPageRequest = null
        dismissReservation()
        searchState.update { it.copy(loading = optionsJob?.isActive == true,
            verificationRequired = false, verificationUserId = "") }
        backendSeats.putIfAbsent(item.id, LibrarySeat(item.id, item.name, item.location,
            if (item.local) "收藏座位" else "常用座位", true))
        loadSearch()
    }

    fun selectFavoriteDate(item: HubFavorite, onDate: String): Boolean {
        val state = searchState.value
        if (state.loading || state.reservationBusy || state.error != null || optionsJob?.isActive == true ||
            state.options["onDate"].orEmpty().none { it.value == onDate }) return false
        if (optionsDate != LocalDate.now(ZoneId.of("Asia/Shanghai"))) {
            loadSearch(force = true)
            return false
        }
        setFilter("onDate", onDate)
        // A saved/search result's availability belongs to its original date. Server time
        // options decide whether this favorite can be booked on the date chosen here.
        selectSeat(favoriteSeat(item).copy(available = true))
        return searchState.value.selectedSeat?.id == item.id
    }

    private fun hubAction(id: String): HubAction = when (id) {
        "checkIn" -> HubAction(id, "签到", "签到需要连接图书馆内部 Wi-Fi。请到馆并连接后，为当前预约签到。")
        "leave" -> HubAction(id, "暂离", "将当前座位标记为暂离，请按学校规定及时返回。")
        "resume" -> HubAction(id, "返回座位", "结束暂离，恢复使用当前座位。")
        "stopUsing" -> HubAction(id, "结束使用", "结束当前座位使用，座位将释放给其他同学。", true)
        "extend", "getTimeExtend" -> HubAction("getTimeExtend", "续约", "查看学校允许的可续约时段。")
        else -> HubAction(id, id, "操作当前预约")
    }

    fun performAction(action: HubAction) {
        if (viaVpn) return
        if (hubState.value.loading || actionJob?.isActive == true || actionRefreshRequired) return
        if (hubState.value.actions.none { it.id == action.id }) return
        actionJob = viewModelScope.launch {
            mutationState.value = true
            var refresh = false
            var attemptedMutation = false
            var retainedError: String? = null
            var retainedWifiGuidance: String? = null
            hubState.update { it.copy(loading = true, error = null) }
            try {
                if (action.id == "getTimeExtend") {
                    val times = functions.extensionTimes(account())
                    extensionState.value = times.options
                    if (times.options.isEmpty()) {
                        hubState.update { it.copy(notice = times.message) }
                        feedbackEvents.trySend(times.message)
                    }
                } else {
                    attemptedMutation = true
                    actionRefreshRequired = true
                    val result = functions.performAction(account(), action.id)
                    lastActionMessage = result.message
                    retainedWifiGuidance = result.message.takeIf { result.requiresLibraryWifi }
                    hubState.update { it.copy(notice = result.message,
                        actionMessage = retainedWifiGuidance ?: it.actionMessage,
                        requiresLibraryWifi = result.requiresLibraryWifi) }
                    feedbackEvents.trySend(if (result.success) confirmedActionFeedback(action.id) else result.message)
                    refresh = true
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                val message = repository.userMessage(e) + if (attemptedMutation) "；正在同步预约状态，请确认结果后再操作" else ""
                retainedError = message
                hubState.update { it.copy(error = retainedError, actions = if (attemptedMutation) emptyList() else it.actions) }
                feedbackEvents.trySend(message)
                refresh = attemptedMutation
            }
            finally { if (coroutineContext[Job]?.isActive == true) { mutationState.value = false; hubState.update { it.copy(loading = false) } } }
            // Preserve an action's location refusal through its automatic status read. A later
            // explicit refresh can dismiss it once the server no longer reports a restriction.
            if (refresh) refreshHub(retainedError, retainedWifiGuidance)
        }
    }

    fun extendReservation(value: String) {
        if (viaVpn) return
        if (actionJob?.isActive == true || actionRefreshRequired || extensionState.value.none { it.value == value }) return
        extensionState.value = emptyList()
        actionJob = viewModelScope.launch {
            mutationState.value = true
            var refresh = false
            var retainedError: String? = null
            var retainedWifiGuidance: String? = null
            actionRefreshRequired = true
            hubState.update { it.copy(loading = true, error = null) }
            try {
                val result = functions.performAction(account(), "extend", value)
                lastActionMessage = result.message
                retainedWifiGuidance = result.message.takeIf { result.requiresLibraryWifi }
                hubState.update { it.copy(notice = result.message,
                    actionMessage = retainedWifiGuidance ?: it.actionMessage,
                    requiresLibraryWifi = result.requiresLibraryWifi) }; refresh = true
                feedbackEvents.trySend(if (result.success) "续约成功" else result.message)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                val message = repository.userMessage(e) + "；正在同步预约状态，请确认结果后再操作"
                retainedError = message
                hubState.update { it.copy(error = retainedError, actions = emptyList()) }
                feedbackEvents.trySend(message)
                refresh = true
            }
            finally { if (coroutineContext[Job]?.isActive == true) { mutationState.value = false; hubState.update { it.copy(loading = false) } } }
            if (refresh) refreshHub(retainedError, retainedWifiGuidance)
        }
    }

    fun dismissExtension() { extensionState.value = emptyList() }

    private fun confirmedActionFeedback(action: String): String = when (action) {
        "checkIn" -> "签到成功"
        "leave" -> "暂离成功"
        "resume" -> "继续使用成功"
        "stopUsing" -> "结束使用成功"
        "extend" -> "续约成功"
        else -> "操作成功"
    }

    private fun cancelWork() { listOf(optionsJob, searchJob, roomsJob, timesJob, hubJob, actionJob, detailsJob, locationJob).forEach { it?.cancel() } }
    override fun onCleared() { cancelWork(); if (ocrResource.isInitialized()) ocrResource.value.close(); super.onCleared() }
}

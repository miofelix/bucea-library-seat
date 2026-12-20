package cn.edu.bucea.library

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import cn.edu.bucea.library.data.*
import cn.edu.bucea.library.ocr.DdddOcr
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.update

class MainViewModel internal constructor(application: Application, private val store: AccountStore) : AndroidViewModel(application) {
    constructor(application: Application) : this(application, AccountStore(application))
    private val appearanceStore = AppearanceStore(application)
    private val ocrResource = lazy { DdddOcr(application) }
    private val ocr by ocrResource
    private val repository by lazy { LibraryRepository(store, ocr) }
    private val mutableState = MutableStateFlow(LibraryUiState(themeColor = appearanceStore.themeColor))
    val state = mutableState.asStateFlow()
    private val pendingVpn = MutableStateFlow<WebVpnSignIn?>(null)
    internal val vpnSignIn = pendingVpn.asStateFlow()
    private var operation: Job? = null
    private var explicitlySignedOut = false
    private var lastRenewal: Pair<String?, Long>? = null

    init {
        try { syncAccounts(); refresh() }
        catch (_: Exception) { mutableState.update { it.copy(status = "无法读取账号存储，请清除应用数据后重新添加账号") } }
        viewModelScope.launch {
            WebVpnSessions.expired.collect { expired ->
                val current = state.value
                if (!current.viaVpn || current.activeAccountId != expired.accountId || !current.authenticated) return@collect
                if (expired.mismatch) {
                    mutableState.update { it.copy(authenticated = false, overview = null, vpnExpired = false,
                        status = VpnIdentityMismatch().message.orEmpty()) }
                } else {
                    mutableState.update { it.copy(vpnExpired = true, status = "WebVPN 登录已过期") }
                }
            }
        }
    }

    private fun syncAccounts() = mutableState.update { it.copy(
        accounts = store.accounts().map { account -> account.summary() }, activeAccountId = store.activeAccountId,
        autoLogin = store.autoLogin, autoSwitch = store.autoSwitch, route = store.route,
    ) }

    private fun run(block: suspend () -> Unit) {
        operation?.cancel()
        operation = viewModelScope.launch {
            mutableState.update { it.copy(busy = true) }
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { mutableState.update {
                val access = if (it.viaVpn) CampusAccess.UNKNOWN else CampusAccessPolicy.afterFailure(it.campusAccess, e)
                it.copy(status = if (access == CampusAccess.UNREACHABLE) "暂时无法访问图书馆，请检查校园网络或稍后重试" else repository.userMessage(e),
                    campusAccess = access, authenticated = false,
                    overviewStale = it.overviewStale || access == CampusAccess.UNREACHABLE)
            } }
            finally { if (coroutineContext[Job]?.isActive == true) mutableState.update { it.copy(busy = false) } }
        }
    }

    private suspend fun checkCampusAccess(): LibraryOverview {
        val checkJob = currentCoroutineContext()[Job]
        mutableState.update { it.copy(status = "正在检查校园访问…", overviewStale = true) }
        val overview = CampusAccessPolicy.check(repository::publicOverview) { access ->
            if (checkJob?.isActive != false) mutableState.update { it.copy(campusAccess = access) }
        }
        mutableState.update { it.copy(overview = overview, overviewStale = false) }
        return overview
    }

    fun refresh() = run {
        if (store.route == AccessRoute.WEB_VPN) {
            connectVpn(explicit = false)
            return@run
        }
        val overview = checkCampusAccess()
        val account = store.accounts().find { it.id == store.activeAccountId }
        if (account != null) {
            explicitlySignedOut = store.isSignedOut(account.id)
            if (account.password.isBlank()) mutableState.update { it.copy(authenticated = false,
                status = "请补填图书馆密码", overview = overview.copy(displayName = null)) }
            else if (!explicitlySignedOut && (store.autoLogin || state.value.authenticated)) loginAccounts(account)
            else if (explicitlySignedOut) mutableState.update {
                it.copy(authenticated = false, status = "已退出登录", overview = overview.copy(displayName = null))
            }
            else {
                val restored = repository.restore(account)
                mutableState.update { it.copy(authenticated = restored != null, status = if (restored != null) "已恢复登录状态" else "已连接校园网，点击登录",
                    overview = overview.copy(displayName = restored?.displayName)) }
            }
        } else mutableState.update { it.copy(status = if (it.accounts.isEmpty()) "已连接校园网，添加账号即可登录"
            else "请在「账号」选择要使用的学号") }
    }

    /** Recheck after returning from Wi-Fi settings without interrupting an active operation. */
    fun onForeground() {
        val current = state.value
        if (!current.viaVpn && CampusAccessPolicy.shouldRetryOnForeground(current.campusAccess, current.busy)) refresh()
    }

    fun login() = run {
        if (store.route == AccessRoute.WEB_VPN) {
            connectVpn(explicit = true)
            return@run
        }
        if (state.value.needsCredentials(AccessRoute.CAMPUS)) {
            mutableState.update { it.copy(loginPrompt = AccessRoute.CAMPUS) }
            return@run
        }
        val account = store.accounts().find { it.id == store.activeAccountId }
            ?: throw IllegalArgumentException("请先选择图书馆账号")
        checkCampusAccess()
        explicitlySignedOut = false
        store.setSignedOut(account.id, false)
        loginAccounts(account)
    }

    fun setRoute(route: AccessRoute) {
        val current = state.value
        if (current.route == route || !current.canChooseRoute || pendingVpn.value != null) return
        // Keep a working session and its destination intact if the user dismisses the password sheet.
        if (current.authenticated && current.needsCredentials(route)) {
            mutableState.update { it.copy(loginPrompt = route) }
            return
        }
        switchRoute(route)
        if (route == AccessRoute.WEB_VPN) run { connectVpn(explicit = false, promptForBinding = true) }
        else refresh()
    }

    private fun switchRoute(route: AccessRoute) {
        operation?.cancel()
        store.activeAccountId?.let(repository::releaseSession)
        WebVpnSessions.release()
        store.route = route
        mutableState.update { it.copy(route = route, authenticated = false, overview = null, overviewStale = true,
            campusAccess = CampusAccess.UNKNOWN, loginPrompt = null, vpnExpired = false, busy = false,
            status = "正在切换连接…") }
    }

    private suspend fun connectVpn(explicit: Boolean, promptForBinding: Boolean = false) {
        val account = store.accounts().find { it.id == store.activeAccountId }
        if (account == null && state.value.accounts.isNotEmpty()) {
            mutableState.update { it.copy(authenticated = false, status = "请在「账号」选择要使用的学号") }
            return
        }
        val signedOut = account != null && store.isSignedOut(account.id)
        val initial = vpnLoginStep(account, signedOut, explicit, store.autoLogin, triedRestore = false)
        if (initial == VpnLoginStep.BIND) {
            mutableState.update { it.copy(status = "请使用学校统一认证密码登录", authenticated = false,
                loginPrompt = AccessRoute.WEB_VPN.takeIf { explicit || promptForBinding }) }
            return
        }
        if (initial == VpnLoginStep.SIGNED_OUT) {
            mutableState.update { it.copy(authenticated = false, status = "已退出登录，请重新登录") }
            return
        }
        requireNotNull(account)
        mutableState.update { it.copy(status = "正在核对 WebVPN 登录状态…") }
        val overview = if (signedOut) null else repository.verifyVpn(account)
        if (overview != null) {
            acceptVpn(overview)
        } else if (explicit && account.vpn?.password.isNullOrBlank()) {
            mutableState.update { it.copy(authenticated = false, loginPrompt = AccessRoute.WEB_VPN,
                status = "请使用学校统一认证密码登录") }
        } else if (vpnLoginStep(account, false, explicit, store.autoLogin, triedRestore = true) == VpnLoginStep.AUTHENTICATE) {
            beginVpnSignIn(account, newBinding = false)
        } else {
            mutableState.update { it.copy(authenticated = false, status = "请重新登录图书馆") }
        }
    }

    fun dismissLogin() = mutableState.update { it.copy(loginPrompt = null) }

    fun submitLogin(username: String, password: String, label: String, rememberPassword: Boolean) {
        val current = state.value
        val destination = current.loginPrompt ?: return
        if (current.busy || pendingVpn.value != null || current.activeAccount?.username?.let { it != username } == true) return
        if (destination != current.route) switchRoute(destination) else dismissLogin()
        saveCredentials(username, password, label, rememberPassword)
    }

    fun saveCredentials(username: String, password: String, label: String, rememberPassword: Boolean) {
        val current = state.value
        if (current.busy || current.loginPrompt != null || pendingVpn.value != null || current.route != store.route) return
        if (!current.viaVpn) return saveAccount(username, password, label)
        try {
            val account = store.prepareVpn(username.trim(), password, label.trim())
            beginVpnSignIn(account, newBinding = true, rememberPassword = rememberPassword)
        } catch (error: IllegalArgumentException) {
            mutableState.update { it.copy(status = error.message ?: "请检查账号信息") }
        }
    }

    private fun beginVpnSignIn(account: SavedAccount, newBinding: Boolean, rememberPassword: Boolean = true) {
        WebVpnSessions.release()
        mutableState.update { it.copy(authenticated = false, overview = null, status = "请完成学校统一认证",
            loginPrompt = null, vpnExpired = false) }
        pendingVpn.value = WebVpnSignIn(account, newBinding, rememberPassword)
    }

    internal fun cancelVpnSignIn(request: WebVpnSignIn, message: String = "已取消 WebVPN 登录") {
        if (pendingVpn.value !== request) return
        pendingVpn.value = null
        mutableState.update { it.copy(status = message, authenticated = false) }
    }

    internal fun finishVpnSignIn(request: WebVpnSignIn, cookies: String) {
        if (pendingVpn.value !== request || !state.value.viaVpn) return
        pendingVpn.value = null
        run {
            mutableState.update { it.copy(status = "正在核对图书馆身份…") }
            val verified = request.accountToVerify()
            val overview = repository.verifyVpn(verified, cookies, request.newBinding)
                ?: throw LoginFailure(FailureKind.PROTOCOL, "无法恢复学校登录状态，请重新登录 WebVPN")
            syncAccounts()
            acceptVpn(overview)
            if (request.newBinding && verified.vpn?.password.isNullOrEmpty()) mutableState.update {
                it.copy(status = "已登录。统一认证密码未保存，会话过期后需再次登录")
            }
        }
    }

    internal suspend fun recognizeVpnCode(image: ByteArray) = ocr.recognize(image)

    fun renewVpn() {
        if (!state.value.viaVpn || !state.value.vpnExpired) return
        mutableState.update { it.copy(vpnExpired = false, authenticated = false, overview = null) }
        val now = android.os.SystemClock.elapsedRealtime()
        val id = state.value.activeAccountId
        // A repeated expiry immediately after renewal is a failed handoff, not another login request.
        if (lastRenewal?.let { it.first == id && now - it.second < 60_000L } == true) {
            mutableState.update { it.copy(status = "WebVPN 会话再次失效，请手动登录或切回校园网") }
            return
        }
        lastRenewal = id to now
        refresh()
    }

    private fun acceptVpn(overview: LibraryOverview) {
        mutableState.update { it.copy(authenticated = true, status = "已登录，登录状态已保存", overview = overview,
            overviewStale = false, loginPrompt = null, vpnExpired = false, campusAccess = CampusAccess.UNKNOWN) }
    }

    fun credentialsChanged() {
        operation?.cancel()
        store.activeAccountId?.let(repository::releaseSession)
        mutableState.update { it.copy(authenticated = false, overview = it.overview?.copy(displayName = null)) }
        refresh()
    }

    fun logout() = run {
        val account = store.accounts().find { it.id == store.activeAccountId }
            ?: throw IllegalArgumentException("请先选择账号")
        mutableState.update { it.copy(authenticated = false, status = "正在退出登录…") }
        val message = NativeAccountRepository(repository, store).logout(account)
        explicitlySignedOut = true
        mutableState.update { it.copy(authenticated = false, status = message,
            overview = it.overview?.copy(displayName = null)) }
    }

    private suspend fun loginAccounts(first: SavedAccount) {
        val candidates = listOf(first) + if (store.autoSwitch) store.accounts().filterNot {
            it.id == first.id || it.password.isBlank() || store.isSignedOut(it.id)
        } else emptyList()
        for ((index, account) in candidates.withIndex()) {
            store.activeAccountId = account.id
            syncAccounts()
            mutableState.update { it.copy(authenticated = false, overview = it.overview?.copy(displayName = null)) }
            try {
                val result = repository.login(account) { progress -> mutableState.update { it.copy(status = progress) } }
                mutableState.update { it.copy(authenticated = true,
                    overview = (it.overview ?: LibraryOverview()).copy(displayName = result.overview.displayName),
                    status = "已登录，登录状态已保存") }
                return
            } catch (e: LoginFailure) {
                if (e.kind != FailureKind.CREDENTIALS || index == candidates.lastIndex) throw e
                mutableState.update { it.copy(status = "当前账号登录失败，正在尝试下一个账号…") }
            }
        }
    }

    private fun saveAccount(username: String, password: String, label: String) {
        try {
            operation?.cancel()
            val old = store.accounts().firstOrNull { it.username == username.trim() }
            val wasSignedOut = old?.let { store.isSignedOut(it.id) } == true
            val account = store.save(username.trim(), password, label.trim())
            if (wasSignedOut) store.setSignedOut(account.id, true)
            repository.forgetCampus(account.id)
            syncAccounts()
            mutableState.update { it.copy(authenticated = false, overview = it.overview?.copy(displayName = null)) }
            login()
        } catch (e: Exception) { mutableState.update { it.copy(status = e.message ?: "保存失败") } }
    }

    fun renameAccount(id: String, label: String) {
        try {
            store.updateLabel(id, label)
            syncAccounts()
            mutableState.update { it.copy(status = "备注已更新") }
        } catch (error: Exception) {
            mutableState.update { it.copy(status = error.message ?: "备注更新失败") }
        }
    }

    fun selectAccount(id: String) {
        if (pendingVpn.value != null || store.accounts().none { it.id == id }) return
        WebVpnSessions.release()
        operation?.cancel(); store.activeAccountId = id; syncAccounts()
        mutableState.update { it.copy(authenticated = false, vpnExpired = false, overview = it.overview?.copy(displayName = null)) }
        login()
    }

    fun deleteAccount(id: String) {
        val removedActive = store.activeAccountId == id
        operation?.cancel()
        repository.forget(id)
        SeatFavoritesStore(getApplication()).clear(id)
        store.delete(id); syncAccounts()
        if (state.value.viaVpn && !removedActive) {
            mutableState.update { it.copy(busy = false, status = "账号已删除") }
            return
        }
        mutableState.update { it.copy(authenticated = false, busy = false, vpnExpired = false,
            status = if (it.viaVpn && it.accounts.isNotEmpty()) "账号已删除，请手动选择其他账号" else "账号已删除",
            overview = it.overview?.copy(displayName = null),
            campusAccess = if (it.campusAccess == CampusAccess.CHECKING) CampusAccess.UNKNOWN else it.campusAccess) }
        if (store.activeAccountId != null) refresh()
    }

    fun setAutoLogin(value: Boolean) { store.autoLogin = value; syncAccounts() }
    fun setAutoSwitch(value: Boolean) {
        if (!state.value.viaVpn) { store.autoSwitch = value; syncAccounts() }
    }
    fun setThemeColor(value: AppThemeColor) {
        appearanceStore.themeColor = value
        mutableState.update { it.copy(themeColor = value) }
    }
    override fun onCleared() {
        operation?.cancel()
        WebVpnSessions.release()
        if (ocrResource.isInitialized()) ocr.close()
        super.onCleared()
    }
}

package cn.edu.bucea.library.data

import android.util.Base64
import android.util.Log
import cn.edu.bucea.library.LibraryOverview
import cn.edu.bucea.library.ocr.DdddOcr
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.FormBody
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

enum class FailureKind { NETWORK, CREDENTIALS, CAPTCHA, PROTOCOL }
class LoginFailure(val kind: FailureKind, override val message: String) : IOException(message)
data class CaptchaChallenge(val fields: Map<String, String>, val id: String, val image: ByteArray)
data class LoginResult(val overview: LibraryOverview)

/** Disable HTTP follow-up replays as well as connection retries for WebVPN form submissions. */
internal class SingleSubmissionBody(private val form: FormBody) : RequestBody() {
    private val written = AtomicBoolean(false)
    override fun contentType() = form.contentType()
    override fun contentLength() = form.contentLength()
    override fun isOneShot() = true
    override fun writeTo(sink: BufferedSink) {
        if (!written.compareAndSet(false, true)) throw IOException("操作已发出，请核对结果")
        form.writeTo(sink)
    }
}

/** Only these GETs may recover a stale connection; mutation and unknown paths fail once. */
internal object LibraryReadPolicy {
    private val retryablePaths = setOf(
        "/", "/login", "/self", "/map", "/history", "/freeBook/fav", "/user/violations",
        "/auth/createCaptcha", "/freeBook/ajaxGetRooms", "/freeBook/ajaxSearch",
        "/freeBook/ajaxGetTime", "/freeBook/ajaxGetEndTime", "/apiExtend/getEndTime", "/mapBook/ajaxGetFloor",
        "/mapBook/ajaxGetRooms", "/mapBook/mapSummary", "/mapBook/getSeatsByRoom", "/user/viewMoreHistory",
        "/user/viewMoreViolations", "/user/getRollText", "/user/getTimeExtend",
    )

    fun permitsRetry(method: String, path: String): Boolean = method == "GET" && path.substringBefore('?') in retryablePaths
}

class LibraryRepository(private val store: AccountStore, private val ocr: DdddOcr) {
    companion object {
        // The official HTTPS entry point is reachable on library networks that reject the legacy IP.
        const val BASE_URL = "https://library.bucea.edu.cn/seat"

        /** 直连请求只允许访问图书馆官网。 */
        private const val ALLOWED_HOST = "library.bucea.edu.cn"

        /** BASE_URL 里的路径前缀（`/seat`）。为空时所有规范化都是恒等。 */
        val BASE_PATH: String = BASE_URL.toHttpUrl().encodedPath.trimEnd('/')

        /**
         * 把「站点绝对路径」还原成「相对站点根」的形式。
         *
         * 加了 `/seat` 前缀后，`/view` 实际是 `/seat/view`，但代码里大量地方
         * 仍按旧入口的写法比较（`encodedPath == "/view"`、重试白名单 `"/login"` 等）。
         * 统一在这里剥掉前缀，避免逐处改动引入遗漏。
         */
        fun stripBasePath(path: String): String {
            val prefix = BASE_PATH
            return when {
                prefix.isEmpty() -> path
                path == prefix -> "/"
                path.startsWith("$prefix/") -> path.removePrefix(prefix)
                else -> path
            }
        }
    }
    private data class Session(val jar: SessionCookieJar, val client: OkHttpClient, val readClient: OkHttpClient)
    private data class Reply(val code: Int, val headers: Headers, val body: String)
    private val sessions = mutableMapOf<String, Session>()

    private fun client(jar: SessionCookieJar? = null, route: AccessRoute = AccessRoute.CAMPUS): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS).readTimeout(12, TimeUnit.SECONDS)
        .callTimeout(20, TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .apply { if (jar != null) cookieJar(jar) }
        .addInterceptor { chain ->
            validate(chain.request(), route)
            chain.proceed(chain.request().newBuilder().header("User-Agent", "BUCEA-Library-Android/0.1").build())
        }.build()

    private fun validate(request: Request, route: AccessRoute) {
        val url = request.url
        if (route == AccessRoute.WEB_VPN) return WebVpnPolicy.checkRequest(url, request.method)
        if (url.host != ALLOWED_HOST || !WebVpnPolicy.https(url))
            throw LoginFailure(FailureKind.PROTOCOL, "已阻止离开校园内网的请求")
    }

    @Synchronized private fun session(id: String): Session = sessions.getOrPut(id) {
        val jar = SessionCookieJar(store, id)
        val base = client(jar)
        Session(jar, base, base.newBuilder().retryOnConnectionFailure(true).build())
    }

    private fun logFailure(request: Request, error: Throwable) {
        // No query, message, body, account, cookie or token is written to Logcat.
        val path = if (stripBasePath(request.url.encodedPath).startsWith("/cap/captcha/")) "/cap/captcha/[redacted]" else request.url.encodedPath
        Log.w("LibraryNetwork", "$path ${error.javaClass.simpleName} cause=${error.cause?.javaClass?.simpleName.orEmpty()}")
    }

    private suspend fun exchange(client: OkHttpClient, request: Request): Reply = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, error: IOException) {
                if (!call.isCanceled()) logFailure(request, error)
                if (continuation.isActive) continuation.resumeWithException(error)
            }
            override fun onResponse(call: Call, response: Response) {
                response.use {
                    try {
                        // Keep cancellation attached to the Call until body reading finishes.
                        val body = it.body?.string() ?: throw LoginFailure(FailureKind.PROTOCOL, "服务返回了空内容")
                        if (continuation.isActive) continuation.resume(Reply(it.code, it.headers, body))
                    } catch (error: Exception) {
                        if (error is IOException && !call.isCanceled()) logFailure(request, error)
                        if (continuation.isActive) continuation.resumeWithException(error)
                    }
                }
            }
        })
    }

    private suspend fun execute(client: OkHttpClient, request: Request, readClient: OkHttpClient? = null,
        route: AccessRoute = AccessRoute.CAMPUS): String {
        var next = request
        repeat(6) { hop ->
            validate(next, route)
            val chosen = if (LibraryReadPolicy.permitsRetry(next.method, stripBasePath(next.url.encodedPath))) readClient ?: client else client
            val response = exchange(chosen, next)
                if (response.code in listOf(301, 302, 303, 307, 308)) {
                    val target = response.headers["Location"]?.let { next.url.resolve(it) }
                        ?: throw LoginFailure(FailureKind.PROTOCOL, "服务跳转地址无效")
                    if (hop == 5) throw LoginFailure(FailureKind.PROTOCOL, "服务跳转次数过多")
                    if (route == AccessRoute.WEB_VPN) WebVpnPolicy.redirect(next.method, response.code, target)
                    val builder = next.newBuilder().url(target)
                    if (response.code == 303 || (response.code in listOf(301, 302) && next.method == "POST"))
                        builder.get().removeHeader("Content-Type").removeHeader("Content-Length")
                    next = builder.build()
                    validate(next, route)
                } else {
                    if (response.code !in 200..299) {
                        if (route == AccessRoute.WEB_VPN && response.code == 401) throw VpnLoginRequired()
                        val message = when {
                            route == AccessRoute.WEB_VPN -> "WebVPN 暂时无法访问图书馆（HTTP ${response.code}）"
                            response.code == 401 || response.code == 403 ->
                                "当前网络被图书馆服务拒绝（HTTP ${response.code}）。请连接校园网或图书馆 Wi-Fi，" +
                                    "完成校园网认证后点「重新检测连接」"
                            response.code in 500..599 -> "图书馆服务暂时不可用（HTTP ${response.code}），请稍后重试"
                            else -> "服务暂不可用（HTTP ${response.code}）"
                        }
                        throw LoginFailure(FailureKind.NETWORK, message)
                    }
                    return response.body
                }
        }
        throw LoginFailure(FailureKind.PROTOCOL, "服务跳转次数过多")
    }

    private suspend fun get(session: Session, path: String) = execute(session.client,
        Request.Builder().url(BASE_URL + path).build(), session.readClient)

    private val vpnClient by lazy { client(route = AccessRoute.WEB_VPN) }

    private fun checkRoute(account: SavedAccount) {
        check(account.route == store.route) { "访问方式已变更，请刷新" }
        if (account.route == AccessRoute.WEB_VPN) {
            check(account.vpn != null && account.id == store.activeAccountId && !store.isSignedOut(account.id)) {
                "请先登录当前 WebVPN 账号"
            }
        }
    }

    /** Test the cookie handoff against the real native transport before publishing it. */
    internal suspend fun verifyVpn(account: SavedAccount, cookieHeader: String? = null,
        newBinding: Boolean = false): LibraryOverview? = withContext(Dispatchers.IO) {
        require(account.route == AccessRoute.WEB_VPN && store.route == account.route && account.vpn != null)
        when {
            newBinding -> require(!cookieHeader.isNullOrBlank())
            cookieHeader != null -> require(store.activeAccountId == account.id)
            else -> checkRoute(account)
        }
        val candidate = WebVpnSessions.candidate(store, account, cookieHeader) ?: return@withContext null
        val body = try {
            vpnExchange(account, candidate, "/map", verifying = true)
        } catch (_: VpnLoginRequired) {
            if (!newBinding) WebVpnSessions.clear(store, account.id)
            return@withContext null
        } catch (error: VpnIdentityMismatch) {
            if (!newBinding) WebVpnSessions.clear(store, account.id)
            throw error
        }
        currentCoroutineContext().ensureActive()
        if (newBinding) store.saveVpn(account) else {
            // A cancelled or rejected login must not undo the user's explicit logout.
            check(store.activeAccountId == account.id && store.route == account.route)
            if (cookieHeader != null) store.setSignedOut(account.id, false)
        }
        WebVpnSessions.activate(store, candidate)
        LibraryHtml.overview(LibraryHtml.parse(body))
    }

    private suspend fun vpnExchange(account: SavedAccount, session: WebVpnSessions.Session,
        path: String, form: FormBody? = null, verifying: Boolean = false): String {
        val method = if (form == null) "GET" else "POST"
        val request = Request.Builder().url(WebVpnPolicy.url(path, method)).method(method, form?.let(::SingleSubmissionBody)).build()
        val client = vpnClient.newBuilder().cookieJar(session.jar).build()
        return try {
            val text = execute(client, request, route = AccessRoute.WEB_VPN)
            WebVpnPolicy.checkPage(path.substringBefore('?'), text, account.username)
            if (!verifying) {
                checkRoute(account)
                check(WebVpnSessions.active(account) === session) { "登录状态已变化，请刷新后重试" }
            }
            text
        } catch (error: IOException) {
            if (error is VpnLoginRequired || error is VpnIdentityMismatch) {
                WebVpnSessions.expire(store, session, error is VpnIdentityMismatch)
            }
            throw error
        }
    }

    suspend fun request(account: SavedAccount, path: String): String = withContext(Dispatchers.IO) {
        checkRoute(account)
        require(path.startsWith("/") && !path.startsWith("//")) { "功能路径无效" }
        if (account.route == AccessRoute.WEB_VPN)
            return@withContext vpnExchange(account, WebVpnSessions.active(account), path)
        get(session(account.id), path)
    }

    suspend fun post(account: SavedAccount, path: String, fields: Map<String, String>): String = withContext(Dispatchers.IO) {
        checkRoute(account)
        require(path.startsWith("/") && !path.startsWith("//")) { "功能路径无效" }
        val form = FormBody.Builder().apply { fields.forEach { (key, value) -> add(key, value) } }.build()
        if (account.route == AccessRoute.WEB_VPN)
            return@withContext vpnExchange(account, WebVpnSessions.active(account), path, form)
        execute(session(account.id).client, Request.Builder().url(BASE_URL + path).post(form).build())
    }

    suspend fun publicOverview(): LibraryOverview = withContext(Dispatchers.IO) {
        val base = client()
        val response = execute(base, Request.Builder().url("$BASE_URL/login?targetUri=%2F").build(),
            base.newBuilder().retryOnConnectionFailure(true).build())
        LibraryHtml.overview(LibraryHtml.parse(response))
    }

    suspend fun restore(account: SavedAccount): LibraryOverview? = withContext(Dispatchers.IO) {
        if (store.isSignedOut(account.id)) return@withContext null
        if (account.route == AccessRoute.WEB_VPN) return@withContext verifyVpn(account)
        val document = LibraryHtml.parse(get(session(account.id), "/"))
        if (LibraryHtml.authenticated(document, account.username)) LibraryHtml.overview(document) else null
    }

    suspend fun challenge(account: SavedAccount): CaptchaChallenge = withContext(Dispatchers.IO) {
        require(account.route == AccessRoute.CAMPUS && store.route == AccessRoute.CAMPUS)
        val activeSession = session(account.id)
        val fields = LibraryHtml.hiddenFields(LibraryHtml.parse(get(activeSession, "/login?targetUri=%2F")))
        val json = JSONObject(get(activeSession, "/auth/createCaptcha?_=${System.currentTimeMillis()}"))
        val data = json.getString("captchaImage")
        if (!data.startsWith("data:image/") || !data.contains(";base64,"))
            throw LoginFailure(FailureKind.PROTOCOL, "验证码格式已变更")
        CaptchaChallenge(fields, json.getString("captchaId"), Base64.decode(data.substringAfter(","), Base64.DEFAULT))
    }

    suspend fun submit(account: SavedAccount, challenge: CaptchaChallenge, answer: String): LibraryOverview = withContext(Dispatchers.IO) {
        require(account.route == AccessRoute.CAMPUS && store.route == AccessRoute.CAMPUS)
        val form = FormBody.Builder()
        challenge.fields.forEach { (name, value) -> if (name != "captchaId") form.add(name, value) }
        form.add("username", account.username).add("password", account.password)
            .add("captchaId", challenge.id).add("answer", answer.trim()).add("targetUri", "/")
        val document = LibraryHtml.parse(execute(session(account.id).client,
            Request.Builder().url("$BASE_URL/auth/signIn").post(form.build()).build()))
        if (LibraryHtml.authenticated(document, account.username)) {
            store.setSignedOut(account.id, false)
            return@withContext LibraryHtml.overview(document)
        }
        val error = LibraryHtml.error(document)
        val kind = when {
            error == "登录未成功，请检查账号密码或验证码" -> FailureKind.PROTOCOL
            error.contains("验证码") -> FailureKind.CAPTCHA
            listOf("密码", "不存在", "用户", "账号", "帐号").any { error.contains(it) } -> FailureKind.CREDENTIALS
            else -> FailureKind.PROTOCOL
        }
        throw LoginFailure(kind, error)
    }

    suspend fun login(account: SavedAccount, progress: (String) -> Unit): LoginResult {
        require(account.route == AccessRoute.CAMPUS && store.route == AccessRoute.CAMPUS)
        progress("正在检查已保存的登录状态…")
        restore(account)?.let { return LoginResult(it) }
        if (account.password.isBlank())
            throw LoginFailure(FailureKind.PROTOCOL, "请在「账号」编辑该学号，补填图书馆密码后使用校园网直连")
        var recognitionFailures = 0
        repeat(5) { attempt ->
            progress("正在自动识别验证码（${attempt + 1}/5）…")
            val challenge = challenge(account)
            val answer = try { ocr.recognize(challenge.image) } catch (e: CancellationException) { throw e }
            catch (_: Exception) { "" }
            if (answer.isBlank()) {
                recognitionFailures++
                if (recognitionFailures >= 3) throw LoginFailure(FailureKind.CAPTCHA, "验证码自动识别未通过，请稍后重试")
                return@repeat
            }
            progress("正在登录…")
            try { return LoginResult(submit(account, challenge, answer)) }
            catch (e: LoginFailure) { if (e.kind != FailureKind.CAPTCHA) throw e }
        }
        throw LoginFailure(FailureKind.CAPTCHA, "验证码自动识别未通过，请稍后重试")
    }

    @Synchronized fun forget(id: String) {
        WebVpnSessions.clear(store, id)
        forgetCampus(id)
    }

    @Synchronized fun forgetCampus(id: String) {
        sessions.remove(id)?.let { it.jar.invalidate(); it.client.dispatcher.cancelAll() }
        store.clearCookies(id)
    }

    /** Drop an in-memory session so another native repository's newer saved cookies are restored. */
    @Synchronized fun releaseSession(id: String) {
        sessions.remove(id)?.let { it.jar.invalidate(clearSaved = false); it.client.dispatcher.cancelAll() }
    }

    fun userMessage(error: Throwable): String = when (error) {
        is VpnIdentityMismatch, is VpnLoginRequired -> error.message.orEmpty()
        is LoginFailure -> error.message
        is IOException -> if (store.route == AccessRoute.WEB_VPN) "无法通过 WebVPN 访问图书馆，请检查网络或重新登录"
            else "无法连接图书馆，请确认已连接校园网或图书馆 Wi-Fi，再点击重试"
        else -> error.message?.take(120) ?: "操作失败，请重试"
    }
}

package cn.edu.bucea.library.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.util.Base64
import android.view.View
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import cn.edu.bucea.library.data.WebVpnPolicy
import cn.edu.bucea.library.data.WebVpnSignIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.HttpUrl
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayInputStream
import kotlin.coroutines.resume

internal enum class VpnAuthStep(val text: String, val manual: Boolean = false) {
    PORTAL("正在打开学校 WebVPN…"),
    SIGN_IN("正在进行学校统一认证…"),
    MANUAL("请在下方学校页面完成登录或验证", true),
    LIBRARY_LOGIN("图书馆还需要登录。请在下方选择统一平台，或输入该学号的图书馆凭据。", true),
    IMAGE_UNAVAILABLE("未能读取验证码，请在学校页面登录", true),
    CHECK_CODE("正在本机识别登录验证码…"),
    CODE_UNCLEAR("验证码未识别清楚，请在学校页面登录", true),
    FORM_CHANGED("请在学校页面确认登录方式", true),
    SUBMITTED("正在等待学校认证结果…"),
    LIBRARY("正在进入图书馆座位系统…"),
    VERIFY("正在交由应用核对图书馆身份…"),
}

/**
 * The app's only WebView. It has a short lifetime, no native bridge and no access to the
 * campus client's credentials or cookies. Only the confirmed map origin is handed to OkHttp.
 */
internal class WebVpnAuthBrowser(
    private val request: WebVpnSignIn,
    private val scope: CoroutineScope,
    private val recognize: suspend (ByteArray) -> String,
    private val report: (VpnAuthStep, String) -> Unit,
    private val onMap: (String) -> Unit,
    private val onError: (String) -> Unit,
) : WebViewClient() {
    private var browser: WebView? = null
    private var pageJob: Job? = null
    private var timeout: Job? = null
    private var done = false
    private var enteredLibrary = false
    private var manual = false
    private val cookies get() = CookieManager.getInstance()

    @SuppressLint("SetJavaScriptEnabled")
    fun create(context: Context): WebView {
        val view = WebView(context)
        browser = view
        view.apply {
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
            isSaveEnabled = false
            isSaveFromParentEnabled = false
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            settings.apply {
                allowContentAccess = false
                allowFileAccess = false
                javaScriptCanOpenWindowsAutomatically = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                cacheMode = WebSettings.LOAD_NO_CACHE
                setGeolocationEnabled(false)
                domStorageEnabled = true
                javaScriptEnabled = true
            }
            webViewClient = this@WebVpnAuthBrowser
        }
        cookies.setAcceptThirdPartyCookies(view, false)
        // This profile belongs to this app only. It must never carry an SSO identity into a new login.
        WebStorage.getInstance().deleteAllData()
        cookies.removeAllCookies {
            if (!done && browser === view) {
                startTimeout()
                view.loadUrl(WebVpnPolicy.PORTAL)
            }
        }
        return view
    }

    private fun startTimeout() {
        timeout?.cancel()
        timeout = scope.launch {
            delay(45_000)
            if (!manual && !done) fail("学校登录响应超时，请检查网络后重试")
        }
    }

    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        fail("学校认证页面已关闭，请重新登录")
        return true
    }

    fun close() {
        done = true
        pageJob?.cancel()
        timeout?.cancel()
        val view = browser ?: return
        browser = null
        view.stopLoading()
        view.webViewClient = WebViewClient()
        view.clearFormData()
        view.clearCache(true)
        view.clearHistory()
        view.destroy()
        cookies.removeAllCookies(null)
        WebStorage.getInstance().deleteAllData()
    }

    private fun fail(message: String) {
        if (done) return
        done = true
        onError(message)
    }

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        if (done) return true
        if (WebVpnPolicy.authUrl(request.url.toString()) != null) return false
        if (request.isForMainFrame) fail("学校认证跳转到了未支持的地址，已停止登录")
        return true
    }

    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
        if (!request.isForMainFrame && request.url.toString().startsWith("data:image/")) return null
        if (WebVpnPolicy.allowAuthResource(request.url.toString(), request.method)) return null
        return WebResourceResponse("text/plain", "utf-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(byteArrayOf()))
    }

    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
        if (request.isForMainFrame) fail("学校认证页面加载失败，请检查网络后重试")
    }

    override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
        if (request.isForMainFrame) fail("学校认证暂时不可用（HTTP ${response.statusCode}）")
    }

    override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
        if (done) return
        pageJob?.cancel()
        if (manual) startTimeout()
        manual = false
        val address = WebVpnPolicy.authUrl(url) ?: return fail("认证地址异常，已停止登录")
        report(if (enteredLibrary) VpnAuthStep.LIBRARY else VpnAuthStep.PORTAL, address.host)
    }

    // The WebVPN landing page also changes routes via history.pushState.
    override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
        if (done) return
        val current = WebVpnPolicy.authUrl(url) ?: return
        if (WebVpnPolicy.isPortalHome(current)) enterLibrary(view)
    }

    private fun enterLibrary(view: WebView) {
        if (enteredLibrary || done) return
        enteredLibrary = true
        report(VpnAuthStep.LIBRARY, WebVpnPolicy.LIBRARY_HOST)
        view.post { if (!done && view === browser) view.loadUrl(WebVpnPolicy.MAP) }
    }

    override fun onPageFinished(view: WebView, url: String) {
        if (done || view.url != url) return
        val current = WebVpnPolicy.authUrl(url) ?: return fail("认证地址异常，已停止登录")
        when {
            WebVpnPolicy.isPortalHome(current) -> enterLibrary(view)
            WebVpnPolicy.isMap(current) && enteredLibrary -> {
                val header = cookies.getCookie(WebVpnPolicy.MAP)
                if (header.isNullOrBlank()) return fail("学校未返回有效的登录会话，请重新登录")
                done = true
                report(VpnAuthStep.VERIFY, current.host)
                onMap(header)
            }
            current.host == WebVpnPolicy.LIBRARY_HOST && current.encodedPath == "/seat/login" -> {
                if (request.selectedSso) return handToUser(current)
                request.selectedSso = true
                pageJob = scope.launch {
                    if (view.evaluate(SELECT_SSO) != "true") handToUser(current)
                    else offerManualIfStillHere(view, url, current)
                }
            }
            current.host == WebVpnPolicy.SSO_HOST -> {
                if (!WebVpnPolicy.isSchoolSignIn(current) || request.attempted ||
                    request.account.vpn?.password.isNullOrEmpty()) return handToUser(current)
                request.attempted = true
                report(VpnAuthStep.SIGN_IN, current.host)
                pageJob = scope.launch {
                    try {
                        val next = signIn(view, url)
                        if (next.manual) handToUser(current, next)
                        else {
                            report(next, current.host)
                            offerManualIfStillHere(view, url, current)
                        }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        handToUser(current)
                    }
                }
            }
        }
    }

    private fun handToUser(address: HttpUrl, step: VpnAuthStep = VpnAuthStep.MANUAL) {
        if (done || WebVpnPolicy.authUrl(browser?.url.orEmpty()) != address) return
        timeout?.cancel()
        if (address.host == WebVpnPolicy.SSO_HOST) request.manualSso = true
        manual = true
        report(if (address.host == WebVpnPolicy.LIBRARY_HOST) VpnAuthStep.LIBRARY_LOGIN else step, address.host)
    }

    private suspend fun offerManualIfStillHere(view: WebView, url: String, address: HttpUrl) {
        delay(4500)
        if (!done && view.url == url) handToUser(address)
    }

    internal suspend fun readLoginImage(view: WebView, expectedUrl: String): ByteArray? {
        val url = WebVpnPolicy.authUrl(expectedUrl) ?: return null
        if (!WebVpnPolicy.isSchoolSignIn(url)) return null
        var picture: String? = null
        for (attempt in 0..10) {
            if (done || view.url != expectedUrl) return null
            val result = view.evaluate(READ_IMAGE)
            if (result.startsWith('"') && result.length <= 256_000) {
                picture = JSONTokener(result).nextValue() as? String
                if (picture != null) break
            }
            delay(200)
        }
        val image = picture?.takeIf { it.startsWith("data:image/png;base64,") } ?: return null
        return Base64.decode(image.substringAfter(','), Base64.DEFAULT)
    }

    /** At most one attempt, with the user's own saved login. Extra checks stay on the official page. */
    private suspend fun signIn(view: WebView, expectedUrl: String): VpnAuthStep {
        val binding = request.account.vpn ?: return VpnAuthStep.MANUAL
        val image = readLoginImage(view, expectedUrl) ?: return VpnAuthStep.IMAGE_UNAVAILABLE
        report(VpnAuthStep.CHECK_CODE, WebVpnPolicy.SSO_HOST)
        val code = recognize(image).trim()
        if (!code.matches(Regex("[0-9]{4}")) || done || view.url != expectedUrl) return VpnAuthStep.CODE_UNCLEAR
        // Recheck URL and the unchanged, empty login form in the page at evaluation time.
        val action = """
            (function() {
              if (window !== window.top || location.href !== new URL(${JSONObject.quote(expectedUrl)}).href) return false;
              const input = selector => Array.from(document.querySelectorAll(selector)).find(e => e.offsetWidth > 0);
              const user = input('input[name="username"],input.input.n');
              const pass = input('input[name="password"],input.input.p');
              const challenge = input('input[name="code"],input.input.tp_code');
              const submit = Array.from(document.querySelectorAll('input[type="button"],button,a#submitRole'))
                .find(e => e.offsetWidth > 0 && (e.value || e.textContent).replace(/\s/g, '') === '登录');
              if (!user || !pass || pass.type !== 'password' || !challenge || !submit ||
                  user.value || pass.value || challenge.value) return false;
              const put = (field, value) => {
                field.value = value;
                field.dispatchEvent(new Event('input', { bubbles: true }));
                field.dispatchEvent(new Event('change', { bubbles: true }));
              };
              put(user, ${JSONObject.quote(binding.username)});
              put(pass, ${JSONObject.quote(binding.password)});
              put(challenge, ${JSONObject.quote(code)});
              submit.click();
              return true;
            })()
        """.trimIndent()
        return if (view.evaluate(action) == "true") VpnAuthStep.SUBMITTED else VpnAuthStep.FORM_CHANGED
    }

    private suspend fun WebView.evaluate(expression: String): String = suspendCancellableCoroutine { continuation ->
        evaluateJavascript(expression) { result ->
            if (continuation.isActive) continuation.resume(result.orEmpty())
        }
    }

    private companion object {
        const val SELECT_SSO = """
            (function() {
              if (location.origin !== 'https://${WebVpnPolicy.LIBRARY_HOST}' ||
                  location.pathname !== '/seat/login') return false;
              const sso = Array.from(document.querySelectorAll('input[type="button"],button,a'))
                .find(el => (el.value || el.textContent).trim() === '从统一平台登录');
              if (!sso) return false;
              sso.click();
              return true;
            })()
        """
        const val READ_IMAGE = """
            (function() {
              if (location.origin !== 'https://${WebVpnPolicy.SSO_HOST}' || location.pathname !== '/sso/login')
                  return null;
              const image = Array.from(document.querySelectorAll('img.get-code-img,img.account_verify_code'))
                .find(el => el.offsetWidth > 0);
              if (!image || !image.complete || !image.naturalWidth || image.naturalWidth > 512 || image.naturalHeight > 256)
                  return null;
              const canvas = document.createElement('canvas');
              canvas.width = image.naturalWidth;
              canvas.height = image.naturalHeight;
              canvas.getContext('2d').drawImage(image, 0, 0);
              return canvas.toDataURL('image/png');
            })()
        """
    }
}

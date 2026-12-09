package cn.edu.bucea.library.data

import cn.edu.bucea.library.LibraryOverview
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode

object LibraryHtml {
    fun parse(html: String): Document = Jsoup.parse(html, LibraryRepository.BASE_URL + "/")

    /** Resolve school links while accepting both the proxy prefix and legacy paths. */
    fun schoolPath(target: String): String? {
        val base = (LibraryRepository.BASE_URL + "/").toHttpUrl()
        val url = base.resolve(target.trim()) ?: return null
        if (target.isBlank() || url.scheme != base.scheme || url.host != base.host || url.port != base.port ||
            url.username.isNotBlank() || url.password.isNotBlank()) return null
        return LibraryRepository.stripBasePath(url.encodedPath)
    }

    fun form(document: Document, path: String): Element? =
        document.select("form[action]").firstOrNull { schoolPath(it.attr("action")) == path }

    fun link(document: Document, path: String): Element? =
        document.select("a[href]").firstOrNull { schoolPath(it.attr("href")) == path }

    fun isLoginPage(document: Document): Boolean = form(document, "/auth/signIn") != null

    fun authenticated(document: Document, username: String): Boolean =
        document.selectFirst("#sysUsername")?.attr("value") == username &&
            link(document, "/logout") != null &&
            !isLoginPage(document)

    fun overview(document: Document): LibraryOverview {
        fun count(label: String): Int? = document.select(".imgdiv").firstOrNull { it.text().contains(label) }
            ?.selectFirst("p")?.text()?.toIntOrNull()
        return LibraryOverview(
            available = count("当前可用"), inUse = count("已使用"), awaitingSignIn = count("未签到"),
            displayName = document.select(".userInfor a[href]").firstOrNull { schoolPath(it.attr("href")) == "/user/password" }?.text(),
            notices = document.select(".left.notice").flatMap { source ->
                // The official page nests the occupancy summary inside the notice section.
                val notice = source.clone().apply { select(".imgdiv").remove() }
                notice.select("p, li").filter { item ->
                    item.parents().takeWhile { it != notice }.none { it.tagName() in setOf("p", "li") }
                }.flatMap(::noticeLines)
            },
        )
    }

    /** Keep source paragraph/list/line boundaries without treating punctuation as a separator. */
    private fun noticeLines(item: Element): List<String> {
        val lines = mutableListOf<String>()
        val text = StringBuilder()
        fun finishLine() {
            text.toString().replace(Regex("[\\s\\u00a0]+"), " ").trim().takeIf(String::isNotBlank)?.let(lines::add)
            text.clear()
        }
        fun append(node: Node) {
            when (node) {
                is TextNode -> text.append(node.text())
                is Element -> {
                    if (node.tagName() in setOf("script", "style")) return
                    if (node.tagName() == "br") {
                        finishLine()
                        return
                    }
                    val block = node != item && node.isBlock
                    if (block) finishLine()
                    node.childNodes().forEach(::append)
                    if (block) finishLine()
                }
            }
        }
        append(item)
        finishLine()
        return lines
    }

    fun hiddenFields(document: Document): Map<String, String> {
        val form = form(document, "/auth/signIn")
            ?: throw LoginFailure(FailureKind.PROTOCOL, "登录接口已变更，请稍后更新应用后重试")
        return form.select("input[type=hidden][name]").associate { it.attr("name") to it.attr("value") }
            .also { require(it["SYNCHRONIZER_TOKEN"].orEmpty().isNotBlank()) { "登录页面缺少校验令牌" } }
    }

    fun error(document: Document): String {
        document.selectFirst(".errors, .error, .alert-danger, #msgBoxDIV .msg")?.text()
            ?.takeIf { it.isNotBlank() }?.let { return it.take(200) }
        val scripts = document.select("script").joinToString("\n") { it.data() }
        val match = Regex("flashMsg\\s*=\\s*['\"]([^'\"]+)['\"]").find(scripts)
        return match?.groupValues?.get(1)?.take(200) ?: "登录未成功，请检查账号密码或验证码"
    }
}

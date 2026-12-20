package cn.edu.bucea.library.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import cn.edu.bucea.library.AccountSummary
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class WebVpnCredentials(val username: String, val password: String) {
    override fun toString() = "WebVpnCredentials([redacted])"
}

data class SavedAccount(
    val id: String, val username: String, val password: String, val label: String,
    val vpn: WebVpnCredentials? = null, val route: AccessRoute = AccessRoute.CAMPUS,
) {
    fun summary() = AccountSummary(id, username, label, vpn?.username, password.isNotBlank())
    override fun toString() = "SavedAccount([redacted])"
}

/** Credentials and per-account cookies are encrypted using a non-exportable device key. */
class AccountStore(context: Context) {
    private companion object { val keyLock = Any() }
    private val preferences = context.getSharedPreferences("library_vault", Context.MODE_PRIVATE)
    private val alias = "bucea_library_vault_v1"

    private fun key(): SecretKey = synchronized(keyLock) {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }

    private fun read(name: String): String? {
        val encoded = preferences.getString(name, null) ?: return null
        val bytes = Base64.decode(encoded, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
        return String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)), Charsets.UTF_8)
    }

    private fun write(name: String, value: String) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val bytes = cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        check(preferences.edit().putString(name, Base64.encodeToString(bytes, Base64.NO_WRAP)).commit()) {
            "无法保存账号，请检查设备存储空间"
        }
    }

    @Synchronized fun accounts(): List<SavedAccount> {
        val data = JSONArray(read("accounts") ?: "[]")
        val currentRoute = route
        return (0 until data.length()).map { i -> data.getJSONObject(i).let {
            val vpn = it.optJSONObject("webVpn")?.let { binding ->
                WebVpnCredentials(binding.getString("username"), binding.getString("password"))
            }
            SavedAccount(it.getString("id"), it.getString("username"), it.getString("password"), it.getString("label"), vpn, currentRoute)
        } }
    }

    @Synchronized fun save(username: String, password: String, label: String): SavedAccount {
        require(username.matches(Regex("[A-Za-z0-9]{4,30}"))) { "请输入正确的学号" }
        require(password.isNotBlank()) { "请输入密码" }
        val accounts = accounts().toMutableList()
        val old = accounts.find { it.username == username }
        val account = SavedAccount(old?.id ?: UUID.randomUUID().toString(), username, password,
            label.ifBlank { "图书馆账号" }, old?.vpn, route)
        accounts.removeAll { it.id == account.id }
        accounts.add(account)
        writeAccounts(accounts)
        clearCookies(account.id)
        setSignedOut(account.id, false)
        activeAccountId = account.id
        return account
    }

    /** Editing a binding must not replace the working account until native verification succeeds. */
    @Synchronized internal fun prepareVpn(username: String, login: String, password: String, label: String): SavedAccount {
        require(route == AccessRoute.WEB_VPN)
        require(username.matches(Regex("[A-Za-z0-9]{4,30}"))) { "请输入正确的图书馆学号" }
        require(login.isNotBlank() && login.length <= 80 && login.none { it.isISOControl() }) { "请输入统一认证账号" }
        val accounts = accounts()
        val old = accounts.find { it.username == username }
        return SavedAccount(old?.id ?: UUID.randomUUID().toString(), username, old?.password.orEmpty(),
            label.ifBlank { old?.label ?: "图书馆账号" }, WebVpnCredentials(login, password), route)
    }

    @Synchronized internal fun saveVpn(bound: SavedAccount) {
        require(route == AccessRoute.WEB_VPN && bound.vpn != null && bound.route == route)
        val accounts = accounts()
        require(accounts.none { it.id != bound.id && it.username == bound.username }) { "账号已经更改，请重新登录" }
        writeAccounts(accounts.filterNot { it.id == bound.id } + bound)
        WebVpnSessions.clear(this, bound.id)
        setSignedOut(bound.id, false)
        activeAccountId = bound.id
    }

    private fun writeAccounts(accounts: List<SavedAccount>) = write("accounts", JSONArray().apply {
        accounts.forEach { put(JSONObject().put("id", it.id).put("username", it.username)
            .put("password", it.password).put("label", it.label).put("webVpn", it.vpn?.let { vpn ->
                JSONObject().put("username", vpn.username).put("password", vpn.password)
            })) }
    }.toString())

    /** Update only the encrypted label, preserving credentials, cookies and account choices. */
    @Synchronized fun updateLabel(id: String, label: String): SavedAccount {
        val accounts = accounts()
        val index = accounts.indexOfFirst { it.id == id }
        require(index >= 0) { "账号不存在，请刷新账号列表" }
        val updated = accounts[index].copy(label = label.trim())
        writeAccounts(accounts.mapIndexed { position, account -> if (position == index) updated else account })
        return updated
    }

    @Synchronized fun delete(id: String) {
        val remaining = accounts().filterNot { it.id == id }
        writeAccounts(remaining)
        clearCookies(id)
        WebVpnSessions.clear(this, id)
        clearVpnReview(id)
        check(preferences.edit().remove("signed_out_$id").commit())
        if (activeAccountId == id) {
            activeAccountId = if (route == AccessRoute.WEB_VPN) null else remaining.firstOrNull()?.id
        }
    }

    var route: AccessRoute
        get() = if (preferences.getBoolean("web_vpn", false)) AccessRoute.WEB_VPN else AccessRoute.CAMPUS
        set(value) { preferences.edit().putBoolean("web_vpn", value == AccessRoute.WEB_VPN).apply() }

    var activeAccountId: String?
        get() = preferences.getString("active", null)
        set(value) { preferences.edit().putString("active", value).apply() }
    var autoLogin: Boolean
        get() = preferences.getBoolean("auto_login", true)
        set(value) { preferences.edit().putBoolean("auto_login", value).apply() }
    var autoSwitch: Boolean
        get() = preferences.getBoolean("auto_switch", false)
        set(value) { preferences.edit().putBoolean("auto_switch", value).apply() }

    fun cookies(id: String): String = read("cookies_$id") ?: "[]"
    fun saveCookies(id: String, json: String) = write("cookies_$id", json)
    fun clearCookies(id: String) { preferences.edit().remove("cookies_$id").commit() }

    internal fun vpnReview(id: String): WebVpnReview? {
        val data = JSONObject(read("review_vpn_$id") ?: return null)
        return WebVpnReview(data.getString("date"), data.getString("room"), data.getString("seat"),
            data.getString("start"), data.getString("end"), data.optBoolean("accepted"))
    }

    /** Save before dispatch so even process death leads to history first on the next login. */
    internal fun saveVpnReview(id: String, review: WebVpnReview) {
        check(route == AccessRoute.WEB_VPN && id == activeAccountId && !isSignedOut(id)) { "当前登录已切换，请重新选择" }
        write("review_vpn_$id", JSONObject().put("date", review.date).put("room", review.room)
            .put("seat", review.seat).put("start", review.start).put("end", review.end)
            .put("accepted", review.accepted).toString())
    }

    internal fun clearVpnReview(id: String) {
        check(preferences.edit().remove("review_vpn_$id").commit()) { "无法更新核对状态，请检查设备存储空间" }
    }

    fun isSignedOut(id: String): Boolean = preferences.getBoolean("signed_out_$id", false)
    fun setSignedOut(id: String, signedOut: Boolean) {
        check(preferences.edit().putBoolean("signed_out_$id", signedOut).commit()) {
            "无法保存退出状态，请检查设备存储空间"
        }
    }
}

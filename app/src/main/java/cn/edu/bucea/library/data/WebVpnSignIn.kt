package cn.edu.bucea.library.data

/** One foreground authentication. No password or verification code is put in saved UI state. */
internal class WebVpnSignIn(val account: SavedAccount, val newBinding: Boolean, val rememberPassword: Boolean = true) {
    // A configuration change must not issue a second automatic login.
    var attempted = false
    var selectedSso = false
    var manualSso = false

    // After a manual correction the original password may have been wrong. Never read the
    // replacement out of the school's form, or keep an unverified password for future logins.
    fun accountToVerify(): SavedAccount {
        val vpn = account.vpn ?: return account
        return if (newBinding && (manualSso || !rememberPassword)) account.copy(vpn = vpn.copy(password = "")) else account
    }
}

internal enum class VpnLoginStep { BIND, SIGNED_OUT, RESTORE, WAIT, AUTHENTICATE }

internal fun vpnLoginStep(account: SavedAccount?, signedOut: Boolean, explicit: Boolean,
    autoLogin: Boolean, triedRestore: Boolean): VpnLoginStep = when {
    account?.vpn == null -> VpnLoginStep.BIND
    !explicit && signedOut -> VpnLoginStep.SIGNED_OUT
    !triedRestore -> VpnLoginStep.RESTORE
    explicit || autoLogin && account.vpn.password.isNotBlank() -> VpnLoginStep.AUTHENTICATE
    else -> VpnLoginStep.WAIT
}

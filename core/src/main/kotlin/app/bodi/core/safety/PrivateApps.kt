package app.bodi.core.safety

/**
 * Apps whose screens are never sent to a model and never operated.
 *
 * On-device features such as reading the screen aloud still work here, because a blind person
 * needs their bank balance read to them and that needs no network.
 */
class PrivateApps(private val alsoPrivate: Set<String> = emptySet()) {

    fun isPrivate(packageName: String): Boolean {
        val p = packageName.lowercase()
        if (p in alsoPrivate) return true
        val parts = p.split('.', '_', '-')
        return EXACT_PARTS.any { it in parts } || CONTAINS.any { it in p }
    }

    /** Screens where approving something is the user's job alone. */
    fun isSystemConsent(packageName: String) = packageName in CONSENT || packageName.endsWith(".permissioncontroller") ||
        packageName.endsWith(".packageinstaller")

    private companion object {
        val EXACT_PARTS = setOf(
            "bank", "banking", "wallet", "venmo", "paypal", "zelle", "revolut", "monzo", "chime", "opay", "palmpay", "kuda",
            "moniepoint", "mpesa", "momo", "phonepe", "paytm", "alipay", "coinbase", "binance", "metamask", "authenticator",
            "bitwarden", "lastpass", "dashlane", "keepass", "onepassword", "keeper", "walletnfcrel", "paisa",
        )
        val CONTAINS = listOf("bank", "cashapp", "squareup.cash", "authenticator", "1password", "onepassword", "cryptowallet", "trustwallet")
        val CONSENT = setOf("com.android.systemui.media.projection", "com.android.vending.billing", "com.android.credentialmanager")
    }
}

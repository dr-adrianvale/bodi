package app.bodi.core.safety

import app.bodi.core.screen.ScreenSnapshot

/**
 * Apps whose screens are never sent to a model and never operated.
 *
 * On-device features such as reading the screen aloud still work here, because a blind person
 * needs their bank balance read to them and that needs no network.
 */
class PrivateApps(private val alsoPrivate: Set<String> = emptySet()) {

    fun isPrivate(packageName: String): Boolean = packageName.lowercase() in alsoPrivate || matches(packageName)

    /** Also catches an app that calls itself a bank, and a bank's website open in a browser. */
    fun isPrivate(screen: ScreenSnapshot): Boolean =
        isPrivate(screen.packageName) || NAME.containsMatchIn(screen.appName) ||
            screen.nodes.any { it.shortId in ADDRESS_BARS && matches(host(it.text)) }

    /** Another window, such as the other half of a split screen, would be in a photo of this one. */
    fun isBeside(screen: ScreenSnapshot) = screen.panes.any { it.owner != null && (isPrivate(it.packageName) || NAME.containsMatchIn(it.owner)) }

    private fun matches(id: String): Boolean {
        val p = id.lowercase()
        val parts = p.split('.', '_', '-')
        return EXACT_PARTS.any { it in parts } || CONTAINS.any { it in p }
    }

    private fun host(address: String) = address.trim().substringAfter("://").substringBefore('/').substringBefore('?')

    /** Screens where approving something is the user's job alone. */
    fun isSystemConsent(packageName: String) = packageName in CONSENT || packageName.endsWith(".permissioncontroller") ||
        packageName.endsWith(".packageinstaller")

    private companion object {
        val EXACT_PARTS = setOf(
            "bank", "banking", "wallet", "venmo", "paypal", "zelle", "revolut", "monzo", "chime", "opay", "palmpay", "kuda",
            "moniepoint", "mpesa", "momo", "phonepe", "paytm", "alipay", "coinbase", "binance", "metamask", "authenticator",
            "bitwarden", "lastpass", "dashlane", "keepass", "onepassword", "keeper", "walletnfcrel", "paisa",
            "chase", "wf", "infonow", "bofa", "citi", "citimobile", "capitalone", "usaa", "amex", "hsbc", "barclays", "natwest", "santander", "monese", "n26",
            "schwab", "robinhood", "vanguard", "kraken", "chipper", "wise", "transferwise",
        )
        val CONTAINS = listOf("bank", "cashapp", "squareup.cash", "authenticator", "1password", "onepassword", "cryptowallet", "trustwallet", "wellsfargo", "americanexpress", "lloyds", "fidelity", "starling", "etrade")
        val NAME = Regex("\\b(bank|banking|wallet|credit union|authenticator)\\b", RegexOption.IGNORE_CASE)
        val ADDRESS_BARS = setOf("url_bar", "location_bar_edit_text", "mozac_browser_toolbar_url_view", "url_field", "omnibarTextInput", "search_box_text")
        val CONSENT = setOf("com.android.systemui.media.projection", "com.android.vending.billing", "com.android.credentialmanager")
    }
}

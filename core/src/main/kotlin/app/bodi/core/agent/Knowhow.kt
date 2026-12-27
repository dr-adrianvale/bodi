package app.bodi.core.agent

/**
 * How common things are done in common apps, for a model that can only see one screen at a time.
 *
 * Given only while that app is in front. Apps change, so these are hints and never steps to follow blindly.
 */
object Knowhow {
    fun of(packageName: String): String? = HINTS.firstOrNull { (apps, _) -> apps.any { packageName == it || packageName.startsWith("$it.") } }?.second ?: if (BROWSERS.any { packageName.startsWith(it) }) BROWSER else if ("camera" in packageName.lowercase()) CAMERA else null

    /** Half of being somebody's eyes is telling them where to point. */
    private val CAMERA = """
To be their eyes, look with a question, such as what is in front of them, what a label, letter or banknote says, or whether two things match. No photo has to be taken, so leave the shutter alone unless they ask for one.
If it is dark, blurred or cut off, say how to move the phone, in a few words: further back, a little left, hold still, turn on the light. Then look again.
Read medicine, money and warnings exactly as written, say if you are not sure, and never use this to guide them across a road.
""".trim()

    private val BROWSERS = listOf("com.android.chrome", "com.sec.android.app.sbrowser", "org.mozilla.", "com.microsoft.emmx", "com.opera.", "com.brave.browser", "com.duckduckgo.mobile.android", "com.mi.globalbrowser", "com.UCMobile")

    private val BROWSER = """
Only to find something out, use web instead: it is quicker and needs no browser.
Go straight to a page with open_url, not by typing in the address bar. For a search: https://www.google.com/search?q= and the words, joined by plus signs.
A box about cookies, signing in, notifications or using the app often covers the page. Close it first: reject, not now, or its cross. If it can't be closed, go back and use another result.
Results marked sponsored are adverts, so skip them. Press a result by its title.
Pages are long and load late. Use read_screen with in_full or scroll down, and wait for a word you expect if little is there. If text seems missing, look.
A page's own menu is usually three lines at the top. The browser's menu, three dots, has find in page, which is the quickest way to a word on a long page. Back returns to the results.
In a form, press a field, type, then check it. The user types passwords and card numbers themselves.
""".trim()

    /** Other ways to get at something, for when the first one fails. */
    const val WAYS_ROUND = "Try another way before giving up: hold the item to bring up its options, look for a menu or “more”, scroll, search, look at a picture, or go back and come at it differently."

    /** For when it is about to stop after something failed. */
    const val KEEP_GOING = "That has not worked yet, and they are relying on you to find a way. Unless you need an answer only they can give, don't stop here: try a way you have not tried, now. Look at a picture, search, open another menu, hold the item, or use another app or a web page. If you really have tried at least three different ways, say what you tried, what stopped you and what could be done next."

    private val HINTS: List<Pair<List<String>, String>> = listOf(
        listOf("com.whatsapp") to """
Find a chat: search at the top of the chat list, or scroll. Tabs for chats, updates, communities and calls are along the bottom.
React to a message: hold the message itself (long_press) until a row of emoji appears just above it, then press one. The plus at the end of the row has all the others. If the emoji have no names, look.
Reply to, forward, star, copy or delete one message: hold it, then use the bar at the top or its “more” menu. Back leaves that.
Stickers and GIFs: press the smiling face beside the message box, then the sticker or GIF tab along the bottom of what opens. Stickers rarely have names, so look.
Photos and files: the paper clip or plus beside the message box. Voice and video call: at the top of an open chat. A person's details: press their name at the top.
""",
        listOf("com.snapchat.android") to """
It opens on the camera, and most of it has no readable text, so look early and look again after each move.
Along the bottom, left to right: map, chat, camera, stories, spotlight. Scrolling left or right also moves between them.
Message someone: open chat, press their name, and type in the box at the bottom. Hold a name for more options. Hold a message to react or save it.
Find a person: the magnifying glass at the top. A new snap: the large round button on the camera takes the picture, then “send to”. Back leaves a snap or story, and pressing the right side of a story goes to the next.
""",
        listOf("com.google.android.dialer", "com.samsung.android.dialer", "com.android.dialer") to """
Call someone: search their name at the top, or open contacts, then press the call button beside or under their name. Recent calls are in their own tab.
Call a number: open the keypad, a grid of dots, type the number, then press the green button.
During a call: speaker, mute and keypad are on the call screen, and the red button ends it.
""",
        listOf("com.google.android.contacts", "com.samsung.android.app.contacts", "com.android.contacts") to """
Search at the top is the quickest way to a person. Open them, and call, message and video are just under their name.
The plus adds someone. The pencil changes a person's details, and it is saved with a button at the top or bottom.
""",
        listOf("com.android.settings") to """
Search at the top finds any setting by name, which is quicker than looking through the lists.
Wi-Fi, Bluetooth, torch, aeroplane mode, brightness and do not disturb are also in quick_settings from any screen. Hold one there to open its full page.
An app's permissions, notifications and storage: Apps, then the app. A switch may need its whole row pressed.
""",
        listOf("com.google.android.apps.photos", "com.sec.android.gallery3d", "com.miui.gallery", "com.android.gallery3d") to """
Look, because pictures have no words, though some say the date. The newest are at the top in some apps and at the bottom in others.
Open a picture for share, edit and delete, which hide until it is pressed once. Hold one to choose several. Albums and search have their own tabs.
""",
        listOf("com.instagram.android") to """
Along the bottom: home, reels or search, a plus for posting, messages, and their own profile. Messages may be at the top right instead.
Find a person: search, then the accounts tab. Message them from their profile, or from messages.
Under a post: a heart to like, a speech bubble for comments, a paper plane to share. Hold a message in a chat to react to it.
""",
        listOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill") to """
Scroll down for the next video and up for the one before. Look to see what a video shows.
Down the right side: the maker's picture, a heart to like, comments, a bookmark to save, and share.
Search is at the top right. Along the bottom: home, a plus for posting, the inbox with messages, and their own profile.
""",
    ).map { (apps, hints) -> apps to hints.trim() }
}

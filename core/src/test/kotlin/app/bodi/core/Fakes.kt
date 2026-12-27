package app.bodi.core

import app.bodi.core.action.*
import app.bodi.core.life.Reminder
import app.bodi.core.llm.*
import app.bodi.core.screen.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

fun node(ref: Int, text: String = "", type: String = "Button", id: String = "", click: Boolean = true, edit: Boolean = false, desc: String = "",
         hint: String = "", password: Boolean = false, focused: Boolean = false, y: Int = 300 + ref * 100) =
    UiNode(ref, type, text, desc, hint, id, Bounds(0, y, 1000, y + 90), clickable = click, editable = edit, password = password, focused = focused)

fun screen(pkg: String, vararg nodes: UiNode, app: String = pkg.substringAfterLast('.')) = ScreenSnapshot(pkg, app, nodes = nodes.toList(), width = 1000, height = 2000)

/** A pretend phone: named screens, and rules for what each action leads to. */
class FakePhone(var now: ScreenSnapshot) : Phone {
    val log = ArrayList<String>()
    val onTap = HashMap<String, () -> ScreenSnapshot>()
    val onOpen = HashMap<String, () -> ScreenSnapshot>()
    var beforeScreen: (() -> Unit)? = null
    override suspend fun screen(): ScreenSnapshot { beforeScreen?.invoke(); return now }
    var onPicture: (() -> Unit)? = null
    var glimpse: (() -> app.bodi.core.live.Glimpse?)? = null; override suspend fun glimpse() = glimpse?.invoke()
    override suspend fun picture(): Picture? { onPicture?.invoke(); return Picture("aGk=", 1, 1) }
    override suspend fun tap(node: UiNode, on: ScreenSnapshot): Boolean {
        val k = node.spokenLabel.ifBlank { node.shortId }; log += "tap $k"; onTap[k]?.let { now = it() }; return true
    }
    override suspend fun longPress(node: UiNode, on: ScreenSnapshot) = true.also { log += "hold ${node.spokenLabel}" }
    override suspend fun type(node: UiNode, on: ScreenSnapshot, text: String): Boolean {
        log += "type $text"; now = now.copy(nodes = now.nodes.map { if (it.ref == node.ref) it.copy(text = text) else it }); return true
    }
    override suspend fun submit(node: UiNode, on: ScreenSnapshot) = true.also { log += "submit"; onTap["submit"]?.let { now = it() } }
    override suspend fun scroll(node: UiNode?, on: ScreenSnapshot, direction: Direction) = true.also { log += "scroll $direction" }
    override suspend fun press(key: SystemKey) = true.also { log += "press $key" }
    override suspend fun openApp(name: String): Boolean { log += "open $name"; now = (onOpen[name.lowercase()] ?: return false)(); return true }
    override fun isApp(name: String) = name.lowercase() in onOpen
    override suspend fun openUrl(url: String): Boolean { log += "url $url"; onOpen["url"]?.let { now = it() }; return true }
    override suspend fun settle(before: ScreenSnapshot, timeoutMs: Long) = now
    /** What the screen shows once the microphone button is held and slid. */
    var onHold: (() -> ScreenSnapshot)? = null
    override suspend fun lockRecording(mic: UiNode, on: ScreenSnapshot, locked: suspend () -> Boolean): Boolean { log += "record with ${mic.spokenLabel.ifBlank { mic.shortId }}"; onHold?.let { now = it() }; return locked() }
}

class FakeLlm(vararg script: Reply) : Llm {
    private val queue = ArrayDeque(script.toList())
    val asked = ArrayList<Request>()
    override var canSearchWeb = true
    var onAsk: (() -> Unit)? = null
    override suspend fun ask(request: Request, onText: (String) -> Unit): Reply {
        asked += request; onAsk?.invoke()
        return queue.removeFirst().also { if (it.text.isNotEmpty()) onText(it.text) }
    }
}

fun text(s: String) = Reply(Message(Role.ASSISTANT, s), Stop.DONE)
fun call(name: String, json: String, sources: List<Source> = emptyList()) =
    Reply(Message(Role.ASSISTANT, listOf(Part.ToolCall("id", name, Json.parseToJsonElement(json).jsonObject))), Stop.TOOLS, sources)
fun act(steps: String) = call("act", """{"steps":[$steps]}""")
fun Request.allText() = messages.flatMap { it.parts }.joinToString("\n") { (it as? Part.Text)?.text ?: (it as? Part.ToolResult)?.text ?: "" }

class FakeBody : Body {
    val said = ArrayList<String>(); val scheduled = ArrayList<Reminder>(); var question: String? = null
    var people = listOf<Contact>(); var whatsapp = true; var watching = false; var research = 0
    override fun speak(text: String, more: Boolean) { if (text.isNotEmpty()) said += text }
    override fun status(text: String?) {}
    override fun showQuestion(question: String?, yesNo: Boolean) { if (question != null) this.question = question }
    override fun speakFaster(faster: Boolean) {}
    var voices = 1; override fun changeVoice() = voices > 1
    override fun watchWithMe(on: Boolean) { watching = on }
    override fun schedule(reminder: Reminder) { scheduled += reminder }
    override fun researchSoon() { research++ }
    val reports = ArrayList<String>(); override fun report(title: String, text: String, aloud: Boolean) { reports += "$title: $text" }
    override fun contacts(name: String) = people.filter { name.lowercase() in it.name.lowercase() }
    override fun hasWhatsApp() = whatsapp
    val device = ArrayList<Device>(); override fun device(change: Device) = device.add(change); override fun battery() = 41 to true
    var notes: List<app.bodi.core.assist.Note>? = null; override fun waiting() = notes
    val replies = ArrayList<String>(); val calls = ArrayList<String>(); var ringing = false; var isLocked = false; var hey: Boolean? = null; var learning = 0
    var screenOff = false; var opens = true; var woken = 0; override var vouched = false
    override val dark get() = isLocked || screenOff
    override suspend fun wakeUp() = (!isLocked && opens).also { woken++; if (it) screenOff = false }
    class Can : app.bodi.core.skill.Abilities {
        var calendar: ArrayList<app.bodi.core.skill.Appointment>? = ArrayList(); val texted = ArrayList<String>(); val whatsappCalls = ArrayList<String>(); val music = ArrayList<String>(); val made = ArrayList<app.bodi.core.skill.Studio>()
        override var texts = true; override var line = true
        override fun appointments(from: Long, to: Long, ask: Boolean) = calendar?.filter { it.from < to && it.to > from }
        override fun add(a: app.bodi.core.skill.Appointment, remindMinutes: Int) = calendar?.add(a)
        override suspend fun text(number: String, words: String) = texted.add("$number: $words")
        override suspend fun callOnWhatsApp(who: Contact, video: Boolean) = whatsappCalls.add(who.name)
        override fun music(what: app.bodi.core.skill.Music) = music.add(what.name)
        override fun play(what: String) = music.add(what)
        var watched: app.bodi.core.skill.Watched? = null; override suspend fun watch(skip: Int) = watched
        override suspend fun make(what: app.bodi.core.skill.Studio) = app.bodi.core.skill.Made("Made it.").also { made += what }
    }
    val can = Can(); override val abilities get() = can
    override fun reply(to: app.bodi.core.assist.Note, text: String) = (notes.orEmpty().any { it.key == to.key }).also { if (it) replies += "${to.title}: $text" }
    /** Most tests are about what is asked, so here everything is. */
    override var asksFirst = true
    var mayCall = true; var maySeeContacts = true
    override fun call(number: String) = mayCall && calls.add(number)
    override fun mayReadContacts(ask: Boolean) = maySeeContacts
    override fun answerCall() = ringing; override fun hangUp() = ringing; override fun locked() = isLocked
    override var voiceOnly = false; override fun heyBodi(on: Boolean) { hey = on }; override fun learnVoice() { learning++ }
    override fun pointAt(node: UiNode) { said += "point ${node.spokenLabel}" }
    override fun say(instruction: String) { said += instruction }
    override fun clear() {}
    /** Bodi's own ears and mouth. [level] is how loud the user is, second by second. */
    class Ears : app.bodi.core.note.Quietly {
        val log = ArrayList<String>(); var lends = true; var level: () -> Float? = { null }; val away get() = log.lastOrNull().let { it == "lend" || it == "speak now" }
        override suspend fun lend() = lends.also { if (it) log += "lend" }
        override fun speakNow() { log += "speak now" }
        override fun level() = level.invoke()
        override fun back() { if (away) log += "back" }
    }
    val ears = Ears(); override val quietly get() = ears
}

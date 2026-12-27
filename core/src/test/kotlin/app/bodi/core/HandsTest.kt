package app.bodi.core

import app.bodi.core.action.*
import app.bodi.core.action.Target
import app.bodi.core.agent.*
import app.bodi.core.life.LifeStore
import app.bodi.core.llm.Part
import app.bodi.core.safety.*
import app.bodi.core.screen.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Screens built the way real apps build them, read and used from end to end. */
@OptIn(ExperimentalCoroutinesApi::class)
class HandsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val gate = RiskGate()

    private class R(
        override val className: String, override val bounds: Bounds, override val text: String? = null, override val description: String? = null, id: String? = null,
        override val clickable: Boolean = false, override val longClickable: Boolean = false, override val editable: Boolean = false, override val scrollable: Boolean = false,
        override val selected: Boolean = false, override val hint: String? = null, val kids: List<R> = emptyList(),
    ) : RawNode {
        override val viewId = id?.let { "com.whatsapp:id/$it" }; override val visible = true; override val checkable = false; override val checked = false
        override val enabled = true; override val focused = false; override val password = false; override val heading = false
        override val childCount get() = kids.size; override fun child(index: Int) = kids[index]
    }

    private fun b(l: Int, t: Int, r: Int, bottom: Int) = Bounds(l, t, r, bottom)
    private fun shown(pkg: String, app: String, vararg windows: R, others: List<Pane> = emptyList()): ScreenSnapshot {
        val layers = windows.indices.map { windows.lastIndex - it }
        val flat = TreeFlattener().flatten(windows.toList(), 1080, 2400, layers)
        return ScreenSnapshot(pkg, app, nodes = flat.nodes, width = 1080, height = 2400, panes = others + windows.mapIndexed { i, w -> Pane(w.bounds, layers[i], packageName = pkg) })
    }
    private fun ScreenSnapshot.named(words: String) = nodes.first { words in it.spokenLabel }
    private fun tap(n: UiNode, s: ScreenSnapshot, ask: String = "") = gate.judge(Step.Tap(Target.Ref(n.ref)), n, s, ask)
    private fun at(x: Int, y: Int, what: String, s: ScreenSnapshot, ask: String = "") =
        gate.judge(Step.Tap(Target.Spot(x, y, what)), Place.under(Place.x(x, s), Place.y(y, s), s).node, s, ask)

    // ---- WhatsApp

    private fun row(y: Int, name: String, last: String) = R("android.widget.RelativeLayout", b(0, y, 1080, y + 200), clickable = true, longClickable = true, id = "contact_row_container", kids = listOf(
        R("android.widget.ImageView", b(30, y + 30, 170, y + 170), id = "contact_photo"), R("android.widget.TextView", b(200, y + 30, 800, y + 90), name), R("android.widget.TextView", b(200, y + 100, 800, y + 160), last)))

    private fun message(y: Int, words: String?, time: String, selected: Boolean = false) = R("android.view.ViewGroup", b(0, y, 1080, y + if (words == null) 420 else 160), longClickable = true, selected = selected, kids = listOfNotNull(
        words?.let { R("android.widget.TextView", b(40, y + 10, 700, y + 100), it, id = "message_text") } ?: R("android.widget.ImageView", b(40, y + 10, 420, y + 390), id = "sticker_image"),
        R("android.widget.TextView", b(600, y + 100, 700, y + 140), time, id = "date")))

    private fun chat(selected: Boolean = false, draft: String? = null, below: List<R> = emptyList()) = R("android.widget.FrameLayout", b(0, 0, 1080, 2400), kids = listOf(
        R("android.widget.TextView", b(200, 90, 700, 160), "Ada", id = "conversation_contact_name"),
        R("androidx.recyclerview.widget.RecyclerView", b(0, 220, 1080, 1500), scrollable = true, kids = listOf(message(400, "Can you send me the photo", "10:32", selected), message(700, null, "10:33"))),
        R("android.widget.ImageButton", b(20, 1500, 130, 1620), description = "Emoji", id = "emoji_picker_btn", clickable = true),
        R("android.widget.EditText", b(140, 1500, 900, 1620), text = draft, id = "entry", editable = true, clickable = true, hint = "Message"),
        R("android.widget.ImageButton", b(940, 1500, 1060, 1620), description = "Voice message, hold to record", id = "voice_note_btn", clickable = true, longClickable = true)) + below)

    private fun bar(named: Boolean = true) = R("android.widget.FrameLayout", b(60, 260, 1000, 390), kids = listOf("👍", "❤️", "😂", "😮", "😢", "🙏").mapIndexed { i, e ->
        R("android.widget.ImageView", b(80 + i * 130, 270, 200 + i * 130, 380), description = e.takeIf { named }, clickable = true) } + R("android.widget.ImageView", b(870, 270, 980, 380), description = "More reactions".takeIf { named }, clickable = true))

    private fun whatsapp(vararg w: R) = shown("com.whatsapp", "WhatsApp", *w)

    @Test fun `a chat list reads as one line for each person`() {
        val s = whatsapp(R("android.widget.FrameLayout", b(0, 0, 1080, 2400), kids = listOf(row(300, "Ada", "See you"), row(500, "Kofi", "Photo"))))
        assertEquals("app: WhatsApp (com.whatsapp)\n[0] button \"Ada · See you\"\n[1] button \"Kofi · Photo\"", ScreenWriter().write(s))
    }

    @Test fun `a sticker can be seen and pointed out though the app says nothing about it`() {
        val s = whatsapp(chat()); val text = ScreenWriter().write(s)
        assertTrue(text, Regex("\\[\\d+] button \"10:33\" with a picture").containsMatchIn(text))
        assertTrue(text, "button \"Can you send me the photo · 10:32\"" in text)
        val sticker = s.nodes.first { it.picture }; assertTrue(sticker in Place.marks(s))
        // Holding a message only offers choices, whatever the message says.
        assertEquals(Verdict.Go, gate.judge(Step.LongPress(Target.Ref(0)), s.named("send me the photo"), s, ""))
    }

    @Test fun `the row of reactions over a message is read first, as a popup`() {
        val s = whatsapp(bar(), chat(selected = true)); val text = ScreenWriter().write(s)
        assertTrue(text, "popup in front:\nemoji: [0] 👍 [1] ❤️ [2] 😂 [3] 😮 [4] 😢 [5] 🙏\n[6] icon \"More reactions\"\nbehind the popup:\n" in text)
        assertTrue(text, "photo · 10:32\" selected" in text); assertEquals("Ada", Conversation.recipient(s))
        assertEquals("👍", TextFinder.find(s, "thumbs up")!!.spokenLabel); assertEquals("❤️", TextFinder.find(s, "❤")!!.spokenLabel)
        val bare = ScreenWriter().write(whatsapp(bar(named = false), chat(selected = true)))
        assertTrue(bare, "pictures without names, side by side at top, left to right: [0] [1] [2] [3] [4] [5] [6]" in bare)
    }

    @Test fun `a reaction the user asked for just happens, and any other is asked about`() {
        val s = whatsapp(bar(), chat(selected = true)); val thumb = s.nodes[0]; val heart = s.nodes[1]
        for (ask in listOf("react with a thumbs up", "give that a 👍", "react to it")) assertEquals(ask, Verdict.Go, tap(thumb, s, ask))
        for (ask in listOf("", "read me this chat", "react with a heart", "send her a love heart")) assertTrue(ask, tap(thumb, s, ask) is Verdict.Ask)
        assertEquals(Verdict.Go, tap(heart, s, "react with a heart"))
        val v = tap(thumb, s, "read this") as Verdict.Ask; assertTrue(v.question, "React with 👍 to “Can you send me the photo · 10:32” in WhatsApp?" == v.question)
    }

    @Test fun `reacting works in one go, across two windows`() = runTest {
        val phone = Glass(whatsapp(chat())); phone.onHold = { whatsapp(bar(), chat(selected = true)) }; phone.onTap = { whatsapp(chat()) }
        val r = StepRunner(phone, gate) { _, _ -> fail("no need to ask"); false }.run(steps("""{"do":"long_press","words":"Can you send me the photo"},{"do":"tap","words":"👍"}"""), phone.now, "react to that with a thumbs up")
        assertNull(r.stopped); assertEquals(listOf("hold Can you send me the photo · 10:32", "tap 👍"), phone.log)
        val told = Shown.changes(r.moves, PrivateApps()); assertTrue(told, "1: a popup opened: “👍”, “❤️”" in told && "2: the popup closed" in told)
    }

    private fun tray(inApp: Boolean) = listOf(R("android.widget.TextView", b(60, 1640, 200, 1720), "GIF", clickable = true), R("android.widget.ImageView", b(220, 1640, 320, 1720), description = "Stickers", clickable = true, selected = true),
        R("androidx.recyclerview.widget.RecyclerView", b(0, 1740, 1080, 2400), scrollable = true, kids = (0..3).map { R("android.widget.FrameLayout", b(it * 270, 1760, it * 270 + 250, 2010), clickable = inApp, kids = listOf(R("android.widget.ImageView", b(it * 270 + 10, 1770, it * 270 + 240, 2000)))) }))

    @Test fun `stickers in the tray are numbered, and sending one needs a yes`() {
        for (clickable in listOf(true, false)) {
            val s = whatsapp(chat(below = tray(clickable))); val text = ScreenWriter().write(s)
            assertTrue(text, Regex("pictures without names, side by side at bottom, left to right: (\\[\\d+] ?){4}").containsMatchIn(text))
            val first = s.nodes.last { it.picture }
            assertTrue((tap(first, s, "send Ada a sticker") as Verdict.Ask).question.startsWith("Send this sticker to Ada?"))
            assertTrue((at(120, 780, "laughing cat", s, "send Ada a sticker") as Verdict.Ask).question.startsWith("Send this sticker, “laughing cat”, to Ada?"))
            assertEquals("the tab only shows them", Verdict.Go, tap(s.named("Stickers"), s)); assertEquals(Verdict.Go, tap(s.nodes.first { it.shortId == "emoji_picker_btn" }, s))
        }
        val s = whatsapp(chat()); assertEquals("one in the chat sends nothing", Verdict.Go, tap(s.nodes.first { it.picture }, s))
    }

    @Test fun `emoji for writing with only go in the box`() {
        val grid = (0..31).map { R("android.widget.ImageView", b(it % 8 * 130, 1700 + it / 8 * 130, it % 8 * 130 + 120, 1820 + it / 8 * 130), description = "😀", clickable = true) }
        val s = whatsapp(chat(below = grid)); assertEquals(Verdict.Go, tap(s.nodes.last { it.spokenLabel == "😀" }, s))
    }

    @Test fun `holding or dragging the microphone is left to voice notes`() {
        val s = whatsapp(chat()); assertTrue(gate.judge(Step.LongPress(Target.Words("x"), 5000), s.named("Voice message"), s, "") is Verdict.No)
    }

    // ---- Snapchat

    private fun snap(vararg kids: R) = shown("com.snapchat.android", "Snapchat", R("android.widget.FrameLayout", b(0, 0, 1080, 2400), clickable = true, kids = kids.toList()))

    @Test fun `an app that says almost nothing is looked at, and pressed by place`() = runTest {
        val s = snap(); assertTrue(ScreenWriter.isOpaque(s)); val phone = Glass(s)
        val r = StepRunner(phone, gate) { _, _ -> false }.run(steps("""{"do":"tap","x":100,"y":950,"what":"chat tab"}"""), s, "open my chats")
        assertNull(r.stopped); assertEquals(listOf("touch 108,2280"), phone.log)
        assertTrue(Shown.changes(r.moves, PrivateApps()).contains("nothing readable changed, so look to see"))
        val two = StepRunner(phone, gate) { _, _ -> true }.run(steps("""{"do":"tap","x":100,"y":950,"what":"chat tab"},{"do":"tap","x":500,"y":300,"what":"Kofi"}"""), s, "")
        assertEquals("the second place was chosen before the first press", 1, two.done.size); assertTrue("look again" in two.stopped!!)
    }

    @Test fun `a place is no way round the yes`() {
        val s = snap()
        for (w in listOf("send button", "blue arrow", "paper plane", "post it", "Pay now", "delete chat", "call button")) assertTrue(w, at(900, 940, w, s) is Verdict.Ask)
        for (w in listOf("back arrow", "camera", "Kofi's chat")) assertEquals(w, Verdict.Go, at(100, 100, w, s))
        assertTrue("where a send button would be", at(900, 940, "next", s, "send a snap to Kofi") is Verdict.Ask); assertEquals(Verdict.Go, at(900, 940, "next", s, "look at my stories"))
        val shop = shown("com.shop", "Shop", R("android.widget.FrameLayout", b(0, 0, 1080, 2400), kids = listOf(R("android.view.View", b(100, 2000, 900, 2150), "Place order", clickable = true))))
        assertTrue("what it lands on decides, not what it is called", (at(500, 860, "harmless picture", shop) as Verdict.Ask).question.contains("Place order"))
        assertTrue("just missing it counts too", at(500, 905, "picture", shop) is Verdict.Ask)
        val typed = whatsapp(chat(draft = "hello")); assertTrue("a message is ready", at(500, 300, "white space", typed).let { it is Verdict.Ask || it == Verdict.Go }); assertTrue(at(960, 950, "round thing", typed) is Verdict.Ask)
    }

    @Test fun `private apps, the keyboard and other windows are never pressed by place`() {
        assertTrue(at(500, 500, "balance", shown("com.gtbank.mobile", "GTBank", R("android.widget.FrameLayout", b(0, 0, 1080, 2400)))) is Verdict.No)
        val s = shown("com.whatsapp", "WhatsApp", chat(), others = listOf(Pane(b(0, 1700, 1080, 2400), -1, "the keyboard")))
        assertTrue((at(900, 950, "key", s) as Verdict.No).reason.contains("the keyboard"))
        val half = shown("com.whatsapp", "WhatsApp", chat(), others = listOf(Pane(b(0, 1700, 1080, 2400), -1, "GTBank", "com.gtbank.mobile")))
        assertTrue("no photo of a bank beside it", Shown.hidden(half, PrivateApps())); assertFalse(Shown.hidden(s, PrivateApps()))
    }

    @Test fun `sliding to pay is paying`() {
        val s = shown("com.shop", "Shop", R("android.widget.FrameLayout", b(0, 0, 1080, 2400), kids = listOf(R("android.widget.TextView", b(100, 2000, 900, 2150), "Slide to pay"))))
        assertTrue(gate.judge(Step.Swipe(Target.Spot(150, 860, "handle"), direction = Direction.RIGHT), s.nodes[0], s, "") is Verdict.Ask)
        assertEquals(Verdict.Go, gate.judge(Step.Swipe(Target.Spot(500, 300, "photo"), direction = Direction.LEFT), null, s, ""))
    }

    @Test fun `a double tap likes things, so it is only free when asked for`() {
        val s = shown("com.instagram.android", "Instagram", R("android.widget.FrameLayout", b(0, 0, 1080, 2400), kids = listOf(R("android.widget.ImageView", b(0, 300, 1080, 1300)), R("android.view.View", b(20, 1320, 120, 1420), description = "Like", clickable = true), R("android.view.View", b(140, 1320, 240, 1420), description = "Comment", clickable = true), R("android.widget.TextView", b(20, 1430, 900, 1500), "ada.photos"))))
        fun two(ask: String) = gate.judge(Step.DoubleTap(Target.Ref(0)), s.nodes[0], s, ask)
        assertTrue(two("what is this") is Verdict.Ask); assertEquals(Verdict.Go, two("like this")); assertEquals(Verdict.Go, two("double tap it"))
    }

    // ---- Compose, and apps that handle touches themselves

    @Test fun `words that never say they can be pressed are pressed all the same`() = runTest {
        val s = shown("com.compose", "Notes", R("androidx.compose.ui.platform.ComposeView", b(0, 0, 1080, 2400), kids = listOf(R("android.view.View", b(0, 0, 1080, 2400), clickable = true, kids = listOf(
            R("android.widget.TextView", b(50, 300, 500, 380), "Shopping list"), R("android.widget.TextView", b(50, 400, 500, 480), "Holiday"), R("android.view.View", b(900, 2100, 1040, 2240), clickable = true))))))
        val text = ScreenWriter().write(s); assertTrue(text, "- Shopping list" in text && "- Holiday" in text); assertTrue(text, "[3] button unlabelled at bottom right" in text)
        val phone = Glass(s); assertNull(StepRunner(phone, gate) { _, _ -> false }.run(listOf(Step.Tap(Target.Words("Holiday"))), s, "").stopped); assertEquals("tap Holiday", phone.log.single())
        assertEquals("is not on this screen", TextFinder.why(s, "Work"))
    }

    @Test fun `a press that does nothing is followed by a real touch, once, and never for something that counts`() = runTest {
        fun s(label: String) = shown("com.x", "X", R("android.widget.FrameLayout", b(0, 0, 1080, 2400), kids = listOf(R("android.view.View", b(0, 1000, 1080, 1100), label, clickable = true), R("android.widget.TextView", b(0, 200, 500, 300), "Title"))))
        suspend fun log(label: String): List<String> { val p = Glass(s(label)); StepRunner(p, gate) { _, _ -> true }.run(listOf(Step.Tap(Target.Ref(0))), p.now, ""); return p.log }
        assertEquals(listOf("tap Open profile", "touch 540,1050"), log("Open profile"))
        for (l in listOf("Send", "Pay now", "Like", "Play", "Add")) assertEquals(l, listOf("tap $l"), log(l))
    }

    @Test fun `a row that has moved on is found again, and judged again`() = runTest {
        fun list(last: String, name: String = "Ada") = whatsapp(R("android.widget.FrameLayout", b(0, 0, 1080, 2400), kids = listOf(row(300, name, last), row(500, "Kofi", "Photo"))))
        val old = list("See you"); val phone = Glass(list("typing…")); var first = true
        phone.accept = { if (first) { first = false; false } else true }
        val r = StepRunner(phone, gate) { _, _ -> false }.run(listOf(Step.Tap(Target.Ref(0))), old, ""); assertNull(r.stopped, r.stopped); assertEquals("Ada · typing…", r.moves.single().on!!.spokenLabel)
        assertNull(Again.find(old.nodes[0], old, list("See you", "Zainab")))
        val stickers = whatsapp(chat(below = tray(true))); val moved = stickers.copy(nodes = stickers.nodes.map { if (it.picture) it.copy(bounds = it.bounds.copy(top = it.bounds.top + 270, bottom = it.bounds.bottom + 270)) else it })
        assertNull("another sticker is in its place now", Again.same(stickers.nodes.last { it.picture }, stickers, moved))
    }

    @Test fun `a place is only good for the screen it was seen on`() = runTest {
        val s = whatsapp(chat()); val phone = Glass(whatsapp(bar(), chat(selected = true)))
        val r = StepRunner(phone, gate) { _, _ -> true }.run(steps("""{"do":"tap","x":500,"y":250,"what":"photo"}"""), s, ""); assertTrue("picture" in r.stopped!!); assertTrue(phone.log.isEmpty())
    }

    @Test fun `the bottom bar survives a very long list`() {
        val rows = (0..199).map { node(it, "Row $it", y = it * 8) } + node(200, "Home tab", y = 1950); val text = ScreenWriter().write(screen("a", *rows.toTypedArray()))
        assertTrue("Home tab" in text && "Row 3\"" in text && "hidden" in text)
    }

    @Test fun `steps by place are checked for shape`() {
        for (bad in listOf("""{"do":"tap","x":5}""", """{"do":"tap","x":5,"y":5}""", """{"do":"tap","x":1500,"y":5,"what":"a"}""", """{"do":"swipe","ref":1}""", """{"do":"drag","ref":1,"to_x":4}"""))
            assertThrows(bad, Tools.BadInput::class.java) { steps(bad) }
        assertEquals(listOf(Step.Swipe(Target.Ref(1), direction = Direction.RIGHT), Step.Swipe(Target.Ref(1), Target.Spot(4, 5, ""), hold = true), Step.LongPress(Target.Ref(2), 3000)),
            steps("""{"do":"swipe","ref":1,"direction":"right"},{"do":"drag","ref":1,"to_x":4,"to_y":5},{"do":"long_press","ref":2,"ms":3000}"""))
    }

    @Test fun `emoji go by many names`() {
        for ((label, want) in mapOf("👍🏽" to "👍", "Thumbs up" to "👍", "React with 👍" to "👍", "👍, thumbs up" to "👍", "❤️" to "❤", "Ada 👍 ok then" to null, "Love Island tonight" to null, "Send" to null, "" to null)) assertEquals(label, want, Emoji.of(label))
        assertEquals(setOf("😂"), Emoji.named("reply with the crying laughing one")); assertEquals(1, Emoji.named("👨‍👩‍👧 family").size)
    }

    @Test fun `a picture comes back by itself from an app that says nothing`() = runTest {
        val home = screen("home", node(0, "Snapchat")); val phone = FakePhone(home); phone.onOpen["snapchat"] = { snap() }
        val llm = FakeLlm(act("""{"do":"open_app","app":"Snapchat"}"""), text("Open."))
        Bodi(backgroundScope, phone, FakeBody(), LifeStore(tmp.root.resolve("l.json")), { llm }).hear("have a look round snapchat for me"); testScheduler.advanceTimeBy(20_000); runCurrent()
        assertTrue(llm.asked[1].messages.flatMap { it.parts }.any { it is Part.ToolResult && it.picture != null })
    }

    // ---- Speed

    /** An app on a clock: when it is pressed, [answer] arrives in parts after so many milliseconds. */
    private class Slow(val scope: TestScope, first: ScreenSnapshot, val answer: Map<Long, ScreenSnapshot>, val restless: Boolean = false, val readMs: Long = 25) {
        var now = first; var changes = 0; var last = -1L; var reads = 0; private var pressed = 1L shl 50
        val time get() = scope.testScheduler.currentTime
        fun press() { pressed = time }
        private fun tick() {
            for ((at, s) in answer) if (time >= pressed + at && last < pressed + at) { now = s; changes++; last = pressed + at }
            if (restless && time - last > 40) { changes++; last = time }
        }
        val settling = Settling({ time }, { tick(); changes }, { tick(); last }, ::read)
        suspend fun read(): ScreenSnapshot { reads++; delay(readMs); tick(); return now.copy(capturedAtMs = time) }
        /** How version 0.8.0 waited. */
        suspend fun before(from: ScreenSnapshot): ScreenSnapshot {
            val start = time; val seen = changes
            while (true) {
                delay(24); tick(); val changed = changes != seen || last > from.capturedAtMs; val waited = time - start
                if (changed && time - last >= 90) break
                if (changed && waited > 500 && read().structureHash != from.structureHash) break
                if ((!changed && waited > 700) || waited > 2500) break
            }
            return read()
        }
    }

    @Test fun `waits only as long as a page needs, and never for half of one`() = runTest {
        fun page(n: Int): ScreenSnapshot = screen("a", *(0 until n).map { node(it, "Item $it of $n") }.toTypedArray())
        val start = page(3)
        val report = StringBuilder()
        suspend fun time(what: String, answer: Map<Long, ScreenSnapshot>, restless: Boolean = false): Long {
            suspend fun once(old: Boolean): Pair<Long, ScreenSnapshot> {
                val s = Slow(this, start, answer, restless); val from = s.read(); s.press(); val t = s.time
                val got = if (old) s.before(from) else s.settling.settle(from, 2500); return (s.time - t) to got
            }
            val (was, _) = once(true); val (now, got) = once(false); assertEquals(what, answer.values.last().allText, got.allText)
            report.append("$what: $was ms before, $now ms now\n"); assertTrue("$what $was $now", now <= was); return now
        }
        assertTrue(time("a page after 60 ms", mapOf(60L to page(10))) <= 180)
        time("a page in three parts", mapOf(60L to page(5), 100L to page(8), 140L to page(12)))
        assertTrue(time("a page beside a video", mapOf(80L to page(10)), restless = true) <= 400)
        println("Waiting after a press, on a pretend clock with 25 ms to read a screen:\n$report")
    }

    @Test fun `news that changes nothing is not taken for an answer`() = runTest {
        val a = screen("a", node(0, "Open")); val s = Slow(this, a, mapOf(20L to a, 300L to screen("a", node(0, "Opened")))); val from = s.read(); s.press()
        assertEquals("Opened", s.settling.settle(from, 2500).allText)
    }

    @Test fun `three steps in one plan do not wait for each page to finish`() = runTest {
        val pages = listOf("One", "Two", "Three", "End").map { w -> screen("a", node(0, w), node(1, "same")) }; var at = 0
        val phone = object : Phone by FakePhone(pages[0]) {
            var readyAt = 0L
            override suspend fun screen(): ScreenSnapshot { delay(25); return if (testScheduler.currentTime >= readyAt) pages[at] else pages[at - 1] }
            override suspend fun tap(node: UiNode, on: ScreenSnapshot): Boolean { at++; readyAt = testScheduler.currentTime + 60; return true }
            // As if something on the page never stopped moving.
            override suspend fun settle(before: ScreenSnapshot, timeoutMs: Long): ScreenSnapshot { delay(500); return screen() }
        }
        val start = testScheduler.currentTime
        val r = StepRunner(phone, gate) { _, _ -> false }.run(listOf("One", "Two", "Three").map { Step.Tap(Target.Words(it)) }, pages[0], ""); val took = testScheduler.currentTime - start
        assertNull(r.stopped); assertEquals("End", r.screen.nodes[0].text); println("Three steps in one plan: $took ms, where waiting out each page would take ${3 * 525}"); assertTrue("$took", took < 1000)
    }

    private fun steps(json: String) = Tools.steps(Json.parseToJsonElement("""{"steps":[$json]}""").jsonObject)

    /** A phone with glass as well as names. */
    private class Glass(var now: ScreenSnapshot) : Phone by FakePhone(now) {
        val log = ArrayList<String>(); var onTap: (() -> ScreenSnapshot)? = null; var onHold: (() -> ScreenSnapshot)? = null; var accept = { true }
        override suspend fun screen() = now
        override suspend fun settle(before: ScreenSnapshot, timeoutMs: Long) = now
        override suspend fun tap(node: UiNode, on: ScreenSnapshot): Boolean { if (!accept()) return false; log += "tap ${node.spokenLabel}"; onTap?.let { now = it() }; return true }
        override suspend fun longPress(node: UiNode, on: ScreenSnapshot): Boolean { log += "hold ${node.spokenLabel}"; onHold?.let { now = it() }; return true }
        override suspend fun touch(touch: Touch, on: ScreenSnapshot): Boolean { log += "touch ${touch.x},${touch.y}"; return true }
    }

    @Test fun `a change elsewhere does not stop a press at a place, and the next video does`() = runTest {
        fun page(vararg more: UiNode) = screen("com.example.app", *(0..9).map { node(it, "Row $it") }.toTypedArray(), *more)
        suspend fun press(was: ScreenSnapshot, now: ScreenSnapshot, y: Int): BatchResult {
            val phone = object : Phone by FakePhone(now) { override suspend fun touch(touch: Touch, on: ScreenSnapshot) = true }; return StepRunner(phone, gate, approver = { _, _ -> false }).run(listOf(Step.Tap(Target.Spot(500, y, "row"))), was, "press row 3")
        }
        val at = (300 + 3 * 100 + 45) / 2
        press(page(), page(node(10, "Something new", "Text", click = false)), at).let { assertNull(it.stopped, it.stopped); assertEquals(1, it.done.size) }
        val moved = screen("com.example.app", *(0..9).map { node(it, "Row $it", y = 400 + it * 100) }.toTypedArray(), node(10, "Something new", y = 300))
        assertTrue("it is not there any more", "changed since the picture" in press(page(), moved, at).stopped.orEmpty())
        fun video(who: String, likes: String) = screen("com.example.app", node(0, who, y = 100), node(1, "Song by $who", y = 200), node(2, likes, y = 300), node(3, "Save", y = 600), node(4, "About $who", "Text", click = false, y = 700), *(if (who == "Kofi") arrayOf(node(5, "Follow", y = 800)) else emptyArray()))
        assertTrue("another video", "changed since the picture" in press(video("Ada", "12"), video("Kofi", "90"), at).stopped.orEmpty())
    }
}

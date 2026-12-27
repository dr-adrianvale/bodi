package app.bodi.core

import app.bodi.core.action.Phone
import app.bodi.core.action.Picture
import app.bodi.core.action.Step
import app.bodi.core.action.Target
import app.bodi.core.life.LifeStore
import app.bodi.core.live.*
import app.bodi.core.note.Finished
import app.bodi.core.note.VoiceNote
import app.bodi.core.reflex.Reflex
import app.bodi.core.safety.RiskGate
import app.bodi.core.safety.Verdict
import app.bodi.core.screen.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import app.bodi.core.reflex.Intent as I

@OptIn(ExperimentalCoroutinesApi::class)
class VoiceNoteTest {
    @get:Rule val tmp = TemporaryFolder()
    private val wa = "com.whatsapp"
    private fun at(n: UiNode, left: Int, y: Int = 1800) = n.copy(bounds = Bounds(left, y, left + 100, y + 100))
    private fun header(name: String) = node(0, name, "Text", "$wa:id/conversation_contact_name", click = false, y = 50)
    private fun chat(draft: String = "", name: String = "Ada Boateng", mic: String = "Voice message, Button", id: String = "voice_note_btn", pkg: String = wa) = screen(pkg, header(name),
        node(1, "See you at six?", "Text", click = false), at(node(2, desc = "Emoji", type = "ImageButton"), 20),
        node(3, draft, "EditText", "$wa:id/entry", edit = true, hint = "Message").copy(bounds = Bounds(120, 1800, 700, 1900)), at(node(4, desc = "Camera", type = "ImageButton"), 720),
        at(node(5, desc = if (draft.isEmpty()) mic else "Send", type = "ImageButton", id = "$wa:id/" + if (draft.isEmpty()) id else "send"), 880), app = "WhatsApp")
    private fun recorder(pause: String = "Pause", delete: String = "Delete", send: String = "Send") = screen(wa, header("Ada Boateng"), node(1, "0:03", "Text", click = false, y = 1700),
        at(node(2, desc = delete), 20), at(node(3, desc = pause), 450), at(node(4, desc = send), 880), app = "WhatsApp")

    private val body = FakeBody().apply { people = listOf(Contact("Ada Boateng", "+233200000001")) }
    private val phone = FakePhone(screen("com.android.launcher3", node(0, "Gmail"))).apply {
        onOpen["url"] = { chat() }; onHold = { recorder() }
        onTap["Pause"] = { recorder("Resume recording") }; onTap["Send"] = { chat() }; onTap["Delete"] = { chat() }
    }
    private val ears get() = body.ears
    private val taps get() = phone.log.filter { it.startsWith("tap") }

    private inner class Model : Line, Stage {
        val results = ArrayList<Pair<String, String>>(); val told = ArrayList<String>(); var sent = 0; var played = 0; var hushed = 0; private var on: (LiveEvent) -> Unit = {}
        override fun open(setup: LiveSetup, on: (LiveEvent) -> Unit): Wire {
            this.on = on; on(LiveEvent.Ready)
            return object : Wire {
                override fun sound(pcm: ByteArray) { sent += pcm.count { it.toInt() != 0 } }
                override fun words(text: String) { told += text }
                override fun picture(picture: Picture) = Unit
                override fun answer(call: LiveCall, result: String) { results += call.name to result }
                override fun close() = Unit
            }
        }
        fun event(e: LiveEvent) = on(e)
        fun call(name: String, json: String = "{}") = event(LiveEvent.Calls(listOf(LiveCall("c", name, Json.parseToJsonElement(json).jsonObject))))
        override fun play(pcm: ByteArray) { played += pcm.size }
        override fun hush() { hushed++ }
        override val playing = false; override val othersPlaying = false
        override fun heard(words: String) = Unit
        override fun said(words: String, first: Boolean) = Unit
        override fun open() = Unit
        override fun closed(problem: String?) = Unit
    }
    private val m = Model()
    private fun TestScope.go(ms: Long = 0) { runCurrent(); if (ms > 0) { testScheduler.advanceTimeBy(ms); runCurrent() } }
    private fun TestScope.bodi(on: Phone = phone) = Bodi(backgroundScope, on, body, LifeStore(tmp.root.resolve("l.json")), { null }, clock = { 1_798_300_000_000L + testScheduler.currentTime })
    /** A conversation in which a note to Ada has just begun. */
    private fun TestScope.recording(b: Bodi = bodi()): Live {
        val live = b.converse(m, m, "Fola"); go(); m.event(LiveEvent.Heard("Send Ada a voice note")); m.call("voice_note", """{"to":"Ada"}"""); go(300)
        assertEquals(listOf("lend", "speak now"), ears.log); return live
    }
    private fun TestScope.yes() { m.event(LiveEvent.Voice(ByteArray(4))); m.event(LiveEvent.Said("Send it?")); go(); m.event(LiveEvent.Heard("Yes")); m.call("answered", """{"answer":"yes"}"""); go(1500) }

    @Test fun `records, stops at the orb, and sends after a yes`() = runTest {
        val b = bodi(); recording(b); assertEquals(listOf("url whatsapp://send?phone=233200000001", "record with Voice message, Button"), phone.log)
        go(60_000); assertTrue("it waits for as long as they speak", m.results.isEmpty())
        b.noteDone(); go(500)
        assertEquals("paused before anyone asks", listOf("tap Pause"), taps); assertEquals("back", ears.log.last())
        assertTrue(m.results.toString(), "exactly this" in m.results.single().second && "Send your voice note to Ada Boateng?" in m.results.single().second)
        yes(); assertEquals(listOf("tap Pause", "tap Send"), taps); assertTrue(m.results.last().second, "Sent to Ada Boateng." in m.results.last().second)
    }

    @Test fun `nothing they say into it reaches the model, and the model is not heard`() = runTest {
        val b = bodi(); val live = recording(b); val loud = ByteArray(640) { 9 }; m.sent = 0
        live.hear(loud); m.event(LiveEvent.Voice(ByteArray(8))); go(); assertEquals(0, m.sent); assertEquals(0, m.played)
        live.tell("Remind them now: drink water"); go(10_000); assertTrue("it keeps for later", m.told.isEmpty())
        b.noteDone(); go(500); live.hear(loud); assertEquals("and it hears again afterwards", 640, m.sent)
        m.event(LiveEvent.TurnOver); go(12_000); assertEquals(1, m.told.count { "drink water" in it })
    }

    @Test fun `a long quiet ends it`() = runTest {
        var loud = .1f; ears.level = { loud }
        val b = bodi(); recording(b)
        // Words come and go.
        repeat(20) { loud = .1f; go(400); loud = .002f; go(1500) }; assertTrue(m.results.isEmpty())
        go(4_500); assertTrue("Send your voice note" in m.results.single().second)
    }

    @Test fun `no deletes it, and no answer leaves it`() = runTest {
        val b = bodi(); recording(b); b.noteDone(); go(500); m.event(LiveEvent.Voice(ByteArray(4))); go(); m.event(LiveEvent.Heard("No")); m.call("answered", """{"answer":"no"}"""); go(1500)
        assertEquals(listOf("tap Pause", "tap Delete"), taps); assertTrue("deleted" in m.results.last().second)
        phone.log.clear(); ears.log.clear(); m.results.clear(); m.event(LiveEvent.TurnOver); recording(b); b.noteDone(); go(100_000); assertEquals(listOf("tap Pause"), taps)
    }

    @Test fun `stop throws it away, while it records and while it asks`() = runTest {
        val b = bodi(); recording(b); b.stop(); go(1000); assertEquals(listOf("tap Delete"), taps); assertEquals("back", ears.log.last()); assertFalse(b.busy)
        phone.log.clear(); ears.log.clear(); recording(b); b.noteDone(); go(500); m.event(LiveEvent.Heard("Stop.")); go(1500)
        assertEquals(listOf("tap Pause", "tap Delete"), taps); assertFalse(b.busy)
    }

    @Test fun `deleting that asks again is agreed to`() = runTest {
        phone.onTap["Delete"] = { screen(wa, node(0, "Delete voice message?", "Text", click = false), node(1, "Cancel"), node(2, "Discard")) }; phone.onTap["Discard"] = { chat() }
        val b = bodi(); recording(b); b.stop(); go(1000); assertEquals(listOf("tap Delete", "tap Discard"), taps)
    }

    @Test fun `if it does not lock, nothing is left recording and Bodi listens again`() = runTest {
        phone.onHold = { chat() }; val b = bodi(); b.converse(m, m, "Fola"); go(); m.call("voice_note", """{"to":"Ada"}"""); go(4000)
        assertTrue(m.results.toString(), "couldn't start" in m.results.single().second); assertEquals("nobody is told to speak", listOf("lend", "back"), ears.log)
        // It records in a way that is not understood.
        phone.onHold = { screen(wa, header("Ada Boateng"), at(node(1, desc = "?"), 880)) }; m.call("voice_note", """{"to":"Ada"}"""); go(6000); assertTrue("may still be recording" in m.results.last().second)
        phone.onHold = { screen("com.google.android.permissioncontroller", node(0, "Allow")) }; m.call("voice_note", """{"to":"Ada"}"""); go(4000); assertTrue("Choose Allow" in m.results.last().second); assertTrue(taps.isEmpty())
    }

    @Test fun `a recording that can't be paused is never talked into`() = runTest {
        phone.onTap["Pause"] = { recorder() }; val b = bodi(); recording(b); b.noteDone(); go(4000)
        assertEquals(listOf("tap Pause", "tap Delete"), taps); assertNull(body.question); assertTrue("deleted it" in m.results.single().second)
    }

    @Test fun `a lock, or a recording ended by hand, sends nothing`() = runTest {
        val b = bodi(); b.hear("send Ada a voice note"); go(300); assertTrue(ears.away); body.isLocked = true; go(500)
        assertTrue(taps.isEmpty()); assertTrue("locked" in body.said.last()); assertFalse(ears.away)
        body.isLocked = false; phone.now = chat(); b.hear("send a voice note to Ada"); go(300); phone.now = chat(); go(4000); assertTrue("left it alone" in body.said.last()); assertTrue(taps.isEmpty())
    }

    @Test fun `words already in the box are left alone, because the button there would send them`() = runTest {
        phone.onOpen["url"] = { chat("dear Ada") }; val b = bodi(); b.hear("send Ada a voice note"); go(1000)
        assertTrue("already written" in body.said.last()); assertEquals(1, phone.log.size); assertTrue(ears.log.isEmpty())
    }

    @Test fun `works by taking turns too`() = runTest {
        val b = bodi(); b.hear("send Ada a voice note"); go(300); assertTrue("Speak after the buzz" in body.said.last())
        b.noteDone(); go(500); assertEquals("Send your voice note to Ada Boateng?", body.question); b.hear("yes"); go(500); assertEquals("Sent to Ada Boateng.", body.said.last())
    }

    @Test fun `never records in the chat that happened to be open`() = runTest {
        phone.now = chat(name = "Kofi"); phone.onOpen.remove("url"); val b = bodi(); b.hear("send Ada a voice note"); go(25_000)
        assertTrue("didn't open" in body.said.last()); assertEquals(1, phone.log.size)
        // She goes by another name there, so who it is gets said.
        phone.onOpen["url"] = { chat(name = "Sunshine") }; phone.onHold = { recorder().let { s -> s.copy(nodes = listOf(header("Sunshine")) + s.nodes.drop(1)) } }; phone.onTap["Pause"] = { phone.onHold!!().let { s -> s.copy(nodes = s.nodes.map { if (it.description == "Pause") it.copy(description = "Resume") else it }) } }
        b.hear("send Ada a voice note"); go(6000); b.noteDone(); go(500); assertEquals("You didn't mention Sunshine. Send your voice note to Sunshine?", body.question)
    }

    @Test fun `a number without WhatsApp is said, and a text offered instead`() = runTest {
        phone.onOpen["url"] = { if (phone.log.last().startsWith("url sms")) screen("com.android.mms", header("Ada Boateng"), node(1, "hi there", edit = true), node(2, "Send")) else screen(wa, node(0, "The phone number +233 20 000 0001 isn't on WhatsApp.", "Text", click = false), node(1, "OK")) }
        val b = bodi(); b.hear("send Ada a voice note"); go(3000); assertTrue("isn't on WhatsApp" in body.said.last()); assertTrue("press BACK" in phone.log)
        b.hear("message Ada saying hi there"); go(3000); assertTrue("as a text message" in body.question!!); b.hear("yes"); go(1000); assertTrue(phone.log.any { it.startsWith("url smsto") }); assertEquals("Send “hi there” to Ada Boateng?", body.question)
    }

    @Test fun `a message that stays in the box was not sent`() = runTest {
        phone.onOpen["url"] = { chat("hi there") }; phone.onTap["Send"] = { chat("hi there") }
        val b = bodi(); b.hear("message Ada saying hi there"); go(500); b.hear("yes"); go(5000); assertTrue("still in the box" in body.said.last())
    }

    @Test fun `knows the buttons in other languages, by id or by place`() {
        fun mic(s: ScreenSnapshot) = Buttons.microphone(s)?.ref
        for (label in listOf("Mensaje de voz", "Message vocal", "رسالة صوتية", "")) assertEquals(label, 5, mic(chat(mic = label, id = "x")))
        assertEquals(5, mic(chat(mic = "", id = "conversation_entry_action_button"))); assertEquals(5, mic(chat(pkg = "com.whatsapp.w4b"))); assertNull(mic(chat("hi"))); assertNull("only WhatsApp works this way", mic(chat(pkg = "com.other")))
        assertNotNull(Buttons.recorder(recorder("Pausar", "Excluir", "Enviar"))); assertNotNull(Buttons.recorder(recorder("إيقاف مؤقت", "حذف", "إرسال"))); assertNull("no way to pause", Buttons.recorder(recorder("Timer")))
        assertNull("silent is not delete", Buttons.recording(recorder(delete = "Silent")))
    }

    @Test fun `sending is guarded whatever the button is called`() {
        val gate = RiskGate(); fun judge(s: ScreenSnapshot, ref: Int, held: Boolean = false) = gate.judge(if (held) Step.LongPress(Target.Ref(ref)) else Step.Tap(Target.Ref(ref)), s.node(ref), s, "tell Ada hi")
        val odd = chat("hi").let { s -> s.copy(nodes = s.nodes.map { if (it.ref == 5) it.copy(description = "Göndermek", viewId = "$wa:id/conversation_entry_action_button") else it }) }
        assertEquals("Send “hi” to Ada Boateng?", (judge(odd, 5) as Verdict.Ask).question)
        assertEquals("by its place alone", "Send “hi” to Ada Boateng?", (judge(odd.copy(nodes = odd.nodes.map { if (it.ref == 5) it.copy(viewId = "") else it }), 5) as Verdict.Ask).question)
        assertEquals(Verdict.Go, judge(odd, 4)); assertEquals("Send your voice note to Ada Boateng?", (judge(recorder(), 4) as Verdict.Ask).question)
        assertTrue("letting go would send", judge(chat(), 5, held = true) is Verdict.No)
    }

    @Test fun `tells speaking from silence in quiet and noisy places`() {
        fun ends(f: Finished, levels: List<Float?>) = levels.indexOfFirst { f.hear(it, 100) }
        val words = List(60) { if (it % 6 < 4) .12f else .02f }
        for (room in listOf(.001f, .03f)) ends(Finished(), words.map { it + room } + List(100) { room }).let { assertTrue("five seconds after the last word, room $room: $it", it in 105..110) }
        assertEquals("not a word", 199, ends(Finished(), List(300) { .002f })); assertEquals("Android keeps the sound", -1, ends(Finished(), List(3000) { null }))
    }

    @Test fun `the finger goes up, and across to the far side`() {
        assertEquals((950 to 1300) to (125 to 1800), VoiceNote.slide(Bounds(900, 1750, 1000, 1850), 1000, 2000)); assertEquals("written right to left", 875 to 1800, VoiceNote.slide(Bounds(0, 1750, 100, 1850), 1000, 2000).second)
        assertTrue("stays on a small screen", VoiceNote.slide(Bounds(900, 100, 1000, 200), 1000, 800).first.second > 0)
    }

    @Test fun `understands being asked for one`() {
        for (s in listOf("send Ada a voice note", "Hey Bodi, please send a voice message to Ada", "record a voice note for Ada on WhatsApp", "leave Ada a voice message", "voice note Ada")) assertEquals(s, I.VoiceNote("Ada"), Reflex.understand(s))
        for (s in listOf("send a voice note to everyone", "send her a voice note", "send Ada a voice note and then open YouTube")) assertTrue(s, Reflex.understand(s) is I.Task)
    }
}

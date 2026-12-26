package app.bodi.core

import app.bodi.core.assist.Finger
import app.bodi.core.assist.Note
import app.bodi.core.life.*
import app.bodi.core.reflex.Reflex
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import app.bodi.core.reflex.Intent as I

@OptIn(ExperimentalCoroutinesApi::class)
class VoiceOnlyTest {
    @get:Rule val tmp = TemporaryFolder()
    private val body = FakeBody().apply { people = listOf(Contact("Abena Mensah", "+233200000001")); voiceOnly = true }
    private val list = screen("app.list", node(0, "Inbox", "Text", click = false), node(1, "Ada"), node(2, "Kofi"))
    private val phone = FakePhone(list)
    private val store by lazy { LifeStore(tmp.root.resolve("l.json")) }
    private fun TestScope.bodi() = Bodi(backgroundScope, phone, body, store, { null })
    private fun TestScope.say(b: Bodi, s: String): String { b.hear(s); runCurrent(); return body.said.last() }
    private fun chat(who: String, text: String, reply: Boolean = true, pkg: String = "com.whatsapp", at: Long = 1) = Note("WhatsApp", pkg, who, text, at, true, "$who key", reply)

    @Test fun `understands what people say without looking`() {
        for ((said, want) in mapOf(
            "call mum" to I.Call("mum"), "Hey Bodhi, phone my doctor" to I.Call("my doctor"), "answer the call" to I.AnswerCall, "pick up" to I.AnswerCall, "hang up" to I.HangUp, "decline the call" to I.HangUp,
            "read my messages" to I.ReadMessages, "read my WhatsApp" to I.ReadMessages, "reply saying see you soon, thanks" to I.Reply(null, "see you soon, thanks"), "reply to Ada: on my way" to I.Reply("Ada", "on my way"),
            "next" to I.Move(1, true), "next item" to I.Move(1, false), "previous" to I.Move(-1, true), "go to the top" to I.Move(0, false), "press that" to I.PressThat, "spell that" to I.Spell,
            "type hello world please" to I.TypeOut("hello world please"), "I'm blind" to I.VoiceOnly(true), "turn on voice only" to I.VoiceOnly(true), "voice only off" to I.VoiceOnly(false),
            "turn off hey bodi" to I.HeyBodi(false), "turn on Hey Bodie" to I.HeyBodi(true), "learn my voice again" to I.LearnMyVoice,
        )) assertEquals(said, want, Reflex.understand(said))
        for (s in listOf("call me a taxi", "call an ambulance company", "read the message from Ada and then call her")) assertTrue(s, Reflex.understand(s) is I.Task)
        assertEquals("the next video, as before", app.bodi.core.action.Direction.DOWN, (Reflex.understand("next video") as I.Scroll).direction)
    }

    @Test fun `moves through a screen, and chooses`() = runTest {
        val b = bodi()
        assertEquals("Inbox.", say(b, "next")); assertEquals("Ada, button.", say(b, "next")); assertEquals("Kofi, button.", say(b, "next item"))
        assertEquals("Ada, button.", say(b, "previous")); assertEquals("capital A, D, A.", say(b, "spell that"))
        phone.onTap["Ada"] = { screen("app.list", node(0, "Hello from Ada", "Text", click = false)) }
        assertTrue("it says where that led", "Hello from Ada" in say(b, "press that")); assertTrue("tap Ada" in phone.log)
    }

    @Test fun `goes on past the bottom of the screen`() = runTest {
        val b = bodi(); repeat(3) { say(b, "next") }
        assertEquals("That's the end.", say(b, "next"))
        val more = object : app.bodi.core.action.Phone by phone { override suspend fun scroll(node: app.bodi.core.screen.UiNode?, on: app.bodi.core.screen.ScreenSnapshot, direction: app.bodi.core.action.Direction): Boolean { phone.now = screen("app.list", node(0, "Kofi"), node(1, "Yaw")); return true } }
        phone.now = list
        val c = Bodi(backgroundScope, more, body, store, { null }); repeat(3) { say(c, "next") }
        assertEquals("Yaw, button.", say(c, "next")); assertEquals("Kofi, button.", say(c, "previous"))
    }

    @Test fun `a plain next is still the next video for people who can see`() = runTest {
        body.voiceOnly = false; val b = bodi()
        b.hear("next"); runCurrent(); assertEquals("scroll DOWN", phone.log.last())
        say(b, "next item"); b.hear("next"); runCurrent(); assertEquals("moving through the screen now", 1, phone.log.count { it == "scroll DOWN" })
    }

    @Test fun `waits for an app to appear before describing it`() = runTest {
        val home = screen("com.android.launcher3", node(0, "Gmail"))
        phone.now = home; phone.onOpen["settings"] = { home }; val b = bodi()
        b.hear("open settings"); runCurrent(); assertTrue(body.said.isEmpty())
        phone.now = screen("com.android.settings", node(0, "Network"), app = "Settings"); testScheduler.advanceTimeBy(200); runCurrent()
        assertEquals("Settings. Network.", body.said.last()); phone.now = home; assertTrue("on the home screen" in say(b, "read the screen"))
    }

    @Test fun `calls only after a yes`() = runTest {
        val b = bodi()
        assertEquals("Call Abena Mensah?", say(b, "call Abena")); say(b, "no"); assertTrue(body.calls.isEmpty())
        say(b, "call Abena"); b.hear("yes"); runCurrent(); assertEquals(listOf("+233200000001"), body.calls)
        assertTrue("no call" in say(b, "hang up").lowercase()); body.ringing = true; assertEquals("Call ended.", say(b, "hang up"))
    }

    @Test fun `reads messages one by one and answers them`() = runTest {
        body.notes = listOf(chat("Ada", "Are you home?", at = 5), chat("Kofi", "Your code is 482913", at = 3), chat("My Bank", "Balance low", pkg = "com.mybank", at = 9), chat("Shop", "Sale", at = 1, reply = false))
        val b = bodi(); val first = say(b, "read my messages")
        assertEquals("Messages from 3 chats. Ada, on WhatsApp: Are you home? Reply, next, or stop?", first)
        assertEquals("What should I say?", say(b, "reply")); assertEquals("Send “Yes, nearly there” to Ada?", say(b, "Yes, nearly there"))
        val second = say(b, "yes"); assertEquals(listOf("Ada: Yes, nearly there"), body.replies)
        assertTrue(second, second.startsWith("Sent to Ada. Kofi") && "482913" !in second)
        assertTrue("Shop" in say(b, "next")); assertTrue("can't be answered" in say(b, "reply"))
    }

    @Test fun `an answer needs a yes, and the same message`() = runTest {
        body.notes = listOf(chat("Ada", "Hi")); val b = bodi()
        assertEquals("Send “on my way” to Ada?", say(b, "reply saying on my way")); assertEquals("Okay, not sent.", say(b, "no"))
        say(b, "reply saying on my way"); body.notes = emptyList(); assertTrue("changed or gone" in say(b, "yes")); assertTrue(body.replies.isEmpty())
    }

    @Test fun `a locked phone gives nothing away`() = runTest {
        body.notes = listOf(chat("Ada", "The key is under the mat")); body.isLocked = true; val b = bodi()
        say(b, "what time is it").let { assertTrue(it, "It's" in it) }
        for (s in listOf("what did I miss", "read my messages", "read the screen", "call Abena", "who is my doctor", "what do you remember about me", "say that again", "forget everything", "turn on hey bodi", "learn my voice", "open WhatsApp", "what did I save"))
            assertEquals(s, "Unlock your phone first, then ask me again.", say(b, s))
        b.overhear("open settings"); runCurrent(); assertTrue(phone.log.isEmpty() && body.calls.isEmpty() && body.learning == 0)
    }

    @Test fun `a question asked before the phone was locked can't be approved after`() = runTest {
        val b = bodi(); say(b, "call Abena"); body.isLocked = true
        say(b, "yes"); assertTrue(body.calls.isEmpty()); say(b, "no"); assertEquals("Okay, I won't call.", body.said.last())
    }

    @Test fun `never types into a password box, or says one`() = runTest {
        phone.now = screen("app.x", node(0, "hunter2", "EditText", edit = true, password = true, hint = "Password", focused = true)); val b = bodi()
        assertTrue("don't type passwords" in say(b, "type hunter3")); assertTrue(phone.log.none { it.startsWith("type") })
        assertFalse("hunter" in say(b, "next")); assertFalse("H, U" in say(b, "spell that"))
        assertEquals("Wi-Fi, on.", Finger.describe(node(0, "Wi-Fi").copy(checkable = true, checked = true)))
    }
}

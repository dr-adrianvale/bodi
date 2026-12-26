package app.bodi.core

import app.bodi.core.life.*
import app.bodi.core.llm.*
import app.bodi.core.reflex.Reflex
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import app.bodi.core.reflex.Intent as I

@OptIn(ExperimentalCoroutinesApi::class)
class MemoryTest {
    @get:Rule val tmp = TemporaryFolder()
    private val body = FakeBody().apply { people = listOf(Contact("Abena Mensah", "+233200000001"), Contact("Kofi Boateng", "+233200000002")) }
    private val phone = FakePhone(screen("home"))
    private val store by lazy { LifeStore(tmp.root.resolve("l.json")) }
    private fun TestScope.bodi(llm: Llm? = null) = Bodi(backgroundScope, phone, body, store, { llm })
    private fun TestScope.say(b: Bodi, s: String): String { b.hear(s); runCurrent(); return body.said.last() }

    @Test fun `remembers, recalls, replaces and forgets by voice`() = runTest {
        val b = bodi()
        assertEquals("Okay, I'll remember that your doctor is Kwame Asante.", say(b, "Hey Bodi, remember that my doctor is Kwame Asante"))
        say(b, "remember I parked on level 3"); say(b, "remember my doctor is Efua Owusu")
        assertEquals(2, store.life.facts.size); assertEquals("Your doctor is Efua Owusu.", say(b, "who is my doctor?")); assertEquals("You parked on level 3.", say(b, "where did I park"))
        assertTrue("level 3" in say(b, "what do you remember about me")); assertTrue("forgotten" in say(b, "forget about my doctor")); assertEquals(1, store.life.facts.size)
        assertEquals("it survives a restart", store.life.facts, LifeStore(tmp.root.resolve("l.json")).life.facts)
    }

    @Test fun `secrets are never kept`() = runTest {
        val b = bodi(); for (s in listOf("remember my password is tiger", "remember that my pin is 4821", "remember my card is 4111 1111 1111 1111")) assertTrue(s, "password manager" in say(b, s))
        assertTrue(store.life.facts.isEmpty())
    }

    @Test fun `my mum becomes a person in the contacts`() = runTest {
        val b = bodi(); say(b, "remember my mum is Abena Mensah"); b.hear("message my mum saying I'm home"); runCurrent()
        assertTrue("${phone.log}", phone.log.first().startsWith("url whatsapp://send?phone=233200000001")); b.stop()
        b.hear("message my brother saying hi"); runCurrent(); assertTrue(body.question!!, "Who is your brother" in body.question!!)
        b.hear("Kofi"); runCurrent(); assertTrue("233200000002" in phone.log.last()); assertEquals("My brother is Kofi Boateng", store.life.facts.first().text)
    }

    @Test fun `forgetting everything needs a yes and keeps saved things`() = runTest {
        store.update { it.copy(facts = listOf(Fact(1, 1, "My mum is Abena")), reminders = listOf(Reminder(2, 9_999_999_999_999, "pills")), history = listOf(Event(3, 1, "a", "b"))) }
        val b = bodi(); b.hear("forget everything"); runCurrent(); b.answer(false); runCurrent(); assertEquals(1, store.life.facts.size)
        b.hear("forget everything"); runCurrent(); b.answer(true); runCurrent()
        assertTrue(store.life.facts.isEmpty()); assertEquals(1, store.life.reminders.size); assertTrue(store.life.history.none { it.id == 3L })
    }

    @Test fun `the model is told, and may only add with a yes`() = runTest {
        store.update { it.copy(facts = listOf(Fact(1, 1, "I prefer window seats"))) }
        val offer = call("remember", """{"fact":"I am vegetarian"}"""); val llm = FakeLlm(offer, text("Okay."), offer, text("Okay."), call("remember", """{"fact":"My password is x"}"""), text("No."))
        val b = bodi(llm)
        b.hear("book me a table somewhere nice"); runCurrent(); assertTrue("window seats" in llm.asked[0].allText()); assertEquals("Shall I remember that you are vegetarian?", body.question)
        b.answer(false); runCurrent(); assertEquals(1, store.life.facts.size)
        b.hear("book another table somewhere nice"); runCurrent(); b.answer(true); runCurrent(); assertEquals("I am vegetarian", store.life.facts.first().text)
        body.question = null; b.hear("sort out something else entirely"); runCurrent(); assertNull(body.question); assertEquals(2, store.life.facts.size)
    }

    @Test fun `history can be read, holds no codes, and can be switched off`() = runTest {
        val b = bodi(); say(b, "directions to Kotoka Airport"); assertEquals("directions to Kotoka Airport", store.life.history.single().asked)
        say(b, "search google for your code is 482913"); assertFalse("482913" in store.life.history.first().asked)
        store.update { it.copy(keepHistory = false) }; say(b, "directions to Kumasi"); assertEquals(2, store.life.history.size)
    }

    @Test fun `phrases mean what they say`() {
        fun check(s: String, i: I) = assertEquals(s, i, Reflex.understand(s))
        check("forget it", I.Stop); check("remember this video", I.Save(null)); check("remember this", I.Save(null)); check("forget everything about me", I.ForgetEverything); check("my name is Ama", I.Remember("my name is Ama"))
        check("stop reminding me to call Ada", I.CancelReminder("call Ada")); check("remember to buy milk", I.Task("remember to buy milk")); check("what's on my screen", I.ReadScreen)
    }
}

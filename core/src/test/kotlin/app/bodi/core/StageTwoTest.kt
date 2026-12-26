package app.bodi.core

import app.bodi.core.action.Picture
import app.bodi.core.life.*
import app.bodi.core.llm.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
class StageTwoTest {
    @get:Rule val tmp = TemporaryFolder()
    private val body = FakeBody()
    private fun store() = LifeStore(tmp.root.resolve("life.json"))
    private fun TestScope.bodi(phone: FakePhone, llm: Llm?, store: LifeStore) =
        Bodi(backgroundScope, phone, body, store, { llm }, clock = { 1_000_000_000_000 + testScheduler.currentTime }, zone = { ZoneId.of("UTC") })
    private val video = screen("com.tiktok", node(0, "Earn 300 dollars a day with this trick", click = false))
    private fun pictures() = tmp.root.resolve("pictures").list().orEmpty().size
    private val verdict = call("report_verdict", """{"claim":"c","ruling":"unproven","summary":"Nobody can say.","catch":"","source_urls":[]}""")

    @Test fun `a saved video is looked at, researched with its pictures, then they are deleted`() = runTest {
        val s = store(); val llm = FakeLlm(verdict); val b = bodi(FakePhone(video), llm, s)
        b.hear("save this video"); runCurrent()
        assertTrue("answers before looking", body.said.last().startsWith("Saved.")); assertEquals("research waits for the pictures", 0, body.research)
        advanceTimeBy(4000); runCurrent(); assertEquals(3, pictures()); assertEquals(1, body.research)
        b.researchSaved(); assertEquals(3, llm.asked[0].messages[0].parts.count { it is Part.Image }); assertEquals(0, pictures())
    }

    @Test fun `leaving the video or a secret on screen stops the pictures`() = runTest {
        val s = store(); val phone = FakePhone(video); val b = bodi(phone, FakeLlm(), s)
        b.hear("save this"); runCurrent(); phone.now = screen("com.whatsapp", node(0, "hi")); advanceTimeBy(4000); runCurrent(); assertEquals(1, pictures())
        phone.now = screen("com.x", node(0, "Your code is 482913", click = false)); b.hear("save this"); runCurrent(); assertEquals(1, pictures())
    }

    @Test fun `a picture is dropped if the screen changed while it was taken`() = runTest {
        val phone = FakePhone(video); val b = bodi(phone, FakeLlm(), store())
        phone.onPicture = { phone.now = screen("com.tiktok", node(0, "Your code is 482913", click = false)) }
        b.hear("save this"); runCurrent(); advanceTimeBy(4000); runCurrent(); assertEquals(0, pictures())
    }

    @Test fun `removing a saved item removes its pictures`() {
        val s = store(); s.update { it.copy(saved = listOf(Saved(7, 7, "t", app.bodi.core.claims.Moment("a", "b")))) }
        s.addPicture(7, Picture("aGk=", 1, 1)); assertEquals("aGk=", s.pictures(7).single().jpegBase64)
        s.addPicture(8, Picture("aGk=", 1, 1)); assertEquals("nothing for an unknown item", 1, pictures())
        s.update { it.copy(saved = emptyList()) }; assertEquals(0, pictures())
    }

    @Test fun `times what it does, but not while waiting for a person`() = runTest {
        val s = store(); val phone = FakePhone(screen("home", node(0, "Pay"))); val b = bodi(phone, null, s)
        b.hear("go back"); runCurrent(); assertEquals(How.REFLEX, s.life.timings.single().how)
        b.hear("press pay"); runCurrent(); advanceTimeBy(5000); b.hear("yes"); runCurrent(); assertTrue("tap Pay" in phone.log); assertEquals(1, s.life.timings.size)
        b.hear("how fast are you"); assertTrue(body.said.last(), "everyday requests start in 0 milliseconds" in body.said.last())
    }

    @Test fun `speed is reported as the usual case`() {
        val t = listOf(100L, 120L, 9000L).map { Timing(How.NEW, it, it * 2) }
        assertEquals(Pace(How.NEW, 120, 240, 3), Speed.summary(t).single()); assertEquals("1.5 seconds", Speed.say(1500))
    }

    @Test fun `voices are few, offline, near home and named for people`() {
        fun v(id: String, tag: String, q: Int = 400, online: Boolean = false, installed: Boolean = true) = app.bodi.core.assist.VoiceInfo(id, java.util.Locale.forLanguageTag(tag), q, online, installed)
        val c = app.bodi.core.assist.Voices.choices(listOf(v("us", "en-US"), v("gb-net", "en-GB", online = true), v("gb-low", "en-GB", 300), v("gb", "en-GB"), v("en-gb-language", "en-GB"), v("fr", "fr-FR"), v("gone", "en-GB", installed = false)), java.util.Locale.UK)
        assertEquals(listOf("gb", "gb-low", "us"), c.map { it.id }); assertEquals("Voice 1, United Kingdom", c[0].title)
        assertEquals("gb", app.bodi.core.assist.Voices.next(c, "us")?.id); assertEquals("gb", app.bodi.core.assist.Voices.next(c, "unknown")?.id); assertNull(app.bodi.core.assist.Voices.next(c.take(1), "gb"))
    }

    @Test fun `the voice changes when asked`() = runTest {
        val b = bodi(FakePhone(video), null, store()); b.hear("use a different voice"); runCurrent(); assertTrue(body.said.last(), "only has one" in body.said.last())
        body.voices = 3; b.hear("change your voice"); runCurrent(); assertTrue("How's this" in body.said.last())
    }
}

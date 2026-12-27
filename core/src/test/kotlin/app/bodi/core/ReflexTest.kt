package app.bodi.core

import app.bodi.core.action.*
import app.bodi.core.reflex.*
import app.bodi.core.reflex.Intent as I
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDateTime

class ReflexTest {
    private fun check(s: String, i: I) = assertEquals(s, i, Reflex.understand(s))

    @Test fun understands() {
        check("Hey Bodi, stop", I.Stop); check("go back please", I.Press(SystemKey.BACK)); check("next video", I.Scroll(Direction.DOWN)); check("scroll up", I.Scroll(Direction.UP))
        check("Can you please open WhatsApp for me?", I.OpenApp("WhatsApp")); check("Is this true?", I.FactCheck(null)); check("fact check that coffee cures cancer", I.FactCheck("coffee cures cancer"))
        check("save this video", I.Save(null)); check("save this and remind me tomorrow at 9", I.Save("tomorrow at 9")); check("save this for later", I.Save(null))
        check("is this a scam", I.ScamCheck); check("what's on my screen", I.ReadScreen); check("I'm lost", I.WhatCanIDo)
        check("message Ada saying I'm running late", I.Message("Ada", "I'm running late", null)); check("whatsapp Ada: thank you", I.Message("Ada", "thank you", MessageApp.WHATSAPP))
        check("tell Ada that dinner is ready and we should open the wine", I.Message("Ada", "dinner is ready and we should open the wine", null))
        check("check up on Ada for me", I.CheckOn("Ada")); check("check on Mum every week", I.KeepInTouch("Mum", 7)); check("check on this person for me", I.CheckOn("this person"))
        check("remind me to look in the oven in 20 minutes", I.Remind("look in the oven", "in 20 minutes")); check("remind me tomorrow at 9 to call the bank", I.Remind("call the bank", "tomorrow at 9"))
        check("show me how to send a photo", I.Teach("send a photo")); check("press the blue button", I.TapOn("blue"))
    }
    @Test fun leavesHardThingsToTheModel() {
        for (s in listOf("open Spotify and play jazz", "tell me that joke again", "what's the weather", "message my friends group that I'm late", "find a cheap flight to Accra", "remind me to buy milk"))
            assertTrue(s, Reflex.understand(s) is I.Task)
    }
    @Test fun isInstant() {
        repeat(2000) { Reflex.understand("find me a cheap flight to accra next friday evening") }
        val t = System.nanoTime(); repeat(1000) { Reflex.understand("find me a cheap flight to accra next friday evening") }
        val us = (System.nanoTime() - t) / 1_000_000.0; println("reflex: ${us}us each"); assertTrue("$us", us < 2000)
    }

    private val now = LocalDateTime.of(2026, 12, 25, 17, 0) // a Friday
    private fun at(s: String, d: Int, h: Int, m: Int = 0) = assertEquals(s, LocalDateTime.of(2026, 12, d, h, m), WhenParser.parse(s, now))
    @Test fun times() {
        at("in 20 minutes", 25, 17, 20); at("in half an hour", 25, 17, 30); at("tomorrow", 26, 9); at("tomorrow at 3", 26, 15); at("tomorrow at 7am", 26, 7); at("at 6", 25, 18)
        at("tonight", 25, 20); assertEquals(LocalDateTime.of(2027, 1, 1, 9, 0), WhenParser.parse("friday", now))
    }
    @Test fun moreTimes() {
        at("sunday evening", 27, 18, 30); at("in 2 days at 10am", 27, 10); at("saturday at 8:15 pm", 26, 20, 15); at("at 9am", 26, 9)
        for (s in listOf("soon", "when i get home", "tomorrow at 25", "yesterday", "in 0 minutes", "today at 9am", "every day")) assertNull(s, WhenParser.parse(s, now))
    }

    @Test fun `listening to a video is asked for in many ways`() {
        for (s in listOf("Bodi, are you hearing this?", "can you hear this", "listen to this video")) assertEquals(s, I.WatchWithMe(true), Reflex.understand(s))
        assertEquals(I.WatchWithMe(false), Reflex.understand("stop listening to that")); assertEquals(I.CanYouHear, Reflex.understand("can you hear me"))
    }
}

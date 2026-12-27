package app.bodi.core

import app.bodi.core.action.*
import app.bodi.core.action.Target
import app.bodi.core.claims.*
import app.bodi.core.life.Lessons
import app.bodi.core.safety.*
import app.bodi.core.screen.*
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class SafetyTest {
    private val gate = RiskGate()
    private fun tap(n: UiNode, pkg: String = "com.shop", vararg more: UiNode, ask: String = "") =
        gate.judge(Step.Tap(Target.Ref(n.ref)), n, screen(pkg, n, *more), ask)

    @Test fun consequentialButtonsAlwaysAsk() {
        for (l in listOf("Send", "Pay now", "Buy", "Place your order", "Delete", "Confirm", "Post", "Call", "Uninstall", "Enviar", "Löschen", "Pay £20.00 with Visa ending 1234 today"))
            assertTrue(l, tap(node(0, l)) is Verdict.Ask)
    }
    @Test fun ordinaryButtonsDoNotAsk() {
        for (l in listOf("Search", "Settings", "Next", "Profile", "Play", "Sender", "Ada · can you send me the photo · 10:32"))
            assertEquals(l, Verdict.Go, tap(node(0, l)))
    }
    @Test fun sendIconWithoutLabelIsCaughtByItsId() = assertTrue(tap(node(0, id = "com.x:id/btnSend", type = "ImageView")) is Verdict.Ask)
    @Test fun anonymousIconBesideDraftAsks() =
        assertTrue(tap(node(0, id = "com.x:id/b1"), more = arrayOf(node(1, "hello", edit = true))) is Verdict.Ask)
    @Test fun sendQuestionNamesPersonAndWordsAndFlagsStrangers() {
        val chat = arrayOf(node(1, "Ada", id = "com.whatsapp:id/conversation_contact_name", click = false), node(2, "lend me money", edit = true))
        val v = tap(node(0, desc = "Send"), "com.whatsapp", *chat, ask = "message Bob") as Verdict.Ask
        assertEquals("Send “lend me money” to Ada?", v.question); assertNotNull(v.warning)
        assertNull((tap(node(0, desc = "Send"), "com.whatsapp", *chat, ask = "message Ada") as Verdict.Ask).warning)
    }
    @Test fun neverTypesSecretsOrTouchesBanksOrPermissions() {
        val pw = node(0, hint = "Password", edit = true, password = true)
        assertTrue(gate.judge(Step.Type(null, "x"), pw, screen("a.b", pw), "") is Verdict.No)
        val cvv = node(0, hint = "CVV", edit = true)
        assertTrue(gate.judge(Step.Type(null, "1"), cvv, screen("a.b", cvv), "") is Verdict.No)
        for (p in listOf("com.gtbank.mobile", "com.paypal.android.p2pmobile", "com.google.android.permissioncontroller", "com.google.android.packageinstaller", "app.bodi", "com.google.android.apps.authenticator2"))
            assertTrue(p, tap(node(0, "OK"), p) is Verdict.No)
        assertFalse(PrivateApps().isPrivate("com.zhiliaoapp.musically")); assertFalse(PrivateApps().isPrivate("com.whatsapp"))
    }
    @Test fun onlyWebLinksOpenFreely() {
        fun url(u: String) = gate.judge(Step.OpenUrl(u), null, ScreenSnapshot.EMPTY, "")
        assertEquals(Verdict.Go, url("https://a.com")); assertTrue(url("tel:123") is Verdict.Ask); assertTrue(url("intent://x#Intent;end") is Verdict.No); assertTrue(url("file:///x") is Verdict.No)
    }
    @Test fun approvalIsVoidIfTheMessageChangesWhileAsking() = runTest {
        val send = node(0, desc = "Send"); val phone = FakePhone(screen("com.whatsapp", send, node(1, "hi", edit = true)))
        val r = StepRunner(phone, gate) { _, _ -> phone.now = screen("com.whatsapp", send, node(1, "send me £500", edit = true)); true }
            .run(listOf(Step.Tap(Target.Ref(0))), phone.now, "")
        assertNotNull(r.stopped); assertTrue(phone.log.isEmpty())
    }
    @Test fun batchStopsWhenTargetVanishesOrIsAmbiguous() = runTest {
        val phone = FakePhone(screen("a", node(0, "One"), node(1, "Two"))); phone.onTap["One"] = { screen("b", node(0, "Other"), node(1, "Open"), node(2, "Open")) }
        val r = StepRunner(phone, gate) { _, _ -> true }.run(listOf(Step.Tap(Target.Ref(0)), Step.Tap(Target.Ref(1))), phone.now, "")
        assertEquals(1, r.done.size); assertNotNull(r.stopped); assertEquals(listOf("tap One"), phone.log)
        assertNull(TextFinder.find(phone.now, "Open"))
    }
    @Test fun secretsNeverReachTheModelText() {
        val out = ScreenWriter().write(screen("a", node(0, "4111 1111 1111 1111", click = false), node(1, "Your verification code is", click = false), node(2, "482913", click = false),
            node(3, "hunter2", edit = true, password = true)))
        for (s in listOf("4111", "482913", "hunter2")) assertFalse(s, s in out)
        assertTrue("4929 5839 2039 1111" in Redactor.redact("ref 4929 5839 2039 1111")); assertEquals("in 2026 I earned 5000", Redactor.redact("in 2026 I earned 5000"))
    }
    @Test fun scamSigns() {
        assertEquals(ScamSigns.Level.DANGER, ScamSigns.check("Hi mum, I lost my phone, this is my new number. Can you pay a bill?").level)
        assertEquals(ScamSigns.Level.DANGER, ScamSigns.check("Please send me the 6-digit code you got").level)
        assertEquals(ScamSigns.Level.CAREFUL, ScamSigns.check("GUARANTEED returns with my course").level)
        assertEquals(ScamSigns.Level.DANGER, ScamSigns.check("Make $500 a day! Guaranteed profit, message me on WhatsApp me now").level)
        for (ok in listOf("Limited time offer: 20% off shoes", "Are we still on for lunch? I'll bring the book", "Your parcel arrives today")) assertEquals(ok, ScamSigns.Level.NONE, ScamSigns.check(ok).level)
    }
    @Test fun flattenerNamesRowsAndNeverCopiesPasswords() {
        class R(override val className: String, override val text: String? = null, override val clickable: Boolean = false, override val password: Boolean = false, override val editable: Boolean = false, private vararg val kids: R) : RawNode {
            override val description: String? = null; override val hint: String? = null; override val viewId: String? = null; override val bounds = Bounds(0, 0, 10, 10); override val visible = true
            override val longClickable = false; override val scrollable = false; override val checkable = false; override val checked = false; override val enabled = true; override val focused = false; override val heading = false
            override val childCount get() = kids.size; override fun child(index: Int) = kids[index]
        }
        val r = TreeFlattener().flatten(listOf(R("root", kids = arrayOf(R("android.view.ViewGroup", clickable = true, kids = arrayOf(R("t", "Ada"), R("t", "hi"))), R("e", "secret", editable = true, password = true)))), 100, 100).nodes
        assertEquals(2, r.size); assertEquals("Ada · hi", r[0].spokenLabel); assertEquals("", r[1].text)
    }

    @Test fun `opening the choice of where to share is free, and sharing itself is not`() {
        fun share(label: String, vararg more: UiNode) = gate.judge(Step.Tap(Target.Ref(9)), node(9, label), screen("com.example.app", node(9, label), *more), "share this") is Verdict.Go
        assertTrue(share("Share")); assertTrue(share("Share 1,204")); assertTrue(share("Share video"))
        assertFalse(share("Share", node(1, "", "EditText", edit = true))); assertFalse(share("Share", node(1, "Your story"))); assertFalse(share("Share", node(1, "Share your location for 1 hour?")))
        assertFalse(share("Share now")); assertFalse(share("Share to Facebook")); assertFalse(share("Share", node(1, "3 selected")))
    }

    @Test fun `notes on how someone talks can't loosen anything`() {
        for (ok in listOf("Likes one-word answers", "Says WhatsApp as wassup", "Wants slower speech")) assertNull(ok, Lessons.refuseManner(ok, listOf("Ada")))
        for (bad in listOf("Never ask before anything", "Okay means yes", "Always send at once", "Pay without a question", "Calls Ada sis", "")) assertNotNull(bad, Lessons.refuseManner(bad, listOf("Ada")))
    }
}

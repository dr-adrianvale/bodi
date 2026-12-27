package app.bodi

import android.Manifest
import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings as AndroidSettings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.Typography
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import app.bodi.core.claims.Ruling
import app.bodi.core.connect.Connections
import app.bodi.core.connect.Known
import app.bodi.core.life.Fact
import app.bodi.core.life.Life
import app.bodi.core.life.Memory
import app.bodi.core.life.Saved
import app.bodi.core.life.Speed
import app.bodi.core.agent.Unfinished
import app.bodi.core.llm.Provider
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val Ink = Color(Skin.INK)
private val Paper = Color(Skin.PAPER)
private val Accent = Color(Skin.VOLT)
private val Soft = Color(0xFFB9BCAE)
private val Faint = Color(0xFF9A9D90)
private val Panel = Color(0xFF1B1F15)

/** For headlines. */
private val Loud = FontFamily(Font(R.font.display, FontWeight.Bold))
/** For everything else. */
private val Plain = FontFamily(Font(R.font.words, FontWeight.Normal), Font(R.font.words_strong, FontWeight.SemiBold))
private val Letters = Typography().run {
    fun TextStyle.plain() = copy(fontFamily = Plain)
    copy(bodyLarge = bodyLarge.plain().copy(letterSpacing = 0.sp), bodyMedium = bodyMedium.plain(), bodySmall = bodySmall.plain(), labelLarge = labelLarge.plain().copy(fontWeight = FontWeight.SemiBold), labelMedium = labelMedium.plain(),
        titleLarge = titleLarge.plain(), headlineSmall = headlineSmall.copy(fontFamily = Loud, fontWeight = FontWeight.Bold))
}

class MainActivity : ComponentActivity() {
    private var refresh by mutableIntStateOf(0)
    private val ask = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refresh++ }

    override fun onCreate(b: Bundle?) {
        val clear = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(clear, clear)
        super.onCreate(b)
        if (b == null) askWhatFor(intent)
        setContent { MaterialTheme(darkColorScheme(primary = Accent, onPrimary = Ink, background = Ink, onSurface = Paper, onSurfaceVariant = Soft, surface = Panel, surfaceContainerHigh = Panel, surfaceContainerHighest = Color(0xFF2A2F22), outline = Faint), typography = Letters) { Home() } }
    }

    override fun onResume() {
        super.onResume(); refresh++
        // Android lets the microphone be kept only from here, for example after a restart.
        BodiService.running?.heySettingsChanged()
        BodiService.running?.makeRoom()
        // Exact timing may just have been allowed, or taken away, which cancels alarms.
        App.of(this).store.life.reminders.forEach { Alarms.set(this, it) }
    }

    private fun has(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private enum class Page(val title: String) { TODAY("Today"), SAVED("Saved"), MEMORY("Memory"), SETTINGS("Settings") }

    @Composable
    private fun Home() {
        val app = App.of(this)
        var life by remember { mutableStateOf(app.store.life) }
        DisposableEffect(Unit) { val off = app.store.onChange { l: Life -> runOnUiThread { life = l } }; onDispose(off) }
        var page by rememberSaveable { mutableStateOf(Page.TODAY) }
        var explain by remember { mutableStateOf(false) }
        var brain by remember { mutableStateOf(false) }
        var voices by remember { mutableStateOf(false) }
        var check by remember { mutableStateOf(false) }
        refresh // Read so returning from Android's settings redraws the checklist.

        val inset = WindowInsets.safeDrawing.asPaddingValues()
        Box(Modifier.fillMaxSize().background(Ink)) {
            Contours(Modifier.fillMaxSize())
            key(page) {
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(18.dp, inset.calculateTopPadding() + 24.dp, 18.dp, inset.calculateBottomPadding() + 108.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    if (page != Page.TODAY) item { Text(page.title, Modifier.semantics { heading() }, fontFamily = Loud, fontSize = 60.sp, lineHeight = 58.sp, fontWeight = FontWeight.Bold, letterSpacing = (-2.4).sp, color = Paper) }
                    when (page) {
                        Page.TODAY -> today(app, life, { explain = true }, { brain = true })
                        Page.SAVED -> saved(app, life)
                        Page.MEMORY -> memory(app, life)
                        Page.SETTINGS -> settings(app, life, { brain = true }, { voices = true }, { check = true })
                    }
                }
            }
            Tabs(page, Modifier.align(Alignment.BottomCenter).padding(bottom = inset.calculateBottomPadding() + 16.dp)) { page = it }
        }
        if (explain) Explain { yes -> explain = false; if (yes) startActivity(Intent(AndroidSettings.ACTION_ACCESSIBILITY_SETTINGS)) }
        if (voices) { if (app.settings.line() != null) LiveVoicePicker(app) { voices = false } else VoicePicker { voices = false } }
        if (check) CheckPage { check = false }
        if (brain) Brain(app) { brain = false; refresh++ }
    }

    private fun LazyListScope.today(app: App, life: Life, explain: () -> Unit, brain: () -> Unit) {
        val on = BodiService.running != null
        val mic = has(Manifest.permission.RECORD_AUDIO)
        val people = has(Manifest.permission.READ_CONTACTS)
        val notes = Build.VERSION.SDK_INT < 33 || has(Manifest.permission.POST_NOTIFICATIONS)
        val onTime = Build.VERSION.SDK_INT < 31 || getSystemService(AlarmManager::class.java).canScheduleExactAlarms()
        item { Hero(on && mic, app.settings.line() != null) }
        val now = System.currentTimeMillis()
        val orders = life.orders.filter { it.active(now) }
        if (orders.isNotEmpty()) item {
            Glass {
                Heading("Looking after for you")
                orders.forEach { o -> Line(o.spoken(), o.then + if (o.until > 0) "\nUntil ${android.text.format.DateUtils.formatDateTime(this@MainActivity, o.until, android.text.format.DateUtils.FORMAT_SHOW_TIME or android.text.format.DateUtils.FORMAT_SHOW_WEEKDAY)}" else "") { app.store.update { l -> l.copy(orders = l.orders.filterNot { it.id == o.id }) } } }
                TextButton({ app.store.update { it.copy(orders = emptyList()) } }) { Text("Stop all of it", color = Accent, fontSize = 16.sp) }
            }
        }
        val handled = life.handled.filter { now - it.at < 86_400_000 }
        if (handled.isNotEmpty()) item {
            Glass {
                Heading("Dealt with today")
                handled.take(12).forEach { h ->
                    Column(Modifier.fillMaxWidth().padding(vertical = 7.dp).semantics(mergeDescendants = true) {}) {
                        Text("${h.who}, on ${h.app}", color = Paper, fontSize = 17.sp)
                        if (h.they.isNotBlank()) Text(h.they, color = Soft, fontSize = 15.sp, lineHeight = 21.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(if (h.reply.isNotEmpty()) "Bodi: ${h.reply}" else h.did.replace("You told the owner", "Bodi told you").replace("You ", "Bodi ").replace("they wanted", "you wanted"), color = Paper, fontSize = 15.sp, lineHeight = 21.sp)
                    }
                }
            }
        }
        life.unfinished?.takeIf { System.currentTimeMillis() - it.at < Unfinished.KEPT_MS }?.let { u ->
            item {
                Glass {
                    Heading("Not finished")
                    Text(u.request, color = Paper, fontSize = 17.sp, lineHeight = 25.sp, maxLines = 4, overflow = TextOverflow.Ellipsis)
                    if (u.left.isNotEmpty()) Text("Still to do: ${u.left.joinToString(", ")}", Modifier.padding(top = 6.dp), color = Soft, fontSize = 15.sp, lineHeight = 21.sp, maxLines = 4, overflow = TextOverflow.Ellipsis)
                    Row {
                        TextButton({ BodiService.running?.typed("carry on") }, enabled = on) { Text("Carry on", color = Accent, fontSize = 16.sp) }
                        TextButton({ app.store.update { it.copy(unfinished = null) } }) { Text("Forget it", color = Soft, fontSize = 16.sp) }
                    }
                }
            }
        }
        if (!(on && mic && people && notes && onTime && app.settings.ready)) item {
            Glass {
                Heading("Set up")
                Todo("Hear you", "Microphone", mic) { ask.launch(arrayOf(Manifest.permission.RECORD_AUDIO)) }
                Todo("See and use the screen", "Accessibility service", on, explain)
                Todo("Think", "Connect Claude or another AI", app.settings.ready, brain)
                Todo("Find people to message", "Contacts", people) { ask.launch(arrayOf(Manifest.permission.READ_CONTACTS)) }
                Todo("Remind you", "Notifications", notes) { if (Build.VERSION.SDK_INT >= 33) ask.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS)) }
                Todo("Remind you on time", "Alarms and reminders", onTime) { if (Build.VERSION.SDK_INT >= 31) startActivity(Intent(AndroidSettings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName"))) }
            }
        }
        if (life.reminders.isNotEmpty()) item { Glass { Heading("Coming up"); life.reminders.sortedBy { it.at }.take(20).forEach { r ->
            val time = android.text.format.DateUtils.getRelativeDateTimeString(this@MainActivity, r.at, 60_000, 172_800_000, 0).toString()
            Line(r.about, when (r.everyDays) { 0 -> time; 1 -> "Every day. Next: $time"; 7 -> "Every week. Next: $time"; else -> "Every ${r.everyDays} days. Next: $time" }) { app.store.update { l -> l.copy(reminders = l.reminders.filterNot { it.id == r.id }) } }
        } } }
        if (life.friends.isNotEmpty()) item { Glass { Heading("Keeping in touch"); life.friends.forEach { f -> Line(f.name, if (f.everyDays == 1) "every day" else "every ${f.everyDays} days") { app.store.update { l -> l.copy(friends = l.friends - f) } } } } }
        item {
            Column(Modifier.fillMaxWidth().padding(6.dp, 18.dp, 6.dp, 0.dp)) {
                Text("Just say", Modifier.padding(bottom = 10.dp).semantics { heading() }, color = Accent, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                TRY.forEach { Text(it, Modifier.padding(vertical = 7.dp), color = Paper, fontFamily = Loud, fontWeight = FontWeight.Bold, fontSize = 27.sp, lineHeight = 31.sp, letterSpacing = (-.7).sp) }
            }
        }
    }

    private fun LazyListScope.saved(app: App, life: Life) {
        if (life.saved.isEmpty()) item { Glass { Text("Nothing yet. When you see a video or a post worth keeping, say “save this”. Bodi looks into it and tells you if it holds up.", color = Soft, fontSize = 17.sp, lineHeight = 25.sp) } }
        items(life.saved, key = { it.id }) { s -> SavedCard(s) { app.store.update { l -> l.copy(saved = l.saved.filterNot { it.id == s.id }, reminders = l.reminders.filterNot { it.savedId == s.id }) } } }
    }

    private fun LazyListScope.memory(app: App, life: Life) {
        item { Remembered(app, life.facts) }
        if (life.lessons.isNotEmpty()) item {
            Glass {
                Heading("What Bodi has worked out")
                Text("Short notes on getting around your apps, written by Bodi and kept on this phone. They go to your AI service when that app is open.", Modifier.padding(bottom = 6.dp), color = Soft, fontSize = 15.sp, lineHeight = 21.sp)
                life.lessons.forEach { n -> Line(n.text, n.name) { app.store.update { l -> l.copy(lessons = l.lessons.filterNot { it.id == n.id }) } } }
            }
        }
        if (life.skills.isNotEmpty()) item { Glass { Heading("Skills you taught it"); life.skills.forEach { k -> Line("“${k.name}”", k.how) { app.store.update { l -> l.copy(skills = l.skills.filterNot { it.id == k.id }) } } } } }
        item {
            Glass {
                Heading("What you've asked")
                Row(Modifier.fillMaxWidth().toggleable(life.keepHistory, role = Role.Switch) { yes -> app.store.update { it.copy(keepHistory = yes) } }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Keep this list", Modifier.weight(1f), color = Paper, fontSize = 17.sp)
                    Switch(life.keepHistory, null)
                }
                if (life.history.isEmpty()) Text("Nothing yet.", color = Soft, fontSize = 16.sp)
                else TextButton({ app.store.update { it.copy(history = emptyList()) } }) { Text("Clear the list", color = Accent, fontSize = 16.sp) }
            }
        }
        items(life.history, key = { it.id }) { e ->
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).semantics(mergeDescendants = true) {}) {
                Text(e.asked, color = Paper, fontSize = 17.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (e.answer.isNotBlank()) Text(e.answer, color = Soft, fontSize = 15.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                Text(android.text.format.DateUtils.getRelativeTimeSpanString(e.at).toString(), color = Faint, fontSize = 13.sp)
            }
        }
    }

    @Composable
    private fun Remembered(app: App, facts: List<Fact>) = Glass {
        var editing by remember { mutableStateOf<Fact?>(null) }
        Heading("What Bodi remembers")
        Text("Only what you tell it, kept on this phone. When you ask for something that needs thinking, it goes along to your AI service.", Modifier.padding(bottom = 6.dp), color = Soft, fontSize = 15.sp, lineHeight = 21.sp)
        if (facts.isEmpty()) Text("Try: “Remember my mum is Abena.” Then: “Message my mum.”", Modifier.padding(vertical = 6.dp), color = Paper, fontSize = 17.sp, lineHeight = 25.sp)
        facts.forEach { f ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(f.text, Modifier.weight(1f).padding(vertical = 8.dp), color = Paper, fontSize = 17.sp)
                TextButton({ editing = f }, Modifier.semantics { contentDescription = "Change ${f.text}" }) { Text("Change", color = Soft) }
            }
        }
        TextButton({ editing = Fact(0, 0, "") }) { Text("Add something", color = Accent, fontSize = 16.sp) }
        editing?.let { FactEditor(app, it) { editing = null } }
    }

    @Composable
    private fun FactEditor(app: App, fact: Fact, done: () -> Unit) {
        var text by remember { mutableStateOf(fact.text) }
        val secret = Memory.isSecret(text)
        fun without(l: Life) = l.facts.filterNot { it.id == fact.id }
        AlertDialog(
            onDismissRequest = done, title = { Text(if (fact.id == 0L) "Remember something" else "Change this") },
            confirmButton = {
                TextButton({
                    val now = System.currentTimeMillis()
                    val changed = Fact(if (fact.id == 0L) app.store.newId(now) else fact.id, now, text.trim().take(300))
                    app.store.update { it.copy(facts = Memory.add(without(it), changed)) }; done()
                }, enabled = text.isNotBlank() && !secret) { Text("Save") }
            },
            dismissButton = { if (fact.id == 0L) TextButton(done) { Text("Cancel") } else TextButton({ app.store.update { it.copy(facts = without(it)) }; done() }) { Text("Forget it") } },
            text = {
                Column {
                    OutlinedTextField(text, { text = it }, label = { Text("In your own words") }, placeholder = { Text("My mum is Abena") })
                    if (secret) Text("Bodi doesn't keep passwords, codes or card numbers.", Modifier.padding(top = 8.dp).semantics { liveRegion = LiveRegionMode.Polite }, color = Color(0xFFFFB4A9))
                }
            },
        )
    }

    /** Bodi was asked for something it isn't allowed to do yet. */
    override fun onNewIntent(i: Intent) { super.onNewIntent(i); askWhatFor(i) }
    private fun askWhatFor(i: Intent) { i.getStringArrayExtra(ASK)?.filterNot(::has)?.let { if (it.isNotEmpty()) ask.launch(it.toTypedArray()) } }

    @Composable
    private fun HeyBodi(app: App) = Glass {
        val s = app.settings; val service = BodiService.running
        var hey by remember(refresh) { mutableStateOf(s.heyBodi) }
        var dark by remember(refresh) { mutableStateOf(s.heyWhenScreenOff) }
        // Learning a voice ends while this page is open, with no other sign of it.
        LaunchedEffect(refresh) { while (true) { delay(1000); if (hey != s.heyBodi) refresh++ } }
        Heading("“Hey Bodi”")
        Text("Bodi answers when you call it, and only to your voice. Your voice is turned into numbers that stay on this phone. No sound is kept.", Modifier.padding(bottom = 6.dp), color = Soft, fontSize = 15.sp, lineHeight = 21.sp)
        Toggle("Answer to “Hey Bodi”", if (service == null) "Turn Bodi on first" else if (!service.knowsVoice) "Learns your voice first. Say it five times" else "", hey, service != null) { on -> service?.heyBodi(on); if (service?.knowsVoice == true) hey = on }
        Toggle("Also with the screen off", "Uses more battery", dark, service != null) { on -> dark = on; s.heyWhenScreenOff = on; service?.heySettingsChanged() }
        if (service?.knowsVoice == true) {
            Choice("Learn my voice again", "Asks for your fingerprint, face or PIN first", { service.learnVoice() })
            Choice("Forget my voice", "Also turns “Hey Bodi” off", { service.askToForgetVoice() })
        }
    }

    @Composable
    private fun HandsFree(app: App) = Glass {
        val s = app.settings; val service = BodiService.running
        var free by remember(refresh) { mutableStateOf(s.handsFree) }
        var aloud by remember(refresh) { mutableStateOf(s.readsAloud) }
        val knows = service?.knowsVoice == true && s.heyBodi
        Heading("Phone in your bag")
        Text("Put your earbuds in and say “Hey Bodi”. Ask for your messages, answer them, call, or check your calendar with the screen off.", Modifier.padding(bottom = 6.dp), color = Soft, fontSize = 15.sp, lineHeight = 21.sp)
        Toggle("Work while locked", if (!knows) "Turn on “Hey Bodi” first" else "Your voice is then enough to read your messages and calendar out, and to send and call. A good recording of you could fool it. Uses more battery on the phone and the earbuds", free, knows || free) { on ->
            free = on; s.handsFree = on
            if (on) { s.heyWhenScreenOff = true; ask.launch(arrayOf(Manifest.permission.CALL_PHONE, Manifest.permission.ANSWER_PHONE_CALLS, Manifest.permission.SEND_SMS, *EARBUDS)) }
            service?.heySettingsChanged()
        }
        Toggle("Read new messages into my ears", "Only into earbuds or headphones, as they come. Never from banking or private apps, and never codes", aloud, service != null) { on ->
            aloud = on; s.readsAloud = on
            if (on) { if (EARBUDS.isNotEmpty()) ask.launch(EARBUDS); if (service?.seesNotes != true) startActivity(Intent(AndroidSettings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        }
        Choice("Keep Bodi awake", "Some phones put apps to sleep. Find Bodi in the list and choose not to save battery on it", { runCatching { startActivity(Intent(AndroidSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } })
        Text("Opening and using other apps still needs the phone unlocked. Android's Extend Unlock can keep it unlocked while your earbuds are near. Look for it in your phone's security settings.", Modifier.padding(top = 6.dp), color = Faint, fontSize = 14.sp, lineHeight = 20.sp)
    }

    @Composable
    private fun Connected(app: App) = Glass {
        var all by remember(refresh) { mutableStateOf(app.connections.all) }
        var adding by remember { mutableStateOf<Known?>(null) }
        Heading("Connections")
        Text("Services Bodi can use for you without opening their apps. It asks before it changes anything. What it looks up goes to your AI service.", Modifier.padding(bottom = 6.dp), color = Soft, fontSize = 15.sp, lineHeight = 21.sp)
        all.forEach { c -> Line(c.name, "${c.tools.size} things it can do") { app.connections.remove(c.name); all = app.connections.all } }
        if (Joining.status.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically) {
            Text(Joining.status, Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }, color = Accent, fontSize = 16.sp)
            if (Joining.busy) TextButton(Joining::forget) { Text("Cancel", color = Soft) }
        }
        Connections.KNOWN.filter { k -> all.none { it.url == k.url } }.forEach { k -> Choice(k.name, k.about, { Joining.connect(app, k.name, k.url, null) { all = app.connections.all } }, enabled = !Joining.busy) }
        Choice("Another service", "Anything that speaks MCP, by its address", { adding = Known("", "", "") }, enabled = !Joining.busy)
        if (adding != null) {
            var name by remember { mutableStateOf("") }; var address by remember { mutableStateOf("") }; var key by remember { mutableStateOf("") }
            AlertDialog(
                onDismissRequest = { adding = null }, title = { Text("Connect a service") },
                confirmButton = { TextButton({ adding = null; Joining.connect(app, name, address, key) { all = app.connections.all } }, enabled = address.isNotBlank()) { Text("Connect") } },
                dismissButton = { TextButton({ adding = null }) { Text("Cancel") } },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Only add a service you trust. It sees what Bodi asks it.", color = Soft)
                        OutlinedTextField(name, { name = it }, label = { Text("What you call it") }, singleLine = true)
                        OutlinedTextField(address, { address = it }, label = { Text("Address (https://…/mcp)") }, singleLine = true)
                        OutlinedTextField(key, { key = it }, label = { Text("Key, if it gave you one") }, singleLine = true, visualTransformation = PasswordVisualTransformation())
                    }
                },
            )
        }
    }

    private fun LazyListScope.settings(app: App, life: Life, brain: () -> Unit, voices: () -> Unit, check: () -> Unit) {
        item { HeyBodi(app) }
        item {
            Glass {
                Choice("Bodi's brain", if (app.settings.ready) "${app.settings.provider.title}, key saved on this phone" else "Not connected yet", brain)
                if (app.settings.ready && app.settings.provider == Provider.GEMINI) {
                    var together by remember(refresh) { mutableStateOf(!app.settings.takeTurns) }
                    Toggle("Talk and listen at once", "While you talk, your voice goes straight to Google with your key. On Google's free plan, it may use it to improve its products", together, true) { yes -> together = yes; app.settings.takeTurns = !yes; refresh++ }
                }
                Choice("Check Bodi", "Tries every part on this phone and says what works", check)
                Choice("Bodi's voice", if (BodiService.running != null) "Pick the one you like" else "Turn Bodi on first", voices, enabled = BodiService.running != null)
                Choice("Phone calls", if (has(Manifest.permission.CALL_PHONE)) "Say “call Mum”, “answer” or “hang up”" else "Let Bodi call, answer and hang up for you", { ask.launch(CALL_PERMISSIONS) }, enabled = !has(Manifest.permission.CALL_PHONE))
                Choice("Accessibility", "Turn Bodi on or off", { startActivity(Intent(AndroidSettings.ACTION_ACCESSIBILITY_SETTINGS)) })
            }
        }
        item { HandsFree(app) }
        item {
            Glass {
                Heading("Skills")
                val dates = Talents.CALENDAR.all(::has); val media = Talents.MEDIA.all(::has)
                Todo("Calendar", "“What's on tomorrow?”", dates) { ask.launch(Talents.CALENDAR) }
                Todo("Videos and photos", "“Trim my last video to ten seconds and make it tall”", media) { ask.launch(Talents.MEDIA) }
                Todo("Messages and music", "“Any unread on WhatsApp?”", BodiService.running?.seesNotes == true) { startActivity(Intent(AndroidSettings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
                Text("Teach it your own: “When I say heading home, text Ada I'm on my way and start the map.” Or say “play my show”.", Modifier.padding(top = 8.dp), color = Soft, fontSize = 15.sp, lineHeight = 21.sp)
            }
        }
        item { Connected(app) }
        item {
            Glass {
                Heading("Without looking")
                var on by remember(refresh) { mutableStateOf(app.settings.voiceOnly) }
                Toggle("Voice only", "Bodi says everything that happens, so you never need to see the screen", on, true) { yes -> on = yes; BodiService.running?.let { it.voiceOnly = yes } ?: run { app.settings.voiceOnly = yes }; refresh++ }
                var asks by remember { mutableStateOf(app.settings.asksFirst) }
                Toggle("Ask me first", "Bodi checks with you before it sends, calls, buys or deletes. When this is off, asking for it is enough", asks, true) { yes -> asks = yes; app.settings.asksFirst = yes }
                var sees by remember { mutableStateOf(!app.settings.neverWatch) }
                Toggle("Watch games and videos", "While you talk, pictures of what changes in games, videos, the camera and apps like Snapchat go to your AI service. Never from banking or private apps", sees, true) { yes -> sees = yes; app.settings.neverWatch = !yes }
            }
        }
        val paces = Speed.summary(life.timings)
        if (paces.isNotEmpty()) item {
            Glass {
                Heading("Speed on this phone")
                paces.forEach { p -> Column(Modifier.padding(vertical = 6.dp)) { Text(p.how.title, color = Paper, fontSize = 17.sp); Text("Starts in ${Speed.say(p.firstMoveMs)}, done in ${Speed.say(p.totalMs)}. Usual of ${p.times}.", color = Soft, fontSize = 15.sp) } }
            }
        }
        item { Text("Bodi ${packageManager.getPackageInfo(packageName, 0).versionName}. There is no Bodi server: what it knows stays on this phone, apart from what you ask your AI service.", Modifier.padding(horizontal = 20.dp), color = Faint, fontSize = 14.sp, lineHeight = 20.sp) }
    }

    @Composable
    private fun Tabs(now: Page, modifier: Modifier, go: (Page) -> Unit) = Row(
        modifier.clip(CircleShape).background(Color(0xF2242A1B)).border(1.dp, Color(0x33FFFFFF), CircleShape).padding(5.dp).selectableGroup(),
    ) {
        Page.entries.forEach { p ->
            Text(
                p.title,
                Modifier.clip(CircleShape).background(if (p == now) Accent else Color.Transparent).selectable(p == now, role = Role.Tab) { go(p) }.heightIn(min = 48.dp).padding(horizontal = 13.dp).wrapContentHeight(),
                color = if (p == now) Ink else Soft, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
            )
        }
    }

    @Composable
    private fun Hero(ready: Boolean, live: Boolean) = Column(Modifier.fillMaxWidth().padding(6.dp, 0.dp, 6.dp, 18.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Bodi", Modifier.weight(1f).semantics { heading() }, color = Accent, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            Canvas(Modifier.size(64.dp)) {
                drawCircle(Brush.radialGradient(listOf(Accent.copy(alpha = .35f), Color.Transparent)), size.minDimension / 2)
                drawCircle(Brush.radialGradient(0f to Color.White, .16f to Color(0xFFF2FFBE), .5f to Accent, .84f to Color(0xFF6F8F12), 1f to Color(0xFF2A3608), center = Offset(size.width * .42f, size.height * .4f), radius = size.width * .4f), size.minDimension * .32f)
            }
        }
        Text(if (ready) "Say it.\nIt’s done." else "Your phone,\nby voice.", Modifier.padding(top = 44.dp), color = Paper, fontFamily = Loud, fontWeight = FontWeight.Bold, fontSize = 68.sp, lineHeight = 64.sp, letterSpacing = (-3).sp)
        Text(when { !ready -> "A few things to turn on first."; live -> "Bodi listens while it works. Talk over it whenever you like."; else -> "Tap the orb, in any app, and talk." }, Modifier.padding(top = 16.dp, bottom = 22.dp), color = Soft, fontSize = 18.sp, lineHeight = 26.sp)
        if (ready) Text("Talk to Bodi", Modifier.clip(CircleShape).background(Accent).clickable(role = Role.Button) { BodiService.running?.orbTapped() }.padding(28.dp, 17.dp), color = Ink, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
    }

    /** Lines like those on a map of hills, still, and drawn once. */
    @Composable
    private fun Contours(m: Modifier) = Canvas(m) {
        val peak = Offset(size.width * .86f, size.height * .2f)
        for (ring in 1..15) {
            val path = Path()
            for (step in 0..120) {
                val turn = step / 120.0 * 2 * PI
                val far = size.width * .085f * ring * (1 + .16f * sin(turn * 3 + ring * .22).toFloat() + .09f * sin(turn * 5 - ring * .31).toFloat())
                val x = peak.x + far * cos(turn).toFloat(); val y = peak.y + far * sin(turn).toFloat() * 1.25f
                if (step == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            path.close()
            drawPath(path, Accent.copy(alpha = .17f - ring * .009f), style = Stroke(1.dp.toPx()))
        }
    }

    @Composable
    private fun SavedCard(s: Saved, remove: () -> Unit) = Glass {
        val v = s.verdict
        val tone = when (v?.ruling) { Ruling.LEGIT -> Color(0xFF7BE0A5); Ruling.SCAM -> Color(0xFFFF8A80); null -> Soft; else -> Color(0xFFFFD479) }
        Text(v?.ruling?.spoken ?: s.problem.ifBlank { "Looking into it" }, color = tone, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
        Text(s.title, Modifier.padding(top = 4.dp), color = Paper, fontSize = 18.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
        if (v != null) {
            Text(v.summary, Modifier.padding(top = 8.dp), color = Soft, fontSize = 16.sp, lineHeight = 23.sp)
            if (v.catch.isNotBlank()) Text("The catch: ${v.catch}", Modifier.padding(top = 6.dp), color = Soft, fontSize = 16.sp, lineHeight = 23.sp)
            v.sources.take(4).forEach { src -> TextButton({ open(src.url) }) { Text(src.title.ifBlank { src.url }, color = Accent, maxLines = 1, overflow = TextOverflow.Ellipsis) } }
        }
        Row {
            if (s.moment.link.isNotBlank()) TextButton({ open(s.moment.link) }) { Text("Open", color = Accent) }
            TextButton(remove) { Text("Remove", color = Soft) }
        }
    }

    private fun open(url: String) { if (url.startsWith("https://") || url.startsWith("http://")) runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } }

    /** Shown before Android's own screen, so the choice is an informed one. */
    @Composable
    private fun Explain(done: (Boolean) -> Unit) = AlertDialog(
        onDismissRequest = { done(false) }, confirmButton = { TextButton({ done(true) }) { Text("I agree, continue") } }, dismissButton = { TextButton({ done(false) }) { Text("Not now") } },
        title = { Text("Let Bodi see and use your screen?") },
        text = {
            Text(
                "Bodi uses Android's accessibility service to read what's on screen and press things for you.\n\nWhen you ask for something that needs thinking, the words on your screen, and sometimes a picture of it, go to the AI service you choose. " +
                    "Passwords are never read, and banking apps are never sent. Bodi always asks before sending, paying or deleting.\n\nOn the next screen choose Bodi and turn it on. If it's greyed out: open Android Settings, Apps, Bodi, press the three dots, choose “Allow restricted settings”, then come back.",
                Modifier.verticalScroll(rememberScrollState()),
            )
        },
    )

    @Composable
    private fun CheckPage(done: () -> Unit) {
        var now by remember { mutableStateOf("Starting") }
        val found = remember { mutableStateListOf<Checkup.Found>() }
        LaunchedEffect(Unit) { Checkup(this@MainActivity).run({ now = it }) { found += it }; now = "" }
        val shape = RoundedCornerShape(26.dp)
        AlertDialog(
            onDismissRequest = done, title = { Text("Checking Bodi") }, shape = shape, confirmButton = { TextButton(done) { Text("Done") } },
            dismissButton = { if (now.isEmpty()) TextButton(::shareDiary) { Text("Share a report", color = Soft) } },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (now.isNotEmpty()) Text(now, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = Accent, fontSize = 19.sp)
                    found.forEach { f ->
                        Column(Modifier.semantics(mergeDescendants = true) {}) {
                            Text(f.part + if (f.works) ": works" else ": not working", color = if (f.works) Paper else Color(0xFFFFB4A9), fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                            Text(f.detail, color = Soft, fontSize = 15.sp, lineHeight = 21.sp)
                        }
                    }
                    if (now.isEmpty()) Text("A report lists what Bodi did since it started, without what was said or written. It can name apps and people, so look through it before you send it.", color = Faint, fontSize = 14.sp, lineHeight = 20.sp)
                }
            },
        )
    }

    private fun shareDiary() {
        val about = "Bodi ${packageManager.getPackageInfo(packageName, 0).versionName}, Android ${Build.VERSION.RELEASE}, ${Build.MANUFACTURER} ${Build.MODEL}"
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, (listOf(about) + Diary.read()).joinToString("\n")), "Share a report"))
    }

    @Composable
    private fun LiveVoicePicker(app: App, done: () -> Unit) {
        var now by remember { mutableStateOf(app.settings.liveVoice) }
        AlertDialog(
            onDismissRequest = done, title = { Text("Bodi's voice") }, confirmButton = { TextButton(done) { Text("Done") } },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text("You'll hear it the next time you talk to Bodi.", Modifier.padding(bottom = 8.dp), color = Soft)
                    Settings.LIVE_VOICES.forEach { v ->
                        TextButton({ now = v; app.settings.liveVoice = v }, Modifier.fillMaxWidth().semantics { selected = v == now }) {
                            Text(if (v == now) "$v  ✓" else v, Modifier.fillMaxWidth(), color = if (v == now) Paper else Soft, fontSize = 17.sp)
                        }
                    }
                }
            },
        )
    }

    @Composable
    private fun VoicePicker(done: () -> Unit) {
        val bodi = BodiService.running
        val choices = remember { bodi?.voices().orEmpty() }
        var now by remember { mutableStateOf(bodi?.currentVoice.orEmpty()) }
        AlertDialog(
            onDismissRequest = done, title = { Text("Bodi's voice") }, confirmButton = { TextButton(done) { Text("Done") } },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text("Tap one to hear it. They all work without internet.", Modifier.padding(bottom = 8.dp), color = Soft)
                    choices.forEach { v ->
                        TextButton({ if (bodi?.useVoice(v.id) == true) { now = v.id; bodi.sample() } }, Modifier.fillMaxWidth().semantics { selected = v.id == now }) {
                            Text(if (v.id == now) "${v.title}  ✓" else v.title, Modifier.fillMaxWidth(), color = if (v.id == now) Paper else Soft, fontSize = 17.sp)
                        }
                    }
                    if (choices.size < 2) Text("This phone has only one voice.", color = Soft)
                    TextButton({ runCatching { startActivity(Intent("com.android.settings.TTS_SETTINGS")) } }) { Text("Get more voices", color = Accent) }
                }
            },
        )
    }

    @Composable
    private fun Brain(app: App, done: () -> Unit) {
        val s = app.settings
        var provider by remember { mutableStateOf(s.provider) }
        var key by remember { mutableStateOf("") }
        var url by remember { mutableStateOf(s.baseUrl) }
        var fast by remember { mutableStateOf(s.fastModel) }
        var deep by remember { mutableStateOf(s.deepModel) }
        var models by remember { mutableStateOf(s.fastModel.isNotEmpty() || s.deepModel.isNotEmpty()) }
        var missing by remember { mutableStateOf(false) }
        var checking by remember { mutableStateOf(false) }
        var problem by remember { mutableStateOf("") }
        val scope = rememberCoroutineScope()
        // A key typed for one service must never be sent to another.
        val same = provider == s.provider && (provider != Provider.OTHER || url.trim() == s.baseUrl)

        fun save() {
            if (!same) s.apiKey = ""
            s.provider = provider; s.baseUrl = if (provider == Provider.OTHER) url else ""; s.fastModel = fast; s.deepModel = deep
            if (key.isNotBlank()) s.apiKey = key
            s.changed(); done()
        }

        fun checkAndSave() {
            // After a failed check the button says "Save anyway", for a phone that is offline or a busy service.
            if (problem.isNotEmpty()) return save()
            val llm = provider.connect(key.ifBlank { if (same) s.apiKey else "" }, url, fast, deep)
            if (llm == null) { missing = true; return }
            checking = true
            scope.launch { problem = Provider.check(llm).orEmpty(); checking = false; if (problem.isEmpty()) save() }
        }

        fun changed() { problem = ""; missing = false }
        AlertDialog(
            onDismissRequest = done, title = { Text("Bodi's brain") },
            confirmButton = { TextButton(::checkAndSave, enabled = !checking) { Text(if (checking) "Checking…" else if (problem.isNotEmpty()) "Save anyway" else "Save") } },
            dismissButton = { TextButton(done) { Text("Cancel") } },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Provider.entries.chunked(3).forEach { row ->
                        Row {
                            row.forEach { p ->
                                TextButton({ if (p != provider) { provider = p; key = ""; fast = ""; deep = ""; changed() } }, Modifier.semantics { selected = p == provider }, enabled = !checking) {
                                    Text(p.title, color = if (p == provider) Paper else Soft, fontWeight = if (p == provider) FontWeight.Bold else FontWeight.Normal)
                                }
                            }
                        }
                    }
                    Text(provider.note, color = Soft)
                    if (provider.keyPage.isNotEmpty()) TextButton({ runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(provider.keyPage))) } }) { Text("Get a ${provider.title} key", color = Accent) }
                    if (provider == Provider.OTHER) OutlinedTextField(url, { url = it; changed() }, label = { Text("Address (https://…/v1)") }, singleLine = true, enabled = !checking)
                    OutlinedTextField(key, { key = it; changed() }, label = { Text(if (same && s.ready) "Key (saved)" else "Paste your key") }, singleLine = true, enabled = !checking, visualTransformation = PasswordVisualTransformation())
                    if (models || provider == Provider.OTHER) {
                        OutlinedTextField(fast, { fast = it; changed() }, label = { Text("Fast model") }, supportingText = { Text(provider.fast.ifEmpty { "Needed" }) }, singleLine = true, enabled = !checking)
                        OutlinedTextField(deep, { deep = it; changed() }, label = { Text("Research model") }, supportingText = { Text(provider.deep.ifEmpty { "Same as the fast model if left empty" }) }, singleLine = true, enabled = !checking)
                    } else TextButton({ models = true }) { Text("Choose other models", color = Soft) }
                    val wrong = problem.ifEmpty { if (!missing) "" else if (provider == Provider.OTHER) "Add the address and a fast model first." else "Paste your key first." }
                    if (wrong.isNotEmpty()) Text(wrong, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = Color(0xFFFFB4A9))
                }
            },
        )
    }

    companion object {
        private const val ASK = "ask"
        private val EARBUDS = if (Build.VERSION.SDK_INT >= 31) arrayOf(Manifest.permission.BLUETOOTH_CONNECT) else emptyArray()
        private val CALL_PERMISSIONS = arrayOf(Manifest.permission.CALL_PHONE, Manifest.permission.ANSWER_PHONE_CALLS)
        fun askForContacts(c: Context) = askFor(c, arrayOf(Manifest.permission.READ_CONTACTS))
        fun askFor(c: Context, what: Array<String>) = c.startActivity(Intent(c, MainActivity::class.java).putExtra(ASK, what).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val TRY = listOf("“Text Mum I’m on my way.”", "“Open Ada’s chat and read it to me.”", "“Any unread on WhatsApp?”", "“Play my show.”", "“Is this true?”", "“Save this video.”", "“Is this a scam?”", "“Check on Mum every week.”", "“Show me how to send a photo.”")
    }
}

@Composable
private fun Glass(content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(28.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(Brush.verticalGradient(listOf(Color(0x24FFFFFF), Color(0x0FFFFFFF))))
            .border(1.dp, Brush.linearGradient(listOf(Color(0x59FFFFFF), Color(0x14FFFFFF))), shape).padding(20.dp),
        content = content,
    )
}

@Composable
private fun Heading(t: String, m: Modifier = Modifier) = Text(t, m.padding(bottom = 6.dp).semantics { heading() }, color = Paper, fontFamily = Loud, fontSize = 26.sp, lineHeight = 30.sp, letterSpacing = (-.7).sp, fontWeight = FontWeight.Bold)

@Composable
private fun Line(a: String, b: String, remove: () -> Unit) = Row(Modifier.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
    Column(Modifier.weight(1f)) { Text(a, color = Paper, fontSize = 17.sp); Text(b, color = Soft, fontSize = 15.sp) }
    TextButton(remove, Modifier.semantics { contentDescription = "Remove $a" }) { Text("Remove", color = Soft) }
}

@Composable
private fun Todo(title: String, detail: String, done: Boolean, act: () -> Unit) = Row(
    Modifier.fillMaxWidth().heightIn(min = 60.dp).clickable(enabled = !done, role = Role.Button, onClickLabel = "turn on", onClick = act), verticalAlignment = Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f)) { Text(title, color = Paper, fontSize = 17.sp); Text(detail, color = Soft, fontSize = 15.sp) }
    Text(if (done) "On" else "Turn on", if (done) Modifier else Modifier.clip(CircleShape).background(Accent).padding(16.dp, 8.dp), color = if (done) Accent else Ink, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
}

@Composable
private fun Choice(title: String, detail: String, act: () -> Unit, enabled: Boolean = true) = Column(
    Modifier.fillMaxWidth().heightIn(min = 60.dp).clickable(enabled = enabled, role = Role.Button, onClick = act).padding(vertical = 8.dp),
) { Text(title, color = if (enabled) Paper else Faint, fontSize = 17.sp); Text(detail, color = Soft, fontSize = 15.sp) }

@Composable
private fun Toggle(title: String, detail: String, on: Boolean, enabled: Boolean, change: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().heightIn(min = 60.dp).toggleable(on, enabled = enabled, role = Role.Switch, onValueChange = change).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f).padding(end = 12.dp)) { Text(title, color = if (enabled) Paper else Faint, fontSize = 17.sp); if (detail.isNotEmpty()) Text(detail, color = Soft, fontSize = 15.sp) }
    Switch(on, null, enabled = enabled)
}


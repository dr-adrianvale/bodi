package app.bodi

import android.Manifest
import android.app.AlarmManager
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import app.bodi.core.claims.Ruling
import app.bodi.core.life.Life
import app.bodi.core.life.Saved
import app.bodi.core.life.Speed
import app.bodi.core.llm.Provider
import kotlinx.coroutines.launch

private val Ink = Color(0xFF0A0B10)
private val Soft = Color(0xB3FFFFFF)
private val Accent = Color(0xFF9DB2FF)

class MainActivity : ComponentActivity() {
    private var refresh by mutableIntStateOf(0)
    private val ask = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refresh++ }

    override fun onCreate(b: Bundle?) {
        val clear = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(clear, clear)
        super.onCreate(b)
        setContent { MaterialTheme(darkColorScheme(primary = Accent, background = Ink, surface = Color(0xFF14161F))) { Home() } }
    }

    override fun onResume() {
        super.onResume(); refresh++
        BodiService.running?.makeRoom()
        // Exact timing may just have been allowed, or taken away, which cancels alarms.
        App.of(this).store.life.reminders.forEach { Alarms.set(this, it) }
    }

    private fun has(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    @Composable
    private fun Home() {
        val app = App.of(this)
        var life by remember { mutableStateOf(app.store.life) }
        DisposableEffect(Unit) { val off = app.store.onChange { l: Life -> runOnUiThread { life = l } }; onDispose(off) }
        var explain by remember { mutableStateOf(false) }
        var brain by remember { mutableStateOf(false) }
        var voices by remember { mutableStateOf(false) }
        refresh // Read so returning from Android's settings redraws the checklist.

        val on = BodiService.running != null
        val mic = has(Manifest.permission.RECORD_AUDIO)
        val people = has(Manifest.permission.READ_CONTACTS)
        val notes = Build.VERSION.SDK_INT < 33 || has(Manifest.permission.POST_NOTIFICATIONS)

        val onTime = Build.VERSION.SDK_INT < 31 || getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

        Box(Modifier.fillMaxSize().background(Brush.radialGradient(listOf(Color(0xFF252B57), Ink), Offset(300f, 100f), 1500f))) {
            val inset = WindowInsets.safeDrawing.asPaddingValues()
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp, inset.calculateTopPadding() + 28.dp, 20.dp, inset.calculateBottomPadding() + 32.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                item { Hero(on && mic) }
                if (!(on && mic && people && notes && onTime && app.settings.ready)) item {
                    Glass {
                        Heading("Set up")
                        Todo("Hear you", "Microphone", mic) { ask.launch(arrayOf(Manifest.permission.RECORD_AUDIO)) }
                        Todo("See and use the screen", "Accessibility service", on) { explain = true }
                        Todo("Think", "Connect Claude or another AI", app.settings.ready) { brain = true }
                        Todo("Find people to message", "Contacts", people) { ask.launch(arrayOf(Manifest.permission.READ_CONTACTS)) }
                        Todo("Remind you", "Notifications", notes) { if (Build.VERSION.SDK_INT >= 33) ask.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS)) }
                        Todo("Remind you on time", "Alarms and reminders", onTime) { if (Build.VERSION.SDK_INT >= 31) startActivity(Intent(AndroidSettings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName"))) }
                    }
                }
                item { Glass { Heading("Just say"); TRY.forEach { Text(it, Modifier.padding(vertical = 5.dp), color = Soft, fontSize = 17.sp) } } }
                if (life.saved.isNotEmpty()) item { Heading("Saved", Modifier.padding(top = 12.dp)) }
                items(life.saved, key = { it.id }) { s -> SavedCard(s) { app.store.update { l -> l.copy(saved = l.saved.filterNot { it.id == s.id }, reminders = l.reminders.filterNot { it.savedId == s.id }) } } }
                if (life.reminders.isNotEmpty()) item { Glass { Heading("Coming up"); life.reminders.sortedBy { it.at }.take(20).forEach { r ->
                    val time = android.text.format.DateUtils.getRelativeDateTimeString(this@MainActivity, r.at, 60_000, 172_800_000, 0).toString()
                    Line(r.about, when (r.everyDays) { 0 -> time; 1 -> "Every day. Next: $time"; 7 -> "Every week. Next: $time"; else -> "Every ${r.everyDays} days. Next: $time" }) { app.store.update { l -> l.copy(reminders = l.reminders.filterNot { it.id == r.id }) } }
                } } }
                if (life.friends.isNotEmpty()) item { Glass { Heading("Keeping in touch"); life.friends.forEach { f -> Line(f.name, if (f.everyDays == 1) "every day" else "every ${f.everyDays} days") { app.store.update { l -> l.copy(friends = l.friends - f) } } } } }
                val paces = Speed.summary(life.timings)
                if (paces.isNotEmpty()) item {
                    Glass {
                        Heading("Speed on this phone")
                        paces.forEach { p -> Column(Modifier.padding(vertical = 6.dp)) { Text(p.how.title, color = Color.White, fontSize = 17.sp); Text("Starts in ${Speed.say(p.firstMoveMs)}, done in ${Speed.say(p.totalMs)}. Usual of ${p.times}.", color = Soft, fontSize = 15.sp) } }
                    }
                }
                item {
                    Row {
                        TextButton({ brain = true }) { Text("AI settings", color = Accent, fontSize = 16.sp) }
                        if (on) TextButton({ voices = true }) { Text("Bodi's voice", color = Accent, fontSize = 16.sp) }
                    }
                }
            }
        }
        if (explain) Explain { yes -> explain = false; if (yes) startActivity(Intent(AndroidSettings.ACTION_ACCESSIBILITY_SETTINGS)) }
        if (voices) VoicePicker { voices = false }
        if (brain) Brain(app) { brain = false; refresh++ }
    }

    @Composable
    private fun Hero(ready: Boolean) = Column(Modifier.fillMaxWidth().padding(bottom = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Canvas(Modifier.size(112.dp)) {
            drawCircle(Brush.radialGradient(listOf(Color(0x556C7BFF), Color.Transparent)), size.minDimension / 2)
            drawCircle(Brush.radialGradient(0f to Color.White, .18f to Color(0xFFBFE9FF), .62f to Color(0xFF6C7BFF), 1f to Color(0xFFB06CFF), center = Offset(size.width * .4f, size.height * .38f), radius = size.width * .45f), size.minDimension * .34f)
        }
        Spacer(Modifier.height(8.dp))
        Text("Bodi", Modifier.semantics { heading() }, fontSize = 38.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-1).sp, color = Color.White)
        Text(if (ready) "Ready. Tap the orb to talk." else "Your companion, on every screen.", color = Soft, fontSize = 17.sp)
    }

    @Composable
    private fun SavedCard(s: Saved, remove: () -> Unit) = Glass {
        val v = s.verdict
        val tone = when (v?.ruling) { Ruling.LEGIT -> Color(0xFF7BE0A5); Ruling.SCAM -> Color(0xFFFF8A80); null -> Soft; else -> Color(0xFFFFD479) }
        Text(v?.ruling?.spoken ?: s.problem.ifBlank { "Looking into it" }, color = tone, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
        Text(s.title, Modifier.padding(top = 4.dp), color = Color.White, fontSize = 18.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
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
                            Text(if (v.id == now) "${v.title}  ✓" else v.title, Modifier.fillMaxWidth(), color = if (v.id == now) Color.White else Soft, fontSize = 17.sp)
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
                                    Text(p.title, color = if (p == provider) Color.White else Soft, fontWeight = if (p == provider) FontWeight.Bold else FontWeight.Normal)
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

    private companion object {
        val TRY = listOf("“Is this true?”", "“Save this video.”", "“Is this a scam?”", "“Message Ada saying I'm on my way.”", "“Check on Mum every week.”", "“Read the screen.”", "“Show me how to send a photo.”")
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
private fun Heading(t: String, m: Modifier = Modifier) = Text(t, m.padding(bottom = 6.dp).semantics { heading() }, color = Color.White, fontSize = 21.sp, fontWeight = FontWeight.SemiBold)

@Composable
private fun Line(a: String, b: String, remove: () -> Unit) = Row(Modifier.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
    Column(Modifier.weight(1f)) { Text(a, color = Color.White, fontSize = 17.sp); Text(b, color = Soft, fontSize = 15.sp) }
    TextButton(remove, Modifier.semantics { contentDescription = "Remove $a" }) { Text("Remove", color = Soft) }
}

@Composable
private fun Todo(title: String, detail: String, done: Boolean, act: () -> Unit) = Row(
    Modifier.fillMaxWidth().heightIn(min = 60.dp).clickable(enabled = !done, role = Role.Button, onClickLabel = "turn on", onClick = act), verticalAlignment = Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f)) { Text(title, color = Color.White, fontSize = 17.sp); Text(detail, color = Soft, fontSize = 15.sp) }
    Text(if (done) "On" else "Turn on", if (done) Modifier else Modifier.clip(CircleShape).background(Color.White).padding(14.dp, 7.dp), color = if (done) Color(0xFF7BE0A5) else Ink, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
}

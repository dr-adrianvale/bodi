package app.bodi

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.Base64
import androidx.annotation.OptIn
import androidx.core.content.res.ResourcesCompat
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.audio.SpeedProvider
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.Brightness
import androidx.media3.effect.HslAdjustment
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.effect.RgbAdjustment
import androidx.media3.effect.RgbFilter
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import app.bodi.core.action.Picture
import app.bodi.core.skill.Made
import app.bodi.core.skill.Studio
import app.bodi.core.skill.Watched
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Makes new pictures and videos out of the user's own, on the phone. Nothing that was there is changed. */
@OptIn(UnstableApi::class)
class Workshop(private val context: Context) {
    private class NotThere(val words: String) : Exception(words)
    private class Clip(val uri: Uri, val wide: Int, val high: Int, val seconds: Double, val sound: Boolean)

    /** Call from the main thread. */
    suspend fun make(what: Studio): Made = try {
        val found = withContext(Dispatchers.IO) { newest(what) }
        when (what.of) {
            Studio.Kind.VIDEO -> { val clips = withContext(Dispatchers.IO) { found.map(::clip) }; if (what.make == Studio.Make.LOOK) withContext(Dispatchers.IO) { frames(clips.last()) } else video(clips, what) }
            Studio.Kind.PHOTO -> withContext(Dispatchers.Default) { photo(found, what) }
        }
    } catch (e: NotThere) { Made(e.words) }

    // ---- Finding and keeping -------------------------------------------------------------------

    /** The newest ones first in the gallery, given oldest first, which is the order to join them in. */
    private fun newest(what: Studio): List<Uri> {
        val video = what.of == Studio.Kind.VIDEO
        val all = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val order = Bundle().apply {
            putStringArray(ContentResolver.QUERY_ARG_SORT_COLUMNS, arrayOf(MediaStore.MediaColumns.DATE_ADDED, MediaStore.MediaColumns._ID))
            putInt(ContentResolver.QUERY_ARG_SORT_DIRECTION, ContentResolver.QUERY_SORT_DIRECTION_DESCENDING)
        }
        val found = context.contentResolver.query(all, arrayOf(MediaStore.MediaColumns._ID), order, null)?.use { c ->
            buildList { if (c.moveToPosition(what.skip)) do add(ContentUris.withAppendedId(all, c.getLong(0))) while (size < what.latest && c.moveToNext()) }
        }.orEmpty()
        val name = if (video) "video" else "photo"
        if (found.isEmpty()) throw NotThere(if (what.skip > 0) "There aren't that many ${name}s in the gallery that Bodi may see." else "There is no $name in the gallery that Bodi may see.")
        if (found.size < what.latest) throw NotThere("There ${if (found.size == 1) "is only 1 $name" else "are only ${found.size} ${name}s"} there, and ${what.latest} were asked for.")
        return found.asReversed()
    }

    /** Hidden from other apps until it is whole. */
    private fun keep(into: Uri, folder: String, name: String, type: String, write: (OutputStream) -> Unit) {
        val resolver = context.contentResolver
        val uri = resolver.insert(into, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name); put(MediaStore.MediaColumns.MIME_TYPE, type); put(MediaStore.MediaColumns.RELATIVE_PATH, "$folder/Bodi"); put(MediaStore.MediaColumns.IS_PENDING, 1)
        }) ?: throw NotThere("This phone gave no room to save it.")
        try {
            resolver.openOutputStream(uri)!!.use(write)
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Throwable) { runCatching { resolver.delete(uri, null, null) }; throw e }
    }

    private fun name() = "Bodi ${java.text.SimpleDateFormat("yyyy-MM-dd HH.mm.ss", java.util.Locale.US).format(java.util.Date())}"

    // ---- Videos --------------------------------------------------------------------------------

    private fun <T> read(uri: Uri, block: (MediaMetadataRetriever) -> T): T {
        val r = MediaMetadataRetriever()
        try { r.setDataSource(context, uri); return block(r) } catch (e: RuntimeException) { throw NotThere("That video can't be read. It may be broken.") } finally { r.release() }
    }

    private fun clip(uri: Uri) = read(uri) { r ->
        fun n(k: Int) = r.extractMetadata(k)?.toIntOrNull() ?: 0
        val w = n(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH); val h = n(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
        if (w == 0 || h == 0) throw NotThere("That video can't be read. It may be broken.")
        val turned = n(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) % 180 != 0
        Clip(uri, if (turned) h else w, if (turned) w else h, n(MediaMetadataRetriever.METADATA_KEY_DURATION) / 1000.0, r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) != null)
    }

    /** One picture with moments from all through the video, so the model can choose where to cut. */
    private fun frames(c: Clip): Made {
        val times = List(FRAMES) { c.seconds * (it + .5) / FRAMES }
        val shots = read(c.uri) { r -> times.mapNotNull { t -> r.getScaledFrameAtTime((t * 1e6).toLong(), MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 480, 480)?.let { t to it } } }
        if (shots.isEmpty()) throw NotThere("That video can't be looked at.")
        val all = grid(shots.map { it.second }, 384, shots.map { say(it.first) })
        return Made("That video is ${say(c.seconds)} long, ${c.wide} by ${c.high}. Here are ${shots.size} moments from it, each marked with its time in seconds.", picture(all))
    }

    /** A whole video taken apart for a model to understand: moments from all through it, and what is said in it. Call off the main thread. */
    fun watch(skip: Int): Watched = try {
        val c = clip(newest(Studio(Studio.Kind.VIDEO, Studio.Make.LOOK, skip = skip)).last())
        val n = (c.seconds / 2).roundToInt().coerceIn(6, SHEETS * SHEET)
        val times = List(n) { c.seconds * (it + .5) / n }
        val sheets = read(c.uri) { r ->
            times.chunked(SHEET).mapNotNull { some ->
                // Close to the time asked for, not only at the next whole picture, or short videos would show the same one over and over.
                val shots = some.mapNotNull { t -> r.getScaledFrameAtTime((t * 1e6).toLong(), MediaMetadataRetriever.OPTION_CLOSEST, 640, 640)?.let { t to it } }
                if (shots.isEmpty()) null else sheet(shots.map { it.second }, shots.map { say(it.first) }).let { g -> picture(g).also { g.recycle(); shots.forEach { s -> s.second.recycle() } } }
            }
        }
        if (sheets.isEmpty()) throw NotThere("That video can't be looked at.")
        val wav = if (c.sound) runCatching { Hearing.wav(context, c.uri) }.getOrNull() else null
        Watched("A video from their gallery, ${say(c.seconds)} long. Each moment is marked with its time." + if (!c.sound) " It has no sound." else if (wav == null) " Its sound could not be read." else if (c.seconds > Hearing.MOST_S) " Only the first ${Hearing.MOST_S / 60} minutes of its sound are here." else "", sheets, wav)
    } catch (e: NotThere) { Watched(e.words) }

    private suspend fun video(clips: List<Clip>, what: Studio): Made {
        val from = what.from; val first = clips.first()
        if (clips.size > 1 && (from > 0 || what.to != null)) return Made("Nothing was made: cut one video at a time, then join them.")
        if (from >= first.seconds) return Made("Nothing was made: that video is only ${say(first.seconds)} long.")
        val to = what.to?.let { min(it, first.seconds) }
        val (w, h) = frame(what.shape?.ratio ?: (first.wide.toFloat() / first.high), what.shape?.ratio?.let { (1080 * max(it, 1 / it)).roundToInt() } ?: max(first.wide, first.high))
        // Joining must not cut people's heads off. Changing the shape has to.
        val fit = Presentation.createForWidthAndHeight(w, h, if (what.shape != null) Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP else Presentation.LAYOUT_SCALE_TO_FIT)
        val effects = listOfNotNull<Effect>(fit, look(what.look), what.words.takeIf { it.isNotBlank() }?.let { OverlayEffect(listOf(BitmapOverlay.createStaticBitmapOverlay(caption(it, what.wordsAt, w, h)))) })
        val parts = clips.map { c ->
            val item = MediaItem.Builder().setUri(c.uri)
            if (clips.size == 1 && (from > 0 || to != null)) item.setClippingConfiguration(MediaItem.ClippingConfiguration.Builder().setStartPositionMs((from * 1000).toLong()).apply { to?.let { setEndPositionMs((it * 1000).toLong()) } }.build())
            EditedMediaItem.Builder(item.build()).setRemoveAudio(what.mute).setEffects(Effects(emptyList(), effects)).apply { if (what.speed != 1.0) setSpeed(steady(what.speed.toFloat())) }.build()
        }
        // Otherwise silence is made up for a video that never had sound, and a still screen recording can hold that up for good.
        val whole = Composition.Builder(if (what.mute || clips.none { it.sound }) EditedMediaItemSequence.withVideoFrom(parts) else EditedMediaItemSequence.withAudioAndVideoFrom(parts)).setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL).build()
        val file = withContext(Dispatchers.IO) { File(context.cacheDir, "studio").apply { mkdirs(); listFiles()?.forEach { if (System.currentTimeMillis() - it.lastModified() > 3_600_000) it.delete() } }.let { File.createTempFile("made", ".mp4", it) } }
        try {
            export(whole, file)
            withContext(Dispatchers.IO) { keep(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "Movies", "${name()}.mp4", "video/mp4") { out -> file.inputStream().use { it.copyTo(out) } } }
        } catch (e: ExportException) {
            Diary.note("video: ${e.errorCodeName}"); android.util.Log.w("Bodi", "the video could not be made", e)
            return Made("This phone couldn't make that video (${e.errorCodeName.lowercase().replace('_', ' ')}). Nothing was changed.")
        } finally { file.delete() }
        val long = (if (clips.size > 1) clips.sumOf { it.seconds } else (to ?: first.seconds) - from) / what.speed
        return Made("Done. The new video is ${say(long)} long and is the newest one in the gallery, in the album Bodi. The original is unchanged.")
    }

    private suspend fun export(whole: Composition, file: File) = suspendCancellableCoroutine<Unit> { c ->
        val t = Transformer.Builder(context).addListener(object : Transformer.Listener {
            override fun onCompleted(composition: Composition, exportResult: ExportResult) { if (c.isActive) c.resume(Unit) }
            override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) { if (c.isActive) c.resumeWithException(exportException) }
        }).build()
        c.invokeOnCancellation { android.os.Handler(android.os.Looper.getMainLooper()).post { t.cancel() } }
        t.start(whole, file.path)
    }

    private fun steady(speed: Float) = object : SpeedProvider {
        override fun getSpeed(timeUs: Long) = speed
        override fun getNextSpeedChangeTimeUs(timeUs: Long) = C.TIME_UNSET
    }

    private fun look(l: Studio.Look?): Effect? = when (l) {
        null -> null
        Studio.Look.GREY -> RgbFilter.createGrayscaleFilter()
        Studio.Look.BRIGHT -> Brightness(.12f)
        Studio.Look.DARK -> Brightness(-.12f)
        Studio.Look.WARM -> RgbAdjustment.Builder().setRedScale(1.1f).setBlueScale(.88f).build()
        Studio.Look.COOL -> RgbAdjustment.Builder().setRedScale(.9f).setBlueScale(1.1f).build()
        Studio.Look.VIVID -> HslAdjustment.Builder().adjustSaturation(28f).build()
    }

    /** Video needs even sizes, and nothing larger than most phones can write. */
    private fun frame(ratio: Float, longest: Int): Pair<Int, Int> {
        val long = longest.coerceIn(320, 1920); fun even(x: Float) = max(2, (x / 2).roundToInt() * 2)
        return if (ratio >= 1) even(long.toFloat()) to even(long / ratio) else even(long * ratio) to even(long.toFloat())
    }

    // ---- Photos --------------------------------------------------------------------------------

    private fun open(uri: Uri, longest: Int): Bitmap = try {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { d, info, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val s = longest.toFloat() / max(info.size.width, info.size.height)
            if (s < 1) d.setTargetSize(max(1, (info.size.width * s).roundToInt()), max(1, (info.size.height * s).roundToInt()))
        }
    } catch (_: java.io.IOException) { throw NotThere("That photo can't be opened.") }

    private fun photo(found: List<Uri>, what: Studio): Made = when (what.make) {
        Studio.Make.LOOK -> Made(if (found.size == 1) "The photo." else "The photos, in the order they were taken.", picture(if (found.size == 1) open(found[0], 1280) else grid(found.map { open(it, 512) }, 512)))
        Studio.Make.COLLAGE -> { save(grid(found.map { open(it, 1200) }, 800)); Made("Done. The picture of all ${found.size} is the newest one in the gallery, in the album Bodi.") }
        Studio.Make.PDF -> {
            val pdf = PdfDocument()
            try {
                found.forEachIndexed { i, uri ->
                    val b = open(uri, 2000); val wide = b.width > b.height
                    val w = if (wide) 842 else 595; val h = if (wide) 595 else 842
                    val page = pdf.startPage(PdfDocument.PageInfo.Builder(w, h, i + 1).create())
                    val s = min((w - 36f) / b.width, (h - 36f) / b.height); val x = (w - b.width * s) / 2; val y = (h - b.height * s) / 2
                    page.canvas.drawBitmap(b, null, RectF(x, y, x + b.width * s, y + b.height * s), SMOOTH); pdf.finishPage(page); b.recycle()
                }
                val name = "${name()}.pdf"
                keep(MediaStore.Downloads.EXTERNAL_CONTENT_URI, "Download", name, "application/pdf", pdf::writeTo)
                Made("Done. The PDF has ${found.size} page${if (found.size == 1) "" else "s"}. It is called “$name”, in the folder Bodi inside Downloads.")
            } finally { pdf.close() }
        }
        Studio.Make.EDIT -> { found.forEach { save(edit(open(it, 4096), what)) }; Made("Done. ${if (found.size == 1) "The new photo is the newest one" else "The ${found.size} new photos are the newest ones"} in the gallery, in the album Bodi. The original is unchanged.") }
    }

    private fun edit(b: Bitmap, what: Studio): Bitmap {
        val turned = if (what.turn == 0) b else Bitmap.createBitmap(b, 0, 0, b.width, b.height, Matrix().apply { postRotate(what.turn.toFloat()) }, true)
        val part = what.shape?.let { middle(turned.width, turned.height, it.ratio) } ?: Rect(0, 0, turned.width, turned.height)
        val out = Bitmap.createBitmap(part.width(), part.height(), Bitmap.Config.ARGB_8888); val canvas = Canvas(out)
        canvas.drawBitmap(turned, part, Rect(0, 0, out.width, out.height), Paint(SMOOTH).apply { what.look?.let { colorFilter = ColorMatrixColorFilter(colours(it)) } })
        if (what.words.isNotBlank()) canvas.drawBitmap(caption(what.words, what.wordsAt, out.width, out.height), 0f, 0f, null)
        return out
    }

    private fun colours(l: Studio.Look) = when (l) {
        Studio.Look.GREY -> ColorMatrix().apply { setSaturation(0f) }
        Studio.Look.VIVID -> ColorMatrix().apply { setSaturation(1.35f) }
        Studio.Look.BRIGHT -> shift(30f)
        Studio.Look.DARK -> shift(-30f)
        Studio.Look.WARM -> ColorMatrix().apply { setScale(1.1f, 1f, .88f, 1f) }
        Studio.Look.COOL -> ColorMatrix().apply { setScale(.9f, 1f, 1.1f, 1f) }
    }
    private fun shift(by: Float) = ColorMatrix(floatArrayOf(1f, 0f, 0f, 0f, by, 0f, 1f, 0f, 0f, by, 0f, 0f, 1f, 0f, by, 0f, 0f, 0f, 1f, 0f))

    private fun save(b: Bitmap) = keep(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "Pictures", "${name()} ${++made}.jpg", "image/jpeg") { check(b.compress(Bitmap.CompressFormat.JPEG, 94, it)) }
    private var made = 0

    /** The largest part from the middle that has this shape. */
    private fun middle(w: Int, h: Int, ratio: Float): Rect {
        val cw = min(w.toFloat(), h * ratio).roundToInt().coerceAtLeast(1); val ch = min(h.toFloat(), w / ratio).roundToInt().coerceAtLeast(1)
        return Rect((w - cw) / 2, (h - ch) / 2, (w - cw) / 2 + cw, (h - ch) / 2 + ch)
    }

    /** Moments side by side, each whole and with its time above it, because the words in a video are often at its edges. */
    private fun sheet(all: List<Bitmap>, marks: List<String>): Bitmap {
        val w = all.maxOf { it.width } + 8; val h = all.maxOf { it.height } + MARK; val across = min(3, all.size)
        val out = Bitmap.createBitmap(w * across, h * ((all.size + across - 1) / across), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out).apply { drawColor(Skin.INK.toInt()) }; val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt(); textSize = MARK * .7f }
        all.forEachIndexed { i, b ->
            val x = (i % across * w + 4).toFloat(); val y = (i / across * h).toFloat()
            canvas.drawText(marks[i], x + 4, y + MARK * .75f, pen); canvas.drawBitmap(b, x, y + MARK, null)
        }
        return out
    }

    /** Side by side, with the last row widened so that no corner is left empty. */
    private fun grid(all: List<Bitmap>, side: Int, marks: List<String> = emptyList()): Bitmap {
        val across = ceil(sqrt(all.size.toDouble())).toInt(); val rows = all.chunked(across); val gap = side / 50f; val width = across * side
        // Twenty large photos would not fit in memory.
        val s = min(1f, 4096f / width)
        val out = Bitmap.createBitmap((width * s).roundToInt(), (rows.size * side * s).roundToInt(), Bitmap.Config.ARGB_8888); val canvas = Canvas(out).apply { drawColor(Skin.INK.toInt()); scale(s, s) }
        var n = 0
        rows.forEachIndexed { y, row ->
            val cell = width.toFloat() / row.size
            row.forEachIndexed { x, b ->
                val box = RectF(x * cell + gap / 2, y * side + gap / 2, (x + 1) * cell - gap / 2, (y + 1) * side - gap / 2)
                canvas.drawBitmap(b, middle(b.width, b.height, box.width() / box.height()), box, SMOOTH)
                marks.getOrNull(n++)?.let { canvas.save(); canvas.translate(box.left, box.top); canvas.drawBitmap(caption(it, Studio.Where.BOTTOM, box.width().toInt(), box.height().toInt()), 0f, 0f, null); canvas.restore() }
            }
        }
        return out
    }

    /** White words with a dark edge, readable on anything, on a clear sheet as large as the picture. */
    private fun caption(words: String, at: Studio.Where, w: Int, h: Int): Bitmap {
        val sheet = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); val canvas = Canvas(sheet)
        val face = ResourcesCompat.getFont(context, R.font.display)
        var size = min(w, h) * .1f; var text: StaticLayout
        val pen = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = face; letterSpacing = -.02f }
        while (true) {
            pen.textSize = size
            text = StaticLayout.Builder.obtain(words.trim(), 0, words.trim().length, pen, (w * .86f).toInt().coerceAtLeast(1)).setAlignment(Layout.Alignment.ALIGN_CENTER).setLineSpacing(0f, .95f).build()
            if (text.height < h * .5f || size < 12) break
            size *= .85f
        }
        // Clear of the buttons that TikTok and others draw at the bottom.
        val y = when (at) { Studio.Where.TOP -> h * .1f; Studio.Where.MIDDLE -> (h - text.height) / 2f; Studio.Where.BOTTOM -> h * (if (h > w) .8f else .92f) - text.height }
        canvas.translate(w * .07f, y.coerceAtLeast(0f))
        pen.style = Paint.Style.STROKE; pen.strokeWidth = size * .14f; pen.strokeJoin = Paint.Join.ROUND; pen.color = 0xE6000000.toInt(); text.draw(canvas)
        pen.style = Paint.Style.FILL; pen.color = 0xFFFFFFFF.toInt(); text.draw(canvas)
        return sheet
    }

    private fun picture(b: Bitmap): Picture = ByteArrayOutputStream().let { o -> b.compress(Bitmap.CompressFormat.JPEG, 80, o); Picture(Base64.encodeToString(o.toByteArray(), Base64.NO_WRAP), b.width, b.height) }

    private fun say(seconds: Double) = seconds.let { s -> if (s >= 90) "${(s / 60).toInt()} min ${(s % 60).roundToInt()} s" else "${(s * 10).roundToInt() / 10.0} s" }

    private companion object { const val FRAMES = 9; const val MARK = 34; const val SHEET = 9; const val SHEETS = 4; val SMOOTH = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG) }
}

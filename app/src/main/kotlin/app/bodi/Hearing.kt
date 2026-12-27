package app.bodi

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.util.Base64
import app.bodi.core.skill.Wave
import java.io.ByteArrayOutputStream

/** Gets the sound out of a video, small enough to send. */
object Hearing {
    const val MOST_S = 180

    /** A WAV file in base64, or null if there is no sound that this phone can read. */
    fun wav(context: Context, uri: Uri): String? {
        val from = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            from.setDataSource(context, uri, null)
            val track = (0 until from.trackCount).firstOrNull { from.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/") } ?: return null
            from.selectTrack(track)
            val format = from.getTrackFormat(track)
            val c = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!).also { codec = it }
            c.configure(format, null, null, 0); c.start()
            var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE); var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var wave = Wave(rate, channels)
            val out = ByteArrayOutputStream(); val info = MediaCodec.BufferInfo()
            var fed = false; var idle = 0
            while (out.size() < MOST_S * Wave.RATE * 2 && idle < 200) {
                if (!fed) c.dequeueInputBuffer(WAIT_US).takeIf { it >= 0 }?.let { i ->
                    val n = from.readSampleData(c.getInputBuffer(i)!!, 0)
                    if (n < 0) { c.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); fed = true } else { c.queueInputBuffer(i, 0, n, from.sampleTime, 0); from.advance() }
                }
                val o = c.dequeueOutputBuffer(info, WAIT_US)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val f = c.outputFormat
                    if (f.containsKey(MediaFormat.KEY_PCM_ENCODING) && f.getInteger(MediaFormat.KEY_PCM_ENCODING) != AudioFormat.ENCODING_PCM_16BIT) return null
                    rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE); channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT); wave = Wave(rate, channels)
                }
                if (o < 0) { idle++; continue }
                idle = 0
                val bytes = ByteArray(info.size)
                c.getOutputBuffer(o)!!.apply { position(info.offset); get(bytes) }
                c.releaseOutputBuffer(o, false)
                out.write(wave.lower(bytes))
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
            return if (out.size() == 0) null else Base64.encodeToString(Wave.file(out.toByteArray()), Base64.NO_WRAP)
        } finally { runCatching { codec?.stop() }; codec?.release(); from.release() }
    }

    private const val WAIT_US = 5_000L
}

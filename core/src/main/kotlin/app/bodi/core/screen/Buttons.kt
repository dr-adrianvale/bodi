package app.bodi.core.screen

import app.bodi.core.safety.Conversation

/**
 * Finds a chat's own buttons whatever language the phone is in.
 *
 * Ids are the same in every language but change between versions, and words are the other way round, so
 * either will do. An id that could not be checked on a real phone is only ever one hint among several.
 */
object Buttons {
    val WHATSAPP = setOf("com.whatsapp", "com.whatsapp.w4b")

    /** One button in newer versions: the microphone while the box is empty, and send once it is not. */
    private const val EITHER = "conversation_entry_action_button"

    private val SEND = setOf(
        "send", "enviar", "envoyer", "senden", "invia", "verzenden", "versturen", "gönder", "kirim", "hantar", "wyślij", "trimite", "skicka", "tuma", "aika",
        "отправить", "надіслати", "إرسال", "ارسال", "שליחה", "שלח", "भेजें", "পাঠান", "بھیجیں", "发送", "發送", "傳送", "送信", "보내기", "전송", "gửi", "ส่ง",
    )
    private val MIC = listOf(
        "voice message", "voice note", "record", "microphone", "mensaje de voz", "nota de voz", "mensagem de voz", "message vocal", "note vocale", "sprachnachricht", "messaggio vocale",
        "spraakbericht", "sesli mesaj", "pesan suara", "ujumbe wa sauti", "голосовое", "голосове", "رسالة صوتية", "הודעה קולית", "वॉइस", "语音", "語音", "ボイス", "음성",
    )
    private val DELETE = listOf(
        "delete", "discard", "cancel", "trash", "eliminar", "borrar", "descartar", "cancelar", "excluir", "apagar", "supprimer", "annuler", "löschen", "verwerfen", "abbrechen", "elimina", "annulla",
        "verwijderen", "annuleren", "sil", "iptal", "hapus", "batal", "futa", "удалить", "отмена", "видалити", "حذف", "إلغاء", "מחיקה", "ביטול", "हटाएं", "删除", "刪除", "取消", "削除", "삭제",
    )
    private val PAUSE = listOf(
        "pause", "stop", "pausar", "pausa", "detener", "parar", "anhalten", "pausieren", "stopp", "pauzeren", "duraklat", "durdur", "jeda", "sitisha",
        "пауза", "приостановить", "إيقاف", "השהיה", "रोकें", "暂停", "暫停", "一時停止", "일시",
    )

    fun isSend(n: UiNode) = n.clickable && !n.editable && (n.spokenLabel.lowercase() in SEND || n.shortId == "send")

    /** The box a message is written in. */
    fun box(s: ScreenSnapshot) = s.nodes.filter { it.editable && !it.password }.let { b -> b.firstOrNull { it.shortId == "entry" } ?: b.maxByOrNull { it.bounds.centerY } }

    /** In WhatsApp whatever stands at the end of the box sends what is in it, even if its name is in a language not listed here. */
    fun sends(n: UiNode, s: ScreenSnapshot) = isSend(n) || (s.packageName in WHATSAPP && Conversation.draft(s) != null && (n.shortId == EITHER || n.ref == atTheEnd(s)?.ref))

    fun send(s: ScreenSnapshot): UiNode? = pressable(s).let { all -> all.filter(::isSend).ifEmpty { all.filter { sends(it, s) } }.maxByOrNull { it.bounds.centerY } }

    /** The button that records, in an open WhatsApp chat with nothing written in it. With something written, it is a send button. */
    fun microphone(s: ScreenSnapshot): UiNode? {
        if (s.packageName !in WHATSAPP || Conversation.draft(s) != null) return null
        val beside = beside(box(s) ?: return null, s).filterNot(::isSend)
        return beside.firstOrNull { it.shortId == EITHER } ?: beside.firstOrNull { says(it, MIC, "mic", "voice") } ?: atTheEnd(s)?.takeUnless(::isSend)
    }

    /** What WhatsApp shows while it records by itself. All three have to be there, or it could not be paused, thrown away and sent with care. */
    class Recorder(val delete: UiNode, val pause: UiNode, val send: UiNode)
    fun recorder(s: ScreenSnapshot): Recorder? {
        val (delete, send) = recording(s) ?: return null
        val pause = low(s).filter { it.ref != delete.ref && !isSend(it) && says(it, PAUSE, "pause", "stop") }.maxByOrNull { it.bounds.centerY } ?: return null
        return Recorder(delete, pause, send)
    }

    /** A recording that has not been sent, running or paused: how to throw it away, and how to send it. */
    fun recording(s: ScreenSnapshot): Pair<UiNode, UiNode>? {
        if (s.packageName !in WHATSAPP || Conversation.draft(s) != null) return null
        val low = low(s)
        val send = low.filter { isSend(it) || it.shortId == EITHER }.maxByOrNull { it.bounds.centerY } ?: return null
        val delete = low.filter { it.ref != send.ref && !isSend(it) && says(it, DELETE, "delete", "cancel", "trash", "discard") }.maxByOrNull { it.bounds.centerY } ?: return null
        return delete to send
    }

    /** The button that agrees, when WhatsApp asks whether a recording should really go. */
    fun confirmsDelete(s: ScreenSnapshot): UiNode? = pressable(s).takeIf { s.packageName in WHATSAPP && box(s) == null && it.size <= 3 }?.singleOrNull { says(it, DELETE - setOf("cancel", "cancelar", "annuler", "abbrechen", "annulla", "annuleren", "iptal", "batal", "отмена", "إلغاء", "ביטול", "取消")) }

    /** WhatsApp's note that a number has no account, seen by the number itself, which reads the same in every language. */
    fun notOnWhatsApp(s: ScreenSnapshot, number: String): Boolean {
        if (s.packageName !in WHATSAPP || box(s) != null) return false
        val end = number.filter(Char::isDigit).takeLast(8)
        return s.nodes.any { n -> NOT_ON.containsMatchIn(n.spokenLabel) || (end.length == 8 && n.spokenLabel.count(Char::isLetter) > 12 && end in n.spokenLabel.filter(Char::isDigit)) }
    }
    private val NOT_ON = Regex("(?:isn['’]?t|is not|not) (?:on|using|registered on) whatsapp", RegexOption.IGNORE_CASE)

    private fun pressable(s: ScreenSnapshot) = s.nodes.filter { it.enabled && it.clickable && !it.editable && !it.scrollable }
    /** Messages higher up have play and pause buttons of their own. */
    private fun low(s: ScreenSnapshot) = pressable(s).filter { it.bounds.centerY > s.height * 9 / 20 }
    private fun beside(box: UiNode, s: ScreenSnapshot) = s.nodes.filter {
        it.enabled && (it.clickable || it.longClickable) && !it.editable && !it.scrollable && it.bounds.centerY in box.bounds.top - box.bounds.height / 2..box.bounds.bottom + box.bounds.height / 2
    }
    private fun atTheEnd(s: ScreenSnapshot) = box(s)?.let { b -> beside(b, s).filter { it.bounds.centerX > b.bounds.right }.maxByOrNull { it.bounds.centerX } }

    /** Its words decide if they are known, because one button can keep its id and change what it does. */
    private fun says(n: UiNode, words: List<String>, vararg ids: String): Boolean {
        val label = n.spokenLabel.lowercase()
        if (words.any { w -> if (w[0] < 'ɐ') Regex("(^|[^\\p{L}])" + Regex.escape(w) + "($|[^\\p{L}])").containsMatchIn(label) else w in label }) return true
        return n.shortId.replace(CAMEL, "$1_$2").lowercase().split('_').any { it in ids }
    }
    private val CAMEL = Regex("([a-z])([A-Z])")
}

package app.bodi.core.reflex

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/** Understands the ways people say when: "in 20 minutes", "tomorrow at 9", "Friday evening". */
object WhenParser {
    private val NUM = mapOf(
        "a" to 1, "an" to 1, "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7, "eight" to 8,
        "nine" to 9, "ten" to 10, "fifteen" to 15, "twenty" to 20, "thirty" to 30, "forty" to 40, "forty five" to 45, "a couple of" to 2, "a few" to 3,
    )
    private const val N = "(\\d{1,3}|a couple of|a few|an?|one|two|three|four|five|six|seven|eight|nine|ten|fifteen|twenty|thirty|forty(?: five)?)"
    private val IN = Regex("^(?:in )$N (minute|min|hour|day|week|month)s?(?: time)?(?: (?:at )?(.+))?$")
    private val HALF = Regex("^in (?:half an hour|a half hour)$")
    private val HOUR_HALF = Regex("^in (?:an|one) hour and a half|in 1\\.5 hours$")
    private val CLOCK = Regex("(?:^|\\b(?:at|by|around) ?)(\\d{1,2})(?:[:.](\\d{2}))? ?(am|pm|a\\.m\\.?|p\\.m\\.?|o'?clock)?(?= |$)")
    private val PART = Regex("\\b(morning|noon|midday|lunch ?time|afternoon|evening|night|tonight|midnight)\\b")
    private val WEEKDAY = Regex("\\b(monday|tuesday|wednesday|thursday|friday|saturday|sunday)\\b")
    private val KNOWN = Regex(
        "\\b(?:at|by|around|on|in the|the|this|next|coming|today|tonight|tomorrow|week|weekend|later|day after|morning|noon|midday|lunch ?time|afternoon|evening|night|midnight|" +
            "monday|tuesday|wednesday|thursday|friday|saturday|sunday|a\\.?m\\.?|p\\.?m\\.?|o'?clock|\\d{1,2}(?:[:.]\\d{2})?(?:am|pm)?)(?=\\W|$)",
    )

    /** A time that comes round again. [first] is still words, for [parse]. */
    data class Repeat(val everyDays: Int, val first: String)

    private val DAILY = Regex("\\b(?:every ?day|daily|each day)\\b")
    private val DAILY_PART = Regex("\\b(?:every|each) (morning|afternoon|evening|night|lunch ?time)\\b")
    private val WEEKLY_ON = Regex("\\b(?:every|each) (monday|tuesday|wednesday|thursday|friday|saturday|sunday)s?\\b")
    private val WEEKLY = Regex("\\b(?:every week|weekly|each week)\\b")

    /** Finds "every day at 8" or "every Monday". Null if nothing repeats. */
    fun repeat(text: String): Repeat? {
        val s = text.trim().lowercase()
        fun rest(r: Regex, put: String, otherwise: String) = r.replace(s, put).replace(Regex("\\s+"), " ").trim().ifEmpty { otherwise }
        return when {
            DAILY_PART.containsMatchIn(s) -> Repeat(1, rest(DAILY_PART, "in the $1", ""))
            DAILY.containsMatchIn(s) -> Repeat(1, rest(DAILY, "", "at 9am"))
            WEEKLY_ON.containsMatchIn(s) -> Repeat(7, rest(WEEKLY_ON, "$1", ""))
            WEEKLY.containsMatchIn(s) -> Repeat(7, rest(WEEKLY, "", "next week"))
            else -> null
        }
    }

    fun looksLikeTime(text: String) = parse(repeat(text)?.first ?: text, LocalDateTime.of(2026, 1, 5, 12, 0)) != null

    /** Always in the future. Null if any word is not understood, so a wrong time is never set silently. */
    fun parse(text: String, now: LocalDateTime): LocalDateTime? {
        val s = text.trim().lowercase().replace('’', '\'').replace(Regex("\\s+"), " ").trimEnd('.', '!', '?')
        if (HALF.matches(s)) return now.plusMinutes(30)
        if (HOUR_HALF.matches(s)) return now.plusMinutes(90)
        IN.matchEntire(s)?.let { m ->
            val n = (m.groupValues[1].toIntOrNull() ?: NUM.getValue(m.groupValues[1])).toLong()
            val rest = m.groupValues[3]
            val base = when (m.groupValues[2]) {
                "minute", "min" -> now.plusMinutes(n)
                "hour" -> now.plusHours(n)
                "day" -> now.plusDays(n)
                "week" -> now.plusWeeks(n)
                else -> now.plusMonths(n)
            }
            if (n == 0L) return null
            if (rest.isEmpty()) return base
            if (m.groupValues[2] in setOf("minute", "min", "hour") || !understood(rest)) return null
            return LocalDateTime.of(base.toLocalDate(), time(rest) ?: return null)
        }
        if (s.isEmpty() || !understood(s)) return null

        // "2 at 9pm" holds two clocks, so one of them is not a time.
        if (CLOCK.findAll(s).count() > 1) return null
        val clock = time(s)
        // "Tomorrow at 25" is a mishearing, not nine o'clock.
        if (clock == null && s.any { it.isDigit() }) return null
        val today = now.toLocalDate()
        val weekday = WEEKDAY.find(s)?.value?.let { DayOfWeek.valueOf(it.uppercase()) }
        val date: LocalDate? = when {
            "day after tomorrow" in s -> today.plusDays(2)
            "tomorrow" in s -> today.plusDays(1)
            "today" in s || "tonight" in s || Regex("\\bthis (morning|afternoon|evening)").containsMatchIn(s) -> today
            weekday != null && "next week" in s -> today.plusDays(8L - today.dayOfWeek.value).with(weekday)
            weekday != null -> {
                var d = today
                while (d.dayOfWeek != weekday || !LocalDateTime.of(d, clock ?: DEFAULT).isAfter(now)) d = d.plusDays(1)
                d
            }
            "next week" in s -> today.plusWeeks(1)
            "weekend" in s -> { var d = today; while (d.dayOfWeek != DayOfWeek.SATURDAY || !LocalDateTime.of(d, clock ?: DEFAULT).isAfter(now)) d = d.plusDays(1); d }
            else -> null
        }
        if (date == null && clock == null) return if (s == "later" || s == "later today") now.plusHours(3) else null
        if (date != null) {
            val t = LocalDateTime.of(date, clock ?: if (date == today) return if ("later" in s) now.plusHours(3) else null else DEFAULT)
            return t.takeIf { it.isAfter(now) }
        }
        // "At 6" said at 5pm means 6pm; said at 8pm it means the next 6 that a person would mean.
        val t = LocalDateTime.of(today, clock)
        if (t.isAfter(now)) return t
        val vague = Regex("\\b(?:am|a\\.m|pm|p\\.m)|\\d(?:am|pm)").find(s) == null && PART.find(s) == null && clock!!.hour in 1..11
        if (vague && t.plusHours(12).isAfter(now)) return t.plusHours(12)
        return t.plusDays(1)
    }

    private fun understood(s: String) = KNOWN.replace(s, "").all { !it.isLetterOrDigit() }

    private fun time(s: String): LocalTime? {
        val part = PART.find(s)?.value
        // Do not read the "2" of "in 2 days" as a time; IN has already taken those.
        CLOCK.find(s)?.let { m ->
            var h = m.groupValues[1].toInt()
            val min = m.groupValues[2].ifEmpty { "0" }.toInt()
            val half = m.groupValues[3].replace(".", "")
            if (h > 23 || min > 59) return null
            when {
                half == "am" -> { if (h !in 1..12) return null; h %= 12 }
                half == "pm" -> { if (h !in 1..12) return null; h = h % 12 + 12 }
                part in setOf("afternoon", "evening", "night", "tonight") && h in 1..11 -> h += 12
                // Nobody means 3 in the morning by "tomorrow at 3".
                part == null && h in 1..6 && !m.groupValues[1].startsWith("0") -> h += 12
            }
            return LocalTime.of(h, min)
        }
        return when (part?.replace(" ", "")) {
            "morning" -> LocalTime.of(9, 0)
            "noon", "midday" -> LocalTime.NOON
            "lunchtime" -> LocalTime.of(12, 30)
            "afternoon" -> LocalTime.of(15, 0)
            "evening" -> LocalTime.of(18, 30)
            "night", "tonight" -> LocalTime.of(20, 0)
            "midnight" -> LocalTime.of(23, 59)
            else -> null
        }
    }

    private val DEFAULT = LocalTime.of(9, 0)
}

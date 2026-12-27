package app.bodi.core.reflex

import app.bodi.core.action.Direction
import app.bodi.core.action.Places
import app.bodi.core.action.SystemKey

/** Something the user said, understood on the phone itself. */
sealed interface Intent {
    data object Stop : Intent
    data object WhatAreYouDoing : Intent
    data object Repeat : Intent
    data object CanYouHear : Intent
    data object CarryOn : Intent
    data object ThatWasWrong : Intent
    data object ReadScreen : Intent
    data object WhatCanIDo : Intent
    data object ScamCheck : Intent
    data object WhatDidISave : Intent
    data object WhoToCheckOn : Intent
    data object Help : Intent
    data object WhatDidIMiss : Intent
    data object HowFast : Intent
    data class Remember(val fact: String) : Intent
    data object WhatDoYouRemember : Intent
    data class Forget(val about: String) : Intent
    data object ForgetEverything : Intent
    /** A question whose answer they may have told Bodi before. */
    data class Recall(val question: String) : Intent
    data object ReadMessages : Intent
    /** Whether anything is unread, perhaps only in [app]. */
    data class Unread(val app: String?) : Intent
    data class Agenda(val day: String) : Intent
    data class PlayMusic(val what: String) : Intent
    /** Bodi FM. */
    data object RadioShow : Intent
    /** To [who], or to the newest message. */
    data class Reply(val who: String?, val text: String) : Intent
    data class Call(val who: String) : Intent
    data object AnswerCall : Intent
    data object HangUp : Intent
    /** Moves through the screen one thing at a time. [bare] is a plain "next", which may also mean the next video. */
    data class Move(val steps: Int, val bare: Boolean) : Intent
    data object PressThat : Intent
    data object Spell : Intent
    data class TypeOut(val text: String) : Intent
    data class VoiceOnly(val on: Boolean) : Intent
    data class HeyBodi(val on: Boolean) : Intent
    data object LearnMyVoice : Intent
    data object WhatTime : Intent
    data object Battery : Intent
    data class Torch(val on: Boolean) : Intent
    data class Volume(val up: Boolean) : Intent
    data class Timer(val seconds: Int) : Intent
    data class Alarm(val whenText: String) : Intent
    /** [where] is an app in [Places], or null if they did not say. */
    data class Find(val what: String, val where: String?, val play: Boolean = false) : Intent
    data class Directions(val to: String) : Intent
    data object ChangeVoice : Intent
    data class SpeakFaster(val faster: Boolean) : Intent
    data class WatchWithMe(val on: Boolean) : Intent
    data class Press(val key: SystemKey) : Intent
    data class Scroll(val direction: Direction) : Intent
    data class OpenApp(val name: String) : Intent
    data class TapOn(val words: String) : Intent
    data class FactCheck(val claim: String?) : Intent
    data class Save(val whenText: String?) : Intent
    data class Remind(val about: String, val whenText: String) : Intent
    data class CancelReminder(val about: String) : Intent
    /** [text] is empty if they did not say what to write. */
    data class Message(val who: String, val text: String, val app: MessageApp?) : Intent
    data class VoiceNote(val who: String) : Intent
    data class CheckOn(val who: String) : Intent
    data class KeepInTouch(val who: String, val everyDays: Int) : Intent
    data class Teach(val goal: String) : Intent

    /** Everything else goes to the model. */
    data class Task(val request: String) : Intent
}

enum class MessageApp { WHATSAPP, SMS }

/**
 * Handles common requests in well under a millisecond, with no model and no network.
 *
 * It must never be clever. Anything it is not sure about becomes a [Intent.Task]: a wrong reflex is
 * worse than a slower right answer, so patterns match the whole sentence and compound requests are left alone.
 */
object Reflex {
    private fun rx(p: String) = Regex("^(?:$p)$", RegexOption.IGNORE_CASE)

    private val POLITE = Regex("^(?:(?:hey|hi|yo|ok|okay|hello)[ ,]+bod(?:i|y|ie|hi)|bod(?:i|y|ie|hi)|please|(?:can|could|would|will) you(?: please)?|i want you to|i need you to)[ ,]+", RegexOption.IGNORE_CASE)
    private val TRAILING = Regex("[ ,]+(?:please|for me|thanks|thank you|bodi)$", RegexOption.IGNORE_CASE)
    private const val WHEN = "(?:in|at|on|by|tomorrow|tonight|today|next|this|later|every|(?:mon|tues|wednes|thurs|fri|satur|sun)day)\\b.*"
    private const val THIS = "(?:this|that|it|this one|(?:this|that) (?:video|post|page|clip|reel|tiktok|article|story|one))"

    private val STOP = rx("(?:stop|cancel|wait|hold on|never ?mind|quit|abort|forget (?:it|that|this|about (?:it|that))|enough|shut up|be quiet|stop (?:it|that|now|talking)|cancel (?:it|that)|don'?t do (?:it|that))")
    private val DOING = rx("(?:what are you (?:doing|up to)(?: now)?|what'?s happening|are you (?:still there|done|finished)(?: yet)?|how'?s it going|status)")
    private val HEAR = rx("(?:(?:can|do) you )?hear me(?: now)?|are you (?:there|listening|awake)|you there|hello|hi|hey")
    private val REPEAT = rx("(?:repeat(?: that)?|say (?:that|it) again|what did you say|pardon|sorry\\??)")
    private val WRONG = rx("(?:that'?s (?:wrong|not (?:right|it|what i (?:wanted|meant|asked(?: for)?)))|that was wrong|wrong(?: one)?|you did (?:it|that) wrong|that didn'?t work)")
    private val READ = rx("(?:read (?:the |this |my )?(?:screen|page|this|it)(?: (?:to me|aloud|out loud|out))?|what(?:'?s| is) on (?:the|my|this) screen|describe (?:the|my|this) screen|where am i|what am i looking at)")
    private val CAN_DO = rx("(?:what can i (?:do|press|tap)(?: here)?|what are my options|i(?:'?m| am) (?:lost|stuck|confused)|what (?:do|should) i (?:do|press)(?: (?:now|here|next))?)")
    private val SCAM = rx("(?:is (?:this|that|it) (?:a )?(?:scam|fraud|phishing|safe|spam)|(?:check|look) (?:if|whether) (?:this|it) is a scam|can i trust (?:this|them|him|her|it)|scam check)")
    private val SAVED = rx("(?:what (?:did|have) i saved?|(?:show|read|open|list)(?: me)? (?:my )?(?:saved|bookmarks|saves|saved (?:videos|things|items|posts)))")
    private val WHO = rx("who (?:should|do) i (?:need to )?(?:check (?:in )?on|check in with|message|call|text)(?: today)?")
    private val MISSED = rx("(?:what (?:did|have) i miss(?:ed)?|catch me up|(?:do i have |have i got |are there )?any (?:new )?(?:messages|notifications)|read (?:me )?(?:my |the )?(?:new )?notifications|who (?:messaged|texted|wrote to) me)(?: today)?")
    private const val NAME = "hey,? bod(?:i|y|ie|hi)"
    private val HEY = rx("(?:turn|switch) (on|off) $NAME|(?:turn|switch) $NAME (on|off)|(start|stop) listening for $NAME")
    private val LEARN = rx("(?:learn|record|re-?record|reset|recognise|recognize)(?: again)? my voice(?: again)?")
    private val VOICE_ONLY = rx("(?:turn |switch )?(on|off) voice[ -]only(?: mode)?|(?:turn |switch )?voice[ -]only(?: mode)? (on|off)|(start|use|stop)(?: using)? voice[ -]only(?: mode)?")
    private val CANT_SEE = rx("i(?:'?m| am) blind|i can(?:'?t|not) see(?: (?:the|my) screen)?")
    private val MESSAGES = rx("(?:read|check)(?: me)?(?: my| the)?(?: new| unread| latest)? (?:messages|texts|whatsapps?)")
    private const val APP = "(whatsapp|telegram|messenger|instagram|signal|snapchat|sms|messages|gmail)"
    private val UNREAD = rx("(?:check )?(?:if |whether )?(?:do i have|have i got|i have|are there|is there|any)(?: any)?(?: new| unread)* (?:messages?|texts?|chats?)(?: (?:on|in|from) (?:my )?$APP)?|(?:check|read)(?: me)?(?: my)?(?: new| unread)* (?:messages?|chats?) (?:on|in|from) (?:my )?$APP|(?:check|any)(?: my)?(?: new| unread)* $APP(?: messages?| chats?)?(?: for (?:new |unread )?messages?)?")
    private val AGENDA = rx("(?:what(?:'?s| is| do i have)|read(?: me)?|check)(?: on)?(?: my)? (?:calendar|schedule|agenda|appointments|events|plans?)(?: (?:for|on))?(?: (today|tomorrow|tonight|(?:this |next )?(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday)))?|what do i have (?:on )?(today|tomorrow)")
    private val MUSIC = rx("(pause|resume|stop|play|unpause)(?: the| my)? (?:music|song|track|podcast)|(next|skip|previous|last)(?: this| the)? (?:song|track)|what(?:'?s| is) (playing|this song)(?: now)?|(skip) this song")
    private val SHOW = rx("(?:play |start |put on )?(?:my (?:radio )?show|bodi fm|the bodi show|bodi radio)|brief me|(?:give me )?my (?:morning )?briefing")
    private val REPLY = rx("(?:reply|respond|answer)(?: to (.{1,40}?))?(?:,? (?:saying|to say|with|that says|and say)|:) (.{1,1000})")
    private val CALL = rx("(?:call|phone|ring|dial)(?: up)? (?!me\\b|an? |it\\b|this\\b|that\\b)(.{1,40}?)(?: on the phone)?")
    private val ANSWER = rx("(?:answer|pick up)(?: (?:it|the (?:phone|call)))?|accept the call")
    private val HANG_UP = rx("hang up(?: the (?:phone|call))?|end (?:the |this )?call|(?:decline|reject|ignore) (?:the |this )?call")
    private val MOVE = rx("(?:the )?(next|previous|first)(?: (?:thing|item|button|line))|(next|previous)|what(?:'?s| is) (next|first)|go to the (top)")
    private val THAT = rx("(?:press|tap|click|select|choose|open|activate) (?:it|that|this)(?: one)?")
    private val SPELL = rx("spell (?:it|that|this)(?: out)?|letter by letter")
    private val TYPE = rx("(?:type|dictate)(?: in| out)? (.{1,1000})")
    private val CARRY_ON = rx("(?:carry on|continue|keep going|resume|go on)(?: (?:with )?(?:it|that|(?:the|my|that) (?:task|job)|what you were doing|(?:from )?where you (?:left off|stopped)))?|finish (?:it|that|the (?:task|job)|what you (?:were doing|started))|pick up where you left off")
    private val HELP = rx("(?:help|help me|what can you do|how do you work)")
    private val REMEMBER = rx("(?:please )?(?:remember|don'?t forget|keep in mind|make a note)(?: that)? (?!to |when |what |how |who |where |if |$THIS$)(.{3,300})|(my name is .{2,60})")
    private val MEMORY = rx("what (?:do|have) you (?:know|remember|learn(?:ed|t))(?: about me)?|what(?:'?s| is) in your memory|(?:show|read)(?: me)? (?:your|my) memory")
    private val FORGET_ALL = rx("(?:forget|delete|clear|erase) (?:everything(?: (?:about me|you (?:know|remember)(?: about me)?))?|(?:all )?(?:your|my) memor(?:y|ies))")
    private val FORGET_FACT = rx("forget (?:that |about )?(.{2,200})")
    private val RECALL = rx("(?:what|what'?s|who|who'?s|where|where'?s|when|when'?s|which)\\b.*\\b(?:my|i)\\b.*")
    private val TIME = rx("what(?:'?s| is) the (?:time|date)|what time is it(?: now)?|what (?:day|date) is it(?: today)?|what(?:'?s| is) today'?s date")
    private val BATTERY = rx("(?:how much |what(?:'?s| is) (?:my|the) )?battery(?: (?:level|percentage|life|do i have(?: left)?|is left|left))?")
    private val TORCH = rx("(?:turn |switch )?(on|off) (?:the |my )?(?:torch|flash ?light)|(?:turn |switch )?(?:the |my )?(?:torch|flash ?light) (on|off)")
    private val VOLUME = rx("(?:turn |make )?(?:it |the volume |the sound |volume )?(up|down|louder|quieter)(?: the (?:volume|sound))?")
    private val TIMER = rx("(?:(?:set|start) )?(?:a |an )?(?:timer for (\\d{1,3}|one|two|three|five|ten) (second|minute|hour)s?|(\\d{1,3}|one|two|three|five|ten)[ -](second|minute|hour) timer)")
    private val ALARM = rx("(?:set |put )?(?:an |the |my )?alarm (?:for|at) (.{1,40})|wake me(?: up)? (at .{1,40})")
    private val FIND_IN = rx("(?:search|look)(?: on| in)? (${Places.NAMES}) for (.{2,120})|(search(?: for)?|look up|find|play) (.{2,120}?) (?:on|in) (?:the )?(${Places.NAMES})")
    private val FIND = rx("(?:search for|google|look up) (.{2,120})")
    private val WAY = rx("(?:(?:get |give me |show me )?directions to|navigate to) (.{2,120})")
    private val PACE = rx("how (?:fast|quick) are you|what(?:'?s| is) your speed|speed (?:test|report)")
    private val VOICE = rx("(?:change|switch) (?:your |the )?voice|(?:use|try) (?:a |an )?(?:different|another|new|nicer|better) voice|next voice")
    private val FASTER = rx("(?:speak|talk|go) (?:faster|quicker)")
    private val SLOWER = rx("(?:speak|talk|go) (?:slower|more slowly|slowly)|slow down")
    private val WATCH_ON = rx("(?:start )?(?:watch|listen|scroll)(?:ing)? (?:this |along )?with me|(?:are you |can you )?hear(?:ing)? (?:this|that)|listen to $THIS")
    private val WATCH_OFF = rx("stop (?:watching|listening)(?: with me| to $THIS)?")
    private val BACK = rx("(?:go |take me )?back|previous (?:screen|page)|(?:leave|exit|close|get out of) (?:this|that|the)(?: [\\p{L}']{1,20}){0,2} (?:chat|conversation|page|screen)|(?:leave|exit|close) (?:this|that|the) (?:chat|conversation|page|screen)")
    private val HOME = rx("(?:(?:go|take me) (?:to (?:the )?)?)?home(?: ?screen)?")
    private val RECENTS = rx("(?:show |open )?(?:my )?recent(?:s| apps)|switch apps?")
    private val NOTIFICATIONS = rx("(?:show |open |check )?(?:my )?notifications")
    private val SCROLL = rx("(?:scroll|swipe|go|move)(?: the (?:page|screen))? (up|down|left|right)(?: (?:a (?:bit|little)|more|again))?|(next|skip|previous|last) (?:video|one|reel|clip|post)|(scroll|keep scrolling|scroll more|skip)")
    private val OPEN = rx("(?:open|launch|start|go to)(?: up)?(?: the| my)? ([\\p{L}\\p{N}][\\p{L}\\p{N} &+.'-]{0,30}?)(?: app)?")
    private val TAP = rx("(?:tap|press|click|push|hit|select)(?: on)?(?: the)? (.{1,60}?)(?: button)?")
    private val FACT = rx("(?:is (?:this|that|it|he|she|what (?:he|she|they)(?:'?s| is|'?re| are) saying) (?:actually |really )?(?:true|real|legit|legitimate|right|correct|accurate)|(?:fact[ -]?check|verify|check)(?: (?:$THIS|if (?:this|that|it)(?:'?s| is) (?:true|real|legit)))?|(?:does|do|did|will) (?:this|that|it) (?:actually |really )?(?:work|happen)|for real|really)")
    private val FACT_ABOUT = rx("(?:is it (?:actually |really )?true(?: that)?|fact[ -]?check(?: whether| if| that)?) (.{6,300})")
    private val SAVE = rx("(?:save|bookmark|keep|remember) $THIS(?: for (?:later|me))?(?: and remind me(?: about it)? ($WHEN)| for ($WHEN)| (?:until|till) ($WHEN))?")
    private val REMIND_TO = rx("remind me (?:to|about|that) (.+?) ($WHEN)")
    private val REMIND_WHEN = rx("remind me ($WHEN?) (?:to|about|that) (.+)")
    private val MESSAGE = rx("(?:(?:send|write) (?:a |an )?)?(message|whatsapp|text|sms|tell)(?: message)?(?: to)? (.{1,40}?)(?: on (whatsapp|sms))?(?:,? (?:saying|to say|that says|and say|and tell (?:him|her|them)|that)|:) (.{1,1000})")
    private val MESSAGE_TO = rx("(?:(?:send|write) (?:a |an )?)?(message|whatsapp|text|sms)(?: message)?(?: to)? (?!me\\b|messages?\\b|an? |the |this\\b|that\\b|it\\b)([\\p{L}'-]+(?: [\\p{L}'-]+){0,2}?)(?: on (whatsapp|sms))?")
    private const val NOTE = "(?:voice|audio)[ -]?(?:note|message|recording)"
    private val VOICE_NOTE = rx("(?:send|record|leave|make)(?: me)? (?:a |an )?$NOTE (?:to|for) (.{1,40}?)(?: on whatsapp)?|(?:send|leave|record) (.{1,40}?) (?:a |an )$NOTE(?: on whatsapp)?|(?:$NOTE) (?!to\\b|for\\b)(.{1,40}?)")
    private val CHECK_ON = rx("check (?:up |in )?(?:on|with) (.{1,40}?)")
    private val TOUCH = rx("(?:remind me to |help me )?(?:check (?:up |in )?(?:on|with)|keep in touch with|stay in touch with|message|call) (.{1,40}?) every (?:(\\d{1,2}|two|three|four|other) )?(day|week|month)s?")
    private val FORGET = rx("(?:stop reminding me|don'?t remind me)(?: (?:to|about))? (.{2,80})|(?:cancel|delete|remove|stop) (?:the |my )?(.{2,80}?) reminders?|(?:cancel|delete|remove|stop) (?:the |my )?reminders? (?:to|about|for) (.{2,80})")
    private val AT = Regex("^(?:at|by|around) ", RegexOption.IGNORE_CASE)
    private val TEACH = rx("(?:(?:show|teach) me how to|how (?:do|can) i|help me learn to) (.{3,200})")

    /** Two requests in one sentence need planning. */
    private val COMPOUND = Regex("\\b(?:and then|then|and (?:open|send|tell|message|search|play|find|go|tap|call|turn|set|download|upload|copy|paste|post|share|add))\\b", RegexOption.IGNORE_CASE)
    private val NUMBERS = mapOf("one" to 1, "two" to 2, "three" to 3, "five" to 5, "ten" to 10)
    private val PRONOUN = Regex("(?:him|her|them|someone|everyone|everybody|people|this person|that person|my .*(?:list|group)s?)", RegexOption.IGNORE_CASE)

    fun understand(spoken: String): Intent {
        val full = spoken.trim().replace('’', '\'').replace(Regex("\\s+"), " ").trimEnd('.', '!', '?', ',')
        var s = full
        // "Hey Bodi, can you please…" carries no meaning, but may come in several layers.
        while (true) { val t = POLITE.replaceFirst(s, ""); if (t == s || t.isEmpty()) break; s = t }
        // A message keeps its own ending: "tell Ada thank you" is about the thank you.
        MESSAGE.matchEntire(s)?.destructured?.let { (verb, who, on, text) -> message(verb, who, on, text)?.let { return it } }
        HEY.matchEntire(s)?.let { m -> return Intent.HeyBodi(m.groupValues.drop(1).first { it.isNotEmpty() }.lowercase() in setOf("on", "start")) }
        // What is dictated keeps every word, "please" included.
        REPLY.matchEntire(s)?.let { m -> return Intent.Reply(m.groupValues[1].trim().ifEmpty { null }, m.groupValues[2].trim()) }
        TYPE.matchEntire(s)?.let { return Intent.TypeOut(it.groupValues[1].trim()) }
        s = TRAILING.replace(s, "").ifEmpty { s }

        fun has(r: Regex) = r.matches(s)
        when {
            has(STOP) -> return Intent.Stop
            has(DOING) -> return Intent.WhatAreYouDoing
            has(CARRY_ON) -> return Intent.CarryOn
            has(REPEAT) -> return Intent.Repeat
            has(HEAR) -> return Intent.CanYouHear
            has(WRONG) -> return Intent.ThatWasWrong
            has(READ) -> return Intent.ReadScreen
            has(CAN_DO) -> return Intent.WhatCanIDo
            has(SCAM) -> return Intent.ScamCheck
            has(SAVED) -> return Intent.WhatDidISave
            has(WHO) -> return Intent.WhoToCheckOn
            has(SHOW) -> return Intent.RadioShow
            has(MISSED) -> return Intent.WhatDidIMiss
            has(MESSAGES) -> return Intent.ReadMessages
            has(ANSWER) -> return Intent.AnswerCall
            has(HANG_UP) -> return Intent.HangUp
            has(LEARN) -> return Intent.LearnMyVoice
            has(CANT_SEE) -> return Intent.VoiceOnly(true)
            has(THAT) -> return Intent.PressThat
            has(SPELL) -> return Intent.Spell
            has(MEMORY) -> return Intent.WhatDoYouRemember
            has(FORGET_ALL) -> return Intent.ForgetEverything
            has(TIME) -> return Intent.WhatTime
            has(BATTERY) -> return Intent.Battery
            has(HELP) -> return Intent.Help
            has(PACE) -> return Intent.HowFast
            has(VOICE) -> return Intent.ChangeVoice
            has(FASTER) -> return Intent.SpeakFaster(true)
            has(SLOWER) -> return Intent.SpeakFaster(false)
            has(WATCH_ON) -> return Intent.WatchWithMe(true)
            has(WATCH_OFF) -> return Intent.WatchWithMe(false)
            has(BACK) -> return Intent.Press(SystemKey.BACK)
            has(HOME) -> return Intent.Press(SystemKey.HOME)
            has(RECENTS) -> return Intent.Press(SystemKey.RECENTS)
            has(NOTIFICATIONS) -> return Intent.Press(SystemKey.NOTIFICATIONS)
            has(FACT) -> return Intent.FactCheck(null)
        }
        VOICE_ONLY.matchEntire(s)?.let { m -> return Intent.VoiceOnly(m.groupValues.drop(1).first { it.isNotEmpty() }.lowercase() !in setOf("off", "stop")) }
        MOVE.matchEntire(s)?.let { m ->
            val way = m.groupValues.drop(1).first { it.isNotEmpty() }.lowercase()
            return Intent.Move(when (way) { "next" -> 1; "previous" -> -1; else -> 0 }, bare = m.groupValues[2].isNotEmpty())
        }
        SCROLL.matchEntire(s)?.let { m ->
            val way = m.groupValues[1].lowercase()
            val item = m.groupValues[2].lowercase()
            return Intent.Scroll(
                when {
                    way.isNotEmpty() -> Direction.valueOf(way.uppercase())
                    item == "previous" || item == "last" -> Direction.UP
                    else -> Direction.DOWN
                },
            )
        }
        UNREAD.matchEntire(s)?.let { m -> return Intent.Unread(m.groupValues.drop(1).firstOrNull { it.isNotEmpty() }?.lowercase()?.takeUnless { it == "messages" || it == "sms" }) }
        AGENDA.matchEntire(s)?.let { m -> return Intent.Agenda(m.groupValues.drop(1).firstOrNull { it.isNotEmpty() }?.lowercase()?.removePrefix("this ") ?: "today") }
        MUSIC.matchEntire(s)?.let { m -> return Intent.PlayMusic(when (m.groupValues.drop(1).first { it.isNotEmpty() }.lowercase()) { "pause", "stop" -> "pause"; "resume", "play", "unpause" -> "play"; "next", "skip" -> "next"; "previous", "last" -> "previous"; else -> "what" }) }
        TORCH.matchEntire(s)?.let { m -> return Intent.Torch(m.groupValues.drop(1).first { it.isNotEmpty() }.equals("on", true)) }
        VOLUME.matchEntire(s)?.takeIf { " " in s || "er" in s }?.let { m -> return Intent.Volume(m.groupValues[1].lowercase() in setOf("up", "louder")) }
        TIMER.matchEntire(s)?.let { m ->
            val (n, unit) = m.groupValues.drop(1).filter { it.isNotEmpty() }
            val each = when (unit.lowercase()) { "second" -> 1; "minute" -> 60; else -> 3600 }
            val count = NUMBERS[n.lowercase()] ?: n.toInt()
            // Android's own limit for a timer is a day.
            if (count * each in 1..86_400) return Intent.Timer(count * each)
        }
        ALARM.matchEntire(s)?.let { m -> m.groupValues.drop(1).first { it.isNotBlank() }.trim().let { t -> if (WhenParser.looksLikeTime(t) || WhenParser.looksLikeTime("at $t")) return Intent.Alarm(if (WhenParser.looksLikeTime(t)) t else "at $t") } }
        SAVE.matchEntire(s)?.let { m -> return Intent.Save(m.groupValues.drop(1).firstOrNull { it.isNotBlank() }) }
        TOUCH.matchEntire(s)?.let { m ->
            val n = when (val c = m.groupValues[2].lowercase()) { "" -> 1; "two", "other" -> 2; "three" -> 3; "four" -> 4; else -> c.toInt() }
            val unit = when (m.groupValues[3].lowercase()) { "day" -> 1; "week" -> 7; else -> 30 }
            if (n > 0 && !PRONOUN.matches(m.groupValues[1])) return Intent.KeepInTouch(m.groupValues[1].trim(), n * unit)
        }
        REMIND_WHEN.matchEntire(s)?.let { m ->
            val day = m.groupValues[1].trim()
            if (WhenParser.looksLikeTime(day)) {
                // "Remind me tomorrow to take my medicine at 8pm": the hour came last.
                val (about, hour) = splitTime(m.groupValues[2].trim()) ?: return Intent.Remind(m.groupValues[2].trim(), day)
                return if (AT.containsMatchIn(hour) && WhenParser.looksLikeTime("$day $hour")) Intent.Remind(about, "$day $hour") else Intent.Remind(m.groupValues[2].trim(), day)
            }
        }
        REMEMBER.matchEntire(s)?.let { m -> return Intent.Remember(m.groupValues.drop(1).first { it.isNotBlank() }.trim()) }
        FORGET.matchEntire(s)?.let { m -> return Intent.CancelReminder(m.groupValues.drop(1).first { it.isNotBlank() }.trim()) }
        remindTo(s)?.let { return it }
        FORGET_FACT.matchEntire(s)?.let { return Intent.Forget(it.groupValues[1].trim()) }
        TEACH.matchEntire(s)?.let { return Intent.Teach(it.groupValues[1].trim()) }
        FACT_ABOUT.matchEntire(s)?.let { return Intent.FactCheck(it.groupValues[1].trim()) }
        if (COMPOUND.containsMatchIn(s)) return Intent.Task(full)
        FIND_IN.matchEntire(s)?.let { m ->
            val (where1, what1, verb, what2, where2) = m.destructured
            return Intent.Find(what1.ifEmpty { what2 }.trim(), where1.ifEmpty { where2 }.lowercase(), verb.equals("play", true))
        }
        WAY.matchEntire(s)?.let { return Intent.Directions(it.groupValues[1].trim()) }
        FIND.matchEntire(s)?.let { return Intent.Find(it.groupValues[1].trim(), if (s.startsWith("google", true)) "google" else null) }
        // Who, but not what. They are asked for the words.
        MESSAGE_TO.matchEntire(s)?.let { m -> message(m.groupValues[1], m.groupValues[2], m.groupValues[3], "")?.let { return it } }
        VOICE_NOTE.matchEntire(s)?.let { m -> m.groupValues.drop(1).first { it.isNotBlank() }.trim().takeUnless { it.equals("me", true) || PRONOUN.matches(it) || " and " in it }?.let { return Intent.VoiceNote(it) } }
        CHECK_ON.matchEntire(s)?.let { return Intent.CheckOn(it.groupValues[1].trim()) }
        CALL.matchEntire(s)?.takeIf { !PRONOUN.matches(it.groupValues[1]) }?.let { return Intent.Call(it.groupValues[1].trim()) }
        OPEN.matchEntire(s)?.let { return Intent.OpenApp(it.groupValues[1].trim()) }
        TAP.matchEntire(s)?.let { return Intent.TapOn(it.groupValues[1].trim()) }
        if (RECALL.matches(s)) return Intent.Recall(full)
        return Intent.Task(full)
    }

    private fun message(verb: String, who: String, on: String, text: String): Intent? {
        val name = who.trim()
        // "Tell me that…" is a question, and "text my friends" needs thought.
        if (name.isEmpty() || name.equals("me", true) || PRONOUN.matches(name) || " and " in name) return null
        val app = when {
            on.equals("whatsapp", true) || verb.equals("whatsapp", true) -> MessageApp.WHATSAPP
            on.equals("sms", true) || verb.equals("sms", true) || verb.equals("text", true) -> MessageApp.SMS
            else -> null
        }
        return Intent.Message(name, text.trim(), app)
    }

    /** The last word that starts a real time wins: "remind me to look in the oven in 20 minutes". */
    private fun remindTo(s: String): Intent.Remind? {
        if (!REMIND_TO.matches(s)) return null
        val body = s.substring(s.indexOf("me ", ignoreCase = true) + 3).replaceFirst(Regex("^(?:to|about|that) ", RegexOption.IGNORE_CASE), "")
        return splitTime(body)?.let { (about, time) -> Intent.Remind(about, time) }
    }

    private fun splitTime(s: String): Pair<String, String>? {
        val words = s.split(' ')
        for (i in 1 until words.size) {
            val tail = words.drop(i).joinToString(" ")
            if (WhenParser.looksLikeTime(tail)) return words.take(i).joinToString(" ") to tail
        }
        return null
    }
}

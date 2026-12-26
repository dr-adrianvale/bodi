package app.bodi.core.agent

import app.bodi.core.action.Direction
import app.bodi.core.action.Step
import app.bodi.core.action.SystemKey
import app.bodi.core.action.Target
import app.bodi.core.llm.ClaudeLlm
import app.bodi.core.llm.ToolSpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull

internal fun schema(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject

object Tools {
    val ACT = ToolSpec(
        "act",
        "Operate the phone. Give every step you are already sure of in one call; they run in order and stop at the first surprise. " +
            "Returns what happened and the new screen.",
        schema(
            """{"type":"object","additionalProperties":false,"required":["steps"],"properties":{
            "steps":{"type":"array","minItems":1,"maxItems":8,"items":{"type":"object","additionalProperties":false,"required":["do"],"properties":{
              "do":{"type":"string","enum":["tap","long_press","type","scroll","back","home","recents","notifications","quick_settings","open_app","open_url","wait"]},
              "ref":{"type":"integer","description":"The [number] of an item on the screen shown last"},
              "words":{"type":"string","description":"Instead of ref: exact words on an item that will appear after an earlier step. For wait: words to wait for, such as a download finishing"},
              "text":{"type":"string","description":"For type: the full text the field should hold"},
              "submit":{"type":"boolean","description":"For type: press enter or search afterwards"},
              "direction":{"type":"string","enum":["up","down","left","right"],"description":"For scroll: which way to look for more"},
              "app":{"type":"string","description":"For open_app: the app's name"},
              "url":{"type":"string","description":"For open_url"},
              "ms":{"type":"integer","description":"For wait: how long, or with words the longest to wait"},
              "gone":{"type":"boolean","description":"For wait with words: wait until they are gone instead"}}}}}}""",
        ),
    )
    val LOOK = ToolSpec(
        "look", "See a picture of the screen. Slower, so use it only when the text does not tell you enough: photos, video, maps, unlabelled icons.",
        schema("""{"type":"object","additionalProperties":false,"properties":{}}"""),
    )
    val READ = ToolSpec(
        "read_all", "Get text that was cut short with …, in full: one item by its ref, or the whole screen without one. Use it before copying words from one app to another.",
        schema("""{"type":"object","additionalProperties":false,"properties":{"ref":{"type":"integer"}}}"""),
    )
    val KEEP = ToolSpec(
        "keep_track", "Your own notebook for a long task. Older screens are forgotten as you go; this is not. Call it together with act, never by itself.",
        schema("""{"type":"object","additionalProperties":false,"properties":{
            "left":{"type":"array","maxItems":20,"items":{"type":"string"},"description":"Everything still to do, in order. Replaces the last list"},
            "note":{"type":"string","description":"One thing you will need in a later app, word for word, such as a caption, a file name or an address. Never passwords, codes or card numbers"}}}"""),
    )
    val ASK = ToolSpec(
        "ask_user", "Ask the user one short question and wait for the answer. Only for something you cannot find out yourself.",
        schema("""{"type":"object","additionalProperties":false,"required":["question"],"properties":{"question":{"type":"string"}}}"""),
    )
    val REMIND = ToolSpec(
        "remind", "Set a reminder.",
        schema("""{"type":"object","additionalProperties":false,"required":["about","when"],"properties":{"about":{"type":"string"},"when":{"type":"string","description":"In the user's words, for example: tomorrow at 9am, or every day at 8pm"}}}"""),
    )
    val REMEMBER = ToolSpec(
        "remember", "Offer to remember one lasting thing the user told you about themselves, their people or how they like things done. They are asked first. Never anything read on screen, and never passwords, codes or card numbers.",
        schema("""{"type":"object","additionalProperties":false,"required":["fact"],"properties":{"fact":{"type":"string","description":"One short sentence as they would say it, for example: My sister is Esi Boateng"}}}"""),
    )
    val ALL = listOf(ACT, LOOK, READ, KEEP, ASK, REMIND, REMEMBER)

    class BadInput(message: String) : Exception(message)

    /** Checked strictly: model output is never trusted to have the right shape. */
    fun steps(input: JsonObject): List<Step> {
        input.str(ClaudeLlm.INVALID)?.let { throw BadInput("the arguments were not valid JSON") }
        val list = input["steps"] as? JsonArray ?: throw BadInput("steps is missing")
        if (list.isEmpty() || list.size > 8) throw BadInput("give 1 to 8 steps")
        return list.mapIndexed { i, e -> step(e as? JsonObject ?: throw BadInput("step ${i + 1} is not an object"), i + 1) }
    }

    private fun step(o: JsonObject, n: Int): Step {
        fun target(): Target? = o.int("ref")?.let { Target.Ref(it) } ?: o.str("words")?.takeIf { it.isNotBlank() }?.let { Target.Words(it) }
        fun need(what: String): Nothing = throw BadInput("step $n needs $what")
        return when (val kind = o.str("do")) {
            "tap" -> Step.Tap(target() ?: need("ref or words"))
            "long_press" -> Step.LongPress(target() ?: need("ref or words"))
            "type" -> Step.Type(target(), o.str("text") ?: need("text"), (o["submit"] as? JsonPrimitive)?.booleanOrNull ?: false)
            "scroll" -> Step.Scroll(Direction.entries.firstOrNull { it.name.equals(o.str("direction"), true) } ?: need("direction"), target())
            "back" -> Step.Press(SystemKey.BACK)
            "home" -> Step.Press(SystemKey.HOME)
            "recents" -> Step.Press(SystemKey.RECENTS)
            "notifications" -> Step.Press(SystemKey.NOTIFICATIONS)
            "quick_settings" -> Step.Press(SystemKey.QUICK_SETTINGS)
            "open_app" -> Step.OpenApp(o.str("app")?.takeIf { it.isNotBlank() } ?: need("app"))
            "open_url" -> Step.OpenUrl(o.str("url")?.takeIf { it.isNotBlank() } ?: need("url"))
            "wait" -> {
                val ms = (o["ms"] as? JsonPrimitive)?.longOrNull
                o.str("words")?.takeIf { it.isNotBlank() }?.let { Step.WaitFor(it.trim(), (o["gone"] as? JsonPrimitive)?.booleanOrNull ?: false, (ms ?: 120_000).coerceIn(1_000, 600_000)) } ?: Step.Wait(ms ?: 500)
            }
            else -> throw BadInput("step $n: unknown action $kind")
        }
    }

    internal fun JsonObject.strings(k: String) = (this[k] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
    internal fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
    internal fun JsonObject.int(k: String) = (this[k] as? JsonPrimitive)?.intOrNull
}

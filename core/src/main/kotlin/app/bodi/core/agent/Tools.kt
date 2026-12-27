package app.bodi.core.agent

import app.bodi.core.action.Direction
import app.bodi.core.action.Step
import app.bodi.core.action.SystemKey
import app.bodi.core.action.Target
import app.bodi.core.claims.Web
import app.bodi.core.llm.ClaudeLlm
import app.bodi.core.llm.ToolSpec
import app.bodi.core.screen.Board
import app.bodi.core.screen.Bounds
import app.bodi.core.screen.Place
import app.bodi.core.screen.ScreenSnapshot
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
            "Returns what each step did and the new screen. Check that before going on: a step can land on the wrong thing or do nothing.",
        schema(
            """{"type":"object","additionalProperties":false,"required":["steps"],"properties":{
            "steps":{"type":"array","minItems":1,"maxItems":8,"items":{"type":"object","additionalProperties":false,"required":["do"],"properties":{
              "do":{"type":"string","enum":["tap","long_press","double_tap","swipe","drag","type","scroll","back","home","recents","notifications","quick_settings","open_app","open_url","wait","wait_change"]},
              "ref":{"type":"integer","description":"The [number] of an item on the screen shown last"},
              "x":{"type":"integer","description":"Instead of ref, for something seen in a picture from look: how far across it is, 0 to 1000. Needs y and what"},
              "y":{"type":"integer","description":"How far down it is, 0 to 1000"},
              "what":{"type":"string","description":"With x and y: what is at that spot, honestly and in a few words, for example: heart under the photo"},
              "square":{"type":"string","description":"Instead of ref, on a board you have given look: a square by its name, such as e2"},
              "to_square":{"type":"string","description":"For drag: the square to end on"},
              "to_x":{"type":"integer","description":"For swipe and drag: where to end, 0 to 1000"},
              "to_y":{"type":"integer"},
              "words":{"type":"string","description":"Instead of ref: exact words on the screen, also plain text without a number, or on an item that will appear after an earlier step. For wait: words to wait for, such as a download finishing"},
              "text":{"type":"string","description":"For type: the full text the field should hold"},
              "submit":{"type":"boolean","description":"For type: press enter or search afterwards"},
              "direction":{"type":"string","enum":["up","down","left","right"],"description":"For scroll: which way to look for more. For swipe: which way the finger moves"},
              "app":{"type":"string","description":"For open_app: the app's name"},
              "url":{"type":"string","description":"For open_url"},
              "ms":{"type":"integer","description":"For wait: how long, or with words the longest to wait. For wait_change, which waits until the picture looks different, such as the other player's move: the longest to wait. For long_press: how long to hold, if longer than usual"},
              "add":{"type":"boolean","description":"For type: put it after what the field already holds"},
              "gone":{"type":"boolean","description":"For wait with words: wait until they are gone instead"}}}}}}""",
        ),
    )
    val LOOK = ToolSpec(
        "look", "See a picture of the screen, with the numbers of things you can press drawn on it. Slower, so use it only when the text does not tell you enough: photos, stickers, video, maps, buttons without names, apps that describe little.",
        schema("""{"type":"object","additionalProperties":false,"properties":{"x":{"type":"integer","description":"With y: see the part around this place larger, 0 to 1000"},"y":{"type":"integer"},
            "question":{"type":"string","description":"Something hard to make out or work out from a picture, such as where every piece stands and what the best move is, or tiny writing. A sharper pair of eyes studies it, which takes a few seconds more"},
            "board":{"type":"object","description":"Where a game board is, from its outside edges, 0 to 1000 of the screen. Its squares are then drawn with their names. If the lines don't fit, give it again","required":["left","top","right","bottom"],"properties":{
              "left":{"type":"integer"},"top":{"type":"integer"},"right":{"type":"integer"},"bottom":{"type":"integer"},"columns":{"type":"integer","description":"8 unless given"},"rows":{"type":"integer","description":"8 unless given"},
              "turned":{"type":"boolean","description":"Black is at the bottom"}}}}}"""),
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
    /** How to do what people do with their fingers. Part of every set of instructions. */
    const val FINGERS = "Using your eyes and fingers. When something is not in the text, it may still be on the screen: look, then press it by its number or by x and y. Never tell them you can't see or press something until you have looked. " +
        "If a press changed nothing or landed wrong, look again and try another way: hold it, press the words or picture itself, go back, or scroll. " +
        "To react to a message, long_press it, then press the emoji in the popup that opens, or its plus for more. If the message is only selected and no emoji is shown, look. " +
        "For a sticker, GIF or emoji, open the chat, press the smiley or sticker button by the message box, choose the stickers tab, look, and press the one that fits; if there are many, search or scroll. Pressing a sticker sends it. " +
        "Some apps, such as Snapchat, are mostly pictures: look after each move. Chats there are to the left of the camera, so swipe right to reach them."

    const val GAMES = "Games. You can play them, with the user or for them. For chess use the chess tool: it sees the board, knows the rules and moves the pieces, so never press chess squares yourself. " +
        "For draughts, noughts and crosses or any other game on squares, look first, give look the board's edges once, check the drawn lines fit, then use square names: tap one and then the other in one act call, or drag. " +
        "If you don't know a game's rules, call web for them before the first move. Use look with a question when it is hard to see. After your move, if it is the other side's turn, use wait_change, then go on by yourself until the game ends or they stop you. Tell them each move in a few words. " +
        "Card, word, tile and puzzle games work the same way with x and y. In a game that needs split-second reactions you are too slow, so say so and offer what you can do. Never spend money or watch adverts for rewards unless they ask. If they are playing a real person online, say once that the game may not allow help."

    val CHESS = ToolSpec(
        "chess", "Play chess on the board that is on the screen, in any app. It finds the pieces, only makes legal moves, picks a strong one if you give none, moves the piece and checks that it moved. Open the game first. Returns at once; the moves are told to you as they are made.",
        schema("""{"type":"object","additionalProperties":false,"properties":{"move":{"type":"string","description":"The move they want, as they said it, such as knight f3 or e4. Leave out to choose the best"},"keep_playing":{"type":"boolean","description":"Go on answering the other side until the game ends or they say stop"},"stop":{"type":"boolean"}}}"""),
    )

    val ALL = listOf(ACT, LOOK, CHESS, Web.TOOL, READ, KEEP, ASK, REMIND, REMEMBER)

    class BadInput(message: String) : Exception(message)

    /** Checked strictly: model output is never trusted to have the right shape. */
    fun steps(input: JsonObject, board: Board? = null): List<Step> {
        input.str(ClaudeLlm.INVALID)?.let { throw BadInput("the arguments were not valid JSON") }
        val list = input["steps"] as? JsonArray ?: throw BadInput("steps is missing")
        if (list.isEmpty() || list.size > 8) throw BadInput("give 1 to 8 steps")
        return list.mapIndexed { i, e -> step(e as? JsonObject ?: throw BadInput("step ${i + 1} is not an object"), i + 1, board) }
    }

    /** The board it described, or null if it described none. */
    fun board(input: JsonObject): Board? {
        val o = input["board"] as? JsonObject ?: return null
        fun edge(k: String) = o.int(k) ?: throw BadInput("the board needs $k")
        return Board(edge("left"), edge("top"), edge("right"), edge("bottom"), o.int("columns") ?: 8, o.int("rows") ?: 8, (o["turned"] as? JsonPrimitive)?.booleanOrNull ?: false).also { b -> b.problem?.let { throw BadInput(it) } }
    }

    /** Where to look closer, if it said. */
    fun part(input: JsonObject, s: ScreenSnapshot): Bounds? = input.int("x")?.let { x -> input.int("y")?.let { y -> Place.around(Place.x(x, s), Place.y(y, s), s) } }

    private fun step(o: JsonObject, n: Int, board: Board?): Step {
        fun need(what: String): Nothing = throw BadInput("step $n needs $what")
        fun place(k: String) = o.int(k)?.also { if (it !in 0..1000) throw BadInput("step $n: $k goes from 0 to 1000") }
        fun square(k: String): Target.Spot? {
            val name = o.str(k)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val (x, y) = (board ?: throw BadInput("step $n: give look the board's edges first, then squares have names")).middle(name) ?: throw BadInput("step $n: this board has no square $name")
            return Target.Spot(x, y, o.str("what")?.trim()?.ifEmpty { null } ?: "square $name", square = true)
        }
        fun spot(): Target? {
            square("square")?.let { return it }
            val x = place("x") ?: return null
            return Target.Spot(x, place("y") ?: need("y as well as x"), o.str("what")?.trim()?.takeIf { it.isNotEmpty() } ?: need("what, saying what is at that spot"))
        }
        fun target(): Target? = o.int("ref")?.let { Target.Ref(it) } ?: o.str("words")?.takeIf { it.isNotBlank() }?.let { Target.Words(it) } ?: spot()
        fun direction() = Direction.entries.firstOrNull { it.name.equals(o.str("direction"), true) }
        return when (val kind = o.str("do")) {
            "tap" -> Step.Tap(target() ?: need("ref, words, or x and y"))
            "long_press" -> Step.LongPress(target() ?: need("ref, words, or x and y"), (o["ms"] as? JsonPrimitive)?.longOrNull?.coerceIn(0, 30_000) ?: 0)
            "double_tap" -> Step.DoubleTap(target() ?: need("ref, words, or x and y"))
            "swipe", "drag" -> {
                val to = square("to_square") ?: place("to_x")?.let { x -> Target.Spot(x, place("to_y") ?: need("to_y as well as to_x"), o.str("what").orEmpty()) }
                Step.Swipe(target() ?: need("ref, words, or x and y to start from"), to, if (to == null) direction() ?: need("to_x and to_y, or a direction") else null, hold = kind == "drag")
            }
            "type" -> Step.Type(target(), o.str("text") ?: need("text"), (o["submit"] as? JsonPrimitive)?.booleanOrNull ?: false, add = (o["add"] as? JsonPrimitive)?.booleanOrNull ?: false)
            "scroll" -> Step.Scroll(direction() ?: need("direction"), target().takeIf { it !is Target.Spot })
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
            "wait_change" -> Step.WaitChange(((o["ms"] as? JsonPrimitive)?.longOrNull ?: 20_000).coerceIn(1_000, 60_000), board)
            else -> throw BadInput("step $n: unknown action $kind")
        }
    }

    internal fun JsonObject.strings(k: String) = (this[k] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
    internal fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
    internal fun JsonObject.int(k: String) = (this[k] as? JsonPrimitive)?.intOrNull
}

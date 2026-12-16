// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import android.content.Context
import android.text.Layout.Alignment.ALIGN_CENTER
import android.text.StaticLayout
import android.text.TextPaint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import android.graphics.Bitmap
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import xyz.goosegba.arc.core.datastore.SettingsStore
import xyz.goosegba.arc.core.model.SettingKeys
import kotlin.math.roundToInt

/** Owned by the current GameRuntime only. */
internal class LiveTranslationState {
    var enabled by mutableStateOf(false)
        private set
    var translated by mutableStateOf(false)
        private set
    // Holding the translation control may open a session, but cannot read any frames.
    var preparing by mutableStateOf<Pair<String, String>?>(null)
    val gate = Mutex()
    var session by mutableStateOf<OfflineModel.Session?>(null)
        private set

    suspend fun useWhileResumed(active: OfflineModel.Session) {
        session = active
        try {
            awaitCancellation()
        } finally {
            if (session === active) session = null
        }
    }

    fun toggle() {
        enabled = !enabled
        translated = enabled
    }

    fun compare(showTranslation: Boolean) { translated = enabled && showTranslation }
}

internal data class Reading @JvmOverloads constructor(
    val region: LiveRegion, val colors: LiveInk, val text: String, val image: AssistImage,
    val seenNanos: Long = System.nanoTime(),
)
internal data class Replacement(val reading: Reading, val translation: String)

private class FrameReader(
    private val context: Context,
    private val runtime: GameRuntime,
    private val dual: Boolean,
    private val source: String,
    private val visible: Set<NdsScreen>,
) {
    private var buffer = IntArray(0)
    private var previous = emptyMap<LiveRegion, List<TileAt>>()
    private var frames = emptyMap<LiveRegion, AssistImage>()
    private var parts = emptyList<LiveRegion>()

    private fun reset(): List<TileAt> {
        frames = emptyMap()
        previous = emptyMap()
        return emptyList()
    }

    suspend fun read(): List<TileAt>? = withContext(frameWorker) {
        if (runtime.isPaused || runtime.state.value != RuntimeState.Running) return@withContext reset()
        val (width, height) = runtime.frameSize() ?: return@withContext reset()
        if (width !in 1..1024 || height !in 1..1024) return@withContext reset()
        if (buffer.size != width * height) buffer = IntArray(width * height)
        val (w, h) = runtime.copyFrame(buffer) ?: return@withContext reset()
        if (parts.isEmpty() || !parts.first().fits(w, h)) {
            parts = LiveRegion.split(w, h, dual).filter { it.screen == null || it.screen in visible }
        }
        if (parts.isEmpty()) return@withContext reset()
        if (parts.all { part -> frames[part]?.let { part.unchanged(it, buffer, w) } == true }) {
            return@withContext null // no new pixels, no duplicate OCR or downstream event
        }
        // Start the quiet interval at the captured pixels, before any OCR or translation.
        val captured = System.nanoTime()
        val current = mutableMapOf<LiveRegion, AssistImage>()
        previous = parts.associateWith { part ->
            ensureActive()
            val old = frames[part]
            if (old != null && part.unchanged(old, buffer, w)) {
                current[part] = old
                return@associateWith previous.getValue(part)
            }
            val r = part.crop
            val image = AssistImage(r.width, r.height, AssistRegion.crop(buffer, w, h, r))
            current[part] = image
            textBlocks(context, image, source).map { (local, decoded) ->
                ensureActive()
                val block = part.subregion(local)
                // A scrolling dialogue can move intact. Match the pixels, then relocate its ink.
                val cached = previous[part]?.firstOrNull { block.unchanged(it.tile.image, buffer, w) }
                if (cached != null) return@map TileAt(block, cached.tile)
                val img = if (block == part) image else AssistImage(local.width, local.height,
                    AssistRegion.crop(image.argb, image.width, image.height, local))
                val prepared = if (decoded == null) GlyphReader.compactMask(img, source) else null
                val text = decoded ?: prepared?.let { GlyphReader.compact(it, source) }
                TileAt(block, TextTile(img, text, captured, prepared))
            }
        }
        frames = current
        previous.values.flatten()
    }
}

// Initialise line splitting and term tables on the existing background
// preparation worker. Never send text to a model just to warm a rule.
internal fun prepareLineRules() {
    NumericField.Companion
    CalendarField
    DialogueClock
    DialogueMeasure
    TranslationEcho
    SceneTerms
}

// Treat tightly filled, unpunctuated all-caps paragraphs separately from
// captions and lists. Only bridge physically plausible wraps. A paragraph
// break, distinct panel, speaker or explicit menu row always wins.
private val newClause = Regex("""^(?:I|WE|HE|SHE|THEY|YOU|THEN|NOW|AFTERWARDS|MEANWHILE|IF|ONCE|WHEN|BEFORE|UNLESS|PLEASE|A|AN|OF COURSE|FOR A|AT LAST|EVERY (?:DAY|MORNING|EVENING|NIGHT)|THE NEXT (?:MORNING|DAY|WEEK|YEAR)|DO YOU|DID YOU|WILL YOU|CAN YOU)(?: |$)""")
private val commandStart = Regex("""^(?:ASK|TALK|SHOW|RETURN|BRING|GIVE|CHOOSE|TAKE|USE|OPEN|CLOSE|CHECK|SEARCH|FIND|SAVE|LOAD|SELECT|PRESS|TAP|TURN|GO|REPEAT|BUY|SELL|DELIVER|EQUIP|MOVE|REMOVE|SET|GET|HIDE|STAY|WALK|RUN|WAIT|READ|STOP|LEAVE|FOLLOW|MEET|CROSS|ENTER|INSPECT|PICK UP|WATCH FOR|HOLD|SIGN UP|VIEW) """)

private fun flowingProse(lines: List<String>): Int {
    if (lines.size < 4 || lines.any { row -> row.length < 14 || row.any { it != ' ' && it !in 'A'..'Z' } }) return 0
    if (lines.count { commandStart.containsMatchIn(it) } * 2 >= lines.size) return 0
    return lines.maxOf { it.length }
}

// OCR lines may be soft wraps within one dialogue box. Do not cross an explicit
// sentence break, a new speaker, a blank row, a menu term or a screen boundary.
// Long Chinese panels often put independent clauses on successive rows.
// A comma alone does not prove independence. Preserve short fragments,
// quotation spans, lists and common dependent pairs as one model request.
private val dependentStart = Regex("^(如果|假如|只要|由于|由於|因为|因為|虽然|雖然|无论|無論|不管|即使|除非|当|當|一旦|为了|為了|倘若|既然|随着|隨著|要是|等到|只有|尽管|儘管|与其|與其|不但|不仅|不僅|每当|每當|越|直到)")
private val dependentTail = Regex("^(就|才|却|卻|所以|还是|還是|但是|但|也|而|那么|那麼|便|否则|否則|以及|并|並|可以|则|則|和|又|越|都|再|将|將|又或者|或者|或是|与|與)")

internal fun separateChineseClauses(left: String, right: String): Boolean {
    if (!left.endsWith('，') || left.length < 11 || right.length < 10 ||
        left.any { it in "、：:“‘「『（(" } || right.any { it in "、”’」』）)" }) return false
    if (dependentStart.containsMatchIn(left) || dependentTail.containsMatchIn(right) ||
        left.endsWith("说，") || left.endsWith("說，") || left.endsWith("写着，") || left.endsWith("寫著，")) return false
    return left.count { it in '\u3400'..'\u9fff' } >= 10 && right.count { it in '\u3400'..'\u9fff' } >= 9
}

private val honorific = Regex("""(?i)\b(?:mr|mrs|ms|dr|prof)\.$""")
private val numberLabel = Regex("""(?i)\bno\.$""")
private val labelValue = Regex("""^[0-9]{1,4}\b""")

// A menu, quest list or full page can mix labels and sentences. A stop on
// the *next* row is weak evidence of a wrap when the page has many short rows.
private fun shortRows(lines: List<String>): Boolean =
    lines.count { it.isNotBlank() } >= 4 && lines.count { it.isNotEmpty() && it.last() in rowStops } >= 2
private val rowStops = setOf('。', '！', '？', '!', '?', '.', '」', '』', '”')
private val jaContinuation = Regex("(?:[はがをとのにでへも]|から|ので|なら|けれど|ながら|まで)$")
private val koContinuation = Regex("(?:[은는이가을를의에와과]|에서|에게|지만|면서|거나|하고|하면|까지)$")

private val japaneseTerminal = Regex("(?:でした|です|ました|ます|ません|ください|ましょう)[よね]?$")
private val koreanTerminal = Regex("(?:습니다|입니다|합니다|세요|어요|아요|해요|이에요|예요|네요)$")
private val chineseQuestion = Regex("^(?:你|您|我|他|她|它|谁|誰|为什么|為什麼|哪|是否|怎么|怎麼)")

// A question may be the only punctuated line on a page. A complete
// preceding statement must not be turned into part of that question.
internal fun separateQuestion(left: String, right: String, language: String): Boolean {
    if (right.lastOrNull() !in listOf('?', '？') || left.firstOrNull() in listOf('「', '『', '“')) return false
    return when (language) {
        "ja" -> japaneseTerminal.containsMatchIn(left) && !right.startsWith("か")
        "ko" -> koreanTerminal.containsMatchIn(left) && !right.startsWith("까")
        "zh-CN", "zh-TW" -> left.endsWith('了') && chineseQuestion.containsMatchIn(right) &&
            !dependentStart.containsMatchIn(left) && !dependentTail.containsMatchIn(right)
        else -> false
    }
}

private fun continuesDialogue(left: String, right: String, cjk: Boolean, english: Boolean, wrapped: Boolean,
                              listLanguage: String?): Boolean {
    if (english && left.endsWith('.') && !speakerStart.containsMatchIn(right)) {
        if (numberLabel.containsMatchIn(left) && labelValue.containsMatchIn(right)) return true
        if (honorific.containsMatchIn(left) && nameWord.matchAt(right, 0) != null &&
            !commandStart.containsMatchIn(right.uppercase())) return true
    }
    if (left.last() in ".!?…。！？:：;；」』”" || right.first() in "「『“¿¡•→—") return false
    if (english && speakerStart.containsMatchIn(right)) return false
    if (left.last() in ",，、") return true
    // Once a soft wrap is established, a short middle line need not repeat the
    // opening quote or contain another space. Explicit breaks still win above.
    if (cjk) {
        if (wrapped || left.first() in "「『“") return true
        if (right.last() !in "。！？!?」』”") return false
        if (listLanguage == null || left.length > 12) return true
        return when (listLanguage) {
            "ja" -> jaContinuation.containsMatchIn(left)
            "ko" -> koContinuation.containsMatchIn(left)
            else -> dependentStart.containsMatchIn(left) || dependentTail.containsMatchIn(right)
        }
    }
    if (english) {
        // A location can finish a statement just before another instruction.
        // Do not join it to the next sentence solely because it can also be a preposition.
        if (right.first().isUpperCase() && right.any(Char::isLowerCase) &&
            adverbEnd.containsMatchIn(left) && commandStart.containsMatchIn(right.uppercase())) return false
        // Capitalized demonstratives often begin an independent menu/dialogue
        // line. Do not attach them to the previous sentence as a relative clause.
        if (right.startsWith("That ") && !thatComplement.containsMatchIn(left) &&
            !wrapTail.containsMatchIn(left)) return false
        if (right.first().isUpperCase() && namePrefix.containsMatchIn(left + " ")) {
            // A verb can also end a complete sentence ("They asked for help").
            // Only extend across a new capitalized line for a plausible name.
            val name = nameWord.matchAt(right, 0)?.value?.lowercase()
            if (name != null && name != "an" && name !in notNames) return true
        }
        if (' ' in left && (wrapTail.containsMatchIn(left) || wrapHead.containsMatchIn(right) ||
                unfinishedClause.containsMatchIn(left) || right.first().isDigit())) return true
        if (nounSubject.matches(left) && predicate.containsMatchIn(right)) return true
    }
    return right.first().isLowerCase() && (wrapped || ' ' in left)
}

// A dependent clause has no independent meaning without its continuation.
// Require content after the conjunction and keep terminal punctuation above.
private val thatComplement = Regex("""(?i)\b(?:said|say|says|knew|know|knows|told me|heard|fear|think|thought|believe|hope|remember|sure|glad|warned us|so)$""")
private val nounSubject = Regex("""(?i)(?:the|an?|this|that|my|their|our|your)(?: [a-z'-]+){1,4}""")
private val predicate = Regex("""(?i)^(?:is|are|was|were|has|have|can|must|will|should|could|[a-z]+s (?:to|at|on|in|from|through|the|your|a)) """)
private val unfinishedClause = Regex("""(?i)^(?:if|unless|although|whenever|even if|as soon as) \S+ \S+""")
private val wrapTail = Regex("""(?i)\b(?:a|an|the|your|my|this|to|for|of|on|from|and|or|at|in|with|through|into|as|inside|outside|beneath|underneath|between|among|around|alongside|within|without|toward|towards|onto|near|behind|until|before|after|will|must|can|should)$""")
private val adverbEnd = Regex("""(?i)\b(?:inside|outside|behind|around|through|near|beneath|underneath)$""")
private val speakerStart = Regex("""^[A-Z][A-Za-z'-]{1,24}:""")
private const val replyHead = "(?:for|from|with|in|at|into|inside|outside|beneath|underneath|between|among|around|alongside|within|without|toward|towards|onto|on|under|below|over|above|behind|beside|beyond|near|along|through|across|because|until|since|after|before)"
private val wrapHead = Regex("""(?i)^(?:$replyHead|to|of|and|or|but|so|while|when|as|unless|that)\s+""")
private val replyPhrase = Regex("""(?i)^$replyHead\s+""")
private val conditionalHead = Regex("""(?i)^(?:when|if|unless|once)\b""")

// Test the start of the whole question, not just its final wrapped row. This
// boundary must also win over the forced wraps on densely filled pages.
private fun changesSpeaker(first: String, left: String, right: String): Boolean {
    if (!right.first().isUpperCase() || !left.last().isLetterOrDigit()) return false
    val nextQuestion = GameEnglish.opensQuestion(right)
    if (!nextQuestion && !GameEnglish.opensQuestion(first)) return false
    if (wrapTail.containsMatchIn(left) || GameEnglish.endsWithAuxiliary(left) ||
        unfinishedClause.containsMatchIn(left) || thatComplement.containsMatchIn(left)) return false
    if (nextQuestion) return true
    if (right.last() in "?？" || conditionalHead.containsMatchIn(right)) return false
    // "Can we wait / under the trees" still forms one question. A locative
    // after a wh-question can instead stand alone as the requested information.
    if (replyPhrase.containsMatchIn(right)) return GameEnglish.opensWhQuestion(first)
    return newClause.containsMatchIn(right.uppercase())
}

/** Proper names in compact English dialogue. Capitalization alone is insufficient
 * at a sentence boundary. Keep the exact spelling for possessives, subjects of
 * common dialogue verbs and direct objects of verbs addressing a person. */
private val nameWord = Regex("""\b[A-Z][a-zA-Z]{1,24}(?:[-'][A-Z][a-zA-Z]{1,18})?\b""")
private val nameSuffix = Regex("""(?i)^(?:'s\b| (?:lives|says|asks|wants|tells|gave|gives|said|went|has|is waiting|(?:is(?: not)?|isn't) (?:in|at)|joined|arrived)\b)""")
private val ofPrefix = Regex("""(?i)\bof $""")
private val nounPrefix = Regex("""(?i)\b(?:the|a|an|his|her|its|my|our|your|their|this|that|every|any) $""")
// A demonstrative in an ownership question is the subject, not an article
// before the owner. Keep actual determiners ("the King's ...") with the model.
private val ownerQuestion = Regex("""(?i)(?:^|[.!?]\s+)(?:is|was|are|were) (?:this|that|these|those) $""")
private val askingAbout = Regex("""(?i)^(?:(?:where|when|why|what|how|who) )?(?:has|had|can|could|did|does|will|would|should|is|was) $""")
private val namePrefix = Regex("""(?i)\b(?:ask|tell|meet|find|visit|help|defeat|beat|challenge|talk to|speak to|called|named|speak with|talk with|thank you,|thanks,|hi,|hello,|hey,)\s+$""")
private val notNames = setOf("it", "he", "she", "who", "that", "what", "here", "there", "where",
    "me", "him", "us", "them", "whom", "mine", "yours", "hers", "ours", "theirs",
    "myself", "yourself", "himself", "herself", "itself", "ourselves", "yourselves", "themselves",
    "anyone", "anybody", "everybody", "somebody", "each", "another", "both", "all",
    "this", "you", "they", "we", "how", "let", "when", "everyone", "someone", "nobody", "the",
    "your", "my", "our", "his", "her", "its", "their", "why", "one", "nothing", "everything",
    "out", "up", "off", "back", "later", "now", "again", "down", "away", "tomorrow", "today",
    "has", "have", "had", "am", "is", "are", "was", "were", "been", "be", "did", "does",
    "before", "after", "until", "during", "while", "with", "without", "through", "between",
    "under", "over", "inside", "outside", "for", "from", "in", "at", "on", "and", "but", "or",
    "level", "time", "item", "reward", "area", "quest", "mission", "warning", "hint", "note", "tip")
private val apostropheSpacing = Regex("""(?<=[A-Za-z]) *['’‘ʼ] *(?=[a-zA-Z])""")
private val modelMarker = Regex("""[\[(（【［]\s*(5[1-9]\d{2})\s*[\])）】］]""")
private val englishStop = Regex("""(?<=[.!?]) +(?=[A-Z])""")
// englishStop only matches before a capital letter. "No. 17" is already safe,
// while "No. Please wait." starts a new sentence after a negative answer.
private val abbreviation = Regex("""(?i)\b(?:mr|mrs|ms|dr|prof|st|[a-z])\.$""")
private val latinNameToken = Regex("""[A-Za-z]+(?:[-'][A-Za-z]+)*""")

internal suspend fun translateEnglish(
    text: String, dst: String, offline: suspend (String) -> String?,
): String? {
    val normalized = text.replace(apostropheSpacing, "'")
    val names = nameWord.findAll(normalized).filter {
        val before = normalized.substring(0, it.range.first)
        val after = normalized.substring(it.range.last + 1)
        val namedOwner = after.startsWith("'s ") && it.value.any(Char::isLowerCase) &&
            ownerQuestion.containsMatchIn(before)
        it.value.lowercase() !in notNames && (namedOwner || !nounPrefix.containsMatchIn(before)) &&
            // In an all-caps panel a complement of "of" can precede a verb
            // agreeing with the subject. Capitals alone are not a name cue.
            (!ofPrefix.containsMatchIn(before) || it.value.any(Char::isLowerCase) ||
                after.startsWith("'s", ignoreCase = true)) &&
            (nameSuffix.containsMatchIn(after) ||
            (askingAbout.matches(before) && it.value.any { ch -> ch.isLowerCase() } &&
                after.startsWith(' ') && after.getOrNull(1)?.isLowerCase() == true) ||
            namePrefix.containsMatchIn(before) ||
            (before.endsWith("with ", ignoreCase = true) && it.value.any { ch -> ch.isLowerCase() }) ||
            (before.isBlank() && after.startsWith(": ")))
    }.map { it.value }.toSet()
    suspend fun body(s: String): String? {
        if (dst == "zh-CN") GameEnglish.translate(s, names)?.let { return it }
        if (names.isEmpty()) return offline(s)
        val matches = nameWord.findAll(s).filter { it.value in names }.toList()
        if (matches.isEmpty() || matches.size > 8) return offline(s)
        // Keep the entire clause together when the model can carry numeric markers.
        val start = (5100..5900 step 10).firstOrNull { n -> matches.indices.none { (n + it).toString() in s } }
        if (start != null) {
            var masked = s
            for (i in matches.indices.reversed()) masked = masked.replaceRange(matches[i].range, "[${start + i}]")
            // The model may localize brackets. Normalize only IDs allocated to this
            // sentence, then require each exactly once before restoring the names.
            var rendered = modelMarker.replace(offline(masked).orEmpty()) {
                val id = it.groupValues[1].toInt()
                if (id - start in matches.indices) "[$id]" else it.value
            }
            var intact = true
            for ((i, m) in matches.withIndex()) {
                val marker = "[${start + i}]"
                if (rendered.indexOf(marker) < 0 || rendered.indexOf(marker) != rendered.lastIndexOf(marker)) {
                    intact = false
                    break
                }
                rendered = rendered.replace(marker, m.value)
            }
            if (intact && (!dst.startsWith("zh") || rendered.any { it in '\u3400'..'\u9fff' })) return rendered
        }
        val chinese = dst.startsWith("zh")
        // A name followed by 's may mean possession, "is" or "has". Known
        // labels were handled above. Never split an ambiguous suffix off its
        // subject, even on marker loss. Retry intact and check the actual names.
        if (chinese && matches.any { s.startsWith("'s ", it.range.last + 1, ignoreCase = true) }) {
            val expected = matches.groupingBy { it.value }.eachCount()
            return offline(s)?.takeIf { result ->
                result.any { it in '\u3400'..'\u9fff' } &&
                    latinNameToken.findAll(result).filter { it.value in expected }
                        .groupingBy { it.value }.eachCount() == expected
            }
        }
        // A lost marker requires another pass. Submit all surrounding fragments
        // together and only reassemble the sentence if every fragment survived.
        val pieces = coroutineScope {
            (0..matches.size).map { i ->
                async(start = CoroutineStart.UNDISPATCHED) {
                    val name = matches.getOrNull(i - 1)
                    val start = name?.let { it.range.last + 1 } ?: 0
                    val part = s.substring(start, matches.getOrNull(i)?.range?.first ?: s.length)
                    val body = if (part.any { it.isLetter() }) {
                        val tr = offline(part.trim())?.takeIf { it.isNotBlank() } ?: return@async null
                        (if (!chinese && part.startsWith(' ')) " " else "") + tr +
                            (if (!chinese && part.endsWith(' ')) " " else "")
                    } else part
                    name?.value.orEmpty() + body
                }
            }.awaitAll()
        }
        if (pieces.any { it == null }) return null
        return pieces.joinToString("")
    }
    suspend fun sentence(s: String): String? {
        // A leading voice label is not a grammatical subject. Keeping it out
        // of the decoder prevents marker loss and a second pass over the line.
        if (!dst.startsWith("zh")) return body(s)
        val label = speakerStart.find(s)?.value
        if (label == null || label.dropLast(1) !in names || s.getOrNull(label.length) != ' ')
            return body(s)
        val line = s.substring(label.length).trimStart()
        if (line.isEmpty()) return null
        val translated = body(line)?.takeIf { value -> value.any { it in '㐀'..'鿿' } } ?: return null
        return s.take(s.length - line.length) + translated
    }
    val parts = mutableListOf<String>()
    var pos = 0
    for (stop in englishStop.findAll(normalized)) {
        val s = normalized.substring(pos, stop.range.first)
        if (abbreviation.containsMatchIn(s)) continue
        parts.add(s)
        pos = stop.range.last + 1
    }
    if (parts.isEmpty()) return sentence(normalized)?.takeIf { it.isNotBlank() }
    parts.add(normalized.substring(pos))
    // Submit independent sentences in the same dispatcher turn. TranslationBatch
    // can share a native pass. Keep display order even when a local hit finishes first.
    val translated = coroutineScope {
        parts.map { async(start = CoroutineStart.UNDISPATCHED) { sentence(it) } }.awaitAll()
    }
    if (translated.any { it.isNullOrBlank() }) return null
    return translated.joinToString(if (dst.startsWith("zh") || dst == "ja") "" else " ")
}

// A group is one semantic unit. Preserve the original soft wraps whenever
// translation fails, and keep missing groups identifiable for manual fallback.
internal data class TranslationPart(
    val source: String, val language: String, val translated: String?, val separator: String = "\n",
)

internal fun List<TranslationPart>.renderTranslation(): String? {
    if (none { !it.translated.isNullOrBlank() }) return null
    return buildString {
        for ((i, part) in this@renderTranslation.withIndex()) {
            if (i > 0) append(part.separator)
            append(part.translated ?: part.source)
        }
    }
}

internal suspend fun translatePage(
    text: String, src: String, dst: String, offline: suspend (String) -> String?,
): String? {
    if (text.length <= 512) return translateLiveLines(text, src, dst, offline)
    return translatePageParts(text, src, dst, offline).renderTranslation()
}

// Manual selections can include more than one screen. Split on real rows,
// never mid-word or mid-name. The model and each OCR region keep their limits.
internal suspend fun translatePageParts(
    text: String, src: String, dst: String, offline: suspend (String) -> String?,
): List<TranslationPart> {
    if (text.length <= 512) return translateLineParts(text, src, dst, offline)
    val result = mutableListOf<TranslationPart>()
    var start = 0
    while (start < text.length) {
        val end = if (text.length - start <= 512) text.length else text.lastIndexOf('\n', start + 512)
        if (end <= start) return listOf(TranslationPart(text, src, null))
        result.addAll(translateLineParts(text.substring(start, end), src, dst, offline))
        start = end + 1
    }
    return result
}

internal suspend fun translateLiveLines(
    text: String, src: String, dst: String, offline: suspend (String) -> String?,
): String? = translateLineParts(text, src, dst, offline).renderTranslation()

private suspend fun translateLineParts(
    text: String, src: String, dst: String, offline: suspend (String) -> String?,
): List<TranslationPart> {
    fun single(value: String?) = listOf(TranslationPart(text, src, value))
    if (text.startsWith(PINYIN_LABEL)) return single(text)
    if (text.isBlank() || text.length > 512) return single(null)
    val raw = text.lines()
    val lines = raw.map { it.trim() }
    val fields = lines.map(NumericField::parse)
    val fixed = lines.mapIndexed { index, line ->
        when {
            line.isEmpty() -> ""
            // A wrapped numeric label must not get pretranslated as a "No" reply.
            src == "en" && line.equals("No.", ignoreCase = true) &&
                labelValue.containsMatchIn(lines.getOrNull(index + 1).orEmpty()) -> null
            else -> (MenuTerms.translate(line, src, dst) as? AssistResult.Text)?.text
        }
    }
    val cjk = src == "ja" || src.startsWith("zh")
    suspend fun checked(s: String) = attempt { offline(s) }?.takeIf(TranslationEcho::usable)?.let { first ->
        TranslationEcho.recover(s, first) { retry -> attempt { offline(retry) } }
    }?.let {
        val result = if (src.startsWith("zh")) it else RpgPhrases.countItems(it, dst)
        if (s.none(Char::isDigit)) result else {
            val adjusted = DialogueClock.preserve(s, TranslationEcho.Price.preserve(s, result, src, dst), dst)
            DialogueMeasure.preserve(s, adjusted, src, dst)
        }
    }
    suspend fun clause(s: String) = GameItemStates.translate(s, src, dst) ?: when (src) {
        "en" -> translateEnglish(s, dst, ::checked)
        "ko" -> if (dst.startsWith("zh")) KoreanWeather.translate(s, dst) ?: checked(s) else checked(s)
        else -> checked(s)
    }
    suspend fun translate(s: String): String? {
        val (reply, rest) = MenuTerms.leadingReply(s, src, dst)
            ?: return clause(s)?.let { SceneTerms.resolve(text, s, src, dst, it) }
        val translated = clause(rest)?.takeIf { it.isNotBlank() } ?: return clause(s)
        return reply + SceneTerms.resolve(text, rest, src, dst, translated)
    }
    val columns = if (src == "en") flowingProse(lines) else 0
    val listLanguage = if ((cjk || src == "ko") && shortRows(lines)) src else null
    val groups = mutableListOf<IntRange>()
    var i = 0
    while (i < lines.size) {
        var end = i + 1
        while (fixed[i] == null && end < lines.size && fixed[end] == null && fields[end] == null) {
            val left = lines[end - 1]
            val right = lines[end]
            // A wrapped amount can still have units on the following line.
            if (end == i + 1 && fields[i] != null && right.firstOrNull()?.isLowerCase() != true) break
            if ('\uFFFD' in left || '\uFFFD' in right) break
            if (src == "en" && changesSpeaker(lines[i], left, right)) break
            if (end == i + 1 && src.startsWith("zh") && separateChineseClauses(left, right)) break
            if (end == i + 1 && lines.size >= 4 && (cjk || src == "ko") && separateQuestion(left, right, src)) break
            val joins = continuesDialogue(left, right, cjk || src == "ko", src == "en", wrapped = end > i + 1, listLanguage = listLanguage)
            if (columns == 0) {
                if (!joins) break
            } else {
                // End a clause on a short final row. Allow a preposition or
                // determiner to bridge the break, but bound context per request.
                val forced = wrapTail.containsMatchIn(left) || wrapHead.containsMatchIn(right)
                val room = columns - left.length
                val fits = room > right.substringBefore(' ').length
                if (end - i >= 5 || !forced && (end - i >= 4 || commandStart.containsMatchIn(right) ||
                    newClause.containsMatchIn(right) && !unfinishedClause.containsMatchIn(left) ||
                    !joins && (fits || end - i >= 3))) break
            }
            end++
        }
        groups.add(i until end)
        i = end
    }
    suspend fun group(index: Int): List<TranslationPart> {
        val range = groups[index]
        val original = if (range.first == range.last) raw[range.first] else raw.slice(range).joinToString("\n")
        fun whole(value: String?) = listOf(TranslationPart(original, src, value))
        if ('\uFFFD' in lines[range.first]) return whole(null)
        fixed[range.first]?.let { return whole(it) }
        if (range.first == range.last) {
            if (fields[range.first] != null) {
                CalendarField.translate(lines[range.first], src, ::checked)?.let { return whole(it) }
                fields[range.first]?.translate(src, dst, ::checked)?.let { return whole(it) }
            }
        }
        val joined = if (range.first == range.last) lines[range.first]
            else lines.slice(range).joinToString(if (cjk) "" else " ")
        if (src != "en") {
            val sentences = GameLanguage.sentences(joined, src)
            if (sentences.size > 1) {
                val separator = if (dst.startsWith("zh") || dst == "ja") "" else " "
                val pieces = coroutineScope {
                    sentences.mapIndexed { index, sentence ->
                        async(start = CoroutineStart.UNDISPATCHED) {
                            val translated = translate(sentence)?.takeIf { it.isNotBlank() }
                            TranslationPart(sentence, src, translated, if (index == 0) "\n" else separator)
                        }
                    }.awaitAll()
                }
                return if (pieces.any { it.translated != null }) pieces else whole(null)
            }
        }
        // Resolve an omitted object only across two independent rows in this block.
        // The model and its cache see the expanded sentence. A failed translation
        // must still return the exact original line, never the inferred subject.
        val previous = groups.getOrNull(index - 1)
        val input = if (src == "ja" && range.first == range.last && previous != null &&
            previous.first == previous.last && fixed[previous.first] == null && fields[previous.first] == null
        ) JapaneseContext.expand(lines[previous.first], joined) else joined
        val translated = translate(input)?.takeIf { it.isNotBlank() }
        if (translated != null || range.last == range.first) return whole(translated)
        val fragments = coroutineScope {
            range.map { async(start = CoroutineStart.UNDISPATCHED) { translate(lines[it]) } }.awaitAll()
        }
        return whole(if (fragments.any { it.isNullOrBlank() }) null else fragments.joinToString("\n"))
    }
    if (groups.size == 1) return group(0)
    return coroutineScope {
        groups.indices.map { async(start = CoroutineStart.UNDISPATCHED) { group(it) } }.awaitAll().flatten()
    }
}

/** A tick is a completed front-buffer swap. StateFlow drops intermediate ticks
 * while recognition is busy. The painter still checks the current pixels at draw time. */
private suspend fun watch(
    context: Context, runtime: GameRuntime, reader: FrameReader, src: String, dst: String,
    modelReady: Boolean, session: OfflineModel.Session, show: (List<Replacement>) -> Unit,
) = coroutineScope {
    // Wide glyph recognition uses the multilingual tokenizer's character inventory.
    val vocabulary = if (modelReady && WideGlyphs.usesVocabulary(src) && !WideGlyphs.hasVocabulary) launch {
        OfflineModel.prepareVocabulary(context)
    } else null
    if (modelReady) launch {
        OfflineModel.prepareTables(context, src, dst)
        session.prepare(src, dst)
    }
    val segments = RecentTranslations()
    val frames = runtime.frameNo.transform {
        // Cancel superseded work before yielding to pending readers.
        reader.read()?.let { emit(it) }
        yield()
    }
    val pixel = session.lineReader
    // A quick tap or a resume may have skipped press-time preparation.
    // This only opens the model. No game image is collected here.
    if (modelReady && Runtime.getRuntime().maxMemory() >= 192L * 1024 * 1024)
        launch { pixel.prepare() }
    try {
        val pages = readPreparedPages(frames) { image, prepared ->
            vocabulary?.join()
            readSystemBlock(image, src, pixel = pixel, prepared = prepared)
        }.flowOn(frameWorker)
        val subtitles = SettledSubtitles(this, show)
        watchPages(pages, src, translationWorker, { text, detected ->
            if (detected == dst && !text.startsWith(PINYIN_LABEL)) return@watchPages null
            translatePage(text, detected, dst) { line ->
                if (!modelReady) null else {
                    val key = "$detected:$line"
                    segments[key] ?: withTimeoutOrNull(15_000L) {
                        session.translate(line, detected, dst)?.also { segments[key] = it }
                    }
                }
            }
        }, subtitles::replace)
    } finally {
        withContext(kotlinx.coroutines.NonCancellable) {
            withContext(recognitionWorker) { pixel.clearWorkspace() }
        }
    }
}

// Main-thread handoff. Recomposition is only needed for accessibility.
// The game View can draw as soon as a translation is ready, even on a still frame.
internal class LivePresentation(private val publish: (LiveFramePainter?) -> Unit) {
    var painter by mutableStateOf<LiveFramePainter?>(null)
        private set
    private var showing = false

    fun show(enabled: Boolean) {
        if (showing == enabled) return
        showing = enabled
        publish(if (enabled) painter else null)
    }

    fun replace(rows: List<Replacement>) {
        if (rows == painter?.crops?.rows || (rows.isEmpty() && painter == null)) return
        painter = if (rows.isEmpty()) null else LiveFramePainter(rows, painter)
        if (showing) publish(painter)
    }
}

// This composable stays in the game while its panels and screen rectangles change.
// A session holds model handles only. Pixel samples, jobs and translated lines
// remain local to the visible layer. Drop handles on disable, background or pack change.
@Composable
internal fun LiveModelLifetime(live: LiveTranslationState) {
    if (!live.enabled && live.preparing == null) return
    val app = LocalContext.current.applicationContext
    val owner = LocalLifecycleOwner.current
    val model by TranslationPack.status.collectAsState()
    val reverse by TranslationPack.chineseStatus.collectAsState()
    val extra by TranslationPack.englishStatus.collectAsState()
    LaunchedEffect(live, owner, model.phase == TranslationPack.Phase.READY,
        reverse.phase == TranslationPack.Phase.READY, extra.phase == TranslationPack.Phase.READY) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            OfflineModel.withSession(app) { active ->
                coroutineScope {
                    live.preparing?.let { (src, dst) ->
                        launch { active.prepare(src, dst) }
                        // Optional pixel reader only. Stay out of the initial frame's
                        // critical path for a normal tap. No picture is read on press.
                        launch {
                            kotlinx.coroutines.delay(120)
                            if (!live.enabled && live.preparing != null) active.lineReader.prepare()
                        }
                    }
                    live.useWhileResumed(active)
                }
            }
        }
    }
}

@Composable
internal fun LiveTranslationLayer(
    runtime: GameRuntime, settings: SettingsStore, live: LiveTranslationState,
    screens: Map<NdsScreen, ScreenRect?>? = null,
) {
    if (!live.enabled) return
    val session = live.session ?: return
    val owner = LocalLifecycleOwner.current
    val context = LocalContext.current.applicationContext
    val src by remember(settings) { settings.string(SettingKeys.assistSrcLang) }.collectAsState(initial = null)
    val dst by remember(settings) { settings.string(SettingKeys.assistDstLang) }.collectAsState(initial = null)
    val visible = screens?.filterValues { it != null }?.keys.orEmpty()
    val model by TranslationPack.status.collectAsState()
    val reverse by TranslationPack.chineseStatus.collectAsState()
    val auxiliary by TranslationPack.englishStatus.collectAsState()
    val chineseReady = reverse.phase == TranslationPack.Phase.READY
    val englishReady = auxiliary.phase == TranslationPack.Phase.READY
    val modelReady = model.phase == TranslationPack.Phase.READY
    val presentation = remember(owner, runtime, src, dst, visible, screens != null, modelReady, englishReady, chineseReady, session) {
        LivePresentation { runtime.livePainter = it }
    }
    DisposableEffect(presentation, live.translated) {
        presentation.show(live.translated)
        onDispose { presentation.show(false) }
    }
    LaunchedEffect(owner, runtime, src, dst, visible, screens != null, modelReady, englishReady, chineseReady, session) {
        val from = src ?: return@LaunchedEffect
        val to = dst ?: return@LaunchedEffect
        if (from == to) return@LaunchedEffect
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            live.gate.withLock {
                try {
                    val reader = FrameReader(context, runtime, screens != null, from, visible)
                    watch(context, runtime, reader, from, to, modelReady, session, presentation::replace)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // A failed reader must leave the original picture usable.
                } finally {
                    presentation.replace(emptyList())
                }
            }
        }
    }
    // Comparison changes only visibility. Keep the current translation ready until the user closes it.
    if (!live.translated) return
    val painter = presentation.painter ?: return
    val description = painter.visible.description
    if (description.isNotEmpty()) {
        Box(Modifier.fillMaxSize().testTag("liveReplacement")
            .semantics { contentDescription = description })
    }
}

// Both DS screens contribute to a single accessibility update. A rejected crop
// must disappear from the description immediately, even while OCR is busy.
internal class VisibleTranslations(private val text: List<String>) {
    private val painted = java.util.BitSet(text.size)
    private val previous = java.util.BitSet(text.size)
    var description by mutableStateOf("")
        private set

    fun mark(index: Int) = painted.set(index)

    fun finishFrame() {
        if (painted != previous) {
            description = text.filterIndexed { index, _ -> painted[index] }.joinToString("\n")
            previous.clear()
            previous.or(painted)
        }
        painted.clear()
    }
}

/** Immutable recognition results shared with the filter worker. */
class LiveCropSet internal constructor(internal val rows: List<Replacement>) {
    internal val size = rows.maxOf { it.reading.image.argb.size }
}

/** Reused per filter slot. A mask is valid only for the exact batch of OCR results it checked. */
class FilterTextMask internal constructor() {
    private var source: LiveCropSet? = null
    private val matched = java.util.BitSet()
    internal fun reset(set: LiveCropSet?) {
        source = set
        matched.clear()
    }
    internal fun check(frame: Bitmap, region: android.graphics.Rect, scratch: IntArray) {
        val rows = source?.rows ?: return
        for ((index, row) in rows.withIndex()) {
            val r = row.reading.region
            if (!r.fits(frame.width, frame.height) || !region.contains(r.crop.left, r.crop.top, r.crop.right, r.crop.bottom)) continue
            val box = r.crop
            frame.getPixels(scratch, 0, box.width, box.left, box.top, box.width, box.height)
            if (r.matchesCrop(row.reading.image, scratch)) matched.set(index)
        }
    }
    internal fun allows(set: LiveCropSet, index: Int) = source === set && matched[index]
}

// Run on the same canvas and bitmap as the game. Matching text in a later OCR
// sample cannot authorize drawing on a different page, even for a single draw.
internal class LiveFramePainter(private val rows: List<Replacement>, previous: LiveFramePainter? = null) {
    val crops = LiveCropSet(rows)
    private val scratch = IntArray(crops.size)
    // A newly translated neighbour should not re-measure the rest of a menu.
    // Never keep the old painter or a reference chain to prior game frames.
    private val layouts: Array<Pair<ScreenRect, StaticLayout>?> = arrayOfNulls<Pair<ScreenRect, StaticLayout>>(rows.size).apply {
        if (previous != null) for (i in rows.indices) {
            val j = previous.rows.indexOfFirst { old ->
                old.reading === rows[i].reading && old.translation == rows[i].translation
            }
            if (j >= 0) this[i] = previous.layouts[j]
        }
    }
    val visible = VisibleTranslations(rows.map { it.translation })
    private var generation = 0

    fun beginFrame(frame: Bitmap?) {
        generation = frame?.generationId ?: 0
    }

    @JvmOverloads
    fun draw(canvas: android.graphics.Canvas, frame: Bitmap, screen: NdsScreen?, target: ScreenRect,
             mask: FilterTextMask? = null) {
        for ((index, row) in rows.withIndex()) {
            if (mask != null && !mask.allows(crops, index)) continue
            val reading = row.reading
            val region = reading.region
            val r = region.crop
            if (region.screen != screen || !region.fits(frame.width, frame.height)) continue
            frame.getPixels(scratch, 0, r.width, r.left, r.top, r.width, r.height)
            // The core may have recycled the front buffer while the view was drawing.
            if (frame.generationId != generation) return
            if (!region.matchesCrop(reading.image, scratch)) continue
            val area = region.project(reading.colors.box, target)
            val layout = layouts[index]?.takeIf { it.first == area }?.second
                ?: fitParagraph(row.translation, area, reading.colors.ink)?.also { layouts[index] = area to it }
                ?: continue
            canvas.save()
            canvas.clipRect(area.left, area.top, area.right, area.bottom)
            canvas.drawColor(reading.colors.paper)
            canvas.translate(area.left + (area.width - layout.width) / 2, area.top + (area.height - layout.height) / 2)
            layout.draw(canvas)
            canvas.restore()
            visible.mark(index)
        }
    }
}

/** Fit the whole paragraph, allowing line wraps. If even a tiny layout would truncate, retain the original. */
private fun fitParagraph(text: String, area: ScreenRect, ink: Int): StaticLayout? {
    val width = area.width.toInt()
    if (width < 2 || area.height < 2) return null
    // A mandatory newline takes at least another line of type. Eliminate
    // implausible sizes before constructing a full paragraph on the UI thread.
    val minLines = 1 + text.count { it == '\n' }
    val maxSize = maxOf(2, area.height.toInt() / minLines)
    val probe = TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    val metrics = android.graphics.Paint.FontMetricsInt()
    // Narrow columns usually wrap, so skip the extra full-height attempt there.
    val heightFirst = minLines >= 3 && width >= area.height
    return fitParagraphSize(maxSize, heightFirst, heightFits = { size ->
        probe.textSize = size.toFloat()
        probe.getFontMetricsInt(metrics)
        (metrics.descent - metrics.ascent) * minLines <= area.height
    }) { size ->
        // StaticLayout keeps its paint. Never resize a retained layout during fallback.
        val paint = TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = ink; textSize = size.toFloat() }
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
            .setAlignment(ALIGN_CENTER).setIncludePad(false).build()
        layout.takeIf {
            layout.height <= area.height && (0 until layout.lineCount).all { layout.getLineWidth(it) <= width }
        }
    }
}

private class LiveDrag {
    var placed = Offset.Zero
    var maxX = 0
    var maxY = 0
    var pointer = Offset.Zero
    var desired by mutableStateOf<LivePosition?>(null)
}

@Composable
internal fun LiveTranslationOverlay(
    live: LiveTranslationState, settings: SettingsStore, landscape: Boolean, startLive: () -> Unit,
    buttonAnimations: Boolean, opacity: Float,
    onBounds: (String, Rect) -> Unit, obstacles: () -> List<PerfObstacle>,
) {
    val enabled = live.enabled
    val power = remember { MutableInteractionSource() }
    val pressing by power.collectIsPressedAsState()
    val app = LocalContext.current.applicationContext
    // A visible control and installed pack allow background preparation of
    // the tokenizer and system font. No frames, model handle or translations.
    val pack by TranslationPack.status.collectAsState()
    val reverse by TranslationPack.chineseStatus.collectAsState()
    val auxiliary by TranslationPack.englishStatus.collectAsState()
    val source by remember(settings) { settings.string(SettingKeys.assistSrcLang) }.collectAsState(initial = null)
    val target by remember(settings) { settings.string(SettingKeys.assistDstLang) }.collectAsState(initial = null)
    LaunchedEffect(settings, source, target, pack.phase, reverse.phase == TranslationPack.Phase.READY,
        auxiliary.phase == TranslationPack.Phase.READY) {
        if (pack.phase != TranslationPack.Phase.READY || Runtime.getRuntime().maxMemory() < 192L * 1024 * 1024) {
            return@LaunchedEffect
        }
        val from = source ?: return@LaunchedEffect
        val to = target ?: return@LaunchedEffect
        if (from == to) return@LaunchedEffect
        launch(frameWorker) { prepareLiveRecognition() }
        OfflineModel.prepareTables(app, from, to)
        if (WideGlyphs.usesVocabulary(from)) {
            withContext(fontWorker) { WideGlyphs.prepare() }
        }
    }
    // Reuse the same session after a tap. A cancelled press or disappearance
    // tears it down via LiveModelLifetime. Low-memory devices keep lazy loading.
    if (pressing && !enabled && pack.phase == TranslationPack.Phase.READY &&
        Runtime.getRuntime().maxMemory() >= 192L * 1024 * 1024) {
        DisposableEffect(live, source, target) {
            val from = source
            val to = target
            if (from != null && to != null && from != to) live.preparing = Pair(from, to)
            onDispose { live.preparing = null }
        }
    }
    // Low-memory and basic mode prepare on press. No screen capture before the click.
    LaunchedEffect(pressing) {
        if (pressing && !enabled) {
            launch(frameWorker) { prepareLiveRecognition() }
            if (TranslationPack.status.value.phase == TranslationPack.Phase.READY) {
                val from = settings.string(SettingKeys.assistSrcLang).first()
                val to = settings.string(SettingKeys.assistDstLang).first()
                OfflineModel.prepareTables(app, from, to)
            }
        }
    }
    val label = stringResource(if (enabled) R.string.live_tr_stop else R.string.live_tr_start)
    val key = LivePosition.key(landscape)
    val saved by remember(key, settings) { settings.text(key) }.collectAsState(initial = null)
    val position = remember(saved, key) { LivePosition.decode(saved) }
    val drag = remember(key, enabled) { LiveDrag() }
    val scope = rememberCoroutineScope()
    var origin by remember { mutableStateOf(Offset.Zero) }
    val minimum = androidx.compose.ui.platform.LocalViewConfiguration.current.minimumTouchTargetSize
    val targetSize = maxOf(48.dp, minimum.width, minimum.height)
    fun chip(tag: String) = Modifier.onGloballyPositioned { onBounds(tag, it.boundsInRoot()) }
        .clip(CircleShape).background(Color(0xE622252B))
    Layout(
        modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(5.dp)
            .onGloballyPositioned { origin = it.positionInRoot() },
        content = {
            Box(chip("livePower").clickable(interactionSource = power, indication = androidx.compose.foundation.LocalIndication.current) {
                if (enabled) live.toggle() else startLive()
            }.semantics { contentDescription = label }
                .testTag(if (enabled) "liveTranslateOff" else "liveTranslateOn")
                .height(targetSize).widthIn(min = targetSize).padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                Text(if (enabled) "×" else stringResource(R.string.live_tr_short), color = Color.White,
                    fontSize = if (enabled) 19.sp else 14.sp, maxLines = 1)
            }
            if (enabled) {
                val original = stringResource(R.string.live_tr_original)
                val translation = stringResource(R.string.live_tr_translation)
                val target = if (live.translated) original else translation
                val description = stringResource(if (live.translated) R.string.live_tr_showing_translation else R.string.live_tr_showing_original)
                val action = stringResource(R.string.live_tr_switch, target)
                val interaction = remember { MutableInteractionSource() }
                val pressed by interaction.collectIsPressedAsState()
                val motion = rememberPadMotion()
                val measurer = rememberTextMeasurer()
                val (width, height) = PadSizes.of(PadKey.START, landscape)
                val id = "liveCompare"
                LaunchedEffect(buttonAnimations, pressed) {
                    motion.animations(buttonAnimations)
                    if (pressed) motion.keyDown(id) else motion.keyUp(id)
                }
                // Use the same face as START/SELECT, with an independent hit area and no game input bit.
                Canvas(Modifier.onGloballyPositioned { onBounds(id, it.boundsInRoot()) }
                    .pointerInput(key, drag) {
                        detectDragGesturesAfterLongPress(
                            onDragStart = { drag.pointer = drag.placed },
                            onDragCancel = { drag.desired = null },
                            onDragEnd = {
                                val final = drag.desired
                                if (final != null) scope.launch {
                                    settings.setText(key, final.encode())
                                    if (drag.desired == final) drag.desired = null
                                }
                            },
                        ) { change, delta ->
                            change.consume()
                            drag.pointer += delta
                            drag.desired = LivePosition.fromPixels(drag.pointer.x, drag.pointer.y, drag.maxX, drag.maxY)
                        }
                    }
                    .clickable(interactionSource = interaction, indication = null, onClickLabel = action) { live.compare(!live.translated) }
                    .semantics { contentDescription = target; stateDescription = description }.testTag(id)
                    .height(targetSize).width(maxOf(targetSize, if (translation.length > 3) 112.dp else (width + 6f).dp)),
                ) {
                    val face = size.copy(width = size.width - 6.dp.toPx(), height = height.dp.toPx())
                    // The comparison action must stay visible even with the pad set to transparent.
                    val alpha = opacity.coerceIn(0.45f, 1f)
                    val slot = KeySlot(id, null, null, center, face, alpha)
                    drawPill(slot, motion.depth(id), alpha, measurer, label = target)
                    if (!motion.animated && pressed) drawHeldOutline(slot, alpha)
                }
            }
        },
    ) { children, constraints ->
        val items = children.map { it.measure(constraints.copy(minWidth = 0, minHeight = 0)) }
        val w = constraints.maxWidth
        val h = constraints.maxHeight
        val local = obstacles().map { obstacle ->
            val a = obstacle.area
            PerfObstacle(AvoidArea(a.l - origin.x, a.t - origin.y, a.r - origin.x, a.b - origin.y), obstacle.weight)
        }.toMutableList()
        val gap = 4.dp.roundToPx()
        // Compute the expensive automatic search on measurement only. Drag events change placement.
        val automatic = items.mapIndexed { i, item ->
            val bw = item.width
            val bh = item.height
            if (bw > w || bh > h) return@mapIndexed null
            val (x, y) = PerfAutoPlace.place(w.toFloat(), h.toFloat(), bw.toFloat(), bh.toFloat(),
                local, w.toFloat(), 0f, 32.dp.toPx(), gap.toFloat())
            val anchor = LivePosition.fromPixels(x, y, w - bw, h - bh)
            if (i == 0) {
                val (l, t) = anchor.place(w, h, bw, bh, local, gap) ?: return@mapIndexed null
                local.add(PerfObstacle(AvoidArea(l.toFloat(), t.toFloat(), (l + bw).toFloat(), (t + bh).toFloat()), PerfAutoPlace.KEY))
                l to t
            } else anchor.place(w, h, bw, bh, local, gap)
        }
        layout(w, h) {
            for ((i, item) in items.withIndex()) {
                val preferred = if (i == 1) drag.desired ?: position else null
                val (x, y) = preferred?.place(w, h, item.width, item.height, local, gap) ?: automatic[i] ?: continue
                item.place(x, y)
                if (i == 1) {
                    drag.placed = Offset(x.toFloat(), y.toFloat())
                    drag.maxX = w - item.width
                    drag.maxY = h - item.height
                }
            }
        }
    }
}

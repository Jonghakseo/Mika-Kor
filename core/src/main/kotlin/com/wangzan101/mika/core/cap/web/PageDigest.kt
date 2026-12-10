// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.cap.web

import com.wangzan101.mika.core.model.takeWhole
import com.wangzan101.mika.core.model.wholeEnd
import com.wangzan101.mika.core.screen.uistate.ScreenCheck
import com.wangzan101.mika.core.screen.uistate.ScreenDiagnosis
import com.wangzan101.mika.core.screen.uistate.ScreenFacts
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import java.time.LocalDate
import java.time.LocalTime

/**
 * What one web_read_page asks for: with [url] null it reads the current tab, otherwise it reads in a temporary background tab; when [unfold] is true, folded list blocks are given in full too
 * (the segment offset is computed with the same unfold).
 */
data class PageRead(
    val maxChars: Int,
    val offset: Int,
    val unfold: Boolean = false,
    val url: String? = null,
    /** Scroll through once before reading to trigger lazy loading and wait for the text to settle; false when the check gathers evidence: read only, without moving the page. */
    val lazy: Boolean = true,
)

/** Text read in segments: [text] is this segment, [nextOffset] is where the next segment starts, null when everything has been read. */
data class PageSegment(val text: String, val nextOffset: Int?) {
    /** There is more text after this segment. */
    val truncated: Boolean get() = nextOffset != null
}

/**
 * The segment of the full page text wanted this time: from [PageRead.offset], at most [PageRead.maxChars] UTF-16 units.
 * When the cut falls inside a surrogate pair, step back one unit and leave the whole emoji to the next segment. Otherwise this segment ends with half a character and the next starts with the other half, garbled in both,
 * and nextOffset points right into its middle, so no segment can read it whole.
 */
fun PageRead.segment(text: String): PageSegment {
    val start = offset.coerceIn(0, text.length)
    val end = text.wholeEnd(start, maxChars)
    return PageSegment(text.substring(start, end), end.takeIf { it < text.length })
}

/** How reading this page went: is there enough text, is sign-in needed first, was it refused, is the content mainly in images. [wire] is how it is written for the model. */
enum class ReadVerdict(val wire: String) {
    OK("ok"), THIN("thin"), NEEDS_SIGN_IN("needs_sign_in"), REFUSED("refused"), IMAGE_TEXT("image_text"),
}

/**
 * Quality signals of a page read: [chars] is the character count of the full page text (with this read's folding), [textDensity] is the share of the text that is not link text,
 * [cause] is a short note on what the judgment is based on; [published]/[updated] are the times the page itself declares; [dialogs] is the number of open dialogs (placed at the very start of the text),
 * [folded] is the number of list blocks folded into one line.
 */
data class ReadQuality(
    val chars: Int,
    val textDensity: Double,
    val verdict: ReadVerdict,
    val cause: String?,
    val published: String? = null,
    val updated: String? = null,
    val dialogs: Int = 0,
    val folded: Int = 0,
)

/**
 * The page script's full-page read result (the digest from page.js) is handed here: this decides which list blocks fold, assembles the text, judges the quality, and picks out the declared times.
 * The page script only collects by structure (landmark roles, link share, repeated child structures, image positions); all judgments are made here, the same for every site.
 * The thresholds the page script uses to pick candidate blocks also come from here ([scriptOptions]), so both sides share a single copy.
 */
object PageDigest {
    /** Text shorter than this counts as thin. */
    const val THIN_CHARS = 200
    /** Candidate block: at least this many links, with link text making up at least this share (the page script picks candidates by it; the finer judgment is made here). */
    const val CANDIDATE_MIN_LINKS = 5
    const val CANDIDATE_LINK_SHARE = 0.5
    /** When link text reaches this share of a block's text, the block is a link list (recommendations, a table of contents). */
    const val LINK_LIST_SHARE = 0.7
    /** When the children repeat the same structure (a card list), a link share this high is enough. */
    const val REPEATED_LINK_SHARE = 0.5
    const val MIN_REPEAT = 5
    /** Landmark blocks (navigation, footer, sidebar) fold only when links make up at least this share; text-heavy sidebars and footers are read as usual. */
    const val LANDMARK_LINK_SHARE = 0.3
    /** When one list block reaches this share of the text outside landmarks, it is the content itself (a directory page, a search results page) and is not folded. */
    const val DOMINANT_SHARE = 0.4
    /** After folding, at least this share of the text must remain; if not, blocks are put back starting from the largest. */
    const val MIN_LEFT_SHARE = 0.1
    /** When images and canvases cover this share of the top of the page and there is little text, it counts as image_text. */
    const val PICTURE_SHARE = 0.5
    const val PICTURE_MAX_CHARS = THIN_CHARS * 4
    /** Images with a side shorter than this (CSS pixels) do not count: icons, avatars, divider lines. */
    const val MIN_PICTURE_PX = 48
    /** When the sign-in box (the block that holds the password field) has this share of the page's text, the page is a sign-in page. */
    const val SIGN_IN_BOX_SHARE = 0.5
    private const val COVER_GRID = 64
    private const val PREVIEW_ITEMS = 6
    private const val PREVIEW_CHARS = 120
    private val LANDMARKS = setOf("navigation", "footer", "complementary")

    /** If these words appear in the sign-in box, the title or a dialog, and there is a password field, sign-in is needed first. Matching ignores whitespace and case. */
    private val SIGN_IN_WORDS = listOf("登录", "登入", "登陆", "signin", "login", "logon", "账号", "帐号", "密码", "password")

    /** Parameters for the page script's digest (candidate block thresholds). */
    val scriptOptions: String get() = """{"minLinks":$CANDIDATE_MIN_LINKS,"linkShare":$CANDIDATE_LINK_SHARE}"""

    /** One link: [group] is the list block it is in (-1 when not in a block). */
    data class Link(val text: String, val url: String, val group: Int)

    /** One part of the text: a line of text, or a foldable list block. */
    sealed interface Part {
        data class Line(val text: String) : Part
        /**
         * [kind] is navigation/footer/complementary (by landmark) or links (a list recognized by link share); [lines] is the text in the block,
         * [chars]/[linkChars] are the character counts of all text and of link text in the block, [repeat] is the number of children with the same structure, [links] is the number of links in the block.
         */
        data class Group(
            val kind: String, val label: String, val lines: List<String>,
            val chars: Int, val linkChars: Int, val repeat: Int, val links: Int,
        ) : Part {
            val landmark: Boolean get() = kind in LANDMARKS
            val linkShare: Double get() = if (chars > 0) linkChars.toDouble() / chars else 0.0
        }
    }

    /** Position of an image on the page (document coordinates, CSS pixels). */
    data class Box(val x: Int, val y: Int, val w: Int, val h: Int)

    /** Page signs used for the judgment (all from the page script). */
    data class Signals(
        val passwordFields: Int = 0,
        /** Share of the page's text held by the sign-in box's own text (the largest block above the password field that contains no main text, stopping at a form or dialog). */
        val signInBoxShare: Double = 0.0,
        /** Where to look for sign-in words: the sign-in box text, the page title, the start of dialogs. */
        val signInText: List<String> = emptyList(),
        /** Prominent text (title, h1–h3, the start of dialogs), used to judge whether the page is blocked. */
        val prominent: List<String> = emptyList(),
        /** The region at the top of the page (width, height) and the images, canvases and videos in it. */
        val regionW: Int = 0,
        val regionH: Int = 0,
        val pictures: List<Box> = emptyList(),
        val frames: List<String> = emptyList(),
        val textChars: Int = 0,
        val linkChars: Int = 0,
        /** Times the page declares: (source, raw value), with sources such as ld:datePublished, meta:article:published_time, itemprop:dateModified, time. */
        val dates: List<Pair<String, String>> = emptyList(),
    )

    data class Digest(
        val url: String,
        val title: String,
        val dialogs: List<List<String>>,
        val parts: List<Part>,
        val links: List<Link>,
        val images: List<Pair<String, String>>,
        val signals: Signals,
    )

    /** The assembled result; [folded] is how many blocks were folded this time. */
    data class Rendered(val text: String, val links: List<Pair<String, String>>, val folded: Int)

    // ---------- Parsing ----------

    fun parse(o: JsonObject): Digest {
        fun str(e: JsonElement?) = (e as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
        fun num(e: JsonElement?) = (e as? JsonPrimitive)?.doubleOrNull ?: 0.0
        fun int(e: JsonElement?) = (e as? JsonPrimitive)?.doubleOrNull?.toInt() ?: 0
        fun strings(e: JsonElement?) = (e as? JsonArray).orEmpty().map(::str).filter { it.isNotEmpty() }
        val parts = (o["parts"] as? JsonArray).orEmpty().mapNotNull { p ->
            when (p) {
                is JsonPrimitive -> str(p).takeIf { it.isNotEmpty() }?.let(Part::Line)
                is JsonObject -> Part.Group(str(p["g"]), str(p["label"]), strings(p["lines"]), int(p["chars"]), int(p["linkChars"]), int(p["repeat"]), int(p["links"]))
                else -> null
            }
        }
        val links = (o["links"] as? JsonArray).orEmpty().mapNotNull { e ->
            val m = e as? JsonObject ?: return@mapNotNull null
            val url = str(m["url"]).takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            Link(str(m["text"]), url, (m["p"] as? JsonPrimitive)?.intOrNull ?: -1)
        }
        val images = (o["images"] as? JsonArray).orEmpty().mapNotNull { e ->
            val m = e as? JsonObject ?: return@mapNotNull null
            val url = str(m["url"]).takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            str(m["alt"]) to url
        }
        val s = o["signals"] as? JsonObject
        val dates = (s?.get("dates") as? JsonArray).orEmpty().mapNotNull { e ->
            val m = e as? JsonObject ?: return@mapNotNull null
            val v = str(m["v"]).trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            str(m["k"]) to v
        }
        val region = (s?.get("region") as? JsonArray).orEmpty().map(::int)
        val pictures = (s?.get("pictures") as? JsonArray).orEmpty().mapNotNull { e ->
            val a = (e as? JsonArray)?.map(::int)?.takeIf { it.size == 4 } ?: return@mapNotNull null
            Box(a[0], a[1], a[2], a[3])
        }
        return Digest(
            url = str(o["url"]), title = str(o["title"]),
            dialogs = (o["dialogs"] as? JsonArray).orEmpty().map(::strings).filter { it.isNotEmpty() },
            parts = parts, links = links, images = images,
            signals = Signals(
                passwordFields = int(s?.get("password")),
                signInBoxShare = num(s?.get("signInShare")),
                signInText = strings(s?.get("signInText")),
                prominent = strings(s?.get("prominent")),
                regionW = region.getOrElse(0) { 0 }, regionH = region.getOrElse(1) { 0 },
                pictures = pictures,
                frames = strings(s?.get("frames")),
                textChars = int(s?.get("textChars")),
                linkChars = int(s?.get("linkChars")),
                dates = dates,
            ),
        )
    }

    // ---------- Folding ----------

    /**
     * Which blocks fold (by the block's index in [Digest.parts], counting blocks only). Landmark blocks fold when they have enough links; link lists need a high link share,
     * and must not take up most of the text outside landmarks (that is the content itself); when the largest block is a link list and has more text than everything outside blocks, it is the content and does not fold;
     * when the text left after folding is below [MIN_LEFT_SHARE], blocks are put back starting from the largest.
     */
    fun foldSet(parts: List<Part>): Set<Int> {
        val groups = parts.filterIsInstance<Part.Group>()
        if (groups.isEmpty()) return emptySet()
        fun Part.size() = when (this) { is Part.Line -> text.length + 1; is Part.Group -> lines.sumOf { it.length + 1 } }
        val total = parts.sumOf { it.size() }
        val free = parts.filterIsInstance<Part.Line>().sumOf { it.size() }
        val outsideLandmarks = free + groups.filter { !it.landmark }.sumOf { it.size() }
        val largest = groups.indices.maxBy { groups[it].size() }
        val fold = groups.indices.filter { i ->
            val g = groups[i]
            val wanted = if (g.landmark) g.linkShare >= LANDMARK_LINK_SHARE
            else (g.linkShare >= LINK_LIST_SHARE || (g.repeat >= MIN_REPEAT && g.linkShare >= REPEATED_LINK_SHARE)) &&
                g.size() < outsideLandmarks * DOMINANT_SHARE
            // If the largest block is a link list and has more text than everything outside blocks, it is the content (landmarks still fold, as the page itself declares them)
            wanted && !(i == largest && !g.landmark && g.size() > free)
        }.toMutableSet()
        while (fold.isNotEmpty() && total - fold.sumOf { groups[it].size() } < total * MIN_LEFT_SHARE) {
            fold.remove(fold.maxBy { groups[it].size() })
        }
        return fold
    }

    /** Assemble the text: dialogs first, each folded block on one line. The link table keeps only links that are still visible, each address once. */
    fun render(d: Digest, unfold: Boolean): Rendered {
        val folded = if (unfold) emptySet() else foldSet(d.parts)
        val lines = ArrayList<String>()
        for (dl in d.dialogs) {
            lines += "<<dialog>>"
            lines += dl
            lines += "<<end of dialog>>"
        }
        var groupIndex = -1
        for (p in d.parts) when (p) {
            is Part.Line -> lines += p.text
            is Part.Group -> {
                groupIndex++
                if (groupIndex in folded) lines += collapsed(p) else lines += p.lines
            }
        }
        val links = d.links.filter { it.group < 0 || it.group !in folded }.distinctBy { it.url }.map { it.text to it.url }
        return Rendered(lines.joinToString("\n"), links, folded.size)
    }

    private fun collapsed(g: Part.Group): String {
        val name = g.kind + (g.label.takeIf { it.isNotBlank() }?.let { " \"${it.takeWhole(60)}\"" } ?: "")
        val sample = g.lines.take(PREVIEW_ITEMS).joinToString(" | ").let { if (it.length > PREVIEW_CHARS) it.takeWhole(PREVIEW_CHARS) + "…" else it }
        val count = if (g.links > 0) "${g.links} links" else "${g.lines.size} lines"
        return "<<collapsed $name · $count · $sample>>"
    }

    // ---------- Judgment ----------

    /**
     * Judge how reading this page went. [check] is the web obstacle judgment (made from prominent text, cross-origin frames and the HTTP status; see [barrierFacts]),
     * [httpStatus] is the HTTP error status of the main document. Refusal is checked first, then sign-in, then whether it is images, and last the character count.
     */
    fun verdict(chars: Int, s: Signals, check: ScreenCheck?, httpStatus: Int?): Pair<ReadVerdict, String?> {
        val reason = check?.takeoverReason
        if (reason == "captcha" || reason == "access_blocked") return ReadVerdict.REFUSED to (check.cause ?: reason)
        if (reason == ScreenDiagnosis.UNSUPPORTED_BROWSER) return ReadVerdict.REFUSED to "the site refuses this browser"
        if (httpStatus != null && httpStatus >= 400 && chars < PICTURE_MAX_CHARS) return ReadVerdict.REFUSED to "HTTP $httpStatus"
        if (s.passwordFields > 0) {
            val cue = signInCue(s.signInText)
            if (cue != null && (s.signInBoxShare >= SIGN_IN_BOX_SHARE || chars < PICTURE_MAX_CHARS)) return ReadVerdict.NEEDS_SIGN_IN to "password field and \"$cue\""
        } else if (reason == "login" && chars < PICTURE_MAX_CHARS) {
            return ReadVerdict.NEEDS_SIGN_IN to (check.cause ?: "login")
        }
        val cover = pictureShare(s)
        if (cover >= PICTURE_SHARE && chars < PICTURE_MAX_CHARS) return ReadVerdict.IMAGE_TEXT to "pictures cover ${(cover * 100).toInt()}% of the page top"
        if (chars < THIN_CHARS) return ReadVerdict.THIN to "$chars characters of text"
        return ReadVerdict.OK to null
    }

    private fun signInCue(texts: List<String>): String? {
        val text = texts.joinToString("\n").lowercase().filterNot(Char::isWhitespace)
        return SIGN_IN_WORDS.firstOrNull { it in text }
    }

    /**
     * Share of the top region of the page covered by images: lay a grid over the region and count which image each cell center falls in; overlapping images count once,
     * and images with a side shorter than [MIN_PICTURE_PX] do not count.
     */
    fun pictureShare(s: Signals): Double {
        val w = s.regionW
        val h = s.regionH
        if (w <= 0 || h <= 0) return 0.0
        val boxes = s.pictures.filter { it.w >= MIN_PICTURE_PX && it.h >= MIN_PICTURE_PX }
        if (boxes.isEmpty()) return 0.0
        val cols = COVER_GRID
        val rows = maxOf(1, (COVER_GRID.toLong() * h / w).toInt())
        var covered = 0
        for (r in 0 until rows) for (c in 0 until cols) {
            val x = (c + 0.5) * w / cols
            val y = (r + 0.5) * h / rows
            if (boxes.any { x >= it.x && x < it.x + it.w && y >= it.y && y < it.y + it.h }) covered++
        }
        return covered.toDouble() / (rows * cols)
    }

    /** Facts for [WebBarrier.classify]: only prominent text is used (an article that mentions "验证码" (verification code) does not count); password fields are judged separately. */
    fun barrierFacts(d: Digest, httpStatus: Int?, host: String?): WebFacts = WebFacts(
        base = ScreenFacts(
            currentApp = host, hasWindow = true, readableElements = 1, changing = false, blackFrames = emptyList(),
            texts = d.signals.prominent + d.dialogs.flatten(), passwordField = false,
        ),
        httpStatus = httpStatus, frameUrls = d.signals.frames, host = host,
    )

    /** Share of the text that is not link text, to two decimal places; 0 when there is no text. */
    fun density(s: Signals): Double {
        if (s.textChars <= 0) return 0.0
        val share = 1.0 - s.linkChars.coerceAtMost(s.textChars).toDouble() / s.textChars
        return Math.round(share * 100) / 100.0
    }

    // ---------- Times ----------

    /**
     * The publish and update times the page declares: structured declarations first (JSON-LD, then meta, then itemprop), and only last a <time> in the text;
     * within one kind, in order of appearance. Values that can't be parsed are skipped.
     */
    fun dates(s: Signals): Pair<String?, String?> {
        fun rank(src: String) = when {
            src.startsWith("ld:") -> 0
            src.startsWith("meta:") -> 1
            src.startsWith("itemprop:") -> 2
            else -> 3
        }
        fun pick(kind: (String) -> Boolean) = s.dates.withIndex()
            .filter { kind(it.value.first.lowercase()) }
            .sortedWith(compareBy({ rank(it.value.first) }, { it.index }))
            .firstNotNullOfOrNull { DeclaredTime.read(it.value.second) }
        val published = pick { k -> PUBLISHED_HINTS.any { it in k } || k == "time" || k == "time:pubdate" || k in PLAIN_DATE_KEYS }
        val updated = pick { k -> UPDATED_HINTS.any { it in k } }
        return published to updated
    }

    private val PUBLISHED_HINTS = listOf("published", "datecreated", "issued", "created", "pubdate", "publishdate", "publish_date")
    private val UPDATED_HINTS = listOf("modified", "updated", "lastmod", "revised")
    private val PLAIN_DATE_KEYS = setOf("meta:date", "meta:dc.date")

    /** Quality of the full-page read. */
    fun quality(d: Digest, r: Rendered, check: ScreenCheck?, httpStatus: Int?): ReadQuality {
        val (v, cause) = verdict(r.text.length, d.signals, check, httpStatus)
        val (pub, upd) = dates(d.signals)
        return ReadQuality(r.text.length, density(d.signals), v, cause, pub, upd, d.dialogs.size, r.folded)
    }
}

/**
 * Reads a time written on the page as ISO-8601. Takes the number fields in order: a four-digit year, month, day, then possibly hour, minute, second (fractional seconds are dropped);
 * Z or ±hh[:mm] after the time is the time zone. Any separator between year, month and day works (-, /, ., "年", "月", "日"). null when year, month and day can't be recognized or the values are invalid.
 */
object DeclaredTime {
    private class Scan(val s: String) {
        var i = 0
        fun skipNonDigits() { while (i < s.length && !s[i].isDigit()) i++ }
        fun digits(): String {
            val start = i
            while (i < s.length && s[i].isDigit()) i++
            return s.substring(start, i)
        }
        fun peek(): Char? = s.getOrNull(i)
    }

    fun read(raw: String): String? {
        val text = raw.trim()
        if (text.isEmpty() || text.length > 60) return null
        val sc = Scan(text)
        sc.skipNonDigits()
        val year = sc.digits().takeIf { it.length == 4 }?.toInt() ?: return null
        val nums = ArrayList<Int>()
        // Month, day: separated by one separator
        repeat(2) {
            val sep = sc.peek() ?: return null
            if (sep.isDigit() || sep.isWhitespace() && nums.isEmpty()) return null
            sc.i++
            val n = sc.digits().takeIf { it.length in 1..2 } ?: return null
            nums += n.toInt()
        }
        val date = runCatching { LocalDate.of(year, nums[0], nums[1]) }.getOrNull() ?: return null
        if (sc.peek() == '日') sc.i++
        // Time: hh:mm[:ss] after T or a space
        val tStart = sc.i
        if (sc.peek() == 'T' || sc.peek() == 't' || sc.peek() == ' ') sc.i++ else return date.toString()
        val hour = sc.digits().takeIf { it.length in 1..2 }?.toInt()
        if (hour == null || sc.peek() != ':') { sc.i = tStart; return date.toString() }
        sc.i++
        val minute = sc.digits().takeIf { it.length == 2 }?.toInt() ?: return date.toString()
        var second = 0
        if (sc.peek() == ':') {
            sc.i++
            second = sc.digits().takeIf { it.length == 2 }?.toInt() ?: return null
        }
        if (sc.peek() == '.' || sc.peek() == ',') { sc.i++; sc.digits() }
        val time = runCatching { LocalTime.of(hour, minute, second) }.getOrNull() ?: return null
        val local = "$date" + "T" + "%02d:%02d:%02d".format(time.hour, time.minute, time.second)
        return local + (zone(sc) ?: "")
    }

    /** Time zones such as Z, +08:00, +0800, -05; null if none. */
    private fun zone(sc: Scan): String? {
        while (sc.peek() == ' ') sc.i++
        val c = sc.peek() ?: return null
        if (c == 'Z' || c == 'z') return "Z"
        if (c != '+' && c != '-') return null
        sc.i++
        val a = sc.digits()
        val (hh, mm) = when {
            a.length == 4 -> a.substring(0, 2) to a.substring(2)
            a.length in 1..2 && sc.peek() == ':' -> { sc.i++; a to sc.digits() }
            a.length in 1..2 -> a to "00"
            else -> return null
        }
        val h = hh.toIntOrNull() ?: return null
        val m = mm.toIntOrNull() ?: return null
        if (h > 14 || m > 59) return null
        if (h == 0 && m == 0) return "Z"
        return "%c%02d:%02d".format(c, h, m)
    }
}

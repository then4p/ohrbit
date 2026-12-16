package com.ohrbit.app.data

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

// Read-along: a book's EPUB 3 whose sentences are synced to narration (media overlays, as made by
// Storyteller or BookOrbit's own read-aloud jobs). The EPUB carries its own copy of the audio, but
// Ohrbit keeps playing the audiobook and maps the EPUB's sentence timings onto it: the EPUB was made
// from that audiobook, so the two line up when its audio files are laid end to end.

/** The overlay as saved on disk: only what the timeline needs, a fraction of the server's JSON. */
@Serializable
data class ReadAlongData(
    val sections: List<OverlaySection>,
    val audio: List<String>,
    /** Per sentence: its index into [sections], text fragment id, index into [audio], and clip in seconds. */
    val section: IntArray,
    val fragment: List<String>,
    val audioFile: IntArray,
    val begin: DoubleArray,
    val end: DoubleArray,
) {
    companion object {
        fun from(p: OverlayPlaylist): ReadAlongData {
            val items = p.items.filter { !it.textFragment.isNullOrEmpty() }
            val sectionOrder = items.map { it.sectionIndex }.distinct()
            val sectionPos = sectionOrder.withIndex().associate { (i, s) -> s to i }
            val byIndex = p.sections.associateBy { it.index }
            val sections = sectionOrder.map { idx ->
                byIndex[idx] ?: OverlaySection(idx, items.first { it.sectionIndex == idx }.textHref)
            }
            val audio = items.map { it.audioHref }.distinct()
            val audioPos = audio.withIndex().associate { (i, a) -> a to i }
            return ReadAlongData(
                sections = sections,
                audio = audio,
                section = IntArray(items.size) { sectionPos.getValue(items[it].sectionIndex) },
                fragment = items.map { it.textFragment!! },
                audioFile = IntArray(items.size) { audioPos.getValue(items[it].audioHref) },
                begin = DoubleArray(items.size) { items[it].clipBeginSeconds },
                end = DoubleArray(items.size) { items[it].clipEndSeconds ?: -1.0 },
            )
        }
    }

    override fun equals(other: Any?) = this === other
    override fun hashCode() = System.identityHashCode(this)
}

/** Every narrated sentence placed on the audiobook's own timeline (global milliseconds). */
class ReadAlongTimeline(
    val sections: List<OverlaySection>,
    private val sectionOf: IntArray,
    private val ids: List<String>,
    private val startMs: LongArray,
    private val endMs: LongArray,
) {
    // A sentence whose narration runs across two audio files is listed once per file; both entries
    // stand for the same text, which is marked with the first one.
    private val canonical: IntArray = IntArray(ids.size).also { c ->
        val first = HashMap<String, Int>()
        for (i in ids.indices) c[i] = first.getOrPut("${sectionOf[i]}#${ids[i]}") { i }
    }

    val size: Int get() = ids.size
    /** The sentence index the text marks for [sentence] (the same one unless it's a continuation). */
    fun textSentence(sentence: Int) = if (sentence < 0) sentence else canonical[sentence]
    fun section(sentence: Int) = sectionOf[sentence]
    fun id(sentence: Int) = ids[sentence]
    fun start(sentence: Int) = startMs[sentence]
    fun end(sentence: Int) = endMs[sentence]

    /** The sentence being narrated at [ms] as a narration position, or null before the first one. */
    fun narrationAt(ms: Long, totalMs: Long): NarrationPosition? {
        val s = sentenceAt(ms).takeIf { it >= 0 } ?: return null
        val section = sections.getOrNull(sectionOf[s]) ?: return null
        return NarrationPosition(
            fragment = "${section.href}#${ids[s]}",
            sectionIndex = section.index,
            seconds = ms / 1000.0,
            percent = if (totalMs > 0) ms * 100.0 / totalMs else 0.0,
        )
    }

    /** The last sentence that has started by [ms], or -1 before the first one. */
    fun sentenceAt(ms: Long): Int {
        var lo = 0
        var hi = size - 1
        var found = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (startMs[mid] <= ms) { found = mid; lo = mid + 1 } else hi = mid - 1
        }
        return found
    }

    /** The sentences of one section, as a range of sentence indexes. */
    fun sentencesIn(section: Int): IntRange {
        val first = sectionOf.indexOfFirst { it == section }
        if (first < 0) return IntRange.EMPTY
        var last = first
        while (last + 1 < size && sectionOf[last + 1] == section) last++
        return first..last
    }

    companion object {
        /**
         * Lays the EPUB's audio files end to end on the audiobook's timeline. When the audiobook has
         * one chapter per EPUB audio file of about the same length (as when both come from the same
         * chapter split), each file is pinned to its chapter's start instead, so small differences in
         * encoding can't add up over a long book. Otherwise a total that differs slightly from the
         * audiobook's length is stretched to fit it.
         */
        fun build(d: ReadAlongData, audiobookMs: Long, chapters: List<ManifestChapter>): ReadAlongTimeline {
            val n = d.fragment.size
            val fileLen = DoubleArray(d.audio.size)
            for (i in 0 until n) fileLen[d.audioFile[i]] = maxOf(fileLen[d.audioFile[i]], d.end[i], d.begin[i])
            val total = fileLen.sum() * 1000
            val pinned = chapters.size == d.audio.size && chapters.indices.all { i ->
                val ch = chapters[i].endMs - chapters[i].startMs
                abs(ch - fileLen[i] * 1000) <= maxOf(2_000.0, ch * 0.02)
            }
            val offsetMs = DoubleArray(d.audio.size)
            var acc = 0.0
            for (f in d.audio.indices) {
                offsetMs[f] = if (pinned) chapters[f].startMs.toDouble() else acc
                acc += fileLen[f] * 1000
            }
            val ratio = if (audiobookMs > 0 && total > 0) audiobookMs / total else 1.0
            val scale = if (!pinned && abs(ratio - 1) < 0.03) ratio else 1.0
            val start = LongArray(n) { ((offsetMs[d.audioFile[it]] + d.begin[it] * 1000) * scale).toLong() }
            val end = LongArray(n) { i ->
                val e = d.end[i]
                if (e >= 0) ((offsetMs[d.audioFile[i]] + e * 1000) * scale).toLong()
                else if (i + 1 < n) start[i + 1] else start[i] + 3_000
            }
            // Keep starts in order even if a file is listed out of sequence, so lookups stay valid.
            for (i in 1 until n) if (start[i] < start[i - 1]) start[i] = start[i - 1]
            return ReadAlongTimeline(d.sections, d.section, d.fragment, start, end)
        }
    }
}

/** A run of a paragraph's text spoken as one sentence. */
data class SentenceSpan(val sentence: Int, val start: Int, val end: Int)

data class ReadAlongParagraph(val text: String, val heading: Boolean, val spans: List<SentenceSpan>)

/** Where a searched phrase occurs: characters [start, end) of a section's paragraph, and the sentence to jump to. */
data class TextHit(val section: Int, val paragraph: Int, val start: Int, val end: Int, val sentence: Int)

/** Phrase matching for the read-along text. Folding keeps every string's length, so offsets carry over. */
object PhraseSearch {
    fun fold(s: String): String {
        val out = CharArray(s.length)
        for (i in s.indices) out[i] = when (val ch = s[i]) {
            '‘', '’', 'ʼ', '′', '`' -> '\''
            '“', '”', '„', '″' -> '"'
            '–', '—', '‐', '‑' -> '-'
            '\n', '\t', '\u00A0', '\u2009', '\u2002', '\u2003' -> ' '
            else -> ch.lowercaseChar()
        }
        return String(out)
    }

    private val spaces = Regex(" +")

    fun prepare(query: String): String = fold(query.trim()).replace(spaces, " ")

    /** The hits for a [prepare]d query in one section's paragraphs; hits with no narrated sentence to jump to are left out. */
    fun find(paragraphs: List<ReadAlongParagraph>, section: Int, q: String): List<TextHit> {
        if (q.isEmpty()) return emptyList()
        val out = ArrayList<TextHit>()
        paragraphs.forEachIndexed { i, p ->
            val text = fold(p.text)
            var at = text.indexOf(q)
            while (at >= 0) {
                sentenceFor(paragraphs, i, at)?.let { out += TextHit(section, i, at, at + q.length, it) }
                at = text.indexOf(q, at + q.length)
            }
        }
        return out
    }

    /** The sentence holding [offset], else the next one in the paragraph, else the paragraph's last, else the next paragraph's first. */
    private fun sentenceFor(paragraphs: List<ReadAlongParagraph>, i: Int, offset: Int): Int? {
        val spans = paragraphs[i].spans
        return spans.firstOrNull { offset >= it.start && offset < it.end }?.sentence
            ?: spans.firstOrNull { it.start >= offset }?.sentence
            ?: spans.lastOrNull()?.sentence
            ?: paragraphs.drop(i + 1).firstNotNullOfOrNull { it.spans.firstOrNull()?.sentence }
    }
}

/**
 * Turns a chapter's XHTML into plain paragraphs for the lyrics-style view, marking which runs of
 * text belong to which narrated sentence. It's a forgiving tokenizer rather than an XML parser, so
 * a stray entity or unclosed tag in a book can't make the whole chapter fail.
 */
object XhtmlText {
    private val token = Regex("<!--.*?-->|<!\\[CDATA\\[.*?]]>|<[^>]*>|[^<]+", RegexOption.DOT_MATCHES_ALL)
    private val tag = Regex("^<(/?)([A-Za-z][\\w:.-]*)(.*?)(/?)>$", RegexOption.DOT_MATCHES_ALL)
    private val idAttr = Regex("(?:^|\\s)id\\s*=\\s*(\"([^\"]*)\"|'([^']*)')")
    private val space = Regex("[ \\t\\r\\n\\u000C]+")
    private val entity = Regex("&(#[xX][0-9a-fA-F]+|#\\d+|[A-Za-z]+\\d*);")
    private val skipped = setOf("head", "script", "style", "title", "svg", "math", "rt", "rp", "noscript")
    private val void = setOf("br", "img", "hr", "meta", "link", "input", "wbr", "col", "area", "source", "image")
    private val blocks = setOf(
        "p", "div", "li", "ul", "ol", "blockquote", "section", "article", "aside", "header", "footer", "nav",
        "figure", "figcaption", "table", "tr", "dt", "dd", "dl", "pre", "body", "hr", "address", "main",
        "h1", "h2", "h3", "h4", "h5", "h6",
    )
    private val headings = setOf("h1", "h2", "h3", "h4", "h5", "h6")
    private val named = mapOf(
        "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to "\u00A0",
        "mdash" to "—", "ndash" to "–", "hellip" to "…", "lsquo" to "‘", "rsquo" to "’", "ldquo" to "“",
        "rdquo" to "”", "shy" to "", "thinsp" to "\u2009", "ensp" to "\u2002", "emsp" to "\u2003",
        "copy" to "©", "reg" to "®", "trade" to "™", "deg" to "°", "middot" to "·", "bull" to "•",
        "laquo" to "«", "raquo" to "»", "times" to "×", "eacute" to "é", "egrave" to "è", "aacute" to "á",
        "uuml" to "ü", "ouml" to "ö", "auml" to "ä", "szlig" to "ß", "zwj" to "\u200D", "zwnj" to "\u200C",
    )

    private class Open(val name: String, val sentence: Int, val skip: Boolean)

    fun parse(xhtml: String, sentenceOf: (String) -> Int?): List<ReadAlongParagraph> {
        val out = ArrayList<ReadAlongParagraph>()
        val stack = ArrayList<Open>()
        val sb = StringBuilder()
        val spans = ArrayList<SentenceSpan>()
        var heading = false

        fun flush() {
            var len = sb.length
            while (len > 0 && sb[len - 1].isWhitespace() && sb[len - 1] != '\u00A0') len--
            if (len > 0) {
                val text = sb.substring(0, len)
                val kept = spans.mapNotNull { s -> s.copy(end = minOf(s.end, len)).takeIf { it.end > it.start } }
                out += ReadAlongParagraph(text, heading, kept)
            }
            sb.setLength(0); spans.clear(); heading = false
        }

        fun append(raw: String, sentence: Int) {
            var text = decode(raw.replace(space, " "))
            if (sb.isEmpty() || sb.last() == ' ' || sb.last() == '\n') text = text.trimStart(' ')
            if (text.isEmpty()) return
            val start = sb.length
            sb.append(text)
            if (stack.any { it.name in headings }) heading = true
            if (sentence < 0) return
            val last = spans.lastOrNull()
            if (last != null && last.sentence == sentence && last.end == start) spans[spans.lastIndex] = last.copy(end = sb.length)
            else spans += SentenceSpan(sentence, start, sb.length)
        }

        for (m in token.findAll(xhtml)) {
            val t = m.value
            if (!t.startsWith("<")) {
                if (stack.any { it.skip }) continue
                append(t, stack.lastOrNull { it.sentence >= 0 }?.sentence ?: -1)
                continue
            }
            if (t.startsWith("<![CDATA[")) {
                if (stack.none { it.skip }) append(t.removePrefix("<![CDATA[").removeSuffix("]]>"), stack.lastOrNull { it.sentence >= 0 }?.sentence ?: -1)
                continue
            }
            val g = tag.find(t) ?: continue // comments, <?xml?>, <!DOCTYPE>
            val closing = g.groupValues[1] == "/"
            val name = g.groupValues[2].substringAfter(':').lowercase()
            val selfClosing = g.groupValues[4] == "/" || name in void
            if (closing) {
                val at = stack.indexOfLast { it.name == name }
                if (at >= 0) while (stack.size > at) stack.removeAt(stack.lastIndex)
                if (name in blocks) flush()
                continue
            }
            if (name in blocks) flush()
            if (name == "br" && stack.none { it.skip } && sb.isNotEmpty()) {
                while (sb.isNotEmpty() && sb.last() == ' ') sb.setLength(sb.length - 1)
                sb.append('\n')
            }
            if (selfClosing) continue
            val id = idAttr.find(g.groupValues[3])?.let { it.groupValues[2].ifEmpty { it.groupValues[3] } }
            stack += Open(name, id?.let(sentenceOf) ?: -1, skip = name in skipped)
        }
        flush()
        return out
    }

    private fun decode(s: String): String = if ('&' !in s) s else entity.replace(s) { m ->
        val e = m.groupValues[1]
        when {
            e.startsWith("#x") || e.startsWith("#X") -> e.substring(2).toIntOrNull(16)?.let(::codePoint)
            e.startsWith("#") -> e.substring(1).toIntOrNull()?.let(::codePoint)
            else -> named[e]
        } ?: m.value
    }

    private fun codePoint(cp: Int): String? = runCatching { String(Character.toChars(cp)) }.getOrNull()
}

/** A book's read-along, ready to show: where to get its text, and its sentences on the timeline. */
class ReadAlongBook(
    val bookId: Int,
    val fileId: Int,
    val timeline: ReadAlongTimeline,
    internal val dir: File,
)

/**
 * Finds a book's read-along EPUB, and fetches and keeps its sentence timings and chapter text on
 * disk, so the text view also works offline once a book has been opened with a connection.
 */
class ReadAlongRepository(
    /** This provider's read-along directory. */
    private val root: File,
    private val api: BackendApi,
    private val library: LibraryRepository,
    private val scope: CoroutineScope,
) {
    private val mutex = Mutex()
    private val books = ConcurrentHashMap<String, ReadAlongBook>()
    private val text = object : LinkedHashMap<String, List<ReadAlongParagraph>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<ReadAlongParagraph>>?) = size > 6
    }
    private var prefetch: Job? = null
    private val index = HashMap<String, List<ReadAlongParagraph>>()
    private var indexDir: File? = null

    /**
     * Where a book's read-along may be, best guesses first, as (book id, file) pairs: the file the
     * server matched to the audio, EPUBs it flags as read-alongs, EPUBs it says nothing about (asked
     * directly), and then the same in books linked to this one, since an ebook is often kept as a
     * separate record in another library. EPUBs the server has checked and found plain are skipped,
     * so a plain ebook next to the read-along is never picked.
     */
    private suspend fun candidates(bookId: Int, preferCachedDetail: Boolean = false): List<Pair<Int, BookDetailFile>> {
        val detail = runCatching { library.detail(bookId, preferCache = preferCachedDetail) }.getOrNull() ?: return emptyList()
        val own = candidatesIn(detail).map { bookId to it }
        if (own.isNotEmpty()) return own
        return detail.linkedBooks
            .filter { l -> l.bookId != bookId && l.formats.any { it.equals("epub", ignoreCase = true) } }
            .flatMap { l ->
                val linked = runCatching { library.detail(l.bookId, preferCache = preferCachedDetail) }.getOrNull() ?: return@flatMap emptyList()
                candidatesIn(linked).map { l.bookId to it }
            }
    }

    internal companion object {
        const val MAX_HITS = 2000

        /** A book's EPUBs that may be its read-along, most likely first; plain ones are left out. */
        fun candidatesIn(d: BookDetail): List<BookDetailFile> {
            val epubs = d.files.filter { it.format.equals("epub", ignoreCase = true) }
            val matched = epubs.filter { it.id == d.readAloudSync?.overlayFileId && it.overlayAvailable != false }
            return (matched + epubs.filter { it.isReadAlong } + epubs.filter { it.overlayAvailable == null }).distinctBy { it.id }
        }
    }

    /** Loads the read-along for the playing book, or null if it has none or it can't be fetched. */
    suspend fun open(bookId: Int, audiobookMs: Long, chapters: List<ManifestChapter>, preferCachedDetail: Boolean = false): ReadAlongBook? {
        if (!api.features.readAlong) return null
        for ((owner, src) in candidates(bookId, preferCachedDetail)) load(owner, src, audiobookMs, chapters)?.let { return it }
        return null
    }

    private suspend fun load(bookId: Int, src: BookDetailFile, audiobookMs: Long, chapters: List<ManifestChapter>): ReadAlongBook? {
        val version = (src.fileHash ?: src.contentVersion ?: "v").filter { it.isLetterOrDigit() }.take(16)
        val key = "$bookId/${src.id}-$version/$audiobookMs/${chapters.size}"
        books[key]?.let { return it }
        return mutex.withLock {
            books[key]?.let { return@withLock it }
            val dir = File(root, "$bookId/${src.id}-$version")
            val plain = File(dir, "not-a-read-along")
            val data = withContext(Dispatchers.IO) {
                if (plain.exists()) return@withContext null
                val file = File(dir, "overlay.json")
                runCatching { AppJson.decodeFromString(ReadAlongData.serializer(), file.readText()) }.getOrNull()?.let { return@withContext it }
                val fetched = try {
                    ReadAlongData.from(api.mediaOverlay(bookId, src.id))
                } catch (e: ApiException) {
                    if (e.code in 400..499) ReadAlongData.from(OverlayPlaylist()) else return@withContext null
                } catch (e: Exception) {
                    return@withContext null // offline or a server hiccup: try again next time
                }
                // A new version of this file replaces the old one's saved text.
                File(root, "$bookId").listFiles()?.filter { it.name.startsWith("${src.id}-") && it.name != dir.name }?.forEach { it.deleteRecursively() }
                dir.mkdirs()
                if (fetched.fragment.isEmpty()) {
                    plain.createNewFile() // remembered, so a plain EPUB isn't downloaded and parsed again
                    return@withContext null
                }
                val tmp = File(dir, "overlay.json.tmp")
                tmp.writeText(AppJson.encodeToString(ReadAlongData.serializer(), fetched))
                tmp.renameTo(file)
                fetched
            } ?: return@withLock null
            if (data.fragment.isEmpty()) return@withLock null
            // A sentence-by-sentence pass over the whole book (tens of thousands of them): kept off
            // the main thread, where it would stall the player opening.
            val timeline = withContext(Dispatchers.Default) { ReadAlongTimeline.build(data, audiobookMs, chapters) }
            val book = ReadAlongBook(bookId, src.id, timeline, dir)
            books[key] = book
            prefetchAll(book)
            book
        }
    }

    /** One section's paragraphs, from memory, disk or the server; null if it can't be had right now. */
    suspend fun paragraphs(book: ReadAlongBook, section: Int): List<ReadAlongParagraph>? {
        val key = "${book.dir.path}#$section"
        synchronized(text) { text[key] }?.let { return it }
        synchronized(index) { index[key] }?.let { return it }
        val parsed = parse(book, section) ?: return null
        synchronized(text) { text[key] = parsed }
        return parsed
    }

    /**
     * Every place in the book where [query] occurs, in reading order, ignoring case and the
     * difference between straight and curly quotes. Sections whose text can't be had right now are
     * skipped. The whole book's parsed text is kept for the book being searched, so only the first
     * search has to read it all.
     */
    suspend fun search(book: ReadAlongBook, query: String): List<TextHit> {
        val q = PhraseSearch.prepare(query)
        if (q.length < 2) return emptyList()
        val hits = ArrayList<TextHit>()
        for (s in book.timeline.sections.indices) {
            val key = "${book.dir.path}#$s"
            val paras = synchronized(index) {
                if (indexDir != book.dir) { index.clear(); indexDir = book.dir }
                index[key]
            } ?: (synchronized(text) { text[key] } ?: parse(book, s))?.also { synchronized(index) { index[key] = it } } ?: continue
            hits += withContext(Dispatchers.Default) { PhraseSearch.find(paras, s, q) }
            if (hits.size >= MAX_HITS) break
        }
        return hits.take(MAX_HITS)
    }

    private suspend fun parse(book: ReadAlongBook, section: Int): List<ReadAlongParagraph>? {
        val sec = book.timeline.sections.getOrNull(section) ?: return null
        val xhtml = sectionText(book, sec.href) ?: return null
        val range = book.timeline.sentencesIn(section)
        val parsed = withContext(Dispatchers.Default) {
            val ids = HashMap<String, Int>(range.count() * 2)
            for (i in range) ids.putIfAbsent(book.timeline.id(i), i)
            XhtmlText.parse(xhtml, ids::get)
        }
        return parsed
    }

    private suspend fun sectionText(book: ReadAlongBook, href: String): String? = withContext(Dispatchers.IO) {
        val file = File(book.dir, "text/" + href.replace(Regex("[^A-Za-z0-9._-]"), "_"))
        if (file.exists()) return@withContext runCatching { file.readText() }.getOrNull()
        val body = runCatching { api.epubText(book.bookId, book.fileId, href) }.getOrNull() ?: return@withContext null
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.path + ".tmp")
            tmp.writeText(body)
            tmp.renameTo(file)
        }
        body
    }

    /** Saves every chapter's text in the background (a few MB at most), so it's there offline. */
    private fun prefetchAll(book: ReadAlongBook) {
        prefetch?.cancel()
        prefetch = scope.launch(Dispatchers.IO) {
            for (s in book.timeline.sections) sectionText(book, s.href)
        }
    }

    suspend fun clear() = withContext(Dispatchers.IO) {
        prefetch?.cancel()
        books.clear()
        synchronized(text) { text.clear() }
        synchronized(index) { index.clear(); indexDir = null }
        root.deleteRecursively()
    }
}

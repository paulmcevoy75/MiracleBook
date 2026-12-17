package com.miraclebook

data class RawEntry(val title: String, val printed: Int)

class AutoIndex(val entries: List<RawEntry>, val offset: Int?, val scanned: Boolean)

/** Reads page text from the PDF's text layer, falling back to OCR for scanned pages. */
class PageReader(private val pdf: PdfEngine, private val file: String) {
    private val cache = HashMap<Int, String>()
    fun nativeText(p: Int) = runCatching { pdf.text(file, p) }.getOrDefault("")
    fun text(p: Int): String = cache.getOrPut(p) {
        val t = nativeText(p)
        if (t.trim().length >= 40 || !pdf.hasOcr) t else runCatching { pdf.ocr(file, p) }.getOrDefault("")
    }
}

/** Finds the contents pages of a fakebook PDF and reads "title ... page" entries from them. */
object IndexParser {
    // A page number counts only when it ends the line or is followed by the start of another title
    // (not by dot leaders), so "Song 1 ..... 5" gives page 5.
    private val pair = Regex("""(\S.*?)\s+(\d{1,4})(?=\s*$|\s+[A-Za-z"'(])""")

    private val artistCut = Regex("""\s+[–—�-]\s+.*$""")
    private val small = setOf("of", "the", "a", "an", "and", "in", "on", "to", "for", "at", "by", "or", "with", "from")

    private fun titleCase(t: String): String {
        if (t.any { it.isLowerCase() }) return t
        return t.lowercase().split(' ').mapIndexed { i, w ->
            if (i > 0 && w in small) w else w.replaceFirstChar { c -> c.uppercase() }
        }.joinToString(" ")
    }

    private val bracketTail = Regex("""\s*[(\[][^)\]]*[)\]]?\s*$""")      // "(Roberto Menescal)" or an unclosed "(Stan Kenton"
    private val strayClose = Regex("""^[^(\[]*\)\s*""")                      // "Stan Kenton) ..." left over from a split line
    private val leadNum = Regex("""^\d{1,2}[.)]?\s+(?=\S*[A-Za-z])""")      // "31 A Felicidade"
    private val keyOrChord = Regex("""^[A-G][#b♯♭]?\s*(maj|min|major|minor|m|dim|aug|sus|add)?\d*(/[A-G][#b]?)?(\s+[A-G][#b♯♭]?\s*(maj|min|m|dim|aug|sus|add)?\d*)*$""", RegexOption.IGNORE_CASE)

    /** Titles that are really keys, chords or fragments (table rows, chord charts). */
    private fun junk(t: String): Boolean {
        if (keyOrChord.matches(t)) return true
        val words = t.split(' ').filter { it.isNotEmpty() }
        return words.isNotEmpty() && words.all { it.length <= 2 } || t.count { it.isLetter() } < 3
    }

    private fun clean(s: String): String {
        var t = s.trim().trimEnd('.', '·', '…', '_', '-', '–', ' ', '\t', ',').trim()
        val cut = t.replace(artistCut, "")   // "Title - Artist" lists: keep just the title
        if (cut.length >= 3) t = cut
        t = t.replace(Regex("""\s{3,}.*$"""), "")   // wide gap = next column / artist
        t = t.replace(leadNum, "")
        val noBr = t.replace(bracketTail, "")
        if (noBr.length >= 3) t = noBr
        val noClose = t.replace(strayClose, "")
        if (noClose.length >= 3 && t.contains(')') && !t.contains('(')) t = noClose
        t = t.replace(Regex("""\s*\.{2,}.*$"""), "")   // dot leaders followed by artist text
        return titleCase(t.trim().trimEnd('.', '·', '…', '_', '-', '–', ' ', ','))
    }

    /** End (0-based pdf page) of the contents pages found in the front half of the book; used as a last-resort offset guess. */
    var lastFrontTocPage: Int = -1

    fun parseLine(line: String): List<RawEntry> {
        val l = line.trim()
        if (l.length < 3) return emptyList()
        val out = mutableListOf<RawEntry>()
        for (m in pair.findAll(l)) {
            val t = clean(m.groupValues[1])
            val n = m.groupValues[2].toInt()
            if (n > 0 && !junk(t)) out += RawEntry(t, n)
        }
        return out
    }

    private fun standaloneNumbers(t: String): List<Int> =
        Regex("""(?<![\d,'-])\d{1,3}(?![\d,'-])""").findAll(t).mapNotNull { it.value.toIntOrNull() }.filter { it > 0 }.toList()

    /** Picks an offset that several different pages agree on (title matches and page numbers both count). */
    private fun bestOffset(titleVotes: Map<Int, Set<Int>>, numVotes: Map<Int, Set<Int>>, final: Boolean = false): Int? {
        val all = (titleVotes.keys + numVotes.keys).associateWith { o -> (titleVotes[o].orEmpty() + numVotes[o].orEmpty()).size }
        if (all.isEmpty()) return null
        val sorted = all.entries.sortedByDescending { it.value }
        val top = sorted[0]; val second = sorted.getOrNull(1)?.value ?: 0
        val need = if (final) 3 else 5
        return if (top.value >= need && top.value >= second * 2) top.key else null
    }

    /**
     * Reads the first pages of the music itself and checks which index titles appear on them: every
     * match votes for (page - printed page + 1). Needs only a handful of pages, which matters for OCR.
     */
    fun guessOffsetByVotes(entries: List<RawEntry>, pageCount: Int, text: (Int) -> String, progress: (String) -> Unit = {}): Int? {
        val keyed = entries.map { it to normalize(it.title) }.filter { it.second.length >= 6 }
        if (keyed.size < 3) return null
        val votes = HashMap<Int, MutableSet<Int>>()   // offset -> distinct pages whose titles agree
        val numVotes = HashMap<Int, MutableSet<Int>>() // offset -> distinct pages whose printed number agrees
        val scanTo = minOf(pageCount, 100)
        for (p in 0 until scanTo) {
            progress("Checking page ${p + 1}...")
            val page = normalize(text(p))
            if (page.length < 20) continue
            // the index pages themselves contain every title: only music pages may vote
            if (parseText(text(p)).size >= 8) continue
            for ((e, t) in keyed) {
                if (page.contains(t)) {
                    val off = p - (e.printed - 1)
                    if (off in -10..150) votes.getOrPut(off) { mutableSetOf() } += p
                }
            }
            // printed page numbers: a stand-alone number on the page votes for the offset it implies
            for (n in standaloneNumbers(text(p))) {
                val off = p - (n - 1)
                if (n in 1..pageCount && off in -10..150) numVotes.getOrPut(off) { mutableSetOf() } += p
            }
            val best = bestOffset(votes, numVotes)
            if (best != null) return best
        }
        return bestOffset(votes, numVotes, final = true)
    }

    /** Whole pipeline: find the contents pages (front and back of the book), read them, detect the page offset. */
    fun autoIndex(pdf: PdfEngine, file: String, pageCount: Int, progress: (String) -> Unit = {}): AutoIndex {
        val reader = PageReader(pdf, file)
        val nativeChars = (0 until minOf(10, pageCount)).sumOf { reader.nativeText(it).trim().length }
        val scanned = nativeChars < 200
        val pages = if (scanned) ((0 until 14) + (pageCount - 14 until pageCount)) else ((0 until 60) + (pageCount - 20 until pageCount))
        val suffix = if (scanned) " (scanned book: reading with OCR)" else ""
        val toc = detectToc(pageCount, reader::text, { p -> progress("Reading page ${p + 1}$suffix") }, pages.distinct())
        if (toc.isEmpty()) return AutoIndex(emptyList(), null, scanned)
        progress("Found ${toc.size} songs. Checking page numbers...")
        val off = guessOffsetByVotes(toc, pageCount, reader::text) { progress(it + suffix) }
            ?: if (scanned) null else guessOffset(toc, pageCount, reader::text) { progress(it + suffix) }
        // last resort for scans whose music pages don't OCR: music usually starts right after a front-of-book index
        val fallback = if (off == null && lastFrontTocPage in 0 until pageCount / 3) lastFrontTocPage + 1 - (toc.minOf { it.printed } - 1) else null
        return AutoIndex(toc, off ?: fallback, scanned)
    }

    /** OCR often puts a page number on its own line: glue it to the title line above. */
    fun parseText(text: String): List<RawEntry> {
        val lines = text.lines().map { it.trim() }
        val joined = mutableListOf<String>()
        for (l in lines) {
            if (l.matches(Regex("""\d{1,4}""")) && joined.isNotEmpty() && joined.last().count { it.isLetter() } >= 3 && !joined.last().last().isDigit()) {
                joined[joined.lastIndex] = joined.last() + " " + l
            } else joined += l
        }
        return joined.flatMap(::parseLine)
    }

    /** Scans the first pages for the densest run of contents pages. */
    fun detectToc(pageCount: Int, text: (Int) -> String, progress: (Int) -> Unit = {}, pages: List<Int>? = null): List<RawEntry> {
        val scanPages = pages ?: (0 until minOf(pageCount, 60)).toList()
        val perPage = scanPages.filter { it in 0 until pageCount }.map { p ->
            progress(p)
            p to parseText(text(p)).filter { it.printed <= pageCount + 60 }
        }
        val toc = perPage.filter { it.second.size >= 10 }
        if (toc.isEmpty()) return emptyList()
        val groups = mutableListOf<MutableList<Pair<Int, List<RawEntry>>>>()
        for (t in toc) {
            val last = groups.lastOrNull()
            if (last != null && t.first - last.last().first <= 2) last += t else groups += mutableListOf(t)
        }
        val best = groups.maxBy { g -> g.sumOf { it.second.size } }
        lastFrontTocPage = best.last().first
        return best.flatMap { it.second }.distinctBy { it.title.lowercase() to it.printed }
    }

    /**
     * Finds the offset so that pdf page index = printed - 1 + offset by checking where song titles
     * actually appear in the page text. Returns null when no offset is convincing.
     */
    fun guessOffset(entries: List<RawEntry>, pageCount: Int, text: (Int) -> String, progress: (String) -> Unit = {}): Int? {
        val usable = entries.filter { normalize(it.title).length >= 4 }
        if (usable.size < 3) return null
        // a handful of samples spread over the book; each page is read (or OCR'd) at most once
        val step = maxOf(1, usable.size / 8)
        val sample = usable.filterIndexed { i, _ -> i % step == 0 }.take(8)
        val cache = HashMap<Int, String>()
        fun hit(e: RawEntry, off: Int): Boolean {
            val p = e.printed - 1 + off
            if (p !in 0 until pageCount) return false
            val t = normalize(e.title)
            // OCR can mangle a word or two, so also accept the first half of a long title
            val head = if (t.length > 10) t.substring(0, t.length / 2 + 2) else t
            val page = cache.getOrPut(p) { progress("Checking page ${p + 1}..."); normalize(text(p)) }
            return page.contains(t) || page.contains(head)
        }
        val offsets = (0..40) + (-5..-1) + (41..150)
        // each sample in turn leads the search; a candidate offset must be confirmed by two other samples
        for (lead in sample.indices.take(4)) {
            for (off in offsets) {
                if (!hit(sample[lead], off)) continue
                val others = sample.filterIndexed { i, _ -> i != lead }
                var ok = 0
                for (o in others) { if (hit(o, off)) ok++; if (ok >= 2) return off }
            }
        }
        return null
    }

    /**
     * Song assistant: suggests where songs start inside one PDF by looking at the first text line of
     * each page. Pages whose first line repeats the previous page's (running headers) are skipped.
     * Returns (title, 1-based page).
     */
    fun detectSongStarts(pageCount: Int, text: (Int) -> String): List<RawEntry> {
        val out = mutableListOf<RawEntry>()
        var lastTitle = ""
        for (p in 0 until pageCount) {
            val first = text(p).lines().map { it.trim() }.firstOrNull { it.count { c -> c.isLetter() } >= 3 } ?: continue
            if (first.length > 60 || first.first().isDigit()) continue
            val letters = first.count { it.isLetter() }
            if (letters < first.length / 2) continue
            if (normalize(first) == normalize(lastTitle)) continue
            out += RawEntry(first, p + 1)
            lastTitle = first
        }
        return out
    }

    /** Parses "title,page" lines (comma, semicolon or tab separated; quotes allowed; header skipped). */
    fun parseCsv(text: String): List<RawEntry> {
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty()) return emptyList()
        val sep = listOf(',', ';', '\t').maxBy { c -> lines.first().count { it == c } }
        val out = mutableListOf<RawEntry>()
        for (line in lines) {
            val i = line.lastIndexOf(sep)
            if (i < 0) continue
            val title = line.substring(0, i).trim().trim('"').trim()
            val num = line.substring(i + 1).trim().trim('"').toIntOrNull() ?: continue
            if (title.isNotEmpty() && num > 0) out += RawEntry(title, num)
        }
        return out
    }
}

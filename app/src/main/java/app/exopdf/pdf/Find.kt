package app.exopdf.pdf

import com.tom_roush.pdfbox.pdmodel.PDDocument

/** One match: the page, the line it is on, where it starts in that line's text, and its box. */
data class FindHit(val page: Int, val block: Int, val start: Int, val length: Int, val rect: NRect)

data class FindOptions(val matchCase: Boolean = false, val wholeWord: Boolean = false)

object Find {

    /**
     * A box for every character of [b].text, built the same way [TextRuns.blocks] joins runs:
     * a space it inserted between runs gets the gap between them.
     */
    fun charBoxes(b: TextBlock, pageW: Float): List<NRect> {
        val out = ArrayList<NRect>(b.text.length)
        var prev: TextRun? = null
        val sb = StringBuilder()
        for (r in b.runs) {
            if (prev != null) {
                val gapPt = (r.bounds.l - prev.bounds.r) * pageW
                if (gapPt > r.effSize * 0.22f && sb.isNotEmpty() && sb.last() != ' ' && !r.text.startsWith(" ")) {
                    sb.append(' ')
                    out.add(NRect(prev.bounds.r, r.bounds.t, r.bounds.l, r.bounds.b))
                }
            }
            val n = r.text.length
            val g = r.glyphs
            for (i in 0 until n) {
                val box = when {
                    g.isEmpty() -> r.bounds
                    g.size == n -> g[i]
                    else -> g[(i.toLong() * g.size / n).toInt().coerceIn(0, g.size - 1)]
                }
                out.add(box)
            }
            sb.append(r.text)
            prev = r
        }
        // Blocks drop blank runs at the start; keep lengths in step with the text either way.
        while (out.size < b.text.length) out.add(out.lastOrNull() ?: b.bounds)
        return out.take(b.text.length)
    }

    private fun isWord(c: Char) = c.isLetterOrDigit() || c == '_'

    /** Start positions of [query] in [text]. */
    fun matches(text: String, query: String, o: FindOptions): List<Int> {
        if (query.isEmpty()) return emptyList()
        val out = ArrayList<Int>()
        var i = text.indexOf(query, 0, !o.matchCase)
        while (i >= 0) {
            val ok = !o.wholeWord || ((i == 0 || !isWord(text[i - 1])) && (i + query.length >= text.length || !isWord(text[i + query.length])))
            if (ok) out.add(i)
            i = text.indexOf(query, i + maxOf(1, if (ok) query.length else 1), !o.matchCase)
        }
        return out
    }

    private fun union(boxes: List<NRect>) = NRect(boxes.minOf { it.l }, boxes.minOf { it.t }, boxes.maxOf { it.r }, boxes.maxOf { it.b })

    fun searchBlocks(page: Int, blocks: List<TextBlock>, query: String, o: FindOptions, pageW: Float): List<FindHit> {
        val out = ArrayList<FindHit>()
        blocks.forEachIndexed { bi, b ->
            if (b.invisible) return@forEachIndexed
            val starts = matches(b.text, query, o)
            if (starts.isEmpty()) return@forEachIndexed
            val boxes = charBoxes(b, pageW)
            for (s in starts) out.add(FindHit(page, bi, s, query.length, union(boxes.subList(s, minOf(boxes.size, s + query.length)).ifEmpty { listOf(b.bounds) })))
        }
        return out
    }

    fun search(doc: PDDocument, query: String, o: FindOptions, limit: Int = 2000): List<FindHit> {
        val out = ArrayList<FindHit>()
        for (i in 0 until doc.numberOfPages) {
            val g = doc.getPage(i).geometry()
            val blocks = runCatching { TextRuns.blocks(TextRuns.extract(doc, i, g), g.displayW) }.getOrDefault(emptyList())
            out.addAll(searchBlocks(i, blocks, query, o, g.displayW))
            if (out.size >= limit) break
        }
        return out
    }

    /** The words whose letters sit inside [r] (for marked text in comments). */
    fun textIn(blocks: List<TextBlock>, r: NRect, pageW: Float): String {
        val parts = ArrayList<String>()
        for (b in blocks) {
            if (b.invisible || !b.bounds.intersects(r)) continue
            val boxes = charBoxes(b, pageW)
            val sb = StringBuilder()
            b.text.forEachIndexed { i, c -> val bx = boxes[i]; if (bx.cx >= r.l && bx.cx <= r.r && bx.cy >= r.t && bx.cy <= r.b) sb.append(c) }
            sb.toString().trim().takeIf { it.isNotEmpty() }?.let(parts::add)
        }
        return parts.joinToString(" ")
    }

    /**
     * Replaces matches in the document's own text, keeping each line's font. Lines whose font lacks
     * a letter of [replacement] are left alone. Returns (replaced, skipped lines).
     */
    fun replaceAll(doc: PDDocument, query: String, replacement: String, o: FindOptions, pages: Collection<Int>? = null): Pair<Int, Int> {
        var replaced = 0
        var skipped = 0
        for (p in pages ?: (0 until doc.numberOfPages).toList()) {
            val g = doc.getPage(p).geometry()
            var k = 0
            var guard = 0
            while (guard++ < 2000) {
                val blocks = runCatching { TextRuns.blocks(TextRuns.extract(doc, p, g), g.displayW) }.getOrDefault(emptyList())
                // Lines before k are done; editing one can change the count, so search from k on.
                val next = (k until blocks.size).firstOrNull { !blocks[it].invisible && matches(blocks[it].text, query, o).isNotEmpty() } ?: break
                val b = blocks[next]
                val starts = matches(b.text, query, o)
                val sb = StringBuilder(b.text)
                for (s in starts.asReversed()) sb.replace(s, s + query.length, replacement)
                val newText = sb.toString()
                if (TextRuns.missingGlyphs(doc, p, b, newText).isNotEmpty()) { skipped++; k = next + 1; continue }
                TextRuns.editBlock(doc, p, b, TextEdit(text = newText))
                replaced += starts.size
                k = next + 1
            }
        }
        return replaced to skipped
    }
}

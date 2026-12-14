package app.exopdf.pdf

import android.content.Context
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Drawing primitives for text boxes, callouts, stamps and text markup, in points with y pointing down
 * (display space). The screen and the saved file draw the same list, so they always match.
 */
sealed interface Prim {
    data class Box(
        val l: Float, val t: Float, val r: Float, val b: Float, val radius: Float = 0f,
        val stroke: Int? = null, val strokeW: Float = 1f, val fill: Int? = null, val fillAlpha: Float = 1f, val multiply: Boolean = false,
    ) : Prim
    data class Path(val points: List<Pair<Float, Float>>, val color: Int, val width: Float, val closed: Boolean = false, val filled: Boolean = false) : Prim
    data class Text(val text: String, val x: Float, val baseline: Float, val size: Float, val color: Int, val bold: Boolean, val font: FontKind) : Prim
    data class Picture(val path: String, val l: Float, val t: Float, val r: Float, val b: Float) : Prim
}

object Prims {
    const val NOTE_PAD = 0.55f

    fun of(ctx: Context, o: PageObject, w: Float, h: Float): List<Prim> = when (o) {
        is NoteObj -> note(ctx, o, w, h)
        is StampObj -> stamp(ctx, o, w, h)
        is MarkObj -> mark(o, w, h)
        else -> emptyList()
    }

    /** Width in points. Measured at 100 and scaled: tiny text sizes measure badly (hinting rounds them). */
    private fun width(ctx: Context, s: String, kind: FontKind, bold: Boolean, size: Float) =
        ExoFonts.paint(ctx, kind, bold, 100f).measureText(s) * size / 100f

    fun noteLines(ctx: Context, o: NoteObj, w: Float): List<String> {
        val pad = o.sizePt * NOTE_PAD
        return wrapText(o.text, max(o.sizePt, o.rect.w * w - 2 * pad)) { width(ctx, it, FontKind.SANS, false, o.sizePt) }
    }

    /** Height in points a text box needs for its words at its width. */
    fun noteHeight(ctx: Context, o: NoteObj, w: Float): Float {
        val n = noteLines(ctx, o, w).size
        return o.sizePt * (2 * NOTE_PAD + TextMetrics.LINE * (n - 1) + 1.15f)
    }

    private fun note(ctx: Context, o: NoteObj, w: Float, h: Float): List<Prim> {
        val out = ArrayList<Prim>()
        val l = o.rect.l * w; val t = o.rect.t * h; val r = o.rect.r * w; val b = o.rect.b * h
        val lineColor = o.border ?: o.textColor
        o.target?.let { (tx0, ty0) ->
            val tx = tx0 * w; val ty = ty0 * h
            val ax = tx.coerceIn(l, r); val ay = ty.coerceIn(t, b)
            if (ax != tx || ay != ty) {
                out.add(Prim.Path(listOf(ax to ay, tx to ty), lineColor, 1.2f))
                // Arrow head at the point it marks.
                val dx = tx - ax; val dy = ty - ay
                val len = sqrt(dx * dx + dy * dy).coerceAtLeast(0.01f)
                val ux = dx / len; val uy = dy / len
                val s = 6f
                out.add(Prim.Path(listOf(tx to ty, (tx - ux * s - uy * s * 0.5f) to (ty - uy * s + ux * s * 0.5f), (tx - ux * s + uy * s * 0.5f) to (ty - uy * s - ux * s * 0.5f)),
                    lineColor, 0.8f, closed = true, filled = true))
            }
        }
        out.add(Prim.Box(l, t, r, b, radius = 3f, stroke = o.border, strokeW = 1f, fill = o.fill))
        val pad = o.sizePt * NOTE_PAD
        noteLines(ctx, o, w).forEachIndexed { i, line ->
            out.add(Prim.Text(line, l + pad, t + pad + o.sizePt * (TextMetrics.ASCENT + TextMetrics.LINE * i), o.sizePt, o.textColor, false, FontKind.SANS))
        }
        return out
    }

    private fun stamp(ctx: Context, o: StampObj, w: Float, h: Float): List<Prim> {
        val l = o.rect.l * w; val t = o.rect.t * h; val r = o.rect.r * w; val b = o.rect.b * h
        if (o.imagePath != null) return listOf(Prim.Picture(o.imagePath, l, t, r, b))
        val bw = r - l; val bh = b - t
        val unit = width(ctx, o.text, FontKind.EXO, true, 1f).coerceAtLeast(0.1f)
        val size = min(bh * (if (o.sub != null) 0.46f else 0.6f), bw * 0.84f / unit)
        val subSize = size * 0.4f
        val block = size * 0.78f + (if (o.sub != null) subSize * 1.45f else 0f)
        val baseline = t + (bh - block) / 2f + size * 0.78f
        val out = arrayListOf<Prim>(
            Prim.Box(l, t, r, b, radius = bh * 0.14f, stroke = o.color, strokeW = max(1.2f, bh * 0.045f), fill = o.color, fillAlpha = 0.08f),
            Prim.Text(o.text, l + (bw - unit * size) / 2f, baseline, size, o.color, true, FontKind.EXO),
        )
        o.sub?.let { s ->
            val sw = width(ctx, s, FontKind.EXO, false, subSize)
            out.add(Prim.Text(s, l + (bw - sw) / 2f, baseline + subSize * 1.45f, subSize, o.color, false, FontKind.EXO))
        }
        return out
    }

    /** Natural size of a word stamp, in points. */
    fun stampSize(ctx: Context, text: String, dated: Boolean): Pair<Float, Float> {
        val h = if (dated) 46f else 38f
        val size = h * (if (dated) 0.46f else 0.6f)
        return (width(ctx, text, FontKind.EXO, true, size) / 0.84f).coerceAtLeast(h * 1.6f) to h
    }

    private fun mark(o: MarkObj, w: Float, h: Float): List<Prim> = o.lines.flatMap { n ->
        val l = n.l * w; val t = n.t * h; val r = n.r * w; val b = n.b * h
        val lh = b - t
        when (o.kind) {
            MarkKind.HIGHLIGHT -> listOf(Prim.Box(l, t, r, b, fill = o.color, fillAlpha = 0.45f, multiply = true))
            MarkKind.UNDERLINE -> listOf(Prim.Path(listOf(l to b - lh * 0.06f, r to b - lh * 0.06f), o.color, max(0.8f, lh * 0.07f)))
            MarkKind.STRIKE -> listOf(Prim.Path(listOf(l to t + lh * 0.55f, r to t + lh * 0.55f), o.color, max(0.8f, lh * 0.07f)))
            MarkKind.SQUIGGLY -> {
                val amp = max(0.8f, lh * 0.06f); val step = max(1.6f, lh * 0.16f)
                val y = b - amp * 1.2f
                val pts = ArrayList<Pair<Float, Float>>()
                var x = l; var up = true
                while (x < r) { pts.add(x to (if (up) y - amp else y + amp)); x += step; up = !up }
                pts.add(r to (if (up) y - amp else y + amp))
                listOf(Prim.Path(pts, o.color, max(0.6f, lh * 0.05f)))
            }
        }
    }
}

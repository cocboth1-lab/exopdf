package app.exopdf.pdf

import java.util.concurrent.atomic.AtomicLong

private val idSeq = AtomicLong(System.currentTimeMillis())
fun newId(): Long = idSeq.incrementAndGet()

enum class FontKind(val label: String) { SANS("Sans"), SERIF("Serif"), MONO("Mono"), EXO("Schibsted") }
enum class ShapeKind(val label: String) { RECT("Rectangle"), ELLIPSE("Ellipse"), LINE("Line"), ARROW("Arrow") }
enum class TextAlign { LEFT, CENTER, RIGHT }

/**
 * Objects the user adds on top of a page. They stay editable until the document is saved,
 * when they are written into the page content stream ("baked").
 * Geometry is in normalized display coordinates (see [NRect]).
 */
sealed interface PageObject {
    val id: Long
    val visible: Boolean
    val locked: Boolean
    val bounds: NRect
    val label: String
    fun moved(dx: Float, dy: Float): PageObject
    /** Fit the object into [r]. [pageAspect] is displayW / displayH. */
    fun resized(r: NRect, pageAspect: Float): PageObject
    fun withFlags(visible: Boolean = this.visible, locked: Boolean = this.locked): PageObject
    fun copyWithNewId(dx: Float = 0.02f, dy: Float = 0.02f): PageObject
}

data class TextObj(
    override val id: Long = newId(),
    val x: Float, val y: Float,
    /** Measured size, kept in sync with text/size by the editor. */
    val w: Float, val h: Float,
    val text: String,
    val sizePt: Float = 14f,
    val color: Int = 0xFF23262E.toInt(),
    val font: FontKind = FontKind.SANS,
    val bold: Boolean = false,
    val align: TextAlign = TextAlign.LEFT,
    override val visible: Boolean = true,
    override val locked: Boolean = false,
) : PageObject {
    override val bounds get() = NRect(x, y, x + w, y + h)
    override val label get() = "Text: " + text.lineSequence().firstOrNull().orEmpty().take(24)
    override fun moved(dx: Float, dy: Float) = copy(x = x + dx, y = y + dy)
    override fun resized(r: NRect, pageAspect: Float): PageObject {
        val k = if (h > 0f) r.h / h else 1f
        return copy(x = r.l, y = r.t, sizePt = (sizePt * k).coerceIn(2f, 400f), w = w * k, h = h * k)
    }
    override fun withFlags(visible: Boolean, locked: Boolean) = copy(visible = visible, locked = locked)
    override fun copyWithNewId(dx: Float, dy: Float) = copy(id = newId(), x = x + dx, y = y + dy)
}

data class InkObj(
    override val id: Long = newId(),
    val strokes: List<List<Pair<Float, Float>>>,
    val color: Int = 0xFF1F3AA8.toInt(),
    val widthPt: Float = 2f,
    val alpha: Float = 1f,
    val kind: InkKind = InkKind.PEN,
    override val visible: Boolean = true,
    override val locked: Boolean = false,
) : PageObject {
    override val bounds: NRect get() = NRect.bounding(strokes.flatten())
    override val label get() = when (kind) { InkKind.PEN -> "Drawing"; InkKind.MARKER -> "Highlight"; InkKind.SIGNATURE -> "Signature" }
    override fun moved(dx: Float, dy: Float) = copy(strokes = strokes.map { s -> s.map { (x, y) -> (x + dx) to (y + dy) } })
    override fun resized(r: NRect, pageAspect: Float): PageObject {
        val o = bounds
        val sx = if (o.w > 1e-6f) r.w / o.w else 1f
        val sy = if (o.h > 1e-6f) r.h / o.h else 1f
        return copy(strokes = strokes.map { s -> s.map { (x, y) -> (r.l + (x - o.l) * sx) to (r.t + (y - o.t) * sy) } })
    }
    override fun withFlags(visible: Boolean, locked: Boolean) = copy(visible = visible, locked = locked)
    override fun copyWithNewId(dx: Float, dy: Float) = (moved(dx, dy) as InkObj).copy(id = newId())
}

enum class InkKind { PEN, MARKER, SIGNATURE }

data class ShapeObj(
    override val id: Long = newId(),
    val kind: ShapeKind,
    /** For LINE/ARROW the line runs from (x1,y1) to (x2,y2); for others it is the box. */
    val x1: Float, val y1: Float, val x2: Float, val y2: Float,
    val color: Int = 0xFFB3261E.toInt(),
    val fill: Int? = null,
    val widthPt: Float = 2f,
    override val visible: Boolean = true,
    override val locked: Boolean = false,
) : PageObject {
    override val bounds get() = NRect.of(x1, y1, x2, y2)
    override val label get() = kind.label
    override fun moved(dx: Float, dy: Float) = copy(x1 = x1 + dx, y1 = y1 + dy, x2 = x2 + dx, y2 = y2 + dy)
    override fun resized(r: NRect, pageAspect: Float): PageObject {
        val o = bounds
        fun mx(x: Float) = if (o.w > 1e-6f) r.l + (x - o.l) / o.w * r.w else r.l
        fun my(y: Float) = if (o.h > 1e-6f) r.t + (y - o.t) / o.h * r.h else r.t
        return copy(x1 = mx(x1), y1 = my(y1), x2 = mx(x2), y2 = my(y2))
    }
    override fun withFlags(visible: Boolean, locked: Boolean) = copy(visible = visible, locked = locked)
    override fun copyWithNewId(dx: Float, dy: Float) = (moved(dx, dy) as ShapeObj).copy(id = newId())
}

data class ImageObj(
    override val id: Long = newId(),
    val rect: NRect,
    /** Absolute path of a PNG copy in app storage. */
    val path: String,
    val opacity: Float = 1f,
    override val visible: Boolean = true,
    override val locked: Boolean = false,
) : PageObject {
    override val bounds get() = rect
    override val label get() = "Image"
    override fun moved(dx: Float, dy: Float) = copy(rect = rect.offset(dx, dy))
    override fun resized(r: NRect, pageAspect: Float) = copy(rect = r)
    override fun withFlags(visible: Boolean, locked: Boolean) = copy(visible = visible, locked = locked)
    override fun copyWithNewId(dx: Float, dy: Float) = copy(id = newId(), rect = rect.offset(dx, dy))
}

data class RedactObj(
    override val id: Long = newId(),
    val rect: NRect,
    override val visible: Boolean = true,
    override val locked: Boolean = false,
) : PageObject {
    override val bounds get() = rect
    override val label get() = "Redaction"
    override fun moved(dx: Float, dy: Float) = copy(rect = rect.offset(dx, dy))
    override fun resized(r: NRect, pageAspect: Float) = copy(rect = r)
    override fun withFlags(visible: Boolean, locked: Boolean) = copy(visible = visible, locked = locked)
    override fun copyWithNewId(dx: Float, dy: Float) = copy(id = newId(), rect = rect.offset(dx, dy))
}

enum class MarkKind(val label: String) { HIGHLIGHT("Highlight"), UNDERLINE("Underline"), STRIKE("Strikethrough"), SQUIGGLY("Squiggly") }

/** Text markup over the document's own text: one rectangle per line it covers. */
data class MarkObj(
    override val id: Long = newId(),
    val kind: MarkKind,
    val lines: List<NRect>,
    val color: Int,
    /** The words it marks, for the comments list. */
    val text: String = "",
    override val visible: Boolean = true,
    override val locked: Boolean = false,
) : PageObject {
    override val bounds: NRect get() = NRect(lines.minOf { it.l }, lines.minOf { it.t }, lines.maxOf { it.r }, lines.maxOf { it.b })
    override val label get() = kind.label
    override fun moved(dx: Float, dy: Float) = copy(lines = lines.map { it.offset(dx, dy) })
    override fun resized(r: NRect, pageAspect: Float): PageObject {
        val o = bounds
        val sx = if (o.w > 1e-6f) r.w / o.w else 1f
        val sy = if (o.h > 1e-6f) r.h / o.h else 1f
        return copy(lines = lines.map { NRect(r.l + (it.l - o.l) * sx, r.t + (it.t - o.t) * sy, r.l + (it.r - o.l) * sx, r.t + (it.b - o.t) * sy) })
    }
    override fun withFlags(visible: Boolean, locked: Boolean) = copy(visible = visible, locked = locked)
    override fun copyWithNewId(dx: Float, dy: Float) = (moved(dx, dy) as MarkObj).copy(id = newId())
}

/**
 * A text box: words in a box with an optional border and fill. With a [target] it is a callout,
 * with a pointer line from the box to that point.
 */
data class NoteObj(
    override val id: Long = newId(),
    val rect: NRect,
    val text: String,
    val sizePt: Float = 11f,
    val textColor: Int = 0xFF23262E.toInt(),
    val border: Int? = 0xFF3346F0.toInt(),
    val fill: Int? = 0xFFFFFFFF.toInt(),
    val target: Pair<Float, Float>? = null,
    override val visible: Boolean = true,
    override val locked: Boolean = false,
) : PageObject {
    override val bounds get() = rect
    override val label get() = (if (target != null) "Callout" else "Text box") + ": " + text.lineSequence().firstOrNull().orEmpty().take(24)
    override fun moved(dx: Float, dy: Float) = copy(rect = rect.offset(dx, dy), target = target?.let { (x, y) -> (x + dx) to (y + dy) })
    override fun resized(r: NRect, pageAspect: Float) = copy(rect = r)
    override fun withFlags(visible: Boolean, locked: Boolean) = copy(visible = visible, locked = locked)
    override fun copyWithNewId(dx: Float, dy: Float) = (moved(dx, dy) as NoteObj).copy(id = newId())
}

/** A rubber stamp: words in a rounded frame with an optional date line, or a saved picture. */
data class StampObj(
    override val id: Long = newId(),
    val rect: NRect,
    val text: String,
    val color: Int,
    val sub: String? = null,
    /** PNG in app storage for a picture stamp. */
    val imagePath: String? = null,
    override val visible: Boolean = true,
    override val locked: Boolean = false,
) : PageObject {
    override val bounds get() = rect
    override val label get() = "Stamp: " + text.take(24)
    override fun moved(dx: Float, dy: Float) = copy(rect = rect.offset(dx, dy))
    override fun resized(r: NRect, pageAspect: Float) = copy(rect = r)
    override fun withFlags(visible: Boolean, locked: Boolean) = copy(visible = visible, locked = locked)
    override fun copyWithNewId(dx: Float, dy: Float) = copy(id = newId(), rect = rect.offset(dx, dy))
}

/** Splits [text] into lines no wider than [maxW], measured by [width]. Explicit line breaks are kept. */
fun wrapText(text: String, maxW: Float, width: (String) -> Float): List<String> {
    val out = ArrayList<String>()
    for (para in text.split('\n')) {
        var line = ""
        for (word in para.split(' ')) {
            val trial = if (line.isEmpty()) word else "$line $word"
            if (line.isNotEmpty() && width(trial) > maxW) { out.add(line); line = word } else line = trial
        }
        out.add(line)
    }
    return out
}

/** Moves every point of [o] through [f] (normalized display space). Sizes in points stay as they are. */
fun PageObject.mapped(f: (Float, Float) -> Pair<Float, Float>): PageObject {
    fun r(n: NRect): NRect { val (a, b) = f(n.l, n.t); val (c, d) = f(n.r, n.b); return NRect.of(a, b, c, d) }
    return when (this) {
        is TextObj -> { val (x2, y2) = f(x, y); val (x3, y3) = f(x + w, y + h); copy(x = x2, y = y2, w = x3 - x2, h = y3 - y2) }
        is InkObj -> copy(strokes = strokes.map { s -> s.map { (x, y) -> f(x, y) } })
        is ShapeObj -> { val (a, b) = f(x1, y1); val (c, d) = f(x2, y2); copy(x1 = a, y1 = b, x2 = c, y2 = d) }
        is ImageObj -> copy(rect = r(rect))
        is RedactObj -> copy(rect = r(rect))
        is MarkObj -> copy(lines = lines.map { r(it) })
        is NoteObj -> copy(rect = r(rect), target = target?.let { (x, y) -> f(x, y) })
        is StampObj -> copy(rect = r(rect))
    }
}

package app.exopdf

import app.exopdf.pdf.PageGeometry
import org.junit.Assert.assertEquals
import org.junit.Test

class GeometryTest {
    private val eps = 1e-3f

    @Test
    fun roundTripsForEveryRotation() {
        for (rot in listOf(0, 90, 180, 270)) {
            val g = PageGeometry(10f, 20f, 600f, 800f, rot)
            for ((ux, uy) in listOf(10f to 20f, 610f to 820f, 300f to 500f, 47f to 777f)) {
                val (nx, ny) = g.toDisplay(ux, uy)
                val (bx, by) = g.toUser(nx, ny)
                assertEquals("rot $rot x", ux, bx, eps)
                assertEquals("rot $rot y", uy, by, eps)
            }
        }
    }

    @Test
    fun displayTopLeftIsWhereTheReaderSeesIt() {
        // Unrotated: display top-left is the user-space top-left corner of the crop box.
        assertEquals(10f to 820f, PageGeometry(10f, 20f, 600f, 800f, 0).toUser(0f, 0f))
        // Rotated 90 clockwise: the reader's top-left is the user-space bottom-left corner.
        val p = PageGeometry(0f, 0f, 600f, 800f, 90).toUser(0f, 0f)
        assertEquals(0f, p.first, eps); assertEquals(0f, p.second, eps)
    }

    @Test
    fun matrixAgreesWithToUser() {
        for (rot in listOf(0, 90, 180, 270)) {
            val g = PageGeometry(5f, 7f, 600f, 800f, rot)
            val m = g.displayToUserMatrix()
            for ((nx, ny) in listOf(0f to 0f, 1f to 1f, 0.25f to 0.75f)) {
                // Display points in PDF units with y up.
                val px = nx * g.displayW
                val qy = g.displayH - ny * g.displayH
                val ux = m[0] * px + m[2] * qy + m[4]
                val uy = m[1] * px + m[3] * qy + m[5]
                val (ex, ey) = g.toUser(nx, ny)
                assertEquals("rot $rot", ex, ux, eps)
                assertEquals("rot $rot", ey, uy, eps)
            }
        }
    }
}

package app.exopdf

import androidx.compose.ui.graphics.Color
import app.exopdf.ui.Exo
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** True black (AMOLED) is an option on top of Dark: backgrounds go black, text and accents stay. */
class AmoledTest {
    @After fun reset() { Exo.dark = false; Exo.amoled = false }

    @Test
    fun trueBlackTurnsBackgroundsBlack() {
        Exo.dark = true; Exo.amoled = true
        assertEquals(Color.Black, Exo.Porcelain)
        assertEquals(Color.Black, Exo.Bench)
        assertEquals(Color.Black, Exo.BenchBar)
    }

    @Test
    fun textAndAccentsStayTheSame() {
        Exo.dark = true; Exo.amoled = false
        val ink = Exo.Ink; val cobalt = Exo.Cobalt
        Exo.amoled = true
        assertEquals(ink, Exo.Ink)
        assertEquals(cobalt, Exo.Cobalt)
    }

    @Test
    fun trueBlackDoesNothingInLight() {
        Exo.dark = false; Exo.amoled = true
        assertNotEquals(Color.Black, Exo.Porcelain)
    }
}

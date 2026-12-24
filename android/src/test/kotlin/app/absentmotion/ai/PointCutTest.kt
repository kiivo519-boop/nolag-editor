package app.absentmotion.ai

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PointCutTest {
    private val side = 64

    /** The model of the tests: the thing under the point is every pixel of the same colour. */
    private class SameColour(override val every: Int = 1) : PointMasks {
        val asked = ArrayList<Tap>()
        override suspend fun mask(argb: IntArray, width: Int, height: Int, at: Tap): ByteArray {
            asked += at
            val colour = argb[(at.second * height).toInt() * width + (at.first * width).toInt()]
            return ByteArray(argb.size) { if (argb[it] == colour && colour != 0) -1 else 0 }
        }
        override fun close() = Unit
    }

    private fun picture(vararg boxes: Triple<IntRange, IntRange, Int>) = IntArray(side * side) { p ->
        boxes.firstOrNull { (xs, ys, _) -> p % side in xs && p / side in ys }?.third ?: 0
    }

    private fun matte(vararg boxes: Pair<IntRange, IntRange>) = ByteArray(side * side) { p ->
        if (boxes.any { (xs, ys) -> p % side in xs && p / side in ys }) -1 else 0
    }

    private fun ByteArray.at(x: Int, y: Int) = this[y * side + x].toInt() and 0xFF

    @Test fun aThingTheAutomaticMatteMissedIsCutOut() = runBlocking {
        val cutter = ZoneCutter(SameColour(), listOf(0.2f to 0.5f))
        val out = cutter.cut(picture(Triple(5..20, 20..45, 7)), side, side) { matte(40..60 to 10..50) }
        assertTrue(cutter.found)
        assertEquals(255, out.at(12, 30))
        assertEquals(0, out.at(50, 30))
    }

    @Test fun oneOfTwoMergedThingsIsKeptAlone() = runBlocking {
        val two = picture(Triple(5..25, 10..50, 7), Triple(26..50, 10..50, 9))
        val out = ZoneCutter(SameColour(), listOf(0.2f to 0.5f)).cut(two, side, side) { matte(5..50 to 10..50) }
        assertEquals(255, out.at(12, 30))
        assertEquals(0, out.at(45, 30))
    }

    @Test fun theEdgeOfTheMatteIsKeptWhereItHoldsTheThing() = runBlocking {
        val alpha = matte(5..25 to 10..50).also { it[30 * side + 26] = 100 }
        val out = ZoneCutter(SameColour(), listOf(0.2f to 0.5f)).cut(picture(Triple(5..25, 10..50, 7)), side, side) { alpha }
        assertEquals(100, out.at(26, 30))
    }

    @Test fun theThingIsFollowedWhileItMoves() = runBlocking {
        val model = SameColour()
        val cutter = ZoneCutter(model, listOf(0.1f to 0.5f))
        var out = ByteArray(0)
        for (x in 0..40 step 4) out = cutter.cut(picture(Triple(x..x + 14, 20..40, 7)), side, side) { matte() }
        assertEquals(255, out.at(47, 30))
        assertEquals(0, out.at(10, 30))
        assertTrue(model.asked.last().first > 0.6f)
    }

    @Test fun aFrameWithoutTheThingIsEmptyAndItIsPickedUpAgain() = runBlocking {
        val cutter = ZoneCutter(SameColour(), listOf(0.2f to 0.5f))
        val shown = picture(Triple(5..20, 20..45, 7))
        cutter.cut(shown, side, side) { matte() }
        assertTrue(cutter.cut(picture(), side, side) { matte(40..60 to 10..50) }.all { it.toInt() == 0 })
        assertEquals(255, cutter.cut(shown, side, side) { matte() }.at(12, 30))
    }

    @Test fun theAutomaticMatteStaysUntilSomethingIsFound() = runBlocking {
        val cutter = ZoneCutter(SameColour(), listOf(0.9f to 0.9f))
        val alpha = matte(5..20 to 20..45)
        assertTrue(alpha.contentEquals(cutter.cut(picture(Triple(5..20, 20..45, 7)), side, side) { alpha }))
        assertFalse(cutter.found)
    }

    @Test fun severalTapsKeepSeveralThings() = runBlocking {
        val two = picture(Triple(5..20, 10..50, 7), Triple(40..55, 10..50, 9))
        val out = ZoneCutter(SameColour(), listOf(0.2f to 0.5f, 0.75f to 0.5f)).cut(two, side, side) { matte() }
        assertEquals(255, out.at(12, 30))
        assertEquals(255, out.at(48, 30))
        assertEquals(0, out.at(30, 30))
    }

    @Test fun aHeavyModelLooksAtEveryOtherFrameOnlyWhereTheMatteDrawsTheEdge() = runBlocking {
        val shown = picture(Triple(5..25, 10..50, 7))
        val heavy = SameColour(every = 2)
        ZoneCutter(heavy, listOf(0.2f to 0.5f)).let { c -> repeat(4) { c.cut(shown, side, side) { matte(5..25 to 10..50) } } }
        assertEquals(2, heavy.asked.size)
        val alone = SameColour(every = 2)
        ZoneCutter(alone, listOf(0.2f to 0.5f)).let { c -> repeat(4) { c.cut(shown, side, side) { matte() } } }
        assertEquals(4, alone.asked.size)
    }

    @Test fun theNextTapStaysOnABentThing() {
        val bent = ByteArray(side * side) { p -> val x = p % side; val y = p / side; if (x in 4..12 && y in 4..60 || y in 52..60 && x in 4..60) -1 else 0 }
        val (u, v) = followedTap(bent, side, side, 0.5f to 0.5f)
        assertEquals(-1, bent[(v * side).toInt() * side + (u * side).toInt()].toInt())
    }

    @Test fun theModelsLargestTrustedMaskUnderThePointWins() {
        val low = 4
        val logits = FloatArray(3 * low * low) { -1f }
        logits[5] = 1f
        for (p in listOf(5, 6, 9, 10)) logits[low * low + p] = 1f
        for (p in 0 until low * low) if (p != 5) logits[2 * low * low + p] = 1f
        assertEquals(1, SamPointMasks.wholest(logits, floatArrayOf(0.92f, 0.9f, 0.99f), 3, low, 1, 1))
        assertEquals(0, SamPointMasks.wholest(logits, floatArrayOf(0.92f, 0.7f, 0.99f), 3, low, 1, 1))
        assertEquals(null, SamPointMasks.wholest(FloatArray(16) { -1f }, floatArrayOf(1f), 1, low, 1, 1))
    }
}

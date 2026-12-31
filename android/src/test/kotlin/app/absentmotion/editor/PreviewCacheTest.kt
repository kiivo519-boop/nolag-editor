package app.absentmotion.editor

import app.absentmotion.model.Scene
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewCacheTest {
    private val mib = 1L shl 20

    private fun walk(last: Int, at: Int, fps: Int = 30, sparse: Boolean = false, cost: (Int) -> Double): Pair<List<Int>, Set<Int>> {
        val plan = HeavyFrames(last, at, fps, sparse = sparse)
        val drawn = ArrayList<Int>()
        val kept = sortedSetOf<Int>()
        while (true) {
            val frame = plan.next() ?: break
            if (frame in kept) { plan.done(frame, true); continue }
            drawn += frame
            val heavy = plan.heavy(cost(frame))
            if (heavy) kept += frame
            plan.done(frame, heavy)
            assertTrue("does not end", drawn.size <= 4 * (last + 1))
        }
        return drawn to kept
    }

    @Test fun aHeavyProjectIsPreparedFrameAfterFrameFromThePlayhead() {
        val (drawn, kept) = walk(99, 40) { 12.0 }
        assertEquals((40..99) + (0..39), drawn)
        assertEquals((0..99).toSet(), kept)
    }

    @Test fun framesAroundTheLimitStayTogether() {
        val (_, kept) = walk(299, 0, 60) { if (it % 2 == 0) 5.0 else 3.2 }
        assertEquals((0..299).toSet(), kept)
    }

    @Test fun everyThirdFrameComesFirstOnlyWhereDrawingIsFarSlower() {
        // A Galaxy A16 with Deep Glow and Auto-Shake at 60 frames a second: live drawing is twice as smooth.
        assertEquals(false, standInsHelp(60, 41.6, null))
        assertEquals(false, standInsHelp(60, null, 11.0))
        // With ten more effects it draws 14 to 22 live: a third of 60 looks no better, and in order each stretch plays at 60.
        assertEquals(false, standInsHelp(60, 14.0, null))
        assertEquals(false, standInsHelp(60, null, 75.0))
        assertEquals(true, standInsHelp(60, 6.0, null))
        assertEquals(true, standInsHelp(60, null, 200.0))
        assertEquals(false, standInsHelp(30, null, 60.0))
        assertEquals(false, standInsHelp(30, null, null))
    }

    @Test fun aNewRoundCountsWhatIsReadyFromTheStart() {
        val plan = HeavyFrames(99, 60, 30)
        for (frame in 0..49) plan.done(frame, true)
        assertEquals(0.5f, plan.progress, 0f)
        assertEquals(60, plan.next())
    }

    @Test fun framesDrawnUnseenAreNotCounted() {
        val hidden = HiddenRenders()
        hidden.start(10); hidden.start(12)
        assertEquals(5L, hidden.count(15))
        hidden.stop(18); hidden.stop(30)
        assertEquals(8L, hidden.count(40))
    }

    @Test fun aVeryHeavyProjectFirstGetsEveryThirdFrameFromThePlayheadAndThenTheRest() {
        val (drawn, kept) = walk(99, 40, sparse = true) { 80.0 }
        val first = (40..99 step 3) + 99 + (0..39 step 3)
        assertEquals(first.distinct(), drawn.take(first.distinct().size))
        assertEquals((0..99).toSet(), kept)
        assertEquals(100, drawn.size)
    }

    @Test fun theProgressReachesTheEndAlsoWhenLightPartsAreSkipped() {
        val plan = HeavyFrames(299, 50, 30)
        var before = 0f
        while (true) {
            val frame = plan.next() ?: break
            assertTrue(plan.progress >= before)
            before = plan.progress
            plan.done(frame, frame in 100..161)
        }
        assertEquals(1f, plan.progress, 0f)
    }

    @Test fun everyFrameIsKeptWhenAllAreWanted() {
        val plan = HeavyFrames(20, 0, 30, all = true)
        var drawn = 0
        while (true) { val frame = plan.next() ?: break; drawn++; plan.done(frame, plan.heavy(1.0)) }
        assertEquals(21, drawn)
    }

    @Test fun shortGapsBetweenPreparedFramesAreBridged() {
        assertEquals(listOf(0..9, 20..23), bridged(listOf(0..0, 3..3, 6..6, 9..9, 20..23)))
        assertEquals(emptyList<IntRange>(), bridged(emptyList()))
    }

    @Test fun aLightProjectIsOnlySampled() {
        val (drawn, kept) = walk(299, 0) { 5.0 }
        assertTrue(kept.isEmpty())
        assertTrue(drawn.size <= 101)
        assertTrue(299 in drawn)
    }

    @Test fun aHeavyPartIsPreparedFromItsFirstFrame() {
        val (_, kept) = walk(299, 0) { if (it in 100..161) 60.0 else 5.0 }
        assertEquals((100..161).toSet(), kept)
        val (_, around) = walk(299, 130) { if (it in 100..161) 60.0 else 5.0 }
        assertEquals((100..161).toSet(), around)
    }

    @Test fun aProjectThatJustPlayedAtItsRateIsOnlyPreparedWhereItIsClearlySlower() {
        assertEquals(true, HeavyFrames(99, 0, 60).heavy(7.0))
        assertEquals(false, HeavyFrames(99, 0, 60, easy = true).heavy(7.0))
        assertEquals(true, HeavyFrames(99, 0, 60, easy = true).heavy(25.0))
    }

    @Test fun preparedFramesAreFourHundredEightyLinesAtMost() {
        assertEquals(480 to 853, heavyFrameSize(1080, 1920))
        assertEquals(853 to 480, heavyFrameSize(1920, 1080))
        assertEquals(480 to 480, heavyFrameSize(1080, 1080))
        assertEquals(320 to 240, heavyFrameSize(320, 240))
    }

    @Test fun theDiskStoreUsesFreedRoomAgain() {
        val file = java.io.File.createTempFile("frames", ".bin")
        FrameStore(0, 1 shl 20, file).use { store ->
            for (i in 0 until 20) assertTrue(store.put(i, ByteArray(100) { i.toByte() }))
            val full = file.length()
            repeat(5) { round ->
                store.removeWhere { it in 5..14 }
                for (i in 5..14) assertTrue(store.put(i, ByteArray(90) { (i + round).toByte() }))
            }
            assertEquals(full, file.length())
            for (i in 0..4) assertArrayEquals(ByteArray(100) { i.toByte() }, store[i])
            for (i in 5..14) assertArrayEquals(ByteArray(90) { (i + 4).toByte() }, store[i])
        }
    }

    @Test fun theBudgetIsAShareOfTheMemoryClassWithAHardCap() {
        assertEquals(256 * mib * 15 / 100, previewCacheBudget(256, lowRam = false, compatible = false))
        assertEquals(256 * mib * 12 / 100, previewCacheBudget(256, lowRam = false, compatible = true))
        assertEquals(128 * mib * 8 / 100, previewCacheBudget(128, lowRam = true, compatible = false))
        assertEquals(256 * mib, previewCacheBudget(4096, lowRam = false, compatible = false))
        assertTrue(previewCacheBudget(0, lowRam = true, compatible = true) > 0)
    }

    @Test fun computersWithEightGigabytesOrLessKeepASixteenthOfTheirMemoryForRawFrames() {
        val gib = 1L shl 30
        assertEquals(6 * gib / 16, rawStoreBudget(3600 * mib, 6 * gib))
        assertEquals(8 * gib / 16, rawStoreBudget(4 * gib, 8 * gib))
        assertEquals(16 * gib / 8, rawStoreBudget(16 * gib, 16 * gib))
    }

    @Test fun theFrameSizeFollowsThePreviewQualityAndNeverUpscales() {
        assertEquals(540 to 960, cacheFrameSize(1080, 1920, 0.5f, 1))
        assertEquals(270 to 480, cacheFrameSize(1080, 1920, 0.5f, 2))
        assertEquals(135 to 240, cacheFrameSize(1080, 1920, 0.5f, 4))
        assertEquals(1080 to 1920, cacheFrameSize(1080, 1920, 3f, 1))
        assertEquals(1920 to 1080, cacheFrameSize(3840, 2160, 1f, 1))
        assertEquals(960 to 540, cacheFrameSize(3840, 2160, 0f, 2))
    }

    @Test fun theWholeProjectIsRenderedWhenItFits() {
        assertEquals(0..299, renderRange(299, 120, 300))
        assertEquals(0..299, renderRange(299, 0, 10_000))
        assertEquals(0..0, renderRange(0, 0, 5))
    }

    @Test fun aLongProjectIsRenderedFromThePlayheadUpToTheBudget() {
        assertEquals(120..219, renderRange(899, 120, 100))
        assertEquals(800..899, renderRange(899, 880, 100))
        assertEquals(0..99, renderRange(899, -5, 100))
        assertEquals(50..50, renderRange(899, 50, 0))
    }

    @Test fun theRenderedRangeIsTheCappedOneSoProgressCountsOnlyTheFramesThatAreRendered() {
        val budget = 38 * mib
        val fit = framesThatFit(budget, 620, 1100)
        val range = previewRange(7199, 1000, budget, 620, 1100)
        assertEquals(1000 until 1000 + fit, range)
        assertTrue(range.last < 7199)
        assertEquals(0..299, previewRange(299, 120, budget, 620, 1100))
    }

    @Test fun theFrameEstimateLeavesRoomForEveryFrame() {
        val budget = 38 * mib
        val frames = framesThatFit(budget, 620, 1100)
        assertTrue(frames in 300..700)
        assertEquals(1, framesThatFit(10, 4000, 4000))
    }

    @Test fun theStoreKeepsFramesInOrderAndStopsAtTheBudget() {
        val store = FrameStore(40, 25)
        assertFalse(39 in store)
        assertTrue(store.add(ByteArray(10) { 1 }))
        assertTrue(store.add(ByteArray(10) { 2 }))
        assertFalse(store.add(ByteArray(10) { 3 }))
        assertEquals(2, store.count)
        assertEquals(20L, store.bytes)
        assertEquals(40, store.first)
        assertEquals(41, store.last)
        assertTrue(40 in store && 41 in store)
        assertFalse(42 in store)
        assertEquals(2.toByte(), store[41]!![0])
        assertNull(store[42])
        assertNull(store[39])
    }

    @Test fun theRunsListIsReusedUntilAFrameChanges() {
        val store = FrameStore(0, 1 shl 20)
        store.put(0, byteArrayOf(1))
        store.put(2, byteArrayOf(2))
        val first = store.runs()
        assertEquals(listOf(0..0, 2..2), first)
        assertSame(first, store.runs())
        store.put(1, byteArrayOf(3))
        assertEquals(listOf(0..2), store.runs())
    }

    @Test fun anyEditQualityOrEmojiChangeOutdatesTheCacheAndUndoBringsItBack() {
        val xml = """<scene width="100" height="100" fps="30" totalTime="1000"><shape id="1" startTime="0" endTime="999"><fillColor value="#ffff0000"/></shape></scene>"""
        val scene = Scene.parse(xml)
        val key = CacheKey("p", scene, 1, "system")
        val edited = Scene(scene.node.copy(attrs = scene.node.attrs + ("bgcolor" to "#ff00ff00")))
        assertEquals(key, CacheKey("p", Scene.parse(xml), 1, "system"))
        assertNotEquals(key, CacheKey("p", edited, 1, "system"))
        assertNotEquals(key, CacheKey("p", scene, 2, "system"))
        assertNotEquals(key, CacheKey("p", scene, 1, "android"))
        assertNotEquals(key, CacheKey("p", scene, 1, "custom:a.ttf:100:1"))
        assertNotEquals(CacheKey("p", scene, 1, "custom:a.ttf:100:1"), CacheKey("p", scene, 1, "custom:b.ttf:100:1"))
        assertNotEquals(CacheKey("p", scene, 1, "custom:a.ttf:100:1"), CacheKey("p", scene, 1, "custom:a.ttf:101:1"))
        assertNotEquals(key, CacheKey("q", scene, 1, "system"))
        assertEquals(key, CacheKey("p", Scene(edited.node.copy(attrs = edited.node.attrs - "bgcolor")), 1, "system"))
    }

    @Test fun theLineStaysUpWhileTheCacheCatchesUpWithAnEdit() {
        val scene = Scene.parse("""<scene width="100" height="100" fps="30" totalTime="1000"><shape id="1" startTime="0" endTime="999"/></scene>""")
        val edited = Scene(scene.node.copy(attrs = scene.node.attrs + ("bgcolor" to "#ff00ff00")))
        val cached = CacheKey("p", scene, 1, "system")
        assertTrue(cacheBarShows(cached, CacheKey("p", scene, 2, "system"), catchingUp = false))
        assertTrue(cacheBarShows(cached, CacheKey("p", edited, 1, "system"), catchingUp = true))
        assertFalse(cacheBarShows(cached, CacheKey("p", edited, 1, "system"), catchingUp = false))
        assertFalse(cacheBarShows(cached, CacheKey("p", edited, 2, "system"), catchingUp = true))
        assertFalse(cacheBarShows(cached, CacheKey("p", edited, 1, "system", group = listOf(1L)), catchingUp = true))
        assertFalse(cacheBarShows(cached, CacheKey("q", scene, 1, "system"), catchingUp = true))
    }

    @Test fun aReplacedPictureOrNewFontOutdatesTheCache() {
        val scene = Scene.parse("""<scene width="100" height="100" fps="30" totalTime="1000"><shape id="1" startTime="0" endTime="999" fillType="media" fillImage="file:///a.png"/></scene>""")
        assertNotEquals(CacheKey("p", scene, 1, "system", 3), CacheKey("p", scene, 1, "system", 4))
        assertEquals(CacheKey("p", scene, 1, "system", 4), CacheKey("p", Scene(scene.node), 1, "system", 4))
    }

    @Test fun decodedPlaybackFramesAreChargedToTheBudget() {
        assertEquals(38 * mib - 7 * 4L * 1000 * 500, storeBudget(38 * mib, 1000, 500))
        assertEquals(10 * mib / 4, storeBudget(10 * mib, 1920, 1080))
    }

    @Test fun opaquePixelsStayAndTransparentOnesShowTheChecker() {
        val opaque = byteArrayOf(10, 20, 30, -1, 40, 50, 60, -1)
        assertFalse(flattenOnChecker(opaque, 2, 1, 1f))
        assertArrayEquals(byteArrayOf(10, 20, 30, -1, 40, 50, 60, -1), opaque)

        val clear = ByteArray(2 * 1 * 4)
        assertTrue(flattenOnChecker(clear, 2, 1, 1f))
        assertEquals(0xe5, clear[0].toInt() and 0xff)
        assertEquals(0xcc, clear[4].toInt() and 0xff)
        assertEquals(-1, clear[3].toInt())
        assertEquals(-1, clear[7].toInt())

        val half = byteArrayOf(255.toByte(), 0, 0, 128.toByte())
        flattenOnChecker(half, 1, 1, 25f)
        assertEquals((255 * 128 + 0xe5 * 127 + 127) / 255, half[0].toInt() and 0xff)
        assertEquals((0xe5 * 127 + 127) / 255, half[1].toInt() and 0xff)
    }

    @Test fun framesStoredOnDiskComeBackIntactAndTheFileGoesAwayOnClose() {
        val file = java.io.File.createTempFile("preview-cache-", ".bin")
        val store = FrameStore(10, 10, file)
        assertTrue(store.add(byteArrayOf(1, 2, 3)))
        assertTrue(store.add(byteArrayOf(4, 5)))
        assertFalse(store.add(byteArrayOf(6, 7, 8, 9, 10, 11)))
        assertEquals(2, store.count)
        assertEquals(11, store.last)
        assertArrayEquals(byteArrayOf(1, 2, 3), store[10])
        assertArrayEquals(byteArrayOf(4, 5), store[11])
        assertNull(store[12])
        store.close()
        assertFalse(file.exists())
    }

    @Test fun diskBudgetKeepsAReserveFreeAndHasACap() {
        val mib = 1L shl 20
        assertEquals(0L, diskBudget(512 * mib))
        assertEquals(256 * mib, diskBudget(2048 * mib))
        assertEquals(1024 * mib, diskBudget(100_000 * mib))
    }
}

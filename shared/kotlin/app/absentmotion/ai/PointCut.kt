package app.absentmotion.ai

import android.content.Context
import android.graphics.Bitmap
import kotlinx.coroutines.CancellationException
import java.io.Closeable
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Finds the whole thing under a point of a picture: 0..255 for each pixel, high where it is. */
internal interface PointMasks : Closeable {
    /** One frame in this many is looked at where the automatic matte draws the edge: a heavy model may leave frames out. */
    val every: Int get() = 1

    suspend fun mask(argb: IntArray, width: Int, height: Int, at: Tap): ByteArray
}

/** A thing the user tapped, as a small mask over the whole picture. */
internal class PickedZone(val width: Int, val height: Int, val mask: ByteArray) {
    val solid: Int by lazy { mask.count { (it.toInt() and 0xFF) > 127 } }
    val empty: Boolean get() = solid * 1000 < width * height

    private val near: ByteArray by lazy { widened(mask, width, height, max(2, (min(width, height) * 0.03f).roundToInt())) }

    /**
     * Cuts the automatic matte [alpha], which has the finer edge, down to this zone. Without one the zone itself is the matte.
     */
    fun cut(alpha: ByteArray?, w: Int, h: Int): ByteArray {
        val out = ByteArray(w * h)
        val source = if (alpha != null) near else mask
        for (y in 0 until h) {
            val sy = ((y + 0.5f) * height / h - 0.5f).coerceIn(0f, height - 1f)
            val y0 = sy.toInt()
            val y1 = min(y0 + 1, height - 1)
            val fy = sy - y0
            for (x in 0 until w) {
                val sx = ((x + 0.5f) * width / w - 0.5f).coerceIn(0f, width - 1f)
                val x0 = sx.toInt()
                val x1 = min(x0 + 1, width - 1)
                val fx = sx - x0
                fun at(px: Int, py: Int) = source[py * width + px].toInt() and 0xFF
                val v = (at(x0, y0) * (1 - fx) + at(x1, y0) * fx) * (1 - fy) + (at(x0, y1) * (1 - fx) + at(x1, y1) * fx) * fy
                val p = y * w + x
                out[p] = if (alpha != null) ((alpha[p].toInt() and 0xFF) * v / 255f + 0.5f).toInt().toByte()
                else ((v - EDGE_FROM) * 255f / (EDGE_TO - EDGE_FROM)).coerceIn(0f, 255f).roundToInt().toByte()
            }
        }
        return out
    }

    /** Whether the automatic matte already covers most of the zone. */
    fun heldBy(alpha: ByteArray, w: Int, h: Int): Boolean {
        var shared = 0
        for (y in 0 until height) for (x in 0 until width) {
            if ((mask[y * width + x].toInt() and 0xFF) <= 127) continue
            val px = ((x + 0.5f) * w / width).toInt().coerceIn(0, w - 1)
            val py = ((y + 0.5f) * h / height).toInt().coerceIn(0, h - 1)
            if ((alpha[py * w + px].toInt() and 0xFF) > 127) shared++
        }
        return shared >= solid * MATTE_SHARE
    }

    companion object {
        private const val MATTE_SHARE = 0.8f
        private const val EDGE_FROM = 90f
        private const val EDGE_TO = 165f
    }
}

/** Every pixel takes the highest value within [reach] of it, along rows and then columns. */
internal fun widened(mask: ByteArray, width: Int, height: Int, reach: Int): ByteArray {
    val rows = ByteArray(mask.size)
    for (y in 0 until height) for (x in 0 until width) {
        var top = 0
        for (k in max(0, x - reach)..min(width - 1, x + reach)) top = max(top, mask[y * width + k].toInt() and 0xFF)
        rows[y * width + x] = top.toByte()
    }
    val out = ByteArray(mask.size)
    for (y in 0 until height) for (x in 0 until width) {
        var top = 0
        for (k in max(0, y - reach)..min(height - 1, y + reach)) top = max(top, rows[k * width + x].toInt() and 0xFF)
        out[y * width + x] = top.toByte()
    }
    return out
}

/** Where to tap in the next frame: the solid pixel nearest the middle of [mask], so it stays on a bent thing; the old point when little is left. */
internal fun followedTap(mask: ByteArray, width: Int, height: Int, old: Tap): Tap {
    var sx = 0.0
    var sy = 0.0
    var n = 0
    for (y in 0 until height) for (x in 0 until width) if ((mask[y * width + x].toInt() and 0xFF) > 160) { sx += x; sy += y; n++ }
    if (n < width * height / 500 + 4) return old
    val cx = sx / n
    val cy = sy / n
    var best = -1
    var nearest = Double.MAX_VALUE
    for (y in 0 until height step 2) for (x in 0 until width step 2) {
        if ((mask[y * width + x].toInt() and 0xFF) <= 200) continue
        val d = (x - cx) * (x - cx) + (y - cy) * (y - cy)
        if (d < nearest) { nearest = d; best = y * width + x }
    }
    if (best < 0) return old
    return (best % width + 0.5f) / width to (best / width + 0.5f) / height
}

/** Cuts the tapped things out of one picture, or out of a clip frame by frame, following them. */
internal class ZoneCutter(private val model: PointMasks, taps: List<Tap>, private val side: Int = ZONE_SIDE) {
    private val at = taps.toMutableList()

    /** Whether the automatic matte is used for the edges; settled on the first frame that shows the thing, so the edge never flickers. */
    private var byMatte: Boolean? = null
    private var last: PickedZone? = null
    private var since = 0

    /** False until something was found under a tap. */
    val found: Boolean get() = byMatte != null

    /** The matte of the tapped things. Before anything is found it is the automatic one, unchanged; a frame without them is empty. */
    suspend fun cut(argb: IntArray, width: Int, height: Int, matte: suspend () -> ByteArray): ByteArray {
        val held = last.takeIf { byMatte == true && ++since < model.every }
        val zone = held ?: zone(argb, width, height).also { last = it; since = 0 }
        if (zone == null) return if (found) ByteArray(width * height) else matte()
        if (byMatte == false) return zone.cut(null, width, height)
        val alpha = matte()
        if (alpha.size != width * height) return alpha
        val use = byMatte ?: zone.heldBy(alpha, width, height).also { byMatte = it }
        return zone.cut(alpha.takeIf { use }, width, height)
    }

    suspend fun zone(argb: IntArray, width: Int, height: Int): PickedZone? {
        val k = min(1.0, side.toDouble() / max(width, height))
        val w = max(1, (width * k).roundToInt())
        val h = max(1, (height * k).roundToInt())
        val small = resample(argb, width, height, w, h)
        val all = ByteArray(w * h)
        for (i in at.indices) {
            val mask = model.mask(small, w, h, at[i])
            if (PickedZone(w, h, mask).empty) continue
            for (p in all.indices) if ((mask[p].toInt() and 0xFF) > (all[p].toInt() and 0xFF)) all[p] = mask[p]
            at[i] = followedTap(mask, w, h, at[i])
        }
        return PickedZone(w, h, all).takeIf { !it.empty }
    }

    companion object {
        const val ZONE_SIDE = 512
        const val PICTURE_SIDE = 1024
    }
}

/** Runs [block] with a cutter for the tapped things, or with null when there are none or the model is out of reach; the matte's own parts are used then. */
internal suspend fun <T> withZoneCutter(context: Context, taps: List<Tap>, side: Int = ZoneCutter.ZONE_SIDE, block: suspend (ZoneCutter?) -> T): T {
    if (taps.isEmpty()) return block(null)
    val model = try {
        app.absentmotion.platform.openPointMasks(context)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        noPointMasks(e)
    } catch (e: LinkageError) {
        noPointMasks(e)
    } ?: return block(null)
    return model.use { block(ZoneCutter(it, taps, side)) }
}

private fun noPointMasks(e: Throwable): PointMasks? {
    app.absentmotion.library.CrashLogs.note("point cut-out unavailable: ${e.javaClass.simpleName}")
    return null
}

/** A picture made small enough to look for the tapped things in. */
internal class PictureLook(val argb: IntArray, val width: Int, val height: Int)

/** Taken before the picture is cut out, while it still has all its colours; null when nothing was tapped. */
internal fun Cutout.look(picture: Bitmap): PictureLook? {
    if (keep.isEmpty()) return null
    val k = min(1.0, ZoneCutter.PICTURE_SIDE.toDouble() / max(picture.width, picture.height))
    val w = max(1, (picture.width * k).roundToInt())
    val h = max(1, (picture.height * k).roundToInt())
    val small = Bitmap.createScaledBitmap(picture, w, h, true)
    val pixels = IntArray(w * h)
    try { small.getPixels(pixels, 0, w, 0, 0, w, h) } finally { if (small !== picture) small.recycle() }
    return PictureLook(pixels, w, h)
}

/** [Cutout.refine] that finds what was tapped in the picture itself, not only among the parts of the matte. */
internal suspend fun Cutout.refine(context: Context, look: PictureLook?, alpha: ByteArray, width: Int, height: Int): ByteArray {
    if (look == null || alpha.size != width * height) return refine(alpha, width, height)
    val cut = withZoneCutter(context, keep, ZoneCutter.PICTURE_SIDE) { cutter ->
        cutter?.zone(look.argb, look.width, look.height)?.let { it.cut(alpha.takeIf { a -> it.heldBy(a, width, height) }, width, height) }
    }
    return if (cut == null) refine(alpha, width, height) else Cutout(edge = edge).refine(cut, width, height)
}

/** The same through MobileSAM, the model of Split into layers. It needs its download once and suits a computer. */
internal class SamPointMasks private constructor(private val encoder: AiNet, private val decoder: AiNet) : PointMasks {
    override val every: Int get() = 2

    override suspend fun mask(argb: IntArray, width: Int, height: Int, at: Tap): ByteArray {
        val (tensor, valid) = SplitLayers.input(argb, width, height)
        val (rw, rh) = valid
        val embedding = encoder.forward(listOf(Tensor(tensor, SplitLayers.SIDE, SplitLayers.SIDE, 3)), 1, EMBEDDING).single()
        val out = decoder.forward(listOf(embedding, Tensor(floatArrayOf(at.first * rw, at.second * rh), 2)), 2, 3 * SplitLayers.LOW * SplitLayers.LOW + 8)
        val (masks, scores) = if (out[0].w == SplitLayers.LOW) out[0] to out[1] else out[1] to out[0]
        val low = SplitLayers.LOW
        val vw = rw.toFloat() / SplitLayers.SIDE * low
        val vh = rh.toFloat() / SplitLayers.SIDE * low
        val pick = wholest(masks.data, scores.data, masks.c, low, (at.first * vw).toInt().coerceIn(0, low - 1), (at.second * vh).toInt().coerceIn(0, low - 1))
            ?: return ByteArray(width * height)
        val base = pick * low * low
        return ByteArray(width * height) { p ->
            val x = ((p % width + 0.5f) / width * vw).toInt().coerceIn(0, low - 1)
            val y = ((p / width + 0.5f) / height * vh).toInt().coerceIn(0, low - 1)
            (255.0 / (1.0 + exp(-masks.data[base + y * low + x].toDouble()))).roundToInt().toByte()
        }
    }

    override fun close() {
        encoder.close()
        decoder.close()
    }

    companion object {
        private const val EMBEDDING = 256 * 64 * 64

        /** Of the masks that hold the point, the largest one the model trusts nearly as much as its best. */
        fun wholest(logits: FloatArray, scores: FloatArray, count: Int, low: Int, x: Int, y: Int): Int? {
            val plane = low * low
            val holding = (0 until count).filter { logits[it * plane + y * low + x] > 0f }
            val best = holding.maxOfOrNull { scores.getOrElse(it) { 0f } } ?: return null
            return holding.filter { scores.getOrElse(it) { 0f } >= best - 0.06f }.maxByOrNull { k -> (0 until plane).count { logits[k * plane + it] > 0f } }
        }

        suspend fun open(context: Context): SamPointMasks {
            val model = SplitLayers.model
            if (!model.installed(context) && !BundledModels.install(context, model)) model.download(context) { }
            val encoder = AiNet.openStrict(context, model, ENCODER_PARAM, ENCODER_BIN)
            return try {
                SamPointMasks(encoder, AiNet.openStrict(context, model, DECODER_PARAM, DECODER_BIN))
            } catch (t: Throwable) {
                encoder.close()
                throw t
            }
        }
    }
}

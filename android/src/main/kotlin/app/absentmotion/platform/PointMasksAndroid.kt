package app.absentmotion.platform

import android.content.Context
import android.graphics.Bitmap
import app.absentmotion.ai.PointMasks
import app.absentmotion.ai.Tap
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.ByteBufferExtractor
import com.google.mediapipe.tasks.components.containers.NormalizedKeypoint
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.interactivesegmenter.InteractiveSegmenter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.ByteOrder
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Google's Magic Touch model (Apache-2.0), bundled with the app: light enough for every frame of a clip on a phone. */
private class TouchPointMasks(context: Context) : PointMasks {
    private val segmenter = InteractiveSegmenter.createFromOptions(context, InteractiveSegmenter.InteractiveSegmenterOptions.builder()
        .setBaseOptions(BaseOptions.builder().setModelAssetPath("magic_touch.tflite").build())
        .setOutputCategoryMask(false).setOutputConfidenceMasks(true).build())

    // MediaPipe 0.10.26 on Android passes the point on without marking it as a share of the picture, so it is read as pixels.
    // Both ways are tried on the first picture, and the one whose mask holds the point stays.
    private var pixels: Boolean? = null

    override suspend fun mask(argb: IntArray, width: Int, height: Int, at: Tap): ByteArray = withContext(Dispatchers.Default) {
        val bitmap = Bitmap.createBitmap(argb, width, height, Bitmap.Config.ARGB_8888)
        try {
            pixels?.let { return@withContext run(bitmap, at, it) }
            val first = run(bitmap, at, true)
            if (first.holds(width, height, at)) { pixels = true; return@withContext first }
            val second = runCatching { run(bitmap, at, false) }.getOrNull()
            if (second?.holds(width, height, at) == true) { pixels = false; second } else first
        } finally {
            bitmap.recycle()
        }
    }

    private fun ByteArray.holds(width: Int, height: Int, at: Tap): Boolean {
        val x = (at.first * width).toInt().coerceIn(0, width - 1)
        val y = (at.second * height).toInt().coerceIn(0, height - 1)
        val r = max(1, min(width, height) / 64)
        var sum = 0
        var n = 0
        for (yy in max(0, y - r)..min(height - 1, y + r)) for (xx in max(0, x - r)..min(width - 1, x + r)) { sum += this[yy * width + xx].toInt() and 0xFF; n++ }
        return sum >= 127 * n
    }

    private fun run(bitmap: Bitmap, at: Tap, pixels: Boolean): ByteArray {
        val u = at.first.coerceIn(0f, 1f)
        val v = at.second.coerceIn(0f, 1f)
        val point = if (pixels) NormalizedKeypoint.create(u * (bitmap.width - 1), v * (bitmap.height - 1)) else NormalizedKeypoint.create(u, v)
        val result = segmenter.segment(BitmapImageBuilder(bitmap).build(), InteractiveSegmenter.RegionOfInterest.create(point))
        val width = bitmap.width
        val height = bitmap.height
        val out = ByteArray(width * height)
        val masks = result.confidenceMasks().orElse(null) ?: return out
        try {
            val mask = masks.lastOrNull() ?: return out
            val values = ByteBufferExtractor.extract(mask).apply { rewind(); order(ByteOrder.nativeOrder()) }.asFloatBuffer()
            var raw = false
            for (i in 0 until values.remaining() step 7) if (values.get(i) < -0.05f || values.get(i) > 1.05f) { raw = true; break }
            for (y in 0 until height) {
                val sy = min(mask.height - 1, y * mask.height / height)
                for (x in 0 until width) {
                    val value = values.get(sy * mask.width + min(mask.width - 1, x * mask.width / width))
                    val share = if (raw) (1.0 / (1.0 + exp(-value.toDouble()))).toFloat() else value.coerceIn(0f, 1f)
                    out[y * width + x] = (share * 255f).roundToInt().toByte()
                }
            }
        } finally {
            masks.forEach { it.close() }
        }
        return out
    }

    override fun close() = segmenter.close()
}

internal suspend fun openPointMasks(context: Context): PointMasks? = withContext(Dispatchers.IO) { TouchPointMasks(context.applicationContext) }

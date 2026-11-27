package com.basira.assistant

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import com.google.mlkit.vision.objects.ObjectDetection
import com.google.mlkit.vision.objects.defaults.ObjectDetectorOptions
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions

/**
 * One thing seen by the camera.
 * dir: -1 left, 0 ahead, 1 right. dist: 0 very close, 1 close, 2 farther. area: share of the frame (0..1).
 */
class Item(val label: String?, val dir: Int, val dist: Int, val area: Float)

/** Everything found in one photo. Labels are English keys, see [Vocab]. */
class Analysis(val scene: List<String>, val items: List<Item>, val text: String, val dark: Boolean)

/**
 * Looks at a photo entirely on the phone (Google ML Kit, models bundled in the app).
 * No internet, no account and no API key are needed.
 */
object SceneAnalyzer {
    private val labeler by lazy {
        ImageLabeling.getClient(ImageLabelerOptions.Builder().setConfidenceThreshold(0.65f).build())
    }

    private val detector by lazy {
        ObjectDetection.getClient(
            ObjectDetectorOptions.Builder()
                .setDetectorMode(ObjectDetectorOptions.SINGLE_IMAGE_MODE)
                .enableMultipleObjects()
                .build()
        )
    }

    // Reads Latin letters only (French, English, numbers). ML Kit has no Arabic text reader.
    private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }

    /** Blocking. Call from a background thread only. Throws if the model itself fails. */
    fun analyze(bmp: Bitmap, readText: Boolean, maxItems: Int): Analysis {
        val w = bmp.width.toFloat()
        val h = bmp.height.toFloat()
        val dark = averageLuma(bmp) < 35f

        val scene = Tasks.await(labeler.process(InputImage.fromBitmap(bmp, 0)))
            .filter { it.confidence >= 0.65f }
            .sortedByDescending { it.confidence }
            .map { it.text }

        val objects = Tasks.await(detector.process(InputImage.fromBitmap(bmp, 0)))
            .sortedByDescending { it.boundingBox.width() * it.boundingBox.height() }

        val items = ArrayList<Item>()
        for (o in objects) {
            if (items.size >= maxItems) break
            val box = clamp(o.boundingBox, bmp.width, bmp.height) ?: continue
            val area = (box.width() * box.height()) / (w * h)
            if (area < 0.04f) continue
            val cx = (box.left + box.right) / 2f / w
            val dir = when {
                cx < 0.35f -> -1
                cx > 0.65f -> 1
                else -> 0
            }
            val dist = when {
                area >= 0.35f -> 0
                area >= 0.12f -> 1
                else -> 2
            }
            val crop = Bitmap.createBitmap(bmp, box.left, box.top, box.width(), box.height())
            items.add(Item(bestLabel(crop), dir, dist, area))
        }

        val text = if (readText) readText(bmp) else ""
        return Analysis(scene, items, text, dark)
    }

    private fun bestLabel(crop: Bitmap): String? = try {
        val labels = Tasks.await(labeler.process(InputImage.fromBitmap(crop, 0)))
            .filter { it.confidence >= 0.5f && !Vocab.isNoise(it.text) }
            .sortedByDescending { it.confidence }
        (labels.firstOrNull { Vocab.isKnown(it.text) } ?: labels.firstOrNull())?.text
    } catch (e: Exception) {
        null
    }

    private fun readText(bmp: Bitmap): String = try {
        val t = Tasks.await(recognizer.process(InputImage.fromBitmap(bmp, 0))).text
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(300)
        val letters = t.count { it.isLetter() }
        if (letters >= 4 && letters * 2 >= t.length) t else ""
    } catch (e: Exception) {
        ""
    }

    private fun clamp(r: Rect, w: Int, h: Int): Rect? {
        val l = r.left.coerceIn(0, w - 1)
        val t = r.top.coerceIn(0, h - 1)
        val rr = r.right.coerceIn(l + 1, w)
        val bb = r.bottom.coerceIn(t + 1, h)
        return if (rr - l >= 8 && bb - t >= 8) Rect(l, t, rr, bb) else null
    }

    private fun averageLuma(bmp: Bitmap): Float {
        val small = Bitmap.createScaledBitmap(bmp, 16, 16, true)
        var sum = 0f
        for (y in 0 until 16) {
            for (x in 0 until 16) {
                val p = small.getPixel(x, y)
                sum += 0.299f * Color.red(p) + 0.587f * Color.green(p) + 0.114f * Color.blue(p)
            }
        }
        return sum / 256f
    }
}

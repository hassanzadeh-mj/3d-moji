package app.mojistudio.capture.recon

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.ByteBufferExtractor
import com.google.mediapipe.tasks.components.containers.NormalizedKeypoint
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.interactivesegmenter.InteractiveSegmenter
import com.google.mediapipe.tasks.vision.interactivesegmenter.InteractiveSegmenterOptions
import com.google.mediapipe.tasks.vision.interactivesegmenter.Stroke
import java.io.File
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/** Pixel-aligned foreground masks for the undistorted camera images used by OpenMVS. */
internal object ObjectMasks {
    data class Prompt(val x: Float, val y: Float, val foreground: Boolean = true)

    data class View(val image: File, val mask: File, val camera: ColmapExport.View, val name: String)

    fun directory(scene: File) = File(scene, "object-masks")

    fun views(scene: File): List<View> = File(scene, "views").listFiles().orEmpty().sortedBy { it.name }.mapNotNull { folder ->
        val image = File(folder, "undistorted.png").takeIf { it.isFile } ?: return@mapNotNull null
        val meta = File(folder, "meta.ini").readText()
        val name = meta.lineSequence().firstOrNull { it.substringBefore('=').trim() == "name" }
            ?.substringAfter('=')?.trim() ?: return@mapNotNull null
        val (width, height) = ColmapExport.pngSize(image) ?: return@mapNotNull null
        val camera = ColmapExport.parseView(meta, "${folder.name}.png", width, height) ?: return@mapNotNull null
        View(image, File(directory(scene), "${folder.name}.mask.png"), camera, name)
    }

    fun seed(view: ColmapExport.View, box: String): Prompt? {
        val bounds = box.trim().split(',').mapNotNull { it.trim().toDoubleOrNull()?.takeIf(Double::isFinite) }
        if (bounds.size != 6 || (0..2).any { bounds[it] >= bounds[it + 3] }) return null
        val point = (0..2).map { (bounds[it] + bounds[it + 3]) / 2 }
        val (x, y) = ColmapExport.project(view, point) ?: return null
        return Prompt((x / view.w).toFloat(), (y / view.h).toFloat())
    }

    fun open(context: Context): InteractiveSegmenter = InteractiveSegmenter.createFromOptions(
        context,
        InteractiveSegmenterOptions.builder()
            .setBaseOptions(BaseOptions.builder().setModelAssetPath("interactive_segmentation.task").build())
            .build(),
    )

    fun write(segmenter: InteractiveSegmenter, view: View, prompts: List<Prompt>): Boolean {
        val bitmap = sample(view.image, view.camera.w, view.camera.h) ?: return false
        try {
            BitmapImageBuilder(bitmap).build().use { image ->
                segmenter.setImage(image)
                val strokes = prompts.map { point ->
                    Stroke.builder()
                        .setBrushMode(if (point.foreground) Stroke.BrushMode.POSITIVE else Stroke.BrushMode.NEGATIVE)
                        .setPoints(listOf(NormalizedKeypoint.create(point.x, point.y)))
                        .setCompleted(true)
                        .build()
                }
                segmenter.segment(strokes).use { result ->
                    val probabilities = ByteBufferExtractor.extract(result).order(ByteOrder.nativeOrder()).asFloatBuffer()
                    val pixels = IntArray(result.width * result.height) {
                        if (probabilities.get() >= 0.55f) Color.WHITE else Color.BLACK
                    }
                    val selected = pixels.count { it == Color.WHITE }
                    if (selected < pixels.size / 200 || selected > pixels.size * 0.95) return false
                    if (prompts.none { it.foreground && pixels[pixelIndex(it, result.width, result.height)] == Color.WHITE }) {
                        return false
                    }
                    val mask = Bitmap.createBitmap(pixels, result.width, result.height, Bitmap.Config.ARGB_8888)
                    try {
                        save(mask, view)
                    } finally {
                        mask.recycle()
                    }
                }
            }
        } finally {
            bitmap.recycle()
        }
        return true
    }

    private fun pixelIndex(prompt: Prompt, width: Int, height: Int): Int =
        (prompt.y * height).toInt().coerceIn(0, height - 1) * width +
            (prompt.x * width).toInt().coerceIn(0, width - 1)

    private fun save(mask: Bitmap, view: View) {
        val full = Bitmap.createScaledBitmap(mask, view.camera.w, view.camera.h, false)
        try {
            val tmp = File.createTempFile("object-mask-", ".tmp", view.mask.parentFile)
            try {
                tmp.outputStream().use { check(full.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                check(view.image.isFile) { "Scan photos changed during mask generation" }
                Files.move(tmp.toPath(), view.mask.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            } finally {
                tmp.delete()
            }
        } finally {
            if (full !== mask) full.recycle()
        }
    }

    /** Bounded decoding for inference and for the mask overlay. */
    fun sample(file: File, width: Int, height: Int): Bitmap? {
        var sample = 1
        while (maxOf(width, height) / sample > 1280) sample *= 2
        return BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        })
    }
}

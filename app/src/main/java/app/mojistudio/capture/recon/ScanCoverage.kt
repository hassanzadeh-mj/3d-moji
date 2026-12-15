package app.mojistudio.capture.recon

import app.mojistudio.capture.format.CaptureStore
import java.io.File
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Coverage of the registered viewpoints, in coordinates relative to the first registered photo. */
internal object ScanCoverage {
    const val SECTORS = 12
    private const val UPPER_ELEVATION = 35.0

    data class Photo(val file: File, val rotation: Int, val registered: Boolean, val maskView: ObjectMasks.View? = null)
    data class Rings(val lower: List<Boolean>, val upper: List<Boolean>)
    data class Review(
        val photos: List<Photo>,
        val rings: Rings?,
        val editableBox: Boolean,
        val points: List<BoxReview.V3>,
    )

    fun read(capture: File, scene: File): Review {
        val views = File(scene, "views").listFiles().orEmpty().sortedBy { it.name }
        val cameras = linkedMapOf<String, BoxReview.Camera>()
        for (view in views) {
            if (!File(view, "undistorted.png").isFile) continue
            val text = File(view, "meta.ini").takeIf { it.isFile }?.readText() ?: continue
            val name = text.lineSequence().firstOrNull { it.substringBefore('=').trim() == "name" }
                ?.substringAfter('=')?.trim() ?: continue
            val camera = BoxReview.Camera.parseMetaIni(text) ?: continue
            val centre = camera.centre
            if (centre.x.isFinite() && centre.y.isFinite() && centre.z.isFinite()) cameras[name] = camera
        }
        val maskViews = if (ObjectMasks.directory(scene).isDirectory) {
            ObjectMasks.views(scene).associateBy { it.name }
        } else emptyMap()
        val frames = CaptureStore(capture.parentFile!!).readFrames(capture).associateBy { File(it.image).name }
        val photos = File(capture, CaptureStore.IMAGES).listFiles { file -> file.isFile && file.extension == "jpg" }
            .orEmpty().sortedBy { it.name }.map { file ->
                Photo(file, frames[file.name]?.rotationDegrees ?: 0, file.nameWithoutExtension in cameras, maskViews[file.nameWithoutExtension])
            }
        val boxText = File(scene, "objbox.txt").takeIf { it.isFile }?.readText()
        val box = boxText?.let { BoxReview.ObjectBox.parse(it) }
        val hasAlignment = File(scene, "aligned.txt").isFile
        val rings = if (hasAlignment && box != null) {
            fromCentres(cameras.values.map { it.centre }, (box.top + box.bottom) / 2)
        } else null
        val first = cameras.values.firstOrNull()
        val points = if (first != null && boxText != null) {
            readPreview(File(scene, "synth_0.out"), boxText, first)
        } else emptyList()
        return Review(photos, rings, hasAlignment && box != null, points)
    }

    private fun readPreview(bundle: File, box: String, camera: BoxReview.Camera): List<BoxReview.V3> {
        val bounds = box.trim().split(',').mapNotNull { it.trim().toDoubleOrNull()?.takeIf(Double::isFinite) }
        if (bounds.size != 6 || !bundle.isFile) return emptyList()
        val extent = (0..2).maxOf { bounds[it + 3] - bounds[it] }
        if (extent <= 0) return emptyList()
        val centre = (0..2).map { (bounds[it] + bounds[it + 3]) / 2 }
        val whitespace = Regex("\\s+")
        return bundle.bufferedReader().use { input ->
            input.readLine()
            val counts = input.readLine()?.trim()?.split(whitespace)?.mapNotNull { it.toIntOrNull() }
            if (counts == null || counts.size != 2 || counts[0] !in 1..100_000 || counts[1] < 0) {
                return@use emptyList()
            }
            repeat(counts[0] * 5) { if (input.readLine() == null) return@use emptyList() }
            val stride = maxOf(1L, (counts[1].toLong() + 2999) / 3000).toInt()
            val points = ArrayList<BoxReview.V3>()
            for (i in 0 until counts[1]) {
                val line = input.readLine() ?: break
                if (input.readLine() == null || input.readLine() == null) break // Colour and observations.
                if (i % stride != 0) continue
                val coords = line.trim().split(whitespace).mapNotNull { it.toDoubleOrNull() }
                if (coords.size != 3 || (0..2).any { coords[it] !in bounds[it]..bounds[it + 3] }) continue
                val xyz = (0..2).map { (coords[it] - centre[it]) / extent }
                val r = camera.rot
                fun axis(offset: Int) = r[offset] * xyz[0] + r[offset + 1] * xyz[1] + r[offset + 2] * xyz[2]
                points += BoxReview.V3(axis(0), axis(3), axis(6))
            }
            points
        }
    }

    fun fromCentres(centres: List<BoxReview.V3>, objectHeight: Double): Rings? {
        val usable = centres.filter { hypot(it.x, it.y) > 1e-6 }
        val first = usable.firstOrNull() ?: return null
        val reference = atan2(first.y, first.x)
        val lower = MutableList(SECTORS) { false }
        val upper = MutableList(SECTORS) { false }
        for (camera in usable) {
            val turn = Math.toDegrees(atan2(camera.y, camera.x) - reference)
            val sector = Math.floorMod((turn * SECTORS / 360).roundToInt(), SECTORS)
            val elevation = Math.toDegrees(atan2(camera.z - objectHeight, hypot(camera.x, camera.y)))
            val ring = if (elevation >= UPPER_ELEVATION) upper else lower
            ring[sector] = true
        }
        return Rings(lower, upper)
    }
}

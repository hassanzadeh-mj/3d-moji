package app.mojistudio.capture.recon

import android.content.Context
import android.graphics.BitmapFactory
import android.os.Process
import android.os.StatFs
import android.util.Log
import app.mojistudio.capture.format.CaptureStore
import app.mojistudio.capture.recon.ReconPlan.Stage
import app.mojistudio.capture.recon.ReconStatus.Error
import app.mojistudio.capture.recon.ReconStatus.State
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.TimeUnit

/**
 * Runs the reconstruction pipeline for one capture, as child processes of the reconstruction process (see
 * [ReconService]). Blocking: call it on a background thread.
 *
 * - Each stage runs a packaged tool ([ReconPlan.library]) at background priority, with [ReconPlan.Settings.threads]
 *   OpenMP threads. Its output goes to `logs/<stage>.log`.
 * - Memory guard: while SfM runs at the high setting, free memory below [ReconPlan.GUARD_MB] stops it and SfM is
 *   retried at standard (recorded in the status). Any stage below [ReconPlan.HARD_GUARD_MB] is stopped and the
 *   reconstruction fails with [Error.LOW_MEMORY]: the phone comes first.
 * - [cancel] stops the running tool at once.
 * - The working scene lives in `files/recon/<captureId>/` and is deleted at the end; the model goes to
 *   `<capture>/model/`.
 * - Every outcome is written to `status.json`; nothing fails silently.
 */
class ReconRunner(
    private val captureDir: File,
    private val workRoot: File,
    private val nativeLibDir: File,
    private val cpuCores: Int = Runtime.getRuntime().availableProcessors(),
    private val testMaskDirectory: File? = null,
    private val maskContext: Context? = null,
    private val useObjectMasks: Boolean = false,
) {
    private val captureId = captureDir.name
    val workDir = File(workRoot, captureId)
    private val scene = File(workDir, "scene")
    private val logs = File(workDir, "logs")
    private val statusFile = File(workDir, STATUS)
    private val stagedModel = File(captureDir, "$MODEL_DIR.tmp")
    private val startedAt = System.currentTimeMillis()

    @Volatile private var cancelled = false
    @Volatile private var current: java.lang.Process? = null
    private var status = ReconStatus(captureId, State.RUNNING, startedAt = startedAt, updatedAt = startedAt)

    fun cancel() {
        cancelled = true
        current?.destroyForcibly()
    }

    /**
     * Runs the pipeline; returns the final status (also written to status.json).
     *
     * - [review]: stop after the object box with [State.REVIEW], keeping the scene for coverage and box review.
     * - [resume]: continue a reviewed build from the depth stage, with the box in `scene/objbox.txt` (as the review
     *   screen saved it).
     */
    fun run(review: Boolean = false, resume: Boolean = false, onProgress: (ReconStatus) -> Unit = {}): ReconStatus {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)   // children inherit it
        if (resume) {
            val prev = readStatus(workRoot, captureId)
            if (prev?.state != State.REVIEW || !isReviewCurrent(prev, captureDir, scene)) {
                status = status.copy(state = State.FAILED, error = Error.INTERRUPTED, detail = "no current camera analysis to resume")
                publish(status, onProgress)
                return status
            }
            // The time spent paused for the review is not build time: shift the start by it.
            val paused = (System.currentTimeMillis() - prev.updatedAt).coerceAtLeast(0)
            status = prev.copy(state = State.RUNNING, startedAt = prev.startedAt + paused)
        } else {
            workDir.deleteRecursively()
        }
        logs.mkdirs()
        val final = try {
            if (stagedModel.exists() && !stagedModel.deleteRecursively()) {
                throw Stop(Error.TOOL_FAILED, "could not clear abandoned model files")
            }
            if (resume) dense(onProgress) else pipeline(review, onProgress)
        } catch (e: Stop) {
            status.copy(state = if (e.error == null) State.CANCELLED else State.FAILED, error = e.error, detail = e.detail)
        } catch (e: Exception) {
            Log.e(TAG, "reconstruction", e)
            status.copy(state = State.FAILED, error = Error.TOOL_FAILED, detail = e.javaClass.simpleName + ": " + e.message)
        } finally {
            stagedModel.deleteRecursively()
        }
        publish(final.copy(updatedAt = System.currentTimeMillis()), onProgress)
        if (final.state == State.REVIEW) return status       // the scene is needed to continue
        // Keep only the status and logs: the scene (depth maps, undistorted images) is large.
        scene.deleteRecursively()
        workDir.listFiles { f -> f.name.endsWith(".ply") }?.forEach { it.delete() }
        return status
    }

    private fun pipeline(review: Boolean, onProgress: (ReconStatus) -> Unit): ReconStatus {
        val images = File(captureDir, CaptureStore.IMAGES)
        val photos = images.listFiles { f -> f.isFile && f.extension == "jpg" }?.size ?: 0
        if (photos < MIN_PHOTOS) throw Stop(Error.TOO_FEW_PHOTOS_PLACED, "$photos photos; at least $MIN_PHOTOS needed")
        ReconPlan.Stage.entries.forEach { stage -> requireTool(stage) }
        val free = try { StatFs(workRoot.apply { mkdirs() }.path).availableBytes } catch (e: Exception) { 0L }
        if (free < ReconPlan.storageNeededBytes(photos)) {
            throw Stop(Error.LOW_STORAGE, "${free / MB} MB free, ${ReconPlan.storageNeededBytes(photos) / MB} MB needed")
        }
        val frames = File(captureDir, CaptureStore.FRAMES).takeIf { it.isFile }
        val manifest = File(captureDir, CaptureStore.MANIFEST).takeIf { it.isFile }

        // 1. Import
        stage(Stage.IMPORT, onProgress)
        exec("makescene", ReconPlan.Args.import(images.path, scene.path), Stage.IMPORT, threads = 1)
        val views = File(scene, "views").listFiles { f -> f.isDirectory }?.size ?: 0
        if (views < MIN_PHOTOS) {
            status = status.copy(photos = views)
            throw Stop(Error.TOO_FEW_PHOTOS_PLACED, "$views readable photos; at least $MIN_PHOTOS needed")
        }

        // 2. Cameras (SfM), setting from the memory free now
        val settings = ReconPlan.choose(photos, memAvailableMb(), cpuCores)
        status = status.copy(sfmSetting = settings.reason)
        stage(Stage.CAMERAS, onProgress)
        var sfmOk = exec("sfmrecon", ReconPlan.Args.sfm(scene.path, settings.sfm), Stage.CAMERAS, settings.threads,
            guardMb = if (settings.sfm == ReconPlan.SfmSetting.HIGH) ReconPlan.GUARD_MB else null)
        if (!sfmOk) {
            // Only reachable when the guard stopped the high setting: retry at standard, and record it.
            File(scene, "prebundle.sfm").delete()
            status = status.copy(sfmSetting = settings.reason + "; high stopped by the memory guard, retried at standard")
            publish(status, onProgress)
            sfmOk = exec("sfmrecon", ReconPlan.Args.sfm(scene.path, ReconPlan.SfmSetting.STANDARD), Stage.CAMERAS, settings.threads)
        }
        var placed = registeredViews()
        // MVE searches for the initial photo pair in parallel and takes whichever thread finds one first, so the pair
        // varies between runs, and a poor pair collapses the solution. On the A17 bottle, 3 of 6 four-thread runs
        // placed 3-15 of 58 photos; single-threaded, the search is deterministic (first-ranked pair) and placed 47
        // every time. The matching is saved in prebundle.sfm, so re-solving skips features and matching (2-40 s).
        var attempt = 1
        var singleThreaded = -1
        if (placed < ReconPlan.goodPlacement(views)) {
            Log.w(TAG, "SfM placed only $placed of $views photos; re-solving single-threaded")
            attempt++
            exec("sfmrecon", ReconPlan.Args.sfm(scene.path, settings.sfm), Stage.CAMERAS, threads = 1)
            placed = registeredViews()
            singleThreaded = placed
        }
        while (placed < ReconPlan.goodPlacement(views) && attempt < ReconPlan.SFM_ATTEMPTS) {
            Log.w(TAG, "SfM placed only $placed of $views photos; re-solving (attempt ${attempt + 1})")
            attempt++
            exec("sfmrecon", ReconPlan.Args.sfm(scene.path, settings.sfm), Stage.CAMERAS, settings.threads)
            placed = registeredViews()
        }
        if (placed < singleThreaded) {
            // The random retries did worse than the deterministic one: reproduce it.
            exec("sfmrecon", ReconPlan.Args.sfm(scene.path, settings.sfm), Stage.CAMERAS, threads = 1)
            placed = registeredViews()
        }
        if (placed < ReconPlan.minPlacement(views)) {
            retrySmallPhotos(images, photos, views)?.let { recovered ->
                placed = recovered
                attempt++
                status = status.copy(sfmSetting = status.sfmSetting + "; recovered using 2× JPEG sampling")
            }
        }
        Log.i(TAG, "SfM placed $placed of $views photos after $attempt attempt(s) (${status.sfmSetting})")
        status = status.copy(photos = views, placed = placed)
        if (placed < ReconPlan.minPlacement(views)) {
            throw Stop(Error.TOO_FEW_PHOTOS_PLACED, "$placed of $views photos placed after $attempt attempts")
        }

        // 3. Object box (aligns the scene upright)
        stage(Stage.BOX, onProgress)
        val boxArgs = ReconPlan.Args.box(scene.path, frames?.path, manifest?.path)
        val boxExit = execExitCode("objbox", boxArgs, Stage.BOX, 1)
        when (boxExit) {
            0 -> {}
            2 -> throw Stop(Error.NO_OBJECT, "$placed of $views photos placed; the cameras do not converge on one object")
            3 -> throw Stop(Error.TAP_OUTSIDE, "the tapped point is outside the object the photos centre on")
            else -> throw Stop(Error.TOOL_FAILED, "objbox exit $boxExit")
        }
        val report = File(scene, "objbox_report.txt").readText()
        status = status.copy(boxMethod = report.lineSequence().firstOrNull { it.startsWith("method ") }?.removePrefix("method "))
        File(scene, "objbox_report.txt").copyTo(File(logs, "objbox_report.txt"), overwrite = true)
        File(scene, "objbox.txt").copyTo(File(scene, AUTO_BOX), overwrite = true)   // for Reset on the review screen
        if (review) {
            maskContext?.let { prepareObjectMasks(it, box = File(scene, "objbox.txt").readText(), onProgress) }
            File(scene, REVIEW_INPUT_COUNT).writeText(photos.toString())
            return status.copy(state = State.REVIEW, stage = Stage.BOX)
        }
        return dense(onProgress)
    }

    private fun prepareObjectMasks(context: Context, box: String, onProgress: (ReconStatus) -> Unit) {
        stage(Stage.MASKS, onProgress)
        val folder = ObjectMasks.directory(scene)
        if (!folder.mkdirs()) return
        try {
            val views = ObjectMasks.views(scene)
            if (memAvailableMb() < ReconPlan.HARD_GUARD_MB) return
            ObjectMasks.open(context).use { segmenter ->
                for ((index, view) in views.withIndex()) {
                    if (cancelled) throw Stop(null, null)
                    if (memAvailableMb() < ReconPlan.HARD_GUARD_MB) return
                    publish(status.copy(step = index + 1, steps = views.size), onProgress)
                    ObjectMasks.seed(view.camera, box)?.let { ObjectMasks.write(segmenter, view, listOf(it)) }
                }
            }
        } catch (e: Stop) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Object masks unavailable for remaining photos", e)
        } catch (e: LinkageError) {
            Log.w(TAG, "Object segmentation could not load", e)
        } finally {
            status = status.copy(step = 0, steps = 0)
        }
        if (cancelled) throw Stop(null, null)
    }

    /** Depth maps to the textured model, with the box in scene/objbox.txt. */
    private fun dense(onProgress: (ReconStatus) -> Unit): ReconStatus {
        val box = File(scene, "objbox.txt").readText().trim()
        if (box.split(',').mapNotNull { it.trim().toDoubleOrNull() }.size != 6) throw Stop(Error.TOOL_FAILED, "invalid box: $box")
        val report = File(scene, "objbox_report.txt").readText()
        val views = File(scene, "views").listFiles { f -> f.isDirectory }?.size ?: 0
        val settings = ReconPlan.choose(views, memAvailableMb(), cpuCores)

        // 4. Depth maps and the dense cloud (OpenMVS), inside the object box. The scene goes to OpenMVS as a COLMAP
        // model in the working folder; OpenMVS runs there, because it resolves image paths against it.
        stage(Stage.DEPTH, onProgress)
        val model = ColmapExport.write(scene, workDir)
        Log.i(TAG, "OpenMVS input: ${model.pointCount} SfM points")
        File(workDir, "roi.txt").writeText(ReconPlan.roiFile(box))
        val maskDirectory = testMaskDirectory ?: ObjectMasks.directory(scene).takeIf { useObjectMasks }
        testMaskDirectory?.let(::validateTestMasks)
        if (useObjectMasks) {
            val images = File(workDir, "images").listFiles { file -> file.extension == "png" }.orEmpty()
            if (images.isEmpty() || images.any { image ->
                    val mask = File(requireNotNull(maskDirectory), "${image.nameWithoutExtension}.mask.png")
                    !mask.isFile || ColmapExport.pngSize(mask) != ColmapExport.pngSize(image)
                }) throw Stop(Error.TOOL_FAILED, "missing or incorrectly sized foreground masks")
        }
        exec("omvs_import", ReconPlan.Args.omvsImport(settings.threads), Stage.DEPTH, settings.threads)
        exec("omvs_densify", ReconPlan.Args.omvsDensify(settings.threads, maskDirectory?.path), Stage.DEPTH, settings.threads)

        // 5. The dense cloud must hold enough points to build a surface from.
        stage(Stage.POINTS, onProgress)
        val dense = File(workDir, "scene_dense.ply")
        val points = ReconPlan.plyVertexCount(plyHeader(dense))
        if (points == null || points < ReconPlan.MIN_DENSE_POINTS) {
            throw Stop(Error.TOOL_FAILED, "dense cloud has ${points ?: 0} points")
        }

        // 6–9. Surface (OpenMVS), ground cut, clean-up, texture
        val surf = File(workDir, "scene_mesh.ply")
        val ground = File(workDir, "nosurface.ply"); val clean = File(workDir, "clean.ply")
        stage(Stage.SURFACE, onProgress)
        exec("omvs_mesh", ReconPlan.Args.omvsMesh(settings.threads), Stage.SURFACE, settings.threads)
        if (!surf.isFile) throw Stop(Error.TOOL_FAILED, "OpenMVS wrote no surface")
        var mesh = surf
        val dist = ReconPlan.medianDistance(report)
        if (ReconPlan.onSurface(report) && dist != null) {
            stage(Stage.GROUND, onProgress)
            exec("groundcut", ReconPlan.Args.ground(ReconPlan.groundCutHeight(dist), surf.path, ground.path), Stage.GROUND, 1)
            mesh = ground
        }
        stage(Stage.CLEAN, onProgress)
        val meshVertices = ReconPlan.plyVertexCount(plyHeader(mesh)) ?: throw Stop(Error.TOOL_FAILED, "unreadable surface ${mesh.name}")
        exec("meshclean", ReconPlan.Args.clean(mesh.path, clean.path, ReconPlan.minComponentVertices(meshVertices)), Stage.CLEAN, settings.threads)
        stage(Stage.TEXTURE, onProgress)
        val tmpModel = stagedModel
        if (!tmpModel.mkdir()) throw Stop(Error.TOOL_FAILED, "could not create the model staging folder")
        exec("texrecon", ReconPlan.Args.texture(scene.path, clean.path, File(tmpModel, "model").path), Stage.TEXTURE, settings.threads)
        if (!File(tmpModel, "model.obj").isFile) throw Stop(Error.TOOL_FAILED, "texrecon wrote no model")
        // texrecon's intermediate files (data costs, labeling, settings): not part of the model, about 8 MB.
        tmpModel.listFiles { f -> f.name.endsWith(".spt") || f.name.endsWith(".vec") || f.name.endsWith(".conf") }?.forEach { it.delete() }
        // The user's real-world size, if they gave one: scale the model to millimetres. A failure here leaves the
        // model unsized (the card then offers "Add size"); it doesn't fail the build.
        try {
            SizeStore.apply(captureDir, File(tmpModel, "model.obj"))?.let { Log.i(TAG, "sized: ${it.dimensionsMm}") }
        } catch (e: Exception) {
            Log.e(TAG, "sizing", e)
        }
        // The still picture for the Model ready card. Without it the card shows a plain icon; the model is unaffected.
        try {
            ModelPreview.write(tmpModel)
        } catch (e: Throwable) {
            Log.e(TAG, "preview", e)
        }
        var vertices = 0
        var hasFaces = false
        File(tmpModel, PublishedModel.OUTPUT).forEachLine { line ->
            if (line.startsWith("v ")) vertices++
            if (line.startsWith("f ")) hasFaces = true
        }
        val hasTexture = ModelExport.files(tmpModel).any {
            it.extension.equals("png", ignoreCase = true) && it.length() > 0
        }
        if (vertices == 0 || !hasFaces || !hasTexture) {
            throw Stop(Error.TOOL_FAILED, "the model has no surface or color texture")
        }
        if (cancelled) throw Stop(null, null)
        PublishedModel.replace(captureDir, tmpModel)
        return status.copy(state = State.DONE, stage = null, model = "$MODEL_DIR/model.obj", vertices = vertices)
    }

    /** Checks manual masks against the exact undistorted images passed to OpenMVS. */
    private fun validateTestMasks(directory: File) {
        val images = File(workDir, "images").listFiles { file -> file.extension == "png" }.orEmpty()
        if (images.isEmpty()) throw Stop(Error.TOOL_FAILED, "no undistorted images to mask")
        for (image in images) {
            if (cancelled) throw Stop(null, null)
            val mask = File(directory, "${image.nameWithoutExtension}.mask.png")
            val size = ColmapExport.pngSize(image)
            if (size == null || !mask.isFile || ColmapExport.pngSize(mask) != size) {
                throw Stop(Error.TOOL_FAILED, "missing or incorrectly sized mask: ${mask.name}")
            }
            val options = BitmapFactory.Options()
            val bitmap = BitmapFactory.decodeFile(mask.path, options)
                ?: throw Stop(Error.TOOL_FAILED, "unreadable PNG mask: ${mask.name}")
            try {
                if (options.outMimeType != "image/png" || bitmap.width != size.first || bitmap.height != size.second) {
                    throw Stop(Error.TOOL_FAILED, "mask must be a PNG the same size as the image: ${mask.name}")
                }
                val row = IntArray(bitmap.width)
                var hasForeground = false
                for (y in 0 until bitmap.height) {
                    if (cancelled) throw Stop(null, null)
                    bitmap.getPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
                    for (pixel in row) {
                        if (pixel == -1) hasForeground = true
                        else if (pixel != 0xff000000.toInt()) {
                            throw Stop(Error.TOOL_FAILED, "mask must contain opaque black and white pixels: ${mask.name}")
                        }
                    }
                }
                if (!hasForeground) throw Stop(Error.TOOL_FAILED, "mask has no foreground: ${mask.name}")
            } finally {
                bitmap.recycle()
            }
        }
    }

    // ---- helpers ----

    /** The first 512 bytes of a PLY file as text (its header), or "" if missing. */
    private fun plyHeader(f: File): String =
        if (!f.isFile) "" else f.inputStream().use { s -> ByteArray(512).let { b -> String(b, 0, maxOf(0, s.read(b)), Charsets.US_ASCII) } }

    private fun stage(s: Stage, onProgress: (ReconStatus) -> Unit) {
        if (cancelled) throw Stop(null, null)
        status = status.copy(stage = s)
        publish(status, onProgress)
    }

    private fun publish(s: ReconStatus, onProgress: (ReconStatus) -> Unit) {
        status = s.copy(updatedAt = System.currentTimeMillis())
        try {
            workDir.mkdirs()
            val tmp = File(workDir, "$STATUS.tmp")
            FileOutputStream(tmp).use { it.write(status.encode().toByteArray(Charsets.UTF_8)); it.fd.sync() }
            Files.move(tmp.toPath(), statusFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (e: Exception) {
            Log.e(TAG, "status", e)
        }
        onProgress(status)
    }

    private fun requireTool(stage: Stage) {
        val tool = when (stage) {
            Stage.IMPORT -> "makescene"; Stage.CAMERAS -> "sfmrecon"; Stage.BOX -> "objbox"; Stage.DEPTH -> "omvs_densify"
            Stage.MASKS -> return
            Stage.POINTS -> "omvs_import"; Stage.SURFACE -> "omvs_mesh"; Stage.GROUND -> "groundcut"
            Stage.CLEAN -> "meshclean"; Stage.TEXTURE -> "texrecon"
        }
        val f = File(nativeLibDir, ReconPlan.library(tool))
        if (!f.isFile || !f.canExecute()) throw Stop(Error.UNSUPPORTED_DEVICE, "${f.name} not available for this phone's processor")
    }

    /** Runs a tool; true on exit 0, false only when the memory guard ([guardMb]) stopped it. Throws otherwise. */
    private fun exec(tool: String, args: List<String>, stage: Stage, threads: Int, guardMb: Long? = null): Boolean {
        val code = execExitCode(tool, args, stage, threads, guardMb)
        return when {
            code == 0 -> true
            code == GUARD_STOPPED && guardMb != null -> false
            else -> throw Stop(Error.TOOL_FAILED, "$tool exit $code")
        }
    }

    private fun execExitCode(tool: String, args: List<String>, stage: Stage, threads: Int, guardMb: Long? = null): Int {
        if (cancelled) throw Stop(null, null)
        val cmd = listOf(File(nativeLibDir, ReconPlan.library(tool)).path) + args
        val pb = ProcessBuilder(cmd).directory(workDir).redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.appendTo(File(logs, "${stage.id}.log")))
        pb.environment()["OMP_NUM_THREADS"] = threads.toString()
        val p = pb.start()
        current = p
        try {
            while (!p.waitFor(500, TimeUnit.MILLISECONDS)) {
                if (cancelled) { p.destroyForcibly(); throw Stop(null, null) }
                val free = memAvailableMb()
                if (free in 0 until ReconPlan.HARD_GUARD_MB) {
                    p.destroyForcibly()
                    throw Stop(Error.LOW_MEMORY, "$tool stopped at $free MB free")
                }
                if (guardMb != null && free in 0 until guardMb) {
                    p.destroyForcibly(); p.waitFor()
                    Log.w(TAG, "memory guard stopped $tool at $free MB free")
                    return GUARD_STOPPED
                }
            }
        } finally {
            current = null
        }
        if (cancelled) throw Stop(null, null)
        return p.exitValue()
    }

    /** Number of views SfM placed (non-zero focal length in meta.ini). */
    private fun retrySmallPhotos(images: File, photoCount: Int, viewCount: Int): Int? {
        if (photoCount > 40 || StatFs(workDir.path).availableBytes < ReconPlan.storageNeededBytes(photoCount)) return null
        val input = File(workDir, "small-photo-input")
        val candidate = File(workDir, "small-photo-scene")
        try {
            val photos = images.listFiles { file -> file.isFile && file.extension == "jpg" }?.sortedBy { it.name }
                ?: return null
            val prepared = try {
                SmallPhotoRetry.prepare(photos, input) { if (cancelled) throw Stop(null, null) }
            } catch (e: java.io.IOException) {
                Log.w(TAG, "could not prepare the alternate photos", e)
                return null
            }
            if (!prepared) return null
            Log.i(TAG, "Retrying camera placement with 2× sampling for ${photos.size} small JPEGs")
            val settings = ReconPlan.choose(photos.size, memAvailableMb(), cpuCores)
            val imported = execExitCode("makescene", ReconPlan.Args.import(input.path, candidate.path), Stage.CAMERAS, 1)
            if (imported != 0 || File(candidate, "views").listFiles { it.isDirectory }?.size != viewCount) return null
            val result = execExitCode(
                "sfmrecon", ReconPlan.Args.sfm(candidate.path, settings.sfm), Stage.CAMERAS, 1,
                guardMb = if (settings.sfm == ReconPlan.SfmSetting.HIGH) ReconPlan.GUARD_MB else null,
            )
            if (result != 0) return null
            val recovered = registeredViews(candidate)
            if (recovered < ReconPlan.minPlacement(viewCount)) return null

            val previous = File(workDir, "initial-scene")
            Files.move(scene.toPath(), previous.toPath(), StandardCopyOption.ATOMIC_MOVE)
            try {
                Files.move(candidate.toPath(), scene.toPath(), StandardCopyOption.ATOMIC_MOVE)
            } catch (error: java.io.IOException) {
                Files.move(previous.toPath(), scene.toPath(), StandardCopyOption.ATOMIC_MOVE)
                throw error
            }
            previous.deleteRecursively()
            return recovered
        } finally {
            input.deleteRecursively()
            candidate.deleteRecursively()
        }
    }

    private fun registeredViews(directory: File = scene): Int =
        File(directory, "views").listFiles { f -> f.isDirectory }.orEmpty().count { view ->
            val focal = File(view, "meta.ini").takeIf { it.isFile }?.useLines { lines ->
                lines.firstOrNull { it.startsWith("focal_length") }?.substringAfter('=')?.trim()?.toDoubleOrNull()
            }
            focal != null && focal.isFinite() && focal > 0 && File(view, "undistorted.png").isFile
        }

    /** MemAvailable from /proc/meminfo in MB, or -1 if unreadable. */
    private fun memAvailableMb(): Long = try {
        File("/proc/meminfo").useLines { lines ->
            lines.firstOrNull { it.startsWith("MemAvailable:") }?.split(Regex("\\s+"))?.getOrNull(1)?.toLongOrNull()?.div(1024) ?: -1
        }
    } catch (e: Exception) { -1 }

    /** Stops the pipeline: [error] null means cancelled by the user. */
    private class Stop(val error: Error?, val detail: String?) : Exception(detail)

    companion object {
        private const val TAG = "ReconRunner"
        const val STATUS = "status.json"
        const val MODEL_DIR = "model"
        /** objbox's own box, kept so the review screen can reset to it. */
        const val AUTO_BOX = "objbox_auto.txt"
        const val MIN_PHOTOS = 10
        private const val GUARD_STOPPED = -9999
        internal const val REVIEW_INPUT_COUNT = "review-input-count.txt"
        private const val MB = 1024L * 1024

        /** The kept scene of a build paused for review (or still running). */
        fun sceneDir(workRoot: File, captureId: String) = File(File(workRoot, captureId), "scene")

        /**
         * Ends a build paused for review without building: marks it cancelled and deletes the kept scene. Called from
         * the app's process (nothing runs during a review).
         */
        fun abandonReview(workRoot: File, captureId: String) {
            val prev = readStatus(workRoot, captureId) ?: return
            if (prev.state != State.REVIEW) return
            val dir = File(workRoot, captureId)
            val s = prev.copy(state = State.CANCELLED, updatedAt = System.currentTimeMillis())
            val tmp = File(dir, "$STATUS.tmp")
            FileOutputStream(tmp).use { it.write(s.encode().toByteArray(Charsets.UTF_8)); it.fd.sync() }
            Files.move(tmp.toPath(), File(dir, STATUS).toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            File(dir, "scene").deleteRecursively()
        }

        /** A review can only be resumed with the photos the camera analysis read. */
        internal fun isReviewCurrent(status: ReconStatus, capture: File, scene: File): Boolean {
            if (!File(scene, "objbox.txt").isFile) return false
            val inputCount = runCatching {
                File(scene, REVIEW_INPUT_COUNT).takeIf { it.isFile }?.readText()?.trim()?.toIntOrNull()
            }.getOrNull() ?: status.photos
            if (inputCount == 0) return true // Existing review snapshots may predate the photo count.
            val count = File(capture, CaptureStore.IMAGES).listFiles { it.isFile && it.extension == "jpg" }?.size
            return count == inputCount
        }

        /** Reads a capture's last reconstruction status, or null if it never ran. */
        fun readStatus(workRoot: File, captureId: String): ReconStatus? = try {
            File(File(workRoot, captureId), STATUS).takeIf { it.isFile }?.readText()?.let { ReconStatus.decode(it) }
        } catch (e: Exception) { null }
    }
}

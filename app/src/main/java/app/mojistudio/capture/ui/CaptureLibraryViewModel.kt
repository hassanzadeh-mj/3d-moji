package app.mojistudio.capture.ui

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.mojistudio.R
import app.mojistudio.capture.PhotoImport
import app.mojistudio.capture.format.CaptureExport
import app.mojistudio.capture.format.CaptureStore
import app.mojistudio.capture.format.StoredCapture
import app.mojistudio.capture.recon.ReconRunner
import app.mojistudio.capture.recon.ReconService
import app.mojistudio.capture.recon.ReconStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Captures on this phone: listing, thumbnails, rename, delete and export. */
class CaptureLibraryViewModel(app: Application) : AndroidViewModel(app) {

    val store = CaptureStore(File(app.filesDir, CaptureStore.DIR))

    data class ExportProgress(val captureId: String, val percent: Int)

    private val _captures = MutableStateFlow<List<StoredCapture>?>(null)
    val captures: StateFlow<List<StoredCapture>?> = _captures.asStateFlow()

    private val _export = MutableStateFlow<ExportProgress?>(null)
    val export: StateFlow<ExportProgress?> = _export.asStateFlow()

    /** One-off messages for a snackbar (string resource ids). */
    private val _messages = MutableStateFlow<Int?>(null)
    val messages: StateFlow<Int?> = _messages.asStateFlow()
    fun messageShown() { _messages.value = null }

    internal sealed interface PhotoImportState {
        data object Idle : PhotoImportState
        data object Saving : PhotoImportState
        data class Ready(val captureId: String, val appended: Boolean) : PhotoImportState
        data class Failed(val message: Int) : PhotoImportState
    }

    private val _photoImport = MutableStateFlow<PhotoImportState>(PhotoImportState.Idle)
    internal val photoImport = _photoImport.asStateFlow()
    private var photoImportJob: Job? = null

    internal fun importPhotos(uris: List<Uri>) = importPhotos(uris, targetId = null)

    internal fun addPhotos(uris: List<Uri>, targetId: String) = importPhotos(uris, targetId)

    internal fun addCameraPhotos(sourceId: String, targetId: String) =
        importPhotos(emptyList(), targetId, cameraSourceId = sourceId)

    private fun importPhotos(uris: List<Uri>, targetId: String?, cameraSourceId: String? = null) {
        if ((uris.isEmpty() && cameraSourceId == null) || photoImportJob?.isCompleted == false) return
        _photoImport.value = PhotoImportState.Saving
        photoImportJob = viewModelScope.launch {
            try {
                val id = withContext(Dispatchers.IO) {
                    if (targetId == null) {
                        PhotoImport.save(getApplication(), store, uris)
                    } else {
                        if (reconServiceRunning()) {
                            throw PhotoImport.Rejected(PhotoImport.Reason.BUSY)
                        }
                        val selected = if (cameraSourceId == null) uris else {
                            val original = store.dirOf(cameraSourceId)
                            store.readFrames(original).map { Uri.fromFile(File(original, it.image)) }
                        }
                        PhotoImport.append(getApplication(), store, targetId, selected)
                        runCatching {
                            val work = ReconService.workRoot(getApplication())
                            ReconRunner.abandonReview(work, targetId)
                            ReconService.dismissReviewNotification(getApplication())
                        }.onFailure { android.util.Log.w("PhotoImport", "could not discard the previous analysis", it) }
                        cameraSourceId?.let { store.delete(store.dirOf(it)) }
                        targetId
                    }
                }
                _captures.value = withContext(Dispatchers.IO) { store.list() }
                _photoImport.value = PhotoImportState.Ready(id, appended = targetId != null)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (rejected: PhotoImport.Rejected) {
                val message = when (rejected.reason) {
                    PhotoImport.Reason.TOO_FEW -> R.string.scan_import_too_few
                    PhotoImport.Reason.NO_NEW_PHOTOS -> R.string.recon_coverage_no_new
                    PhotoImport.Reason.LOW_STORAGE -> R.string.recon_err_storage
                    PhotoImport.Reason.UNSUPPORTED -> R.string.scan_unsupported
                    PhotoImport.Reason.BUSY -> R.string.recon_coverage_busy
                }
                _photoImport.value = PhotoImportState.Failed(message)
            } catch (error: Exception) {
                android.util.Log.e("PhotoImport", "could not import photos", error)
                _photoImport.value = PhotoImportState.Failed(R.string.scan_import_failed)
            } finally {
                if (_photoImport.value == PhotoImportState.Saving) _photoImport.value = PhotoImportState.Idle
            }
        }
    }

    internal fun cancelPhotoImport() { photoImportJob?.cancel() }

    internal fun dismissPhotoImportResult() { _photoImport.value = PhotoImportState.Idle }

    private val thumbnails = HashMap<String, Bitmap?>()
    private var exportJob: Job? = null

    /** Lists captures; [activeId] is a capture still being recorded (not repaired as interrupted). */
    fun refresh(activeId: String? = null) {
        viewModelScope.launch {
            _captures.value = withContext(Dispatchers.IO) { store.list(activeId) }
        }
    }

    fun find(id: String): StoredCapture? = _captures.value?.firstOrNull { it.id == id }

    // ---- on-device reconstruction (ReconService, own process) ----

    /** The capture's last reconstruction status, or null if it was never built. Blocking: call off the main thread. */
    fun reconStatus(id: String): ReconStatus? {
        val work = ReconService.workRoot(getApplication())
        val status = ReconRunner.readStatus(work, id) ?: return null
        if (status.state == ReconStatus.State.REVIEW &&
            !ReconRunner.isReviewCurrent(status, store.dirOf(id), ReconRunner.sceneDir(work, id))
        ) return status.copy(state = ReconStatus.State.CANCELLED)
        return status
    }

    /**
     * True while the reconstruction service runs (a status that says "running" without it was interrupted). Not the
     * process: Android keeps the ":recon" process cached after the service stops.
     */
    fun reconServiceRunning(): Boolean {
        val am = getApplication<Application>().getSystemService(android.content.Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        @Suppress("DEPRECATION") // still returns the caller's own services, which is all this needs
        return am.getRunningServices(Int.MAX_VALUE).orEmpty()
            .any { it.service.className == app.mojistudio.capture.recon.ReconService::class.java.name && it.started }
    }

    fun startBuild(id: String, review: Boolean = false) = app.mojistudio.capture.recon.ReconService.start(getApplication(), id, review)

    /** Continues a build paused for review, with the box saved by the review screen. */
    fun resumeBuild(id: String, useObjectMasks: Boolean) =
        app.mojistudio.capture.recon.ReconService.resume(getApplication(), id, useObjectMasks = useObjectMasks)

    /** Ends a build paused for review without building (deletes the kept scene). */
    fun abandonReview(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            app.mojistudio.capture.recon.ReconRunner.abandonReview(app.mojistudio.capture.recon.ReconService.workRoot(getApplication()), id)
            app.mojistudio.capture.recon.ReconService.dismissReviewNotification(getApplication())
        }
    }

    /** The kept scene of [id]'s build paused for review. */
    fun reviewScene(id: String) = app.mojistudio.capture.recon.ReconRunner.sceneDir(app.mojistudio.capture.recon.ReconService.workRoot(getApplication()), id)
    /** The capture's real-world size (request and, once applied, the model's dimensions). */
    fun size(id: String): app.mojistudio.capture.recon.ModelSize.Record? =
        find(id)?.let { app.mojistudio.capture.recon.SizeStore.read(it.dir) }

    /**
     * Saves the user's size for a capture and, when [model] (the built model.obj) is given, scales it now. Runs on
     * the caller's IO dispatcher. Returns the stored record (with dimensions when a model was sized).
     */
    fun saveSize(id: String, request: app.mojistudio.capture.recon.ModelSize.Request, model: File?): app.mojistudio.capture.recon.ModelSize.Record? {
        val dir = find(id)?.dir ?: return null
        val store = app.mojistudio.capture.recon.SizeStore
        store.write(dir, app.mojistudio.capture.recon.ModelSize.Record(request))
        return if (model != null && model.isFile) store.apply(dir, model) else store.read(dir)
    }

    fun cancelBuild() = app.mojistudio.capture.recon.ReconService.cancel(getApplication())

    /** A small thumbnail of the capture's first photo (decoded once, sub-sampled). */
    suspend fun thumbnail(capture: StoredCapture): Bitmap? {
        synchronized(thumbnails) { if (thumbnails.containsKey(capture.id)) return thumbnails[capture.id] }
        val bmp = withContext(Dispatchers.IO) {
            val first = File(capture.dir, CaptureStore.imageName(1))
            if (!first.isFile) return@withContext null
            try {
                BitmapFactory.decodeFile(first.path, BitmapFactory.Options().apply { inSampleSize = 32 })
            } catch (e: OutOfMemoryError) { null }
        }
        synchronized(thumbnails) { thumbnails[capture.id] = bmp }
        return bmp
    }

    fun rename(capture: StoredCapture, name: String) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { store.rename(capture.dir, name) }
            refresh()
        }
    }

    fun delete(capture: StoredCapture) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                store.delete(capture.dir)
                // Its reconstruction status, logs and any scene kept for review go with it.
                java.io.File(app.mojistudio.capture.recon.ReconService.workRoot(getApplication()), capture.id).deleteRecursively()
            }
            synchronized(thumbnails) { thumbnails.remove(capture.id) }
            refresh()
        }
    }

    /** Writes the capture as a .zip to [uri] (chosen by the user with the system file picker). */
    fun export(capture: StoredCapture, uri: Uri, okMessage: Int, failMessage: Int) {
        if (exportJob?.isActive == true) return
        exportJob = viewModelScope.launch {
            _export.value = ExportProgress(capture.id, 0)
            val ok = withContext(Dispatchers.IO) {
                try {
                    val out = getApplication<Application>().contentResolver.openOutputStream(uri, "w")
                        ?: return@withContext false
                    out.use {
                        CaptureExport.writeZip(store, capture.dir, it, onProgress = { done, total ->
                            val pct = if (total > 0) (done * 100 / total).toInt() else 100
                            _export.update { p -> if (p != null && p.percent != pct) p.copy(percent = pct) else p }
                        }, isCancelled = { !isActive })
                    }
                    true
                } catch (e: Exception) {
                    false
                }
            }
            _export.value = null
            _messages.value = if (ok) okMessage else failMessage
        }
    }

    /**
     * What this phone offers for capture: motion sensors and the back cameras' lens data. Lets us check a new phone
     * (for example the Galaxy A36) without a special build.
     */
    suspend fun deviceReport(context: Context): String = withContext(Dispatchers.IO) {
        buildString {
            appendLine("Moji Studio capture device report")
            val profile = app.mojistudio.capture.DeviceProfile.read(context)
            profile.facts().forEach { appendLine(it) }
            appendLine("SoC: ${if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL else "?"}, Android ${Build.VERSION.RELEASE}")
            appendLine("What the app does on this phone:")
            profile.decisions().forEach { appendLine("  • $it") }
            val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            for (id in cm.cameraIdList) {
                val c = try { cm.getCameraCharacteristics(id) } catch (e: Exception) { continue }
                if (c.get(CameraCharacteristics.LENS_FACING) != CameraCharacteristics.LENS_FACING_BACK) continue
                val map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                val jpeg = map?.getOutputSizes(ImageFormat.JPEG)?.sortedByDescending { it.width * it.height }?.take(4)
                appendLine("Camera $id: level ${c.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)}, " +
                    "focal ${c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.joinToString()} mm, " +
                    "sensor ${c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)} mm, " +
                    "calibration ${if (c.get(CameraCharacteristics.LENS_INTRINSIC_CALIBRATION) != null) "published" else "none"}, " +
                    "JPEG ${jpeg?.joinToString()}")
            }
            val mode = context.getSharedPreferences(app.mojistudio.capture.CameraXCapture.PREFS, Context.MODE_PRIVATE)
                .getString(app.mojistudio.capture.CameraXCapture.KEY_MODE, null) ?: "SMART"
            appendLine("Shutter setting: $mode")
            val caps = _captures.value.orEmpty()
            caps.firstOrNull()?.let { last ->
                appendLine("Last capture: format ${last.manifest.version}, ${last.manifest.camera.imageWidth}x${last.manifest.camera.imageHeight}, ${last.manifest.frameCount} photos, intrinsics ${last.manifest.camera.intrinsicsSource.id}")
            }
        }
    }
}

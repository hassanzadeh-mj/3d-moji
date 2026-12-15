package app.mojistudio.capture

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.StatFs
import androidx.exifinterface.media.ExifInterface
import app.mojistudio.capture.format.CameraInfo
import app.mojistudio.capture.format.CaptureManifest
import app.mojistudio.capture.format.CaptureState
import app.mojistudio.capture.format.CaptureStore
import app.mojistudio.capture.format.DeviceInfo
import app.mojistudio.capture.format.FrameRecord
import app.mojistudio.capture.format.Intrinsics
import app.mojistudio.capture.format.IntrinsicsSource
import app.mojistudio.capture.recon.ReconPlan
import app.mojistudio.capture.recon.ReconRunner
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.RandomAccessFile
import java.io.IOException
import java.security.DigestInputStream
import java.security.MessageDigest

/** Copies the selected JPEGs into the same local capture format used by the reconstruction service. */
internal object PhotoImport {
    enum class Reason { TOO_FEW, NO_NEW_PHOTOS, LOW_STORAGE, UNSUPPORTED, BUSY }
    class Rejected(val reason: Reason) : IOException(reason.name)

    suspend fun save(context: Context, store: CaptureStore, photos: List<Uri>): String {
        val uniqueUris = photos.distinct()
        if (uniqueUris.size < ReconRunner.MIN_PHOTOS) throw Rejected(Reason.TOO_FEW)
        val engine = File(context.applicationInfo.nativeLibraryDir, ReconPlan.library("makescene"))
        if (!engine.canExecute()) throw Rejected(Reason.UNSUPPORTED)
        val neededBytes = ReconPlan.storageNeededBytes(uniqueUris.size)
        if (StatFs(context.filesDir.path).availableBytes < neededBytes) throw Rejected(Reason.LOW_STORAGE)

        val now = System.currentTimeMillis()
        val capture = store.create(
            CaptureManifest(
                id = "", name = "", createdAt = now, updatedAt = now,
                appVersion = context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty(),
                device = DeviceInfo(
                    Build.MANUFACTURER, Build.MODEL,
                    if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL else null, Build.VERSION.SDK_INT,
                ),
                camera = CameraInfo("", 0, 0, null, null, null, IntrinsicsSource.ASSUMED),
                arcoreVersion = null, target = null, frameCount = 0, coverage = 0.0,
                state = CaptureState.RECORDING, importedPhotos = true,
            ),
        )
        try {
            val saved = copyPhotos(context, store, capture.dir, uniqueUris, 1, mutableSetOf())
            if (saved < ReconRunner.MIN_PHOTOS) throw Rejected(Reason.TOO_FEW)
            store.writeManifest(
                capture.dir,
                capture.manifest.copy(frameCount = saved, state = CaptureState.COMPLETE, updatedAt = System.currentTimeMillis()),
            )
            return capture.id
        } catch (error: Exception) {
            store.delete(capture.dir)
            throw error
        }
    }

    suspend fun append(context: Context, store: CaptureStore, id: String, photos: List<Uri>) {
        val dir = store.dirOf(id)
        val original = store.readManifest(dir)
        val originals = File(dir, CaptureStore.IMAGES).listFiles { file -> file.isFile && file.extension == "jpg" }.orEmpty()
        val first = store.nextImageIndex(dir)
        val frames = File(dir, CaptureStore.FRAMES)
        val length = frames.length()
        val fingerprints = mutableSetOf<List<Byte>>()
        val coroutine = currentCoroutineContext()
        val fingerprintBuffer = ByteArray(64 * 1024)
        for (file in originals) {
            coroutine.ensureActive()
            val digest = MessageDigest.getInstance("SHA-256")
            DigestInputStream(file.inputStream(), digest).use { input ->
                while (input.read(fingerprintBuffer) >= 0) coroutine.ensureActive()
            }
            fingerprints.add(digest.digest().toList())
        }
        store.writeManifest(dir, original.copy(state = CaptureState.RECORDING))
        try {
            if (length > 0) RandomAccessFile(frames, "rw").use {
                it.seek(length - 1)
                if (it.read() != '\n'.code) it.write('\n'.code)
            }
            if (copyPhotos(context, store, dir, photos.distinct(), first, fingerprints) == 0) {
                throw Rejected(Reason.NO_NEW_PHOTOS)
            }
            store.writeManifest(dir, original.copy(
                frameCount = store.readFrames(dir).size,
                state = CaptureState.COMPLETE,
                updatedAt = System.currentTimeMillis(),
            ))
        } catch (error: Exception) {
            File(dir, CaptureStore.IMAGES).listFiles().orEmpty()
                .filter { it.extension == "jpg" && (it.nameWithoutExtension.toIntOrNull() ?: 0) >= first }
                .forEach { it.delete() }
            RandomAccessFile(frames, "rw").use { it.setLength(length); it.fd.sync() }
            store.writeManifest(dir, original)
            throw error
        }
    }

    private suspend fun copyPhotos(
        context: Context,
        store: CaptureStore,
        dir: File,
        photos: List<Uri>,
        first: Int,
        fingerprints: MutableSet<List<Byte>>,
    ): Int {
        val staging = File(dir, "importing.jpg")
        val imageDir = File(dir, CaptureStore.IMAGES)
        val oldCount = imageDir.listFiles { file -> file.extension == "jpg" }.orEmpty().size
        val neededBytes = ReconPlan.storageNeededBytes(oldCount + photos.size)
        val coroutine = currentCoroutineContext()
        val buffer = ByteArray(64 * 1024)
        var saved = 0
        try {
            for (uri in photos) {
                coroutine.ensureActive()
                if (StatFs(dir.path).availableBytes < neededBytes) throw Rejected(Reason.LOW_STORAGE)
                val source = context.contentResolver.openInputStream(uri) ?: continue
                val digest = MessageDigest.getInstance("SHA-256")
                DigestInputStream(source, digest).use { input ->
                    staging.outputStream().use { output ->
                        while (true) {
                            coroutine.ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                        }
                    }
                }
                val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(staging.path, options)
                if (options.outMimeType != "image/jpeg" || options.outWidth <= 0 || options.outHeight <= 0 ||
                    !fingerprints.add(digest.digest().toList())
                ) continue
                val index = first + saved
                val name = CaptureStore.imageName(index)
                val rotation = runCatching { ExifInterface(staging).rotationDegrees }.getOrDefault(0)
                val width = options.outWidth
                val height = options.outHeight
                val focal = maxOf(width, height).toDouble()
                store.appendFrame(
                    dir,
                    FrameRecord(
                        index, name, 0L, null,
                        Intrinsics(focal, focal, width / 2.0, height / 2.0, width, height),
                        null, manual = true, rotationDegrees = rotation,
                    ),
                )
                if (!staging.renameTo(File(dir, name))) throw IOException("could not save imported photo")
                saved++
                if (StatFs(dir.path).availableBytes < neededBytes) throw Rejected(Reason.LOW_STORAGE)
            }
            coroutine.ensureActive()
            return saved
        } finally {
            staging.delete()
        }
    }
}

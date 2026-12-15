package app.mojistudio.capture.recon

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.IOException

/** An alternate sampling scale for feature extraction on small JPEGs. The capture retains its original photos. */
internal object SmallPhotoRetry {
    private val lensTags = listOf(
        ExifInterface.TAG_MAKE,
        ExifInterface.TAG_MODEL,
        ExifInterface.TAG_FOCAL_LENGTH,
        ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM,
        ExifInterface.TAG_ORIENTATION,
    )

    fun supports(width: Int, height: Int): Boolean =
        width > 0 && height > 0 && maxOf(width, height) <= 800

    fun prepare(photos: List<File>, destination: File, checkCancelled: () -> Unit): Boolean {
        for (photo in photos) {
            checkCancelled()
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(photo.path, bounds)
            if (!supports(bounds.outWidth, bounds.outHeight)) return false
        }
        if (!destination.mkdir()) throw IOException("could not create alternate photo folder")
        for (photo in photos) {
            checkCancelled()
            val original = BitmapFactory.decodeFile(photo.path) ?: return false
            try {
                val sampled = Bitmap.createScaledBitmap(original, original.width * 2, original.height * 2, true)
                try {
                    val output = destination.resolve(photo.name)
                    if (!output.outputStream().use { sampled.compress(Bitmap.CompressFormat.JPEG, 95, it) }) {
                        throw IOException("could not write alternate image")
                    }
                    val source = ExifInterface(photo)
                    val attributes = lensTags.mapNotNull { tag -> source.getAttribute(tag)?.let { tag to it } }
                    if (attributes.isNotEmpty()) {
                        val target = ExifInterface(output)
                        attributes.forEach { (tag, value) -> target.setAttribute(tag, value) }
                        target.saveAttributes()
                    }
                } finally {
                    if (sampled !== original) sampled.recycle()
                }
            } finally {
                original.recycle()
            }
        }
        return true
    }
}

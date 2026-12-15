package app.mojistudio.capture.recon

import java.io.File
import java.io.IOException

/** Keeps the last complete model available across failed or interrupted replacements. */
internal object PublishedModel {
    private const val MODEL = "model"
    private const val BACKUP = "model.previous"
    const val OUTPUT = "model.obj"

    fun current(captureDir: File): File? {
        val published = File(captureDir, MODEL)
        val previous = File(captureDir, BACKUP)
        return listOf(published, previous).firstOrNull { File(it, OUTPUT).isFile }
    }

    fun replace(captureDir: File, staged: File) {
        val published = File(captureDir, MODEL)
        val previous = File(captureDir, BACKUP)
        if (!File(staged, OUTPUT).isFile) throw IOException("staged model is missing")
        if (File(published, OUTPUT).isFile) {
            if (previous.exists() && !previous.deleteRecursively()) {
                throw IOException("could not remove stale model backup")
            }
            if (!published.renameTo(previous)) throw IOException("could not preserve the previous model")
        } else if (published.exists() && !published.deleteRecursively()) {
            throw IOException("could not clear the incomplete model directory")
        }
        if (!staged.renameTo(published)) {
            // If restoration itself fails, current() still makes the previous model available.
            if (previous.exists()) previous.renameTo(published)
            throw IOException("could not publish the new model")
        }
        previous.deleteRecursively()
    }
}

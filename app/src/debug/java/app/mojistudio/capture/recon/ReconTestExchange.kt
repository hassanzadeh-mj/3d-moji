package app.mojistudio.capture.recon

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** Debug artifact exchange for test devices that allow Appium file transfer but have no ADB shell. */
internal class ReconTestExchange(
    private val filesDir: File,
    private val exchange: File,
    private val captureId: String,
) {
    private val root = filesDir.resolve("recon")
    private val work = root.resolve(captureId)
    private val saved = root.resolve("$captureId.test-review")
    private val baseline = root.resolve("$captureId.test-baseline")
    private val maskArchive = exchange.resolve("test-masks.zip")

    /** Returns true when the restored capture should be resumed with masks. */
    fun execute(action: String): Boolean {
        require(captureId.matches(Regex("[0-9]{8}-[0-9]{6}(-[0-9]+)?"))) { "invalid capture ID" }
        val status = ReconRunner.readStatus(root, captureId) ?: error("capture has no reconstruction status")
        when (action) {
            "snapshot" -> {
                check(status.state == ReconStatus.State.REVIEW) { "pause the capture for box review first" }
                snapshot()
            }
            "masked" -> {
                check(status.state == ReconStatus.State.DONE) { "finish and export the baseline first" }
                restoreForMaskedRun()
                return true
            }
            else -> error("unknown test action")
        }
        return false
    }

    private fun snapshot() {
        check(!saved.exists()) { "review snapshot already exists" }
        check(saved.mkdir()) { "could not create the review snapshot" }
        try {
            val scene = work.resolve("scene")
            check(scene.copyRecursively(saved.resolve("scene"))) { "could not save the review scene" }
            work.resolve("status.json").copyTo(saved.resolve("status.json"))
            val boxReport = scene.resolve("objbox_report.txt")
            if (boxReport.isFile) boxReport.copyTo(exchange.resolve("objbox-report.txt"), overwrite = true)
            // Create the receive file as the app. Android scoped storage can hide
            // directory contents created by the remote device's shell.
            maskArchive.outputStream().close()
            ZipOutputStream(exchange.resolve("review-images.zip").outputStream().buffered()).use { zip ->
                for (view in scene.resolve("views").listFiles().orEmpty().sortedBy { it.name }) {
                    val photo = view.resolve("undistorted.png")
                    if (!photo.isFile) continue
                    zip.putNextEntry(ZipEntry("${view.name}.png"))
                    photo.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
            }
        } catch (e: Exception) {
            saved.deleteRecursively()
            throw e
        }
    }

    private fun restoreForMaskedRun() {
        check(saved.resolve("scene").isDirectory) { "review snapshot is missing" }
        check(!baseline.exists()) { "baseline is already archived" }
        check(maskArchive.isFile && maskArchive.length() > 0) { "test-masks.zip has not been received" }
        val expected = saved.resolve("scene/views").listFiles().orEmpty()
            .filter { it.resolve("undistorted.png").isFile }
            .map { "${it.name}.mask.png" }.toSet()
        check(expected.isNotEmpty()) { "review snapshot has no camera images" }
        val masks = filesDir.resolve("recon-masks").resolve(captureId)
        check(masks.isDirectory || masks.mkdirs()) { "could not create the mask directory" }
        ZipFile(maskArchive).use { archive ->
            val entries = archive.entries().toList()
            check(entries.size == expected.size && entries.map { it.name }.toSet() == expected) {
                "test-masks.zip must contain one PNG for each review image"
            }
            for (entry in entries) {
                archive.getInputStream(entry).use { input ->
                    masks.resolve(entry.name).outputStream().use { input.copyTo(it) }
                }
            }
        }
        val restore = root.resolve("$captureId.test-restore")
        check(restore.mkdir()) { "could not stage the review scene" }
        try {
            check(saved.copyRecursively(restore, overwrite = true)) { "could not restore the review scene" }
            check(work.renameTo(baseline)) { "could not archive the baseline" }
            if (!restore.renameTo(work)) {
                check(baseline.renameTo(work)) { "could not restore the baseline after a failed move" }
                error("could not start the masked replay")
            }
        } finally {
            restore.deleteRecursively()
        }
    }
}

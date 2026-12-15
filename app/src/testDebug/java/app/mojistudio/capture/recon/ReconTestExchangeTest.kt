package app.mojistudio.capture.recon

import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReconTestExchangeTest {
    @get:Rule val temporary = TemporaryFolder()
    private val id = "20261201-123456"

    @Test fun `masked replay restores the original cameras and keeps the baseline artifacts`() {
        val files = temporary.newFolder()
        val exchange = temporary.newFolder()
        val work = files.resolve("recon").resolve(id)
        val scene = work.resolve("scene")
        val photo = scene.resolve("views/view_0000.mve/undistorted.png")
        photo.parentFile!!.mkdirs()
        photo.writeText("undistorted image")
        scene.resolve("synth_0.out").writeText("original camera poses")
        val status = work.resolve("status.json")
        val review = ReconStatus(id, ReconStatus.State.REVIEW)
        status.writeText(review.encode())

        val comparison = ReconTestExchange(files, exchange, id)
        assertFalse(comparison.execute("snapshot"))
        ZipFile(exchange.resolve("review-images.zip")).use { archive ->
            val entry = archive.getEntry("view_0000.mve.png")
            assertEquals("undistorted image", archive.getInputStream(entry).bufferedReader().use { it.readText() })
        }

        scene.deleteRecursively()
        work.resolve("depth0000.dmap").writeText("baseline depth")
        status.writeText(review.copy(state = ReconStatus.State.DONE).encode())
        val stagedMasks = exchange.resolve("test-masks.zip")
        assertTrue(stagedMasks.isFile)
        ZipOutputStream(stagedMasks.outputStream()).use { archive ->
            archive.putNextEntry(ZipEntry("view_0000.mve.mask.png"))
            archive.write("test mask".encodeToByteArray())
            archive.closeEntry()
        }

        assertTrue(comparison.execute("masked"))
        assertEquals("original camera poses", scene.resolve("synth_0.out").readText())
        assertEquals(review, ReconStatus.decode(status.readText()))
        assertFalse(work.resolve("depth0000.dmap").exists())
        assertEquals("baseline depth", work.parentFile!!.resolve("$id.test-baseline/depth0000.dmap").readText())
        assertEquals("test mask", files.resolve("recon-masks/$id/view_0000.mve.mask.png").readText())
    }
}

package app.mojistudio.capture.recon

import app.mojistudio.capture.format.CaptureStore
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ScanCoverageTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun `upper views never mark a missing lower viewpoint as covered`() {
        val coverage = ScanCoverage.fromCentres(
            listOf(BoxReview.V3(2.0, 0.0, 0.0), BoxReview.V3(-2.0, 0.0, 3.0)),
            objectHeight = 0.0,
        )!!
        assertEquals(listOf(0), coverage.lower.indices.filter { coverage.lower[it] })
        assertEquals(listOf(6), coverage.upper.indices.filter { coverage.upper[it] })
        assertNull(ScanCoverage.fromCentres(listOf(BoxReview.V3(0.0, 0.0, 3.0)), objectHeight = 0.0))
    }

    @Test fun `new photos require a new camera analysis before resuming`() {
        val capture = temp.newFolder()
        val images = File(capture, CaptureStore.IMAGES).apply { mkdir() }
        File(images, "000001.jpg").createNewFile()
        val scene = temp.newFolder()
        File(scene, "objbox.txt").writeText("-1,-1,0,1,1,2")
        val review = ReconStatus("test", ReconStatus.State.REVIEW, photos = 1)
        assertTrue(ReconRunner.isReviewCurrent(review, capture, scene))
        File(images, "000002.jpg").createNewFile()
        assertFalse(ReconRunner.isReviewCurrent(review, capture, scene))
        // If one input could not be read by the importer, the recorded raw count is authoritative.
        File(scene, ReconRunner.REVIEW_INPUT_COUNT).writeText("2")
        assertTrue(ReconRunner.isReviewCurrent(review, capture, scene))
        File(images, "000003.jpg").createNewFile()
        assertFalse(ReconRunner.isReviewCurrent(review, capture, scene))
    }

    @Test fun `legacy scene shows usable photos and points without inventing directional coverage`() {
        val capture = temp.newFolder()
        val images = File(capture, CaptureStore.IMAGES).apply { mkdir() }
        File(images, "000001.jpg").createNewFile()
        File(images, "000002.jpg").createNewFile()
        val scene = temp.newFolder()
        File(scene, "objbox.txt").writeText("-1,-2,-3,2,3,4")
        val view = File(scene, "views/view_0000.mve").apply { mkdirs() }
        val meta = "focal_length = 1\nrotation = 1 0 0 0 1 0 0 0 1\ntranslation = -1 0 0\n"
        File(view, "meta.ini").writeText("name = 000001\n$meta")
        File(view, "undistorted.png").createNewFile()
        val rejected = File(scene, "views/view_0001.mve").apply { mkdirs() }
        File(rejected, "meta.ini").writeText("name = 000002\n$meta")
        File(scene, "synth_0.out").writeText("# bundle\n1 2\n" + "camera\n".repeat(5) +
            "0 0 0\n0 0 0\n0\n8 8 8\n0 0 0\n0\n")
        val review = ScanCoverage.read(capture, scene)
        assertEquals(listOf(true, false), review.photos.map { it.registered })
        assertEquals(1, review.points.size)
        assertFalse(review.editableBox)
        assertNull(review.rings)
        File(scene, "objbox.txt").writeText("-2,-2,-2,2,2,2")
        File(scene, "aligned.txt").createNewFile()
        val aligned = ScanCoverage.read(capture, scene)
        assertTrue(aligned.editableBox)
        assertTrue(aligned.rings!!.lower[0])
    }
}

package app.mojistudio.capture.recon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ObjectMasksTest {
    private val camera = ColmapExport.View(
        0, "view.png", doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0),
        doubleArrayOf(0.0, 0.0, 0.0), 800, 400, 400.0, 400.0, 400.0, 200.0,
    )

    @Test
    fun seedsFromProjectedObjectCentreInPhotoCoordinates() {
        assertEquals(ObjectMasks.Prompt(0.625f, 0.25f), ObjectMasks.seed(camera, "0,-2,3,2,0,5"))
    }

    @Test
    fun noAutomaticMaskPromptForInvisibleOrInvalidBoxes() {
        assertNull(ObjectMasks.seed(camera, "0,-2,-5,2,0,-3"))
        assertNull(ObjectMasks.seed(camera, "19,-2,3,21,0,5"))
        assertNull(ObjectMasks.seed(camera, "2,-2,3,0,0,5"))
    }
}

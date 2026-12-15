package app.mojistudio.capture.recon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class PublishedModelTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun replacesCompletedModel() {
        val capture = temporary.newFolder()
        writeModel(File(capture, "model"), "first")
        val candidate = File(capture, "model.tmp")
        writeModel(candidate, "second")

        PublishedModel.replace(capture, candidate)

        assertEquals("second", content(capture))
        assertFalse(File(capture, "model.previous").exists())
    }

    @Test fun preservesModelWhenPublishFails() {
        val capture = temporary.newFolder()
        val model = File(capture, "model")
        writeModel(model, "first")
        // Saving the current model moves this deliberately nested candidate away from its original path.
        val candidate = File(model, "candidate")
        writeModel(candidate, "second")

        assertThrows(IOException::class.java) { PublishedModel.replace(capture, candidate) }

        assertEquals("first", content(capture))
    }

    @Test fun findsPreviousModelAfterInterruptedPublish() {
        val capture = temporary.newFolder()
        writeModel(File(capture, "model.previous"), "first")
        val candidate = File(capture, "model.tmp")
        writeModel(candidate, "second")

        assertEquals("first", content(capture))

        PublishedModel.replace(capture, candidate)

        assertEquals("second", content(capture))
        assertFalse(File(capture, "model.previous").exists())
    }

    private fun writeModel(directory: File, content: String) {
        directory.mkdirs()
        File(directory, PublishedModel.OUTPUT).writeText(content)
    }

    private fun content(capture: File): String =
        File(checkNotNull(PublishedModel.current(capture)), PublishedModel.OUTPUT).readText()
}

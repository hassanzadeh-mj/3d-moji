package app.mojistudio.capture.recon

import android.app.Activity
import android.os.Bundle
import app.mojistudio.capture.format.CaptureStore
import java.io.File

/**
 * Debug builds only (src/debug): starts or cancels a reconstruction from adb, before the app has its own screens
 * for it. An activity rather than a broadcast, because Android only lets a visible app start a foreground service.
 *
 *   adb shell am start -n app.objectscanner.debug/app.mojistudio.capture.recon.ReconDebugActivity --es id <captureId>
 *   adb shell am start -n app.objectscanner.debug/app.mojistudio.capture.recon.ReconDebugActivity --es id <captureId> --ez review true
 *   adb shell am start -n app.objectscanner.debug/app.mojistudio.capture.recon.ReconDebugActivity --es id <captureId> --ez testReview true
 *   adb shell am start -n app.objectscanner.debug/app.mojistudio.capture.recon.ReconDebugActivity --es id <captureId> --ez resume true
 *   adb shell am start -n app.objectscanner.debug/app.mojistudio.capture.recon.ReconDebugActivity --es id <captureId> --ez resume true --ez testMasks true
 *   adb shell am start -n app.objectscanner.debug/app.mojistudio.capture.recon.ReconDebugActivity --ez cancel true
 */
class ReconDebugActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val exchange = getExternalFilesDir("recon-test")
        val request = exchange?.resolve("request.txt")
        if (request != null && request.isFile && !intent.hasExtra("id") && !intent.hasExtra("cancel")) {
            val action = request.readText().trim()
            request.delete()
            exchange.resolve("result.txt").delete()
            val captures = CaptureStore(File(filesDir, CaptureStore.DIR))
            val id = captures.list().firstOrNull()?.manifest?.id
            if (id == null) {
                exchange.resolve("result.txt").writeText("error: no capture")
                finish()
                return
            }
            if (action == "review" || action == "baseline") {
                if (action == "review") ReconService.start(this, id, testReview = true)
                else ReconService.resume(this, id)
                exchange.resolve("result.txt").writeText("ok: $action $id")
                finish()
                return
            }
            Thread {
                val result = runCatching { ReconTestExchange(filesDir, exchange, id).execute(action) }
                runOnUiThread {
                    val message = result.fold(
                        onSuccess = { resume ->
                            if (resume) ReconService.resume(this, id, useTestMasks = true)
                            "ok: $action $id"
                        },
                        onFailure = { "error: ${it.message}" },
                    )
                    exchange.resolve("result.txt").writeText(message)
                    finish()
                }
            }.start()
            return
        }
        if (intent.getBooleanExtra("cancel", false)) ReconService.cancel(this)
        else intent.getStringExtra("id")?.takeIf(::validCapture)?.let { id ->
            if (intent.getBooleanExtra("resume", false)) {
                ReconService.resume(this, id, useTestMasks = intent.getBooleanExtra("testMasks", false))
            } else {
                ReconService.start(
                    this, id,
                    review = intent.getBooleanExtra("review", false),
                    testReview = intent.getBooleanExtra("testReview", false),
                )
            }
        }
        finish()
    }

    private fun validCapture(id: String): Boolean {
        val root = File(filesDir, CaptureStore.DIR)
        return id.matches(Regex("[0-9]{8}-[0-9]{6}(-[0-9]+)?")) && CaptureStore(root).dirOf(id).isDirectory
    }
}

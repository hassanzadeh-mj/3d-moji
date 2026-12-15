package app.mojistudio.capture.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.mojistudio.R
import app.mojistudio.capture.recon.ObjectMasks
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ObjectMaskDialog(view: ObjectMasks.View, onUpdated: () -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var foreground by remember(view) { mutableStateOf(true) }
    var prompts by remember(view) { mutableStateOf(emptyList<ObjectMasks.Prompt>()) }
    var busy by remember(view) { mutableStateOf(false) }
    var failed by remember(view) { mutableStateOf(false) }
    var revision by remember(view) { mutableStateOf(0) }
    val photo by produceState<Bitmap?>(null, view) {
        value = withContext(Dispatchers.IO) { ObjectMasks.sample(view.image, view.camera.w, view.camera.h) }
    }
    val overlay by produceState<Bitmap?>(null, view, revision) {
        value = withContext(Dispatchers.IO) {
            ObjectMasks.sample(view.mask, view.camera.w, view.camera.h)?.let { mask ->
                try {
                    val pixels = IntArray(mask.width * mask.height)
                    mask.getPixels(pixels, 0, mask.width, 0, 0, mask.width, mask.height)
                    for (i in pixels.indices) pixels[i] = if (pixels[i] == android.graphics.Color.WHITE) 0 else 0xcc121517.toInt()
                    Bitmap.createBitmap(pixels, mask.width, mask.height, Bitmap.Config.ARGB_8888)
                } finally {
                    mask.recycle()
                }
            }
        }
    }
    AlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        title = { Text(stringResource(R.string.recon_masks_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.recon_masks_edit_hint))
                val aspect = view.camera.w.toFloat() / view.camera.h
                Box(
                    Modifier.fillMaxWidth().height(216.dp).pointerInput(view, foreground, prompts, busy) {
                        detectTapGestures { point ->
                            if (!busy && prompts.size < 24) {
                                val width = minOf(size.width.toFloat(), size.height * aspect)
                                val height = width / aspect
                                val x = (point.x - (size.width - width) / 2) / width
                                val y = (point.y - (size.height - height) / 2) / height
                                if (x in 0f..1f && y in 0f..1f) prompts = prompts + ObjectMasks.Prompt(x, y, foreground)
                            }
                        }
                    },
                ) {
                    photo?.let { Image(it.asImageBitmap(), view.name, Modifier.fillMaxSize()) }
                    overlay?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize()) }
                    Canvas(Modifier.fillMaxSize()) {
                        val width = minOf(size.width, size.height * aspect)
                        val height = width / aspect
                        for (point in prompts) {
                            val center = Offset((size.width - width) / 2 + width * point.x, (size.height - height) / 2 + height * point.y)
                            drawCircle(Color.White, 6.dp.toPx(), center)
                            drawCircle(if (point.foreground) Color(0xff107a44) else Color(0xffbc2424), 4.dp.toPx(), center)
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(foreground, { foreground = true }, { Text(stringResource(R.string.recon_masks_add)) }, enabled = !busy)
                    FilterChip(!foreground, { foreground = false }, { Text(stringResource(R.string.recon_masks_remove)) }, enabled = !busy)
                    TextButton(onClick = { prompts = emptyList() }, enabled = prompts.isNotEmpty() && !busy) {
                        Text(stringResource(R.string.recon_masks_reset))
                    }
                }
                if (busy) CircularProgressIndicator()
                if (failed) Text(stringResource(R.string.recon_masks_edit_failed))
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && prompts.any { it.foreground },
                onClick = {
                    busy = true
                    failed = false
                    val selected = prompts
                    scope.launch {
                        try {
                            val updated = withContext(Dispatchers.IO) {
                                ObjectMasks.open(context).use { ObjectMasks.write(it, view, selected) }
                            }
                            failed = !updated
                            if (updated) {
                                revision++
                                onUpdated()
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            failed = true
                        } catch (_: LinkageError) {
                            failed = true
                        } finally {
                            busy = false
                        }
                    }
                },
            ) { Text(stringResource(R.string.recon_masks_update)) }
        },
        dismissButton = { TextButton(onClick = onClose, enabled = !busy) { Text(stringResource(R.string.close)) } },
    )
}

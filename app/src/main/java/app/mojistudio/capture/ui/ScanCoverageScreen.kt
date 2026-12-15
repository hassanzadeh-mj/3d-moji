package app.mojistudio.capture.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.mojistudio.R
import app.mojistudio.capture.recon.ScanCoverage
import app.mojistudio.capture.recon.BoxReview
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.cos
import kotlin.math.sin

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ScanCoverageScreen(
    captureDir: File,
    sceneDir: File,
    onBack: () -> Unit,
    onAddPhotos: () -> Unit,
    onTakePhotos: () -> Unit,
    onCheckBox: () -> Unit,
    onBuild: (useMasks: Boolean) -> Unit,
) {
    BackHandler(onBack = onBack)
    val loading by produceState<Result<ScanCoverage.Review>?>(null, captureDir, sceneDir) {
        value = withContext(Dispatchers.IO) { runCatching { ScanCoverage.read(captureDir, sceneDir) } }
    }
    val review = loading?.getOrNull()
    var inspectedPhoto by remember(captureDir) { mutableStateOf<ScanCoverage.Photo?>(null) }
    var maskRevision by remember(captureDir) { mutableStateOf(0) }
    val registeredPhotos = review?.photos.orEmpty().filter { it.registered }
    val availableMasks = remember(review, maskRevision) {
        registeredPhotos.count { it.maskView?.mask?.isFile == true }
    }
    val masksAvailable = registeredPhotos.isNotEmpty() && availableMasks == registeredPhotos.size
    val canReviewMasks = registeredPhotos.any { it.maskView != null }
    Scaffold(containerColor = MaterialTheme.colorScheme.background, topBar = {
        TopAppBar(
            title = { Text(stringResource(R.string.recon_coverage_title), style = MaterialTheme.typography.headlineSmall) },
            navigationIcon = { TextButton(onClick = onBack) { Text(stringResource(R.string.recon_coverage_back)) } },
        )
    }) { insets ->
        if (loading == null) {
            Box(Modifier.fillMaxSize().padding(insets), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            return@Scaffold
        }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(104.dp),
            modifier = Modifier.fillMaxSize().padding(insets),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (review == null || review.photos.isEmpty()) {
                        Text(stringResource(R.string.recon_coverage_unavailable))
                    } else {
                        val registered = review.photos.count { it.registered }
                        Text(
                            stringResource(R.string.recon_coverage_count, registered, review.photos.size),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        val rings = review.rings
                        if (rings != null) {
                            RegisteredRings(rings)
                            Text(stringResource(R.string.recon_coverage_rings_hint))
                        } else {
                            Text(stringResource(R.string.recon_coverage_no_direction))
                        }
                        if (review.points.isNotEmpty()) {
                            Text(stringResource(R.string.recon_coverage_points), style = MaterialTheme.typography.titleSmall)
                            CoveragePoints(review.points)
                        }
                        Text(stringResource(R.string.recon_coverage_capture_hint))
                    }
                    Button(onClick = onAddPhotos, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.recon_coverage_add))
                    }
                    OutlinedButton(onClick = onTakePhotos, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.recon_coverage_take))
                    }
                    if (review?.editableBox == true) {
                        OutlinedButton(onClick = onCheckBox, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.recon_coverage_box))
                        }
                    }
                    if (canReviewMasks) {
                        Text(stringResource(R.string.recon_masks_count, availableMasks, registeredPhotos.size))
                        Text(stringResource(R.string.recon_masks_hint))
                        Button(onClick = { onBuild(true) }, enabled = masksAvailable, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.recon_masks_build))
                        }
                    }
                    TextButton(onClick = { onBuild(false) }, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(if (canReviewMasks) R.string.recon_masks_build_full else R.string.recon_build))
                    }
                }
            }
            if (review != null) {
                for ((registered, group) in review.photos.groupBy { it.registered }.toSortedMap()) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Text(
                            stringResource(if (registered) R.string.recon_coverage_used else R.string.recon_coverage_unused),
                            style = MaterialTheme.typography.titleSmall,
                        )
                    }
                    items(group, key = { it.file.name }) { photo ->
                        Column(Modifier.clickable { inspectedPhoto = photo }) {
                            CoverageImage(photo, 360, Modifier.fillMaxWidth().height(88.dp), ContentScale.Crop)
                            photo.maskView?.let { view ->
                                val available = remember(view, maskRevision) { view.mask.isFile }
                                Text(
                                    stringResource(if (available) R.string.recon_masks_ready else R.string.recon_masks_missing),
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    inspectedPhoto?.let { photo ->
        val view = photo.maskView
        if (view != null) {
            ObjectMaskDialog(view, onUpdated = { maskRevision++ }, onClose = { inspectedPhoto = null })
            return@let
        }
        AlertDialog(
            onDismissRequest = { inspectedPhoto = null },
            title = { Text(stringResource(if (photo.registered) R.string.recon_coverage_used else R.string.recon_coverage_unused)) },
            text = { CoverageImage(photo, 1000, Modifier.fillMaxWidth().height(280.dp), ContentScale.Fit) },
            confirmButton = { TextButton(onClick = { inspectedPhoto = null }) { Text(stringResource(R.string.close)) } },
        )
    }
}

@Composable
private fun RegisteredRings(rings: ScanCoverage.Rings) {
    val filled = MaterialTheme.colorScheme.primary
    val empty = MaterialTheme.colorScheme.outlineVariant
    val description = stringResource(
        R.string.recon_coverage_rings_description,
        rings.lower.count { it }, rings.upper.count { it }, ScanCoverage.SECTORS,
    )
    Canvas(Modifier.fillMaxWidth().height(128.dp).semantics { contentDescription = description }) {
        val step = 360f / ScanCoverage.SECTORS
        val base = size.minDimension
        for ((fraction, ring) in listOf(.88f to rings.lower, .60f to rings.upper)) {
            val diameter = base * fraction
            val origin = center - Offset(diameter / 2, diameter / 2)
            ring.forEachIndexed { index, covered ->
                drawArc(
                    color = if (covered) filled else empty,
                    startAngle = -90f - step / 2 - index * step,
                    sweepAngle = step - 5f,
                    useCenter = false,
                    topLeft = origin,
                    size = Size(diameter, diameter),
                    style = Stroke(width = 8.dp.toPx()),
                )
            }
        }
    }
}

@Composable
private fun CoveragePoints(points: List<BoxReview.V3>) {
    var yaw by remember(points) { mutableFloatStateOf(0f) }
    var tilt by remember(points) { mutableFloatStateOf(0f) }
    val accent = MaterialTheme.colorScheme.primary
    val hint = stringResource(R.string.recon_coverage_points)
    Canvas(
        Modifier.fillMaxWidth().height(160.dp).background(MaterialTheme.colorScheme.surfaceVariant)
            .semantics { contentDescription = hint }
            .pointerInput(points) {
                detectDragGestures { change, delta ->
                    change.consume()
                    yaw += delta.x / 140f
                    tilt += delta.y / 140f
                }
            },
    ) {
        val scale = size.minDimension * .88f
        val sinYaw = sin(yaw)
        val cosYaw = cos(yaw)
        val sinTilt = sin(tilt)
        val cosTilt = cos(tilt)
        for (p in points) {
            val x = p.x * cosYaw + p.z * sinYaw
            val depth = p.z * cosYaw - p.x * sinYaw
            val y = p.y * cosTilt - depth * sinTilt
            drawCircle(accent.copy(alpha = .75f), 1.4.dp.toPx(), center + Offset(x.toFloat(), y.toFloat()) * scale)
        }
    }
}

@Composable
private fun CoverageImage(photo: ScanCoverage.Photo, maxSize: Int, modifier: Modifier, scale: ContentScale) {
    val thumbnail by produceState<Bitmap?>(null, photo, maxSize) {
        value = withContext(Dispatchers.IO) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(photo.file.path, bounds)
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maxSize) sample *= 2
            val bitmap = BitmapFactory.decodeFile(photo.file.path, BitmapFactory.Options().apply { inSampleSize = sample })
            if (bitmap != null && photo.rotation != 0) {
                val upright = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height,
                    Matrix().apply { postRotate(photo.rotation.toFloat()) }, true)
                if (upright !== bitmap) bitmap.recycle()
                upright
            } else bitmap
        }
    }
    val background = modifier.background(MaterialTheme.colorScheme.surfaceVariant)
    val image = thumbnail
    if (image == null) Box(background)
    else Image(image.asImageBitmap(), photo.file.name, background, contentScale = scale)
}

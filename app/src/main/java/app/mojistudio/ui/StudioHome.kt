package app.mojistudio.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.mojistudio.R

@Composable
internal fun MojiLogo(modifier: Modifier = Modifier) {
    Image(painterResource(R.drawable.moji_mark), contentDescription = null, modifier = modifier)
}

@Composable
internal fun StudioHome(
    onCapture: () -> Unit,
    onOpen: () -> Unit,
    onLibrary: () -> Unit,
    compact: Boolean,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.widthIn(max = 480.dp).fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Surface(shape = MaterialTheme.shapes.extraLarge, color = Color(0xFF40263F)) {
            Column {
                ScanIllustration(Modifier.fillMaxWidth().height(if (compact) 112.dp else 172.dp))
                Column(
                    Modifier.padding(start = 22.dp, end = 22.dp, bottom = 22.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        stringResource(R.string.empty_title),
                        style = MaterialTheme.typography.displaySmall,
                        color = Color(0xFFFFF3E9),
                    )
                    Text(
                        stringResource(R.string.empty_body),
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color(0xFFF2C9DF),
                    )
                }
            }
        }
        Button(
            onClick = onCapture,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp),
        ) {
            Icon(Icons.Outlined.CameraAlt, contentDescription = null)
            Spacer(Modifier.width(10.dp))
            Text(stringResource(R.string.capture_object))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(
                onClick = onOpen,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.weight(1f).heightIn(min = 50.dp),
            ) {
                Icon(Icons.Outlined.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.open_file))
            }
            TextButton(
                onClick = onLibrary,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.weight(1f).heightIn(min = 50.dp),
            ) {
                Icon(Icons.Outlined.Inventory2, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.captures_title))
            }
        }
    }
}

@Composable
private fun ScanIllustration(modifier: Modifier) {
    val ink = Color(0xFFF8BEA7)
    val faintInk = ink.copy(alpha = 0.32f)
    val panel = Brush.horizontalGradient(listOf(Color(0xFF40263F), Color(0xFF593353), Color(0xFF40263F)))

    Box(modifier.background(panel)) {
        Canvas(Modifier.matchParentSize()) {
            val scale = size.height
            val origin = Offset(size.width / 2f, size.height * 0.48f)
            fun point(x: Float, y: Float) = origin + Offset(x * scale, y * scale)
            val top = point(0f, -0.37f)
            val left = point(-0.25f, -0.20f)
            val right = point(0.25f, -0.20f)
            val middle = point(0f, -0.02f)
            val lowerLeft = point(-0.25f, 0.12f)
            val lowerRight = point(0.25f, 0.12f)
            val bottom = point(0f, 0.30f)

            drawOval(
                color = faintInk,
                topLeft = point(-0.47f, 0.02f),
                size = Size(scale * 0.94f, scale * 0.39f),
                style = Stroke(1.dp.toPx()),
            )
            drawPath(
                path = Path().apply {
                    moveTo(top.x, top.y)
                    lineTo(left.x, left.y)
                    lineTo(lowerLeft.x, lowerLeft.y)
                    lineTo(bottom.x, bottom.y)
                    lineTo(lowerRight.x, lowerRight.y)
                    lineTo(right.x, right.y)
                    close()
                },
                color = ink,
                style = Stroke(1.7.dp.toPx()),
            )
            listOf(left, right, bottom).forEach { drawLine(ink, middle, it, 1.6.dp.toPx()) }
            listOf(top, left, right, lowerLeft, lowerRight, bottom, middle).forEach {
                drawCircle(Color(0xFFFFD6B6), 2.8.dp.toPx(), it)
            }

            val markerHalfWidth = (size.width / scale * 0.37f).coerceAtMost(0.68f)
            for (horizontal in listOf(-1f, 1f)) {
                for (vertical in listOf(-1f, 1f)) {
                    val corner = point(markerHalfWidth * horizontal, 0.35f * vertical)
                    drawLine(faintInk, corner, corner - Offset(0.07f * scale * horizontal, 0f), 1.5.dp.toPx())
                    drawLine(faintInk, corner, corner - Offset(0f, 0.07f * scale * vertical), 1.5.dp.toPx())
                }
            }
        }
    }
}

package app.mojistudio.capture.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.StatFs
import android.text.format.Formatter
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.mojistudio.R
import app.mojistudio.capture.CameraXCapture
import app.mojistudio.capture.recon.ReconPlan
import app.mojistudio.capture.recon.ReconRunner
import app.mojistudio.capture.ui.CaptureLibraryViewModel.PhotoImportState
import app.mojistudio.ui.theme.MojiTheme
import app.mojistudio.ui.theme.ThemePreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Guided capture: the captures library, the capture screen and the summary. A separate activity, so the camera is
 * only ever opened here, never by the viewer.
 */
class CaptureActivity : ComponentActivity() {

    private val library: CaptureLibraryViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        val themePrefs = ThemePreferences(this)
        val systemDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val dark = themePrefs.savedDarkTheme() ?: systemDark
        setTheme(if (dark) R.style.Theme_Moji_Dark else R.style.Theme_Moji_Light)
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences(CameraXCapture.PREFS, Context.MODE_PRIVATE)
        // Opened with "Capture an object": go straight to a new capture, and closing it returns to the viewer.
        val startNew = savedInstanceState == null && intent.getBooleanExtra(EXTRA_START_NEW, false)
        val returnToViewer = intent.getBooleanExtra(EXTRA_START_NEW, false)
        // From the coverage review notification: open that capture's summary.
        val openCapture = if (savedInstanceState == null) intent.getStringExtra(app.mojistudio.capture.recon.ReconService.EXTRA_OPEN_CAPTURE) else null

        setContent {
            val darkTheme = themePrefs.savedDarkTheme() ?: isSystemInDarkTheme()
            var screen by rememberSaveable {
                mutableStateOf(if (startNew) Screen.PREFLIGHT else if (openCapture != null) Screen.SUMMARY else Screen.LIBRARY)
            }
            var summaryId by rememberSaveable { mutableStateOf(openCapture) }
            var supplementalTarget by rememberSaveable { mutableStateOf<String?>(null) }
            var shutterSettings by remember { mutableStateOf(false) }
            val photoImport by library.photoImport.collectAsState()
            val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments(), library::importPhotos)
            val additionalPhotoPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
                summaryId?.let { library.addPhotos(uris, it) }
            }
            LaunchedEffect(photoImport) {
                val ready = photoImport as? PhotoImportState.Ready ?: return@LaunchedEffect
                summaryId = ready.captureId
                screen = Screen.SUMMARY
                library.dismissPhotoImportResult()
                if (ready.appended) library.startBuild(ready.captureId, review = true)
            }


            // Light status-bar icons over the camera; theme-matching elsewhere.
            DisposableEffect(screen, darkTheme) {
                val style = if (screen == Screen.CAPTURE || screen == Screen.REVIEW) SystemBarStyle.dark(Color.TRANSPARENT)
                else SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { darkTheme }
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
                onDispose { }
            }

            MojiTheme(darkTheme = darkTheme) {
                when (screen) {
                    Screen.LIBRARY -> CaptureLibraryScreen(
                        viewModel = library,
                        onBack = { finish() },
                        onNewCapture = { screen = Screen.PREFLIGHT },
                        onOpen = { id -> summaryId = id; screen = Screen.SUMMARY },
                        onShutterSettings = { shutterSettings = true },
                    )
                    Screen.PREFLIGHT -> Preflight(
                        onReady = { screen = Screen.CAPTURE },
                        onImportPhotos = if (supplementalTarget == null) {
                            { photoPicker.launch(arrayOf("image/jpeg")) }
                        } else null,
                        onBack = {
                            if (supplementalTarget != null) {
                                supplementalTarget = null
                                screen = Screen.COVERAGE
                            } else if (returnToViewer) finish() else screen = Screen.LIBRARY
                        },
                    )
                    Screen.CAPTURE -> CaptureScreen(
                        store = library.store,
                        supplemental = supplementalTarget != null,
                        onFinished = { savedId ->
                            val target = supplementalTarget
                            supplementalTarget = null
                            if (target != null) {
                                summaryId = target
                                screen = Screen.COVERAGE
                                if (savedId != null) library.addCameraPhotos(savedId, target)
                            } else {
                                library.refresh()
                                when {
                                    savedId != null -> { summaryId = savedId; screen = Screen.SUMMARY }
                                    returnToViewer -> finish()
                                    else -> screen = Screen.LIBRARY
                                }
                            }
                        },
                    )
                    Screen.SUMMARY -> CaptureSummaryScreen(
                        viewModel = library,
                        captureId = summaryId,
                        onDone = { screen = Screen.LIBRARY },
                        onCheckBox = { id -> summaryId = id; screen = Screen.COVERAGE },
                        onNewCapture = { screen = Screen.PREFLIGHT },
                    )
                    Screen.COVERAGE -> {
                        val id = summaryId
                        if (id == null) { screen = Screen.LIBRARY } else {
                            ScanCoverageScreen(
                                captureDir = library.store.dirOf(id),
                                sceneDir = library.reviewScene(id),
                                onBack = { screen = Screen.SUMMARY },
                                onAddPhotos = { additionalPhotoPicker.launch(arrayOf("image/jpeg")) },
                                onTakePhotos = { supplementalTarget = id; screen = Screen.PREFLIGHT },
                                onCheckBox = { screen = Screen.REVIEW },
                                onBuild = { useMasks -> library.resumeBuild(id, useMasks); screen = Screen.SUMMARY },
                            )
                        }
                    }
                    Screen.REVIEW -> {
                        val id = summaryId
                        if (id == null) { screen = Screen.LIBRARY } else {
                            BoxReviewScreen(
                                captureDir = library.store.dirOf(id),
                                sceneDir = library.reviewScene(id),
                                onBuild = { screen = Screen.COVERAGE },
                                onBack = { screen = Screen.COVERAGE },
                            )
                        }
                    }
                }

                when (val result = photoImport) {
                    PhotoImportState.Saving -> AlertDialog(
                        onDismissRequest = {},
                        title = { Text(stringResource(R.string.scan_importing)) },
                        text = { CircularProgressIndicator() },
                        confirmButton = {
                            TextButton(onClick = library::cancelPhotoImport) { Text(stringResource(R.string.cancel)) }
                        },
                    )
                    is PhotoImportState.Failed -> AlertDialog(
                        onDismissRequest = library::dismissPhotoImportResult,
                        title = { Text(stringResource(R.string.scan_import_error_title)) },
                        text = {
                            Text(if (result.message == R.string.scan_import_too_few) {
                                stringResource(result.message, ReconRunner.MIN_PHOTOS)
                            } else stringResource(result.message))
                        },
                        confirmButton = {
                            TextButton(onClick = library::dismissPhotoImportResult) { Text(stringResource(R.string.close)) }
                        },
                    )
                    else -> Unit
                }

                if (shutterSettings) {
                    ShutterSettingsDialog(
                        current = prefs.getString(CameraXCapture.KEY_MODE, null) ?: CameraXCapture.Mode.SMART.name,
                        onChoose = { mode -> prefs.edit().putString(CameraXCapture.KEY_MODE, mode).apply(); shutterSettings = false },
                        onDismiss = { shutterSettings = false },
                    )
                }

                LaunchedEffect(screen) {
                    if (screen == Screen.LIBRARY) library.refresh()
                }
            }
        }
    }

    enum class Screen { LIBRARY, PREFLIGHT, CAPTURE, SUMMARY, COVERAGE, REVIEW }

    companion object {
        /** Boolean extra: start a new capture immediately instead of showing the library. */
        const val EXTRA_START_NEW = "app.mojistudio.capture.START_NEW"
    }
}

/** Checks that the phone can complete a scan before requesting access to the camera. */
@Composable
private fun Preflight(onReady: () -> Unit, onImportPhotos: (() -> Unit)?, onBack: () -> Unit) {
    val context = LocalContext.current
    var granted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    var denied by rememberSaveable { mutableStateOf(false) }
    var requested by rememberSaveable { mutableStateOf(false) }
    var check by remember { mutableStateOf(0) }
    val minimumBytes = ReconPlan.storageNeededBytes(50)
    val preflight by produceState<Int?>(null, check) {
        value = null
        value = withContext(Dispatchers.IO) {
            val engine = File(context.applicationInfo.nativeLibraryDir, ReconPlan.library("makescene"))
            when {
                !engine.isFile || !engine.canExecute() -> R.string.scan_unsupported
                !context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA) -> R.string.scan_no_camera
                else -> runCatching {
                    if (StatFs(context.filesDir.path).availableBytes < minimumBytes) R.string.scan_storage else 0
                }.getOrDefault(R.string.scan_storage_unavailable)
            }
        }
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        granted = ok
        denied = !ok
        requested = ok
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                granted = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
                check++
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    BackHandler(onBack = onBack)
    LaunchedEffect(granted, requested, preflight) {
        if (granted && requested && preflight == 0) onReady()
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState()).padding(32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(Modifier.widthIn(max = 420.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(stringResource(R.string.scan_guide_title), style = MaterialTheme.typography.headlineLarge)
                ScanTip(R.string.scan_guide_subject_title, R.string.scan_guide_object)
                ScanTip(R.string.scan_guide_angles_title, R.string.scan_guide_motion)
            }
            when (val result = preflight) {
                null -> CircularProgressIndicator()
                0 -> {
                    if (denied && !granted) {
                        Text(stringResource(R.string.capture_permission_body), textAlign = TextAlign.Center)
                        TextButton(onClick = {
                            requested = true
                            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
                        }) { Text(stringResource(R.string.capture_permission_settings)) }
                    }
                    Button(
                        onClick = { if (granted) onReady() else launcher.launch(Manifest.permission.CAMERA) },
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.widthIn(max = 420.dp).fillMaxWidth().heightIn(min = 52.dp),
                    ) { Text(stringResource(R.string.scan_open_camera)) }
                }
                else -> {
                    val message = if (result == R.string.scan_storage) {
                        stringResource(result, Formatter.formatShortFileSize(context, minimumBytes))
                    } else stringResource(result)
                    Text(message, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
                    if (result == R.string.scan_storage || result == R.string.scan_storage_unavailable) {
                        Button(onClick = { check++ }) { Text(stringResource(R.string.scan_check_again)) }
                    }
                }
            }
            if (onImportPhotos != null && preflight != null && preflight != R.string.scan_unsupported) {
                OutlinedButton(
                    onClick = onImportPhotos,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.widthIn(max = 420.dp).fillMaxWidth().heightIn(min = 50.dp),
                ) { Text(stringResource(R.string.scan_import_photos)) }
            }
            TextButton(onClick = onBack) { Text(stringResource(R.string.capture_back)) }
        }
    }
}

@Composable
private fun ScanTip(title: Int, body: Int) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.large) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(body), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** The shutter setting: Smart (default) or Manual. */
@Composable
private fun ShutterSettingsDialog(current: String, onChoose: (String) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.capture_shutter_setting)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                ShutterOption(
                    selected = current == CameraXCapture.Mode.SMART.name,
                    title = stringResource(R.string.capture_mode_smart),
                    body = stringResource(R.string.capture_shutter_smart_desc),
                ) { onChoose(CameraXCapture.Mode.SMART.name) }
                ShutterOption(
                    selected = current == CameraXCapture.Mode.MANUAL.name,
                    title = stringResource(R.string.capture_mode_manual),
                    body = stringResource(R.string.capture_shutter_manual_desc),
                ) { onChoose(CameraXCapture.Mode.MANUAL.name) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}

@Composable
private fun ShutterOption(selected: Boolean, title: String, body: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick), verticalAlignment = Alignment.Top) {
        RadioButton(selected = selected, onClick = onClick)
        Column(Modifier.padding(top = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

# Testing

## Unit tests

```bash
./gradlew testDebugUnitTest
```

| Test class | What it covers |
|---|---|
| `StlParserTest`, `ObjParserTest`, `PlyParserTest`, `ThreeMfParserTest`, `GltfParserTest` | Each parser's features and error handling, using small in-memory files |
| `ModelResourcesTest` | Relative-URI decoding used for glTF companion files |
| `MeasurementTest`, `RaycasterTest` | Measurement maths and ray picking |
| `FileLocationHelperTest` | Readable paths from content URIs |
| `TestModelsTest` | Every file in `test-models/` against `expected.json`: triangle count, bounds and surface area |
| `MeshoptReferenceTest` | Every meshopt buffer in the test models, decoded byte-for-byte against meshoptimizer's reference decoder |

`TestModelsTest` and `MeshoptReferenceTest` are **skipped** when `test-models/` has not been generated. A readable
report is written to `app/build/reports/test-models.txt`.

## The test-model suite

`test-models/` is generated (about 80 MB) and is not committed. Build it with:

```bash
pip install numpy pillow
npm install --prefix .tools @gltf-transform/cli@4.5.1      # Draco/meshopt/quantize tooling

# macOS / Linux
export GLTF_TRANSFORM=.tools/node_modules/.bin/gltf-transform
export MESHOPTIMIZER_DIR=.tools/node_modules/meshoptimizer
python tools/generate_test_models.py

# Windows (PowerShell)
$env:GLTF_TRANSFORM = ".tools\node_modules\.bin\gltf-transform.cmd"
$env:MESHOPTIMIZER_DIR = ".tools\node_modules\meshoptimizer"
python tools/generate_test_models.py
```

Without the two environment variables, the Draco, quantized and meshopt cases are skipped and everything else is
still generated.

Every expected value (triangle count, bounding box and surface area) is computed by the generator from the
source geometry, independently of the app's parsers. The cases are grouped into tiers:

- **core:** what the format support promises.
- **real-world:** structures real tools produce, such as slicer 3MF projects and CAD STL headers.
- **limitation:** unsupported or broken input that must fail with a clear message, never a crash.

## On a device or emulator

1. `./gradlew installDebug` (or install the release APK).
2. Copy test models to the device, for example `adb push test-models/gltf /sdcard/Download/StrataTests`.
   After regenerating the models, push them again: copies already on the device keep the old geometry.
3. Open them through the gear panel → **Open 3D model**, by "Open with" from a file manager, and by Share.

Before every release, check at least: one model per format, a large model (1M triangles), a `.gltf` + `.bin`
multi-select, a `.zip`, an invalid file, light and dark mode, rotation, and the measurement tool.

## Mesh check fixtures

`MeshAnalyzerTest` builds valid and deliberately broken meshes in code: closed, open, non-manifold, flipped,
inside-out, degenerate, hollow, multi-part and Möbius. It also analyzes every generated test model and checks the
expected diagnosis.

`stl/35_inside_out_torus_binary.stl` is a closed torus with every triangle reversed: the deliberate inside-out case.
Before 0.8.0 the generator also wound its torus-knot tubes inwards by mistake (found by the mesh check, confirmed by an
independent signed-volume calculation); that is fixed, and every knot now checks clean. Strips, fans and the meshopt
strip sequence are open surfaces by design.

## Benchmarking the mesh check on a phone

Debug builds log every analysis to logcat with the tag `StrataDiag`. Each line has the triangle count, the time, the
sampled Java-heap growth, the heap limit and the device model. To collect them:

1. Install a debug build on the phone: `./gradlew installDebug`.
2. Copy the large fixtures to the phone, for example to `Download/StrataTests/`:
   - `04_torus_knot_1M_binary.stl`
   - `20_torus_knot_500k.glb`
   - `16_torus_knot_300k.3mf`
   - `07_sphere_199k_v_vn.obj`
   - `09_torus_102k_binary_le.ply`
3. Open each model, then go to Model info → Mesh check → Analyze.
4. Collect the results:

   ```bash
   adb logcat -d -s StrataDiag
   ```

The first analysis after launch includes JIT warm-up. For steady numbers, analyze a second model before recording.

## Capture on a phone (CameraX)

Install the debug build (`app.objectscanner.debug`, alongside the release app), grant the camera
(`adb shell pm grant app.objectscanner.debug android.permission.CAMERA`), and keep the screen on (`adb shell svc power
stayon true`). The engine logs one line per photo with its size, rotation and time from shutter to saved file:

```bash
adb logcat -d | grep "CameraXCapture"
```

Captures live in the app's private folder; read them with `run-as`:

```bash
adb shell "run-as app.objectscanner.debug ls files/captures"
```

**Checks and results** (Galaxy A17 5G, 2026-11-11, build `ce6c399`):

| Check | Result |
|---|---|
| Open and close the capture screen 20 times (tap **Capture an object**, wait 3 s, Back) | 20/20 bound at 4080×3060, one process throughout, no crash. Only the camera driver's teardown messages are logged |
| Smart shutter, phone lying still after the tap | Exactly 1 photo, no duplicates |
| Manual shutter, 5 presses as fast as possible | 1 photo; presses while a photo is saving are dropped |
| Manual shutter, 5 presses 1.5 s apart | 5 photos |
| Time from shutter to saved file (12.5 MP JPEG) | 320–450 ms |
| Saved data | Format 2, EXIF orientation 6 = `rotationDegrees` 90, `focal_length` intrinsics (fx 3125), exposure and ISO from EXIF, no GPS. Gravity matches the phone's pose (upright, camera 14° below horizontal) |
| Summary screen | Two-ring dial; "Missing: some angles from above" for a low-only capture |

Still to test by hand: walking around an object with the smart shutter (spacing, "Hold steady", coverage), and
pausing the app mid-capture.


## Android 13 offline pilot

Use two physical ARM64 models with API 33. The debug package is `app.objectscanner.debug`. For each phone, note its model, RAM, free storage, and build version. Install the debug APK, turn on airplane mode, and leave network radios off. Use a matte shoe, a figurine and another textured tabletop object. An existing imported or cached model does not count as a fresh capture.

| Check | Expected |
|---|---|
| First scan | Pick an object, walk around it at two heights, view the textured model, then save a GLB and open it in Blender. |
| Import existing photos | Choose local JPEGs through **Scan an object → Use existing photos** in airplane mode. Exact duplicates count once. With at least 10 usable JPEGs, **Analyze photos** places the cameras. Choose **Review coverage**, then **Build isolated object** or **Build without object masks** to continue to the mesh and GLB. |
| Coverage review | Import a fixture with missing viewpoints. The preview shows registered and unused photos. An unaligned scene can be rotated using matched points and omits the direction rings. |
| Object masks | Check the overlay on a placed photo. Use **Keep** on the object and **Remove** on the background, then **Update mask**. With all placed views masked, choose **Build isolated object**; compare six views of the exported GLB with the same photos built without masks. Check that thin parts and boundaries survive. |
| Add viewpoints | From coverage review, pick additional JPEGs or take photos with the camera. Save one or more views. The same capture gets the photos and camera analysis starts again. A cancelled or duplicate-only addition retains the review. |
| Camera permission | Deny access, see how to grant it, then return and start scanning. |
| Storage | On a test phone already low on space, the start screen explains the problem. If space drops during capture, the build checks it again and retains the photos. |
| Unusable photos | A scan with too few or poorly placed photos offers a new scan and retains the original photos. |
| Small JPEG recovery | Import the 11 original Bundler Kermit JPEGs (640 × 480). If normal placement stays below ten, check the alternate 2× sampling in the camera log. Confirm the original JPEGs remain unchanged, review the accepted views, and verify the exported GLB. |
| Cancel | Cancel a rebuild while a processing stage is active. The previous model still opens and the photos are kept. |
| Interrupt | Start a rebuild and run `adb shell am force-stop app.objectscanner.debug`. Reopen the app. If the job was running it is reported as interrupted, and the photos and last published model remain available. |
| Background | Lock the screen during a build, reopen it, and record whether the service completed or the phone interrupted it. |
| Export | Cancel a GLB export, export again, and verify only the completed file opens. |

Run `python3 tools/verify_scan_glb.py /path/to/scan.glb` for a basic check of the geometry and embedded texture before opening the file in Blender.

### Compare reconstruction with manual foreground masks

Use a debug APK on an ARM64 phone. Import the photos, identify the capture ID, and
pause after camera placement with **Review coverage before building**. Leave the
box unchanged for both runs. Check that `status.json` reports `review`.

```bash
pkg=app.objectscanner.debug
activity=$pkg/app.strata3d.capture.recon.ReconDebugActivity
capture=20261130-123400 # Replace with the capture ID.
work="files/recon/$capture"
adb exec-out run-as "$pkg" tar -C "$work" -cf - scene status.json > review-scene.tar
```

Extract the archive in a scratch directory. In each placed view's
`scene/views/<view>/undistorted.png`, trace the object at the image's original
dimensions. Save the result as `<view>.mask.png`, with an opaque black background
and opaque white foreground. Include a mask for every view with an undistorted
image. For example, `view_0000.mve/undistorted.png` maps to
`view_0000.mve.mask.png`. Put just the mask files in a local `masks` directory.

Resume normally and save the first GLB. Wait for the build to finish before
restoring the review snapshot. Use a new archive destination for each experiment.
The masked run resumes in a fresh working directory with the original camera
poses and box, so it computes new depth maps.

```bash
adb shell am start -n "$activity" --es id "$capture" --ez resume true
# Wait for the baseline and export its GLB before running the next commands.
adb shell run-as "$pkg" mv "$work" "files/recon/${capture}.baseline"
adb shell run-as "$pkg" mkdir -p "$work" "files/recon-masks/$capture"
adb shell -T "run-as $pkg tar -C $work -xf -" < review-scene.tar
tar -C masks -cf - . | adb shell -T "run-as $pkg tar -C files/recon-masks/$capture -xf -"
adb shell am start -n "$activity" --es id "$capture" --ez resume true --ez testMasks true
```

Save the second GLB and check both files with `tools/verify_scan_glb.py`.
Compare the visible background and missing object surfaces in the same views.
The mesh and texturing steps are the same for both builds.

Record capture, build and GLB export times separately, the proportion of photos the engine placed, and peak memory observed during processing and export. In the usability pilot, count first-attempt success when a first-time user saves a file that opens with recognizable geometry and texture on the main visible surfaces. The initial threshold is six of eight participants, with no verbal guidance. Device compatibility and the pilot must be verified on the target hardware before release.

## Workstation fallback when a phone is unavailable

The host JVM tests cover capture metadata, shutter decisions, model replacement, and GLB conversion. They cannot exercise CameraX against a real rear camera. A suitable API 33 emulator can handle screen navigation, permission prompts, and opening a known GLB. The APK packages the reconstruction executables for ARM64, so success in an x86 emulator does not establish that Android can launch those executables. This Linux workstation has no exposed KVM device.

For an independent engine smoke test, build MVE revision `bf2279f161ba962072ecac85224c15e82bc5f52e` on Linux. Run its `makescene -m 3200000 -i <photos> <scene>` then `sfmrecon --max-pixels=1600000 <scene>` on a fixed set. The local run with the [Bundler Kermit photos](https://github.com/snavely/bundler_sfm/tree/master/examples/kermit) imported 11 photos, produced 9 valid camera poses and wrote 273 sparse features. The data does not reach this app's default minimum of 10 placed photos. This test exercises the same MVE source on a different platform and stops before Android integration, dense geometry and texturing.

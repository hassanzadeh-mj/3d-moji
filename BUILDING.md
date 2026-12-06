# Building Object Scanner

## Requirements

- JDK 17 or newer.
- Android SDK platform `android-37.2` and build-tools 36 or newer from Android Studio's SDK Manager.
- To compile the engine from source: NDK `29.0.14206865`, CMake `3.22.1`, git, curl and a POSIX shell (Git Bash on Windows).
- Optional, for the full test-model suite: Python 3 with `numpy` and `pillow`, and Node.js (see
  [docs/TESTING.md](docs/TESTING.md)).

Create `local.properties` with `sdk.dir=/path/to/Android/sdk` (Android Studio does this for you).

## Local pilot on Android 13

Use a physical ARM64 phone with Android 13. The command `adb shell getprop ro.build.version.sdk` should return `33`.

For a quicker local build, download the [upstream v0.9.0 APK](https://github.com/damzenquis/Strata-3D/releases/tag/v0.9.0) and import its unchanged engine using Python 3.11 or newer:

```bash
python3 tools/recon/import_reference_tools.py /path/to/Strata-3D-v0.9.0.apk
./gradlew testDebugUnitTest assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

The import verifies the APK hash and all nine ARM64 binaries. To build the engine from source, use the steps below. On the phone, enable airplane mode before opening Object Scanner. Capture a matte tabletop object from two heights. Build the model, open it on the phone, and export a textured GLB. Also try cancelling a build and opening the previous model after an interrupted replacement.

## 1. The reconstruction tools

"Build model" runs native arm64 programs on the phone (MVE, OpenMVS, mvs-texturing and Strata:3D's own tools). They
are built from pinned sources and are not committed:

```bash
tools/recon/build.sh
tools/recon/openmvs/build_openmvs.sh
```

The first build takes about an hour and a half; later builds reuse what was fetched. Details, versions and patches:
[tools/recon/README.md](tools/recon/README.md).

## 2. The app

```bash
./gradlew testDebugUnitTest    # unit tests
./gradlew assembleDebug        # debug APK in app/build/outputs/apk/debug/
./gradlew assembleRelease      # release APK, signed if keystore.properties exists (docs/RELEASING.md)
```

Without the reconstruction tools the build stops with a message. To build without them (everything works except
Build model, which then reports that the phone can't build models), add `-Pstrata.withoutReconTools=true`.

An APK you build yourself is signed with a different key from the official releases, so it cannot update an installed
release (or the other way round) without uninstalling first.

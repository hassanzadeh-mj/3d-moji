# Building Moji Studio

## Requirements

- JDK 17 or newer.
- Android SDK platform `android-37.2` and build-tools 36 or newer from Android Studio's SDK Manager.
- To compile the engine from source: NDK `29.0.14206865`, CMake `3.22.1`, git, curl and a POSIX shell (Git Bash on Windows).
- Optional, for the full test-model suite: Python 3 with `numpy` and `pillow`, and Node.js (see
  [docs/TESTING.md](docs/TESTING.md)).

Create `local.properties` with `sdk.dir=/path/to/Android/sdk` (Android Studio does this for you).

## 1. The reconstruction tools

"Build model" runs native arm64 programs on the phone (MVE, OpenMVS, mvs-texturing and the project's native tools). They
are built from the included native sources and pinned third-party libraries:

```bash
tools/recon/build.sh
tools/recon/openmvs/build_openmvs.sh
```

The first build downloads and compiles the dependencies. Later builds reuse those files. Details, versions and patches:
[tools/recon/README.md](tools/recon/README.md).

## 2. The app

```bash
./gradlew testDebugUnitTest    # unit tests
./gradlew assembleDebug        # debug APK in app/build/outputs/apk/debug/
./gradlew assembleRelease      # release APK, signed if keystore.properties exists (docs/RELEASING.md)
```

For UI development on a device without the ARM64 engine, use `./gradlew assembleDebug -Pmoji.withoutReconTools=true`. A full scanner build packages the tools built in step 1.

An APK you build yourself is signed with a different key from the official releases, so it cannot update an installed
release (or the other way round) without uninstalling first.


## Verify the scanner on a phone

Install the debug APK on an ARM64 Android phone. Turn on airplane mode, photograph a matte object from two heights, build the model and export a textured GLB. The [device checklist](docs/TESTING.md) also covers interrupted builds and mask review.

# Releasing

## Versioning

Moji Studio follows [Semantic Versioning](https://semver.org/): `MAJOR.MINOR.PATCH`. `versionCode` increases by
one for every release that reaches users.

## Checklist

1. All work for the release is merged to `main`, and `./gradlew testDebugUnitTest` passes with the generated test
   models present (see [TESTING.md](TESTING.md)).
2. Bump `versionCode` and `versionName` in `app/build.gradle.kts`.
3. In `CHANGELOG.md`, move the `[Unreleased]` entries into a new dated section and update the compare links.
4. Write the store summary in `fastlane/metadata/android/en-US/changelogs/<versionCode>.txt` (500 characters or fewer).
5. Build and verify:
   ```bash
   ./gradlew clean testDebugUnitTest assembleRelease
   apksigner verify --print-certs app/build/outputs/apk/release/app-release.apk
   ```
   For an update, compare the certificate SHA-256 with the public APK you are updating.
6. Smoke-test the release APK on a device (see the checklist in [TESTING.md](TESTING.md)).
7. Commit: `Moji Studio vX.Y.Z`. Tag: `git tag -a vX.Y.Z -m "Moji Studio vX.Y.Z"`. Push the branch and the tag.
8. Publish the release on GitHub with the APK attached, named `Moji-Studio-vX.Y.Z.apk`, and its SHA-256 in the notes:
   ```bash
   cp app/build/outputs/apk/release/app-release.apk Moji-Studio-vX.Y.Z.apk
   sha256sum Moji-Studio-vX.Y.Z.apk
   gh release create vX.Y.Z Moji-Studio-vX.Y.Z.apk --title "Moji Studio vX.Y.Z" --notes-file release-notes.md
   ```

Releases are built on a computer that has the reconstruction tools (see [BUILDING.md](../BUILDING.md)); the CI
workflow only tests and builds without them, so it never publishes anything.

## Signing key

Release builds read `keystore.properties` from the project root:

```properties
storeFile=keystore/release.jks
storePassword=...
keyAlias=release
keyPassword=...
```

Neither file is ever committed (both are listed in `.gitignore`). Without them, local release builds fall back to
the debug key, so the project still builds for contributors.

> **Keep two offline backups of `keystore/release.jks` and `keystore.properties`.** If the key is lost,
> installed copies of Moji Studio can never be updated: Android refuses an update signed with a different key.

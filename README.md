# URI Bridge

A small, offline Android utility for importing a `content://` URI or a shared
file, then selecting that copy from another app's file picker.

**Version 1.0.0 · Android 8.0+ · No runtime dependencies or requested permissions.**

## Use

- Paste a content URI and tap **Import**, or share one file to **URI Bridge**.
- In another app's Files picker, choose **URI Bridge imports** to browse saved
  copies. **Paste a URI** opens the import screen in `ACTION_GET_CONTENT` mode.
- Tap an imported file to open it. Its options menu offers **Open**, **Share**,
  and **Delete**. The top menu includes **Import a file**, **Delete all imports**,
  and **About**.

A pasted URI does not grant access. For a private URI, such as one from WhatsApp,
share the actual file from its source app to URI Bridge to provide a read grant.

Imports are private copies and occupy device storage until deleted or the app
is uninstalled. Originals are unchanged. The app shows the copies' total size.
There is no arbitrary file-size cap; imports check available space and keep a
small storage reserve. Copying uses a 64 KiB buffer. Keep the app open until the
import finishes; rotation is supported, but there is no background service.

Android's photo-only picker and custom app pickers may not show these sources.
`ACTION_OPEN_DOCUMENT` exposes saved copies; import through the launcher or a
share before browsing. Both sources intentionally appear in `GET_CONTENT` mode:
**Paste a URI** offers a form, while **URI Bridge imports** offers normal browsing.

## Build

Use JDK 17 and Android SDK Platform 35 / Build Tools 35.0.0. Open this directory
in Android Studio, set `ANDROID_HOME`, or add an SDK path in `local.properties`.

```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug :app:lintRelease
python3 -m unittest discover -s scripts -p 'test_*.py' -v
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Windows: use `gradlew.bat`. The first build downloads the pinned tooling and
Robolectric Android runtimes. The installed application needs no Internet.

`version.properties` is the single source of the app's version name and Android
version code. Release builds are not debuggable. Without signing environment
variables, `assembleRelease` produces an unsigned APK for inspection. Public
APKs must be signed with your permanent release key.

## Publish on GitHub

This directory is ready to become the **root of your future repository**.
No repository URL or account name is hard-coded.

1. Create an empty GitHub repository and push these files, including `.github`.
2. Follow [release setup](docs/RELEASING.md) to create your signing key and add
   the four repository secrets.
3. Push an annotated tag matching the version, such as **`v1.0.0`**.

The release workflow checks the version, tests and lints the app, signs the APK,
verifies its signature, and publishes a GitHub Release with the APK and
`SHA256SUMS`. Branch pushes and pull requests run a separate build/test workflow
without signing secrets. Action dependencies are pinned to commit hashes.

See [release setup](docs/RELEASING.md), [changes](CHANGELOG.md),
[privacy](PRIVACY.md), and [device checks](docs/TESTING.md).

## Implementation

Java and Android framework APIs: a native activity, a retained operation model,
private file storage, and a read-only `DocumentsProvider`. All provider document
IDs are opaque UUIDs. The app returns its own URI with scoped read permission,
not the original provider URI. It never attempts to bypass the source's access
controls or turn a temporary incoming grant into a persistent one.

One file per import or selection. Virtual documents, thumbnails, multiple-file
shares, and cloud storage are outside the scope of 1.0.

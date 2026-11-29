# File Bridge

A small, offline Android utility for staging a file from one app and picking
it from another app.

**Version 1.0.0 · Android 8.0+ · No runtime dependencies, network access, or broad storage permissions.**

## Install

<!-- Obtainium badge from https://github.com/ImranR98/Obtainium/tree/b1c8ac6f2ab08497189721a788a5763e28ff64cd/assets/graphics -->
<a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium%3A%2F%2Fapp%2F%257B%2522id%2522%253A%2522cl.tri.filebridge%2522%252C%2522url%2522%253A%2522https%253A%252F%252Fgithub.com%252Fpricci1%252Fandroid-file-bridge%2522%252C%2522author%2522%253A%2522pricci1%2522%252C%2522name%2522%253A%2522File%2520Bridge%2522%257D"><img src="docs/obtainium-badge.png" width="160" alt="Install with Obtainium"></a>

Obtainium installs and updates File Bridge from its signed GitHub releases.
You can also download the APK manually from [GitHub Releases](https://github.com/pricci1/android-file-bridge/releases).

## Use

- In the source app, use **Share** or **Open with** and select **File Bridge**.
  Both actions stage a copy; File Bridge doesn't preview the original file.
  You can also use **Import a file** from File Bridge itself.
- In the destination app, open Android's system file picker, choose
  **File Bridge** from its sources, and select the staged copy.
- Tap a staged file in File Bridge to open it in another app. Its options menu
  offers **Open**, **Share**, **Pin**, and **Delete**. Use the top menu to delete all copies.
- Set **⋮ → Auto-delete** to 1 hour, 1 day, 7 days, or 30 days after staging.
  It's off by default. Pinned copies are exempt from auto-delete, but can still
  be deleted manually. Unpinning or shortening the limit can delete older copies
  immediately. Android may defer background cleanup; reopening the app or the
  File Bridge picker source also checks for expired copies.

Imports are private copies and occupy device storage until deleted or the app
is uninstalled. Originals are unchanged. The app shows the copies' total size.
There is no arbitrary file-size cap; imports check available space and keep a
small storage reserve. Copying uses a 64 KiB buffer. Keep the app open until the
import finishes; rotation is supported, but there is no background service.

File Bridge accepts any file type that the source app exposes as a readable
Android content URI, including PDFs, images, and ZIP archives. The source app
controls whether it offers **Open with**. Android's photo-only picker and custom
app pickers may not show the File Bridge source.

## Build

Use JDK 17 and Android SDK Platform 35 / Build Tools 35.0.0. Open this directory
in Android Studio, set `ANDROID_HOME`, or add an SDK path in `local.properties`.
Amp orbs install the toolchain with `.agents/setup`.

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

1. Follow [release setup](docs/RELEASING.md) to create your signing key and add
   the four repository secrets.
2. Push an annotated tag matching the version, such as **`v1.0.0`**.

The release workflow checks the version, tests and lints the app, signs the APK,
verifies its signature, and publishes a GitHub Release with the APK and
`SHA256SUMS`. Branch pushes and pull requests run a separate build/test workflow
without signing secrets. Action dependencies are pinned to commit hashes.

See [release setup](docs/RELEASING.md), [changes](CHANGELOG.md),
[privacy](PRIVACY.md), and [device checks](docs/TESTING.md).

## Implementation

Application ID: `cl.tri.filebridge`. Java and Android framework APIs: a native activity, a retained operation model,
private file storage, and a read-only `DocumentsProvider`. All provider document
IDs are opaque UUIDs. The app returns its own URI with scoped read permission,
not the original provider URI. It never attempts to bypass the source's access
controls or turn a temporary incoming grant into a persistent one.

One file per import or selection. Virtual documents, thumbnails, multiple-file
shares, and cloud storage are outside the scope of 1.0.

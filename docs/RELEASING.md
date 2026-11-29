# Release setup

The source is prepared for GitHub Releases. You own the repository and the
permanent signing key. Before tagging, push the release commit to the repository.

## Signing key and repository secrets

Create a release key outside the repository. For example, from its root:

```sh
keytool -genkeypair -keystore ../uri-bridge-release.jks -alias uri-bridge -keyalg RSA -keysize 3072 -validity 10000
```

Let `keytool` prompt for passwords and certificate information. Keep an offline
backup of the key and passwords: future updates need the same signing identity.
No permanent release key has been generated or embedded in this bundle.

Before pushing the first tag, add these four repository secrets in
[GitHub Actions settings](https://github.com/pricci1/android-file-bridge/settings/secrets/actions):

| Secret | Value |
| --- | --- |
| `ANDROID_KEYSTORE_BASE64` | Base64-encoded contents of the release keystore. |
| `ANDROID_KEYSTORE_PASSWORD` | Keystore password. |
| `ANDROID_KEY_ALIAS` | Key alias, such as `uri-bridge`. |
| `ANDROID_KEY_PASSWORD` | Password for that key; commonly the same as the keystore password. |

With GitHub CLI authenticated to your repository, upload the encoded key
without printing it to the terminal:

```sh
python3 -c 'import base64,pathlib,sys; sys.stdout.write(base64.b64encode(pathlib.Path("../uri-bridge-release.jks").read_bytes()).decode("ascii"))' | gh secret set ANDROID_KEYSTORE_BASE64 --repo OWNER/REPOSITORY
gh secret set ANDROID_KEYSTORE_PASSWORD --repo OWNER/REPOSITORY
gh secret set ANDROID_KEY_ALIAS --repo OWNER/REPOSITORY
gh secret set ANDROID_KEY_PASSWORD --repo OWNER/REPOSITORY
```

The last three commands prompt for values. Do not commit keys or passwords.
The workflow restores the key with private file permissions into the runner's
temporary directory and removes it even if a build step fails.

## Version and tag

The initial `version.properties` contains:

```properties
versionName=1.0.0
versionCode=2
```

For each future release, bump both fields and commit the change. Codes must increase for every public
update; version names use stable `MAJOR.MINOR.PATCH` syntax.

Run the checks and complete the device checks, then publish the tag:

```sh
./gradlew :app:testDebugUnitTest :app:lintDebug :app:lintRelease :app:assembleDebug
python3 scripts/release.py check --tag v1.0.0
git tag -a v1.0.0 -m "File Bridge 1.0.0"
git push origin v1.0.0
```

The tag must match `v` plus `versionName` exactly. `v1.0`, prerelease suffixes,
and mismatched tags fail validation. The release job runs independently of
branch CI and repeats tests and lint before creating signed assets.

On success, the GitHub Release contains `file-bridge-1.0.0.apk` and `SHA256SUMS`.
The README's Obtainium button tracks this repository and picks up the APK from
published releases. Keep one installable APK per release and use the same
package ID and signing key for updates.
GitHub also provides the tag's standard source archives. No personal access
token is required: only the final publication job has `contents: write`.

If signing secrets are missing or incomplete, the workflow fails rather than
publishing an unsigned or debug APK. If a failed upload left a draft release,
remove that incomplete draft before rerunning the release job. Published
release tags should not be moved; make a new version for corrections.

## Local signed release

Set all four environment variables, then build:

- `ANDROID_RELEASE_STORE_FILE`: absolute path to your keystore.
- `ANDROID_KEYSTORE_PASSWORD`
- `ANDROID_KEY_ALIAS`
- `ANDROID_KEY_PASSWORD`

```sh
./gradlew :app:assembleRelease :app:lintRelease
"$ANDROID_HOME/build-tools/35.0.0/apksigner" verify --verbose --print-certs app/build/outputs/apk/release/app-release.apk
```

Gradle rejects a partially configured signing environment. Never distribute
`app-release-unsigned.apk`, or label a debug-signed test build as a public release.
If you already installed a debug build of File Bridge, Android won't update it
with the differently signed release APK. Save any staged copies you need before
uninstalling the debug build and installing the release.

## Moving from the PoC

File Bridge (`cl.tri.filebridge`) installs separately from URI Bridge
(`dev.uribridge`). It doesn't migrate the prototype's staged copies. If you
have copies to keep, use Share to move them before uninstalling the prototype.

This workflow publishes APKs to GitHub. It does not publish to Google Play or
configure Play App Signing.

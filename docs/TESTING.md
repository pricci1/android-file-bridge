# Verification

## Automated

```sh
./gradlew :app:testDebugUnitTest :app:lintDebug :app:lintRelease :app:assembleDebug :app:assembleRelease
python3 -m unittest discover -s scripts -p 'test_*.py' -v
```

Behavior tests use Robolectric on API 26 (Android 8.0) and API 35 (Android 15).
They exercise URI/MIME validation, provider metadata and read access, write and
traversal rejection, copy lifetime, cancellation, files over the former size
cap, low space, cleanup, individual deletion, Share and Open with intent handling,
and outgoing read grants. Native graphics tests check light/dark and large-text layouts.

Release helper tests cover strict tag/version checks, private key-file
permissions, invalid inputs, and checksummed assets. GitHub workflows should
also pass `actionlint` when modifying CI configuration.

Robolectric does not enforce Android's complete cross-app URI permission model.
These checks complement device testing, not replace it.

## Before a public tag

On an Android device, exercise both light and dark modes:

1. Use **Import a file** from File Bridge, then open the staged copy in a viewer.
   Check that File Bridge doesn't appear in its own viewer chooser.
2. Share one file from WhatsApp or another provider to **File Bridge**. Also try
   **Open with → File Bridge** on a PDF, photo, and ZIP. Each should stage a copy.
3. In a different app's system file picker, select **File Bridge**, pick a copy,
   and verify its name and contents in that app.
4. Use a caller restricted to `image/*`: text files must not be selectable.
5. Share plain text: expect a no-file message and no new copy.
6. Rotate during a copy larger than 100 MiB and verify the completed copy. Cancel a second large import; it must not
   appear as a selectable partial file.
7. Open, share, and delete individual copies. Check the displayed size/count.
8. Delete all copies and verify old links become unreadable; originals remain.
9. Test screen rotation, system Back, a large system font size, and a narrow
   split-screen window. Import and file controls should remain reachable by scrolling.
10. Install the release-signed APK, verify that it is not debuggable, and repeat
    the share/picker checks. Use the same signing key for future updates.

Repeat the device checks before public distribution.

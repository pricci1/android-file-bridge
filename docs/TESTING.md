# Verification

## Automated

```sh
./gradlew :app:testDebugUnitTest :app:lintDebug :app:lintRelease :app:assembleDebug :app:assembleRelease
python3 -m unittest discover -s scripts -p 'test_*.py' -v
```

Behavior tests use Robolectric on API 26 (Android 8.0) and API 35 (Android 15).
They exercise URI/MIME validation, provider metadata and read access, write and
traversal rejection, copy lifetime, cancellation, files over the former size
cap, low space, cleanup, individual deletion, retained operation delivery, and
picker result flags. Native graphics tests check compact light/dark layouts.

Release helper tests cover strict tag/version checks, private key-file
permissions, invalid inputs, and checksummed assets. GitHub workflows should
also pass `actionlint` when modifying CI configuration.

Robolectric does not enforce Android's complete cross-app URI permission model.
These checks complement device testing, not replace it.

## Before a public tag

On an Android device, exercise both light and dark modes:

1. Import a readable pasted URI, then open the copied file.
2. Share one file from WhatsApp or another provider to URI Bridge. Rotate during
   a large copy, finish it, and verify the imported file.
3. Select a copy from another app using **URI Bridge imports**. Try the separate
   **Paste a URI** source with a caller using GET_CONTENT.
4. Use a caller restricted to `image/*`: text files must not be selectable.
5. Paste a private URI without a grant: expect access denied and no new copy.
6. Copy a file larger than 100 MiB. Cancel a second large import; it must not
   appear as a selectable partial file.
7. Open, share, and delete individual copies. Check the displayed size/count.
8. Delete all copies and verify old links become unreadable; originals remain.
9. Test screen rotation, system Back, a large system font size, and a narrow
   split-screen window. Form controls should remain reachable by scrolling.
10. Install the release-signed APK, verify that it is not debuggable, and repeat
    the share/picker checks. Use the same signing key for future updates.

The original PoC was tested successfully by the user. Any 1.0 build should get
these updated device checks before public distribution.

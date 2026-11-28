# Privacy

File Bridge operates entirely on your device. The application has no Internet
permission, analytics, advertising, account system, or third-party runtime SDKs.

The app reads files you explicitly share, open with File Bridge, or choose from
its import button. Reading is subject to Android and the source provider's
permissions. The app does not read the clipboard.

An import creates a full private copy of the file. File Bridge stores its
display name, MIME type, staging time information, and pin status locally.
The original URI is not stored in file metadata.
Storage usage shown in the app is the total content size; Android may also
count small metadata and filesystem overhead. Each repeated import creates
another copy.

Copies remain until you delete them, clear app storage, uninstall the app, or
they expire under the optional auto-delete setting. Pinned copies do not expire.
Android's boot-completed permission lets the cleanup schedule survive a restart.
Deletion invalidates links to those copies and does not delete original files.
The app disables Android backup and device-transfer inclusion for its data.

Selecting a copy in the system picker, opening it, or sharing it gives the
recipient scoped read access through Android's URI permission mechanism. The
recipient may retain its own copy according to that application's behavior.
The system picker can offer normal persistent SAF access to a selected copy;
that copy must still exist for future reads.

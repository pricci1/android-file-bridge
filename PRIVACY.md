# Privacy

URI Bridge operates entirely on your device. The application has no Internet
permission, analytics, advertising, account system, or third-party runtime SDKs.

The app reads a URI you submit or a file you explicitly share or choose. Reading
is subject to Android and the source provider's permissions. The clipboard is
read only when you tap **Paste**; it is not monitored in the background.

An import creates a full private copy of the file. Metadata contains only its
display name and MIME type. The original URI is not stored in file metadata.
Storage usage shown in the app is the total content size; Android may also
count small metadata and filesystem overhead. Each repeated import creates
another copy.

Copies remain until you delete them, clear app storage, or uninstall the app.
Deletion invalidates links to those copies and does not delete original files.
The app disables Android backup and device-transfer inclusion for its data.

Selecting a copy in the system picker, opening it, or sharing it gives the
recipient scoped read access through Android's URI permission mechanism. The
recipient may retain its own copy according to that application's behavior.
The system picker can offer normal persistent SAF access to a selected copy;
that copy must still exist for future reads.

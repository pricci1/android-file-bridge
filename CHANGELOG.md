# Changelog

## Unreleased — File Bridge

- Rename the app and system file-picker source to File Bridge (`cl.tri.filebridge`).
- Stage one file through Android Share, Open with, or the in-app file picker.
- Remove the manual URI form and separate Paste a URI picker entry.
- Add optional auto-delete for staged copies and a pin to exempt individual files.

## 1.0.0

- Minimal native interface with Paste, Import, and a scrolling file list.
- Per-file Open, Share, and Delete actions; total stored size and file count.
- Paste/import entry for GET_CONTENT and a read-only source for SAF browsing.
- Scoped incoming shares and outgoing read grants; MIME-restricted selection.
- Imports survive rotation and can be cancelled.
- Removed the PoC's 100 MiB cap; check available storage before and during copying.
- Clean up abandoned partial copies and allow deleting broken imports.
- Keep imported copies and metadata private and exclude them from backups.
- Version metadata, release signing configuration, CI, and tag-triggered GitHub Releases.

## 0.1

- Initial Android proof of concept.

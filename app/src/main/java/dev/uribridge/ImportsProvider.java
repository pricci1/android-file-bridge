package dev.uribridge;

import android.database.Cursor;
import android.database.MatrixCursor;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.provider.DocumentsContract.Root;
import android.provider.DocumentsProvider;

import java.io.FileNotFoundException;

/** Read-only SAF source. MANAGE_DOCUMENTS and scoped URI grants guard every read. */
public final class ImportsProvider extends DocumentsProvider {
    private static final String[] ROOT_COLUMNS = {
            Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_TITLE,
            Root.COLUMN_SUMMARY, Root.COLUMN_MIME_TYPES, Root.COLUMN_FLAGS, Root.COLUMN_ICON
    };
    private static final String[] DOCUMENT_COLUMNS = {
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS
    };
    private FileStore store;

    @Override public boolean onCreate() {
        store = new FileStore(getContext());
        return true;
    }

    @Override public Cursor queryRoots(String[] projection) {
        MatrixCursor cursor = new MatrixCursor(projection == null ? ROOT_COLUMNS : projection);
        MatrixCursor.RowBuilder row = cursor.newRow();
        row.add(Root.COLUMN_ROOT_ID, FileStore.ROOT);
        row.add(Root.COLUMN_DOCUMENT_ID, FileStore.ROOT);
        row.add(Root.COLUMN_TITLE, getContext().getString(R.string.imports_source));
        row.add(Root.COLUMN_SUMMARY, getContext().getString(R.string.imports_summary));
        row.add(Root.COLUMN_MIME_TYPES, "*/*");
        row.add(Root.COLUMN_FLAGS, Root.FLAG_LOCAL_ONLY | Root.FLAG_SUPPORTS_IS_CHILD);
        row.add(Root.COLUMN_ICON, R.drawable.ic_bridge);
        return cursor;
    }

    @Override public Cursor queryDocument(String documentId, String[] projection)
            throws FileNotFoundException {
        MatrixCursor cursor = documents(projection);
        addDocument(cursor, documentId);
        return cursor;
    }

    @Override public Cursor queryChildDocuments(String parentId, String[] projection, String sortOrder)
            throws FileNotFoundException {
        if (!FileStore.ROOT.equals(parentId)) throw new FileNotFoundException("Not a directory");
        MatrixCursor cursor = documents(projection);
        for (FileStore.Entry entry : store.list()) addEntry(cursor, entry);
        cursor.setNotificationUri(getContext().getContentResolver(),
                DocumentsContract.buildChildDocumentsUri(store.authority(), FileStore.ROOT));
        return cursor;
    }

    @Override public boolean isChildDocument(String parentId, String documentId) {
        if (!FileStore.ROOT.equals(parentId)) return false;
        try { store.get(documentId); return true; }
        catch (FileNotFoundException ignored) { return false; }
    }

    @Override public String getDocumentType(String documentId) throws FileNotFoundException {
        return FileStore.ROOT.equals(documentId) ? Document.MIME_TYPE_DIR : store.get(documentId).mime;
    }

    @Override public ParcelFileDescriptor openDocument(String documentId, String mode,
                                                       CancellationSignal signal)
            throws FileNotFoundException {
        if (!"r".equals(mode)) throw new FileNotFoundException("Imports are read-only");
        if (signal != null) signal.throwIfCanceled();
        return ParcelFileDescriptor.open(store.get(documentId).file, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    private MatrixCursor documents(String[] projection) {
        return new MatrixCursor(projection == null ? DOCUMENT_COLUMNS : projection);
    }

    private void addDocument(MatrixCursor cursor, String id) throws FileNotFoundException {
        if (FileStore.ROOT.equals(id)) {
            MatrixCursor.RowBuilder row = cursor.newRow();
            row.add(Document.COLUMN_DOCUMENT_ID, id);
            row.add(Document.COLUMN_DISPLAY_NAME, getContext().getString(R.string.imported));
            row.add(Document.COLUMN_MIME_TYPE, Document.MIME_TYPE_DIR);
            row.add(Document.COLUMN_FLAGS, 0);
        } else addEntry(cursor, store.get(id));
    }

    private void addEntry(MatrixCursor cursor, FileStore.Entry entry) {
        MatrixCursor.RowBuilder row = cursor.newRow();
        row.add(Document.COLUMN_DOCUMENT_ID, entry.id);
        row.add(Document.COLUMN_DISPLAY_NAME, entry.name);
        row.add(Document.COLUMN_MIME_TYPE, entry.mime);
        row.add(Document.COLUMN_SIZE, entry.size);
        row.add(Document.COLUMN_LAST_MODIFIED, entry.modified);
        row.add(Document.COLUMN_FLAGS, 0);
    }
}

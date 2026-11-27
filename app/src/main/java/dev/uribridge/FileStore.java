package dev.uribridge;

import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.net.Uri;
import android.os.CancellationSignal;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.webkit.MimeTypeMap;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/** Private copies, published atomically. No source URI is retained. */
final class FileStore {
    static final String ROOT = "imports";
    static final long SPACE_RESERVE = 1024L * 1024;
    private static final Object LOCK = new Object();
    private static final Set<String> ACTIVE = new HashSet<>();
    private static final Pattern ID = Pattern.compile("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}");
    private final Context context;
    private final File directory;
    private final SpaceProbe space;

    interface SpaceProbe { long available(File directory); }
    static final class NoSpaceException extends IOException {}

    static final class Entry {
        final String id;
        final String name;
        final String mime;
        final File file;
        final long size;
        final long modified;

        Entry(String id, String name, String mime, File file) {
            this.id = id;
            this.name = name;
            this.mime = mime;
            this.file = file;
            this.size = file.length();
            this.modified = file.lastModified();
        }
    }

    FileStore(Context context) { this(context, File::getUsableSpace); }

    FileStore(Context context, SpaceProbe space) {
        this.context = context.getApplicationContext();
        this.directory = new File(this.context.getFilesDir(), ROOT);
        this.space = space;
    }

    static Uri parse(String text) {
        if (text == null) throw new IllegalArgumentException("A content URI is required");
        Uri uri = Uri.parse(text.trim());
        if (!ContentResolver.SCHEME_CONTENT.equals(uri.getScheme()) || !uri.isHierarchical()
                || uri.getAuthority() == null || uri.getAuthority().trim().isEmpty()) {
            throw new IllegalArgumentException("A content URI is required");
        }
        return uri;
    }

    String authority() { return context.getPackageName() + ".documents"; }
    Uri uri(Entry entry) { return documentUri(entry.id); }
    private Uri documentUri(String id) { return DocumentsContract.buildDocumentUri(authority(), id); }

    Entry importUri(Uri uri, CancellationSignal signal) throws IOException {
        parse(uri.toString());
        signal.throwIfCanceled();
        ContentResolver resolver = context.getContentResolver();
        String name = "imported-file";
        long expectedSize = -1;
        try (Cursor cursor = resolver.query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE},
                null, null, null, signal)) {
            if (cursor != null && cursor.moveToFirst()) {
                int nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (nameIndex >= 0 && !cursor.isNull(nameIndex)) name = cursor.getString(nameIndex);
                int sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE);
                if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) expectedSize = cursor.getLong(sizeIndex);
            }
        } catch (IllegalArgumentException | UnsupportedOperationException | SecurityException ignored) {
            // Reading may be supported even when metadata access is not.
        }
        name = cleanName(name);
        String mime = null;
        try { mime = resolver.getType(uri); }
        catch (IllegalArgumentException | UnsupportedOperationException | SecurityException ignored) { }
        if (mime == null || mime.equals("application/octet-stream")) {
            int dot = name.lastIndexOf('.');
            if (dot >= 0) mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(
                    name.substring(dot + 1).toLowerCase(Locale.ROOT));
        }
        try (AssetFileDescriptor descriptor = resolver.openAssetFileDescriptor(uri, "r", signal)) {
            if (descriptor == null) throw new FileNotFoundException("Provider returned no stream");
            try (InputStream input = descriptor.createInputStream()) {
                // Also unblock a stalled provider stream when the user cancels.
                signal.setOnCancelListener(() -> {
                    try { input.close(); } catch (IOException ignored) { }
                });
                try { return copy(input, name, MimeTypes.normalize(mime), expectedSize, signal); }
                finally { signal.setOnCancelListener(null); }
            }
        }
    }

    private Entry copy(InputStream input, String name, String mime, long expectedSize,
                       CancellationSignal signal) throws IOException {
        String id = UUID.randomUUID().toString();
        File staging = new File(directory, ".pending-" + id);
        File committed = new File(directory, id);
        synchronized (LOCK) {
            if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("Storage unavailable");
            cleanupAbandoned();
            checkSpace(Math.max(0, expectedSize));
            if (!staging.mkdir()) throw new IOException("Cannot create import");
            ACTIVE.add(staging.getAbsolutePath());
        }
        try {
            try (FileOutputStream output = new FileOutputStream(new File(staging, "content"))) {
                byte[] buffer = new byte[64 * 1024];
                long sinceSpaceCheck = 0;
                while (true) {
                    signal.throwIfCanceled();
                    int count = input.read(buffer);
                    if (count < 0) break;
                    signal.throwIfCanceled();
                    if (sinceSpaceCheck == 0 || sinceSpaceCheck >= SPACE_RESERVE) {
                        checkSpace(count);
                        sinceSpaceCheck = 0;
                    }
                    output.write(buffer, 0, count);
                    sinceSpaceCheck += count;
                }
                output.getFD().sync();
            }
            JSONObject metadata = new JSONObject();
            metadata.put("name", name);
            metadata.put("mime", mime);
            try (FileOutputStream output = new FileOutputStream(new File(staging, "metadata.json"))) {
                output.write(metadata.toString().getBytes(StandardCharsets.UTF_8));
                output.getFD().sync();
            }
            synchronized (LOCK) {
                signal.throwIfCanceled();
                if (!staging.renameTo(committed)) throw new IOException("Cannot finish import");
            }
            notifyChanged();
            return new Entry(id, name, mime, new File(committed, "content"));
        } catch (JSONException exception) {
            throw new IOException("Cannot save metadata", exception);
        } finally {
            synchronized (LOCK) {
                deleteDirectory(staging);
                ACTIVE.remove(staging.getAbsolutePath());
            }
        }
    }

    private void checkSpace(long required) throws NoSpaceException {
        long available = space.available(directory);
        // Some filesystems cannot report free space (zero); actual write errors still propagate.
        if (available > 0 && (available <= SPACE_RESERVE || required > available - SPACE_RESERVE)) {
            throw new NoSpaceException();
        }
    }

    static String cleanName(String name) {
        if (name == null) return "imported-file";
        String result = name.replaceAll("[\\p{Cntrl}\\p{Cf}/\\\\]", "_").trim();
        if (result.isEmpty() || result.equals(".") || result.equals("..")) return "imported-file";
        int end = Math.min(180, result.length());
        if (Character.isHighSurrogate(result.charAt(end - 1))) end--;
        return result.substring(0, end);
    }

    Entry get(String id) throws FileNotFoundException {
        synchronized (LOCK) {
            if (id == null || !ID.matcher(id).matches()) throw new FileNotFoundException("Unknown document");
            File folder = new File(directory, id);
            File payload = new File(folder, "content");
            try {
                File metadataFile = new File(folder, "metadata.json");
                if (!payload.isFile() || metadataFile.length() > 8192) throw new IOException("Invalid import");
                JSONObject metadata = new JSONObject(new String(Files.readAllBytes(
                        metadataFile.toPath()), StandardCharsets.UTF_8));
                return new Entry(id, cleanName(metadata.getString("name")),
                        MimeTypes.normalize(metadata.getString("mime")), payload);
            } catch (IOException | JSONException exception) {
                throw new FileNotFoundException("Document no longer exists");
            }
        }
    }

    List<Entry> list() {
        synchronized (LOCK) {
            cleanupAbandoned();
            List<Entry> result = new ArrayList<>();
            File[] children = directory.listFiles();
            if (children != null) for (File child : children) {
                try { result.add(get(child.getName())); }
                catch (FileNotFoundException ignored) { }
            }
            result.sort(Comparator.comparingLong((Entry entry) -> entry.modified).reversed()
                    .thenComparing(entry -> entry.id));
            return result;
        }
    }

    void delete(String id) throws IOException {
        synchronized (LOCK) {
            if (id == null || !ID.matcher(id).matches()) throw new FileNotFoundException("Unknown document");
            context.revokeUriPermission(documentUri(id), Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            if (!deleteDirectory(new File(directory, id))) throw new IOException("Cannot delete import");
        }
        notifyChanged();
    }

    void clear() throws IOException {
        synchronized (LOCK) {
            File[] children = directory.listFiles();
            if (children != null) for (File child : children) {
                if (ID.matcher(child.getName()).matches()) delete(child.getName());
            }
            cleanupAbandoned();
        }
        notifyChanged();
    }

    private void cleanupAbandoned() {
        File[] children = directory.listFiles();
        if (children != null) for (File child : children) {
            if (child.getName().startsWith(".pending-") && !ACTIVE.contains(child.getAbsolutePath()))
                deleteDirectory(child);
        }
    }

    private static boolean deleteDirectory(File folder) {
        File[] files = folder.listFiles();
        boolean success = true;
        if (files != null) for (File file : files) success &= file.delete();
        return (!folder.exists() || folder.delete()) && success;
    }

    private void notifyChanged() {
        ContentResolver resolver = context.getContentResolver();
        resolver.notifyChange(DocumentsContract.buildChildDocumentsUri(authority(), ROOT), null);
        resolver.notifyChange(DocumentsContract.buildRootsUri(authority()), null);
    }
}

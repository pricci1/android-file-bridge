package dev.uribridge;

import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.SystemClock;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.provider.Settings;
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
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/** Private copies, published atomically. No source URI is retained. */
final class FileStore {
    static final String ROOT = "imports";
    static final long SPACE_RESERVE = 1024L * 1024;
    private static final int CLEANUP_JOB = 1;
    private static final String RETENTION_HOURS = "retention_hours";
    private static final Object LOCK = new Object();
    private static final Set<String> ACTIVE = new HashSet<>();
    private static final Pattern ID = Pattern.compile("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}");
    private final Context context;
    private final File directory;
    private final SpaceProbe space;
    private final SharedPreferences settings;
    private final int bootCount;

    interface SpaceProbe { long available(File directory); }
    static final class NoSpaceException extends IOException {}

    static final class Entry {
        final String id;
        final String name;
        final String mime;
        final File file;
        final long size;
        final long modified;
        final long stagedAt;
        final long stagedElapsed;
        final int stagedBoot;
        final boolean pinned;

        Entry(String id, String name, String mime, File file, long stagedAt,
              long stagedElapsed, int stagedBoot, boolean pinned) {
            this.id = id;
            this.name = name;
            this.mime = mime;
            this.file = file;
            this.size = file.length();
            this.modified = file.lastModified();
            this.stagedAt = stagedAt;
            this.stagedElapsed = stagedElapsed;
            this.stagedBoot = stagedBoot;
            this.pinned = pinned;
        }
    }

    FileStore(Context context) { this(context, File::getUsableSpace); }

    FileStore(Context context, SpaceProbe space) {
        this.context = context.getApplicationContext();
        this.directory = new File(this.context.getFilesDir(), ROOT);
        this.space = space;
        this.settings = this.context.getSharedPreferences("retention", Context.MODE_PRIVATE);
        this.bootCount = Settings.Global.getInt(this.context.getContentResolver(), Settings.Global.BOOT_COUNT, -1);
    }

    String authority() { return context.getPackageName() + ".documents"; }
    Uri uri(Entry entry) { return documentUri(entry.id); }
    Uri childrenUri() { return DocumentsContract.buildChildDocumentsUri(authority(), ROOT); }
    private Uri documentUri(String id) { return DocumentsContract.buildDocumentUri(authority(), id); }

    int retentionHours() { return settings.getInt(RETENTION_HOURS, 0); }

    void setRetentionHours(int hours) throws IOException {
        synchronized (LOCK) {
            int previous = retentionHours();
            if (hours != 0) updateCleanupJob(hours);
            if (!settings.edit().putInt(RETENTION_HOURS, hours).commit()) {
                // A failed commit still changes the in-memory preferences. Restore the
                // old policy before any reader or cleanup can acquire the store lock.
                settings.edit().putInt(RETENTION_HOURS, previous).commit();
                if (previous == 0) updateCleanupJob(0);
                throw new IOException("Cannot save retention setting");
            }
            if (hours == 0) updateCleanupJob(0);
        }
    }

    void restoreCleanupJob() throws IOException {
        synchronized (LOCK) {
            int hours = retentionHours();
            if (hours != 0) updateCleanupJob(hours);
        }
    }

    private void updateCleanupJob(int hours) throws IOException {
        JobScheduler scheduler = context.getSystemService(JobScheduler.class);
        if (hours == 0) scheduler.cancel(CLEANUP_JOB);
        else if (scheduler.getPendingJob(CLEANUP_JOB) == null) {
            JobInfo job = new JobInfo.Builder(CLEANUP_JOB, new ComponentName(context, CleanupJob.class))
                    .setPeriodic(TimeUnit.MINUTES.toMillis(15)).setPersisted(true).build();
            if (scheduler.schedule(job) != JobScheduler.RESULT_SUCCESS) {
                throw new IOException("Cannot schedule cleanup");
            }
        }
    }

    private boolean isExpired(Entry entry, int hours, long now, long elapsed) {
        if (hours == 0 || entry.pinned) return false;
        long age = entry.stagedBoot >= 0 && entry.stagedBoot == bootCount && entry.stagedElapsed >= 0
                ? elapsed - entry.stagedElapsed : entry.stagedAt > 0 ? now - entry.stagedAt : 0;
        return age >= TimeUnit.HOURS.toMillis(hours);
    }

    void setPinned(String id, boolean pinned) throws IOException {
        synchronized (LOCK) {
            Entry entry = get(id);
            File marker = new File(entry.file.getParentFile(), "pinned");
            if (entry.pinned != pinned && !(pinned ? marker.createNewFile() : marker.delete())) {
                throw new IOException("Cannot change pin");
            }
        }
        notifyChanged();
    }

    Entry importUri(Uri uri, String mimeHint, CancellationSignal signal) throws IOException {
        if (!ContentResolver.SCHEME_CONTENT.equals(uri.getScheme()) || !uri.isHierarchical()
                || uri.getAuthority() == null || uri.getAuthority().trim().isEmpty()) {
            throw new IllegalArgumentException("A content URI is required");
        }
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
        mime = MimeTypes.normalize(mime);
        if (mime.equals("application/octet-stream")) mime = MimeTypes.normalize(mimeHint);
        if (mime.equals("application/octet-stream")) {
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
            long elapsed = SystemClock.elapsedRealtime();
            metadata.put("stagedElapsed", elapsed);
            metadata.put("stagedBoot", bootCount);
            try (FileOutputStream output = new FileOutputStream(new File(staging, "metadata.json"))) {
                output.write(metadata.toString().getBytes(StandardCharsets.UTF_8));
                output.getFD().sync();
            }
            synchronized (LOCK) {
                signal.throwIfCanceled();
                if (!staging.renameTo(committed)) throw new IOException("Cannot finish import");
            }
            notifyChanged();
            return new Entry(id, name, mime, new File(committed, "content"),
                    new File(committed, "metadata.json").lastModified(), elapsed, bootCount, false);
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
            Entry entry = readEntry(id);
            if (isExpired(entry, retentionHours(), System.currentTimeMillis(), SystemClock.elapsedRealtime())) {
                throw new FileNotFoundException("Document expired");
            }
            return entry;
        }
    }

    private Entry readEntry(String id) throws FileNotFoundException {
        if (id == null || !ID.matcher(id).matches()) throw new FileNotFoundException("Unknown document");
        File folder = new File(directory, id);
        File payload = new File(folder, "content");
        try {
            File metadataFile = new File(folder, "metadata.json");
            if (!payload.isFile() || metadataFile.length() > 8192) throw new IOException("Invalid import");
            JSONObject metadata = new JSONObject(new String(Files.readAllBytes(
                    metadataFile.toPath()), StandardCharsets.UTF_8));
            return new Entry(id, cleanName(metadata.getString("name")),
                    MimeTypes.normalize(metadata.getString("mime")), payload, metadataFile.lastModified(),
                    metadata.optLong("stagedElapsed", -1), metadata.optInt("stagedBoot", -1),
                    new File(folder, "pinned").isFile());
        } catch (IOException | JSONException exception) {
            throw new FileNotFoundException("Document no longer exists");
        }
    }

    List<Entry> list() {
        return list(null);
    }

    List<Entry> list(CancellationSignal stop) {
        List<Entry> result = new ArrayList<>();
        boolean changed = false;
        synchronized (LOCK) {
            if (stop != null && stop.isCanceled()) return result;
            cleanupAbandoned();
            int hours = retentionHours();
            long now = System.currentTimeMillis();
            long elapsed = SystemClock.elapsedRealtime();
            File[] children = directory.listFiles();
            if (children != null) for (File child : children) {
                if (stop != null && stop.isCanceled()) break;
                try {
                    Entry entry = readEntry(child.getName());
                    if (isExpired(entry, hours, now, elapsed)) {
                        deleteLocked(entry.id);
                        changed = true;
                    } else result.add(entry);
                } catch (IOException ignored) { }
            }
        }
        if (changed) notifyChanged();
        result.sort(Comparator.comparingLong((Entry entry) -> entry.modified).reversed()
                .thenComparing(entry -> entry.id));
        return result;
    }

    void delete(String id) throws IOException {
        synchronized (LOCK) { deleteLocked(id); }
        notifyChanged();
    }

    private void deleteLocked(String id) throws IOException {
        if (id == null || !ID.matcher(id).matches()) throw new FileNotFoundException("Unknown document");
        context.revokeUriPermission(documentUri(id), Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        if (!deleteDirectory(new File(directory, id))) throw new IOException("Cannot delete import");
    }

    void clear() throws IOException {
        try {
            synchronized (LOCK) {
                File[] children = directory.listFiles();
                if (children != null) for (File child : children) {
                    if (ID.matcher(child.getName()).matches()) deleteLocked(child.getName());
                }
                cleanupAbandoned();
            }
        } finally { notifyChanged(); }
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
        resolver.notifyChange(childrenUri(), null);
        resolver.notifyChange(DocumentsContract.buildRootsUri(authority()), null);
    }
}

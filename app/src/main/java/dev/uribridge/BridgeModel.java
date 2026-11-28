package dev.uribridge;

import android.content.Context;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.system.ErrnoException;
import android.system.OsConstants;

import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Retained across rotation; only an attached activity receives UI callbacks. */
final class BridgeModel {
    private final FileStore store;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private Runnable observer;
    private CancellationSignal cancellation;
    private boolean refreshPending;
    private volatile boolean closed;
    List<FileStore.Entry> entries = Collections.emptyList();
    boolean busy;
    boolean importing;
    int message;
    String messageArgument;
    boolean error;

    BridgeModel(Context context) { store = new FileStore(context); }
    void observe(Runnable callback) { observer = callback; notifyObserver(); }
    void detach() { observer = null; }

    void refresh() {
        if (busy) { refreshPending = true; return; }
        execute(signal -> { store.restoreCleanupJob(); return null; }, 0, 0, false);
    }
    void importUri(Uri uri, String mimeHint) { execute(signal -> store.importUri(uri, mimeHint, signal),
            R.string.importing, R.string.imported_status, true); }
    void delete(FileStore.Entry entry) { execute(signal -> {
        store.delete(entry.id); return null;
    }, R.string.deleting, R.string.deleted_one, false); }
    void clear() { execute(signal -> { store.clear(); return null; },
            R.string.deleting, R.string.deleted, false); }
    void setPinned(FileStore.Entry entry, boolean pinned) { execute(signal -> {
        store.setPinned(entry.id, pinned); return null;
    }, 0, R.string.pin_updated, false); }
    void setRetentionHours(int hours) { execute(signal -> {
        store.setRetentionHours(hours); return null;
    }, 0, R.string.retention_saved, false); }

    void show(int text, String argument, boolean isError) {
        message = text;
        messageArgument = argument;
        error = isError;
        notifyObserver();
    }

    void cancelImport() { if (importing && cancellation != null) cancellation.cancel(); }

    private interface Task { FileStore.Entry run(CancellationSignal signal) throws IOException; }

    private void execute(Task task, int loading, int success, boolean isImport) {
        if (busy || closed) return;
        busy = true;
        importing = isImport;
        cancellation = new CancellationSignal();
        CancellationSignal signal = cancellation;
        if (loading != 0) { message = loading; messageArgument = null; error = false; }
        notifyObserver();
        worker.execute(() -> {
            FileStore.Entry result = null;
            int failure = 0;
            try { result = task.run(signal); }
            catch (Exception exception) {
                failure = signal.isCanceled() ? R.string.import_cancelled
                        : exception instanceof SecurityException ? R.string.no_access
                        : noSpace(exception) ? R.string.no_space
                        : isImport ? R.string.import_failed : R.string.delete_failed;
            }
            List<FileStore.Entry> files = store.list();
            FileStore.Entry completed = result;
            int errorMessage = failure;
            main.post(() -> {
                if (closed) return;
                entries = files;
                busy = false;
                importing = false;
                cancellation = null;
                if (errorMessage != 0) {
                    message = errorMessage;
                    messageArgument = null;
                    error = errorMessage != R.string.import_cancelled;
                } else if (success != 0) {
                    message = success;
                    messageArgument = completed == null ? null : completed.name;
                    error = false;
                }
                notifyObserver();
                if (refreshPending) {
                    refreshPending = false;
                    refresh();
                }
            });
        });
    }

    private static boolean noSpace(Throwable exception) {
        for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
            if (cause instanceof FileStore.NoSpaceException) return true;
            if (cause instanceof ErrnoException && ((ErrnoException) cause).errno == OsConstants.ENOSPC)
                return true;
        }
        return false;
    }

    private void notifyObserver() { if (observer != null) observer.run(); }

    void close() {
        closed = true;
        detach();
        if (cancellation != null) cancellation.cancel();
        worker.shutdownNow();
    }
}

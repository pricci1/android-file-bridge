package dev.uribridge;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.database.Cursor;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.OperationCanceledException;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.widget.ListView;
import android.os.Looper;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowContentResolver;

import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.InputStream;
import java.io.File;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {26, 35})
public class BridgeTest {
    private FileStore store;
    private ImportsProvider provider;
    private java.util.concurrent.CountDownLatch queryEntered;
    private java.util.concurrent.CountDownLatch queryContinue;

    @Before public void setup() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        store = new FileStore(context);
        store.clear();
        provider = new ImportsProvider();
        ProviderInfo info = new ProviderInfo();
        info.authority = store.authority();
        info.exported = true;
        info.grantUriPermissions = true;
        info.readPermission = "android.permission.MANAGE_DOCUMENTS";
        info.writePermission = "android.permission.MANAGE_DOCUMENTS";
        provider.attachInfo(context, info);
        ShadowContentResolver.registerProviderInternal(store.authority(), provider);
    }

    @Test public void onlyContentUrisAreAccepted() {
        for (String value : Arrays.asList("file:///etc/passwd", "https://example.com/a", "content:///a", "hello")) {
            assertThrows(IllegalArgumentException.class,
                    () -> store.importUri(Uri.parse(value), null, new CancellationSignal()));
        }
    }

    @Test public void mimeNormalizationPreservesConcreteTypes() {
        assertEquals("text/plain", MimeTypes.normalize("Text/Plain; charset=utf-8"));
        assertEquals("application/octet-stream", MimeTypes.normalize("*/*"));
    }

    @Test public void sampleCanBeBrowsedAndReadWithCorrectMetadata() throws Exception {
        FileStore.Entry entry = sample();
        try (Cursor roots = provider.queryRoots(null)) {
            assertTrue(roots.moveToFirst());
            assertEquals(FileStore.ROOT, roots.getString(roots.getColumnIndexOrThrow(
                    DocumentsContract.Root.COLUMN_DOCUMENT_ID)));
            assertEquals("File Bridge", roots.getString(roots.getColumnIndexOrThrow(
                    DocumentsContract.Root.COLUMN_TITLE)));
        }
        try (Cursor files = provider.queryChildDocuments(FileStore.ROOT,
                new String[]{OpenableColumns.DISPLAY_NAME}, (String) null)) {
            assertEquals(1, files.getCount());
            assertTrue(files.moveToFirst());
            assertEquals("uri-bridge-sample.txt", files.getString(0));
        }
        assertTrue(provider.isChildDocument(FileStore.ROOT, entry.id));
        assertEquals("text/plain", provider.getDocumentType(entry.id));
        try (ParcelFileDescriptor fd = provider.openDocument(entry.id, "r", null);
             InputStream input = new FileInputStream(fd.getFileDescriptor())) {
            byte[] bytes = new byte[256];
            String text = new String(bytes, 0, input.read(bytes), StandardCharsets.UTF_8);
            assertTrue(text.startsWith("Hello from URI Bridge."));
        }
    }

    @Test public void importsCannotBeWrittenOrTraversed() throws Exception {
        FileStore.Entry entry = sample();
        for (String mode : Arrays.asList("w", "rw", "rwt", "wa")) {
            assertThrows(FileNotFoundException.class, () -> provider.openDocument(entry.id, mode, null));
        }
        assertThrows(FileNotFoundException.class, () -> provider.openDocument("../metadata.json", "r", null));
        assertThrows(FileNotFoundException.class, () -> store.get("../imports"));
        assertThrows(FileNotFoundException.class, () -> provider.openDocument(FileStore.ROOT, "r", null));
        assertFalse(provider.isChildDocument(entry.id, FileStore.ROOT));
        assertEquals(".._strange_name_.txt", FileStore.cleanName("../strange\\name\n.txt"));
    }

    @Test public void cancelDoesNotPublishAPartialImport() throws Exception {
        CancellationSignal signal = new CancellationSignal();
        signal.cancel();
        registerFixture(createSource("cancel.txt", 16), false);
        assertThrows(OperationCanceledException.class, () -> store.importUri(Uri.parse("content://fixture/item"), null, signal));
        assertTrue(store.list().isEmpty());
    }

    @Test public void copiedImportSurvivesLossOfItsOriginal() throws Exception {
        FileStore.Entry original = sample();
        FileStore.Entry copy = store.importUri(store.uri(original), null, new CancellationSignal());
        assertNotEquals(original.id, copy.id);
        assertTrue(original.file.delete());
        assertTrue(store.get(copy.id).file.isFile());
        assertEquals("text/plain", store.get(copy.id).mime);
        store.clear();
        assertThrows(FileNotFoundException.class, () -> store.get(copy.id));
    }

    @Test public void deniedSourceDoesNotCreateAnImport() throws Exception {
        registerFixture(null, true);
        assertThrows(SecurityException.class, () -> store.importUri(
                Uri.parse("content://fixture/item"), null, new CancellationSignal()));
        assertTrue(store.list().isEmpty());
    }

    @Test public void importsLargerThanTheOldPocLimitAreAllowed() throws Exception {
        File source = createSource("large.bin", 101L * 1024 * 1024);
        try {
            registerFixture(source, false);
            FileStore.Entry entry = store.importUri(Uri.parse("content://fixture/item"), null, new CancellationSignal());
            assertEquals(source.length(), entry.size);
            assertEquals(1, store.list().size());
        } finally { source.delete(); }
    }

    @Test public void lowSpaceFailsWithoutPublishingAPartialFile() throws Exception {
        registerFixture(createSource("small.bin", 64 * 1024), false);
        FileStore limited = new FileStore(RuntimeEnvironment.getApplication(), directory -> FileStore.SPACE_RESERVE);
        assertThrows(FileStore.NoSpaceException.class, () -> limited.importUri(
                Uri.parse("content://fixture/item"), null, new CancellationSignal()));
        assertTrue(store.list().isEmpty());
    }

    @Test public void fallingFreeSpaceDuringCopyCleansUpThePartialFile() throws Exception {
        registerFixture(createSource("stream.bin", 2 * 1024 * 1024), false);
        java.util.concurrent.atomic.AtomicInteger checks = new java.util.concurrent.atomic.AtomicInteger();
        FileStore limited = new FileStore(RuntimeEnvironment.getApplication(), directory ->
                checks.incrementAndGet() < 3 ? Long.MAX_VALUE : FileStore.SPACE_RESERVE);
        assertThrows(FileStore.NoSpaceException.class, () -> limited.importUri(
                Uri.parse("content://fixture/item"), null, new CancellationSignal()));
        assertTrue(store.list().isEmpty());
        assertEquals(0, new File(RuntimeEnvironment.getApplication().getFilesDir(), FileStore.ROOT).listFiles().length);
    }

    @Test public void individualDeletionKeepsOtherImports() throws Exception {
        FileStore.Entry first = sample();
        FileStore.Entry second = sample();
        store.delete(first.id);
        assertThrows(FileNotFoundException.class, () -> store.get(first.id));
        assertEquals(second.id, store.list().get(0).id);
    }

    @Test public void ageLimitDeletesOnlyExpiredUnpinnedCopiesAndBlocksTheirLinks() throws Exception {
        FileStore.Entry older = sample();
        FileStore.Entry pinned = sample();
        FileStore.Entry newer = sample();
        long now = System.currentTimeMillis();
        assertTrue(new File(older.file.getParentFile(), "metadata.json").setLastModified(now - 3_660_000));
        assertTrue(new File(pinned.file.getParentFile(), "metadata.json").setLastModified(now - 7_200_000));
        assertTrue(new File(newer.file.getParentFile(), "metadata.json").setLastModified(now - 3_540_000));
        assertEquals(3, store.list().size()); // Off is the default.
        store.setPinned(pinned.id, true);
        store.setRetentionHours(1);
        FileStore reopened = new FileStore(RuntimeEnvironment.getApplication());
        assertTrue(reopened.get(pinned.id).pinned);
        assertThrows(FileNotFoundException.class, () -> provider.openDocument(older.id, "r", null));
        try (Cursor files = provider.queryChildDocuments(FileStore.ROOT,
                new String[]{DocumentsContract.Document.COLUMN_DOCUMENT_ID}, (String) null)) {
            java.util.Set<String> ids = new java.util.HashSet<>();
            while (files.moveToNext()) ids.add(files.getString(0));
            assertEquals(new java.util.HashSet<>(Arrays.asList(pinned.id, newer.id)), ids);
        }
        assertFalse(older.file.exists());
        reopened.setPinned(pinned.id, false);
        assertEquals(newer.id, reopened.list().get(0).id);
        assertFalse(pinned.file.exists());
    }

    @Test public void retentionSchedulesPersistedCleanupAndOffCancelsIt() throws Exception {
        JobScheduler jobs = RuntimeEnvironment.getApplication().getSystemService(JobScheduler.class);
        assertTrue(jobs.getAllPendingJobs().isEmpty());
        store.setRetentionHours(24);
        store.setRetentionHours(168);
        assertEquals(1, jobs.getAllPendingJobs().size());
        assertTrue(jobs.getAllPendingJobs().get(0).isPersisted());
        assertTrue(jobs.getAllPendingJobs().get(0).isPeriodic());
        assertEquals(168, new FileStore(RuntimeEnvironment.getApplication()).retentionHours());
        jobs.cancelAll(); // Simulate the scheduler state after a force-stop.
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            awaitFiles(controller.get());
            assertEquals(1, jobs.getAllPendingJobs().size());
        }
        store.setRetentionHours(0);
        assertTrue(jobs.getAllPendingJobs().isEmpty());
        assertEquals(0, new FileStore(RuntimeEnvironment.getApplication()).retentionHours());
    }

    @Test public void currentBootExpiryUsesElapsedTimeRatherThanWallTime() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        android.provider.Settings.Global.putInt(context.getContentResolver(), android.provider.Settings.Global.BOOT_COUNT, 5);
        store = new FileStore(context);
        FileStore.Entry entry = sample();
        File metadata = new File(entry.file.getParentFile(), "metadata.json");
        assertTrue(metadata.setLastModified(System.currentTimeMillis() - 7_200_000));
        store.setRetentionHours(1);
        assertEquals(1, store.list().size());
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofHours(1));
        assertTrue(store.list().isEmpty());
        assertFalse(entry.file.exists());
    }

    @Test public void failedSettingSaveLeavesOlderCopiesAndCleanupScheduleUntouched() throws Exception {
        FileStore.Entry entry = sample();
        assertTrue(new File(entry.file.getParentFile(), "metadata.json")
                .setLastModified(System.currentTimeMillis() - 7_200_000));
        Context context = RuntimeEnvironment.getApplication();
        File prefs = new File(context.getApplicationInfo().dataDir, "shared_prefs");
        if (prefs.isDirectory()) assertTrue(prefs.delete());
        assertTrue(prefs.createNewFile());
        try {
            assertThrows(java.io.IOException.class, () -> store.setRetentionHours(1));
            assertEquals(0, store.retentionHours());
            assertEquals(1, store.list().size());
            assertTrue(context.getSystemService(JobScheduler.class).getAllPendingJobs().isEmpty());
            assertEquals(1, new FileStore(context).list(new CancellationSignal()).size());
        } finally { assertTrue(prefs.delete()); }
    }

    @Test public void abandonedCopiesAndBrokenImportsCanBeCleared() throws Exception {
        File directory = new File(RuntimeEnvironment.getApplication().getFilesDir(), FileStore.ROOT);
        File pending = new File(directory, ".pending-abandoned");
        assertTrue(pending.mkdirs());
        java.nio.file.Files.write(new File(pending, "content").toPath(), new byte[]{1, 2, 3});
        assertTrue(store.list().isEmpty());
        assertFalse(pending.exists());
        FileStore.Entry broken = sample();
        assertTrue(broken.file.delete());
        store.clear();
        assertFalse(broken.file.getParentFile().exists());
    }

    private File createSource(String name, long size) throws Exception {
        File file = new File(RuntimeEnvironment.getApplication().getCacheDir(), name);
        try (RandomAccessFile data = new RandomAccessFile(file, "rw")) { data.setLength(size); }
        return file;
    }

    private FileStore.Entry sample() throws Exception {
        File file = createSource("uri-bridge-sample.txt", 0);
        java.nio.file.Files.write(file.toPath(), "Hello from URI Bridge.\n".getBytes(StandardCharsets.UTF_8));
        registerFixture(file, false);
        return store.importUri(Uri.parse("content://fixture/item"), null, new CancellationSignal());
    }

    private void registerFixture(File source, boolean denied) {
        ContentProvider fixture = new ContentProvider() {
            @Override public boolean onCreate() { return true; }
            @Override public Cursor query(Uri uri, String[] projection, String selection,
                    String[] args, String order) {
                if (queryEntered != null) {
                    queryEntered.countDown();
                    try {
                        if (!queryContinue.await(10, java.util.concurrent.TimeUnit.SECONDS))
                            throw new IllegalStateException("Query test timed out");
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new OperationCanceledException();
                    }
                }
                android.database.MatrixCursor cursor = new android.database.MatrixCursor(
                        new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE});
                cursor.addRow(new Object[]{source == null ? "fixture.bin" : source.getName(), null});
                return cursor;
            }
            @Override public String getType(Uri uri) {
                if (source != null && source.getName().endsWith(".txt")) return "text/plain";
                return "application/octet-stream";
            }
            @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
            @Override public int delete(Uri uri, String selection, String[] args) { throw new UnsupportedOperationException(); }
            @Override public int update(Uri uri, ContentValues values, String selection, String[] args) {
                throw new UnsupportedOperationException();
            }
            @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
                if (denied) throw new SecurityException("No URI grant");
                return ParcelFileDescriptor.open(source, ParcelFileDescriptor.MODE_READ_ONLY);
            }
        };
        ProviderInfo info = new ProviderInfo();
        info.authority = "fixture";
        fixture.attachInfo(RuntimeEnvironment.getApplication(), info);
        ShadowContentResolver.registerProviderInternal("fixture", fixture);
    }

    @Test public void androidResolvesFileBridgeForShareAndOpenWithButNotWebOrPickerShortcuts() {
        Context context = RuntimeEnvironment.getApplication();
        assertEquals("cl.tri.filebridge", context.getPackageName());
        PackageManager pm = context.getPackageManager();
        for (String mime : Arrays.asList("image/jpeg", "application/pdf", "application/zip", "application/octet-stream")) {
            assertNotNull(pm.resolveActivity(new Intent(Intent.ACTION_VIEW)
                    .setDataAndType(Uri.parse("content://fixture/item"), mime).setPackage(context.getPackageName()),
                    PackageManager.MATCH_DEFAULT_ONLY));
            assertNotNull(pm.resolveActivity(new Intent(Intent.ACTION_SEND)
                    .setType(mime).setPackage(context.getPackageName()), PackageManager.MATCH_DEFAULT_ONLY));
        }
        assertNull(pm.resolveActivity(new Intent(Intent.ACTION_VIEW)
                .setDataAndType(Uri.parse("https://example.com/a.pdf"), "application/pdf")
                .setPackage(context.getPackageName()), PackageManager.MATCH_DEFAULT_ONLY));
        assertNull(pm.resolveActivity(new Intent(Intent.ACTION_GET_CONTENT).setType("*/*")
                .addCategory(Intent.CATEGORY_OPENABLE).setPackage(context.getPackageName()),
                PackageManager.MATCH_DEFAULT_ONLY));
    }

    @Test public void openingAStagedCopyGrantsReadAccessAndExcludesFileBridge() throws Exception {
        FileStore.Entry entry = sample();
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity activity = controller.get();
            ListView files = activity.findViewById(R.id.file_list);
            awaitFiles(activity);
            assertEquals(3, files.getAdapter().getCount());
            files.performItemClick(files.getAdapter().getView(1, null, files), 1, 0);
            Intent chooser = shadowOf(activity).getNextStartedActivity();
            assertEquals(Intent.ACTION_CHOOSER, chooser.getAction());
            assertArrayEquals(new ComponentName[]{activity.getComponentName()},
                    chooser.getParcelableArrayExtra(Intent.EXTRA_EXCLUDE_COMPONENTS));
            Intent view = chooser.getParcelableExtra(Intent.EXTRA_INTENT);
            assertEquals(Intent.ACTION_VIEW, view.getAction());
            assertEquals(store.uri(entry), view.getData());
            assertEquals("text/plain", view.getType());
            assertEquals(view.getData(), view.getClipData().getItemAt(0).getUri());
            assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION,
                    view.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION));
        }
    }

    @Test public void openWithStagesTheFileForTheDocumentsProvider() throws Exception {
        File source = createSource("report", 0);
        byte[] expected = "%PDF-1.7\nStaged report".getBytes(StandardCharsets.UTF_8);
        java.nio.file.Files.write(source.toPath(), expected);
        registerFixture(source, false);
        Intent request = new Intent(Intent.ACTION_VIEW)
                .setDataAndType(Uri.parse("content://fixture/item"), "application/pdf")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            awaitFiles(controller.get());
            controller.newIntent(request);
            awaitFiles(controller.get());
            assertTrue(source.delete());
            try (Cursor files = provider.queryChildDocuments(FileStore.ROOT, null, (String) null)) {
                assertEquals(1, files.getCount());
                assertTrue(files.moveToFirst());
                assertEquals("report", files.getString(files.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)));
                String id = files.getString(files.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID));
                assertEquals("application/pdf", provider.getDocumentType(id));
                try (java.io.DataInputStream input = new java.io.DataInputStream(
                        new ParcelFileDescriptor.AutoCloseInputStream(provider.openDocument(id, "r", null)))) {
                    byte[] actual = new byte[expected.length];
                    input.readFully(actual);
                    assertArrayEquals(expected, actual);
                    assertEquals(-1, input.read());
                }
            }
        }
    }

    @Test public void openWithDoesNotRestageAnExistingDocument() throws Exception {
        FileStore.Entry entry = sample();
        Intent request = new Intent(Intent.ACTION_VIEW).setDataAndType(store.uri(entry), entry.mime);
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class, request).setup()) {
            awaitFiles(controller.get());
            assertEquals(1, store.list().size());
            assertEquals(entry.id, store.list().get(0).id);
            android.widget.TextView status = controller.get().findViewById(R.id.status);
            assertEquals(controller.get().getString(R.string.already_staged), status.getText().toString());
        }
    }

    @Test public void textOnlyShareDoesNotStageAFile() throws Exception {
        Intent request = new Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, "content://fixture/item");
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class, request).setup()) {
            awaitFiles(controller.get());
            assertTrue(store.list().isEmpty());
            android.widget.TextView status = controller.get().findViewById(R.id.status);
            assertEquals(controller.get().getString(R.string.no_incoming_file), status.getText().toString());
        }
    }
    private void awaitFiles(MainActivity activity) throws Exception {
        BridgeModel model = org.robolectric.util.ReflectionHelpers.getField(activity, "model");
        awaitIdle(model);
    }

    private void awaitIdle(BridgeModel model) throws Exception {
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
        while (model.busy && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle();
            Thread.sleep(10);
        }
        shadowOf(Looper.getMainLooper()).idle();
        assertFalse("Background operation did not complete", model.busy);
    }

    @Test public void retainedModelDeliversTheResultAfterAnActivityReattaches() throws Exception {
        registerFixture(createSource("retained.txt", 16), false);
        BridgeModel model = new BridgeModel(RuntimeEnvironment.getApplication());
        try {
            java.util.concurrent.atomic.AtomicInteger detachedCalls = new java.util.concurrent.atomic.AtomicInteger();
            model.observe(detachedCalls::incrementAndGet);
            model.importUri(Uri.parse("content://fixture/item"), null);
            model.detach();
            int before = detachedCalls.get();
            awaitIdle(model);
            assertEquals(before, detachedCalls.get());
            java.util.concurrent.atomic.AtomicInteger newCalls = new java.util.concurrent.atomic.AtomicInteger();
            model.observe(newCalls::incrementAndGet);
            assertEquals(1, newCalls.get());
            assertEquals(1, model.entries.size());
        } finally { model.close(); }
    }

    @Test public void sharedImportSurvivesActivityRecreationWithoutDuplicatingTheFile() throws Exception {
        registerFixture(createSource("rotation.txt", 16), false);
        queryEntered = new java.util.concurrent.CountDownLatch(1);
        queryContinue = new java.util.concurrent.CountDownLatch(1);
        Intent request = new Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_STREAM, Uri.parse("content://fixture/item"));
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class, request).setup()) {
            assertTrue(queryEntered.await(10, java.util.concurrent.TimeUnit.SECONDS));
            BridgeModel before = org.robolectric.util.ReflectionHelpers.getField(controller.get(), "model");
            controller.configurationChange();
            BridgeModel after = org.robolectric.util.ReflectionHelpers.getField(controller.get(), "model");
            assertSame(before, after);
            queryContinue.countDown();
            awaitIdle(after);
            assertEquals(1, store.list().size());
            assertEquals(R.string.imported_status, after.message);
        } finally { queryContinue.countDown(); }
    }

}

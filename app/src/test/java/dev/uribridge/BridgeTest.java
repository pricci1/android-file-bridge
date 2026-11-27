package dev.uribridge;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

import android.app.Activity;
import android.content.ClipData;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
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
        assertEquals("provider", FileStore.parse(" content://provider/item/1 ").getAuthority());
        for (String value : Arrays.asList("file:///etc/passwd", "https://example.com/a", "content:///a", "hello")) {
            assertThrows(IllegalArgumentException.class, () -> FileStore.parse(value));
        }
    }

    @Test public void mimeFilteringHonorsBaseAndAlternatives() {
        assertTrue(MimeTypes.accepts("image/jpeg", "image/*", null));
        assertFalse(MimeTypes.accepts("text/plain", "image/*", null));
        assertTrue(MimeTypes.accepts("application/pdf", "*/*", new String[]{"image/*", "application/pdf"}));
        assertFalse(MimeTypes.accepts("text/plain", "*/*", new String[]{"image/*", "application/pdf"}));
        assertFalse(MimeTypes.accepts("application/pdf", "image/*", new String[]{"application/pdf"}));
        assertEquals("text/plain", MimeTypes.normalize("Text/Plain; charset=utf-8"));
        assertEquals("application/octet-stream", MimeTypes.normalize("*/*"));
    }

    @Test public void sampleCanBeBrowsedAndReadWithCorrectMetadata() throws Exception {
        FileStore.Entry entry = sample();
        try (Cursor roots = provider.queryRoots(null)) {
            assertTrue(roots.moveToFirst());
            assertEquals(FileStore.ROOT, roots.getString(roots.getColumnIndexOrThrow(
                    DocumentsContract.Root.COLUMN_DOCUMENT_ID)));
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
        assertThrows(OperationCanceledException.class, () -> store.importUri(Uri.parse("content://fixture/item"), signal));
        assertTrue(store.list().isEmpty());
    }

    @Test public void copiedImportSurvivesLossOfItsOriginal() throws Exception {
        FileStore.Entry original = sample();
        FileStore.Entry copy = store.importUri(store.uri(original), new CancellationSignal());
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
                Uri.parse("content://fixture/item"), new CancellationSignal()));
        assertTrue(store.list().isEmpty());
    }

    @Test public void importsLargerThanTheOldPocLimitAreAllowed() throws Exception {
        File source = createSource("large.bin", 101L * 1024 * 1024);
        try {
            registerFixture(source, false);
            FileStore.Entry entry = store.importUri(Uri.parse("content://fixture/item"), new CancellationSignal());
            assertEquals(source.length(), entry.size);
            assertEquals(1, store.list().size());
        } finally { source.delete(); }
    }

    @Test public void lowSpaceFailsWithoutPublishingAPartialFile() throws Exception {
        registerFixture(createSource("small.bin", 64 * 1024), false);
        FileStore limited = new FileStore(RuntimeEnvironment.getApplication(), directory -> FileStore.SPACE_RESERVE);
        assertThrows(FileStore.NoSpaceException.class, () -> limited.importUri(
                Uri.parse("content://fixture/item"), new CancellationSignal()));
        assertTrue(store.list().isEmpty());
    }

    @Test public void fallingFreeSpaceDuringCopyCleansUpThePartialFile() throws Exception {
        registerFixture(createSource("stream.bin", 2 * 1024 * 1024), false);
        java.util.concurrent.atomic.AtomicInteger checks = new java.util.concurrent.atomic.AtomicInteger();
        FileStore limited = new FileStore(RuntimeEnvironment.getApplication(), directory ->
                checks.incrementAndGet() < 3 ? Long.MAX_VALUE : FileStore.SPACE_RESERVE);
        assertThrows(FileStore.NoSpaceException.class, () -> limited.importUri(
                Uri.parse("content://fixture/item"), new CancellationSignal()));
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
        return store.importUri(Uri.parse("content://fixture/item"), new CancellationSignal());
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
                return source != null && source.getName().endsWith(".txt") ? "text/plain" : "application/octet-stream";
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

    @Test public void pickerReturnsOwnedUriWithReadGrantAndClipData() throws Exception {
        sample();
        Intent request = new Intent(Intent.ACTION_GET_CONTENT).setType("text/plain");
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class, request).setup()) {
            MainActivity activity = controller.get();
            ListView files = activity.findViewById(R.id.file_list);
            awaitFiles(activity);
            assertEquals(3, files.getAdapter().getCount());
            files.performItemClick(files.getAdapter().getView(1, null, files), 1, 0);
            assertEquals(Activity.RESULT_OK, shadowOf(activity).getResultCode());
            Intent result = shadowOf(activity).getResultIntent();
            assertEquals(store.authority(), result.getData().getAuthority());
            assertEquals("text/plain", result.getType());
            assertEquals(result.getData(), result.getClipData().getItemAt(0).getUri());
            assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION,
                    result.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION));
        }
    }

    @Test public void pickerHidesFilesWithTheWrongMimeType() throws Exception {
        sample();
        Intent request = new Intent(Intent.ACTION_GET_CONTENT).setType("image/*");
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class, request).setup()) {
            MainActivity activity = controller.get();
            ListView files = activity.findViewById(R.id.file_list);
            awaitFiles(activity);
            assertEquals(2, files.getAdapter().getCount());
            assertEquals(Activity.RESULT_CANCELED, shadowOf(activity).getResultCode());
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
            model.importUri(Uri.parse("content://fixture/item"));
            model.detach();
            int before = detachedCalls.get();
            awaitIdle(model);
            assertEquals(before, detachedCalls.get());
            java.util.concurrent.atomic.AtomicInteger newCalls = new java.util.concurrent.atomic.AtomicInteger();
            model.observe(newCalls::incrementAndGet);
            assertEquals(1, newCalls.get());
            assertNotNull(model.imported);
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

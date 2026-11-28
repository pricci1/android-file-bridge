package dev.uribridge;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ComponentName;
import android.content.Intent;
import android.database.ContentObserver;
import android.graphics.Insets;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.text.TextUtils;
import android.text.format.Formatter;
import android.view.Gravity;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.BaseAdapter;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.PopupMenu;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.Toolbar;

import java.util.ArrayList;
import java.util.List;

public final class MainActivity extends Activity {
    private static final int PICK_IMPORT = 10;
    private static final int MENU_CLEAR = 2;
    private static final int MENU_RETENTION = 4;
    private static final int[] RETENTION_HOURS = {0, 1, 24, 168, 720};
    private final ContentObserver filesChanged = new ContentObserver(new Handler(Looper.getMainLooper())) {
        @Override public void onChange(boolean selfChange) { model.refresh(); }
    };
    private FileStore store;
    private BridgeModel model;
    private TextView status;
    private TextView empty;
    private Toolbar toolbar;
    private View header;
    private ListView fileList;
    private FilesAdapter adapter;
    private List<FileStore.Entry> renderedEntries;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        store = new FileStore(this);
        model = (BridgeModel) getLastNonConfigurationInstance();
        if (model == null) model = new BridgeModel(this);
        setContentView(R.layout.activity_main);
        toolbar = findViewById(R.id.toolbar);
        toolbar.getMenu().add(Menu.NONE, MENU_RETENTION, Menu.NONE, R.string.retention_menu);
        toolbar.getMenu().add(Menu.NONE, MENU_CLEAR, Menu.NONE, R.string.clear);
        toolbar.getMenu().add(Menu.NONE, 3, Menu.NONE, R.string.about);
        toolbar.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == MENU_CLEAR) confirmDelete(null);
            else if (item.getItemId() == MENU_RETENTION) chooseRetention();
            else new AlertDialog.Builder(this)
                    .setTitle(getString(R.string.about_title, BuildConfig.VERSION_NAME))
                    .setMessage(R.string.about_message).setPositiveButton(R.string.done, null).show();
            return true;
        });
        fileList = findViewById(R.id.file_list);
        header = getLayoutInflater().inflate(R.layout.view_import_header, fileList, false);
        fileList.addHeaderView(header, null, false);
        empty = new TextView(this);
        empty.setText(R.string.empty);
        empty.setTextSize(16);
        empty.setTextColor(getColor(R.color.muted));
        empty.setPadding(dp(24), dp(16), dp(24), dp(24));
        fileList.addFooterView(empty, null, false);
        adapter = new FilesAdapter();
        fileList.setAdapter(adapter);
        fileList.setOnItemClickListener((parent, view, position, id) -> {
            int index = position - fileList.getHeaderViewsCount();
            if (!model.busy && index >= 0 && index < adapter.files.size()) {
                open(adapter.files.get(index));
            }
        });
        status = header.findViewById(R.id.status);
        if (Build.VERSION.SDK_INT >= 28) header.findViewById(R.id.imported_heading).setAccessibilityHeading(true);
        header.findViewById(R.id.pick_import).setOnClickListener(view -> chooseImport());
        header.findViewById(R.id.cancel_import).setOnClickListener(view -> model.cancelImport());
        applyInsets();
        model.observe(this::render);
        if (state == null) receiveFile(getIntent());
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        receiveFile(intent);
    }

    @Override protected void onResume() {
        super.onResume();
        if (model != null && !isFinishing()) model.refresh();
    }

    @Override protected void onStart() {
        super.onStart();
        getContentResolver().registerContentObserver(store.childrenUri(), false, filesChanged);
    }

    @Override protected void onStop() {
        getContentResolver().unregisterContentObserver(filesChanged);
        super.onStop();
    }

    private void applyInsets() {
        View root = findViewById(R.id.root);
        if (Build.VERSION.SDK_INT >= 30) getWindow().setDecorFitsSystemWindows(false);
        else getWindow().getDecorView().setSystemUiVisibility(
                getWindow().getDecorView().getSystemUiVisibility()
                        | View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                Insets bars = insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout());
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            } else view.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets;
        });
        root.requestApplyInsets();
        root.addOnLayoutChangeListener((view, l, t, r, b, ol, ot, or, ob) -> {
            int width = Math.min(r - l - view.getPaddingLeft() - view.getPaddingRight(), dp(640));
            if (width > 0 && fileList.getLayoutParams().width != width) {
                ViewGroup.LayoutParams params = fileList.getLayoutParams();
                params.width = width;
                fileList.setLayoutParams(params);
            }
        });
    }

    private void chooseImport() {
        if (model.busy) return;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .setType("*/*")
                .addCategory(Intent.CATEGORY_OPENABLE);
        try { startActivityForResult(intent, PICK_IMPORT); }
        catch (ActivityNotFoundException exception) { model.show(R.string.import_failed, null, true); }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == PICK_IMPORT && resultCode == RESULT_OK && data != null && data.getData() != null) {
            model.importUri(data.getData(), data.getType());
        }
    }

    private void receiveFile(Intent intent) {
        String action = intent.getAction();
        if (!Intent.ACTION_SEND.equals(action) && !Intent.ACTION_VIEW.equals(action)) return;
        if (model.busy) {
            Toast.makeText(this, R.string.try_again_when_ready, Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            Uri uri;
            if (Intent.ACTION_VIEW.equals(action)) {
                uri = intent.getData();
            } else {
                ClipData clip = intent.getClipData();
                if (clip != null && clip.getItemCount() > 1) {
                    model.show(R.string.no_incoming_file, null, true);
                    return;
                }
                uri = Build.VERSION.SDK_INT >= 33
                        ? intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri.class)
                        : intent.getParcelableExtra(Intent.EXTRA_STREAM);
                if (uri == null && clip != null && clip.getItemCount() == 1) uri = clip.getItemAt(0).getUri();
            }
            if (uri == null) model.show(R.string.no_incoming_file, null, true);
            else if (Intent.ACTION_VIEW.equals(action) && store.authority().equals(uri.getAuthority())
                    && DocumentsContract.isDocumentUri(this, uri)) {
                model.show(R.string.already_staged, null, false);
            } else model.importUri(uri, intent.getType());
        } catch (RuntimeException exception) { model.show(R.string.no_incoming_file, null, true); }
    }

    private void render() {
        if (model == null || isDestroyed()) return;
        boolean busy = model.busy;
        header.findViewById(R.id.pick_import).setEnabled(!busy);
        header.findViewById(R.id.progress).setVisibility(busy ? View.VISIBLE : View.GONE);
        header.findViewById(R.id.cancel_import).setVisibility(model.importing ? View.VISIBLE : View.GONE);
        MenuItem clear = toolbar.getMenu().findItem(MENU_CLEAR);
        toolbar.getMenu().findItem(MENU_RETENTION).setEnabled(!busy);
        clear.setVisible(!model.entries.isEmpty());
        clear.setEnabled(!busy);
        if (model.message != 0) {
            status.setText(model.messageArgument == null ? getString(model.message)
                    : getString(model.message, model.messageArgument));
            status.setTextColor(getColor(model.error ? R.color.error : R.color.muted));
            status.setVisibility(View.VISIBLE);
        }
        if (renderedEntries != model.entries) {
            renderedEntries = model.entries;
            adapter.files.clear();
            adapter.files.addAll(model.entries);
            long bytes = 0;
            for (FileStore.Entry entry : model.entries) bytes += entry.size;
            ((TextView) header.findViewById(R.id.storage_usage)).setText(getResources().getQuantityString(
                    R.plurals.storage_usage, model.entries.size(), model.entries.size(),
                    Formatter.formatShortFileSize(this, bytes)));
            empty.setVisibility(adapter.files.isEmpty() ? View.VISIBLE : View.GONE);
        }
        adapter.notifyDataSetChanged();
    }

    private Intent fileIntent(String action, FileStore.Entry entry) {
        Uri uri = store.uri(entry);
        Intent intent = new Intent(action).setDataAndType(uri, entry.mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        intent.setClipData(ClipData.newRawUri(entry.name, uri));
        return intent;
    }

    private void open(FileStore.Entry entry) {
        Intent chooser = Intent.createChooser(fileIntent(Intent.ACTION_VIEW, entry), getString(R.string.open));
        chooser.putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, new ComponentName[]{getComponentName()});
        try { startActivity(chooser); }
        catch (ActivityNotFoundException exception) { model.show(R.string.no_viewer, null, true); }
    }

    private void options(View anchor, FileStore.Entry entry) {
        if (model.busy) return;
        PopupMenu menu = new PopupMenu(this, anchor);
        menu.getMenu().add(R.string.open).setOnMenuItemClickListener(item -> { open(entry); return true; });
        menu.getMenu().add(R.string.share).setOnMenuItemClickListener(item -> {
            Intent share = fileIntent(Intent.ACTION_SEND, entry);
            share.putExtra(Intent.EXTRA_STREAM, store.uri(entry));
            startActivity(Intent.createChooser(share, getString(R.string.share)));
            return true;
        });
        menu.getMenu().add(entry.pinned ? R.string.unpin : R.string.pin).setOnMenuItemClickListener(item -> {
            if (entry.pinned && store.retentionHours() != 0) {
                new AlertDialog.Builder(this).setTitle(R.string.unpin)
                        .setMessage(R.string.unpin_warning).setNegativeButton(R.string.cancel, null)
                        .setPositiveButton(R.string.unpin, (dialog, which) -> model.setPinned(entry, false)).show();
            } else model.setPinned(entry, !entry.pinned);
            return true;
        });
        menu.getMenu().add(R.string.delete).setOnMenuItemClickListener(item -> { confirmDelete(entry); return true; });
        menu.show();
    }

    private void chooseRetention() {
        if (model.busy) return;
        int current = 0;
        int hours = store.retentionHours();
        for (int i = 0; i < RETENTION_HOURS.length; i++) {
            if (RETENTION_HOURS[i] == hours) current = i;
        }
        new AlertDialog.Builder(this).setTitle(R.string.retention_title)
                .setSingleChoiceItems(R.array.retention_options, current, (dialog, which) -> {})
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.save, (dialog, which) -> {
                    int selected = ((AlertDialog) dialog).getListView().getCheckedItemPosition();
                    model.setRetentionHours(RETENTION_HOURS[selected]);
                }).show();
    }

    private void confirmDelete(FileStore.Entry entry) {
        if (model.busy) return;
        new AlertDialog.Builder(this).setTitle(entry == null ? R.string.delete_title : R.string.delete_one_title)
                .setMessage(entry == null ? getString(R.string.delete_message)
                        : getString(R.string.delete_one_message, entry.name))
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.delete, (dialog, which) -> {
                    if (entry == null) model.clear(); else model.delete(entry);
                }).show();
    }

    private final class FilesAdapter extends BaseAdapter {
        final List<FileStore.Entry> files = new ArrayList<>();
        @Override public int getCount() { return files.size(); }
        @Override public FileStore.Entry getItem(int position) { return files.get(position); }
        @Override public long getItemId(int position) { return position; }
        @Override public boolean isEnabled(int position) { return !model.busy; }
        @Override public View getView(int position, View recycled, ViewGroup parent) {
            Row row;
            if (recycled == null) {
                row = new Row();
                recycled = row.root;
                recycled.setTag(row);
            } else row = (Row) recycled.getTag();
            FileStore.Entry entry = getItem(position);
            row.title.setText(entry.name);
            row.detail.setText(getString(R.string.file_info, entry.mime,
                    Formatter.formatShortFileSize(MainActivity.this, entry.size)));
            row.pin.setVisibility(entry.pinned ? View.VISIBLE : View.GONE);
            row.more.setEnabled(!model.busy);
            row.more.setContentDescription(getString(R.string.file_options, entry.name));
            row.more.setOnClickListener(view -> options(view, entry));
            return recycled;
        }
    }

    private final class Row {
        final LinearLayout root = new LinearLayout(MainActivity.this);
        final TextView title = new TextView(MainActivity.this);
        final TextView detail = new TextView(MainActivity.this);
        final TextView pin = new TextView(MainActivity.this);
        final ImageButton more = new ImageButton(MainActivity.this);
        Row() {
            root.setGravity(Gravity.CENTER_VERTICAL);
            root.setPadding(dp(24), dp(8), dp(16), dp(8));
            root.setMinimumHeight(dp(72));
            LinearLayout text = new LinearLayout(MainActivity.this);
            text.setOrientation(LinearLayout.VERTICAL);
            title.setTextSize(16);
            title.setTextColor(getColor(R.color.ink));
            title.setMaxLines(2);
            title.setEllipsize(TextUtils.TruncateAt.END);
            detail.setTextSize(14);
            detail.setTextColor(getColor(R.color.muted));
            detail.setSingleLine(true);
            detail.setEllipsize(TextUtils.TruncateAt.END);
            text.addView(title);
            text.addView(detail);
            pin.setText(R.string.pinned);
            pin.setTextSize(14);
            pin.setTextColor(getColor(R.color.primary));
            text.addView(pin);
            root.addView(text, new LinearLayout.LayoutParams(0, -2, 1));
            more.setImageResource(R.drawable.ic_more);
            more.setImageTintList(android.content.res.ColorStateList.valueOf(getColor(R.color.muted)));
            android.util.TypedValue background = new android.util.TypedValue();
            getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, background, true);
            more.setBackgroundResource(background.resourceId);
            more.setFocusable(false);
            root.addView(more, new LinearLayout.LayoutParams(dp(48), dp(48)));
        }
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    @Override public Object onRetainNonConfigurationInstance() { return model; }
    @Override protected void onDestroy() {
        if (model != null) {
            model.detach();
            if (!isChangingConfigurations()) model.close();
        }
        super.onDestroy();
    }
}

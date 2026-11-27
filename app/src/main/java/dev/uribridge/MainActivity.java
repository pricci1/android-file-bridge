package dev.uribridge;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.graphics.Insets;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.TextUtils;
import android.text.format.Formatter;
import android.view.Gravity;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.inputmethod.InputMethodManager;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.PopupMenu;
import android.widget.TextView;
import android.widget.Toolbar;

import java.util.ArrayList;
import java.util.List;

public final class MainActivity extends Activity {
    private static final int PICK_IMPORT = 10;
    private static final int MENU_IMPORT = 1;
    private static final int MENU_CLEAR = 2;
    private FileStore store;
    private BridgeModel model;
    private EditText uriInput;
    private TextView status;
    private TextView empty;
    private Toolbar toolbar;
    private View header;
    private ListView fileList;
    private FilesAdapter adapter;
    private List<FileStore.Entry> renderedEntries;
    private boolean picker;
    private String requested;
    private String[] alternatives;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        setResult(RESULT_CANCELED);
        try {
            picker = Intent.ACTION_GET_CONTENT.equals(getIntent().getAction());
            requested = getIntent().getType();
            alternatives = getIntent().getStringArrayExtra(Intent.EXTRA_MIME_TYPES);
        } catch (RuntimeException invalidRequest) { finish(); return; }
        store = new FileStore(this);
        model = (BridgeModel) getLastNonConfigurationInstance();
        if (model == null) model = new BridgeModel(this);
        setContentView(R.layout.activity_main);
        toolbar = findViewById(R.id.toolbar);
        toolbar.getMenu().add(Menu.NONE, MENU_IMPORT, Menu.NONE, R.string.pick_import);
        toolbar.getMenu().add(Menu.NONE, MENU_CLEAR, Menu.NONE, R.string.clear);
        toolbar.getMenu().add(Menu.NONE, 3, Menu.NONE, R.string.about);
        toolbar.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == MENU_IMPORT) chooseImport();
            else if (item.getItemId() == MENU_CLEAR) confirmDelete(null);
            else new AlertDialog.Builder(this)
                    .setTitle(getString(R.string.about_title, BuildConfig.VERSION_NAME))
                    .setMessage(R.string.about_message).setPositiveButton(R.string.done, null).show();
            return true;
        });
        fileList = findViewById(R.id.file_list);
        header = getLayoutInflater().inflate(R.layout.view_import_header, fileList, false);
        fileList.addHeaderView(header, null, false);
        empty = new TextView(this);
        empty.setTextSize(16);
        empty.setTextColor(getColor(R.color.muted));
        empty.setPadding(dp(24), dp(16), dp(24), dp(24));
        fileList.addFooterView(empty, null, false);
        adapter = new FilesAdapter();
        fileList.setAdapter(adapter);
        fileList.setOnItemClickListener((parent, view, position, id) -> {
            int index = position - fileList.getHeaderViewsCount();
            if (!model.busy && index >= 0 && index < adapter.files.size()) {
                FileStore.Entry entry = adapter.files.get(index);
                if (picker) select(entry); else open(entry);
            }
        });
        uriInput = header.findViewById(R.id.uri_input);
        status = header.findViewById(R.id.status);
        if (state != null) uriInput.setText(state.getString("uri", ""));
        if (Build.VERSION.SDK_INT >= 28) header.findViewById(R.id.imported_heading).setAccessibilityHeading(true);
        if (picker) {
            toolbar.setTitle(R.string.picker_heading);
            ((TextView) header.findViewById(R.id.intro)).setText(R.string.select_intro);
            ((Button) header.findViewById(R.id.import_uri)).setText(R.string.import_select);
            TextView filter = header.findViewById(R.id.requested_type);
            String types = alternatives != null && alternatives.length > 0
                    ? String.join(", ", alternatives) : requested == null ? "*/*" : requested;
            filter.setText(getString(R.string.picker_filter, types.substring(0, Math.min(256, types.length()))));
            filter.setVisibility(View.VISIBLE);
        }
        header.findViewById(R.id.paste).setOnClickListener(view -> paste());
        header.findViewById(R.id.import_uri).setOnClickListener(view -> importText());
        header.findViewById(R.id.cancel_import).setOnClickListener(view -> model.cancelImport());
        applyInsets();
        model.observe(this::render);
        if (state == null) receiveShare();
    }

    @Override protected void onResume() {
        super.onResume();
        if (model != null && !isFinishing()) model.refresh();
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
                        | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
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

    private void paste() {
        try {
            ClipboardManager clipboard = getSystemService(ClipboardManager.class);
            ClipData clip = clipboard.getPrimaryClip();
            if (clip == null || clip.getItemCount() == 0) { model.show(R.string.no_clip, null, true); return; }
            ClipData.Item item = clip.getItemAt(0);
            // Actual URI clipboard items can carry temporary grants; plain strings do not.
            Uri uri = item.getUri();
            CharSequence text = item.getText();
            if (uri != null) uriInput.setText(uri.toString());
            else if (text != null) uriInput.setText(text);
            else model.show(R.string.bad_clip, null, true);
        } catch (RuntimeException exception) { model.show(R.string.unavailable_clip, null, true); }
    }

    private void importText() {
        try { importUri(FileStore.parse(uriInput.getText().toString())); }
        catch (IllegalArgumentException exception) { invalidUri(); }
    }

    private void importUri(Uri uri) {
        uriInput.setError(null);
        InputMethodManager keyboard = getSystemService(InputMethodManager.class);
        if (keyboard != null) keyboard.hideSoftInputFromWindow(uriInput.getWindowToken(), 0);
        model.importUri(uri);
    }

    private void invalidUri() {
        uriInput.setError(getString(R.string.invalid_uri));
        model.show(R.string.invalid_uri, null, true);
    }

    private void chooseImport() {
        if (model.busy) return;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .setType(picker && requested != null ? requested : "*/*")
                .addCategory(Intent.CATEGORY_OPENABLE);
        if (picker && alternatives != null) intent.putExtra(Intent.EXTRA_MIME_TYPES, alternatives);
        try { startActivityForResult(intent, PICK_IMPORT); }
        catch (ActivityNotFoundException exception) { model.show(R.string.import_failed, null, true); }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == PICK_IMPORT && resultCode == RESULT_OK && data != null && data.getData() != null) {
            Uri uri = data.getData();
            uriInput.setText(uri.toString());
            try { importUri(FileStore.parse(uri.toString())); }
            catch (IllegalArgumentException exception) { invalidUri(); }
        }
    }

    private void receiveShare() {
        if (!Intent.ACTION_SEND.equals(getIntent().getAction())) return;
        try {
            Uri uri = Build.VERSION.SDK_INT >= 33
                    ? getIntent().getParcelableExtra(Intent.EXTRA_STREAM, Uri.class)
                    : getIntent().getParcelableExtra(Intent.EXTRA_STREAM);
            ClipData clip = getIntent().getClipData();
            if (clip != null && clip.getItemCount() > 1) {
                model.show(R.string.no_shared_file, null, true); return;
            }
            if (uri == null && clip != null && clip.getItemCount() == 1) uri = clip.getItemAt(0).getUri();
            if (uri != null) {
                uriInput.setText(uri.toString());
                importUri(FileStore.parse(uri.toString()));
            } else {
                CharSequence text = getIntent().getCharSequenceExtra(Intent.EXTRA_TEXT);
                if (text == null) model.show(R.string.no_shared_file, null, true);
                else { uriInput.setText(text); model.show(R.string.shared_text, null, false); }
            }
        } catch (RuntimeException exception) { invalidUri(); }
    }

    private void render() {
        if (model == null || isDestroyed()) return;
        boolean busy = model.busy;
        uriInput.setEnabled(!busy);
        header.findViewById(R.id.paste).setEnabled(!busy);
        header.findViewById(R.id.import_uri).setEnabled(!busy);
        header.findViewById(R.id.progress).setVisibility(busy ? View.VISIBLE : View.GONE);
        header.findViewById(R.id.cancel_import).setVisibility(model.importing ? View.VISIBLE : View.GONE);
        toolbar.getMenu().findItem(MENU_IMPORT).setEnabled(!busy);
        MenuItem clear = toolbar.getMenu().findItem(MENU_CLEAR);
        clear.setVisible(!picker && !model.entries.isEmpty());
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
            long bytes = 0;
            for (FileStore.Entry entry : model.entries) {
                bytes += entry.size;
                if (!picker || MimeTypes.accepts(entry.mime, requested, alternatives)) adapter.files.add(entry);
            }
            ((TextView) header.findViewById(R.id.storage_usage)).setText(getResources().getQuantityString(
                    R.plurals.storage_usage, model.entries.size(), model.entries.size(),
                    Formatter.formatShortFileSize(this, bytes)));
            empty.setText(picker && !model.entries.isEmpty() ? R.string.no_matches : R.string.empty);
            empty.setVisibility(adapter.files.isEmpty() ? View.VISIBLE : View.GONE);
        }
        adapter.notifyDataSetChanged();
        FileStore.Entry imported = model.imported;
        model.imported = null;
        if (picker && imported != null) select(imported);
    }

    private void select(FileStore.Entry entry) {
        if (model.busy) return;
        if (!MimeTypes.accepts(entry.mime, requested, alternatives)) {
            model.show(R.string.mismatch, entry.mime, true); return;
        }
        setResult(RESULT_OK, fileIntent(null, entry));
        finish();
    }

    private Intent fileIntent(String action, FileStore.Entry entry) {
        Uri uri = store.uri(entry);
        Intent intent = new Intent(action).setDataAndType(uri, entry.mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        intent.setClipData(ClipData.newRawUri(entry.name, uri));
        return intent;
    }

    private void open(FileStore.Entry entry) {
        try { startActivity(fileIntent(Intent.ACTION_VIEW, entry)); }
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
        menu.getMenu().add(R.string.delete).setOnMenuItemClickListener(item -> { confirmDelete(entry); return true; });
        menu.show();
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
            row.more.setVisibility(picker ? View.GONE : View.VISIBLE);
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
    @Override protected void onSaveInstanceState(Bundle state) {
        if (uriInput != null) state.putString("uri", uriInput.getText().toString());
        super.onSaveInstanceState(state);
    }
    @Override protected void onDestroy() {
        if (model != null) {
            model.detach();
            if (!isChangingConfigurations()) model.close();
        }
        super.onDestroy();
    }
}

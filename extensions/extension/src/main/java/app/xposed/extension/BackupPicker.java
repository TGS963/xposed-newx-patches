package app.xposed.extension;

import android.app.Activity;
import android.app.Fragment;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

/**
 * Lets the user pick the file for a {@link Backup} in Android's own file picker, which needs
 * no storage permission. A framework fragment gets the picker's result without a hook in X's
 * activity. Public with an empty constructor because Android recreates it by name when X was
 * closed behind the picker, so it keeps no state of its own.
 */
@SuppressWarnings("deprecation")
public final class BackupPicker extends Fragment {
    private static final String MODE = "export";
    private static final int IMPORT = 1, EXPORT = 2;
    /** The extension's backups can hold tens of thousands of cached accounts, which are ignored here. */
    private static final int MAX_BYTES = 32 * 1024 * 1024;

    /** Redraws the settings page after an import; null when it is gone. */
    private static Runnable onImported;

    public BackupPicker() {
    }

    /** Opens the picker. Main thread. */
    static void open(boolean export, Runnable imported) {
        Activity activity = Activities.current();
        if (activity == null) return;
        onImported = imported;
        BackupPicker picker = new BackupPicker();
        Bundle arguments = new Bundle();
        arguments.putBoolean(MODE, export);
        picker.setArguments(arguments);
        activity.getFragmentManager().beginTransaction().add(picker, "xposed-backup").commitAllowingStateLoss();
    }

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (savedInstanceState != null) return;
        boolean export = getArguments().getBoolean(MODE);
        Intent intent = new Intent(export ? Intent.ACTION_CREATE_DOCUMENT : Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        // Many file apps don't know .json files as JSON and would grey them out.
        intent.setType(export ? "application/json" : "*/*");
        if (export) intent.putExtra(Intent.EXTRA_TITLE, "x-posed-backup-" + date("yyyy-MM-dd", TimeZone.getDefault()) + ".json");
        try {
            startActivityForResult(intent, export ? EXPORT : IMPORT);
        } catch (RuntimeException e) {
            Log.e(Hooks.TAG, "No file picker", e);
            toast(getActivity(), "This device has no app to pick files.");
            close();
        }
    }

    @Override
    public void onActivityResult(int requestCode, int resultCode, Intent data) {
        Activity activity = getActivity();
        Uri uri = resultCode == Activity.RESULT_OK && data != null ? data.getData() : null;
        if (activity != null && uri != null) {
            Settings.init(activity);
            new Thread(() -> {
                if (requestCode == EXPORT) save(activity, uri);
                else load(activity, uri);
            }, "xposed-backup").start();
        }
        close();
    }

    private void close() {
        if (getFragmentManager() != null) getFragmentManager().beginTransaction().remove(this).commitAllowingStateLoss();
    }

    private static void save(Activity activity, Uri uri) {
        String message;
        try (OutputStream out = activity.getContentResolver().openOutputStream(uri, "wt")) {
            if (out == null) throw new IOException("No stream");
            String json = Backup.write(Filters.all(), Filters.active().id, Settings.prefs().getAll(),
                    date("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", TimeZone.getTimeZone("UTC")));
            out.write(json.getBytes(StandardCharsets.UTF_8));
            out.flush();
            message = "Settings exported";
        } catch (IOException | RuntimeException e) {
            Log.e(Hooks.TAG, "Export failed", e);
            message = "Couldn't save the backup. Try another folder.";
        }
        String shown = message;
        activity.runOnUiThread(() -> toast(activity, shown));
    }

    private static void load(Activity activity, Uri uri) {
        try (InputStream in = activity.getContentResolver().openInputStream(uri)) {
            if (in == null) throw new IOException("No stream");
            Backup.Import backup = Backup.read(text(in), Filters.all(), Filters.active().id);
            activity.runOnUiThread(() -> confirm(activity, backup));
        } catch (IllegalArgumentException e) {
            activity.runOnUiThread(() -> toast(activity, e.getMessage()));
        } catch (IOException | RuntimeException e) {
            Log.e(Hooks.TAG, "Import failed", e);
            activity.runOnUiThread(() -> toast(activity, "Couldn't read this file."));
        }
    }

    private static String text(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[16 * 1024];
        for (int n; (n = in.read(buffer)) != -1; ) {
            if (out.size() + n > MAX_BYTES) throw new IllegalArgumentException("This file is too large to be an X-Posed backup.");
            out.write(buffer, 0, n);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static void confirm(Activity activity, Backup.Import backup) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        String message = backup.describe(Filters.active().id) + "\n\nThis replaces what you have now. Export first if you want to keep it.";
        new Page(activity, "X-Posed").confirm("Import this backup?", message, "Import", () -> {
            apply(backup);
            toast(activity, "Settings imported" + (backup.skipped == 0 ? "" : ". Skipped " + backup.skipped
                    + (backup.skipped == 1 ? " invalid or repeated entry" : " invalid or repeated entries")));
            Runnable done = onImported;
            onImported = null;
            if (done != null) done.run();
        });
    }

    private static void apply(Backup.Import backup) {
        SharedPreferences.Editor editor = Settings.prefs().edit();
        for (Map.Entry<String, Object> e : backup.settings.entrySet()) {
            if (e.getValue() instanceof Boolean) editor.putBoolean(e.getKey(), (Boolean) e.getValue());
            else editor.putString(e.getKey(), (String) e.getValue());
        }
        editor.apply();
        if (backup.filters != null) Filters.replace(backup.filters);
        else States.changedAll();
    }

    private static String date(String pattern, TimeZone zone) {
        SimpleDateFormat format = new SimpleDateFormat(pattern, Locale.US);
        format.setTimeZone(zone);
        return format.format(new Date());
    }

    private static void toast(Context context, String message) {
        if (context != null) Toast.makeText(context, message, Toast.LENGTH_LONG).show();
    }
}

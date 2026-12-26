package app.xposed.extension;

import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Answers of the post services, kept in X's cache folder so each is asked for once, also after
 * X restarts. Android and "Clear cache" may empty it at any time. Thread-safe.
 */
final class PostStore {
    private static final int MAX_FILES = 1000;

    private final Supplier<File> folder;
    private int writes;

    /** [folder] gives null while there is none yet. */
    PostStore(Supplier<File> folder) {
        this.folder = folder;
    }

    /** What was kept under this name in the last [maxAgeMs], or null. */
    JSONObject read(String name, long maxAgeMs) {
        try {
            File dir = folder.get();
            if (dir == null) return null;
            File file = new File(dir, name + ".json");
            long written = file.lastModified();
            if (written == 0 || System.currentTimeMillis() - written > maxAgeMs) return null;
            return new JSONObject(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
        } catch (Exception e) {
            return null;
        }
    }

    synchronized void write(String name, JSONObject json) {
        try {
            File dir = folder.get();
            if (dir == null || !dir.isDirectory() && !dir.mkdirs()) return;
            File part = new File(dir, name + ".part"), file = new File(dir, name + ".json");
            Files.write(part.toPath(), json.toString().getBytes(StandardCharsets.UTF_8));
            // Renamed when complete, so a reader never sees half a file.
            if (!part.renameTo(file)) part.delete();
            if (writes++ % 50 == 0) trim(dir);
        } catch (Exception e) {
            // Asked for again next time.
        }
    }

    private static void trim(File dir) {
        File[] files = dir.listFiles();
        if (files == null || files.length <= MAX_FILES) return;
        // Read once: sorting by a value that changes meanwhile fails.
        Map<File, Long> written = new HashMap<>();
        for (File f : files) written.put(f, f.lastModified());
        Arrays.sort(files, (a, b) -> Long.compare(written.get(a), written.get(b)));
        for (int i = 0; i < files.length - MAX_FILES * 4 / 5; i++) files[i].delete();
    }
}

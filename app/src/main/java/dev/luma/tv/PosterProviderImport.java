package dev.luma.tv;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.util.AtomicFile;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Iterator;
import org.json.JSONException;
import org.json.JSONObject;

/** One-shot provisioning from the debug application's own files directory. */
final class PosterProviderImport {
    private static final String INPUT = "poster-providers-import.json";
    private static final int MAX_BYTES = 32 * 1024;

    private PosterProviderImport() {}

    static void atLaunch(Context context, Runnable onApplied) {
        Context app = context.getApplicationContext();
        if ((app.getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) == 0) return;
        LumaApp.runIo(() -> {
            if (consume(app)) LumaApp.runMain(onApplied);
        });
    }

    private static synchronized boolean consume(Context app) {
        File dir = app.getFilesDir();
        File input = new File(dir, INPUT);
        File claimed = new File(dir, INPUT + ".working");
        if (!input.exists() && !claimed.exists()) return false;
        boolean applied = false;
        boolean ok = false;
        try {
            // A process that stopped immediately after rename can leave a claimed input.
            if (claimed.exists()) {
                ok = importClaimed(app, claimed);
                applied = ok;
            }
            if (input.exists()) {
                ok = input.renameTo(claimed) && importClaimed(app, claimed);
                applied |= ok;
            }
        } finally {
            writeStatus(dir, ok && !claimed.exists() && !input.exists());
        }
        return applied;
    }

    private static boolean importClaimed(Context app, File claimed) {
        try (FileInputStream file = new FileInputStream(claimed);
             DataInputStream input = new DataInputStream(file)) {
            long size = file.getChannel().size();
            // The open descriptor remains readable after unlink. No plaintext input survives a bad key or JSON.
            if (!claimed.delete() || size < 2 || size > MAX_BYTES) return false;
            byte[] bytes = new byte[(int) size];
            try {
                input.readFully(bytes);
                if (input.read() != -1) return false;
                JSONObject patch = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
                PosterMetadata.Config current = PosterMetadata.Config.load(app);
                merge(current, patch).save(app);
            } finally {
                Arrays.fill(bytes, (byte) 0);
            }
            return true;
        } catch (IOException | JSONException | RuntimeException e) {
            return false;
        } finally {
            if (claimed.exists()) claimed.delete();
        }
    }

    static PosterMetadata.Config merge(PosterMetadata.Config current, JSONObject patch) throws JSONException {
        if (patch.length() == 0) throw new JSONException("Empty provider settings");
        for (Iterator<String> names = patch.keys(); names.hasNext();) {
            String field = names.next();
            if (!("tmdbToken".equals(field) || "fanartKey".equals(field)
                    || "fanartClientKey".equals(field) || "omdbKey".equals(field))
                    || !(patch.get(field) instanceof String)) throw new JSONException("Invalid provider settings");
        }
        return new PosterMetadata.Config(patch.optString("tmdbToken", current.tmdbToken),
                patch.optString("fanartKey", current.fanartKey), patch.optString("fanartClientKey", current.fanartPersonalKey),
                patch.optString("omdbKey", current.omdbKey), current.apiOrigin, current.imageOrigin);
    }

    private static void writeStatus(File dir, boolean ok) {
        AtomicFile result = new AtomicFile(new File(dir, "poster-providers-import.result"));
        FileOutputStream output = null;
        try {
            output = result.startWrite();
            output.write((ok ? "ok" : "error").getBytes(StandardCharsets.US_ASCII));
            result.finishWrite(output);
        } catch (IOException failure) {
            if (output != null) result.failWrite(output);
        }
    }
}

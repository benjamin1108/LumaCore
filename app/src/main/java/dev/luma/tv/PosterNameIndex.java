package dev.luma.tv;

import android.util.AtomicFile;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Disposable cache of filename parsing, never a source of library membership.
 * Only accepted video basenames are cached. Scope, path, episode inference, size,
 * history and playback identities are always read from the current library.
 */
final class PosterNameIndex {
    // Bump when MediaTitleParser or PosterExtras.filename rules change.
    private static final int VERSION = 1;
    private static final int LIMIT = 4096;
    private final AtomicFile file;
    private final Map<String, MediaTitleParser.Info> previous = new HashMap<>();
    private final Map<String, MediaTitleParser.Info> current = new HashMap<>();
    private boolean modified;

    PosterNameIndex(File directory) {
        file = new AtomicFile(new File(directory, "wall-names"));
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(file.openRead()))) {
            if (in.readInt() != VERSION) return;
            int count = in.readInt();
            if (count < 0 || count > LIMIT) return;
            for (int i = 0; i < count; i++) {
                String name = in.readUTF();
                List<String> specs = new ArrayList<>();
                int size = in.readUnsignedByte();
                for (int j = 0; j < size; j++) specs.add(in.readUTF());
                previous.put(name, new MediaTitleParser.Info(name, in.readUTF(), in.readUTF(),
                        in.readUTF(), in.readInt(), in.readInt(), in.readUTF(), specs, in.readUTF()));
            }
        } catch (IOException ignored) {
            previous.clear();
        }
    }

    MediaTitleParser.Info accepted(String name, PosterLibraryPath location, boolean episode) {
        MediaTitleParser.Info info = current.get(name);
        if (info == null) info = previous.get(name);
        if (info == null && PosterExtras.filename(name)) return null;
        if (!location.acceptsVideoName(name, episode)) return null;
        if (info == null) {
            info = MediaTitleParser.parse(name);
            if (current.size() < LIMIT) modified = true;
        }
        if (current.size() < LIMIT) current.put(name, info);
        return info;
    }

    void save() {
        if (!modified && current.size() == previous.size()) return;
        FileOutputStream stream = null;
        try {
            stream = file.startWrite();
            DataOutputStream out = new DataOutputStream(new BufferedOutputStream(stream));
            out.writeInt(VERSION);
            out.writeInt(current.size());
            for (MediaTitleParser.Info info : current.values()) {
                out.writeUTF(info.rawName);
                out.writeByte(info.specs.size());
                for (String spec : info.specs) out.writeUTF(spec);
                out.writeUTF(info.cleanTitle);
                out.writeUTF(info.year);
                out.writeUTF(info.episodeBadge);
                out.writeInt(info.seasonNumber);
                out.writeInt(info.episodeNumber);
                out.writeUTF(info.subtitleQuery);
                out.writeUTF(info.releaseSuffix);
            }
            out.flush();
            file.finishWrite(stream);
        } catch (IOException ignored) {
            if (stream != null) file.failWrite(stream);
        }
    }
}

package dev.luma.tv;

import android.content.Context;
import dev.luma.tv.drive.SubtitleSearch;
import dev.luma.tv.drive.XunleiAuth;
import dev.luma.tv.drive.XunleiCatalog;
import java.io.IOException;
import java.util.Collections;
import java.util.List;

final class XunleiSubtitleLookup {
    static final class Evidence {
        final List<String> names;
        final long seconds;
        final IOException subtitleError;
        Evidence(List<String> names, long seconds) { this(names,seconds,null); }
        Evidence(List<String> names, long seconds, IOException error) {
            this.names = names;
            this.seconds = seconds;
            this.subtitleError = error;
        }
    }

    static List<String> names(Context context, PosterLibrary.Item file) throws IOException {
        Evidence found = evidence(context,file);
        if (found.subtitleError != null) throw found.subtitleError;
        return found.names;
    }

    static Evidence evidence(Context context, PosterLibrary.Item file) throws IOException {
        if (!CoreBridge.DRIVE_XUNLEI.equals(file.mode) || file.scope.isEmpty()) return new Evidence(Collections.emptyList(),0);
        XunleiCatalog catalog = XunleiAuth.restoreCatalog(context, file.scope);
        if (catalog == null) {
            throw new IOException("迅雷片源已断开或已切换账号");
        }
        XunleiCatalog.MediaIdentity identity = catalog.mediaIdentity(file.id, file.space);
        List<String> names = Collections.emptyList();
        IOException error = null;
        try { names = SubtitleSearch.namesByGcid(identity.gcid); }
        catch (IOException unavailable) { error = unavailable; }
        if (!file.scope.equals(PosterLibrary.account(context, file.mode))) throw new IOException("迅雷账号已切换");
        return new Evidence(names,identity.durationSeconds,error);
    }

    private XunleiSubtitleLookup() {}
}

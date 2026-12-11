package dev.luma.tv;

import dev.luma.tv.drive.QuarkFolderChecks;
import dev.luma.tv.drive.SubtitleSearchChecks;

/** Runs all offline fixtures in the same Android process against the application's debug classes. */
public final class AndroidChecks {
    public static void main(String[] args) {
        try {
            FolderMediaChecks.main(args);
            BrowserEntryChecks.main(args);
            QuarkFolderChecks.main(args);
            SubtitleSearchChecks.main(args);
            SidecarSubtitleChecks.run();
            SubtitleMemoryChecks.main(args);
            WatchArtworkChecks.run(args[0]);
            ParallelRangeChecks.main(args);
            System.out.println("PASS all Android regression checks");
        } catch (Throwable failure) {
            // app_process otherwise writes an uncaught assertion to the device's crash log only.
            failure.printStackTrace(System.err);
            System.exit(1);
        }
    }
}

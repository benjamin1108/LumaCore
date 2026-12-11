package dev.luma.tv;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;

/** Exercises real files and media identity without using the app's personal subtitle library. */
public final class SubtitleMemoryChecks {
    private static void check(boolean condition, String scenario) {
        if (!condition) throw new AssertionError(scenario);
    }

    private static void write(File path, String text) throws IOException {
        try (FileOutputStream out = new FileOutputStream(path)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
    }

    public static void main(String[] args) throws Exception {
        String movie = SubtitleMemory.movieKey("xunlei", "id-1", "space", "https://fixture.invalid/a?old");
        check(movie.equals(SubtitleMemory.movieKey("xunlei", "id-1", "space", "https://fixture.invalid/a?new")), "signed URL rotation");
        check(!movie.equals(SubtitleMemory.movieKey("xunlei", "id-2", "space", "")), "episode isolation");
        check(!movie.equals(SubtitleMemory.movieKey("xunlei", "id-1", "other", "")), "drive space isolation");
        check(!movie.equals(SubtitleMemory.movieKey("quark_native", "id-1", "space", "")), "provider isolation");
        check(SubtitleMemory.movieKey("local", "document-id", "", "content://drive/file").equals(
                SubtitleMemory.movieKey("local", "", "", "content://drive/file")), "browser and external open");
        check(!SubtitleMemory.movieKey("local", "", "", "file:///A/film.mp4").equals(
                SubtitleMemory.movieKey("local", "", "", "file:///B/film.mp4")), "same filename in different folders");

        File root = new File(args[0], "memory-check-" + System.nanoTime());
        check(root.mkdirs(), "isolated test directory");
        File original = new File(root, "download.srt");
        File library = new File(root, "library");
        try {
            write(original, "subtitle");
            File saved = SubtitleMemory.pin(library, original);
            check(saved.equals(SubtitleMemory.pin(library, original)), "identical downloads share one copy");
            check(original.delete(), "temporary download removed");
            try (FileInputStream in = new FileInputStream(saved)) {
                check(in.read() == 's' && saved.length() == 8, "offline copy survives cache cleanup");
            }
            saved.setLastModified(1000L);
            for (int i = 0; i < 32; i++) {
                write(original, "another subtitle " + i);
                SubtitleMemory.pin(library, original);
            }
            check(library.list().length == 32 && !saved.exists(), "bounded library evicts oldest");
            try (RandomAccessFile source = new RandomAccessFile(original, "rw")) {
                source.setLength(8L * 1024 * 1024 + 1);
            }
            try {
                SubtitleMemory.pin(library, original);
                throw new AssertionError("Oversized file was stored");
            } catch (IOException expected) {
                check(library.list().length == 32, "failed copy leaves existing library intact");
            }
        } finally {
            File[] files = library.listFiles();
            if (files != null) for (File file : files) file.delete();
            library.delete();
            original.delete();
            root.delete();
        }
        System.out.println("PASS subtitle identity, offline persistence and bounded cache");
    }
}

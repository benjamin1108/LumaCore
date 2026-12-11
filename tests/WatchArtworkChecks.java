package dev.luma.tv;

import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import java.io.File;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import org.json.JSONObject;

public final class WatchArtworkChecks {
    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
    }

    static void run(String cachePath) throws Exception {
        File root = new File(cachePath, "art-" + System.nanoTime());
        File images = new File(root, "watch-artwork");
        check(images.mkdirs(), "isolated artwork cache");
        Context context = new ContextWrapper(null) {
            @Override public File getCacheDir() { return root; }
        };
        Bitmap frame = Bitmap.createBitmap(160, 90, Bitmap.Config.ARGB_8888);
        try {
            frame.eraseColor(Color.BLACK);
            check(!WatchArtwork.usable(frame), "black frame");
            frame.eraseColor(Color.WHITE);
            check(!WatchArtwork.usable(frame), "featureless frame");
            frame.eraseColor(Color.BLACK);
            Canvas canvas = new Canvas(frame);
            Paint paint = new Paint();
            paint.setColor(Color.WHITE);
            canvas.drawRect(75, 40, 80, 45, paint);
            check(!WatchArtwork.usable(frame), "tiny logo on black");
            canvas.drawRect(10, 16, 73, 75, paint);
            check(WatchArtwork.usable(frame), "letterboxed image containing detail");

            JSONObject row = new JSONObject().put("drive", "xunlei").put("fileId", "art-test").put("uri", "https://fixture.invalid/old");
            File jpeg = new File(images, SubtitleMemory.digest(WatchHistory.stableKey(row)) + ".jpg");
            try (FileOutputStream out = new FileOutputStream(jpeg)) {
                check(frame.compress(Bitmap.CompressFormat.JPEG, 85, out), "saved fixture frame");
            }
            row.put("uri", "https://fixture.invalid/new");
            Bitmap read = WatchArtwork.load(context, row);
            check(read != null && read.getWidth() == 160, "same film after signed URL rollover");
            read.recycle();
            Bitmap small = WatchArtwork.load(context, row, 80);
            check(small != null && small.getWidth() == 80, "small cards decode at their own resolution");
            small.recycle();
            row.put("fileId", "another-film");
            check(WatchArtwork.load(context, row) == null, "no cross-film image");

            jpeg.setLastModified(1000);
            for (int i = 0; i < 40; i++) check(new File(images, i + ".jpg").createNewFile(), "dummy image");
            WatchArtwork.trim(images);
            check(images.list().length == 40 && !jpeg.exists(), "oldest image evicted at count limit");
            File large = new File(images, "0.jpg");
            try (RandomAccessFile out = new RandomAccessFile(large, "rw")) { out.setLength(13L * 1024 * 1024); }
            large.setLastModified(1000);
            WatchArtwork.trim(images);
            check(!large.exists(), "oldest image evicted at byte limit");
        } finally {
            frame.recycle();
            File[] files = images.listFiles();
            if (files != null) for (File file : files) file.delete();
            images.delete();
            root.delete();
        }
        System.out.println("PASS watch artwork quality, film identity and cache limits");
    }
}

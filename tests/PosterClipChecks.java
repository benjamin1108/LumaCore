package dev.luma.tv;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** No Android dependencies; --audit reads tab-delimited expected flag, folder, filename and episode flag. */
public final class PosterClipChecks {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    static void run() {
        for (String name : Arrays.asList("【更多剧集打包下载请访问 www.release.example】【更多高清剧集下载请访问 www.release.example】.MKV",
                "【更多蓝光原盘访问 www.release.example】【注册会员后无限制下载高清资源】.MP4.mkv",
                "www.release.example_发布4K最快、资源最全.mp4", "本店有海量高清片库可供代拷.mp4")) {
            check(PosterExtras.filename(name), "missed literal promotional message");
        }
        for (String name : Arrays.asList("【更多高清电影访问 www.release.example】The.Film.2025.mkv",
                "[release.example]1917.2019.mkv", "1917.mkv", "300.mkv", "9.mkv", "(2).mkv",
                "S01E02.mkv", "IMG_0001.MOV", "DSC_0010.MP4", "VID_20261212_010002.mp4",
                "【release.example】A.Film.2025.1080p.mp4", "旅行视频合集.mp4")) {
            check(!PosterExtras.filename(name) && PosterExtras.numberedStamp(name).isEmpty(), "valid named media hidden");
        }
        PosterClipFilter<String> clips = new PosterClipFilter<>();
        for (int i : new int[]{4, 8, 2, 3, 300}) {
            String name = "【clips.example】 (" + i + ").mp4";
            check(clips.defer("folder","Archive",false,name,name), "expected anonymous stamped candidate");
        }
        String loose = "【clips.example】 (2).mp4";
        clips.defer("another-folder","Archive",false,loose,loose);
        check(!clips.defer("show","Shows/Example/Season 1",false,loose,loose)
                && !clips.defer("show","Example.EP01-12",false,loose,loose)
                && !clips.defer("show","Example",true,loose,loose), "season or episode evidence is retained");
        check(clips.retained().size()==3 && clips.retained().contains("【clips.example】 (300).mp4"),
                "require three consecutive numbers per folder and preserve isolated numbers");
    }

    public static void main(String[] args) throws Exception {
        run();
        if (args.length == 0) return;
        PosterClipFilter<Integer> clips = new PosterClipFilter<>();
        List<Boolean> expected = new ArrayList<>(), keep = new ArrayList<>();
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in,"UTF-8"));
        String row;
        while ((row = in.readLine()) != null) {
            String[] col = row.split("\t",-1);
            int i = expected.size();
            expected.add("1".equals(col[0]));
            keep.add(!PosterExtras.filename(col[2]) && !clips.defer(col[1],col[1],"1".equals(col[3]),col[2],i));
        }
        for (int i : clips.retained()) keep.set(i,true);
        int hidden=0,falsePositives=0,missed=0;
        for (int i=0;i<keep.size();i++) {
            if (!keep.get(i)) hidden++;
            if (!keep.get(i) && !expected.get(i)) falsePositives++;
            if (keep.get(i) && expected.get(i)) missed++;
        }
        System.out.println("Audit rows="+keep.size()+" excluded="+hidden+" falsePositives="+falsePositives+" missed="+missed);
        check(falsePositives == 0 && missed == 0,"audit mismatch");
    }
}

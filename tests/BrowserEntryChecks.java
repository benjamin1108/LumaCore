package dev.luma.tv;

/** Catalog labels must preserve names while separating release details that distinguish versions. */
public final class BrowserEntryChecks {
    private static void check(String name, boolean video, boolean directory, String title, String version) {
        MediaTitleParser.Info info = MediaTitleParser.parse(name);
        BrowserEntryLabel label = BrowserEntryLabel.from(info, video, directory);
        if (!name.equals(info.rawName) || !title.equals(label.title) || !version.equals(label.version)) {
            throw new AssertionError(name + " displayed as " + label.title + " / " + label.version);
        }
    }

    public static void main(String[] args) {
        String web = "Black.Phone.2.2025.2160p.WEB-DL.DDP5.1.Atmos.SDR.H265-AOC";
        String hybrid = "Black.Phone.2.2025.Hybrid.2160p.HDR.DDP5.1.Atmos.H265-AOC";
        check(web, false, true, "Black Phone 2", "2025 · WEB-DL · 4K · SDR · DDP5.1 · Atmos · H265");
        check(hybrid, false, true, "Black Phone 2", "2025 · Hybrid · 4K · HDR · DDP5.1 · Atmos · H265");
        check(hybrid + ".mkv", true, false, "Black Phone 2", "2025 · Hybrid · 4K · HDR · DDP5.1 · Atmos · H265");
        check("F1.The.Movie.2025.Hybrid.2160p.TrueHD.Atmos.7.1-CiNEPHiLES", false, true,
                "F1 The Movie", "2025 · Hybrid · 4K · TrueHD 7.1 · Atmos");
        check("F1.The.Movie.2025.Hybrid.2160p.UHD.Blu-ray.Remux.DV.HDR10plus.HEVC.TrueHD.Atmos.7.1-CiNEPHiLES",
                false, true, "F1 The Movie", "2025 · Hybrid · 4K · Dolby Vision · HDR10+ · TrueHD 7.1 · Atmos · Blu-ray · REMUX · HEVC");
        check("Movie.HDR10plus.HDR10+.HDR10-Plus.TrueHD.7.1.Atmos.7.1.mkv", true, false,
                "Movie", "HDR10+ · TrueHD 7.1 · Atmos");
        check("Movie.2025.HDR10.Atmos.5.1.2.mkv", true, false, "Movie", "2025 · HDR10 · Atmos 5.1.2");
        check("Project.7.1.2025.4K.2.0.Release.mkv", true, false, "Project 7 1", "2025 · 4K");
        check("Holiday.HDR10PlusOne.2025.Atmosphere.7.1.mkv", true, false, "Holiday HDR10PlusOne", "2025");
        check("Movie.2025.AAC.2025.7.1.mkv", true, false, "Movie", "2025 · AAC");
        check("Hybrid.2007.BluRay.1080p.mkv", true, false, "Hybrid", "2007 · Blu-ray · 1080P");
        check("Series.S02E03.1080p.WEBRip.mkv", true, false, "Series · S02E03", "WEBRip · 1080P");
        check("亲友.相册_2025", false, true, "亲友.相册_2025", "");
        check("4K 电影收藏", false, true, "4K 电影收藏", "");
        check("[家人]周末.照片", false, true, "[家人]周末.照片", "");
        check("Party.S01E01.2025.zh.srt", false, false, "Party.S01E01.2025.zh.srt", "");
        check("假期录像.mp4", true, false, "假期录像", "");
        check("M.1931.1080p.mkv", true, false, "M", "1931 · 1080P");
        check("1917.2019.2160p.mkv", true, false, "1917", "2019 · 4K");
        check("Wonder.Woman.1984.(2020).2160p.mkv", true, false, "Wonder Woman 1984", "2020 · 4K");
        check("02. V.H.S.2 [2013] 1080p.mkv", true, false, "V H S 2", "2013 · 1080P");
        check("28.Years.Later.2025.2160p.mkv", true, false, "28 Years Later", "2025 · 4K");
        System.out.println("PASS catalog release titles, different versions, original names and ordinary folders");
    }
}

package dev.luma.tv;

import android.text.TextUtils;
import android.view.Gravity;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import dev.luma.tv.ui.LumaTheme;
import dev.luma.tv.ui.TvDialogs;
import dev.luma.tv.ui.TvFocusFrame;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;
import static dev.luma.tv.PosterWall.FULL;
import static dev.luma.tv.PosterWall.WRAP;

/** A detail view follows the selected playable copy, including its own progress and technical tags. */
final class PosterWallDetail {
    private final PosterWall wall;
    private final PosterWallTitle title;
    private final PosterLibrary.Item file;
    private final LumaTheme theme;

    PosterWallDetail(PosterWall wall, PosterWallTitle title, PosterLibrary.Item file) {
        this.wall = wall;
        this.title = title;
        this.file = file;
        theme = wall.theme;
    }

    void show() {
        wall.background(wall.root, title.name(), title.value("backdrop"), title.value("backdropOriginal"),
                file, title.progress.get(file.key));
        LinearLayout content = wall.column();
        // Keep the heading anchored when a version has fewer badges or no synopsis.
        content.setGravity(Gravity.TOP | Gravity.START);
        content.setPadding(wall.px(52), wall.px(32), wall.px(40), wall.px(38));
        wall.root.addView(content, new FrameLayout.LayoutParams(FULL, FULL));
        line(content, PosterWallTitle.join("   ·   ", title.series ? "剧集" : "电影", title.value("collection"),
                title.files.size() > 1 ? title.editions() : "", title.sources()), 24, 1, 0, theme.textSecondary);
        wall.titleArt(content, title.name(), title.value("logo"), 76, 124);
        String original = title.value("originalTitle");
        if (!original.equalsIgnoreCase(title.name())) line(content, original, 29, 1, 0, theme.textSecondary);
        line(content, title.facts(), 28, 1, 12, theme.textPrimary);
        LinearLayout ratings = new LinearLayout(wall.activity);
        for (String[] pair : new String[][]{{"TMDB", "tmdbRating"}, {"IMDb", "imdbRating"},
                {"烂番茄", "rottenTomatoes"}, {"Metacritic", "metacritic"}}) {
            String score = title.value(pair[1]);
            if (score.isEmpty()) continue;
            TextView badge = theme.createSpecBadge(wall.activity, pair[0] + "  " + score, false);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(WRAP, WRAP);
            lp.rightMargin = wall.px(10);
            ratings.addView(badge, lp);
        }
        if (ratings.getChildCount() > 0) {
            ratings.setPadding(0, wall.px(16), 0, 0);
            content.addView(ratings);
        }
        String overview = title.value("overview");
        if (!overview.isEmpty()) {
            TextView synopsis = wall.text(overview, 28, theme.textSecondary);
            synopsis.setMaxLines(3);
            synopsis.setLineSpacing(wall.px(4), 1f);
            synopsis.setPadding(0, wall.px(20), 0, 0);
            content.addView(synopsis, new LinearLayout.LayoutParams(wall.px(1000), WRAP));
        }
        String director = title.value("director");
        if (!director.isEmpty()) line(content, (title.series ? "主创   " : "导演   ") + director, 24, 1, 14, theme.textSecondary);
        line(content, PosterWallTitle.join("   ·   ", file.parsed.episodeBadge,
                PosterWallTitle.fileFacts(file)), 25, 2, 26, theme.textPrimary);
        line(content, file.name, 22, 1, 6, theme.textSecondary);
        LinearLayout actions = actions();
        actions.setPadding(0, wall.px(24), 0, 0);
        JSONObject row = title.progress.get(file.key);
        long resume = row == null || WatchHistory.isCompleted(row) ? 0 : row.optLong("position");
        String caption = resume > 0 ? "继续播放  " + CoreBridge.formatTime(resume) : "播放";
        TvFocusFrame play = wall.button(caption, "play", () -> wall.play(false));
        play.setPrimaryAction(true);
        actions.addView(play, wall.buttonParams());
        if (resume > 0) actions.addView(wall.button("从头播放", "restart", () -> wall.play(true)), wall.buttonParams());
        if (title.files.size() > 1)
            actions.addView(wall.button(title.series ? "选集" : "切换版本", "files", this::choose), wall.buttonParams());
        actions.addView(wall.button("影片资料", "facts", wall::openFacts), wall.buttonParams());
        actions.addView(wall.button("匹配", "match", wall::matchOptions), wall.buttonParams());
        content.addView(actions);
    }

    private void choose() {
        if (!title.series) { chooseFiles(title.files); return; }
        Map<Integer, List<PosterLibrary.Item>> seasons = new LinkedHashMap<>();
        for (PosterLibrary.Item item : title.files) {
            int season = item.parsed.seasonNumber;
            List<PosterLibrary.Item> episodes = seasons.get(season);
            if (episodes == null) { episodes = new ArrayList<>(); seasons.put(season, episodes); }
            episodes.add(item);
        }
        if (seasons.size() == 1) { chooseFiles(title.files); return; }
        List<Integer> numbers = new ArrayList<>(seasons.keySet());
        List<String> labels = new ArrayList<>();
        for (Integer number : numbers) labels.add(number == 0 ? "其他剧集 / 特别篇" : "第 " + number + " 季");
        TvDialogs.showOptions(wall.activity, title.name(), "选择季度", labels, numbers.indexOf(file.parsed.seasonNumber),
                index -> chooseFiles(seasons.get(numbers.get(index))));
    }

    private void chooseFiles(List<PosterLibrary.Item> files) {
        List<String> labels = new ArrayList<>();
        int selected = -1;
        for (int i = 0; i < files.size(); i++) {
            PosterLibrary.Item item = files.get(i);
            if (item.key.equals(file.key)) selected = i;
            String top = PosterWallTitle.join("   ·   ", item.parsed.episodeBadge, PosterWallTitle.fileFacts(item));
            labels.add(top + "\n" + PosterWallTitle.join(" / ", item.folderName, item.name));
        }
        TvDialogs.showOptions(wall.activity, title.name(), title.series ? "选择剧集" : "选择播放版本", labels, selected,
                index -> wall.selectFile(files.get(index)));
    }

    void facts() {
        LinearLayout panel = wall.column();
        panel.setPadding(wall.px(34), wall.px(12), wall.px(34), wall.px(12));
        panel.setBackgroundColor(theme.bgSecondary);
        wall.root.addView(panel, new FrameLayout.LayoutParams(FULL, FULL));
        LinearLayout heading = actions();
        heading.addView(wall.button("‹  返回影片", "return", wall::onBack), wall.buttonParams());
        heading.addView(wall.text(title.name(), 34, theme.textPrimary));
        panel.addView(heading, new LinearLayout.LayoutParams(FULL, wall.px(80)));
        ScrollView scroll = new ScrollView(wall.activity);
        scroll.setTag("facts-scroll");
        scroll.setFocusable(true);
        scroll.setScrollbarFadingEnabled(false);
        panel.addView(scroll, new LinearLayout.LayoutParams(FULL, 0, 1));
        LinearLayout body = wall.column();
        body.setPadding(wall.px(16), 0, wall.px(30), wall.px(36));
        scroll.addView(body);
        PosterWallTitle selectedAlias = title.aliasFor(file.key);
        if (selectedAlias != null && "xunlei_subtitle".equals(selectedAlias.value("matchSource"))) {
            line(body, "字幕识别片名", 32, 1, 24, theme.textPrimary);
            line(body, selectedAlias.value("matchedTitle") + "   ·   迅雷字幕", 27, 2, 12, theme.textSecondary);
        }
        String overview = title.value("overview");
        if (!overview.isEmpty()) {
            line(body, "剧情简介", 32, 1, 24, theme.textPrimary);
            line(body, overview, 27, Integer.MAX_VALUE, 12, theme.textSecondary);
        }
        String director = title.value("director");
        if (!director.isEmpty()) {
            line(body, title.series ? "主创" : "导演", 32, 1, 24, theme.textPrimary);
            line(body, director, 27, 4, 12, theme.textSecondary);
        }
        JSONArray cast = title.meta == null ? null : title.meta.optJSONArray("cast");
        if (cast != null && cast.length() > 0) {
            line(body, "演员", 32, 1, 26, theme.textPrimary);
            LinearLayout row = null;
            for (int i = 0; i < cast.length(); i++) {
                JSONObject person = cast.optJSONObject(i);
                if (person == null) continue;
                if (row == null || row.getChildCount() == 5) {
                    row = actions();
                    row.setGravity(Gravity.TOP);
                    body.addView(row);
                }
                castMember(row, person);
            }
        }
        line(body, "播放文件", 32, 1, 26, theme.textPrimary);
        line(body, file.name, 27, 4, 12, theme.textPrimary);
        line(body, PosterWallTitle.fileFacts(file), 25, 4, 10, theme.textSecondary);
        line(body, file.folderName, 24, 3, 8, theme.textSecondary);
        String textless = title.value("textlessPoster"), discUrl = title.value("disc");
        if (!textless.isEmpty() || !discUrl.isEmpty()) {
            line(body, "艺术素材", 32, 1, 26, theme.textPrimary);
            LinearLayout artRow = actions();
            artRow.setPadding(0, wall.px(12), 0, 0);
            body.addView(artRow);
            if (!textless.isEmpty()) {
                ImageView poster = wall.image(ImageView.ScaleType.FIT_CENTER);
                poster.setContentDescription("无字海报");
                artRow.addView(poster, new LinearLayout.LayoutParams(wall.px(220), wall.px(330)));
                wall.art.load(poster, textless, 540, null);
            }
            if (!discUrl.isEmpty()) {
                ImageView disc = wall.image(ImageView.ScaleType.FIT_CENTER);
                disc.setContentDescription("碟片艺术图");
                artRow.addView(disc, new LinearLayout.LayoutParams(wall.px(260), wall.px(260)));
                wall.art.load(disc, discUrl, 360, null);
            }
        }
    }

    private void castMember(LinearLayout row, JSONObject person) {
        String name = person.optString("name");
        LinearLayout personView = wall.column();
        personView.setPadding(0, wall.px(18), wall.px(18), 0);
        row.addView(personView, new LinearLayout.LayoutParams(wall.px(265), WRAP));
        FrameLayout portrait = new FrameLayout(wall.activity);
        portrait.setBackgroundColor(theme.surfaceElevated);
        TextView initial = wall.text(name.isEmpty() ? "" : name.substring(0, name.offsetByCodePoints(0, 1)), 50, theme.textSecondary);
        portrait.addView(initial, wall.center(WRAP, WRAP));
        ImageView photo = wall.image(ImageView.ScaleType.CENTER_CROP);
        portrait.addView(photo, new FrameLayout.LayoutParams(FULL, FULL));
        wall.art.load(photo, person.optString("photo"), 250, null);
        personView.addView(portrait, new LinearLayout.LayoutParams(wall.px(130), wall.px(168)));
        line(personView, name, 24, 2, 8, theme.textPrimary);
        line(personView, person.optString("role"), 21, 2, 3, theme.textSecondary);
    }

    private LinearLayout actions() {
        LinearLayout row = new LinearLayout(wall.activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setClipChildren(false);
        row.setClipToPadding(false);
        return row;
    }

    private void line(LinearLayout parent, String value, int size, int lines, int top, int color) {
        if (TextUtils.isEmpty(value)) return;
        TextView label = wall.text(value, size, color);
        label.setMaxLines(lines);
        label.setPadding(0, wall.px(top), 0, 0);
        parent.addView(label);
    }
}

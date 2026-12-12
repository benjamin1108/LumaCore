package dev.luma.tv;

import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.recyclerview.widget.RecyclerView;
import dev.luma.tv.ui.LumaTheme;
import dev.luma.tv.ui.TvFocusFrame;
import dev.luma.tv.ui.TvProgressBar;
import java.util.List;
import org.json.JSONObject;

/** History cards use the same two-row D-pad behavior as the gallery. */
final class HistoryAdapter extends RecyclerView.Adapter<HistoryAdapter.Card> {
    private static final int FULL = -1;
    private final MainActivity home;
    private final LumaTheme theme;
    private final PosterWall wall;
    private final WatchSpotlight header;
    private final List<JSONObject> rows;
    private final PosterGrid grid;
    private final Runnable updateHeader;

    HistoryAdapter(MainActivity home, LumaTheme theme, PosterWall wall, WatchSpotlight header,
                   List<JSONObject> rows, PosterGrid grid) {
        this.home = home;
        this.theme = theme;
        this.wall = wall;
        this.header = header;
        this.rows = rows;
        this.grid = grid;
        updateHeader = () -> {
            if (!grid.isShown() || !grid.hasFocus()) return;
            int index = grid.focusedIndex();
            if (index >= 0 && index < rows.size() && rows.get(index) != header.current.row)
                header.bind(resolve(index));
        };
    }

    RecentPlay resolve(int position) {
        JSONObject row = rows.get(position);
        return wall == null ? new RecentPlay(row, null, null) : wall.recent(row);
    }

    @Override public int getItemCount() { return rows.size(); }

    boolean waitingForPictures() {
        if (grid.getChildCount() == 0) return !rows.isEmpty();
        for (int i = 0; i < grid.getChildCount(); i++) {
            Card card = (Card) grid.getChildViewHolder(grid.getChildAt(i));
            if (PosterWallArtwork.get(home).loading(card.still)) return true;
        }
        return false;
    }

    @Override public Card onCreateViewHolder(ViewGroup parent, int type) {
        return new Card(new FrameLayout(home) {
            @Override protected void onMeasure(int width, int height) {
                super.onMeasure(width, MeasureSpec.makeMeasureSpec(grid.rowHeight(), MeasureSpec.EXACTLY));
            }
        });
    }

    @Override public void onBindViewHolder(Card card, int position) { card.bind(resolve(position)); }

    @Override public void onViewAttachedToWindow(Card card) { card.loadImage(); }

    @Override public void onViewRecycled(Card card) {
        card.play = null;
        card.frame.applyFocusVisuals(false, false);
        PosterWallArtwork.get(home).clear(card.still);
    }

    private int px(int design) { return LumaTheme.px(home, design); }

    final class Card extends RecyclerView.ViewHolder {
        final TvFocusFrame frame;
        final FrameLayout artwork;
        final ImageView still;
        final TextView name, status;
        final TvProgressBar progress;
        RecentPlay play;

        Card(FrameLayout cell) {
            super(cell);
            cell.setClipChildren(false);
            frame = new TvFocusFrame(home, theme, TvFocusFrame.Style.CARD, theme.cardRadiusPx);
            FrameLayout.LayoutParams card = new FrameLayout.LayoutParams(FULL, FULL);
            card.setMargins(px(12), px(13), px(12), px(13));
            cell.addView(frame, card);
            artwork = new FrameLayout(home);
            frame.addView(artwork);
            still = new ImageView(home);
            still.setScaleType(ImageView.ScaleType.CENTER_CROP);
            frame.addView(still);
            View shade = new View(home);
            shade.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{0x00060911, 0x0A060911, 0x44060911, 0xD9060911, 0xFD060911}));
            frame.addView(shade);
            LinearLayout copy = new LinearLayout(home);
            copy.setOrientation(LinearLayout.VERTICAL);
            copy.setGravity(Gravity.BOTTOM);
            copy.setPadding(px(19), px(16), px(19), px(17));
            name = line(26, theme.textPrimary);
            name.setTypeface(LumaTheme.TYPE_BOLD);
            copy.addView(name);
            status = line(20, 0xFFDADEE7);
            status.setPadding(0, px(3), 0, px(12));
            copy.addView(status);
            progress = new TvProgressBar(home, theme);
            copy.addView(progress, new LinearLayout.LayoutParams(FULL, px(5)));
            frame.addView(copy);
            frame.setFocusObserver((view, focused) -> {
                if (!focused || play == null) return;
                grid.removeCallbacks(updateHeader);
                grid.postDelayed(updateHeader, 125);
            });
            frame.setOnClickListener(v -> { if (play != null) home.launchHistoryRow(play.row, false); });
            frame.setOnLongClickListener(v -> {
                if (play != null) home.showHistoryContextMenu(play.row);
                return true;
            });
        }

        void bind(RecentPlay entry) {
            play = entry;
            frame.setTag("history:" + WatchHistory.stableKey(play.row));
            frame.setPaletteSeed(play.name);
            name.setText(PosterWallTitle.join("  ", play.name, play.episode));
            status.setText(PosterWallTitle.join("  ·  ", WatchHistory.sourceLabel(play.row), play.remaining()));
            progress.setRatio(play.fraction());
            frame.setContentDescription(name.getText() + "，" + status.getText());
            artwork.removeAllViews();
            if (play.value("backdrop").isEmpty())
                artwork.addView(new HomeArtworkView(home, theme, play.name, play.row, false));
            loadImage();
        }

        void loadImage() {
            if (play != null) PosterWallArtwork.get(home).load(still, play.value("backdrop"), 540, null);
        }

        TextView line(int size, int color) {
            TextView v = new TextView(home);
            LumaTheme.applyTextPx(v, home, size);
            v.setTextColor(color);
            v.setMaxLines(1);
            v.setEllipsize(TextUtils.TruncateAt.END);
            return v;
        }
    }
}

package dev.luma.tv;

import android.content.Context;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.LinearLayout;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import dev.luma.tv.ui.LumaTheme;

/** Two complete rows. D-pad movement is based on adapter positions, including off-screen rows. */
final class PosterGrid extends RecyclerView {
    static final int COLUMNS = 9;
    private static final int ROWS = 2;
    private final GridLayoutManager layout;
    private int rowHeight;
    private int preferredColumn = -1;
    private int lastDirection;
    private long lastStep;
    private int navigation;
    private long lastInput;

    PosterGrid(Context context) {
        super(context);
        layout = new GridLayoutManager(context, COLUMNS);
        setLayoutManager(layout);
        setOverScrollMode(OVER_SCROLL_NEVER);
        setItemAnimator(null);
        setDescendantFocusability(FOCUS_AFTER_DESCENDANTS);
        setFocusable(false);
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        rowHeight = Math.max(1, MeasureSpec.getSize(heightSpec) / ROWS);
        super.onMeasure(widthSpec, heightSpec);
    }

    int navigation() { return navigation; }
    boolean navigating() {
        return hasFocus() && android.os.SystemClock.uptimeMillis() - lastInput < 150;
    }
    int focusedIndex() {
        View tile = getFocusedChild();
        return tile == null ? NO_POSITION : getChildAdapterPosition(tile);
    }

    static int next(int position, int count, int direction, int column) {
        int row = position / COLUMNS + direction;
        if (row < 0) return NO_POSITION;  // Let Android find the filter strip.
        if (row * COLUMNS >= count) return position;
        return Math.min(row * COLUMNS + column, count - 1);
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        int key = event.getKeyCode();
        if (event.getAction() != KeyEvent.ACTION_DOWN) return super.dispatchKeyEvent(event);
        navigation++;
        lastInput = android.os.SystemClock.uptimeMillis();
        if (key != KeyEvent.KEYCODE_DPAD_DOWN && key != KeyEvent.KEYCODE_DPAD_UP) {
            preferredColumn = -1;
            return super.dispatchKeyEvent(event);
        }
        View item = getFocusedChild();
        if (item == null || getAdapter() == null) return super.dispatchKeyEvent(event);
        int position = getChildAdapterPosition(item);
        if (position == NO_POSITION || isComputingLayout()) return true;
        int dir = key == KeyEvent.KEYCODE_DPAD_DOWN ? 1 : -1;
        int count = getAdapter().getItemCount();
        if (position != count - 1 || preferredColumn < position % COLUMNS) preferredColumn = position % COLUMNS;
        int target = next(position, count, dir, preferredColumn);
        if (target == NO_POSITION) {
            preferredColumn = -1;
            return super.dispatchKeyEvent(event);
        }
        if (target == position) return true;
        // Coalesce native repeats, never discard individual taps or a direction change.
        if (event.getRepeatCount() > 0 && dir == lastDirection && event.getEventTime() - lastStep < 95) return true;
        lastStep = event.getEventTime();
        lastDirection = dir;
        // Keep the current row attached until its neighbor can take focus. Smooth scrolling
        // here lets FocusFinder see a clipped row or escape the grid during rapid repeats.
        stopScroll();
        int targetTop = item.getTop() + dir * rowHeight;
        int slot = Math.max(0, Math.min(ROWS - 1, Math.round(targetTop / (float) rowHeight)));
        int distance = targetTop - slot * rowHeight;
        if (distance != 0) scrollBy(0, distance);
        ViewHolder holder = findViewHolderForAdapterPosition(target);
        if (holder == null || !holder.itemView.requestFocus()) reveal(target, slot);
        return true;
    }

    int focusedSlot() {
        View item = getFocusedChild();
        return item != null && item.getTop() >= rowHeight / 2 ? 1 : 0;
    }

    void reveal(int position, int slot) {
        int ticket = ++navigation;
        stopScroll();
        layout.scrollToPositionWithOffset(position, position < COLUMNS ? 0 : slot * rowHeight);
        getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                getViewTreeObserver().removeOnPreDrawListener(this);
                if (ticket != navigation || !isShown()) return true;
                ViewHolder target = findViewHolderForAdapterPosition(position);
                if (target != null) target.itemView.requestFocus();
                return true;
            }
        });
    }

    /** Artwork, focus enlargement and a fixed single-line title share one measured cell. */
    final class Tile extends LinearLayout {
        Tile() {
            super(PosterGrid.this.getContext());
            setOrientation(VERTICAL);
            setGravity(Gravity.CENTER);
            setClipChildren(false);
            setClipToPadding(false);
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            int width = MeasureSpec.getSize(widthSpec);
            int reserve = LumaTheme.px(getContext(), 52);
            int gutter = LumaTheme.px(getContext(), 20);
            int posterWidth = Math.max(1, Math.min(width - gutter, (rowHeight - reserve) * 2 / 3));
            android.view.ViewGroup.LayoutParams art = getChildAt(0).getLayoutParams();
            art.width = posterWidth;
            art.height = posterWidth * 3 / 2;
            super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(rowHeight, MeasureSpec.EXACTLY));
        }
    }
}

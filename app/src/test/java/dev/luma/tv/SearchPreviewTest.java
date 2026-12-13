package dev.luma.tv;

import static org.junit.Assert.*;

import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

public final class SearchPreviewTest {
    @Test public void leftPanelKeepsColumnsAndEntersResultsFromRightEdge() {
        assertEquals(36, SearchPreview.KEYS.chars().distinct().count());
        for (int key = 0; key < 36; key++) {
            int column = key % 6;
            assertEquals(column == 0 ? key : key - 1, SearchPreview.horizontal(key, -1));
            assertEquals(column == 5 ? -1 : key + 1, SearchPreview.horizontal(key, 1));
            int next = SearchPreview.vertical(key, 1, column);
            if (key >= 30) assertEquals(36 + column / 2, next);
            assertEquals(key, SearchPreview.vertical(next, -1, column));
        }
        assertEquals(36, SearchPreview.horizontal(36, -1));
        assertEquals(-1, SearchPreview.horizontal(38, 1));
        assertEquals(34, SearchPreview.vertical(38, -1, 0));
    }

    @Test public void eraseOneCharacterIncludingSurrogatePairs() {
        assertEquals("", SearchPreview.erase(""));
        assertEquals("LLD", SearchPreview.erase("LLDR"));
        assertEquals("流浪D", SearchPreview.erase("流浪D球"));
        assertEquals("流", SearchPreview.erase("流𠮷"));
    }

    @Test public void replacingAnInputStopsItsPreviewWithoutInterruptingTheNextQuery() {
        List<SearchPreview.Choice> titles = List.of(
                new SearchPreview.Choice("a", "流浪地球", "", ""),
                new SearchPreview.Choice("b", "流浪地球 2", "", ""));
        int[] visited = {0};
        assertEquals(1, new SearchPreview(titles, "L", () -> ++visited[0] > 1).total);
        assertEquals(2, new SearchPreview(titles, "LLDQ").total);
        assertEquals("b", new SearchPreview(titles, "LLDQ2").top.get(0).key);
    }

    @Test public void previewsRankLiteralMatchesThenInitialsAndKeepSourceOrder() {
        List<SearchPreview.Choice> choices = new ArrayList<>();
        for (String title : new String[]{"流浪地球 2", "流浪地球", "去流浪地球", "流浪地球 3", "流浪地球 4",
                "流浪地球 5", "LLDQ", "重庆森林"}) choices.add(new SearchPreview.Choice(title, title, "", ""));
        SearchPreview preview = new SearchPreview(choices, "LLDQ");
        assertEquals(7, preview.total);
        assertEquals(5, preview.top.size());
        assertEquals("LLDQ", preview.top.get(0).title);
        assertEquals("流浪地球", preview.top.get(1).title);
        assertEquals("流浪地球 2", preview.top.get(2).title);
        assertEquals("流浪地球 2", new SearchPreview(choices, "流浪DQ2").top.get(0).title);
        assertEquals("重庆森林", new SearchPreview(choices, "CQSL").top.get(0).title);
        assertEquals(0, new SearchPreview(choices, "unmatched").total);
        assertEquals(8, new SearchPreview(choices, "").total);
        choices.get(0).aliases.add("Wandering Earth");
        assertEquals("流浪地球 2", new SearchPreview(choices, "wandering").top.get(0).title);
    }
}

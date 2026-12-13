package dev.luma.tv;

import static org.junit.Assert.*;
import org.junit.Test;

public final class TitleSearchTest {
    private static void finds(String query, String title) {
        assertNotEquals(query + " in " + title, TitleSearch.NONE, new TitleSearch(query).rank(title));
    }

    @Test public void initialsMixWithTitleTextAndNumbers() {
        for (String q : new String[]{"LLDQ2", "ＬｌＤｑ２", "ll dq 2", "流浪dq2", "ll地球", "ldq", "地球 2"})
            finds(q, "流浪地球 2");
        finds("z h z", "甄嬛传");
        finds("HP与mfs", "HP 与魔法石");
        finds("fczlm4zjzz", "复仇者联盟4：终局之战");
        finds("afd", "阿凡达");
    }

    @Test public void preservesChineseEnglishAndPunctuation() {
        finds("InterstELlar", "Interstellar");
        finds("星际", "星际穿越");
        finds("Spider Man", "Spider-Man");
        finds("007", "007：大战皇家赌场");
        finds(" ", "流浪地球");
        assertEquals(TitleSearch.NONE, new TitleSearch("llfq").rank("流浪地球"));
        assertEquals(TitleSearch.NONE, new TitleSearch("流浪地球").rank("流氓地球"));
    }

    @Test public void supportsCommonReadingsWithoutEnumeratingPermutations() {
        finds("cqsl", "重庆森林");
        finds("zs", "重生");
        finds("caswl", "长安三万里");
        finds("yyzs", "音乐之声");
        finds("kl", "快乐");
        finds("yh", "银行");
        finds("xd", "行动");
        finds("cqsL", "重慶森林");
    }

    @Test public void literalWinsAndWholeInitialsBeatFragments() {
        TitleSearch query = new TitleSearch("ll");
        assertTrue(query.rank("LL") < query.rank("流浪"));
        assertTrue(query.rank("流浪") < query.rank("流浪地球"));
        assertTrue(query.rank("流浪地球") < query.rank("去流浪"));
    }
}

package com.siddh.home;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class GoodWatchTest {
    @Test public void scoresLine() {
        assertEquals("IMDb 8.0    Rotten Tomatoes 83%", GoodWatch.scores(8, 83, 86));
        assertEquals("IMDb 7.4    Rotten Tomatoes audience 91%", GoodWatch.scores(7.4, 0, 91));
        assertEquals("IMDb 6.1", GoodWatch.scores(6.1, 0, 0));
        assertEquals("Rotten Tomatoes 70%", GoodWatch.scores(0, 70, 0));
        assertEquals("", GoodWatch.scores(0, 0, 0));
    }

    @Test public void tensLeadMostOften() {
        assertEquals(4, GoodWatch.weight(10), 0);
        assertEquals(2, GoodWatch.weight(9), 0);
        assertEquals(1, GoodWatch.weight(8), 0);
    }

    @Test public void repliesPlainOrStreamed() {
        assertEquals("{\"a\":1}", GoodWatch.json("{\"a\":1}"));
        assertEquals("{\"a\":2}", GoodWatch.json("event: message\ndata: {\"a\":2}\n\n"));
    }
}

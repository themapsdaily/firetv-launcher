package com.siddh.home;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** The line of facts under a title. */
public class FactsTest {
    @Test
    public void filmsAndSeries() {
        assertEquals("2024, science fiction, 2 h 47 min", Feed.facts("2024-02-27", "Science Fiction", 167, 0));
        assertEquals("2019, war and politics, 1 season", Feed.facts("2019-05-06", "War & Politics", 0, 1));
        assertEquals("2010, documentary, 2 h", Feed.facts("2010-10-07", "Documentary", 120, 0));
        assertEquals("45 min", Feed.facts("", "", 45, 0));
        assertEquals("", Feed.facts("", "", 0, 0));
    }
}

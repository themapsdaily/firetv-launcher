package com.siddh.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

/** Real matches, as ESPN reported them. */
public class InningsTest {
    private static String status(String innings, boolean test, String feed, String phase, String day) {
        return Innings.status(Innings.parse(innings), test, feed, phase, day, "IND", "SA");
    }

    /** India v South Africa, November 2025, while South Africa bat a second time: the old pill showed India's 201. */
    private static final String THIRD = "b,489,10,151.1,,0;a,201,10,83.5,,0;b,120,3,40.2,,1";

    @Test
    public void testMatchShowsWhoIsBatting() {
        List<Innings> all = Innings.parse(THIRD);
        assertFalse(Innings.batting(all).a);
        assertEquals("489 & 120/3", Innings.side(all, false));
        assertEquals("201", Innings.side(all, true));
        assertEquals("Day 3. SA lead by 408", status(THIRD, true, "489 & 120/3 (40.2 ov)", "Live", "Day 3"));
    }

    @Test
    public void secondInningsOfATest() {
        String s = "a,300,10,90.0,,0;b,50,1,14.0,,1";
        assertFalse(Innings.batting(Innings.parse(s)).a);
        assertEquals("Day 2, tea. SA trail by 250", status(s, true, "50/1 (14 ov)", "Tea", "Day 2"));
    }

    @Test
    public void fourthInningsChase() {
        String s = "b,489,10,151.1,,0;a,201,10,83.5,,0;b,260,5,78.3,d,0;a,100,6,40.0,,1";
        assertEquals("201 & 100/6", Innings.side(Innings.parse(s), true));
        assertEquals("489 & 260/5d", Innings.side(Innings.parse(s), false));
        assertEquals("Day 5. IND need 449, 4 wickets left", status(s, true, "201 & 100/6 (40 ov, target 549)", "Live", "Day 5"));
        // Without ESPN's target it comes from the totals.
        assertEquals("Day 5. IND need 449, 4 wickets left", status(s, true, "", "Live", "Day 5"));
    }

    @Test
    public void followOnIsNotAChase() {
        String s = "b,551,10,146.0,,0;a,329,10,85.5,,0;a,214,3,78.0,,1";
        assertTrue(Innings.batting(Innings.parse(s)).a);
        assertEquals("329 & 214/3", Innings.side(Innings.parse(s), true));
        assertEquals("Day 4. IND trail by 8", status(s, true, "329 & 214/3 (78 ov) (f/o)", "Live", "Day 4"));
    }

    @Test
    public void firstDay() {
        assertEquals("Day 1, stumps", status("a,81,3,29.0,,1", true, "81/3 (29 ov)", "Stumps", "Day 1"));
    }

    @Test
    public void limitedOvers() {
        assertEquals("Run rate 7.3", status("a,73,2,10.0,,1", false, "73/2 (10/20 ov)", "Live", ""));
        assertEquals("SA need 116 off 86", status("a,397,8,50.0,,0;b,282,7,35.4,,1", false,
                "282/7 (35.4/50 ov, target 398)", "Live", ""));
        assertEquals("Rain. Run rate 7.3", status("a,73,2,10.0,,1", false, "73/2 (10/20 ov)", "Rain", ""));
    }

    @Test
    public void packsAndParses() {
        assertEquals("a,307,6,135.1,d,1", Innings.parse("a,307,6,135.1,d,1").get(0).pack());
        assertTrue(Innings.parse("").isEmpty());
        assertEquals("", Innings.side(Innings.parse(""), true));
    }
}

package com.siddh.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

import org.junit.Test;

/** Which match the score chip shows, and what closing it hides. */
public class HeadlineTest {
    private static final long NOW = 1_800_000_000_000L;
    private static final Set<String> NONE = Collections.emptySet();

    private static Sports.Fixture live(String sport, String id) {
        Sports.Fixture f = new Sports.Fixture();
        f.sport = sport;
        f.id = id;
        f.state = "in";
        f.start = NOW - 3600_000L;
        return f;
    }

    private static Sports.Data data(Sports.Fixture... all) {
        return new Sports.Data(new java.util.ArrayList<>(Arrays.asList(all)), NOW);
    }

    @Test
    public void closingShowsTheNextMatch() {
        Sports.Fixture cricket = live(Sports.CRICKET, "1"), tennis = live(Sports.TENNIS, "1");
        Sports.Data d = data(cricket, tennis);
        assertSame(cricket, Sports.headline(d, NOW, NONE));
        Set<String> closed = new HashSet<>(Collections.singleton(cricket.closeKey()));
        assertSame(tennis, Sports.headline(d, NOW, closed));
        closed.add(tennis.closeKey());
        assertNull(Sports.headline(d, NOW, closed));
    }

    @Test
    public void theResultStillShows() {
        Sports.Fixture f = live(Sports.CRICKET, "1");
        Set<String> closed = Collections.singleton(f.closeKey());
        f.state = "post";
        f.rested = NOW - 60_000L;
        assertSame(f, Sports.headline(data(f), NOW, closed));
    }

    @Test
    public void playerCodes() {
        assertEquals("SWI", Sports.playerCode("Iga Swiatek"));
        assertEquals("LI", Sports.playerCode("Ann Li"));
    }
}

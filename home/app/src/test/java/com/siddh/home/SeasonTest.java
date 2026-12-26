package com.siddh.home;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** ESPN's names and times as Jolpica has them, on the 2027 calendar. */
public class SeasonTest {
    @Test public void sponsorsAreDropped() {
        assertEquals("Bahrain Grand Prix", Season.name("Gulf Air Bahrain Grand Prix"));
        assertEquals("Australian Grand Prix", Season.name("Moët & Chandon Australian Grand Prix"));
        assertEquals("Singapore Grand Prix", Season.name("Singapore Airlines Singapore Grand Prix"));
    }

    @Test public void twoWordPlacesStayWhole() {
        assertEquals("Abu Dhabi Grand Prix", Season.name("Etihad Airways Abu Dhabi Grand Prix"));
        assertEquals("Saudi Arabian Grand Prix", Season.name("STC Saudi Arabian Grand Prix"));
        assertEquals("São Paulo Grand Prix", Season.name("Heineken São Paulo Grand Prix"));
        assertEquals("Mexico City Grand Prix", Season.name("Mexico City Grand Prix"));
    }

    @Test public void sessionsAndTimes() {
        assertEquals("SprintQualifying", Season.session("SS"));
        assertEquals("Sprint", Season.session("SR"));
        assertEquals("", Season.session("Test"));
        assertEquals("15:00:00Z", Season.seconds("15:00Z"));
        assertEquals("15:00:00Z", Season.seconds("15:00:00Z"));
    }
}

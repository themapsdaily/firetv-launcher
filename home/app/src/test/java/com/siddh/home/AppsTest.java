package com.siddh.home;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class AppsTest {
    @Test
    public void dockAndNextRow() {
        assertEquals(0, Apps.place("com.amazon.firetv.youtube", "YouTube"));
        assertEquals(4, Apps.place("com.fancode.tv", "FanCode"));
        assertEquals(Home.COLS, Apps.place("com.onemainstream.sonyliv.android", "SonyLIV"));
        assertEquals(8, Apps.place("com.spotify.tv.android", "Spotify"));
        assertEquals(-1, Apps.place("com.example", "Example"));
    }

    @Test
    public void xstreamByNameWhateverItsPackage() {
        assertEquals(7, Apps.place("tv.airtel.example", "Play"));
        assertEquals(7, Apps.place("com.example.tv", "Airtel Xstream"));
    }
}

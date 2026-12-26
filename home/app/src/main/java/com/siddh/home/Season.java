package com.siddh.home;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.Calendar;

/**
 * The Formula 1 calendar, this year's and next year's, in Jolpica's shape. Jolpica publishes a new
 * season late (2027's was still empty at the end of 2026), so a year it lacks comes from ESPN.
 */
final class Season {
    private static final String JOLPICA = "https://api.jolpi.ca/ergast/f1/";
    private static final String ESPN = "https://site.api.espn.com/apis/site/v2/sports/racing/f1/scoreboard?dates=";
    /** Race names of two words: ESPN puts the sponsor in front ("Etihad Airways Abu Dhabi Grand Prix"). */
    private static final String[] TWO_WORDS = {"Saudi Arabian", "Abu Dhabi", "Mexico City", "São Paulo",
            "Las Vegas", "United States", "Emilia Romagna", "South African"};

    private Season() {}

    /** Every race of this year and the next, in order. Next year's are left out if nobody has them. */
    static JSONArray races() throws IOException, JSONException {
        int year = Calendar.getInstance().get(Calendar.YEAR);
        JSONArray out = year(year);
        try {
            JSONArray next = year(year + 1);
            for (int i = 0; i < next.length(); i++) out.put(next.getJSONObject(i));
        } catch (IOException | JSONException e) {
            android.util.Log.w("HomeSeason", (year + 1) + ": " + e.getMessage());
        }
        return out;
    }

    private static JSONArray year(int year) throws IOException, JSONException {
        JSONArray races = new JSONObject(Net.get(JOLPICA + year + ".json?limit=40", null))
                .getJSONObject("MRData").getJSONObject("RaceTable").getJSONArray("Races");
        return races.length() > 0 ? races : espn(year);
    }

    private static JSONArray espn(int year) throws IOException, JSONException {
        JSONArray out = new JSONArray();
        JSONArray events = new JSONObject(Net.get(ESPN + year, null)).optJSONArray("events");
        for (int i = 0; events != null && i < events.length(); i++) {
            JSONObject e = events.getJSONObject(i), season = e.optJSONObject("season");
            if (season == null || season.optInt("year") != year) continue;
            JSONObject r = new JSONObject().put("season", String.valueOf(year))
                    .put("round", String.valueOf(out.length() + 1)).put("raceName", name(e.optString("name")));
            JSONArray sessions = e.optJSONArray("competitions");
            for (int k = 0; sessions != null && k < sessions.length(); k++) {
                JSONObject s = sessions.getJSONObject(k), type = s.optJSONObject("type");
                String key = session(type == null ? "" : type.optString("abbreviation"));
                String[] at = s.optString("date").split("T");
                if (key.isEmpty() || at.length != 2) continue;
                JSONObject to = "Race".equals(key) ? r : new JSONObject();
                to.put("date", at[0]).put("time", seconds(at[1]));
                if (to != r) r.put(key, to);
            }
            if (!r.has("date")) continue;
            JSONObject c = e.optJSONObject("circuit"), a = c == null ? null : c.optJSONObject("address");
            r.put("Circuit", new JSONObject().put("circuitName", c == null ? "" : c.optString("fullName"))
                    .put("Location", new JSONObject().put("locality", city(a == null ? "" : a.optString("city")))
                            .put("country", a == null ? "" : a.optString("country"))));
            out.put(r);
        }
        return out;
    }

    /** "Gulf Air Bahrain Grand Prix" to "Bahrain Grand Prix". */
    static String name(String full) {
        String s = full.replaceAll("\\s*Grand Prix$", "");
        for (String two : TWO_WORDS) if (s.endsWith(two)) return two + " Grand Prix";
        return s.substring(s.lastIndexOf(' ') + 1) + " Grand Prix";
    }

    /** ESPN's session abbreviation as Jolpica's key; empty if it is something else. */
    static String session(String espn) {
        switch (espn) {
            case "FP1": return "FirstPractice";
            case "FP2": return "SecondPractice";
            case "FP3": return "ThirdPractice";
            case "SS": return "SprintQualifying";
            case "SR": return "Sprint";
            case "Qual": return "Qualifying";
            case "Race": return "Race";
            default: return "";
        }
    }

    /** "15:00Z" to "15:00:00Z". */
    static String seconds(String time) {
        return time.length() == 6 ? time.substring(0, 5) + ":00Z" : time;
    }

    /** ESPN gives the state for two American rounds. */
    private static String city(String espn) {
        return "Florida".equals(espn) ? "Miami" : "Nevada".equals(espn) ? "Las Vegas" : espn;
    }
}

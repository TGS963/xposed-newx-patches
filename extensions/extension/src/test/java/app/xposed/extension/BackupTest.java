package app.xposed.extension;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.json.JSONObject;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/** Backup files, from here and from X-Posed's extension. */
public class BackupTest {
    private static Filters.State state(FilterRules main, FilterRules work) {
        Map<String, Filters.Profile> profiles = new LinkedHashMap<>();
        profiles.put("default", new Filters.Profile("default", "Default", main));
        if (work != null) profiles.put("work", new Filters.Profile("work", "Work", work));
        return new Filters.State(profiles, work == null ? Collections.emptyMap() : Collections.singletonMap(12L, "work"),
                work == null ? "default" : "work");
    }

    /** Rules that use every filter type and option, none at its default. */
    static FilterRules full() {
        FilterRules.Builder b = new FilterRules.Builder();
        b.addLocation("Germany");
        b.addLocation("Japan");
        // X-Posed saves a place it does not know in lowercase; known ones get their name back.
        b.addLocation("atlantis");
        // Backups list countries, then regions.
        b.addLocation("South Asia");
        b.setRegionCountries("South Asia", Arrays.asList("India", "Nepal"));
        b.setCountryAction("Germany", true);
        b.setCountryAction("Japan", false);
        b.verifiedLocationsOnly = true;
        b.putAccount(44196397L, "someone");
        b.putAccount(99L, "");
        b.addName("Crypto \uD83D\uDE80");
        b.addBio("giveaway");
        b.addAffiliation("acme");
        b.addLink("example.com");
        b.addLabel("parody");
        b.addLabel("government");
        b.addLanguage("de");
        b.setMinFollowing(5000);
        b.setMinPosts(100000);
        b.setMinHandleDigits(5);
        b.setMinNameDigits(6);
        b.setMaxAgeDays(30);
        b.defaultAvatar = b.warnedAccounts = b.bioMatchesLocation = b.linksMatchLocation = true;
        b.addAlwaysShow("xaitax");
        b.alwaysShowFollowing = b.highlightInLists = b.hideRelatedPosts = b.repliesOnly = true;
        b.highlight = false;
        return b.build();
    }

    private static Backup.Import read(String json) {
        return Backup.read(json, state(FilterRules.EMPTY, null), "default");
    }

    @Test
    public void everythingSurvivesExportAndImport() throws Exception {
        Map<String, Object> settings = new HashMap<>();
        settings.put(Settings.BADGE_SIZE, "large");
        settings.put(Settings.BADGE_FLAGS, false);
        settings.put(Settings.BADGE_SHARE, true);
        settings.put(Settings.DEVICE_COUNTRY, true);
        settings.put(Settings.ZERO_ENGAGEMENT, false);
        settings.put(Settings.COMMUNITY_CACHE, false);
        settings.put(Settings.HIGHLIGHT_CONTRAST, "bold");
        String json = Backup.write(state(FilterRules.EMPTY, full()), "work", settings, "2026-12-25T00:00:00.000Z");
        Backup.Import in = read("\uFEFF" + json);
        assertEquals(0, in.skipped);
        assertEquals(full().toJson(), in.filters.rules("work").toJson());
        assertEquals(FilterRules.EMPTY.toJson(), in.filters.rules("default").toJson());
        assertEquals("work", in.filters.profileFor(12));
        assertEquals("work", in.filters.editor());
        for (Map.Entry<String, Object> e : settings.entrySet()) assertEquals(e.getKey(), e.getValue(), in.settings.get(e.getKey()));
        // Settings never changed are exported with their default.
        assertEquals(true, in.settings.get(Settings.BADGE_VPN));
        assertEquals("2 filter profiles with " + full().size() + " filters\nBadge and display settings\nCommunity cache: off",
                in.describe("work"));
        assertFalse(new JSONObject(json).has("cache"));
    }

    @Test
    public void readsABackupWrittenByTheExtension() {
        Backup.Import in = read("{\"exportedAt\":\"x\",\"version\":\"5.2.0\",\"exportFormat\":\"2.5\",\"profiles\":{\"version\":1,"
                + "\"profiles\":[{\"id\":\"default\",\"name\":\"Default\",\"settings\":{\"showVpnUsers\":false,"
                + "\"countryActions\":{\"france\":\"highlight\"},\"maxAccountAgeDays\":90,\"defaultAvatar\":1},"
                + "\"filters\":{\"blockedCountries\":[\"france\"],\"blockedRegions\":[\"south asia\"],\"blockedAccounts\":[\"12\",\"x\"]}}],"
                + "\"accounts\":{\"7\":\"default\"},\"editorProfileId\":\"default\"},"
                + "\"settings\":{\"showCaptureButton\":true,\"badgeSize\":\"small\",\"debugMode\":true},\"blockedCountries\":[\"spain\"],"
                + "\"cache\":[{\"a\":1}],\"theme\":\"dark\",\"cloudCacheEnabled\":true}");
        FilterRules r = in.filters.rules("default");
        assertEquals(Arrays.asList("France", "South Asia"), r.locations);
        assertEquals(Collections.singletonMap("france", true), r.countryActions);
        assertTrue(r.warnedAccounts && r.defaultAvatar);
        assertEquals(90, r.maxAgeDays);
        assertFalse("X-Posed hides unless told otherwise", r.highlight);
        assertEquals(1, in.skipped);
        assertEquals("small", in.settings.get(Settings.BADGE_SIZE));
        assertNull("The browser's share button default doesn't apply here", in.settings.get(Settings.BADGE_SHARE));
        assertEquals(true, in.settings.get(Settings.COMMUNITY_CACHE));
    }

    @Test
    public void aBackupWithoutProfilesChangesOnlyWhatItHas() {
        Filters.State current = state(full(), null);
        Backup.Import in = Backup.read("{\"version\":\"4.2.0\",\"settings\":{\"highlightBlockedTweets\":true},"
                + "\"blockedCountries\":[\"spain\"]}", current, "default");
        FilterRules r = in.filters.rules("default");
        // Regions are a list of their own, so they stay. Choices per country belonged to the old countries.
        assertEquals(Arrays.asList("Spain", "South Asia"), r.locations);
        assertTrue(r.countryActions.isEmpty());
        assertTrue(r.highlight);
        assertEquals(full().accounts, r.accounts);
        assertEquals(full().minPosts, r.minPosts);
        assertFalse(in.allProfiles);
        assertNull(read("{\"version\":\"5.2.0\",\"settings\":{\"showFlags\":false}}").filters);
    }

    @Test
    public void namesOfFilteredAccountsAreKeptWhenTheBackupHasNone() {
        String json = "{\"version\":\"5.2.0\",\"profiles\":{\"version\":1,\"profiles\":[{\"id\":\"default\",\"name\":\"Default\","
                + "\"settings\":{},\"filters\":{\"blockedAccounts\":[\"44196397\",\"5\"]}}]}}";
        Map<Long, String> accounts = Backup.read(json, state(FilterRules.EMPTY, full()), "default").filters.rules("default").accounts;
        assertEquals("someone", accounts.get(44196397L));
        assertEquals("", accounts.get(5L));
    }

    @Test
    public void otherFilesAreRefused() {
        for (String text : new String[]{"", "hello", "[]", "{}", "{\"settings\":{\"showFlags\":true}}", "{\"version\":1}"}) {
            try {
                read(text);
                fail(text);
            } catch (IllegalArgumentException e) {
                assertTrue(e.getMessage().startsWith("This "));
            }
        }
    }
}

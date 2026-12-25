package app.xposed.extension;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Settings and filter profiles as a file, in the format of X-Posed's own backups (2.5), so a
 * backup moves between this app and the browser extension both ways. What only exists here is
 * under "android", which the extension ignores. The extension's cached accounts and theme are
 * not read. No Android classes, so it runs in unit tests.
 */
final class Backup {
    private static final String FORMAT = "2.5";
    private static final long MAX_SAFE_INTEGER = (1L << 53) - 1;

    /** On/off settings: our key, X-Posed's name, and the default. */
    private static final Object[][] SHARED = {
            {Settings.BADGE_BACKGROUND, "showBadgeBackground", true},
            {Settings.BADGE_FLAGS, "showFlags", true},
            {Settings.BADGE_DEVICES, "showDevices", true},
            {Settings.BADGE_VPN, "showVpnIndicator", true},
            {Settings.BADGE_INFO, "showInfoIcon", true},
            {Settings.DEVICE_COUNTRY, "flagFromDevice", false},
            {Settings.PROFILE_DETAILS, "profileEnrichment", true},
    };
    /**
     * On/off settings kept under "android". X-Posed has a share button too, but it is on by
     * default there and off here, so a browser backup doesn't decide it.
     */
    private static final Object[][] ANDROID = {
            {Settings.BADGE_SHARE, "showShareButton", false},
            {Settings.ZERO_ENGAGEMENT, "zeroEngagement", true},
    };
    private static final List<String> SIZES = Arrays.asList("small", "medium", "large");
    private static final List<String> CONTRASTS = Arrays.asList("subtle", "standard", "strong", "bold");

    /** What a backup would change. Nothing is saved until the caller applies it. */
    static final class Import {
        /** Setting keys to a Boolean or String. */
        final Map<String, Object> settings = new LinkedHashMap<>();
        /** The filter profiles to use from now on, or null when the backup has none. */
        Filters.State filters;
        /** Entries that were invalid or listed twice. */
        int skipped;
        boolean allProfiles;

        /** What the backup holds, for the question before it replaces anything. */
        String describe(String activeId) {
            List<String> parts = new ArrayList<>();
            if (filters != null) {
                int count = 0;
                if (allProfiles) for (Filters.Profile p : filters.profiles.values()) count += p.rules.size();
                else count = filters.rules(activeId).size();
                String rules = count + (count == 1 ? " filter" : " filters");
                int n = filters.size();
                parts.add(allProfiles ? n + (n == 1 ? " filter profile" : " filter profiles") + " with " + rules
                        : rules + " for the profile " + filters.name(activeId));
            }
            Object cloud = settings.get(Settings.COMMUNITY_CACHE);
            if (settings.size() > (cloud != null ? 1 : 0)) parts.add("Badge and display settings");
            if (cloud != null) parts.add("Community cache: " + (cloud.equals(true) ? "on" : "off"));
            return String.join("\n", parts);
        }
    }

    private Backup() {
    }

    /** @param settings the saved settings, by key; missing ones have their default. */
    static String write(Filters.State state, String activeId, Map<String, ?> settings, String exportedAt) {
        try {
            JSONArray profiles = new JSONArray();
            JSONObject handles = new JSONObject();
            for (Filters.Profile p : state.profiles.values()) {
                profiles.put(new JSONObject().put("id", p.id).put("name", p.name)
                        .put("settings", profileSettings(p.rules)).put("filters", profileFilters(p.rules)));
                for (Map.Entry<Long, String> e : p.rules.accounts.entrySet()) {
                    if (!e.getValue().isEmpty()) handles.put(String.valueOf(e.getKey()), e.getValue());
                }
            }
            JSONObject accounts = new JSONObject();
            for (Map.Entry<Long, String> e : state.accounts.entrySet()) accounts.put(String.valueOf(e.getKey()), e.getValue());

            // Older versions of X-Posed read the selected profile from the top level.
            JSONObject o = profileFilters(state.rules(activeId));
            JSONObject shared = profileSettings(state.rules(activeId));
            for (Object[] s : SHARED) shared.put((String) s[1], bool(settings, s));
            shared.put("badgeSize", oneOf(SIZES, settings.get(Settings.BADGE_SIZE), "medium"));
            JSONObject android = new JSONObject();
            for (Object[] s : ANDROID) android.put((String) s[1], bool(settings, s));
            android.put("highlightContrast", oneOf(CONTRASTS, settings.get(Settings.HIGHLIGHT_CONTRAST), "standard"));
            android.put("handles", handles);

            o.put("exportFormat", FORMAT);
            o.put("exportedAt", exportedAt);
            o.put("profiles", new JSONObject().put("version", 1).put("profiles", profiles).put("accounts", accounts)
                    .put("editorProfileId", state.editor()));
            o.put("settings", shared);
            o.put("cloudCacheEnabled", !Boolean.FALSE.equals(settings.get(Settings.COMMUNITY_CACHE)));
            o.put("android", android);
            return o.toString(2);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Reads a backup from here or from the extension. Throws with a message for the user when
     * the file isn't one. A backup without profiles changes the active profile, and only the
     * lists and options that it has, as in X-Posed.
     */
    static Import read(String text, Filters.State current, String activeId) {
        JSONObject o;
        try {
            o = new JSONObject(text.startsWith("\uFEFF") ? text.substring(1) : text);
        } catch (JSONException | StackOverflowError e) {
            throw new IllegalArgumentException("This file isn't an X-Posed backup.");
        }
        if (!o.has("version") && !o.has("exportFormat")) throw new IllegalArgumentException("This file isn't an X-Posed backup.");
        Import result = new Import();
        JSONObject settings = object(o, "settings"), android = object(o, "android");
        for (Object[] s : SHARED) if (settings.opt((String) s[1]) instanceof Boolean) result.settings.put((String) s[0], settings.opt((String) s[1]));
        for (Object[] s : ANDROID) if (android.opt((String) s[1]) instanceof Boolean) result.settings.put((String) s[0], android.opt((String) s[1]));
        String size = oneOf(SIZES, settings.opt("badgeSize"), null);
        if (size != null) result.settings.put(Settings.BADGE_SIZE, size);
        String contrast = oneOf(CONTRASTS, android.opt("highlightContrast"), null);
        if (contrast != null) result.settings.put(Settings.HIGHLIGHT_CONTRAST, contrast);
        if (o.opt("cloudCacheEnabled") instanceof Boolean) result.settings.put(Settings.COMMUNITY_CACHE, o.opt("cloudCacheEnabled"));

        JSONObject handles = handles(object(android, "handles"), current);
        JSONObject saved = o.optJSONObject("profiles");
        JSONArray profiles = saved == null ? null : saved.optJSONArray("profiles");
        if (profiles != null && profiles.length() > 0) {
            result.filters = readProfiles(saved, profiles, handles, result);
            result.allProfiles = true;
        } else if (hasRules(o, settings)) {
            Filters.Profile active = current.profiles.get(activeId);
            FilterRules rules = rules(active.rules, settings, o, handles, result);
            result.filters = current.withProfile(new Filters.Profile(active.id, active.name, rules));
        }
        if (result.filters == null && result.settings.isEmpty()) {
            throw new IllegalArgumentException("This backup has no settings or filters.");
        }
        return result;
    }

    /** The backup's names for account filters. X-Posed saves ids only, so names known here fill the gaps. */
    private static JSONObject handles(JSONObject saved, Filters.State current) {
        try {
            JSONObject all = new JSONObject();
            for (Filters.Profile p : current.profiles.values()) {
                for (Map.Entry<Long, String> e : p.rules.accounts.entrySet()) {
                    if (!e.getValue().isEmpty()) all.put(String.valueOf(e.getKey()), e.getValue());
                }
            }
            for (Iterator<String> it = saved.keys(); it.hasNext(); ) {
                String id = it.next();
                all.put(id, saved.optString(id, ""));
            }
            return all;
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Rebuilds the profiles in the form {@link Filters#parse} reads, which checks ids and names. */
    private static Filters.State readProfiles(JSONObject saved, JSONArray profiles, JSONObject handles, Import result) {
        FilterRules.Builder hide = new FilterRules.Builder();
        // X-Posed hides by default; new profiles here highlight.
        hide.highlight = false;
        FilterRules defaults = hide.build();
        try {
            JSONArray converted = new JSONArray();
            for (int i = 0; i < profiles.length(); i++) {
                JSONObject p = profiles.optJSONObject(i);
                if (p == null) continue;
                FilterRules rules = rules(defaults, object(p, "settings"), object(p, "filters"), handles, result);
                converted.put(new JSONObject().put("id", p.optString("id", "")).put("name", p.optString("name", ""))
                        .put("rules", new JSONObject(rules.toJson())));
            }
            Filters.State state = Filters.parse(new JSONObject().put("profiles", converted).put("accounts", object(saved, "accounts"))
                    .put("editor", saved.optString("editorProfileId", Filters.DEFAULT_ID)).toString());
            boolean hasDefault = false;
            for (int i = 0; i < converted.length(); i++) hasDefault |= Filters.DEFAULT_ID.equals(converted.optJSONObject(i).optString("id", ""));
            result.skipped += profiles.length() - (state.size() - (hasDefault ? 0 : 1));
            return state;
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    private static final String[] LISTS = {"blockedCountries", "blockedRegions", "blockedTags", "blockedBioTags", "blockedPcf",
            "blockedLanguages", "blockedAffiliations", "blockedLinks", "allowedUsers", "blockedAccounts"};
    private static final String[] OPTIONS = {"showVpnUsers", "alwaysShowFollowing", "repliesOnly", "hideRelatedPosts",
            "regionCountrySelections", "countryActions", "locationFiltersVerifiedOnly", "bioTagsMatchLocation", "linksMatchLocation",
            "minFollowing", "minPosts", "minHandleDigits", "minDisplayNameDigits", "maxAccountAgeDays", "defaultAvatar",
            "highlightBlockedTweets", "highlightInLists"};

    private static boolean hasRules(JSONObject lists, JSONObject settings) {
        for (String key : LISTS) if (lists.optJSONArray(key) != null) return true;
        for (String key : OPTIONS) if (settings.has(key)) return true;
        return false;
    }

    /** X-Posed's lists for a profile. */
    private static JSONObject profileFilters(FilterRules r) throws JSONException {
        List<String> countries = new ArrayList<>(), regions = new ArrayList<>();
        for (String location : r.locations) {
            (Countries.region(location) != null ? regions : countries).add(Countries.canonicalKey(location));
        }
        List<String> accounts = new ArrayList<>();
        for (long id : r.accounts.keySet()) accounts.add(String.valueOf(id));
        Object[] values = {countries, regions, r.names, r.bios, r.labels, r.languages, r.affiliations, r.links, r.alwaysShow, accounts};
        JSONObject o = new JSONObject();
        for (int i = 0; i < LISTS.length; i++) o.put(LISTS[i], new JSONArray((Collection<?>) values[i]));
        return o;
    }

    /** X-Posed's options for a profile. */
    private static JSONObject profileSettings(FilterRules r) throws JSONException {
        JSONObject selections = new JSONObject();
        for (Map.Entry<String, List<String>> e : r.regionCountries.entrySet()) selections.put(e.getKey(), new JSONArray(e.getValue()));
        JSONObject actions = new JSONObject();
        for (Map.Entry<String, Boolean> e : r.countryActions.entrySet()) actions.put(e.getKey(), e.getValue() ? "highlight" : "hide");
        Object[] values = {!r.warnedAccounts, r.alwaysShowFollowing, r.repliesOnly, r.hideRelatedPosts, selections, actions,
                r.verifiedLocationsOnly, r.bioMatchesLocation, r.linksMatchLocation, Math.min(r.minFollowing, MAX_SAFE_INTEGER),
                Math.min(r.minPosts, MAX_SAFE_INTEGER), r.minHandleDigits, r.minNameDigits, r.maxAgeDays, r.defaultAvatar ? 1 : 0,
                r.highlight, r.highlightInLists};
        JSONObject o = new JSONObject();
        for (int i = 0; i < OPTIONS.length; i++) o.put(OPTIONS[i], values[i]);
        return o;
    }

    /** The rules of one profile: what the backup has, and the base for what it doesn't mention. */
    private static FilterRules rules(FilterRules base, JSONObject settings, JSONObject lists, JSONObject handles, Import result) {
        JSONObject baseLists, baseSettings;
        try {
            baseLists = profileFilters(base);
            baseSettings = profileSettings(base);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
        FilterRules.Builder b = new FilterRules.Builder();
        for (String list : LISTS) {
            JSONArray array = lists.optJSONArray(list);
            if (array == null) array = baseLists.optJSONArray(list);
            for (int i = 0; i < array.length(); i++) {
                Object value = array.opt(i);
                if (!(value instanceof String) || !add(b, list, (String) value, base, handles)) result.skipped++;
            }
        }
        JSONObject selections = pick(settings, baseSettings, "regionCountrySelections");
        for (Iterator<String> it = selections.keys(); it.hasNext(); ) {
            String region = it.next();
            JSONArray countries = selections.optJSONArray(region);
            if (countries != null) b.setRegionCountries(region, strings(countries));
        }
        // Another country list doesn't inherit the choices made for the old one.
        JSONObject actions = lists.optJSONArray("blockedCountries") != null ? object(settings, "countryActions")
                : pick(settings, baseSettings, "countryActions");
        for (Iterator<String> it = actions.keys(); it.hasNext(); ) {
            String country = it.next();
            Object action = actions.opt(country);
            if ("hide".equals(action) || "highlight".equals(action)) b.setCountryAction(country, "highlight".equals(action));
        }
        b.warnedAccounts = !bool(settings, "showVpnUsers", !base.warnedAccounts);
        b.alwaysShowFollowing = bool(settings, "alwaysShowFollowing", base.alwaysShowFollowing);
        b.repliesOnly = bool(settings, "repliesOnly", base.repliesOnly);
        b.hideRelatedPosts = bool(settings, "hideRelatedPosts", base.hideRelatedPosts);
        b.verifiedLocationsOnly = bool(settings, "locationFiltersVerifiedOnly", base.verifiedLocationsOnly);
        b.bioMatchesLocation = bool(settings, "bioTagsMatchLocation", base.bioMatchesLocation);
        b.linksMatchLocation = bool(settings, "linksMatchLocation", base.linksMatchLocation);
        b.highlight = bool(settings, "highlightBlockedTweets", base.highlight);
        b.highlightInLists = bool(settings, "highlightInLists", base.highlightInLists);
        b.setMinFollowing(number(settings, "minFollowing", base.minFollowing));
        b.setMinPosts(number(settings, "minPosts", base.minPosts));
        b.setMinHandleDigits(small(settings, "minHandleDigits", base.minHandleDigits));
        b.setMinNameDigits(small(settings, "minDisplayNameDigits", base.minNameDigits));
        b.setMaxAgeDays(small(settings, "maxAccountAgeDays", base.maxAgeDays));
        b.defaultAvatar = number(settings, "defaultAvatar", base.defaultAvatar ? 1 : 0) > 0;
        return b.build();
    }

    private static boolean add(FilterRules.Builder b, String list, String value, FilterRules base, JSONObject handles) {
        switch (list) {
            case "blockedCountries":
            case "blockedRegions":
                return b.addLocation(value);
            case "blockedTags":
                return b.addName(value);
            case "blockedBioTags":
                return b.addBio(value);
            case "blockedPcf":
                return b.addLabel(value.trim().toLowerCase(Locale.ROOT));
            case "blockedLanguages":
                return b.addLanguage(value);
            case "blockedAffiliations":
                return b.addAffiliation(value);
            case "blockedLinks":
                return !b.addLink(value).isEmpty();
            case "allowedUsers":
                return b.addAlwaysShow(value);
            default:
                long id;
                try {
                    id = Long.parseLong(value.trim());
                } catch (NumberFormatException e) {
                    return false;
                }
                String known = base.accounts.get(id);
                b.putAccount(id, known != null && !known.isEmpty() ? known : handles.optString(value.trim(), ""));
                return id > 0;
        }
    }

    private static JSONObject object(JSONObject o, String key) {
        JSONObject value = o.optJSONObject(key);
        return value != null ? value : new JSONObject();
    }

    private static JSONObject pick(JSONObject first, JSONObject second, String key) {
        return first.optJSONObject(key) != null ? first.optJSONObject(key) : object(second, key);
    }

    private static List<String> strings(JSONArray array) {
        List<String> list = new ArrayList<>();
        for (int i = 0; i < array.length(); i++) if (array.opt(i) instanceof String) list.add((String) array.opt(i));
        return list;
    }

    private static boolean bool(JSONObject o, String key, boolean def) {
        Object value = o.opt(key);
        return value instanceof Boolean ? (Boolean) value : def;
    }

    private static boolean bool(Map<String, ?> settings, Object[] s) {
        Object value = settings.get((String) s[0]);
        return value instanceof Boolean ? (Boolean) value : (Boolean) s[2];
    }

    private static long number(JSONObject o, String key, long def) {
        Object value = o.opt(key);
        return value instanceof Number ? ((Number) value).longValue() : def;
    }

    private static int small(JSONObject o, String key, int def) {
        return (int) Math.max(0, Math.min(Integer.MAX_VALUE, number(o, key, def)));
    }

    private static String oneOf(List<String> allowed, Object value, String def) {
        return value instanceof String && allowed.contains(value) ? (String) value : def;
    }
}

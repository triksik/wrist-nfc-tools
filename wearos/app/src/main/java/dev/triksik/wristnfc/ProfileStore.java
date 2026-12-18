package dev.triksik.wristnfc;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Profile persistence: one SharedPreferences string holding the shared
 * JSON format from SPEC.md ({version, activeId, profiles[]}), so the
 * Wear OS and AsteroidOS apps store exactly the same shape.
 *
 * All access is synchronized on the class: the HCE service and the
 * activity run in the same process and both touch this.
 */
public final class ProfileStore {

    /** Broadcast actions the HCE service sends; the activity listens. */
    public static final String ACTION_TAP = "dev.triksik.wristnfc.TAP";
    public static final String ACTION_LEARNED = "dev.triksik.wristnfc.LEARNED";

    private static final String PREFS = "wristnfc";
    private static final String KEY_JSON = "profiles_json";
    private static final String KEY_LAST_TAP = "last_tap_ms";
    private static final String KEY_LAST_LEARNED = "last_learned_id";

    public static final class Profile {
        public String id;
        public String name;
        public String kind;
        public String value;
        public String extra;

        public Profile(String id, String name, String kind, String value, String extra) {
            this.id = id;
            this.name = name == null ? "" : name;
            this.kind = kind == null ? "text" : kind;
            this.value = value == null ? "" : value;
            this.extra = extra == null ? "" : extra;
        }

        /** Short human summary for list rows. */
        public String summary() {
            if ("custom".equals(kind)) {
                try {
                    List<String> lines = NdefCodec.decodeToLines(NdefCodec.fromHex(value));
                    return lines.isEmpty() ? "custom tag" : lines.get(0);
                } catch (RuntimeException e) {
                    return "custom tag";
                }
            }
            if ("wifi".equals(kind)) return "Wi-Fi: " + value;
            if ("vcard".equals(kind)) return "contact card";
            String v = value.replace('\n', ' ');
            return v.length() > 42 ? v.substring(0, 42) + "…" : v;
        }
    }

    private ProfileStore() { }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // ------------------------------------------------------------------
    // Load / save
    // ------------------------------------------------------------------

    public static final class Data {
        public final List<Profile> profiles = new ArrayList<Profile>();
        public String activeId = "";
    }

    public static synchronized Data load(Context ctx) {
        String json = prefs(ctx).getString(KEY_JSON, null);
        Data data = new Data();
        if (json != null) {
            try {
                JSONObject root = new JSONObject(json);
                data.activeId = root.optString("activeId", "");
                JSONArray arr = root.optJSONArray("profiles");
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject o = arr.getJSONObject(i);
                        data.profiles.add(new Profile(
                                o.optString("id", "p" + i),
                                o.optString("name", "Profile"),
                                o.optString("kind", "text"),
                                o.optString("value", ""),
                                o.optString("extra", "")));
                    }
                }
            } catch (JSONException e) {
                // Corrupt storage should not brick the app; reseed below.
                data.profiles.clear();
            }
        }
        if (data.profiles.isEmpty()) {
            data.profiles.add(new Profile("p1", "AsteroidOS", "url",
                    "https://asteroidos.org", ""));
            data.profiles.add(new Profile("p2", "Hello", "text",
                    "Hello from my watch", ""));
            data.activeId = "p1";
            save(ctx, data);
        }
        if (find(data, data.activeId) == null) {
            data.activeId = data.profiles.get(0).id;
        }
        return data;
    }

    public static synchronized void save(Context ctx, Data data) {
        try {
            JSONObject root = new JSONObject();
            root.put("version", 1);
            root.put("activeId", data.activeId);
            JSONArray arr = new JSONArray();
            for (Profile p : data.profiles) {
                JSONObject o = new JSONObject();
                o.put("id", p.id);
                o.put("name", p.name);
                o.put("kind", p.kind);
                o.put("value", p.value);
                o.put("extra", p.extra);
                arr.put(o);
            }
            root.put("profiles", arr);
            prefs(ctx).edit().putString(KEY_JSON, root.toString()).apply();
        } catch (JSONException e) {
            // org.json only throws here on impossible input; ignore.
        }
    }

    // ------------------------------------------------------------------
    // Operations
    // ------------------------------------------------------------------

    public static Profile find(Data data, String id) {
        for (Profile p : data.profiles) {
            if (p.id.equals(id)) return p;
        }
        return null;
    }

    public static synchronized Profile activeProfile(Context ctx) {
        Data data = load(ctx);
        Profile p = find(data, data.activeId);
        return p != null ? p : data.profiles.get(0);
    }

    public static synchronized void setActive(Context ctx, String id) {
        Data data = load(ctx);
        if (find(data, id) != null) {
            data.activeId = id;
            save(ctx, data);
        }
    }

    /** Add (id == null) or replace a profile; returns the stored copy. */
    public static synchronized Profile upsert(Context ctx, Profile profile) {
        Data data = load(ctx);
        if (profile.id == null || profile.id.length() == 0) {
            profile.id = "p" + System.currentTimeMillis();
            data.profiles.add(profile);
        } else {
            Profile existing = find(data, profile.id);
            if (existing == null) {
                data.profiles.add(profile);
            } else {
                existing.name = profile.name;
                existing.kind = profile.kind;
                existing.value = profile.value;
                existing.extra = profile.extra;
                profile = existing;
            }
        }
        save(ctx, data);
        return profile;
    }

    public static synchronized void delete(Context ctx, String id) {
        Data data = load(ctx);
        for (int i = 0; i < data.profiles.size(); i++) {
            if (data.profiles.get(i).id.equals(id)) {
                data.profiles.remove(i);
                break;
            }
        }
        if (data.profiles.isEmpty()) {
            // Never leave the watch with nothing to serve.
            data.profiles.add(new Profile("p1", "AsteroidOS", "url",
                    "https://asteroidos.org", ""));
        }
        if (find(data, data.activeId) == null) {
            data.activeId = data.profiles.get(0).id;
        }
        save(ctx, data);
    }

    /**
     * A message written to the watch becomes a "custom" profile named
     * "Learned tag", made active (per SPEC). Re-learning the same bytes
     * just re-activates the existing profile instead of piling up copies.
     */
    public static synchronized Profile addLearned(Context ctx, byte[] ndefMessage) {
        String hex = NdefCodec.toHex(ndefMessage);
        Data data = load(ctx);
        for (Profile p : data.profiles) {
            if ("custom".equals(p.kind) && hex.equalsIgnoreCase(p.value)) {
                data.activeId = p.id;
                save(ctx, data);
                prefs(ctx).edit().putString(KEY_LAST_LEARNED, p.id).apply();
                return p;
            }
        }
        Profile p = new Profile("p" + System.currentTimeMillis(),
                "Learned tag", "custom", hex, "");
        data.profiles.add(p);
        data.activeId = p.id;
        save(ctx, data);
        prefs(ctx).edit().putString(KEY_LAST_LEARNED, p.id).apply();
        return p;
    }

    public static synchronized String lastLearnedId(Context ctx) {
        return prefs(ctx).getString(KEY_LAST_LEARNED, null);
    }

    public static synchronized void recordTap(Context ctx) {
        prefs(ctx).edit().putLong(KEY_LAST_TAP, System.currentTimeMillis()).apply();
    }

    public static synchronized long lastTapMs(Context ctx) {
        return prefs(ctx).getLong(KEY_LAST_TAP, 0);
    }

    /**
     * The NDEF message the watch should currently serve. If the active
     * profile somehow does not encode, fall back to a plain text record
     * rather than serving nothing — a tap should always answer.
     */
    public static synchronized byte[] activeMessage(Context ctx) {
        Profile p = activeProfile(ctx);
        try {
            return NdefCodec.encodeProfile(p.kind, p.value, p.extra);
        } catch (RuntimeException e) {
            return NdefCodec.encodeProfile("text", "Wrist NFC Tools", "");
        }
    }
}

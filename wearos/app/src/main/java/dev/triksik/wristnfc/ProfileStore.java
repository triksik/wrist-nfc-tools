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
    public static final String ACTION_APDU = "dev.triksik.wristnfc.APDU";

    private static final String PREFS = "wristnfc";
    private static final String KEY_JSON = "profiles_json";
    private static final String KEY_LAST_TAP = "last_tap_ms";
    private static final String KEY_LAST_LEARNED = "last_learned_id";
    private static final String KEY_PIN_SALT = "pin_salt";
    private static final String KEY_PIN_HASH = "pin_hash";
    private static final String KEY_HISTORY = "history_json";
    private static final String KEY_DUMP_HEX = "dump_hex";
    private static final String KEY_DUMP_PAGES = "dump_pages";
    private static final String KEY_SAVED_TAGS = "saved_tags_json";
    private static final String KEY_MIFARE_KEYS = "mifare_keys";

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
            // Never leak secret/TOTP plaintext into list rows.
            if ("secret".equals(kind)) return "encrypted secret";
            if ("totp".equals(kind)) return "TOTP code"
                    + (extra.length() > 0 ? " · " + extra : "");
            if ("bt".equals(kind)) return "Bluetooth " + value;
            if ("crypto".equals(kind)) return (extra.length() > 0 ? extra : "bitcoin")
                    + " " + (value.length() > 18 ? value.substring(0, 18) + "…" : value);
            if ("fortune".equals(kind)) {
                return FunTools.fortuneLines(value).size() + " fortunes, random per tap";
            }
            if ("counter".equals(kind)) {
                return FunTools.counterText(value, FunTools.parseCount(extra));
            }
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
        boolean secret = NdefCodec.secretPayloadOf(ndefMessage) != null;
        addHistory(ctx, secret ? "Learned an encrypted secret"
                : "Learned a tag from a phone");
        data.profiles.add(p);
        data.activeId = p.id;
        save(ctx, data);
        prefs(ctx).edit().putString(KEY_LAST_LEARNED, p.id).apply();
        return p;
    }

    public static synchronized String lastLearnedId(Context ctx) {
        return prefs(ctx).getString(KEY_LAST_LEARNED, null);
    }

    /**
     * A reader tapped us. If the active profile is a counter, it has
     * just served its current count, so increment+persist for the next
     * tap (SPEC v0.2). Also logs history (profile name/kind only).
     */
    public static synchronized void recordTap(Context ctx) {
        prefs(ctx).edit().putLong(KEY_LAST_TAP, System.currentTimeMillis()).apply();
        Profile active = activeProfile(ctx);
        if ("counter".equals(active.kind)) {
            Data data = load(ctx);
            Profile p = find(data, data.activeId);
            if (p != null) {
                p.extra = Integer.toString(FunTools.parseCount(p.extra) + 1);
                save(ctx, data);
            }
        }
        addHistory(ctx, "Tap served: " + active.name + " (" + active.kind + ")");
    }

    public static synchronized long lastTapMs(Context ctx) {
        return prefs(ctx).getLong(KEY_LAST_TAP, 0);
    }

    // ------------------------------------------------------------------
    // App PIN (optional; PBKDF2 hash+salt, no recovery)
    // ------------------------------------------------------------------

    public static synchronized boolean hasPin(Context ctx) {
        return prefs(ctx).getString(KEY_PIN_HASH, null) != null;
    }

    public static synchronized void setPin(Context ctx, String pin) {
        String[] saltHash = SecretCrypto.pinHashNew(pin);
        prefs(ctx).edit()
                .putString(KEY_PIN_SALT, saltHash[0])
                .putString(KEY_PIN_HASH, saltHash[1])
                .apply();
    }

    public static synchronized void clearPin(Context ctx) {
        prefs(ctx).edit().remove(KEY_PIN_SALT).remove(KEY_PIN_HASH).apply();
    }

    public static synchronized boolean verifyPin(Context ctx, String pin) {
        return SecretCrypto.pinVerify(pin,
                prefs(ctx).getString(KEY_PIN_SALT, null),
                prefs(ctx).getString(KEY_PIN_HASH, null));
    }

    // ------------------------------------------------------------------
    // History log (newest first, capped; never secrets/passwords)
    // ------------------------------------------------------------------

    public static synchronized void addHistory(Context ctx, String event) {
        List<String> history = loadHistory(ctx);
        String entry = System.currentTimeMillis() + "|" + event;
        history = TagTools.historyAdd(history, entry);
        JSONArray arr = new JSONArray();
        for (String e : history) arr.put(e);
        prefs(ctx).edit().putString(KEY_HISTORY, arr.toString()).apply();
    }

    public static synchronized List<String> loadHistory(Context ctx) {
        List<String> history = new ArrayList<String>();
        String json = prefs(ctx).getString(KEY_HISTORY, null);
        if (json != null) {
            try {
                JSONArray arr = new JSONArray(json);
                for (int i = 0; i < arr.length(); i++) {
                    history.add(arr.optString(i, ""));
                }
            } catch (JSONException e) {
                // Corrupt history is disposable.
            }
        }
        return history;
    }

    public static synchronized void clearHistory(Context ctx) {
        prefs(ctx).edit().remove(KEY_HISTORY).apply();
    }

    // ------------------------------------------------------------------
    // Saved tag dump (for clone)
    // ------------------------------------------------------------------

    public static synchronized void saveDump(Context ctx, byte[] memory, int totalPages) {
        prefs(ctx).edit()
                .putString(KEY_DUMP_HEX, NdefCodec.toHex(memory))
                .putInt(KEY_DUMP_PAGES, totalPages)
                .apply();
    }

    /** {memory, totalPages} as Object[], or null if no dump saved. */
    public static synchronized Object[] loadDump(Context ctx) {
        String hex = prefs(ctx).getString(KEY_DUMP_HEX, null);
        int pages = prefs(ctx).getInt(KEY_DUMP_PAGES, 0);
        if (hex == null || pages <= 0) return null;
        try {
            return new Object[] { NdefCodec.fromHex(hex), pages };
        } catch (RuntimeException e) {
            return null;
        }
    }

    // ------------------------------------------------------------------
    // Saved tags library (Flipper-style)
    // ------------------------------------------------------------------

    public static final class SavedTag {
        public String id = "";
        public String name = "";
        public String type = "";      // chip guess / manual type
        public String uid = "";
        public String atqa = "";
        public String sak = "";
        public int pages = 0;
        public String ndefHex = "";
        public String dumpHex = "";
        public boolean favorite = false;

        String[] toFields() {
            return new String[] { id, name, type, uid, atqa, sak,
                    Integer.toString(pages), ndefHex, dumpHex,
                    favorite ? "1" : "0" };
        }

        static SavedTag fromFields(String[] f) {
            SavedTag tag = new SavedTag();
            tag.id = f[0]; tag.name = f[1]; tag.type = f[2]; tag.uid = f[3];
            tag.atqa = f[4]; tag.sak = f[5];
            try { tag.pages = Integer.parseInt(f[6]); }
            catch (NumberFormatException e) { tag.pages = 0; }
            tag.ndefHex = f[7]; tag.dumpHex = f[8];
            tag.favorite = "1".equals(f[9]);
            return tag;
        }

        public String summary() {
            StringBuilder sb = new StringBuilder(type);
            if (uid.length() > 0) sb.append(" · ").append(uid);
            if (pages > 0) sb.append(" · ").append(pages * 4).append(" B");
            return sb.toString();
        }
    }

    public static synchronized List<SavedTag> loadSavedTags(Context ctx) {
        List<SavedTag> tags = new ArrayList<SavedTag>();
        String json = prefs(ctx).getString(KEY_SAVED_TAGS, null);
        if (json != null) {
            try {
                JSONArray arr = new JSONArray(json);
                for (int i = 0; i < arr.length(); i++) {
                    tags.add(SavedTag.fromFields(
                            TagTools.decodeSavedTag(arr.optString(i, ""))));
                }
            } catch (JSONException e) {
                // Disposable if corrupt.
            }
        }
        return tags;
    }

    private static synchronized void saveSavedTags(Context ctx, List<SavedTag> tags) {
        JSONArray arr = new JSONArray();
        for (SavedTag tag : tags) arr.put(TagTools.encodeSavedTag(tag.toFields()));
        prefs(ctx).edit().putString(KEY_SAVED_TAGS, arr.toString()).apply();
    }

    public static synchronized SavedTag upsertSavedTag(Context ctx, SavedTag tag) {
        List<SavedTag> tags = loadSavedTags(ctx);
        if (tag.id == null || tag.id.length() == 0) {
            tag.id = "t" + System.currentTimeMillis();
            tags.add(tag);
        } else {
            boolean replaced = false;
            for (int i = 0; i < tags.size(); i++) {
                if (tags.get(i).id.equals(tag.id)) {
                    tags.set(i, tag);
                    replaced = true;
                    break;
                }
            }
            if (!replaced) tags.add(tag);
        }
        saveSavedTags(ctx, tags);
        return tag;
    }

    public static synchronized void deleteSavedTag(Context ctx, String id) {
        List<SavedTag> tags = loadSavedTags(ctx);
        for (int i = 0; i < tags.size(); i++) {
            if (tags.get(i).id.equals(id)) {
                tags.remove(i);
                break;
            }
        }
        saveSavedTags(ctx, tags);
    }

    // ------------------------------------------------------------------
    // Detect reader: live APDU log (in-memory, same process)
    // ------------------------------------------------------------------

    private static final List<String> APDU_LOG = new ArrayList<String>();

    public static synchronized void addApduLog(String line) {
        APDU_LOG.add(0, line);
        while (APDU_LOG.size() > 100) APDU_LOG.remove(APDU_LOG.size() - 1);
    }

    public static synchronized List<String> apduLog() {
        return new ArrayList<String>(APDU_LOG);
    }

    public static synchronized void clearApduLog() {
        APDU_LOG.clear();
    }

    // ------------------------------------------------------------------
    // Saved MIFARE keys (reused in dictionary attacks)
    // ------------------------------------------------------------------

    public static synchronized List<String> savedMifareKeys(Context ctx) {
        return TagTools.parseKeyList(prefs(ctx).getString(KEY_MIFARE_KEYS, ""));
    }

    public static synchronized void rememberMifareKeys(Context ctx, List<String> keys) {
        List<String> all = savedMifareKeys(ctx);
        for (String key : keys) {
            if (!all.contains(key)) all.add(key);
        }
        StringBuilder sb = new StringBuilder();
        for (String key : all) sb.append(key).append('\n');
        prefs(ctx).edit().putString(KEY_MIFARE_KEYS, sb.toString()).apply();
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

package com.droiddeck.keybridge;

import android.content.Context;
import android.content.SharedPreferences;
import android.view.KeyEvent;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Persists custom floating key mappings, named presets (with positions, size,
 * and opacity), button positions (per orientation), button size, and opacity.
 */
public final class FloatingKeyConfig {

    private static final String PREFS_NAME = "droiddeck_floating_keys";
    private static final String KEY_SPEC_LIST = "key_spec_list";
    private static final String KEY_BUTTON_SIZE_DP = "button_size_dp";
    private static final String KEY_OPACITY_PCT = "opacity_pct";
    private static final String KEY_JOYSTICK_MODE = "joystick_mode";
    private static final String KEY_JOYSTICK_SIZE_DP = "joystick_size_dp";
    private static final String KEY_CUSTOM_PRESETS = "custom_presets_json";

    public static final String JOYSTICK_POS_ID = "__joystick__";
    public static final int JOYSTICK_OFF = 0;
    public static final int JOYSTICK_WASD = 1;
    public static final int JOYSTICK_ARROWS = 2;

    public static final String DEFAULT_KEYS_TEXT = "a z k j";
    public static final int DEFAULT_SIZE_DP = 54;
    public static final int MIN_SIZE_DP = 38;
    public static final int MAX_SIZE_DP = 84;
    public static final int DEFAULT_JOYSTICK_SIZE_DP = 124;
    public static final int MIN_JOYSTICK_SIZE_DP = 92;
    public static final int MAX_JOYSTICK_SIZE_DP = 180;
    public static final int DEFAULT_OPACITY_PCT = 68;
    public static final int MIN_OPACITY_PCT = 20;
    public static final int MAX_OPACITY_PCT = 100;

    public static final class KeySpec {
        /** Canonical stable identifier used for saving coordinates (e.g. "a", "space", "up"). */
        public final String id;
        /** Short display label shown on the floating button. */
        public final String label;
        /** Android KeyEvent keyCode. */
        public final int keyCode;
        /** Whether physical Shift must be held while pressing this key. */
        public final boolean shift;
        /** Whether this key itself is a physical modifier key (Shift / Ctrl / Alt). */
        public final boolean isModifier;
        /** Whether DroidDeck softControl bypass meta is needed. */
        public final boolean bypassSoftControl;

        public KeySpec(String id, String label, int keyCode, boolean shift,
                       boolean isModifier, boolean bypassSoftControl) {
            this.id = id;
            this.label = label;
            this.keyCode = keyCode;
            this.shift = shift;
            this.isModifier = isModifier;
            this.bypassSoftControl = bypassSoftControl;
        }
    }

    public static final class Preset {
        public final String id;
        public final String name;
        public final String keysRaw;
        public final int sizeDp;
        public final int opacityPct;
        public final int joystickMode;
        public final int joystickSizeDp;
        public final Map<String, int[]> landPositions;
        public final Map<String, int[]> portPositions;

        public Preset(String id, String name, String keysRaw, int sizeDp, int opacityPct,
                      int joystickMode, int joystickSizeDp,
                      Map<String, int[]> landPositions, Map<String, int[]> portPositions) {
            this.id = id;
            this.name = name;
            this.keysRaw = keysRaw != null ? keysRaw : "";
            this.sizeDp = sizeDp;
            this.opacityPct = opacityPct;
            this.joystickMode = joystickMode;
            this.joystickSizeDp = joystickSizeDp;
            this.landPositions = landPositions != null ? landPositions : new HashMap<>();
            this.portPositions = portPositions != null ? portPositions : new HashMap<>();
        }
    }

    private FloatingKeyConfig() {}

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public static String getRawKeyList(Context ctx) {
        String raw = prefs(ctx).getString(KEY_SPEC_LIST, DEFAULT_KEYS_TEXT);
        if (raw == null || raw.trim().isEmpty()) {
            return DEFAULT_KEYS_TEXT;
        }
        return raw;
    }

    /**
     * Persists a non-empty key list. Empty lists are rejected (not saved).
     * Returns true if saved, false if the parsed key list is empty.
     */
    public static boolean setRawKeyList(Context ctx, String raw) {
        List<KeySpec> parsed = parseKeyList(raw);
        if (parsed.isEmpty()) {
            return false;
        }
        prefs(ctx).edit().putString(KEY_SPEC_LIST, serializeIds(parsed)).apply();
        return true;
    }

    /**
     * Persists a non-empty list of KeySpecs. Empty lists are rejected (not saved).
     */
    public static boolean saveKeys(Context ctx, List<KeySpec> keys) {
        if (keys == null || keys.isEmpty()) {
            return false;
        }
        prefs(ctx).edit().putString(KEY_SPEC_LIST, serializeIds(keys)).apply();
        return true;
    }

    /**
     * Persists active keys + joystick mode together.
     * Refuses to persist if both keys is empty and joystick is OFF.
     */
    public static boolean saveActiveLayout(Context ctx, List<KeySpec> keys, int joyMode) {
        boolean hasKeys = keys != null && !keys.isEmpty();
        boolean hasJoy = joyMode == JOYSTICK_WASD || joyMode == JOYSTICK_ARROWS;
        if (!hasKeys && !hasJoy) {
            return false;
        }
        prefs(ctx).edit()
                .putString(KEY_SPEC_LIST, hasKeys ? serializeIds(keys) : "")
                .putInt(KEY_JOYSTICK_MODE, hasJoy ? joyMode : JOYSTICK_OFF)
                .apply();
        return true;
    }

    public static List<KeySpec> loadKeys(Context ctx) {
        SharedPreferences p = prefs(ctx);
        if (!p.contains(KEY_SPEC_LIST)) {
            return parseKeyList(DEFAULT_KEYS_TEXT);
        }
        String raw = p.getString(KEY_SPEC_LIST, "");
        List<KeySpec> list = parseKeyList(raw);
        if (list.isEmpty() && getJoystickMode(ctx) == JOYSTICK_OFF) {
            return parseKeyList(DEFAULT_KEYS_TEXT);
        }
        return list;
    }

    public static String serializeIds(List<KeySpec> list) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append(' ');
            sb.append(list.get(i).id);
        }
        return sb.toString();
    }

    public static List<KeySpec> parseKeyList(String raw) {
        List<KeySpec> out = new ArrayList<>();
        if (raw == null) return out;
        // Split on whitespace, commas (ASCII & Chinese), semicolons
        String[] tokens = raw.trim().split("[\\s,，;；]+");
        Set<String> seen = new LinkedHashSet<>();
        for (String t : tokens) {
            if (t == null || t.isEmpty()) continue;
            KeySpec spec = parseToken(t);
            if (spec != null && seen.add(spec.id)) {
                out.add(spec);
            }
        }
        return out;
    }

    public static KeySpec parseToken(String rawToken) {
        if (rawToken == null) return null;
        String trimmed = rawToken.trim();
        if (trimmed.isEmpty()) return null;

        String lower = trimmed.toLowerCase(Locale.US);
        switch (lower) {
            case "space":
            case "spc":
            case "空格":
                return new KeySpec("space", "␣", KeyEvent.KEYCODE_SPACE, false, false, false);
            case "enter":
            case "ret":
            case "return":
            case "回车":
                return new KeySpec("enter", "↵", KeyEvent.KEYCODE_NUMPAD_ENTER, false, false, false);
            case "esc":
            case "escape":
                return new KeySpec("esc", "Esc", KeyEvent.KEYCODE_ESCAPE, false, false, false);
            case "tab":
                return new KeySpec("tab", "Tab", KeyEvent.KEYCODE_TAB, false, false, true);
            case "bs":
            case "backspace":
            case "bksp":
                return new KeySpec("bs", "⌫", KeyEvent.KEYCODE_DEL, false, false, true);
            case "del":
            case "delete":
                return new KeySpec("del", "Del", KeyEvent.KEYCODE_FORWARD_DEL, false, false, true);
            case "up":
            case "↑":
                return new KeySpec("up", "↑", KeyEvent.KEYCODE_DPAD_UP, false, false, false);
            case "down":
            case "↓":
                return new KeySpec("down", "↓", KeyEvent.KEYCODE_DPAD_DOWN, false, false, false);
            case "left":
            case "←":
                return new KeySpec("left", "←", KeyEvent.KEYCODE_DPAD_LEFT, false, false, false);
            case "right":
            case "→":
                return new KeySpec("right", "→", KeyEvent.KEYCODE_DPAD_RIGHT, false, false, false);
            case "home":
                return new KeySpec("home", "Home", KeyEvent.KEYCODE_MOVE_HOME, false, false, false);
            case "end":
                return new KeySpec("end", "End", KeyEvent.KEYCODE_MOVE_END, false, false, false);
            case "pgup":
            case "pageup":
                return new KeySpec("pgup", "PgUp", KeyEvent.KEYCODE_PAGE_UP, false, false, false);
            case "pgdn":
            case "pagedown":
                return new KeySpec("pgdn", "PgDn", KeyEvent.KEYCODE_PAGE_DOWN, false, false, false);
            case "shift":
            case "⇧":
                return new KeySpec("shift", "⇧", KeyEvent.KEYCODE_SHIFT_LEFT, false, true, false);
            case "ctrl":
            case "control":
                return new KeySpec("ctrl", "Ctrl", KeyEvent.KEYCODE_CTRL_LEFT, false, true, false);
            case "alt":
                return new KeySpec("alt", "Alt", KeyEvent.KEYCODE_ALT_LEFT, false, true, false);
            default:
                break;
        }

        // Function keys F1 - F12
        if (lower.startsWith("f") && lower.length() >= 2 && lower.length() <= 3) {
            try {
                int fn = Integer.parseInt(lower.substring(1));
                if (fn >= 1 && fn <= 12) {
                    return new KeySpec("f" + fn, "F" + fn, KeyEvent.KEYCODE_F1 + (fn - 1), false, false, false);
                }
            } catch (NumberFormatException ignored) {
            }
        }

        // Single printable ASCII character
        if (trimmed.length() == 1) {
            char c = trimmed.charAt(0);
            if (c >= 'A' && c <= 'Z') {
                c = Character.toLowerCase(c);
            }
            AsciiKeyMapper.KeyStroke stroke = AsciiKeyMapper.mapChar(c);
            if (stroke != null) {
                String id = String.valueOf(c);
                String label = (c >= 'a' && c <= 'z') ? id.toUpperCase(Locale.US) : id;
                return new KeySpec(id, label, stroke.keyCode, stroke.shift, false, stroke.bypassSoftControl);
            }
        }
        return null;
    }

    public static int getButtonSizeDp(Context ctx) {
        int v = prefs(ctx).getInt(KEY_BUTTON_SIZE_DP, DEFAULT_SIZE_DP);
        return Math.max(MIN_SIZE_DP, Math.min(MAX_SIZE_DP, v));
    }

    public static void setButtonSizeDp(Context ctx, int dp) {
        int clamped = Math.max(MIN_SIZE_DP, Math.min(MAX_SIZE_DP, dp));
        prefs(ctx).edit().putInt(KEY_BUTTON_SIZE_DP, clamped).apply();
    }

    public static int getOpacityPercent(Context ctx) {
        int v = prefs(ctx).getInt(KEY_OPACITY_PCT, DEFAULT_OPACITY_PCT);
        return Math.max(MIN_OPACITY_PCT, Math.min(MAX_OPACITY_PCT, v));
    }

    public static void setOpacityPercent(Context ctx, int pct) {
        int clamped = Math.max(MIN_OPACITY_PCT, Math.min(MAX_OPACITY_PCT, pct));
        prefs(ctx).edit().putInt(KEY_OPACITY_PCT, clamped).apply();
    }

    public static int getJoystickMode(Context ctx) {
        int m = prefs(ctx).getInt(KEY_JOYSTICK_MODE, JOYSTICK_OFF);
        if (m != JOYSTICK_WASD && m != JOYSTICK_ARROWS) {
            return JOYSTICK_OFF;
        }
        return m;
    }

    public static void setJoystickMode(Context ctx, int mode) {
        int valid = (mode == JOYSTICK_WASD || mode == JOYSTICK_ARROWS) ? mode : JOYSTICK_OFF;
        prefs(ctx).edit().putInt(KEY_JOYSTICK_MODE, valid).apply();
    }

    public static int getJoystickSizeDp(Context ctx) {
        int v = prefs(ctx).getInt(KEY_JOYSTICK_SIZE_DP, DEFAULT_JOYSTICK_SIZE_DP);
        return Math.max(MIN_JOYSTICK_SIZE_DP, Math.min(MAX_JOYSTICK_SIZE_DP, v));
    }

    public static void setJoystickSizeDp(Context ctx, int dp) {
        int clamped = Math.max(MIN_JOYSTICK_SIZE_DP, Math.min(MAX_JOYSTICK_SIZE_DP, dp));
        prefs(ctx).edit().putInt(KEY_JOYSTICK_SIZE_DP, clamped).apply();
    }

    public static int[] loadPosition(Context ctx, boolean isLandscape, String keyId) {
        String prefix = (isLandscape ? "pos_land_" : "pos_port_") + keyId;
        SharedPreferences p = prefs(ctx);
        if (!p.contains(prefix + "_x") || !p.contains(prefix + "_y")) {
            return null;
        }
        return new int[]{p.getInt(prefix + "_x", 0), p.getInt(prefix + "_y", 0)};
    }

    public static void savePosition(Context ctx, boolean isLandscape, String keyId, int x, int y) {
        String prefix = (isLandscape ? "pos_land_" : "pos_port_") + keyId;
        prefs(ctx).edit()
                .putInt(prefix + "_x", x)
                .putInt(prefix + "_y", y)
                .apply();
    }

    public static void resetAllPositions(Context ctx) {
        SharedPreferences p = prefs(ctx);
        SharedPreferences.Editor ed = p.edit();
        for (String key : p.getAll().keySet()) {
            if (key.startsWith("pos_land_") || key.startsWith("pos_port_")) {
                ed.remove(key);
            }
        }
        ed.apply();
    }

    // ==================== Custom Saved Presets ====================

    public static List<Preset> loadCustomPresets(Context ctx) {
        List<Preset> out = new ArrayList<>();
        String json = prefs(ctx).getString(KEY_CUSTOM_PRESETS, null);
        if (json == null || json.trim().isEmpty()) return out;
        try {
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String id = o.optString("id", "");
                String name = o.optString("name", "");
                String keysRaw = o.optString("keys", "");
                int joyMode = o.optInt("joyMode", JOYSTICK_OFF);
                int joySizeDp = o.optInt("joySizeDp", DEFAULT_JOYSTICK_SIZE_DP);
                List<KeySpec> parsedKeys = parseKeyList(keysRaw);
                if (id.isEmpty() || (parsedKeys.isEmpty() && joyMode == JOYSTICK_OFF)) continue;
                int sizeDp = o.optInt("sizeDp", DEFAULT_SIZE_DP);
                int opacityPct = o.optInt("opacityPct", DEFAULT_OPACITY_PCT);
                Map<String, int[]> land = parsePosMap(o.optJSONObject("landPos"));
                Map<String, int[]> port = parsePosMap(o.optJSONObject("portPos"));
                if (name.isEmpty()) {
                    name = buildAutoPresetName(parsedKeys, joyMode);
                }
                out.add(new Preset(id, name, keysRaw, sizeDp, opacityPct, joyMode, joySizeDp, land, port));
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    /**
     * Saves a custom preset containing the given keys, joystick mode/size, button size/opacity,
     * and any saved portrait/landscape coordinates.
     *
     * Returns null if both keys is empty and joystick is OFF (empty layouts cannot be saved).
     */
    public static Preset saveCustomPreset(Context ctx, String desiredName, List<KeySpec> keys, int joyMode) {
        boolean hasKeys = keys != null && !keys.isEmpty();
        boolean hasJoy = joyMode == JOYSTICK_WASD || joyMode == JOYSTICK_ARROWS;
        if (!hasKeys && !hasJoy) {
            return null;
        }
        String canonicalKeys = hasKeys ? serializeIds(keys) : "";
        int sizeDp = getButtonSizeDp(ctx);
        int opacityPct = getOpacityPercent(ctx);
        int joySizeDp = getJoystickSizeDp(ctx);

        Map<String, int[]> landPos = new HashMap<>();
        Map<String, int[]> portPos = new HashMap<>();
        if (hasKeys) {
            for (KeySpec spec : keys) {
                int[] lp = loadPosition(ctx, true, spec.id);
                if (lp != null) landPos.put(spec.id, lp);
                int[] pp = loadPosition(ctx, false, spec.id);
                if (pp != null) portPos.put(spec.id, pp);
            }
        }
        if (hasJoy) {
            int[] jlp = loadPosition(ctx, true, JOYSTICK_POS_ID);
            if (jlp != null) landPos.put(JOYSTICK_POS_ID, jlp);
            int[] jpp = loadPosition(ctx, false, JOYSTICK_POS_ID);
            if (jpp != null) portPos.put(JOYSTICK_POS_ID, jpp);
        }

        String name = (desiredName != null && !desiredName.trim().isEmpty())
                ? desiredName.trim()
                : buildAutoPresetName(hasKeys ? keys : new ArrayList<>(), joyMode);

        List<Preset> existing = loadCustomPresets(ctx);
        String id = "preset_" + System.currentTimeMillis();

        int replaceIdx = -1;
        for (int i = 0; i < existing.size(); i++) {
            if (existing.get(i).name.equals(name)) {
                replaceIdx = i;
                id = existing.get(i).id;
                break;
            }
        }

        Preset saved = new Preset(id, name, canonicalKeys, sizeDp, opacityPct,
                hasJoy ? joyMode : JOYSTICK_OFF, joySizeDp, landPos, portPos);
        if (replaceIdx >= 0) {
            existing.set(replaceIdx, saved);
        } else {
            existing.add(0, saved);
        }
        persistCustomPresets(ctx, existing);
        return saved;
    }

    public static void deleteCustomPreset(Context ctx, String presetId) {
        if (presetId == null) return;
        List<Preset> existing = loadCustomPresets(ctx);
        boolean changed = false;
        for (int i = existing.size() - 1; i >= 0; i--) {
            if (presetId.equals(existing.get(i).id)) {
                existing.remove(i);
                changed = true;
            }
        }
        if (changed) {
            persistCustomPresets(ctx, existing);
        }
    }

    /**
     * Applies a preset to active settings, restoring keys, joystick config,
     * button size, opacity, and per-orientation coordinates.
     */
    public static List<KeySpec> applyPreset(Context ctx, Preset preset) {
        if (preset == null) return loadKeys(ctx);
        List<KeySpec> keys = parseKeyList(preset.keysRaw);
        saveActiveLayout(ctx, keys, preset.joystickMode);
        setJoystickSizeDp(ctx, preset.joystickSizeDp);
        setButtonSizeDp(ctx, preset.sizeDp);
        setOpacityPercent(ctx, preset.opacityPct);
        for (Map.Entry<String, int[]> e : preset.landPositions.entrySet()) {
            int[] pt = e.getValue();
            if (pt != null && pt.length == 2) {
                savePosition(ctx, true, e.getKey(), pt[0], pt[1]);
            }
        }
        for (Map.Entry<String, int[]> e : preset.portPositions.entrySet()) {
            int[] pt = e.getValue();
            if (pt != null && pt.length == 2) {
                savePosition(ctx, false, e.getKey(), pt[0], pt[1]);
            }
        }
        return keys;
    }

    private static String buildAutoPresetName(List<KeySpec> keys, int joyMode) {
        StringBuilder sb = new StringBuilder();
        if (joyMode == JOYSTICK_WASD) {
            sb.append("摇杆WASD");
        } else if (joyMode == JOYSTICK_ARROWS) {
            sb.append("摇杆方向");
        }
        int count = Math.min(keys.size(), 4);
        if (count > 0) {
            if (sb.length() > 0) sb.append(" + ");
            for (int i = 0; i < count; i++) {
                if (i > 0) sb.append(' ');
                sb.append(keys.get(i).label);
            }
            if (keys.size() > 4) {
                sb.append(" +").append(keys.size() - 4);
            }
        }
        return sb.toString();
    }

    private static void persistCustomPresets(Context ctx, List<Preset> list) {
        JSONArray arr = new JSONArray();
        for (Preset p : list) {
            try {
                JSONObject o = new JSONObject();
                o.put("id", p.id);
                o.put("name", p.name);
                o.put("keys", p.keysRaw);
                o.put("sizeDp", p.sizeDp);
                o.put("opacityPct", p.opacityPct);
                o.put("joyMode", p.joystickMode);
                o.put("joySizeDp", p.joystickSizeDp);
                o.put("landPos", serializePosMap(p.landPositions));
                o.put("portPos", serializePosMap(p.portPositions));
                arr.put(o);
            } catch (Exception ignored) {
            }
        }
        prefs(ctx).edit().putString(KEY_CUSTOM_PRESETS, arr.toString()).apply();
    }

    private static JSONObject serializePosMap(Map<String, int[]> map) {
        JSONObject o = new JSONObject();
        if (map == null) return o;
        for (Map.Entry<String, int[]> e : map.entrySet()) {
            int[] pt = e.getValue();
            if (pt != null && pt.length == 2) {
                try {
                    JSONArray pair = new JSONArray();
                    pair.put(pt[0]);
                    pair.put(pt[1]);
                    o.put(e.getKey(), pair);
                } catch (Exception ignored) {
                }
            }
        }
        return o;
    }

    private static Map<String, int[]> parsePosMap(JSONObject o) {
        Map<String, int[]> map = new HashMap<>();
        if (o == null) return map;
        Iterator<String> it = o.keys();
        while (it.hasNext()) {
            String key = it.next();
            JSONArray pair = o.optJSONArray(key);
            if (pair != null && pair.length() >= 2) {
                map.put(key, new int[]{pair.optInt(0, 0), pair.optInt(1, 0)});
            }
        }
        return map;
    }
}

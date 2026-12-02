/*
 * Copyright (C) 2026 The AshFall Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.ashfall.parts.overlay;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Per-app M:N screen button and stick mapping profile.
 *
 * <p>Coordinates are normalized in {@code [0, 1]} so profiles stay independent
 * of display rotation or density, and map to {@code 0..10000} when committed to
 * {@code ashfall_rp5_input}.
 */
public final class TouchMapProfile {

    // Canonical Linux evdev key codes (linux/input-event-codes.h).
    public static final int KEY_BTN_A = 304;
    public static final int KEY_BTN_B = 305;
    public static final int KEY_BTN_X = 307;
    public static final int KEY_BTN_Y = 308;
    public static final int KEY_BTN_TL = 310;
    public static final int KEY_BTN_TR = 311;
    public static final int KEY_BTN_TL2 = 312;
    public static final int KEY_BTN_TR2 = 313;
    public static final int KEY_BTN_SELECT = 314;
    public static final int KEY_BTN_START = 315;
    public static final int KEY_BTN_THUMBL = 317;
    public static final int KEY_BTN_THUMBR = 318;
    public static final int KEY_BTN_DPAD_UP = 544;
    public static final int KEY_BTN_DPAD_DOWN = 545;
    public static final int KEY_BTN_DPAD_LEFT = 546;
    public static final int KEY_BTN_DPAD_RIGHT = 547;

    public static final int STICK_UNASSIGNED = -1;
    public static final int STICK_LEFT = 0;
    public static final int STICK_RIGHT = 1;

    public enum ButtonMode {
        HOLD,
        TURBO,
        SWIPE
    }

    public enum StickMode {
        PAD,
        CAMERA
    }

    /** A physical key or multi-key combo chord (1..4 Linux key codes). */
    public static final class KeyChord {
        public final int[] keys;

        public KeyChord(int... keys) {
            this.keys = keys == null ? new int[0] : Arrays.copyOf(keys, keys.length);
        }

        public String label() {
            if (keys.length == 0) {
                return "";
            }
            final StringBuilder sb = new StringBuilder();
            for (int i = 0; i < keys.length; i++) {
                if (i > 0) {
                    sb.append('+');
                }
                sb.append(keyName(keys[i]));
            }
            return sb.toString();
        }

        public boolean hasTrigger() {
            for (int k : keys) {
                if (k == KEY_BTN_TL2 || k == KEY_BTN_TR2) {
                    return true;
                }
            }
            return false;
        }

        public String toProtocolCsv() {
            final StringBuilder sb = new StringBuilder();
            for (int i = 0; i < keys.length; i++) {
                if (i > 0) {
                    sb.append(',');
                }
                sb.append(keys[i]);
            }
            return sb.toString();
        }

        public JSONArray toJson() {
            final JSONArray arr = new JSONArray();
            for (int k : keys) {
                arr.put(k);
            }
            return arr;
        }

        public static KeyChord fromJson(JSONArray arr) {
            if (arr == null || arr.length() == 0) {
                return null;
            }
            final int count = Math.min(4, arr.length());
            final int[] codes = new int[count];
            for (int i = 0; i < count; i++) {
                codes[i] = arr.optInt(i, 0);
                if (codes[i] <= 0) {
                    return null;
                }
            }
            return new KeyChord(codes);
        }
    }

    public static final class ButtonWidget {
        public int id;
        public float xNorm = 0.5f;
        public float yNorm = 0.5f;
        public float x2Norm = 0.65f;
        public float y2Norm = 0.5f;
        public int radiusDp = 28;
        public ButtonMode mode = ButtonMode.HOLD;
        public int paramMs = 100;
        public boolean passthrough;
        public int triggerThresh = 128;
        public final List<KeyChord> bindings = new ArrayList<>();

        public ButtonWidget copy(int newId) {
            final ButtonWidget w = new ButtonWidget();
            w.id = newId;
            w.xNorm = xNorm;
            w.yNorm = yNorm;
            w.x2Norm = x2Norm;
            w.y2Norm = y2Norm;
            w.radiusDp = radiusDp;
            w.mode = mode;
            w.paramMs = paramMs;
            w.passthrough = passthrough;
            w.triggerThresh = triggerThresh;
            for (KeyChord c : bindings) {
                w.bindings.add(new KeyChord(c.keys));
            }
            return w;
        }

        public String summaryLabel() {
            if (bindings.isEmpty()) {
                return "?";
            }
            if (bindings.size() == 1) {
                return bindings.get(0).label();
            }
            return bindings.get(0).label() + " +" + (bindings.size() - 1);
        }

        public boolean hasTrigger() {
            for (KeyChord c : bindings) {
                if (c.hasTrigger()) {
                    return true;
                }
            }
            return false;
        }

        public JSONObject toJson() throws JSONException {
            final JSONObject obj = new JSONObject();
            obj.put("id", id);
            obj.put("x", xNorm);
            obj.put("y", yNorm);
            obj.put("x2", x2Norm);
            obj.put("y2", y2Norm);
            obj.put("radius_dp", radiusDp);
            obj.put("mode", mode.name());
            obj.put("param_ms", paramMs);
            obj.put("passthrough", passthrough);
            obj.put("thresh", triggerThresh);
            final JSONArray arr = new JSONArray();
            for (KeyChord chord : bindings) {
                arr.put(chord.toJson());
            }
            obj.put("bindings", arr);
            return obj;
        }

        public static ButtonWidget fromJson(JSONObject obj) {
            final ButtonWidget w = new ButtonWidget();
            w.id = obj.optInt("id", 1);
            w.xNorm = clamp01((float) obj.optDouble("x", 0.5));
            w.yNorm = clamp01((float) obj.optDouble("y", 0.5));
            w.x2Norm = clamp01((float) obj.optDouble("x2", 0.65));
            w.y2Norm = clamp01((float) obj.optDouble("y2", 0.5));
            w.radiusDp = Math.max(18, Math.min(64, obj.optInt("radius_dp", 28)));
            try {
                w.mode = ButtonMode.valueOf(obj.optString("mode", ButtonMode.HOLD.name()));
            } catch (IllegalArgumentException e) {
                w.mode = ButtonMode.HOLD;
            }
            w.paramMs = Math.max(20, Math.min(2000, obj.optInt("param_ms", 100)));
            w.passthrough = obj.optBoolean("passthrough", false);
            w.triggerThresh = Math.max(10, Math.min(245, obj.optInt("thresh", 128)));
            final JSONArray arr = obj.optJSONArray("bindings");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    final KeyChord chord = KeyChord.fromJson(arr.optJSONArray(i));
                    if (chord != null) {
                        w.bindings.add(chord);
                    }
                }
            }
            return w;
        }
    }

    public static final class StickWidget {
        public int id;
        public int stickId = STICK_LEFT;
        public StickMode mode = StickMode.PAD;
        public float cxNorm = 0.22f;
        public float cyNorm = 0.68f;
        public int radiusNorm = 1100; // 400..3500 in 0..10000 space
        public int deadzonePct = 10;
        public int sensitivity = 60;
        public boolean passthrough;

        public StickWidget copy(int newId) {
            final StickWidget s = new StickWidget();
            s.id = newId;
            s.stickId = stickId;
            s.mode = mode;
            s.cxNorm = cxNorm;
            s.cyNorm = cyNorm;
            s.radiusNorm = radiusNorm;
            s.deadzonePct = deadzonePct;
            s.sensitivity = sensitivity;
            s.passthrough = passthrough;
            return s;
        }

        public JSONObject toJson() throws JSONException {
            final JSONObject obj = new JSONObject();
            obj.put("id", id);
            obj.put("stick_id", stickId);
            obj.put("mode", mode.name());
            obj.put("cx", cxNorm);
            obj.put("cy", cyNorm);
            obj.put("radius_norm", radiusNorm);
            obj.put("deadzone", deadzonePct);
            obj.put("sensitivity", sensitivity);
            obj.put("passthrough", passthrough);
            return obj;
        }

        public static StickWidget fromJson(JSONObject obj) {
            final StickWidget s = new StickWidget();
            s.id = obj.optInt("id", 1);
            s.stickId = obj.optInt("stick_id", STICK_LEFT);
            try {
                s.mode = StickMode.valueOf(obj.optString("mode", StickMode.PAD.name()));
            } catch (IllegalArgumentException e) {
                s.mode = StickMode.PAD;
            }
            s.cxNorm = clamp01((float) obj.optDouble("cx", 0.22));
            s.cyNorm = clamp01((float) obj.optDouble("cy", 0.68));
            s.radiusNorm = Math.max(400, Math.min(3500, obj.optInt("radius_norm", 1100)));
            s.deadzonePct = Math.max(0, Math.min(45, obj.optInt("deadzone", 10)));
            s.sensitivity = Math.max(10, Math.min(200, obj.optInt("sensitivity", 60)));
            s.passthrough = obj.optBoolean("passthrough", false);
            return s;
        }
    }

    public final String packageName;
    public boolean enabled = true;
    public final List<ButtonWidget> buttons = new ArrayList<>();
    public final List<StickWidget> sticks = new ArrayList<>();
    private int mNextId = 1;

    public TouchMapProfile(String packageName) {
        this.packageName = packageName;
    }

    public int allocateId() {
        return mNextId++;
    }

    public boolean isEmpty() {
        return buttons.isEmpty() && sticks.isEmpty();
    }

    public TouchMapProfile copy() {
        final TouchMapProfile out = new TouchMapProfile(packageName);
        out.enabled = enabled;
        out.mNextId = mNextId;
        for (ButtonWidget b : buttons) {
            out.buttons.add(b.copy(b.id));
        }
        for (StickWidget s : sticks) {
            out.sticks.add(s.copy(s.id));
        }
        return out;
    }

    public JSONObject toJson() throws JSONException {
        final JSONObject obj = new JSONObject();
        obj.put("package", packageName);
        obj.put("enabled", enabled);
        obj.put("next_id", mNextId);
        final JSONArray bArr = new JSONArray();
        for (ButtonWidget b : buttons) {
            bArr.put(b.toJson());
        }
        obj.put("buttons", bArr);
        final JSONArray sArr = new JSONArray();
        for (StickWidget s : sticks) {
            sArr.put(s.toJson());
        }
        obj.put("sticks", sArr);
        return obj;
    }

    public static TouchMapProfile fromJson(JSONObject obj) {
        final String pkg = obj.optString("package", "");
        if (pkg.isEmpty()) {
            return null;
        }
        final TouchMapProfile profile = new TouchMapProfile(pkg);
        profile.enabled = obj.optBoolean("enabled", true);
        int maxId = 0;
        final JSONArray bArr = obj.optJSONArray("buttons");
        if (bArr != null) {
            for (int i = 0; i < bArr.length(); i++) {
                final JSONObject item = bArr.optJSONObject(i);
                if (item != null) {
                    final ButtonWidget w = ButtonWidget.fromJson(item);
                    profile.buttons.add(w);
                    if (w.id > maxId) {
                        maxId = w.id;
                    }
                }
            }
        }
        final JSONArray sArr = obj.optJSONArray("sticks");
        if (sArr != null) {
            for (int i = 0; i < sArr.length(); i++) {
                final JSONObject item = sArr.optJSONObject(i);
                if (item != null) {
                    final StickWidget s = StickWidget.fromJson(item);
                    profile.sticks.add(s);
                    if (s.id > maxId) {
                        maxId = s.id;
                    }
                }
            }
        }
        profile.mNextId = Math.max(maxId + 1, obj.optInt("next_id", 1));
        return profile;
    }

    public static String keyName(int code) {
        switch (code) {
            case KEY_BTN_A:
                return "A";
            case KEY_BTN_B:
                return "B";
            case KEY_BTN_X:
                return "X";
            case KEY_BTN_Y:
                return "Y";
            case KEY_BTN_TL:
                return "L1";
            case KEY_BTN_TR:
                return "R1";
            case KEY_BTN_TL2:
                return "L2";
            case KEY_BTN_TR2:
                return "R2";
            case KEY_BTN_SELECT:
                return "SEL";
            case KEY_BTN_START:
                return "STA";
            case KEY_BTN_THUMBL:
                return "L3";
            case KEY_BTN_THUMBR:
                return "R3";
            case KEY_BTN_DPAD_UP:
                return "↑";
            case KEY_BTN_DPAD_DOWN:
                return "↓";
            case KEY_BTN_DPAD_LEFT:
                return "←";
            case KEY_BTN_DPAD_RIGHT:
                return "→";
            default:
                return "#" + code;
        }
    }

    private static float clamp01(float v) {
        return Math.max(0.02f, Math.min(0.98f, v));
    }
}

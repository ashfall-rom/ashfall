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

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Device-protected JSON store for per-app Screen Button Mapper profiles.
 */
public final class TouchMapStore {

    private static final String TAG = "AshFallParts";
    private static final String PREFS = "touchmap_profiles";
    private static final String KEY_PROFILES = "profiles";

    private static TouchMapStore sInstance;

    private final SharedPreferences mPreferences;
    private final Map<String, TouchMapProfile> mProfiles = new LinkedHashMap<>();
    private final List<Runnable> mListeners = new ArrayList<>();

    private TouchMapStore(Context context) {
        mPreferences = context.getApplicationContext()
                .createDeviceProtectedStorageContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        load();
    }

    public static synchronized TouchMapStore get(Context context) {
        if (sInstance == null) {
            sInstance = new TouchMapStore(context);
        }
        return sInstance;
    }

    public synchronized void addListener(Runnable listener) {
        if (listener != null && !mListeners.contains(listener)) {
            mListeners.add(listener);
        }
    }

    public synchronized void removeListener(Runnable listener) {
        mListeners.remove(listener);
    }

    public synchronized TouchMapProfile getProfile(String packageName) {
        if (packageName == null || packageName.isEmpty()) {
            return null;
        }
        final TouchMapProfile p = mProfiles.get(packageName);
        return p == null ? null : p.copy();
    }

    public synchronized TouchMapProfile getOrCreate(String packageName) {
        final TouchMapProfile existing = getProfile(packageName);
        return existing != null ? existing : new TouchMapProfile(packageName);
    }

    public synchronized List<TouchMapProfile> all() {
        final List<TouchMapProfile> list = new ArrayList<>(mProfiles.size());
        for (TouchMapProfile p : mProfiles.values()) {
            list.add(p.copy());
        }
        Collections.sort(list, (a, b) -> a.packageName.compareToIgnoreCase(b.packageName));
        return list;
    }

    public synchronized int count() {
        return mProfiles.size();
    }

    public synchronized void save(TouchMapProfile profile) {
        if (profile == null || profile.packageName == null || profile.packageName.isEmpty()) {
            return;
        }
        if (profile.isEmpty()) {
            mProfiles.remove(profile.packageName);
        } else {
            mProfiles.put(profile.packageName, profile.copy());
        }
        persist();
    }

    public synchronized void setAppEnabled(String packageName, boolean enabled) {
        if (packageName == null || packageName.isEmpty()) {
            return;
        }
        final TouchMapProfile p = mProfiles.get(packageName);
        if (p == null) {
            return;
        }
        p.enabled = enabled;
        persist();
    }

    public synchronized boolean delete(String packageName) {
        if (packageName == null || mProfiles.remove(packageName) == null) {
            return false;
        }
        persist();
        return true;
    }

    public synchronized void clearAll() {
        if (mProfiles.isEmpty()) {
            return;
        }
        mProfiles.clear();
        persist();
    }

    private void load() {
        mProfiles.clear();
        final String raw = mPreferences.getString(KEY_PROFILES, null);
        if (raw == null || raw.isEmpty()) {
            return;
        }
        try {
            final JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                final JSONObject obj = arr.optJSONObject(i);
                if (obj == null) {
                    continue;
                }
                final TouchMapProfile p = TouchMapProfile.fromJson(obj);
                if (p != null && !p.isEmpty()) {
                    mProfiles.put(p.packageName, p);
                }
            }
        } catch (JSONException e) {
            Log.w(TAG, "touchmap: profiles corrupt, ignoring", e);
        }
    }

    private void persist() {
        try {
            final JSONArray arr = new JSONArray();
            for (TouchMapProfile p : mProfiles.values()) {
                arr.put(p.toJson());
            }
            mPreferences.edit().putString(KEY_PROFILES, arr.toString()).apply();
        } catch (JSONException e) {
            Log.e(TAG, "touchmap: cannot persist profiles", e);
        }
        final List<Runnable> copy;
        synchronized (this) {
            copy = new ArrayList<>(mListeners);
        }
        for (Runnable r : copy) {
            r.run();
        }
    }
}

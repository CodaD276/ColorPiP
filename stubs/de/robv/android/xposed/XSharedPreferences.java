package de.robv.android.xposed;

import android.content.SharedPreferences;

import java.io.File;
import java.util.Map;
import java.util.Set;

public class XSharedPreferences implements SharedPreferences {
    public XSharedPreferences(String packageName, String prefFileName) {
        throw new UnsupportedOperationException("Stub");
    }

    public boolean makeWorldReadable() {
        throw new UnsupportedOperationException("Stub");
    }

    public void reload() {
        throw new UnsupportedOperationException("Stub");
    }

    public File getFile() {
        throw new UnsupportedOperationException("Stub");
    }

    @Override
    public Map<String, ?> getAll() {
        throw new UnsupportedOperationException("Stub");
    }

    @Override
    public String getString(String key, String defValue) {
        throw new UnsupportedOperationException("Stub");
    }

    @Override
    public Set<String> getStringSet(String key, Set<String> defValues) {
        throw new UnsupportedOperationException("Stub");
    }

    @Override
    public int getInt(String key, int defValue) {
        throw new UnsupportedOperationException("Stub");
    }

    @Override
    public long getLong(String key, long defValue) {
        throw new UnsupportedOperationException("Stub");
    }

    @Override
    public float getFloat(String key, float defValue) {
        throw new UnsupportedOperationException("Stub");
    }

    @Override
    public boolean getBoolean(String key, boolean defValue) {
        throw new UnsupportedOperationException("Stub");
    }

    @Override
    public boolean contains(String key) {
        throw new UnsupportedOperationException("Stub");
    }

    @Override
    public Editor edit() {
        throw new UnsupportedOperationException("Stub");
    }

    @Override
    public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener) {
        throw new UnsupportedOperationException("Stub");
    }

    @Override
    public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener) {
        throw new UnsupportedOperationException("Stub");
    }
}

package de.robv.android.xposed;

import android.content.SharedPreferences;

import java.io.File;
import java.util.Map;
import java.util.Set;

public class XSharedPreferences implements SharedPreferences {
    public static boolean readable;
    public static Map<String, ?> values = Map.of("seek_step_sec", 15);
    public XSharedPreferences(String packageName, String prefFileName) {
    }

    public boolean makeWorldReadable() {
        throw new UnsupportedOperationException("Stub");
    }

    public void reload() {
    }

    public File getFile() { return readable ? new File(System.getenv("CP_PROBES"),"ShellProbe.java") : new File("missing-prefs.xml");
    }

    @Override
    public Map<String, ?> getAll() { return values;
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
    public int getInt(String key, int defValue) { return defValue;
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
        return values.containsKey(key) ? (Boolean) values.get(key) : defValue;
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

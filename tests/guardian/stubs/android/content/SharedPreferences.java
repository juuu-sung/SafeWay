package android.content;

import java.util.HashMap;
import java.util.Map;

/** A separate, synchronous in-memory preference file for each test device. */
public final class SharedPreferences {
    private final Map<String,Object> data = new HashMap<>();
    public synchronized String getString(String k, String d) { return (String) data.getOrDefault(k, d); }
    public synchronized int getInt(String k, int d) { return (int) data.getOrDefault(k, d); }
    public synchronized long getLong(String k, long d) { return (long) data.getOrDefault(k, d); }
    public synchronized boolean getBoolean(String k, boolean d) { return (boolean) data.getOrDefault(k, d); }
    public Editor edit() { return new Editor(); }

    public final class Editor {
        private final Map<String,Object> writes = new HashMap<>();
        public Editor putString(String k, String v) { writes.put(k, v); return this; }
        public Editor putInt(String k, int v) { writes.put(k, v); return this; }
        public Editor putLong(String k, long v) { writes.put(k, v); return this; }
        public Editor putBoolean(String k, boolean v) { writes.put(k, v); return this; }
        public Editor remove(String k) { writes.put(k, null); return this; }
        public void apply() {
            synchronized (SharedPreferences.this) {
                writes.forEach((k,v) -> {
                    if (v == null) data.remove(k);
                    else data.put(k, v);
                });
            }
        }
    }
}

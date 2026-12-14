package android.content;

public final class Context {
    public static final int MODE_PRIVATE = 0;
    private final SharedPreferences prefs = new SharedPreferences();
    public SharedPreferences getSharedPreferences(String key, int mode) { return prefs; }
}

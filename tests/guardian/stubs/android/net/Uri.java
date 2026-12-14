package android.net;

public final class Uri {
    private String value;
    private Uri(String s) { value = s; }
    public static Uri parse(String s) { return new Uri(s); }
    public Uri buildUpon() { return this; }
    public Uri appendQueryParameter(String k, String v) {
        value += (value.contains("?") ? "&" : "?") + k + "=" + v;
        return this;
    }
    public Uri build() { return this; }
    @Override public String toString() { return value; }
}

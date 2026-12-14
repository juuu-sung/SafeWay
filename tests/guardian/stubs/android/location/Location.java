package android.location;

public final class Location {
    private final long time;
    public Location(long time) { this.time = time; }
    public double getLatitude() { return 37.0; }
    public double getLongitude() { return 127.0; }
    public long getTime() { return time; }
    public static void distanceBetween(double lat1, double lon1, double lat2, double lon2, float[] out) {
        out[0] = (float)(111000 * Math.hypot(lat2 - lat1, lon2 - lon1));
    }
}

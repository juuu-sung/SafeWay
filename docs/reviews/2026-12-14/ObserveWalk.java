package com.safeway.app;

import java.util.List;

/** 합성 보행 표본을 실제 WalkingNavigationEngine에 전달한다. Android 기기와 지도가 필요 없다. */
public final class ObserveWalk {
    private static WalkingNavigationEngine.Point point(double north, double east) {
        return new WalkingNavigationEngine.Point(37 + north / 111320,
                127 + east / (111320 * Math.cos(Math.toRadians(37))));
    }

    private static WalkingNavigationEngine route() {
        return new WalkingNavigationEngine(List.of(point(0, 0), point(300, 0)), List.of());
    }

    private static WalkingNavigationEngine.Progress sample(
            WalkingNavigationEngine engine, long ms, double north, double east, int accuracy) {
        WalkingNavigationEngine.Point p = point(north, east);
        return engine.update(new WalkingNavigationEngine.Fix(p.lat, p.lng, accuracy, ms), ms);
    }

    private static void replay(String id, int north, int east, boolean mixed) {
        WalkingNavigationEngine engine = route();
        int valid = 0, rejected = 0;
        long firstOff = -1, firstArrived = -1;
        for (long ms = 0; ms <= 30000; ms += 3000) {
            WalkingNavigationEngine.Progress p = sample(engine, ms, north, east, 5);
            if (p.accepted) valid++;
            if (p.offRoute && firstOff < 0) firstOff = ms;
            if (p.arrived && firstArrived < 0) firstArrived = ms;
            if (mixed && ms < 30000 && !sample(engine, ms + 1000, north, east, 80).accepted) rejected++;
        }
        System.out.printf("%s valid=%d rejected=%d firstOffMs=%d firstArrivedMs=%d%n",
                id, valid, rejected, firstOff, firstArrived);
    }

    public static void main(String[] args) {
        replay("N01", 100, 60, false);
        replay("N02", 100, 60, true);
        replay("N03", 290, 0, false);
        replay("N04", 290, 0, true);
        WalkingNavigationEngine gap = route();
        sample(gap, 0, 100, 60, 5);
        sample(gap, 3000, 100, 60, 5);
        System.out.println("N05 after120sGap.offRoute=" + sample(gap, 123000, 100, 60, 5).offRoute);
        WalkingNavigationEngine walking = route();
        int accepted = 0, off = 0;
        boolean arrived = false;
        for (int i = 0; i <= 100; i++) {
            WalkingNavigationEngine.Progress p = sample(walking, i * 3000L, i * 3, 0, 5);
            if (p.accepted) accepted++;
            if (p.offRoute) off++;
            arrived = p.arrived;
        }
        System.out.printf("N06 accepted=%d off=%d arrivedAtEnd=%s%n", accepted, off, arrived);
    }
}

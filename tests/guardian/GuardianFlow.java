package com.safeway.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.location.Location;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;

/** Uses production Java serialization, scheduling and cache code with independent device preferences. */
public final class GuardianFlow {
    private static BufferedReader reader;
    private static PrintWriter writer;
    private static int assertions;
    private static volatile boolean disconnected;

    private static synchronized JSONObject exchange(String url, JSONObject body) throws IOException {
        writer.println(new JSONObject().put("url", url).put("body", body));
        String line = reader.readLine();
        if (line == null) throw new IOException("bridge stopped");
        return new JSONObject(line);
    }

    private static final class Connection extends HttpURLConnection {
        private final ByteArrayOutputStream output = new ByteArrayOutputStream();
        private JSONObject reply;
        Connection(URL endpoint) { super(endpoint); }
        public void connect() {}
        public void disconnect() {}
        public boolean usingProxy() { return false; }
        public OutputStream getOutputStream() { return output; }
        public int getResponseCode() throws IOException {
            if (disconnected) throw new IOException("simulated offline");
            if (reply == null) reply = exchange(url.getPath(), new JSONObject(output.toString(StandardCharsets.UTF_8)));
            return reply.getInt("http");
        }
        public InputStream getInputStream() {
            return new ByteArrayInputStream(reply.getJSONObject("result").toString().getBytes(StandardCharsets.UTF_8));
        }
    }

    private static void check(boolean value, String name) {
        if (!value) throw new AssertionError(name);
        assertions++;
    }

    private static void until(BooleanSupplier ready, String name) throws Exception {
        long stop = System.nanoTime() + TimeUnit.SECONDS.toNanos(9);
        while (!ready.getAsBoolean() && System.nanoTime() < stop) Thread.sleep(20);
        check(ready.getAsBoolean(), name);
    }

    private interface Request { void invoke(PushAlertClient.Callback callback); }
    private static boolean call(Request action) throws Exception {
        CompletableFuture<Boolean> result = new CompletableFuture<>();
        action.invoke((ok, message) -> result.complete(ok));
        return result.get(4, TimeUnit.SECONDS);
    }

    private static JSONArray clock(long advance, boolean offline) throws IOException {
        return exchange("/clock", new JSONObject().put("advance", advance).put("offline", offline))
                .getJSONObject("result").getJSONArray("pushes");
    }

    private static void run() throws Exception {
        Context user = new Context(), guardian = new Context();
        SharedPreferences p = SafeWayPrefs.get(user), g = SafeWayPrefs.get(guardian);
        String server = "mock://local", token = "test-device", key = "simulated-monitor-private-key";
        check("local".equals(GuardianOutbox.configuration(p)), "unlinked");
        g.edit().putString(SafeWayPrefs.PUSH_SERVER_URL, server)
                .putString(SafeWayPrefs.DEVICE_PUSH_TOKEN, token).putString(SafeWayPrefs.MONITOR_KEY, key).apply();
        CompletableFuture<String> code = new CompletableFuture<>();
        PushAlertClient.createGuardianPairingCode(server, "test", "", "", token, key,
                (ok, result, message) -> code.complete(ok ? result.code : ""));
        String pairing = code.get(3, TimeUnit.SECONDS);
        check(pairing.length() == 6, "pairing");
        CompletableFuture<PushAlertClient.GuardianLinkResult> paired = new CompletableFuture<>();
        PushAlertClient.claimGuardianPairingCode(server, pairing, (ok, value, msg) -> paired.complete(value));
        PushAlertClient.GuardianLinkResult result = paired.get(3, TimeUnit.SECONDS);
        check(result != null && !result.linkId.isEmpty(), "paired");
        String trip = "trip-1";
        long start = System.currentTimeMillis();
        p.edit().putString(SafeWayPrefs.PUSH_SERVER_URL, server)
                .putString(SafeWayPrefs.GUARDIAN_PUSH_TOKEN, result.guardianToken)
                .putString(SafeWayPrefs.GUARDIAN_LINK_ID, result.linkId)
                .putString(SafeWayPrefs.TRIP_LINK_ID, result.linkId)
                .putString(SafeWayPrefs.TRIP_ID, trip).putBoolean(SafeWayPrefs.RETURNING, true)
                .putString(SafeWayPrefs.ROUTE_DESTINATION, "test route")
                .putString(SafeWayPrefs.ROUTE_LAST_POINTS, "37,127;37.01,127")
                .putInt(SafeWayPrefs.EXPECTED_MINUTES, 20).putLong(SafeWayPrefs.START_TIME, start).apply();
        Location first = new Location(start);
        disconnected = true;
        check(!call(cb -> PushAlertClient.sendReturnStarted(user, first, cb)), "offline not accepted");
        check("waiting".equals(GuardianOutbox.result(p).optString("delivery")), "waiting");
        p.edit().putBoolean(SafeWayPrefs.GUARDIAN_SHARE_LIVE_LOCATION, false).apply();
        disconnected = false;
        GuardianOutbox.resume(p);
        until(() -> "accepted".equals(GuardianOutbox.result(p).optString("delivery")), "automatic retry");
        check(clock(0, false).length() == 2, "one pairing, one start");
        check(call(cb -> PushAlertClient.fetchLatestGuardianStatus(guardian, cb)), "fetch");
        JSONObject initial = PushAlertClient.monitor(g);
        check(initial.getString("latitude").isEmpty() && initial.getString("routeLink").isEmpty(),
                "scope rechecked before retry");
        check(call(cb -> PushAlertClient.fetchLatestGuardianStatus(guardian, cb)), "same-version refresh");
        check(PushAlertClient.monitor(g).getLong("version") == initial.getLong("version"), "cached version retained");
        check(initial.getLong("startedAt") == start && initial.optLong("acknowledgedAt") == 0, "no implicit ACK");
        check(call(cb -> PushAlertClient.confirmGuardian(g, trip, initial.getString("eventId"), cb)), "confirm");
        GuardianOutbox.refresh(p);
        until(() -> GuardianOutbox.result(p).optLong("acknowledgedAt") > 0, "confirmation reaches user");
        p.edit().putBoolean(SafeWayPrefs.GUARDIAN_SHARE_LIVE_LOCATION, true).apply();
        check(call(cb -> PushAlertClient.sendReturnLocationUpdate(user, new Location(start + 25), cb)), "live");
        check(call(cb -> PushAlertClient.sendAiDangerAlert(user, "private phrase", first, cb)), "danger");
        check(call(cb -> PushAlertClient.sendTestAlert(p, cb)), "test");
        check(call(cb -> PushAlertClient.sendRouteDeviation(user, first, 60, cb)), "deviation");
        check(call(cb -> PushAlertClient.fetchLatestGuardianStatus(guardian, cb)), "fetch after danger");
        JSONObject danger = PushAlertClient.monitor(g);
        check("danger".equals(danger.getString("status")) && danger.getLong("deviatedAt") > 0, "separate risks");
        check(!danger.toString().contains("private phrase"), "AI consent off");
        check(danger.getLong("lastFixAt") == start + 25, "older location rejected");
        check(!PushAlertClient.saveGuardianStatusToPrefs(g, initial), "stale cache rejected");
        check(!call(cb -> PushAlertClient.confirmGuardian(g, trip, initial.getString("eventId"), cb)), "stale confirm");
        long now = start + 21 * 60000;
        JSONArray sent = clock(21 * 60000, false);
        int count = sent.length();
        check(count == clock(0, false).length(), "one timeout");
        JSONObject push = sent.getJSONObject(count - 1);
        check(PushAlertClient.saveGuardianStatusToPrefs(g, push), "store data message");
        JSONObject overdue = PushAlertClient.monitor(g);
        check(GuardianProtocol.elapsedMinutes(overdue.getLong("startedAt"), now) == 21, "21 minutes elapsed");
        check(GuardianProtocol.overdue(true, overdue.optLong("expectedArrivalAt"), now), "one minute overdue");
        check(overdue.optLong("overdueAt") > 0 && "danger".equals(overdue.optString("status")), "danger preserved");
        GuardianOutbox.refresh(p);
        until(() -> "RETURN_OVERDUE".equals(GuardianOutbox.result(p).optString("type")), "user sees overdue");
        clock(0, true);
        check(call(cb -> PushAlertClient.sendReturnCompleted(user, 21, cb)), "server stored completion");
        p.edit().putBoolean(SafeWayPrefs.RETURNING, false).remove(SafeWayPrefs.START_TIME).apply();
        check("retrying".equals(GuardianOutbox.result(p).optString("delivery")), "FCM failure visible");
        clock(5000, false);
        GuardianOutbox.refresh(p);
        until(() -> "accepted".equals(GuardianOutbox.result(p).optString("delivery")), "FCM retry");
        check(call(cb -> PushAlertClient.fetchLatestGuardianStatus(guardian, cb)), "fetch completion");
        JSONObject completed = PushAlertClient.monitor(g);
        check("completed".equals(completed.getString("status")), "completed");
        check(call(cb -> PushAlertClient.confirmGuardian(g, trip, completed.getString("eventId"), cb)), "confirm complete");
        GuardianOutbox.refresh(p);
        until(() -> GuardianOutbox.result(p).optLong("acknowledgedAt") > 0, "confirmation after completion");
        clock(0, true);
        check(call(cb -> PushAlertClient.sendAiDangerAlert(user, "standalone", first, cb)), "standalone");
        String pendingId = GuardianOutbox.result(p).getString("eventId");
        for (long delta : new long[]{5000, 15000, 45000}) clock(delta, true);
        GuardianOutbox.refresh(p);
        until(() -> "failed".equals(GuardianOutbox.result(p).optString("delivery")), "server retries exhausted");
        clock(0, false);
        check(call(cb -> GuardianOutbox.retry(p, cb)), "manual retry");
        check("accepted".equals(GuardianOutbox.result(p).optString("delivery")), "manual retry accepted");
        check(pendingId.equals(GuardianOutbox.result(p).getString("eventId")), "manual retry keeps ID");
        check(call(cb -> PushAlertClient.fetchLatestGuardianStatus(guardian, cb)), "fetch standalone");
        check(PushAlertClient.monitor(g).optString("routePoints").isEmpty(), "no previous trip data");
        JSONArray history = new JSONArray(g.getString(SafeWayPrefs.GUARDIAN_ALERT_HISTORY_JSON, "[]"));
        int copies = 0;
        for (int i = 0; i < history.length(); i++) {
            if (pendingId.equals(history.getJSONObject(i).getString("eventId"))) copies++;
        }
        check(copies == 1, "manual retry does not duplicate history");
        check(GuardianProtocol.retryDelay(1) == 5000 && GuardianProtocol.retryDelay(2) == 15000
                && GuardianProtocol.retryDelay(3) == 45000 && GuardianProtocol.retryDelay(4) < 0, "client retry limits");
        check(!GuardianProtocol.transientFailure(403) && !GuardianProtocol.transientFailure(409)
                && GuardianProtocol.transientFailure(503), "transport failure categories");
        check(!GuardianProtocol.overdue(false, now - 1, now) && !GuardianProtocol.overdue(true, 0, now),
                "do not show stale or hidden deadline");
        check(call(cb -> PushAlertClient.unlinkGuardian(user, cb)), "unlink");
        check(call(cb -> PushAlertClient.fetchLatestGuardianStatus(guardian, cb)), "fetch unlink");
        check("unlinked".equals(PushAlertClient.monitor(g).getString("status")), "unlink clears state");
        check(!PushAlertClient.saveGuardianStatusToPrefs(g, completed), "delayed push after unlink");
    }

    public static void main(String[] args) throws Exception {
        Process node = new ProcessBuilder("node", "tests/guardian/bridge.cjs").redirectError(ProcessBuilder.Redirect.INHERIT).start();
        reader = node.inputReader(StandardCharsets.UTF_8);
        writer = new PrintWriter(node.outputWriter(StandardCharsets.UTF_8), true);
        int status = 0;
        try {
            URL.setURLStreamHandlerFactory(scheme -> new URLStreamHandler() {
                protected URLConnection openConnection(URL url) {
                    if (!"mock".equals(url.getProtocol())) throw new AssertionError("No external requests");
                    return new Connection(url);
                }
            });
            run();
            System.out.println("PASS: " + assertions + " offline Android-client / Node assertions");
        } catch (Throwable error) {
            error.printStackTrace();
            status = 1;
        } finally {
            writer.close();
            node.destroy();
        }
        System.exit(status);
    }
}

package com.safeway.app;

import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Durable until server acceptance. The server owns FCM retries after that point.
 * A single worker serializes commands, independent of location updates and monitor polling.
 */
final class GuardianOutbox {
    private static final ScheduledExecutorService WORKER = Executors.newSingleThreadScheduledExecutor();
    private static final AtomicBoolean checking = new AtomicBoolean();
    private static final String QUEUE = SafeWayPrefs.DELIVERY_QUEUE;
    private static final String RESULT = SafeWayPrefs.DELIVERY_RESULT;

    private GuardianOutbox() {}

    static JSONObject result(SharedPreferences p) {
        try { return new JSONObject(p.getString(RESULT, "{}")); }
        catch (JSONException badCache) { return new JSONObject(); }
    }

    private static JSONArray queue(SharedPreferences p) {
        try { return new JSONArray(p.getString(QUEUE, "[]")); }
        catch (JSONException badCache) { return new JSONArray(); }
    }

    static boolean pending(SharedPreferences p, String type) {
        JSONArray jobs = queue(p);
        for (int i = 0; i < jobs.length(); i++) {
            JSONObject job = jobs.optJSONObject(i);
            if (job != null && type.equals(job.optString("type")) && valid(p, job)
                    && System.currentTimeMillis() - job.optLong("createdAt") < GuardianProtocol.TTL) return true;
        }
        return false;
    }

    static String configuration(SharedPreferences p) {
        if (p.getString(SafeWayPrefs.GUARDIAN_PUSH_TOKEN, "").isEmpty()) return "local";
        if (p.getString(SafeWayPrefs.GUARDIAN_LINK_ID, "").isEmpty()) return "link";
        if (PushAlertClient.baseUrl(p).isEmpty()) return "setup";
        return "";
    }

    private static boolean valid(SharedPreferences p, JSONObject job) {
        if (!job.optString("link").equals(p.getString(SafeWayPrefs.GUARDIAN_LINK_ID, ""))
                || !job.optString("server").equals(PushAlertClient.baseUrl(p))) return false;
        if (job.optBoolean("standalone")) return !p.getBoolean(SafeWayPrefs.RETURNING, false);
        return job.optString("tripId").equals(p.getString(SafeWayPrefs.TRIP_ID, ""))
                && ("RETURN_COMPLETED".equals(job.optString("type")) || p.getBoolean(SafeWayPrefs.RETURNING, false));
    }

    static synchronized void enqueue(SharedPreferences p, String path, String type, JSONObject data,
                                     PushAlertClient.Callback callback) throws JSONException {
        String reason = configuration(p);
        if (reason.isEmpty() && !data.optBoolean("standalone")
                && !p.getString(SafeWayPrefs.GUARDIAN_LINK_ID, "").equals(p.getString(SafeWayPrefs.TRIP_LINK_ID, ""))) {
            reason = "changed";
        }
        String id = data.getString("eventId");
        JSONObject marker = new JSONObject().put("eventId", id).put("type", type)
                .put("tripId", data.getString("tripId")).put("createdAt", System.currentTimeMillis())
                .put("delivery", reason.isEmpty() ? "sending" : reason);
        if (!reason.isEmpty()) {
            p.edit().putString(RESULT, marker.toString()).apply();
            PushAlertClient.post(callback, false, GuardianProtocol.deliveryText(reason, 0));
            return;
        }
        JSONObject job = new JSONObject(marker.toString()).put("path", path).put("data", data)
                .put("standalone", data.optBoolean("standalone"))
                .put("server", PushAlertClient.baseUrl(p)).put("link", p.getString(SafeWayPrefs.GUARDIAN_LINK_ID, ""));
        JSONArray jobs = "RETURN_COMPLETED".equals(type) ? new JSONArray() : queue(p);
        if (find(jobs, id) >= 0 || ("AI_DANGER".equals(type) && pending(p, type))) {
            PushAlertClient.post(callback, false, "같은 알림의 전송 결과를 기다리고 있습니다.");
            return;
        }
        jobs.put(job);
        while (jobs.length() > 12) jobs.remove(0);
        p.edit().putString(QUEUE, jobs.toString()).putString(RESULT, marker.toString()).apply();
        WORKER.execute(() -> attempt(p, id, callback));
    }

    private static int find(JSONArray jobs, String id) {
        for (int i = 0; i < jobs.length(); i++) {
            JSONObject job = jobs.optJSONObject(i);
            if (job != null && id.equals(job.optString("eventId"))) return i;
        }
        return -1;
    }

    static void resume(SharedPreferences p) {
        JSONArray jobs = queue(p);
        for (int i = 0; i < jobs.length(); i++) {
            JSONObject job = jobs.optJSONObject(i);
            if (job == null) continue;
            String id = job.optString("eventId");
            WORKER.execute(() -> attempt(p, id, null));
        }
    }

    private static void attempt(SharedPreferences p, String id, PushAlertClient.Callback callback) {
        JSONArray jobs = queue(p);
        JSONObject job = jobs.optJSONObject(find(jobs, id));
        if (job == null) return;
        long now = System.currentTimeMillis();
        if (!valid(p, job) || now - job.optLong("createdAt") >= GuardianProtocol.TTL) {
            finish(p, id, null, valid(p, job) ? "expired" : "changed", callback);
            return;
        }
        if (job.optBoolean("paused")) return;
        long wait = job.optLong("nextAt") - now;
        if (wait > 0) {
            WORKER.schedule(() -> attempt(p, id, callback), wait, TimeUnit.MILLISECONDS);
            return;
        }
        try {
            JSONObject data = job.getJSONObject("data");
            PushAlertClient.applyScope(p, data);
            JSONObject response = PushAlertClient.request(job.getString("server") + job.getString("path"),
                    PushAlertClient.withLink(p, data));
            if (!id.equals(response.optString("eventId")) || !response.has("delivery")) {
                finish(p, id, null, "stale", callback);
                return;
            }
            finish(p, id, response, response.optString("delivery"), callback);
        } catch (Exception error) {
            int code = error instanceof PushAlertClient.ServerError ? ((PushAlertClient.ServerError) error).code : 0;
            String state = GuardianProtocol.transientFailure(code) ? "waiting"
                    : code == 403 ? "link" : code == 410 ? "expired" : "stale";
            finish(p, id, null, state, callback);
        }
    }

    private static synchronized void finish(SharedPreferences p, String id, JSONObject response, String state,
                                            PushAlertClient.Callback callback) {
        JSONArray jobs = queue(p);
        int index = find(jobs, id);
        if (index < 0) return; // old response after completion, new trip, or unlink
        JSONObject job = jobs.optJSONObject(index);
        if (!valid(p, job)) state = "changed";
        try {
            if ("waiting".equals(state)) {
                int failures = job.optInt("failures") + 1;
                long delay = GuardianProtocol.retryDelay(failures);
                job.put("failures", failures);
                if (delay < 0) {
                    state = "offline";
                    job.put("paused", true);
                    long expiry = job.optLong("createdAt") + GuardianProtocol.TTL;
                    WORKER.schedule(() -> attempt(p, id, null),
                            Math.max(0, expiry - System.currentTimeMillis()), TimeUnit.MILLISECONDS);
                } else {
                    job.put("nextAt", System.currentTimeMillis() + delay);
                    WORKER.schedule(() -> attempt(p, id, null), delay, TimeUnit.MILLISECONDS);
                }
            } else {
                jobs.remove(index);
            }
            SharedPreferences.Editor edit = p.edit().putString(QUEUE, jobs.toString());
            if (response != null && !"changed".equals(state)
                    && "ROUTE_DEVIATION".equals(job.optString("type"))) {
                edit.putLong(SafeWayPrefs.NAV_ALERT_TIME, System.currentTimeMillis());
            }
            JSONObject marker = result(p);
            if (id.equals(marker.optString("eventId"))) {
                if (response != null && !"changed".equals(state)) {
                    marker = response.put("createdAt", job.optLong("createdAt"));
                }
                edit.putString(RESULT, marker.put("delivery", state).toString());
            }
            edit.apply();
            boolean accepted = "accepted".equals(state) || "pending".equals(state)
                    || "retrying".equals(state) || "failed".equals(state);
            PushAlertClient.post(callback, accepted, GuardianProtocol.deliveryText(state,
                    response == null ? 0 : response.optLong("acknowledgedAt")));
        } catch (JSONException error) {
            PushAlertClient.post(callback, false, "전송 결과를 저장하지 못했습니다.");
        }
    }

    static synchronized void retry(SharedPreferences p, PushAlertClient.Callback callback) {
        JSONObject r = result(p);
        String id = r.optString("eventId");
        if ("failed".equals(r.optString("delivery"))) {
            check(p, true, callback);
            return;
        }
        JSONArray jobs = queue(p);
        JSONObject job = jobs.optJSONObject(find(jobs, id));
        if (job == null || !job.optBoolean("paused")) {
            PushAlertClient.post(callback, false, "재시도할 요청이 없습니다.");
            return;
        }
        try {
            job.put("paused", false).put("failures", 0).put("nextAt", 0);
            p.edit().putString(QUEUE, jobs.toString()).putString(RESULT, r.put("delivery", "sending").toString()).apply();
            WORKER.execute(() -> attempt(p, id, callback));
        } catch (JSONException error) {
            PushAlertClient.post(callback, false, "알림을 다시 준비하지 못했습니다.");
        }
    }

    static void refresh(SharedPreferences p) { check(p, false, null); }

    private static void check(SharedPreferences p, boolean retry, PushAlertClient.Callback callback) {
        JSONObject marker = result(p);
        if (!configuration(p).isEmpty() || !marker.has("version")) {
            PushAlertClient.post(callback, false, "보호자 연결 상태를 확인해주세요.");
            return;
        }
        if (!retry && !checking.compareAndSet(false, true)) return;
        String link = p.getString(SafeWayPrefs.GUARDIAN_LINK_ID, "");
        String server = PushAlertClient.baseUrl(p);
        PushAlertClient.EXECUTOR.execute(() -> {
            try {
                JSONObject body = new JSONObject().put("tripId", marker.getString("tripId"))
                        .put("eventId", marker.getString("eventId"));
                JSONObject response = PushAlertClient.request(server + (retry ? "/guardians/retry" : "/guardians/delivery"),
                        PushAlertClient.withLink(p, body));
                synchronized (GuardianOutbox.class) {
                    JSONObject current = result(p);
                    if (!link.equals(p.getString(SafeWayPrefs.GUARDIAN_LINK_ID, "")) ||
                            !server.equals(PushAlertClient.baseUrl(p)) || !current.has("version")
                            || !current.optString("tripId").equals(response.optString("tripId"))
                            || response.optLong("version") < current.optLong("version")) return;
                    if (response.optLong("version") != current.optLong("version")) {
                        p.edit().putString(RESULT, response.toString()).apply();
                    }
                }
                PushAlertClient.post(callback, true, GuardianProtocol.deliveryText(response.optString("delivery"),
                        response.optLong("acknowledgedAt")));
            } catch (Exception error) {
                if (error instanceof PushAlertClient.ServerError) {
                    int code = ((PushAlertClient.ServerError) error).code;
                    if (code == 410 || code == 403 || code == 409) {
                        synchronized (GuardianOutbox.class) {
                            if (marker.toString().equals(result(p).toString())) {
                                try {
                                    marker.put("delivery", code == 410 ? "expired" : code == 403 ? "link" : "stale");
                                    marker.remove("version");
                                    p.edit().putString(RESULT, marker.toString()).apply();
                                } catch (JSONException ignored) { }
                            }
                        }
                    }
                }
                PushAlertClient.post(callback, false, "알림 상태를 확인하지 못했습니다.");
            } finally {
                if (!retry) checking.set(false);
            }
        });
    }
}

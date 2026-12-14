package com.safeway.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.location.Location;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONObject;
import org.json.JSONException;
import org.json.JSONArray;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class PushAlertClient {
    interface Callback {
        void onResult(boolean sent, String message);
    }

    interface PairingCodeCallback {
        void onResult(boolean ok, PairingCodeResult result, String message);
    }

    interface GuardianLinkCallback {
        void onResult(boolean ok, GuardianLinkResult result, String message);
    }

    static final class PairingCodeResult {
        final String code;
        final long expiresAt;
        final int expiresInSeconds;

        PairingCodeResult(String code, long expiresAt, int expiresInSeconds) {
            this.code = code == null ? "" : code;
            this.expiresAt = expiresAt;
            this.expiresInSeconds = expiresInSeconds;
        }
    }

    static final class GuardianLinkResult {
        final String guardianName;
        final String guardianPhone;
        final String guardianRelation;
        final String guardianToken;
        final String linkId;
        final boolean linkNotificationSent;

        GuardianLinkResult(String guardianName, String guardianPhone, String guardianRelation,
                           String guardianToken, String linkId, boolean linkNotificationSent) {
            this.guardianName = guardianName == null ? "" : guardianName;
            this.guardianPhone = guardianPhone == null ? "" : guardianPhone;
            this.guardianRelation = guardianRelation == null ? "" : guardianRelation;
            this.guardianToken = guardianToken == null ? "" : guardianToken;
            this.linkId = linkId;
            this.linkNotificationSent = linkNotificationSent;
        }
    }

    static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final int MAX_GUARDIAN_ROUTE_POINTS = 80;
    private static final long LIVE_LOCATION_UPDATE_INTERVAL_MS = 5000L;
    private static final float LIVE_LOCATION_UPDATE_MIN_DISTANCE_METERS = 5f;
    private static final Object LIVE_LOCATION_UPDATE_LOCK = new Object();
    private static long lastLiveLocationUpdateSentAt;
    private static double lastLiveLocationUpdateLatitude = Double.NaN;
    private static double lastLiveLocationUpdateLongitude = Double.NaN;

    private PushAlertClient() {
    }

    static void createGuardianPairingCode(String serverUrl, String guardianName, String guardianPhone,
                                          String guardianRelation, String guardianToken, String monitorKey,
                                          PairingCodeCallback callback) {
        String normalizedUrl = normalizeBaseUrl(serverUrl);
        String token = guardianToken == null ? "" : guardianToken.trim();
        if (normalizedUrl.isEmpty()) {
            postPairingCode(callback, false, null, "푸시 서버 주소를 입력해주세요.");
            return;
        }
        if (token.isEmpty()) {
            postPairingCode(callback, false, null, "이 기기의 푸시 토큰이 아직 없습니다.");
            return;
        }

        EXECUTOR.execute(() -> {
            HttpURLConnection connection = null;
            try {
                JSONObject payload = new JSONObject();
                payload.put("monitorKey", monitorKey);
                payload.put("guardianName", guardianName == null ? "보호자" : guardianName);
                payload.put("guardianPhone", guardianPhone == null ? "" : guardianPhone);
                payload.put("guardianRelation", guardianRelation == null ? "보호자" : guardianRelation);
                payload.put("guardianToken", token);

                connection = openJsonPost(normalizedUrl + "/guardians/pairing-code", payload);
                int status = connection.getResponseCode();
                String responseBody = readResponse(connection);
                JSONObject response = parseJsonObject(responseBody);
                if (status >= 200 && status < 300 && response.optBoolean("ok")) {
                    postPairingCode(callback, true, new PairingCodeResult(
                            response.optString("code", ""),
                            response.optLong("expiresAt", 0L),
                            response.optInt("expiresInSeconds", 0)
                    ), "연동 코드가 생성되었습니다.");
                } else {
                    postPairingCode(callback, false, null,
                            response.optString("error", buildPairingEndpointError(status, responseBody)));
                }
            } catch (JSONException e) {
                postPairingCode(callback, false, null, "연동 코드 생성 실패: 서버를 최신 코드로 재시작해주세요.");
            } catch (Exception e) {
                postPairingCode(callback, false, null, buildConnectionFailureMessage("연동 코드 생성 실패", normalizedUrl, e));
            } finally {
                if (connection != null) {
                    connection.disconnect();
                }
            }
        });
    }

    static void claimGuardianPairingCode(String serverUrl, String code, GuardianLinkCallback callback) {
        String normalizedUrl = normalizeBaseUrl(serverUrl);
        String normalizedCode = code == null ? "" : code.replaceAll("[^0-9]", "");
        if (normalizedUrl.isEmpty()) {
            postGuardianLink(callback, false, null, "푸시 서버 주소를 입력해주세요.");
            return;
        }
        if (normalizedCode.length() != 6) {
            postGuardianLink(callback, false, null, "6자리 연동 코드를 입력해주세요.");
            return;
        }

        EXECUTOR.execute(() -> {
            HttpURLConnection connection = null;
            try {
                JSONObject payload = new JSONObject();
                payload.put("code", normalizedCode);

                connection = openJsonPost(normalizedUrl + "/guardians/link", payload);
                int status = connection.getResponseCode();
                String responseBody = readResponse(connection);
                JSONObject response = parseJsonObject(responseBody);
                if (status >= 200 && status < 300 && response.optBoolean("ok")) {
                    GuardianLinkResult result = new GuardianLinkResult(
                            response.optString("guardianName", ""),
                            response.optString("guardianPhone", ""),
                            response.optString("guardianRelation", "보호자"),
                            response.optString("guardianToken", ""),
                            response.getString("linkId"),
                            response.optBoolean("linkNotificationSent", false)
                    );
                    postGuardianLink(callback, true, result, result.linkNotificationSent
                            ? "보호자와 연동되었습니다. 연동 알림 발송 요청이 접수되었습니다."
                            : "보호자와 연동되었습니다. 보호자 폰 알림은 테스트 알림으로 확인해주세요.");
                } else {
                    postGuardianLink(callback, false, null,
                            response.optString("error", buildPairingEndpointError(status, responseBody)));
                }
            } catch (JSONException e) {
                postGuardianLink(callback, false, null, "연동 실패: 서버를 최신 코드로 재시작해주세요.");
            } catch (Exception e) {
                postGuardianLink(callback, false, null, buildConnectionFailureMessage("연동 실패", normalizedUrl, e));
            } finally {
                if (connection != null) {
                    connection.disconnect();
                }
            }
        });
    }

    static void unlinkGuardian(Context context, Callback callback) {
        SharedPreferences prefs = SafeWayPrefs.get(context);
        String serverUrl = baseUrl(prefs);
        String linkId = prefs.getString(SafeWayPrefs.GUARDIAN_LINK_ID, "");
        String guardianToken = prefs.getString(SafeWayPrefs.GUARDIAN_PUSH_TOKEN, "");
        String token = guardianToken == null ? "" : guardianToken.trim();
        if (serverUrl.isEmpty()) {
            post(callback, false, "푸시 서버 주소가 없어 연동을 해제할 수 없습니다.");
            return;
        }
        if (token.isEmpty()) {
            post(callback, false, "연동된 보호자 정보가 없습니다.");
            return;
        }

        EXECUTOR.execute(() -> {
            HttpURLConnection connection = null;
            try {
                JSONObject payload = new JSONObject();
                payload.put("guardianToken", token);
                payload.put("linkId", linkId);
                connection = openJsonPost(serverUrl + "/guardians/unlink", payload);
                int status = connection.getResponseCode();
                String responseBody = readResponse(connection);
                JSONObject response = parseJsonObject(responseBody);
                if (status >= 200 && status < 300 && response.optBoolean("ok")) {
                    post(callback, true, "보호자 연동을 해제했습니다.");
                } else {
                    post(callback, false, response.optString("error", "연동 해제 실패: " + status));
                }
            } catch (JSONException e) {
                post(callback, false, "연동 해제 실패: 서버를 최신 코드로 재시작해주세요.");
            } catch (Exception e) {
                post(callback, false, buildConnectionFailureMessage("연동 해제 실패", serverUrl, e));
            } finally {
                if (connection != null) {
                    connection.disconnect();
                }
            }
        });
    }

    static final class ServerError extends java.io.IOException {
        final int code;
        ServerError(int code) { super("HTTP " + code); this.code = code; }
    }

    static String baseUrl(SharedPreferences prefs) {
        return normalizeBaseUrl(prefs.getString(SafeWayPrefs.PUSH_SERVER_URL, ""));
    }

    static JSONObject request(String url, JSONObject input) throws Exception {
        HttpURLConnection c = openJsonPost(url, input);
        try {
            int status = c.getResponseCode();
            if (status < 200 || status >= 300) throw new ServerError(status);
            JSONObject output = parseJsonObject(readResponse(c));
            if (!output.optBoolean("ok")) throw new ServerError(502);
            return output;
        } finally {
            c.disconnect();
        }
    }

    static JSONObject withLink(SharedPreferences p, JSONObject payload) throws JSONException {
        return payload.put("guardianToken", p.getString(SafeWayPrefs.GUARDIAN_PUSH_TOKEN, ""))
                .put("linkId", p.getString(SafeWayPrefs.GUARDIAN_LINK_ID, ""));
    }

    private static JSONObject monitorRequest(SharedPreferences p) throws JSONException {
        return new JSONObject().put("guardianToken", p.getString(SafeWayPrefs.DEVICE_PUSH_TOKEN, ""))
                .put("monitorKey", p.getString(SafeWayPrefs.MONITOR_KEY, ""));
    }

    static void fetchLatestGuardianStatus(Context context, Callback callback) {
        SharedPreferences p = SafeWayPrefs.get(context);
        String server = baseUrl(p);
        String device = p.getString(SafeWayPrefs.DEVICE_PUSH_TOKEN, "");
        if (server.isEmpty() || device.isEmpty()) {
            post(callback, false, "서버 주소와 이 기기의 알림 연결을 확인해주세요.");
            return;
        }
        EXECUTOR.execute(() -> {
            try {
                JSONObject response = request(server + "/guardians/status", monitorRequest(p)
                        .put("knownVersion", p.getLong(SafeWayPrefs.MONITOR_SYNC_VERSION, 0)));
                if (!device.equals(p.getString(SafeWayPrefs.DEVICE_PUSH_TOKEN, "")) || !server.equals(baseUrl(p))) {
                    post(callback, false, "연결 정보가 변경되었습니다.");
                    return;
                }
                if (response.optBoolean("unchanged")) {
                    post(callback, true, "최신 상태입니다.");
                    return;
                }
                JSONObject state = response.optJSONObject("state");
                if (state == null) {
                    post(callback, false, response.optBoolean("needsPairing")
                            ? "새 연동 코드로 보호자를 다시 연결해주세요." : "서버에 저장된 귀가 상태가 없습니다.");
                    return;
                }
                saveGuardianStatusToPrefs(p, state);
                post(callback, true, "보호자 상태를 갱신했습니다.");
            } catch (Exception e) {
                post(callback, false, e instanceof ServerError && ((ServerError)e).code == 403
                        ? "보호자 연결을 다시 확인해주세요." : "새로고침 실패 · 마지막 수신 상태입니다.");
            }
        });
    }

    static void confirmGuardian(SharedPreferences p, String tripId, String eventId, Callback callback) {
        String server = baseUrl(p);
        EXECUTOR.execute(() -> {
            try {
                JSONObject input = monitorRequest(p).put("tripId", tripId).put("eventId", eventId);
                JSONObject state = request(server + "/guardians/confirm", input).getJSONObject("state");
                if (!server.equals(baseUrl(p)) || !eventId.equals(state.optString("eventId"))
                        || state.optLong("acknowledgedAt") <= 0) throw new ServerError(409);
                saveGuardianStatusToPrefs(p, state);
                post(callback, true, "보호자 확인을 기록했습니다.");
            } catch (Exception e) {
                post(callback, false, "확인하지 못했습니다. 최신 알림을 확인한 뒤 다시 눌러주세요.");
            }
        });
    }

    static void sendReturnStarted(Context c, Location location, Callback callback) {
        sendEvent(c, "return-started", "RETURN_STARTED", location, 0, null, callback);
    }

    static void sendReturnCompleted(Context c, int minutes, Callback callback) {
        sendEvent(c, "return-completed", "RETURN_COMPLETED", null, minutes, null, callback);
    }

    static void sendRouteDeviation(Context c, Location location, int metres, Callback callback) {
        sendEvent(c, "route-deviation", "ROUTE_DEVIATION", location, metres, null, callback);
    }

    static void sendAiDangerAlert(Context c, String phrase, Location location, Callback callback) {
        sendEvent(c, "ai-danger", "AI_DANGER", location, 0, phrase, callback);
    }

    private static void sendEvent(Context c, String endpoint, String type, Location location,
                                  int amount, String phrase, Callback callback) {
        SharedPreferences p = SafeWayPrefs.get(c);
        boolean standalone = "AI_DANGER".equals(type) && !p.getBoolean(SafeWayPrefs.RETURNING, false);
        String trip = standalone ? "" : p.getString(SafeWayPrefs.TRIP_ID, "");
        if (!standalone && (trip.isEmpty() || !p.getBoolean(SafeWayPrefs.RETURNING, false))) {
            post(callback, false, "진행 중인 귀가가 없습니다.");
            return;
        }
        try {
            String id = "RETURN_STARTED".equals(type) ? trip + ":start"
                    : "RETURN_COMPLETED".equals(type) ? trip + ":end" : UUID.randomUUID().toString();
            JSONObject data = standalone ? new JSONObject().put("tripId", "").put("standalone", true)
                    : tripFields(p, location);
            data.put("eventId", id);
            if ("RETURN_COMPLETED".equals(type)) data.put("durationMinutes", Math.max(1, amount));
            if ("ROUTE_DEVIATION".equals(type)) {
                data.put("offRouteMeters", Math.max(1, amount))
                        .put("body", "계획 경로에서 약 " + Math.max(1, amount) + "m 벗어났습니다. 상태를 확인해주세요.");
            }
            if ("AI_DANGER".equals(type) && p.getBoolean(SafeWayPrefs.GUARDIAN_SHARE_AI_EXCERPT, false)
                    && phrase != null && !phrase.trim().isEmpty()) {
                data.put("body", "AI 동행 중 위험 신호가 감지됐습니다. “" + truncateForAlert(phrase, 48) + "”");
            }
            GuardianOutbox.enqueue(p, "/alerts/" + endpoint, type, data, callback);
        } catch (JSONException e) {
            post(callback, false, "알림을 준비할 수 없습니다.");
        }
    }

    private static synchronized JSONObject tripFields(SharedPreferences p, Location location) throws JSONException {
        long seq = p.getLong(SafeWayPrefs.POSITION_SEQ, 0) + 1;
        p.edit().putLong(SafeWayPrefs.POSITION_SEQ, seq).apply();
        boolean live = p.getBoolean(SafeWayPrefs.GUARDIAN_SHARE_LIVE_LOCATION, true);
        JSONObject data = new JSONObject().put("tripId", p.getString(SafeWayPrefs.TRIP_ID, ""))
                .put("startedAt", p.getLong(SafeWayPrefs.START_TIME, 0))
                .put("positionSeq", seq).put("shareLocation", live);
        if (live && location != null) {
            data.put("latitude", String.format(Locale.US, "%.7f", location.getLatitude()))
                    .put("longitude", String.format(Locale.US, "%.7f", location.getLongitude()))
                    .put("mapsLink", buildMapsLink(location)).put("fixAt", location.getTime());
        }
        if (p.getBoolean(SafeWayPrefs.GUARDIAN_SHARE_ROUTE_DETAILS, true)) {
            String dest = p.getString(SafeWayPrefs.ROUTE_DESTINATION, "");
            data.put("destination", dest)
                    .put("expectedMinutes", p.getInt(SafeWayPrefs.EXPECTED_MINUTES, 0))
                    .put("routePoints", compactRoutePoints(p.getString(SafeWayPrefs.ROUTE_LAST_POINTS, "")));
            if (!dest.isEmpty()) {
                data.put("routeLink", buildDirectionsLink(live ? location : null, getRouteDestination(p, dest)));
            }
        }
        return data;
    }

    // Sharing choices can be narrowed while a request waits for connectivity.
    static void applyScope(SharedPreferences p, JSONObject data) throws JSONException {
        if (!p.getBoolean(SafeWayPrefs.GUARDIAN_SHARE_LIVE_LOCATION, true)) {
            for (String field : new String[]{"latitude", "longitude", "mapsLink", "fixAt"}) data.remove(field);
            if (data.optBoolean("shareLocation")) data.remove("routeLink");
            data.put("shareLocation", false);
        }
        if (!p.getBoolean(SafeWayPrefs.GUARDIAN_SHARE_ROUTE_DETAILS, true)) {
            for (String field : new String[]{"destination", "routeLink", "routePoints", "expectedMinutes"}) data.remove(field);
        }
        if (!p.getBoolean(SafeWayPrefs.GUARDIAN_SHARE_AI_EXCERPT, false) && !data.has("offRouteMeters")) {
            data.remove("body");
        }
    }

    static void sendReturnLocationUpdate(Context c, Location location, Callback callback) {
        sendUpdate(SafeWayPrefs.get(c), location, false, callback);
    }

    static void sendRouteUpdate(Context c, Location location) {
        sendUpdate(SafeWayPrefs.get(c), location, true, null);
    }

    private static void sendUpdate(SharedPreferences p, Location location, boolean route, Callback callback) {
        String trip = p.getString(SafeWayPrefs.TRIP_ID, "");
        String link = p.getString(SafeWayPrefs.GUARDIAN_LINK_ID, "");
        String server = baseUrl(p);
        if (!p.getBoolean(SafeWayPrefs.RETURNING, false) || trip.isEmpty() || !GuardianOutbox.configuration(p).isEmpty()
                || !link.equals(p.getString(SafeWayPrefs.TRIP_LINK_ID, ""))) return;
        if (!route && (location == null || !p.getBoolean(SafeWayPrefs.GUARDIAN_SHARE_LIVE_LOCATION, true)
                || !shouldSendLiveLocationUpdate(trip, location))) return;
        try {
            JSONObject data = tripFields(p, location);
            EXECUTOR.execute(() -> {
                if (!trip.equals(p.getString(SafeWayPrefs.TRIP_ID, "")) || !p.getBoolean(SafeWayPrefs.RETURNING, false)
                        || !server.equals(baseUrl(p)) || !link.equals(p.getString(SafeWayPrefs.GUARDIAN_LINK_ID, ""))) return;
                boolean ok = false;
                try {
                    applyScope(p, data);
                    request(server + (route ? "/alerts/return-route-update" : "/alerts/return-location-update"),
                            withLink(p, data));
                    ok = true;
                } catch (Exception ignored) {
                    synchronized (LIVE_LOCATION_UPDATE_LOCK) {
                        if (lastTrip.equals(trip)) lastLiveLocationUpdateLatitude = Double.NaN;
                    }
                }
                if (trip.equals(p.getString(SafeWayPrefs.TRIP_ID, "")) && p.getBoolean(SafeWayPrefs.RETURNING, false)) {
                    p.edit().putBoolean(SafeWayPrefs.LOCATION_SYNC_FAILURE, !ok).apply();
                    post(callback, ok, ok ? "보호자 상태 갱신" : "보호자 상태 갱신 실패");
                }
            });
        } catch (JSONException error) {
            post(callback, false, "위치 갱신을 준비하지 못했습니다.");
        }
    }

    private static HttpURLConnection openJsonPost(String urlValue, JSONObject payload) throws Exception {
        URL url = new URL(urlValue);
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        connection.setRequestMethod("POST");
        connection.setConnectTimeout(6000);
        connection.setReadTimeout(6000);
        connection.setDoOutput(true);
        connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        byte[] bytes = payload.toString().getBytes(StandardCharsets.UTF_8);
        connection.setFixedLengthStreamingMode(bytes.length);
        try (OutputStream output = connection.getOutputStream()) {
            output.write(bytes);
        }
        return connection;
    }

    private static String lastTrip = "";

    private static boolean shouldSendLiveLocationUpdate(String trip, Location location) {
        long now = System.currentTimeMillis();
        synchronized (LIVE_LOCATION_UPDATE_LOCK) {
            if (!trip.equals(lastTrip)) {
                lastTrip = trip;
                lastLiveLocationUpdateSentAt = 0;
                lastLiveLocationUpdateLatitude = Double.NaN;
            }
            if (now - lastLiveLocationUpdateSentAt < LIVE_LOCATION_UPDATE_INTERVAL_MS) {
                return false;
            }
            if (!Double.isNaN(lastLiveLocationUpdateLatitude) && !Double.isNaN(lastLiveLocationUpdateLongitude)) {
                float[] results = new float[1];
                Location.distanceBetween(
                        lastLiveLocationUpdateLatitude,
                        lastLiveLocationUpdateLongitude,
                        location.getLatitude(),
                        location.getLongitude(),
                        results
                );
                if (results[0] < LIVE_LOCATION_UPDATE_MIN_DISTANCE_METERS) {
                    return false;
                }
            }
            lastLiveLocationUpdateSentAt = now;
            lastLiveLocationUpdateLatitude = location.getLatitude();
            lastLiveLocationUpdateLongitude = location.getLongitude();
            return true;
        }
    }

    static void checkServerHealth(String serverUrl, Callback callback) {
        String normalizedUrl = normalizeBaseUrl(serverUrl);
        if (normalizedUrl.isEmpty()) {
            post(callback, false, "푸시 서버 주소를 입력해주세요.");
            return;
        }

        EXECUTOR.execute(() -> {
            HttpURLConnection connection = null;
            try {
                URL url = new URL(normalizedUrl + "/health");
                connection = (HttpURLConnection) url.openConnection();
                connection.setRequestMethod("GET");
                connection.setConnectTimeout(5000);
                connection.setReadTimeout(5000);
                int status = connection.getResponseCode();
                if (status >= 200 && status < 300) {
                    post(callback, true, "서버 연결이 정상입니다.");
                } else {
                    post(callback, false, "서버 응답 오류: " + status);
                }
            } catch (Exception e) {
                post(callback, false, "서버 연결 실패: " + e.getMessage());
            } finally {
                if (connection != null) {
                    connection.disconnect();
                }
            }
        });
    }

    static void sendTestAlert(SharedPreferences p, Callback callback) {
        EXECUTOR.execute(() -> {
            try {
                JSONObject result = request(baseUrl(p) + "/alerts/test", withLink(p, new JSONObject()));
                if (!"accepted".equals(result.optString("delivery"))) throw new ServerError(502);
                post(callback, true, "테스트 알림 발송 요청이 접수되었습니다.");
            } catch (Exception e) {
                post(callback, false, "테스트 알림 전송 실패 · 서버와 보호자 연결을 확인해주세요.");
            }
        });
    }

    static String buildMapsLink(Location location) {
        return buildKakaoLookLink(location.getLatitude(), location.getLongitude());
    }

    static String buildDirectionsLink(Location location, String destination) {
        double[] destinationLatLng = parseLatLng(destination);
        if (destinationLatLng != null) {
            if (location == null) {
                return buildKakaoLookLink(destinationLatLng[0], destinationLatLng[1]);
            }
            return Uri.parse("http://m.map.kakao.com/scheme/route").buildUpon()
                    .appendQueryParameter("sp", location.getLatitude() + "," + location.getLongitude())
                    .appendQueryParameter("ep", destinationLatLng[0] + "," + destinationLatLng[1])
                    .appendQueryParameter("by", "foot")
                    .build()
                    .toString();
        }
        return Uri.parse("http://m.map.kakao.com/scheme/search").buildUpon()
                .appendQueryParameter("q", destination == null ? "" : destination)
                .build()
                .toString();
    }

    private static String truncateForAlert(String value, int maxLength) {
        String normalized = value == null ? "" : value.replace("\n", " ").trim();
        if (normalized.length() <= maxLength) {
            return normalized;
        }
        return normalized.substring(0, Math.max(0, maxLength)) + "...";
    }

    static String buildKakaoLookLink(double latitude, double longitude) {
        return Uri.parse("http://m.map.kakao.com/scheme/look").buildUpon()
                .appendQueryParameter("p", latitude + "," + longitude)
                .build()
                .toString();
    }

    private static double[] parseLatLng(String value) {
        if (value == null) {
            return null;
        }
        String[] parts = value.trim().split(",");
        if (parts.length != 2) {
            return null;
        }
        try {
            return new double[]{Double.parseDouble(parts[0].trim()), Double.parseDouble(parts[1].trim())};
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static String getRouteDestination(SharedPreferences prefs, String fallback) {
        String lat = prefs.getString(SafeWayPrefs.ROUTE_DESTINATION_LAT, "");
        String lng = prefs.getString(SafeWayPrefs.ROUTE_DESTINATION_LNG, "");
        if (lat != null && lng != null && !lat.trim().isEmpty() && !lng.trim().isEmpty()) {
            return lat.trim() + "," + lng.trim();
        }
        return fallback == null ? "" : fallback.trim();
    }

    private static String normalizeBaseUrl(String value) {
        if (value == null) {
            return "";
        }
        String trimmed = value.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    private static String readResponse(HttpURLConnection connection) {
        try {
            InputStream stream = connection.getErrorStream();
            if (stream == null) {
                stream = connection.getInputStream();
            }
            if (stream == null) {
                return "";
            }
            StringBuilder builder = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    builder.append(line);
                }
            }
            return builder.toString();
        } catch (Exception ignored) {
            return "";
        }
    }

    private static JSONObject parseJsonObject(String responseBody) throws JSONException {
        String trimmed = responseBody == null ? "" : responseBody.trim();
        if (!trimmed.startsWith("{")) {
            throw new JSONException("Response is not JSON");
        }
        return new JSONObject(trimmed);
    }

    static JSONObject monitor(SharedPreferences prefs) {
        try { return new JSONObject(prefs.getString(SafeWayPrefs.MONITOR_STATE, "{}")); }
        catch (JSONException e) { return new JSONObject(); }
    }

    static synchronized boolean saveGuardianStatusToPrefs(SharedPreferences prefs, JSONObject state) {
        long version = state.optLong("version", 0);
        JSONObject old = monitor(prefs);
        if (version <= 0 || version < old.optLong("version", 0)) return false;
        String status = state.optString("status", "").trim();
        long updatedAt = state.optLong("updatedAt", 0);
        boolean newEvent = !old.optString("eventId").equals(state.optString("eventId"));
        Object history = state.remove("history");
        SharedPreferences.Editor edit = prefs.edit();
        if (history instanceof JSONArray) {
            edit.putString(SafeWayPrefs.GUARDIAN_ALERT_HISTORY_JSON, history.toString());
            edit.putLong(SafeWayPrefs.MONITOR_SYNC_VERSION, version);
        } else if ("unlinked".equals(status) || "linked".equals(status)) {
            edit.remove(SafeWayPrefs.GUARDIAN_ALERT_HISTORY_JSON);
        }
        edit.putString(SafeWayPrefs.MONITOR_STATE, state.toString())
                .putString(SafeWayPrefs.LATEST_GUARDIAN_ALERT_TITLE, state.optString("title", ""))
                .putString(SafeWayPrefs.LATEST_GUARDIAN_ALERT_BODY, state.optString("body", ""))
                .putString(SafeWayPrefs.LATEST_GUARDIAN_ALERT_MAPS_LINK, state.optString("mapsLink", ""))
                .putString(SafeWayPrefs.LATEST_GUARDIAN_ALERT_ROUTE_LINK, state.optString("routeLink", ""))
                .putString(SafeWayPrefs.LATEST_GUARDIAN_ALERT_ROUTE_POINTS, state.optString("routePoints", ""))
                .putString(SafeWayPrefs.LATEST_GUARDIAN_ALERT_DESTINATION, state.optString("destination", ""))
                .putString(SafeWayPrefs.LATEST_GUARDIAN_ALERT_STATUS, status)
                .putString(SafeWayPrefs.LATEST_GUARDIAN_ALERT_LATITUDE, state.optString("latitude", ""))
                .putString(SafeWayPrefs.LATEST_GUARDIAN_ALERT_LONGITUDE, state.optString("longitude", ""))
                .putInt(SafeWayPrefs.LATEST_GUARDIAN_ALERT_EXPECTED_MINUTES, parsePositiveInt(state.optString("expectedMinutes", "")))
                .putLong(SafeWayPrefs.LATEST_GUARDIAN_ALERT_UPDATED_AT, updatedAt)
                .apply();
        return newEvent || "unlinked".equals(status) || "linked".equals(status);
    }

    private static String compactRoutePoints(String routePoints) {
        if (routePoints == null || routePoints.trim().isEmpty()) {
            return "";
        }
        String[] pairs = routePoints.trim().split(";");
        if (pairs.length <= MAX_GUARDIAN_ROUTE_POINTS) {
            return routePoints.trim();
        }

        StringBuilder builder = new StringBuilder();
        for (int index = 0; index < MAX_GUARDIAN_ROUTE_POINTS; index++) {
            int sourceIndex = Math.round(index * (pairs.length - 1f) / (MAX_GUARDIAN_ROUTE_POINTS - 1f));
            String pair = pairs[sourceIndex] == null ? "" : pairs[sourceIndex].trim();
            if (pair.isEmpty()) {
                continue;
            }
            if (builder.length() > 0) {
                builder.append(';');
            }
            builder.append(pair);
        }
        return builder.toString();
    }

    private static int parsePositiveInt(String value) {
        if (value == null || value.trim().isEmpty()) {
            return 0;
        }
        try {
            return Math.max(0, Integer.parseInt(value.trim()));
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    private static String buildPairingEndpointError(int status, String responseBody) {
        if (status == 404 || (responseBody != null && responseBody.contains("Cannot POST"))) {
            return "연동 코드 API가 없습니다. 서버를 최신 코드로 재시작해주세요.";
        }
        return "연동 코드 요청 실패: 서버 응답 오류 " + status;
    }

    private static String buildConnectionFailureMessage(String prefix, String serverUrl, Exception e) {
        String message = e == null || e.getMessage() == null ? "" : e.getMessage();
        if (serverUrl != null && serverUrl.contains("10.0.2.2")) {
            return prefix + ": 실제 휴대폰에서는 10.0.2.2 대신 PC IP 또는 HTTPS 주소를 입력해주세요.";
        }
        if (message.contains("Failed to connect") || message.contains("failed to connect")
                || message.contains("Connection refused")) {
            return prefix + ": 서버 실행 여부와 푸시 서버 주소를 확인해주세요.";
        }
        return prefix + ": " + message;
    }

    static void post(Callback callback, boolean sent, String message) {
        if (callback == null) {
            return;
        }
        MAIN.post(() -> callback.onResult(sent, message));
    }

    private static void postPairingCode(PairingCodeCallback callback, boolean ok,
                                        PairingCodeResult result, String message) {
        if (callback == null) {
            return;
        }
        MAIN.post(() -> callback.onResult(ok, result, message));
    }

    private static void postGuardianLink(GuardianLinkCallback callback, boolean ok,
                                         GuardianLinkResult result, String message) {
        if (callback == null) {
            return;
        }
        MAIN.post(() -> callback.onResult(ok, result, message));
    }
}

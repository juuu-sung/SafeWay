"use strict";

const fs = require("node:fs");
const path = require("node:path");
const { createHash, randomInt, randomUUID } = require("node:crypto");

const MINUTE = 60_000;
const HISTORY_LIMIT = 120;
const BACKOFF = [5_000, 15_000, 45_000];
const TYPES = {
  "return-started": "RETURN_STARTED",
  "return-completed": "RETURN_COMPLETED",
  "route-deviation": "ROUTE_DEVIATION",
  "ai-danger": "AI_DANGER",
  "return-location-update": "RETURN_LOCATION_UPDATE",
  "return-route-update": "RETURN_ROUTE_UPDATE",
};
const LABELS = {
  RETURN_STARTED: ["SafeWay 안심귀가 시작", "안심귀가를 시작했습니다.", "active"],
  RETURN_COMPLETED: ["SafeWay 귀가 완료", "귀가 완료 버튼을 눌렀습니다.", "completed"],
  ROUTE_DEVIATION: ["SafeWay 경로 이탈", "계획 경로에서 벗어났습니다. 상태를 확인해주세요.", "deviated"],
  AI_DANGER: ["SafeWay AI 위험 감지", "위험 신호가 감지되었습니다. 바로 확인해주세요.", "danger"],
  RETURN_OVERDUE: ["SafeWay 도착 예정 시간 초과", "예정 시간이 지났습니다. 귀가 상태를 확인해주세요.", "overdue"],
  GUARDIAN_LINKED: ["SafeWay 보호자 연동 완료", "보호자 모니터가 연결되었습니다.", "linked"],
  GUARDIAN_UNLINKED: ["SafeWay 보호자 연동 해제", "보호자 연동이 해제되었습니다.", "unlinked"],
  TEST: ["SafeWay 테스트 알림", "보호자 기기에서 테스트 알림을 수신했습니다.", "notice"],
};

const string = value => typeof value === "string" ? value.trim() : "";
const identifier = value => /^[a-zA-Z0-9:_-]{1,128}$/.test(string(value)) ? value.trim() : "";
const hash = key => createHash("sha256").update(string(key)).digest("hex");
const positive = value => Number.isSafeInteger(Number(value)) && Number(value) > 0 ? Number(value) : 0;

function problem(status, error) {
  throw Object.assign(new Error(error), { httpStatus: status });
}

// Single-process store. The in-memory snapshot changes only after a successful atomic rename.
function fileStore(directory) {
  const file = path.join(directory, "guardian-return-states.json");
  return {
    load() {
      if (!fs.existsSync(file)) return {};
      const data = JSON.parse(fs.readFileSync(file, "utf8"));
      if (!data || typeof data !== "object" || Array.isArray(data)) throw new Error("Invalid guardian data");
      return data;
    },
    save(data) {
      fs.mkdirSync(directory, { recursive: true });
      const tmp = file + ".tmp";
      try {
        fs.writeFileSync(tmp, JSON.stringify(data), { mode: 0o600 });
        fs.renameSync(tmp, file);
      } finally {
        fs.rmSync(tmp, { force: true });
      }
    },
  };
}

function labels(type, body) {
  const [title, text, status] = LABELS[type];
  return { type, title, body: string(body).slice(0, 240) || text, status };
}

// A location refresh is not an event. Test messages are never put into this snapshot.
function outcome(record, eventId = record.state.eventId) {
  const event = record.events.find(item => item.eventId === eventId);
  return {
    tripId: record.state.tripId, version: record.state.version, eventId: eventId || "",
    type: event?.type || "", delivery: event?.delivery || "none",
    acknowledgedAt: event?.acknowledgedAt || 0, attempts: event?.attempts || 0,
    overdueAt: record.state.overdueAt || 0,
  };
}

function snapshot(record) {
  const s = record.state;
  return { ...s, ...outcome(record), type: s.type };
}

function pushData(state) {
  // Only the authenticated monitor fetches location, routes and optional speech excerpts.
  // Use fixed text for FCM and lock-screen notifications, including retries.
  const [title, body] = LABELS[state.type];
  const data = { title, body };
  for (const key of [
    "type", "status", "tripId", "eventId", "eventType", "tripStatus", "version",
    "updatedAt", "eventAt", "startedAt", "completedAt", "expectedArrivalAt",
    "dangerAt", "deviatedAt", "overdueAt", "acknowledgedAt", "delivery",
  ]) {
    if (state[key] != null) data[key] = String(state[key]);
  }
  return data;
}

function newState(type, now) {
  return {
    ...labels(type), tripId: "", eventId: "", tripStatus: "idle", startedAt: 0, updatedAt: now,
    expectedMinutes: "", expectedArrivalAt: 0, completedAt: 0, lastFixAt: 0, lastPositionSeq: 0,
    dangerAt: 0, deviatedAt: 0, overdueAt: 0, offRouteMeters: "", durationMinutes: "",
    destination: "", routeLink: "", routePoints: "", latitude: "", longitude: "", mapsLink: "",
  };
}

function applyPosition(state, input, now) {
  const seq = positive(input.positionSeq);
  if (seq <= state.lastPositionSeq) return false;
  state.lastPositionSeq = seq;
  state.destination = string(input.destination);
  state.routeLink = string(input.routeLink);
  state.routePoints = string(input.routePoints);
  const fix = positive(input.fixAt);
  const hasPoint = string(input.latitude) && string(input.longitude);
  if (hasPoint && fix && fix >= state.lastFixAt && fix <= now + 5 * MINUTE) {
    state.latitude = string(input.latitude);
    state.longitude = string(input.longitude);
    state.mapsLink = string(input.mapsLink);
    state.lastFixAt = fix;
  } else if (input.shareLocation === false) {
    state.latitude = state.longitude = state.mapsLink = "";
    state.lastFixAt = 0;
  }
  return true;
}

function addEvent(record, type, eventId, now, body) {
  const s = record.state;
  const event = labels(type, body);
  const job = { type, eventId, delivery: "pending", attempts: 0, nextAt: now, expiresAt: now + 15 * MINUTE };
  // Keep the independent hazard markers even if a lower priority event arrives.
  if (type === "AI_DANGER") s.dangerAt = now;
  if (type === "ROUTE_DEVIATION") s.deviatedAt = now;
  if (type === "RETURN_OVERDUE") s.overdueAt = now;
  if (type === "RETURN_COMPLETED" || type === "AI_DANGER" ||
      (!s.dangerAt && (type === "ROUTE_DEVIATION" || !s.deviatedAt))) {
    Object.assign(s, event);
  }
  s.eventAt = now;
  s.eventId = eventId;
  s.eventType = type;
  record.events.unshift(job);
  record.events.length = Math.min(record.events.length, HISTORY_LIMIT);
  record.history.unshift({ ...s, ...event, updatedAt: now });
  record.history.length = Math.min(record.history.length, HISTORY_LIMIT);
}

// State transitions are synchronous. No FCM await occurs between validation and persistence.
function registerGuardians(app, { store, send, now = Date.now, log = console.error, sendTimeout = 4500 }) {
  const pairs = new Map();
  const records = new Map(Object.entries(store.load()));
  const sending = new Set();

  function save(token, record) {
    const old = records.get(token);
    record.state.version = Math.max(now(), (old?.state?.version || 0) + 1);
    record.state.updatedAt = now();
    const all = new Map(records);
    all.set(token, record);
    store.save(Object.fromEntries(all));
    records.set(token, record);
  }

  function post(route, handler) {
    app.post(route, async (req, res) => {
      try {
        const input = req.body || {};
        const result = await handler(input, string(input.guardianToken));
        res.json({ ok: true, ...result });
      } catch (err) {
        if (err.httpStatus) return res.status(err.httpStatus).json({ ok: false, error: err.message });
        log("Guardian operation failed", err.code || err.name);
        res.status(503).json({ ok: false, error: "guardian_unavailable" });
      }
    });
  }

  function authorized(input, token, monitor = false) {
    const record = records.get(token);
    if (!token || !record?.state || record.state.status === "unlinked") problem(409, "link_required");
    if (monitor ? record.monitorHash !== hash(input.monitorKey) : record.linkHash !== hash(input.linkId)) {
      problem(403, "link_changed");
    }
    return record;
  }

  async function sendBounded(message) {
    let timer;
    try {
      return await Promise.race([
        send(message),
        new Promise((_, reject) => {
          timer = setTimeout(() => reject(new Error("Push timeout")), sendTimeout);
        }),
      ]);
    } finally {
      clearTimeout(timer);
    }
  }

  async function notice(token, state) {
    try {
      await sendBounded({ token, data: pushData(state), android: { priority: "high", ttl: 5 * MINUTE } });
      return true;
    } catch {
      return false;
    }
  }

  function cleanup() {
    for (const [key, pair] of pairs) if (pair.expiresAt <= now()) pairs.delete(key);
  }

  post("/guardians/pairing-code", (input, token) => {
    if (!token || string(input.monitorKey).length < 24) problem(400, "monitor_key_required");
    const previous = records.get(token);
    if (previous?.state && previous.state.status !== "unlinked" && previous.monitorHash !== hash(input.monitorKey)) {
      problem(403, "monitor_key_changed");
    }
    cleanup();
    for (const [key, pair] of pairs) if (pair.token === token) pairs.delete(key);
    let code;
    do { code = String(randomInt(100000, 1000000)); } while (pairs.has(code));
    const expiresAt = now() + 10 * MINUTE;
    pairs.set(code, {
      token, expiresAt, monitorHash: hash(input.monitorKey),
      guardianName: string(input.guardianName) || "보호자",
      guardianPhone: string(input.guardianPhone),
      guardianRelation: string(input.guardianRelation) || "보호자",
    });
    return { code, expiresAt, expiresInSeconds: 600 };
  });

  post("/guardians/link", async input => {
    cleanup();
    const code = string(input.code);
    const pair = pairs.get(code);
    if (!pair) problem(404, "invalid_or_expired_code");
    const { token, monitorHash, guardianName, guardianPhone, guardianRelation } = pair;
    if (records.get(token)?.state?.tripStatus === "active") problem(409, "active_trip");
    const linkId = randomUUID();
    const record = { monitorHash, linkHash: hash(linkId), state: newState("GUARDIAN_LINKED", now()),
      events: [], history: [] };
    save(token, record);
    pairs.delete(code);
    const linkNotificationSent = await notice(token, record.state);
    return { guardianName, guardianPhone, guardianRelation, guardianToken: token, linkId, linkNotificationSent };
  });

  post("/guardians/unlink", async (input, token) => {
    const old = records.get(token);
    if (!old) return { notificationSent: false };
    if (old.state && old.linkHash !== hash(input.linkId)) problem(403, "link_changed");
    if (old.state?.status === "unlinked") return { notificationSent: false };
    const state = newState("GUARDIAN_UNLINKED", now());
    // Keep a revision fence, never coordinates or the previous job queue.
    save(token, { monitorHash: old.monitorHash, linkHash: old.linkHash, state, events: [], history: [] });
    for (const [key, pair] of pairs) if (pair.token === token) pairs.delete(key);
    return { notificationSent: await notice(token, state) };
  });

  post("/guardians/status", (input, token) => {
    if (!token) problem(400, "missing_guardian");
    const record = records.get(token);
    if (!record || !record.state) return { hasStatus: false, needsPairing: Boolean(record), state: null };
    if (record.state.status !== "unlinked") authorized(input, token, true);
    if (positive(input.knownVersion) === record.state.version) return { hasStatus: true, unchanged: true };
    return { hasStatus: true, state: { ...snapshot(record), history: record.history } };
  });

  post("/guardians/delivery", (input, token) => {
    const record = authorized(input, token);
    if (record.state.tripId !== string(input.tripId)) problem(409, "stale_trip");
    return outcome(record);
  });

  post("/guardians/confirm", (input, token) => {
    const record = structuredClone(authorized(input, token, true));
    const latest = record.events[0];
    if (!latest || record.state.tripId !== string(input.tripId) ||
        latest.eventId !== string(input.eventId)) problem(409, "stale_event");
    if (!latest.acknowledgedAt) {
      latest.acknowledgedAt = now();
      save(token, record);
    }
    return { state: snapshot(record) };
  });

  post("/alerts/test", async (input, token) => {
    authorized(input, token);
    if (!await notice(token, labels("TEST"))) problem(502, "push_failed");
    return { delivery: "accepted" };
  });

  async function dispatch(token, eventId) {
    const current = records.get(token);
    const job = current?.events?.[0];
    if (!job || job.eventId !== eventId || job.acknowledgedAt ||
        !["pending", "retrying"].includes(job.delivery) || job.nextAt > now()) return;
    const key = current.linkHash + ":" + eventId;
    if (sending.has(key)) return;
    sending.add(key);
    try {
      let accepted = false;
      const ttl = job.expiresAt - now();
      if (ttl > 0) {
        const data = pushData({ ...snapshot(current), delivery: "accepted" });
        if (job.type === "RETURN_OVERDUE" || job.type === "ROUTE_DEVIATION") {
          // Preserve the primary danger in the monitor while notifying about the additional event.
          data.notificationTitle = current.state.dangerAt
            ? "위험 감지 · " + LABELS[job.type][0] : LABELS[job.type][0];
          data.notificationBody = LABELS[job.type][1];
        }
        try {
          await sendBounded({ token, data, android: { priority: "high", ttl } });
          accepted = true;
        } catch {
          log("Guardian push failed", job.type);
        }
      }
      // A newer event, unlink or confirmation may have committed during send().
      const next = structuredClone(records.get(token));
      const latest = next?.events?.[0];
      if (next?.linkHash !== current.linkHash || latest?.eventId !== eventId || latest.acknowledgedAt) return;
      latest.attempts++;
      const delay = BACKOFF[latest.attempts - 1];
      latest.delivery = accepted ? "accepted" :
        delay && now() + delay < latest.expiresAt ? "retrying" : "failed";
      latest.nextAt = latest.delivery === "retrying" ? now() + delay : 0;
      save(token, next);
    } finally {
      sending.delete(key);
    }
  }

  post("/guardians/retry", async (input, token) => {
    const record = structuredClone(authorized(input, token));
    const job = record.events[0];
    if (!job || record.state.tripId !== string(input.tripId) ||
        job.eventId !== string(input.eventId)) problem(409, "stale_event");
    if (!job.acknowledgedAt && job.delivery === "failed") {
      if (job.expiresAt <= now()) problem(410, "expired_event");
      job.attempts = 0;
      job.nextAt = now();
      job.delivery = "pending";
      save(token, record);
      await dispatch(token, job.eventId);
    }
    return outcome(authorized(input, token), job.eventId);
  });

  for (const [endpoint, type] of Object.entries(TYPES)) {
    post("/alerts/" + endpoint, async (input, token) => {
      const original = authorized(input, token);
      const tripId = identifier(input.tripId);
      const eventId = identifier(input.eventId);
      const location = type === "RETURN_LOCATION_UPDATE" || type === "RETURN_ROUTE_UPDATE";
      const start = type === "RETURN_STARTED";
      const finish = type === "RETURN_COMPLETED";
      const standalone = type === "AI_DANGER" && input.standalone === true && !string(input.tripId);
      const startedAt = positive(input.startedAt);
      const at = now();
      const old = original.state;
      if (!location && (!eventId || eventId.startsWith("overdue:"))) problem(400, "invalid_event");
      if (!standalone && (!tripId || !startedAt || startedAt > at + 5 * MINUTE)) {
        problem(400, "invalid_trip");
      }
      if (original.events.some(job => job.eventId === eventId)) {
        if (old.tripId !== tripId) problem(409, "stale_trip");
        return { ...outcome(original, eventId), duplicate: true };
      }

      const record = structuredClone(original);
      if (standalone) {
        if (old.tripStatus === "active") problem(409, "active_trip");
        record.state = newState(type, at);
        record.state.dangerAt = at;
      } else if (old.tripId !== tripId) {
        // A completion may be the first request to reach us after a period offline.
        if (location || startedAt <= (record.latestStart || 0) ||
            record.history.some(h => h.tripId === tripId)) problem(409, "stale_trip");
        const s = record.state = newState("RETURN_STARTED", at);
        s.tripId = tripId;
        s.tripStatus = "active";
        s.startedAt = startedAt;
        record.latestStart = startedAt;
        const minutes = positive(input.expectedMinutes);
        if (minutes && minutes <= 24 * 60) {
          s.expectedMinutes = String(minutes);
          s.expectedArrivalAt = startedAt + minutes * MINUTE;
        }
      } else {
        if (old.startedAt !== startedAt || old.tripStatus !== "active") problem(409, "closed_trip");
        if (start) return { ...outcome(record), duplicate: true };
      }

      const s = record.state;
      if (!standalone) {
        const changed = applyPosition(s, input, at);
        if (location && !changed) return { ignored: true, version: old.version };
      }
      if (location) {
        save(token, record);
        return { version: s.version };
      }
      if (finish) {
        s.tripStatus = "completed";
        s.completedAt = at;
        s.durationMinutes = String(positive(input.durationMinutes));
        s.latitude = s.longitude = s.mapsLink = "";
        s.lastFixAt = 0;
      }
      if (type === "ROUTE_DEVIATION") s.offRouteMeters = String(positive(input.offRouteMeters));
      addEvent(record, type, eventId, at, input.body);
      save(token, record);
      await dispatch(token, eventId);
      const latest = authorized(input, token);
      if (latest.state.tripId !== tripId) problem(409, "stale_trip");
      return outcome(latest, eventId);
    });
  }

  // Run even when neither phone is foregrounded. Restart scans the same persisted jobs.
  async function tick() {
    cleanup();
    const work = [];
    for (const [token, record] of records) {
      const s = record.state;
      if (!s) continue; // pre-session records are retained until re-pairing
      try {
        if (s.tripStatus === "active" && s.expectedArrivalAt && !s.overdueAt && now() >= s.expectedArrivalAt) {
          const next = structuredClone(record);
          addEvent(next, "RETURN_OVERDUE", "overdue:" + s.tripId, now());
          save(token, next);
        }
        const job = records.get(token).events[0];
        if (job && !job.acknowledgedAt && ["pending", "retrying"].includes(job.delivery) && job.nextAt <= now()) {
          work.push(dispatch(token, job.eventId).catch(error => log("Guardian retry unavailable", error.name)));
        }
      } catch (err) {
        log("Guardian timer unavailable", err.name);
      }
    }
    await Promise.all(work);
  }

  return { tick };
}

module.exports = { fileStore, registerGuardians };

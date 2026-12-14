"use strict";

const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const os = require("node:os");
const { registerGuardians, fileStore } = require("../src/guardian");

async function setup(store, sendTimeout = 4500) {
  let time = Date.UTC(2026, 11, 14);
  const disk = { data: {}, broken: false };
  const sent = [];
  const routes = new Map();
  let linkId = "";
  const token = "simulated-recipient";
  const monitorKey = "test-guardian-device-only-123";
  const f = {
    sent, disk, advance: ms => time += ms, now: () => time,
    async send(message) { sent.push(message); },
    reload() {
      f.tick = registerGuardians({ post: (url, handler) => routes.set(url, handler) }, {
        send: m => f.send(m), now: f.now, log() {}, sendTimeout,
        store: store || {
          load: () => structuredClone(disk.data),
          save(data) {
            if (disk.broken) throw new Error("disk");
            disk.data = structuredClone(data);
          },
        },
      }).tick;
    },
    async post(url, body = {}) {
      let http = 200, response;
      assert.ok(routes.has(url), url);
      await routes.get(url)({ body: { guardianToken: token, ...body } }, {
        status(code) { http = code; return this; },
        json(result) { response = result; },
      });
      return { http, ...response };
    },
    issue: () => f.post("/guardians/pairing-code", { monitorKey }),
    async pair() {
      const { code } = await f.issue();
      const link = await f.post("/guardians/link", { code });
      assert.equal(link.http, 200);
      linkId = link.linkId;
      return linkId;
    },
    sender: (url, fields) => f.post(url, { linkId, ...fields }),
    status: async () => (await f.post("/guardians/status", { monitorKey })).state,
    confirm: fields => f.post("/guardians/confirm", { monitorKey, tripId: "trip1", ...fields }),
    delivery: () => f.sender("/guardians/delivery", { tripId: "trip1" }),
  };
  const startedAt = time;
  let seq = 0;
  f.event = (url, id, fields) => f.sender("/alerts/" + url, {
    tripId: "trip1", startedAt, eventId: id, expectedMinutes: "20", positionSeq: ++seq, ...fields,
  });
  f.start = fields => f.event("return-started", "start", fields);
  f.live = fields => f.event("return-location-update", "", fields);
  f.finish = fields => f.event("return-completed", "end", fields);
  f.reload();
  f.linkId = await f.pair();
  sent.length = 0;
  return f;
}

test("연동 코드는 한 번만 사용하며 10분 후 만료", async () => {
  const f = await setup();
  const { code } = await f.issue();
  assert.equal((await f.post("/guardians/link", { code })).http, 200);
  assert.equal((await f.post("/guardians/link", { code })).http, 404);
  const second = await f.issue();
  f.advance(600000);
  assert.equal((await f.post("/guardians/link", { code: second.code })).http, 404);
});

test("시작·약속 시각 고정, 위치와 수신 시각 분리, 위치 이력·푸시 추가 없음", async () => {
  const f = await setup();
  const t0 = f.now();
  await f.start();
  f.advance(21 * 60000);
  const live = await f.live({ expectedMinutes: "50", latitude: "37", longitude: "127", fixAt: f.now() - 1500 });
  assert.equal(live.state, undefined);
  const s = await f.status();
  assert.equal(s.startedAt, t0);
  assert.equal(s.expectedArrivalAt, t0 + 1200000);
  assert.equal(s.expectedMinutes, "20");
  assert.equal(s.lastFixAt, f.now() - 1500);
  assert.equal(s.updatedAt, f.now());
  assert.equal(s.history.length, 1);
  assert.equal(f.sent.length, 1);
});

test("같은 요청, 중복 시작, 경로 변경 및 역순 위치가 기존 상태를 초기화하지 않음", async () => {
  const f = await setup();
  await f.start();
  assert.equal((await f.start()).duplicate, true);
  await f.event("return-route-update", "", { destination: "next", positionSeq: 20 });
  assert.equal((await f.live({ destination: "old", positionSeq: 19 })).ignored, true);
  await f.event("return-started", "other-start");
  assert.equal((await f.status()).destination, "next");
  assert.equal(f.sent.length, 1);
});

test("완료 이후 위치·시작·위험과 이전 귀가의 늦은 완료를 차단", async () => {
  const f = await setup();
  await f.start();
  await f.finish();
  assert.equal((await f.live()).http, 409);
  assert.equal((await f.event("return-started", "late")).http, 409);
  assert.equal((await f.event("ai-danger", "late-risk")).http, 409);
  await f.finish();
  await f.start();
  assert.equal((await f.status()).status, "completed");
  assert.equal(f.sent.length, 2);
  f.advance(2000);
  await f.start({ tripId: "trip2", startedAt: f.now(), eventId: "start2" });
  assert.equal((await f.finish()).http, 409);
  assert.equal((await f.start({ eventId: "replayed" })).http, 409);
  assert.equal((await f.status()).tripId, "trip2");
});

test("오프라인 귀가에서 완료가 먼저 도착해도 지연 시작으로 되살아나지 않음", async () => {
  const f = await setup();
  await f.finish();
  await f.start();
  f.advance(1400000);
  await f.tick();
  assert.equal((await f.status()).status, "completed");
  assert.equal(f.sent.length, 1);
});

test("AI 위험과 이탈·시간초과를 동시에 보존하고 테스트 알림은 완전히 분리", async () => {
  const f = await setup();
  await f.start();
  await f.event("ai-danger", "danger", { body: "위험 감지" });
  const before = await f.status();
  await f.sender("/alerts/test");
  assert.deepEqual(await f.status(), before);
  await f.event("return-started", "delayed-start");
  await f.event("route-deviation", "dev");
  await f.live();
  f.advance(1200000);
  await f.tick();
  const s = await f.status();
  assert.equal(s.status, "danger");
  assert.ok(s.dangerAt && s.deviatedAt && s.overdueAt);
  assert.equal(s.body, "위험 감지");
  assert.deepEqual(s.history.map(e => e.status), ["overdue", "deviated", "danger", "active"]);
});

test("수동 확인은 보호자 키와 최신 사건에만 적용되며 중복 확인과 위치 갱신에 유지", async () => {
  const f = await setup();
  const sent = await f.start();
  assert.equal(sent.delivery, "accepted");
  assert.equal(sent.acknowledgedAt, 0);
  assert.equal((await f.confirm({ monitorKey: "", eventId: "start" })).http, 403);
  assert.equal((await f.confirm({ tripId: "other", eventId: "start" })).http, 409);
  const first = await f.confirm({ eventId: "start" });
  f.advance(3000);
  await f.live();
  await f.confirm({ eventId: "start" });
  assert.equal((await f.delivery()).acknowledgedAt, first.state.acknowledgedAt);
  await f.event("ai-danger", "danger");
  assert.equal((await f.confirm({ eventId: "start" })).http, 409);
  assert.equal((await f.delivery()).acknowledgedAt, 0);
  await f.finish();
  assert.equal((await f.confirm({ eventId: "end" })).http, 200);
  assert.ok((await f.delivery()).acknowledgedAt);
});

test("서버 재시작과 동시 검사에도 귀가별 예정 시간 초과 한 번만 전송", async () => {
  const f = await setup();
  await f.start();
  f.advance(1199999);
  await f.tick();
  assert.equal(f.sent.length, 1);
  f.reload();
  f.advance(1);
  await Promise.all([f.tick(), f.tick()]);
  f.advance(60000);
  f.reload();
  await f.tick();
  assert.equal(f.sent.length, 2);
  assert.equal(f.sent[1].data.eventType, "RETURN_OVERDUE");
  assert.equal((await f.status()).history.length, 2);
});

test("완료·미공유 시간에는 자동 지연 알림을 생성하지 않음", async () => {
  const f = await setup();
  await f.start({ expectedMinutes: "" });
  f.advance(2000000);
  await f.tick();
  assert.equal(f.sent.length, 1);
  await f.finish();
  f.advance(2000000);
  await f.tick();
  assert.equal(f.sent.length, 2);
});

test("FCM 장애에도 완료 보존, 중복 요청과 재기동 후 백오프·성공", async () => {
  const f = await setup();
  await f.start();
  f.send = async () => { throw new Error("push"); };
  const result = await f.finish();
  assert.equal(result.http, 200);
  assert.equal(result.delivery, "retrying");
  await f.finish();
  assert.equal((await f.status()).status, "completed");
  f.reload();
  f.send = async m => f.sent.push(m);
  f.advance(4999);
  await f.tick();
  assert.equal(f.sent.length, 1);
  f.advance(1);
  await f.tick();
  assert.equal((await f.delivery()).delivery, "accepted");
  assert.equal(f.sent.length, 2);
  assert.equal((await f.status()).history.length, 2);
});

test("재시도 소진 후 동일 사건 수동 발송 및 만료 제한", async () => {
  const f = await setup();
  f.send = async () => { throw new Error("push"); };
  await f.start();
  for (const delta of [5000, 15000, 45000]) { f.advance(delta); await f.tick(); }
  assert.equal((await f.delivery()).delivery, "failed");
  const retry = () => f.sender("/guardians/retry", { tripId: "trip1", eventId: "start" });
  assert.equal((await retry()).delivery, "retrying");
  f.advance(16 * 60000);
  await f.tick();
  assert.equal((await retry()).http, 410);
  assert.equal((await f.status()).history.length, 1);
});

test("저장 실패 시 접수로 응답하지 않으며 메모리·FCM도 변경하지 않음", async () => {
  const f = await setup();
  f.disk.broken = true;
  assert.equal((await f.start()).http, 503);
  assert.equal((await f.status()).status, "linked");
  assert.equal(f.sent.length, 0);
});

test("해제 후 늦은 위치·예약 알림·구 연동의 요청을 재연동 뒤에도 거부", async () => {
  const f = await setup();
  await f.start();
  await f.sender("/guardians/unlink");
  f.reload();
  assert.equal((await f.live()).http, 409);
  f.advance(1300000);
  await f.tick();
  assert.equal((await f.status()).status, "unlinked");
  assert.equal((await f.status()).history.length, 0);
  assert.equal(f.sent.length, 2);
  await f.pair();
  assert.equal((await f.start({ linkId: f.linkId })).http, 403);
  assert.equal((await f.status()).status, "linked");
});

test("늦게 끝난 발송이 최신 사건을 덮어쓰지 않음", async () => {
  const f = await setup();
  let done;
  f.send = () => new Promise(resolve => { done = resolve; });
  const pending = f.start();
  f.send = async m => f.sent.push(m);
  await f.finish();
  done();
  await pending;
  assert.equal((await f.delivery()).eventId, "end");
  assert.equal((await f.status()).status, "completed");
});

test("실제 임시 파일 복원, 푸시 본문 크기 제한, 전송 키 비공개", async t => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "safeway-store-"));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  const f = await setup(fileStore(dir));
  await f.start({ routePoints: "37.123,127.456;".repeat(440) });
  f.reload();
  assert.ok((await f.status()).routePoints.length > 4096);
  const raw = JSON.stringify(f.sent[0].data);
  assert.ok(Buffer.byteLength(raw) < 4096);
  assert.ok(!raw.includes(f.linkId) && !raw.includes("monitorHash"));
});

test("최초 발송과 재시도는 위치·경로·발화 원문을 제외하고 보호자 조회에만 제공", async () => {
  const f = await setup();
  await f.start();
  const sensitive = {
    latitude: "37.123", longitude: "127.456", fixAt: f.now(),
    mapsLink: "mock://private-map", routeLink: "mock://private-route",
    routePoints: "37.123,127.456", destination: "private-destination", body: "private-phrase",
  };
  const attempts = [];
  f.send = async message => {
    attempts.push(message.data);
    if (attempts.length === 1) throw new Error("offline");
  };
  await f.event("ai-danger", "danger", sensitive);
  f.advance(5000);
  await f.tick();
  assert.equal(attempts.length, 2);
  for (const data of attempts) {
    assert.equal(data.eventId, "danger");
    assert.equal(data.type, "AI_DANGER");
    assert.ok(data.body && data.title);
    for (const field of Object.keys(sensitive)) {
      if (field !== "body") assert.ok(!Object.hasOwn(data, field));
    }
    assert.doesNotMatch(JSON.stringify(data), /private-|37\.123|127\.456/);
  }
  const status = await f.status();
  for (const field of ["latitude", "longitude", "routePoints", "destination", "body"]) {
    assert.equal(status[field], sensitive[field]);
  }
});

test("무응답 전송도 재시도하며 확인한 이벤트는 재발송하지 않음", async () => {
  const f = await setup(undefined, 12);
  f.send = () => new Promise(() => {});
  assert.equal((await f.start()).delivery, "retrying");
  await f.confirm({ eventId: "start" });
  f.send = async message => f.sent.push(message);
  f.advance(10000);
  await f.tick();
  assert.equal(f.sent.length, 0);
  assert.ok((await f.delivery()).acknowledgedAt);
});

test("지연 알림 전송 실패 후 완료하면 미전송 경보를 재개하지 않음", async () => {
  const f = await setup();
  await f.start();
  f.advance(1200000);
  f.send = async () => { throw new Error("FCM"); };
  await f.tick();
  assert.equal((await f.delivery()).delivery, "retrying");
  f.send = async message => f.sent.push(message);
  await f.finish();
  f.advance(10000);
  await f.tick();
  assert.deepEqual(f.sent.map(m => m.data.type), ["RETURN_STARTED", "RETURN_COMPLETED"]);
});

test("지연 재시도는 같은 사건 ID를 사용하고 확인은 위험 상태를 해제하지 않음", async () => {
  const f = await setup();
  await f.start();
  await f.event("ai-danger", "alarm");
  f.advance(1200000);
  f.send = async () => { throw new Error("FCM"); };
  await f.tick();
  const late = await f.delivery();
  assert.equal(late.delivery, "retrying");
  f.advance(5000);
  f.reload();
  f.send = async message => f.sent.push(message);
  await f.tick();
  assert.equal(f.sent.at(-1).data.eventId, late.eventId);
  await f.confirm({ eventId: late.eventId });
  const s = await f.status();
  assert.equal(s.status, "danger");
  assert.equal(s.history.filter(h => h.status === "overdue").length, 1);
});

test("잘못된 키·누락된 ID·활성 귀가 중 교체 거부, 동일 버전에는 이력 생략", async () => {
  const f = await setup();
  assert.equal((await f.post("/guardians/status", { monitorKey: "wrong" })).http, 403);
  assert.equal((await f.start({ eventId: "" })).http, 400);
  assert.equal((await f.start({ tripId: "" })).http, 400);
  assert.equal((await f.start({ linkId: "" })).http, 403);
  await f.start();
  const { code } = await f.issue();
  assert.equal((await f.post("/guardians/link", { code })).http, 409);
  const { version } = await f.status();
  const reply = await f.post("/guardians/status", {
    monitorKey: "test-guardian-device-only-123", knownVersion: version,
  });
  assert.equal(reply.unchanged, true);
  assert.equal(reply.state, undefined);
});

test("기존 파일에서 과거 이력을 신규 관계에 자동 전송하지 않음", async () => {
  const f = await setup();
  f.disk.data["simulated-recipient"] = { status: "completed", history: [{ body: "prior" }] };
  f.reload();
  assert.equal((await f.post("/guardians/status")).needsPairing, true);
  assert.equal((await f.start()).http, 409);
  await f.pair();
  assert.deepEqual((await f.status()).history, []);
});

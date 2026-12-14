/**
 * SafeWay 2026-12-14 | 서버 동작 관찰용
 * 저장소 루트에서 실행. 실제 자격 증명, 데이터 파일, 외부 통신을 사용하지 않는다.
 * 점검 당시 기준 커밋의 서버를 읽는다. 변경된 서버는 server/에서 npm test로 확인한다.
 * 결과는 수정 전 관찰값이다. 변경된 정책은 docs/guardian-stage1.md에서 확인한다.
 */
'use strict';
const { execFileSync } = require('node:child_process');
const path = require('node:path');
const vm = require('node:vm');
const { EventEmitter } = require('node:events');
const assert = require('node:assert/strict');
const file = path.resolve('server/src/index.js');
const source = execFileSync('git', ['show', 'be7196f41697b82dd2750d1db17942515f785313:server/src/index.js'], {encoding: 'utf8'});
console.error('Before changes | be7196f | use npm test in server/ for the current implementation.');

function fixture() {
  const routes = new Map();
  const pushes = [];
  const errors = [];
  const deps = { failPush: false, failWrite: false, stored: '', chat: '', map: {} };
  let now = Date.UTC(2026, 11, 14, 8);
  const app = {
    post: (endpoint, fn) => routes.set(endpoint, fn),
    get() {}, use() {}, listen() {}
  };
  const express = Object.assign(() => app, { json() {} });
  const admin = {
    apps: [{}],
    messaging: () => ({ async send(message) {
      if (deps.failPush) throw new Error('simulated FCM failure');
      pushes.push(message.data.type);
      return 'mock-id';
    } })
  };
  const memory = {
    existsSync: () => Boolean(deps.stored),
    mkdirSync() {},
    readFileSync: () => deps.stored,
    writeFileSync(_file, data) {
      if (deps.failWrite) throw new Error('simulated write failure');
      deps.stored = data;
    }
  };
  function response(cb, data) {
    const stream = Object.assign(new EventEmitter(), { statusCode: 200, setEncoding() {} });
    cb(stream);
    stream.emit('data', JSON.stringify(data));
    stream.emit('end');
  }
  const https = {
    get(_url, _options, cb) {
      const request = Object.assign(new EventEmitter(), { setTimeout() {} });
      queueMicrotask(() => response(cb, deps.map));
      return request;
    },
    request(_url, _options, cb) {
      return Object.assign(new EventEmitter(), {
        setTimeout() {}, write() {}, end() { response(cb, { output_text: deps.chat }); }
      });
    }
  };
  const imports = new Map(Object.entries({
    'firebase-admin': admin, dotenv: { config() {} }, fs: memory,
    express, https, path, url: { URLSearchParams }
  }));
  const context = {
    require(name) {
      assert(imports.has(name), 'Unexpected import ' + name);
      return imports.get(name);
    },
    __dirname: path.dirname(file), Buffer,
    process: { env: { OPENAI_API_KEY: 'mock', KAKAO_REST_API_KEY: 'mock' } },
    console: { log() {}, error(text) { errors.push(text); } },
    Date: class extends Date { static now() { return now; } }
  };
  vm.runInNewContext(source, context, {filename: file});
  async function post(endpoint, body = {}) {
    now += 1;
    let status = 200, result;
    const res = {
      status(code) { status = code; return res; },
      json(data) { result = data; }
    };
    assert(routes.has(endpoint), endpoint);
    await routes.get(endpoint)({body}, res);
    assert(result !== undefined, endpoint + ' missing response');
    return { status, ...result };
  }
  const guardian = { guardianToken: 'synthetic-only' };
  const event = (type, detail) => post('/alerts/' + type, { ...guardian, ...detail });
  const read = async () => (await post('/guardians/status', guardian)).state;
  return { deps, errors, pushes, post, event, read, guardian, advance(ms) { now += ms; } };
}

async function observe() {
  const start = 'return-started', live = 'return-location-update', end = 'return-completed';
  const point = { latitude: '37.0000', longitude: '127.0000', expectedMinutes: '20' };
  const out = (id, details) => console.log(id, JSON.stringify(details));
  {
    const f = fixture();
    const issue = () => f.post('/guardians/pairing-code', f.guardian);
    const claim = code => f.post('/guardians/link', { code });
    const first = await issue();
    const firstUse = await claim(first.code), repeat = await claim(first.code);
    const second = await issue();
    f.advance(601000);
    const expired = await claim(second.code);
    out('S01', {first: firstUse.status, repeat: repeat.status, expired: expired.status});
  }
  {
    const f = fixture();
    await f.event(start, point);
    const t0 = (await f.read()).updatedAt;
    f.advance(21 * 60000);
    await f.event(live, point);
    const state = await f.read();
    out('S02', {elapsedMin: Math.floor((state.updatedAt - t0)/60000),
      startedAt: state.startedAt ?? null, history: state.history.length, pushes: f.pushes});
    await f.event('ai-danger', point);
    await f.event(live, point);
    out('S03', {status: (await f.read()).status});
    await f.event(end);
    const late = await f.event(live, point);
    out('S04', {ignored: late.ignored, status: (await f.read()).status});
  }
  {
    const f = fixture();
    await f.event(start);
    await f.event(end);
    await f.event(start, point);
    out('S05', {status: (await f.read()).status, pushes: f.pushes});
  }
  for (const [id, type] of [['S06', start], ['S07', 'test'], ['S08', 'route-deviation']]) {
    const f = fixture();
    await f.event(start, point);
    await f.event('ai-danger', point);
    await f.event(type);
    const state = await f.read();
    out(id, {afterDanger: type, status: state.status, history: state.history.map(h => h.status)});
  }
  {
    const f = fixture();
    await f.event(start);
    f.deps.failPush = true;
    const reply = await f.event(end);
    out('S09', {http: reply.status, status: (await f.read()).status, pushes: f.pushes});
  }
  {
    const f = fixture();
    f.deps.failWrite = true;
    const reply = await f.event(live, point);
    out('S10', {http: reply.status, inMemory: Boolean(await f.read()),
      durable: Boolean(f.deps.stored), errors: f.errors.length});
  }
  {
    const f = fixture();
    await f.event(start, point);
    f.deps.failPush = true;
    const result = await f.post('/guardians/unlink', f.guardian);
    out('S11', {http: result.status, pushed: result.notificationSent, cleared: !(await f.read())});
    await f.event(live, point);
    out('S12', {delayedLocationAfterUnlink: (await f.read())?.status ?? 'empty'});
  }
  {
    const f = fixture();
    const body = {origin: {latitude: 37, longitude: 127}, destination: {latitude: 37.01, longitude: 127}};
    f.deps.map = {status: 'ROUTE_RESULT_NOT_FOUND'};
    const fallback = await f.post('/routes/compute', body);
    out('S13', {fallback: fallback.fallback, points: fallback.points?.length});
    f.deps.map = {status: 'OK', route: {properties: {totalDistance: 1100, totalTime: 900},
      legs: [{steps: [{path: {points: [[127,37],[127,37],[127,37.01]]}, properties: {guidance: '직진'}}]}]}};
    const route = await f.post('/routes/compute', body);
    out('S14', {source: route.source, points: route.points?.length, guides: route.guides?.length});
  }
  {
    const f = fixture();
    for (const [id, output] of [['S15', '{"reply":"테스트","danger":"false"}'], ['S16', '형식이 깨진 응답']]) {
      f.deps.chat = output;
      const result = await f.post('/ai/chat', {userText: '안녕하세요'});
      out(id, {ok: result.ok, danger: result.danger, safetyAction: result.safetyAction, reply: result.reply});
    }
  }
  {
    const f = fixture();
    const routePoints = Array.from({length: 80}, (_, i) =>
      (37 + i / 10000).toFixed(7) + ',127.0000000').join(';');
    const detail = { ...point, routePoints };
    for (let i = 0; i < 60; i++) {
      await f.event(start, detail);
      await f.event(end, { routePoints, durationMinutes: '20' });
    }
    await f.event(start, detail);
    const reply = await f.event(live, detail);
    const status = (await f.post('/guardians/status', f.guardian));
    const size = ({ status, ...body }) => Buffer.byteLength(JSON.stringify(body));
    out('S17', {history: status.state?.history?.length, statusBytes: size(status), liveBytes: size(reply)});
  }
}
observe().catch(error => { console.error(error); process.exitCode = 1; });

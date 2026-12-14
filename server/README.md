# SafeWay Push Server

SafeWay 앱에서 보호자 휴대폰으로 FCM 푸시 알림을 보내는 최소 서버입니다.

## 준비

1. Firebase Console에서 Android 앱 패키지 이름을 `com.safeway.app`으로 등록합니다.
2. Android 앱 설정 파일 `google-services.json`을 내려받아 `app/google-services.json`에 둡니다.
3. Firebase Console의 서비스 계정에서 서버용 JSON 키를 발급합니다.
4. 이 폴더에서 환경 파일을 만듭니다.

```bash
cp .env.example .env
```

`GOOGLE_APPLICATION_CREDENTIALS`에 서비스 계정 JSON의 절대 경로를 넣습니다.
앱 안 지도 경로 계산까지 쓰려면 Kakao Developers REST API 키를 `KAKAO_REST_API_KEY`에 넣습니다.
Kakao Developers의 [앱] > [제품 설정] > [카카오맵]에서 [사용 설정]을 켜야 합니다.
서버는 카카오맵 도보 경로 API로 큰길 우선, 최단 길, 편안한 길을 계산하며 위험 메모 우회 경우 최대 5개 경유지를 한 번에 전달합니다.
AI 안심 동행 통화의 실제 GPT 응답과 요약을 쓰려면 `OPENAI_API_KEY`에 OpenAI API 키를 넣습니다.
모델은 기본값으로 `gpt-5.2`를 쓰며, 필요하면 `OPENAI_MODEL` 값을 바꿉니다.
AI 통화 음성은 서버에서 OpenAI TTS로 생성합니다. 기본 TTS 모델은 `gpt-4o-mini-tts`, 기본 voice는 `marin`입니다.
필요하면 `OPENAI_TTS_MODEL`, `OPENAI_TTS_VOICE` 값을 바꿉니다.
AI 통화 모드별 voice도 바꿀 수 있습니다. 기본값은 보호자 `cedar`, 친구 `marin`, 남자친구 `onyx`, 여자친구 `nova`, 안내 `sage`입니다.

```env
OPENAI_TTS_VOICE_GUARDIAN=cedar
OPENAI_TTS_VOICE_FRIEND=marin
OPENAI_TTS_VOICE_BOYFRIEND=onyx
OPENAI_TTS_VOICE_GIRLFRIEND=nova
OPENAI_TTS_VOICE_GUIDE=sage

OPENAI_TTS_SPEED_GUARDIAN=0.95
OPENAI_TTS_SPEED_FRIEND=1.03
OPENAI_TTS_SPEED_BOYFRIEND=0.96
OPENAI_TTS_SPEED_GIRLFRIEND=1.02
OPENAI_TTS_SPEED_GUIDE=0.98
```

## 실행

```bash
npm install
npm run dev
```

서버가 로컬에서 뜨면 Android 에뮬레이터의 SafeWay 앱에는 푸시 서버 주소를 아래처럼 저장합니다.

```text
http://10.0.2.2:8080
```

실제 휴대폰에서 테스트할 때는 같은 와이파이의 PC IP 또는 HTTPS 배포 주소를 사용합니다.
현재 개발용 Android 네트워크 설정은 HTTP도 허용합니다. 민감한 위치·연동 정보가 오가므로 기기 간 시험에는 전용 HTTPS 주소와 합성 데이터를 사용하세요.

## API

```http
POST /guardians/pairing-code
Content-Type: application/json
```

보호자 기기에서 6자리 연동 코드를 만듭니다. 기기에서 생성한 monitorKey를 저장해 두고 이 기기에서만 사용합니다. 코드는 10분 내에 한 번만 사용할 수 있고 새로 발급하면 이전 코드는 만료됩니다.

```json
{
  "guardianName": "엄마",
  "guardianPhone": "01012345678",
  "guardianRelation": "부모님",
  "monitorKey": "<guardian-device-generated-uuid>",
  "guardianToken": "guardian-device-fcm-token"
}
```

```http
POST /guardians/link
Content-Type: application/json
```

사용자 기기에서 6자리 코드를 입력합니다. 응답의 guardianToken과 linkId를 함께 저장합니다. 진행 중인 귀가가 있으면 먼저 귀가를 완료한 뒤 연동을 교체합니다.

```json
{
  "code": "123456"
}
```

```http
POST /routes/compute
Content-Type: application/json
```

```json
{
  "origin": { "latitude": 37.5665, "longitude": 126.978 },
  "destination": { "latitude": 37.5701, "longitude": 126.982 },
  "routeMode": "BROAD_FIRST",
  "waypoints": [
    { "latitude": 37.568, "longitude": 126.98 }
  ]
}
```

`routeMode`은 `BROAD_FIRST`(큰길 우선), `SHORTEST`(최단 길), `ACCESSIBLE`(편안한 길) 중 하나입니다. 생략하면 `BROAD_FIRST`를 사용합니다.

응답:

```json
{
  "ok": true,
  "encodedPolyline": "...",
  "distanceMeters": 780,
  "duration": "620s"
}
```

### 귀가 사건과 갱신

서버와 두 앱을 같은 버전으로 사용하세요. 새 연동에는 발송자용 `linkId`와 보호자 기기에서 보관하는 `monitorKey`가 따로 필요합니다. 기기 키는 코드 발급 전에 생성하며 상대 앱으로 넘기지 않습니다. 앱의 `guardianToken`은 보호자 FCM 주소입니다. 키·토큰의 실제 값은 로그나 저장소에 남기지 마세요.

| 요청 | 추가로 필요한 값 | 동작 |
|---|---|---|
| `POST /alerts/return-started` | `tripId`, `startedAt`, `eventId` | 시작을 귀가별로 한 번 기록합니다. 공유된 `expectedMinutes`가 1~1440분이면 예정 시각을 한 번 계산합니다. |
| `POST /alerts/return-location-update` | `tripId`, `startedAt`, `positionSeq` | 위치만 갱신합니다. `fixAt`은 좌표 측정 시각입니다. |
| `POST /alerts/return-route-update` | 위 갱신과 동일 | 기존 세션의 경로 정보만 바꿉니다. |
| `POST /alerts/route-deviation` | 귀가 식별 값, `eventId`, `offRouteMeters` | 경로 이탈 사건을 기록합니다. |
| `POST /alerts/ai-danger` | 귀가 식별 값과 `eventId` | 귀가 밖의 독립 사건은 `standalone=true`와 빈 `tripId`를 사용합니다. |
| `POST /alerts/return-completed` | 귀가 식별 값, `eventId`, `durationMinutes` | 완료 후에는 같은 귀가의 갱신을 거부합니다. |
| `POST /alerts/test` | 발송자 키만 사용 | 테스트 푸시는 상태·이력·확인 시각을 변경하지 않습니다. |

위 요청은 공통으로 `guardianToken`과 `linkId`를 보냅니다. 같은 사건을 다시 요청할 때 `eventId`를 바꾸지 마세요. `startedAt`과 `fixAt` 등 시각은 Unix 밀리초입니다. 아래 값은 형식을 설명하기 위한 가상의 값입니다. 실행 시 현재 시각과 테스트용 연동 정보를 사용합니다.

```json
{
  "guardianToken": "<guardian-token>",
  "linkId": "<sender-link-id>",
  "tripId": "<trip-uuid>",
  "eventId": "<trip-uuid>:start",
  "startedAt": 1797235200000,
  "expectedMinutes": 20,
  "positionSeq": 1,
  "shareLocation": true,
  "fixAt": 1797235200000,
  "latitude": "37.0000000",
  "longitude": "127.0000000"
}
```

좌표·경로 필드는 갱신 시 공유를 허용한 현재 값을 묶어 보냅니다. `positionSeq`는 귀가 안에서 단조 증가합니다. 요청이 역순으로 도착하면 이전 경로와 위치는 반영하지 않습니다. 이미 닫힌 귀가나 오래된 요청은 409, 연동 키 불일치는 403, 형식 오류는 400, 저장 장애는 503으로 구분합니다. 기존에 처리한 같은 사건은 `duplicate=true`로 다시 응답할 수 있습니다.

### 보호자 모니터와 확인

| 요청 | `guardianToken` 외 입력 | 결과 |
|---|---|---|
| `POST /guardians/status` | `monitorKey`, 선택적으로 `knownVersion` | 최신 상태와 최근 사건 최대 120개. 같은 버전에는 `unchanged=true` |
| `POST /guardians/confirm` | `monitorKey`, `tripId`, `eventId` | 화면에 표시한 최신 사건의 최초 확인 시각을 기록합니다. 오래된 사건은 409입니다. |
| `POST /guardians/delivery` | `linkId`, `tripId` | 발송자에게 현재 사건의 전달 상태와 확인 시각만 반환합니다. |
| `POST /guardians/retry` | `linkId`, `tripId`, `eventId` | 15분 안에 최신 실패 건을 수동으로 다시 요청합니다. 만료된 실패 건은 410입니다. |
| `POST /guardians/unlink` | `linkId` | 좌표·이력·예약 요청을 제거하고 늦은 요청을 차단합니다. |

응답에서 `ok=true`는 서버 처리가 성공한 경우입니다. `delivery`는 `pending`, `retrying`, `accepted`, `failed`를 구별합니다. `accepted`는 FCM 발송 요청 접수입니다. 보호자가 직접 확인하면 `acknowledgedAt`이 양수가 됩니다. 새 사건이 발생하면 다시 확인할 수 있습니다.

서버는 시작할 때와 이후 5초 간격으로 도착 예정 시각과 재시도 대기 건을 검사합니다. 각 사건의 최초 발송이 실패하면 5초, 15초, 45초씩 기다려 추가로 최대 3회 요청합니다. 다음 검사 시점에 실행하므로 실제 간격에는 차이가 있습니다. 새 사건이 오면 최신 사건을 우선하고 현재 위험 상태를 함께 보냅니다. 확인·완료·연동 해제에 따라 과거 발송을 중단합니다.

`SAFEWAY_DATA_DIR`이 가리키는 디렉터리의 `guardian-return-states.json`에 상태와 재시도 정보를 저장합니다. 설정을 생략하면 `server/data`를 사용합니다. 파일을 여러 서버 프로세스가 동시에 작성하지 않도록 하세요. 서버 실행과 별개로 `server` 디렉터리에서 `npm test`를 실행하면 실제 FCM 발송 없이 검사할 수 있습니다.


```http
POST /ai/chat
Content-Type: application/json
```

```json
{
  "mode": "보호자",
  "userText": "누가 계속 따라오는 것 같아요",
  "messages": [
    { "role": "assistant", "content": "지금 어디쯤이야? 주변은 밝아?" },
    { "role": "user", "content": "누가 계속 따라오는 것 같아요" }
  ]
}
```

응답:

```json
{
  "ok": true,
  "reply": "가까운 편의점이나 사람이 많은 곳으로 바로 이동하세요. 위험하면 즉시 112 또는 보호자에게 연락하세요.",
  "danger": true,
  "safetyAction": "call_112",
  "summary": "귀가 중 뒤따라오는 사람에 대한 불안을 표현해 밝은 장소 이동과 긴급 연락을 안내함"
}
```

```http
POST /ai/summary
Content-Type: application/json
```

```json
{
  "messages": [
    { "role": "assistant", "content": "지금 어디쯤이야? 주변은 밝아?" },
    { "role": "user", "content": "골목이 어두워서 무서워요" }
  ]
}
```

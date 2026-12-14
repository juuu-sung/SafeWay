require("dotenv").config();

const https = require("https");
const express = require("express");
const admin = require("firebase-admin");
const { fileStore, registerGuardians } = require("./guardian");
const path = require("path");
const { URLSearchParams } = require("url");

const app = express();
app.use(express.json({ limit: "64kb" }));

const DATA_DIR = process.env.SAFEWAY_DATA_DIR || path.join(__dirname, "..", "data");
function initFirebase() {
  if (admin.apps.length > 0) {
    return;
  }

  const serviceAccountJson = process.env.FIREBASE_SERVICE_ACCOUNT_JSON;
  if (serviceAccountJson) {
    admin.initializeApp({
      credential: admin.credential.cert(JSON.parse(serviceAccountJson)),
    });
    return;
  }

  admin.initializeApp();
}

function optionalString(value) {
  return typeof value === "string" ? value.trim() : "";
}

function optionalNumber(value) {
  const number = Number(value);
  return Number.isFinite(number) ? number : null;
}

function toRadians(value) {
  return (value * Math.PI) / 180;
}

function estimateDistanceMeters(originLatitude, originLongitude, destinationLatitude, destinationLongitude) {
  const earthRadiusMeters = 6371000;
  const deltaLatitude = toRadians(destinationLatitude - originLatitude);
  const deltaLongitude = toRadians(destinationLongitude - originLongitude);
  const originRadians = toRadians(originLatitude);
  const destinationRadians = toRadians(destinationLatitude);
  const a =
    Math.sin(deltaLatitude / 2) * Math.sin(deltaLatitude / 2) +
    Math.cos(originRadians) *
      Math.cos(destinationRadians) *
      Math.sin(deltaLongitude / 2) *
      Math.sin(deltaLongitude / 2);
  const c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
  return Math.round(earthRadiusMeters * c);
}

function encodePolyline(points) {
  let previousLatitude = 0;
  let previousLongitude = 0;
  let encoded = "";

  for (const point of points) {
    const latitude = Math.round(point.latitude * 1e5);
    const longitude = Math.round(point.longitude * 1e5);
    encoded += encodePolylineValue(latitude - previousLatitude);
    encoded += encodePolylineValue(longitude - previousLongitude);
    previousLatitude = latitude;
    previousLongitude = longitude;
  }

  return encoded;
}

function encodePolylineValue(value) {
  let coordinate = value < 0 ? ~(value << 1) : value << 1;
  let encoded = "";
  while (coordinate >= 0x20) {
    encoded += String.fromCharCode((0x20 | (coordinate & 0x1f)) + 63);
    coordinate >>= 5;
  }
  encoded += String.fromCharCode(coordinate + 63);
  return encoded;
}

function buildFallbackRoute(originLatitude, originLongitude, destinationLatitude, destinationLongitude, reason) {
  const distanceMeters = estimateDistanceMeters(
    originLatitude,
    originLongitude,
    destinationLatitude,
    destinationLongitude
  );
  const durationSeconds = Math.max(60, Math.round(distanceMeters / 1.2));
  return {
    ok: true,
    encodedPolyline: encodePolyline([
      { latitude: originLatitude, longitude: originLongitude },
      { latitude: destinationLatitude, longitude: destinationLongitude },
    ]),
    points: [
      { latitude: originLatitude, longitude: originLongitude },
      { latitude: destinationLatitude, longitude: destinationLongitude },
    ],
    distanceMeters,
    duration: `${durationSeconds}s`,
    fallback: true,
    routeMode: "line",
    fallbackReason: reason || "Kakao Map API did not return a walking route",
  };
}

function postJson(url, headers, payload) {
  return new Promise((resolve, reject) => {
    const body = JSON.stringify(payload);
    const request = https.request(
      url,
      {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          "Content-Length": Buffer.byteLength(body),
          ...headers,
        },
      },
      (response) => {
        let data = "";
        response.setEncoding("utf8");
        response.on("data", (chunk) => {
          data += chunk;
        });
        response.on("end", () => {
          let json = {};
          try {
            json = data ? JSON.parse(data) : {};
          } catch (error) {
            reject(new Error(`Invalid JSON response: ${error.message}`));
            return;
          }
          resolve({ statusCode: response.statusCode || 0, json });
        });
      }
    );

    request.setTimeout(12000, () => {
      request.destroy(new Error("POST request timed out"));
    });
    request.on("error", reject);
    request.write(body);
    request.end();
  });
}

function getJson(url, headers) {
  return new Promise((resolve, reject) => {
    const request = https.get(
      url,
      {
        headers,
      },
      (response) => {
        let data = "";
        response.setEncoding("utf8");
        response.on("data", (chunk) => {
          data += chunk;
        });
        response.on("end", () => {
          let json = {};
          try {
            json = data ? JSON.parse(data) : {};
          } catch (error) {
            reject(new Error(`Invalid JSON response: ${error.message}`));
            return;
          }
          resolve({ statusCode: response.statusCode || 0, json });
        });
      }
    );

    request.setTimeout(12000, () => {
      request.destroy(new Error("GET request timed out"));
    });
    request.on("error", reject);
  });
}

function parseWaypoints(value) {
  if (!Array.isArray(value)) {
    return [];
  }
  return value
    .slice(0, 5)
    .map((point) => ({
      latitude: optionalNumber(point && point.latitude),
      longitude: optionalNumber(point && point.longitude),
    }))
    .filter((point) => point.latitude !== null && point.longitude !== null);
}

const KAKAO_WALK_ROUTE_MODES = new Set(["BROAD_FIRST", "SHORTEST", "ACCESSIBLE"]);

function parseRouteMode(value) {
  const mode = optionalString(value).toUpperCase();
  return KAKAO_WALK_ROUTE_MODES.has(mode) ? mode : "BROAD_FIRST";
}

function appendUniquePoint(points, longitudeValue, latitudeValue) {
  const longitude = optionalNumber(longitudeValue);
  const latitude = optionalNumber(latitudeValue);
  if (latitude === null || longitude === null) {
    return;
  }
  const previous = points[points.length - 1];
  if (previous && previous.latitude === latitude && previous.longitude === longitude) {
    return;
  }
  points.push({ latitude, longitude });
}

function kakaoMapWalkSteps(route) {
  const steps = [];
  const legs = Array.isArray(route && route.legs) ? route.legs : [];
  for (const leg of legs) {
    if (Array.isArray(leg && leg.steps)) {
      steps.push(...leg.steps);
    }
  }
  return steps;
}

function extractKakaoMapWalkPoints(route) {
  const points = [];
  for (const step of kakaoMapWalkSteps(route)) {
    const path = step && step.path ? step.path : {};
    const pathPoints = Array.isArray(path.points) ? path.points : [];
    for (const point of pathPoints) {
      if (Array.isArray(point) && point.length >= 2) {
        appendUniquePoint(points, point[0], point[1]);
      }
    }
  }
  return points;
}

function extractKakaoMapWalkGuides(route) {
  const guides = [];
  for (const step of kakaoMapWalkSteps(route)) {
    const properties = step && step.properties ? step.properties : {};
    const text = optionalString(properties.guidance);
    if (!text) {
      continue;
    }

    const path = step && step.path ? step.path : {};
    const firstPoint = Array.isArray(path.points) && Array.isArray(path.points[0])
      ? path.points[0]
      : [];
    const longitude = optionalNumber(properties.x) ?? optionalNumber(firstPoint[0]);
    const latitude = optionalNumber(properties.y) ?? optionalNumber(firstPoint[1]);
    if (latitude === null || longitude === null) {
      continue;
    }

    guides.push({
      latitude,
      longitude,
      text,
      distanceMeters: optionalNumber(properties.distance) || 0,
      durationSeconds: optionalNumber(properties.time) || 0,
    });
  }
  return guides;
}

function buildKakaoMapWalkingRoute(route, routeMode, waypointCount) {
  const points = extractKakaoMapWalkPoints(route);
  if (points.length < 2) {
    return null;
  }
  const properties = route && route.properties ? route.properties : {};
  return {
    ok: true,
    encodedPolyline: encodePolyline(points),
    distanceMeters: optionalNumber(properties.totalDistance) || 0,
    duration: `${optionalNumber(properties.totalTime) || 0}s`,
    fallback: false,
    source: "kakao_map_walking",
    routeMode,
    waypointCount,
    landingUrl: optionalString(properties.landingUrl),
    points,
    guides: extractKakaoMapWalkGuides(route),
  };
}

async function computeRouteWithKakaoMapWalkingApi(
  apiKey,
  originLatitude,
  originLongitude,
  destinationLatitude,
  destinationLongitude,
  waypoints,
  routeMode
) {
  const params = new URLSearchParams({
    start_x: String(originLongitude),
    start_y: String(originLatitude),
    end_x: String(destinationLongitude),
    end_y: String(destinationLatitude),
    input_coord: "WGS84",
    output_coord: "WGS84",
    route_mode: routeMode,
  });
  if (waypoints.length > 0) {
    params.set("via_x", waypoints.map((point) => point.longitude).join(","));
    params.set("via_y", waypoints.map((point) => point.latitude).join(","));
  }

  const kakaoResponse = await getJson(`https://dapi.kakao.com/v2/routing/walk?${params}`, {
    Accept: "application/json",
    Authorization: `KakaoAK ${apiKey}`,
  });
  if (kakaoResponse.statusCode < 200 || kakaoResponse.statusCode >= 300) {
    return {
      route: null,
      reason:
        optionalString(kakaoResponse.json.msg) ||
        optionalString(kakaoResponse.json.message) ||
        `Kakao Map walking route request failed: ${kakaoResponse.statusCode}`,
    };
  }

  if (optionalString(kakaoResponse.json.status) !== "OK" || !kakaoResponse.json.route) {
    return {
      route: null,
      reason: optionalString(kakaoResponse.json.status) || "Kakao Map walking route returned no route",
    };
  }

  const routeBody = buildKakaoMapWalkingRoute(kakaoResponse.json.route, routeMode, waypoints.length);
  return routeBody
    ? { route: routeBody, reason: "" }
    : { route: null, reason: "Kakao Map walking route returned no geometry" };
}

function getOpenAiModel() {
  return optionalString(process.env.OPENAI_MODEL) || "gpt-5.2";
}

function getOpenAiTtsModel() {
  return optionalString(process.env.OPENAI_TTS_MODEL) || "gpt-4o-mini-tts";
}

function getOpenAiTtsVoice() {
  return optionalString(process.env.OPENAI_TTS_VOICE) || "marin";
}

function getModeTtsVoice(envName, fallbackVoice) {
  return optionalString(process.env[envName]) || optionalString(process.env.OPENAI_TTS_VOICE) || fallbackVoice;
}

function getModeTtsSpeed(envName, fallbackSpeed) {
  const value = optionalNumber(process.env[envName]);
  const globalValue = optionalNumber(process.env.OPENAI_TTS_SPEED);
  const speed = value || globalValue || fallbackSpeed;
  return Math.max(0.25, Math.min(4.0, speed));
}

function getOpenAiTtsProfile(mode) {
  const normalizedMode = optionalString(mode) || "보호자";
  const profiles = {
    보호자: {
      voice: getModeTtsVoice("OPENAI_TTS_VOICE_GUARDIAN", "cedar"),
      speed: getModeTtsSpeed("OPENAI_TTS_SPEED_GUARDIAN", 0.95),
      roleInstruction:
        "Sound like a calm trusted parent or guardian. Warm, steady, protective, and reassuring without sounding dramatic.",
    },
    친구: {
      voice: getModeTtsVoice("OPENAI_TTS_VOICE_FRIEND", "marin"),
      speed: getModeTtsSpeed("OPENAI_TTS_SPEED_FRIEND", 1.03),
      roleInstruction:
        "Sound like a close friend on a casual phone call. Friendly, relaxed, lightly upbeat, and natural.",
    },
    남자친구: {
      voice: getModeTtsVoice("OPENAI_TTS_VOICE_BOYFRIEND", "onyx"),
      speed: getModeTtsSpeed("OPENAI_TTS_SPEED_BOYFRIEND", 0.96),
      roleInstruction:
        "Sound like a caring boyfriend. Low, steady, close, and reassuring, but not overly romantic or theatrical.",
    },
    여자친구: {
      voice: getModeTtsVoice("OPENAI_TTS_VOICE_GIRLFRIEND", "nova"),
      speed: getModeTtsSpeed("OPENAI_TTS_SPEED_GIRLFRIEND", 1.02),
      roleInstruction:
        "Sound like a caring girlfriend. Soft, close, warm, and comforting, but still clear and practical.",
    },
    안내: {
      voice: getModeTtsVoice("OPENAI_TTS_VOICE_GUIDE", "sage"),
      speed: getModeTtsSpeed("OPENAI_TTS_SPEED_GUIDE", 0.98),
      roleInstruction:
        "Sound like a calm safety guide. Clear, concise, objective, and action-focused without sounding robotic.",
    },
  };
  return profiles[normalizedMode] || {
    voice: getOpenAiTtsVoice(),
    speed: getModeTtsSpeed("OPENAI_TTS_SPEED", 1.0),
    roleInstruction: "Sound natural, warm, and calm for a Korean safety phone call.",
  };
}

function extractOutputText(json) {
  if (typeof json.output_text === "string") {
    return json.output_text.trim();
  }
  if (!Array.isArray(json.output)) {
    return "";
  }
  return json.output
    .flatMap((item) => (Array.isArray(item.content) ? item.content : []))
    .map((content) => content.text || content.output_text || "")
    .join("")
    .trim();
}

function extractJsonObject(text) {
  const trimmed = optionalString(text)
    .replace(/^```json\s*/i, "")
    .replace(/^```\s*/i, "")
    .replace(/```$/i, "")
    .trim();
  try {
    return JSON.parse(trimmed);
  } catch (error) {
    const match = trimmed.match(/\{[\s\S]*\}/);
    if (!match) {
      return null;
    }
    try {
      return JSON.parse(match[0]);
    } catch (nestedError) {
      return null;
    }
  }
}

async function callOpenAiResponses(instructions, input, maxOutputTokens) {
  const apiKey = optionalString(process.env.OPENAI_API_KEY);
  if (!apiKey) {
    const error = new Error("OPENAI_API_KEY is required");
    error.statusCode = 500;
    throw error;
  }

  const response = await postJson(
    "https://api.openai.com/v1/responses",
    {
      Authorization: `Bearer ${apiKey}`,
    },
    {
      model: getOpenAiModel(),
      instructions,
      input,
      max_output_tokens: maxOutputTokens,
    }
  );

  if (response.statusCode < 200 || response.statusCode >= 300) {
    const error = new Error(
      (response.json.error && response.json.error.message) || `OpenAI request failed: ${response.statusCode}`
    );
    error.statusCode = response.statusCode;
    throw error;
  }

  return extractOutputText(response.json);
}

async function callOpenAiSpeech(input, mode) {
  const apiKey = optionalString(process.env.OPENAI_API_KEY);
  if (!apiKey) {
    const error = new Error("OPENAI_API_KEY is required");
    error.statusCode = 500;
    throw error;
  }

  const text = optionalString(input);
  if (!text) {
    const error = new Error("input is required");
    error.statusCode = 400;
    throw error;
  }

  const profile = getOpenAiTtsProfile(mode);
  const instructions = [
    "Speak in natural Korean for a phone-call style safety companion.",
    "Use a warm, calm, conversational tone with gentle intonation.",
    "Keep the pace moderate and pronunciation clear.",
    "Do not sound like an announcement, narrator, robot, or formal report.",
    "When reading 112, pronounce it as Korean emergency digits, 일 일이.",
    profile.roleInstruction,
    `Current relationship mode: ${optionalString(mode) || "보호자"}.`,
  ].join(" ");

  return postBinary(
    "https://api.openai.com/v1/audio/speech",
    {
      Authorization: `Bearer ${apiKey}`,
    },
    {
      model: getOpenAiTtsModel(),
      voice: profile.voice,
      input: text.slice(0, 4096),
      instructions,
      response_format: "mp3",
      speed: profile.speed,
    }
  );
}

function postBinary(url, headers, payload) {
  return new Promise((resolve, reject) => {
    const body = JSON.stringify(payload);
    const request = https.request(
      url,
      {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          "Content-Length": Buffer.byteLength(body),
          ...headers,
        },
      },
      (response) => {
        const chunks = [];
        response.on("data", (chunk) => chunks.push(chunk));
        response.on("end", () => {
          const buffer = Buffer.concat(chunks);
          if (response.statusCode >= 200 && response.statusCode < 300) {
            resolve(buffer);
            return;
          }

          let message = `OpenAI speech request failed with status ${response.statusCode}`;
          try {
            const parsed = JSON.parse(buffer.toString("utf8"));
            message = parsed.error?.message || parsed.message || message;
          } catch (ignored) {
            const text = buffer.toString("utf8").trim();
            if (text) {
              message = text;
            }
          }
          const error = new Error(message);
          error.statusCode = response.statusCode;
          reject(error);
        });
      }
    );

    request.on("error", reject);
    request.write(body);
    request.end();
  });
}

function normalizeConversationMessages(messages) {
  if (!Array.isArray(messages)) {
    return [];
  }
  return messages
    .slice(-10)
    .map((message) => ({
      role: optionalString(message.role),
      content: optionalString(message.content),
    }))
    .filter((message) => ["user", "assistant"].includes(message.role) && message.content);
}

const AI_CHAT_INSTRUCTIONS = [
  "You are SafeWay, a Korean safety companion for a user walking home.",
  "The user may be pretending to be on a normal phone call so nearby people believe someone is with them.",
  "Keep replies natural for a voice call, short enough to speak aloud, and never mention that you are pretending unless the user asks.",
  "Write like spoken Korean, not written instructions. Avoid bullet-like phrasing, parentheses, symbols, URLs, and stiff report-style wording.",
  "Use short clauses with commas or periods so Android TTS has natural pauses.",
  "If mentioning the Korean emergency number, write it as 112 in JSON; the app will pronounce it naturally.",
  "Follow the requested mode exactly:",
  "- 보호자: concerned but calm, like a parent or trusted guardian. Give warm reassurance plus concrete safety actions.",
  "- 친구: casual and supportive, like a friend walking with the user. Use comfortable informal Korean.",
  "- 남자친구: close and steady, like a caring boyfriend. Be reassuring without being overly romantic or distracting.",
  "- 여자친구: close and steady, like a caring girlfriend. Be reassuring without being overly romantic or distracting.",
  "- 안내: objective and action-focused. Use less emotion and more direct safety instructions.",
  "If the user expresses fear, being followed, threat, injury, coercion, or asks for help, classify danger=true.",
  "For danger=true, prioritize moving to a bright public place, contacting a guardian, and calling 112 for immediate risk.",
  "Do not pretend to be police or emergency services. Do not tell the user to confront a suspicious person.",
  "If the user asks to call 112 or a guardian, set safetyAction to call_112 or call_guardian.",
  "Return JSON only with keys: reply, danger, safetyAction, summary.",
  "reply must be one or two short Korean sentences suitable for TTS.",
  "safetyAction must be one of normal, move_bright, call_guardian, call_112.",
  "summary must be one Korean sentence that can be saved in a return record.",
].join("\n");

const AI_SUMMARY_INSTRUCTIONS = [
  "Summarize a SafeWay walking-home AI companion conversation in Korean.",
  "Return JSON only with key summary.",
  "The summary must be one concise sentence for a return record.",
  "Mention danger guidance only if the conversation included fear, stalking, threat, or emergency advice.",
].join("\n");

app.get("/health", (req, res) => {
  res.json({ ok: true, service: "safeway-push-server" });
});

app.post("/ai/chat", async (req, res) => {
  const userText = optionalString(req.body.userText);
  const mode = optionalString(req.body.mode) || "보호자";
  const messages = normalizeConversationMessages(req.body.messages);

  if (!userText) {
    res.status(400).json({ ok: false, error: "userText is required" });
    return;
  }

  try {
    const outputText = await callOpenAiResponses(
      AI_CHAT_INSTRUCTIONS,
      JSON.stringify(
        {
          mode,
          userText,
          recentMessages: messages,
        },
        null,
        2
      ),
      500
    );
    const parsed = extractJsonObject(outputText) || {};
    const reply = optionalString(parsed.reply) || outputText || "지금은 밝고 사람이 많은 곳으로 이동하세요.";
    res.json({
      ok: true,
      reply,
      danger: Boolean(parsed.danger),
      safetyAction: optionalString(parsed.safetyAction) || "normal",
      summary: optionalString(parsed.summary) || "귀가 중 AI 안심 동행 대화를 진행함",
      model: getOpenAiModel(),
    });
  } catch (error) {
    console.error("OpenAI chat failed", error);
    res.status(error.statusCode || 500).json({
      ok: false,
      error: "OpenAI chat failed",
      detail: error.message,
    });
  }
});

app.post("/ai/speech", async (req, res) => {
  const input = optionalString(req.body.input);
  const mode = optionalString(req.body.mode) || "보호자";

  if (!input) {
    res.status(400).json({ ok: false, error: "input is required" });
    return;
  }

  try {
    const audio = await callOpenAiSpeech(input, mode);
    res.setHeader("Content-Type", "audio/mpeg");
    res.setHeader("Cache-Control", "no-store");
    res.send(audio);
  } catch (error) {
    console.error("OpenAI speech failed", error);
    res.status(error.statusCode || 500).json({
      ok: false,
      error: "OpenAI speech failed",
      detail: error.message,
    });
  }
});

app.post("/ai/summary", async (req, res) => {
  const messages = normalizeConversationMessages(req.body.messages);
  if (messages.length === 0) {
    res.status(400).json({ ok: false, error: "messages are required" });
    return;
  }

  try {
    const outputText = await callOpenAiResponses(
      AI_SUMMARY_INSTRUCTIONS,
      JSON.stringify({ messages }, null, 2),
      220
    );
    const parsed = extractJsonObject(outputText) || {};
    res.json({
      ok: true,
      summary: optionalString(parsed.summary) || outputText || "귀가 중 AI 안심 동행 통화를 사용함",
      model: getOpenAiModel(),
    });
  } catch (error) {
    console.error("OpenAI summary failed", error);
    res.status(error.statusCode || 500).json({
      ok: false,
      error: "OpenAI summary failed",
      detail: error.message,
    });
  }
});

app.post("/routes/compute", async (req, res) => {
  const apiKey = optionalString(process.env.KAKAO_REST_API_KEY);
  if (!apiKey) {
    res.status(500).json({ ok: false, error: "KAKAO_REST_API_KEY is required" });
    return;
  }

  const origin = req.body.origin || {};
  const destination = req.body.destination || {};
  const waypoints = parseWaypoints(req.body.waypoints);
  const routeMode = parseRouteMode(req.body.routeMode);
  const originLatitude = optionalNumber(origin.latitude);
  const originLongitude = optionalNumber(origin.longitude);
  const destinationLatitude = optionalNumber(destination.latitude);
  const destinationLongitude = optionalNumber(destination.longitude);

  if (
    originLatitude === null ||
    originLongitude === null ||
    destinationLatitude === null ||
    destinationLongitude === null
  ) {
    res.status(400).json({ ok: false, error: "origin and destination latitude/longitude are required" });
    return;
  }

  try {
    const walkingResult = await computeRouteWithKakaoMapWalkingApi(
      apiKey,
      originLatitude,
      originLongitude,
      destinationLatitude,
      destinationLongitude,
      waypoints,
      routeMode
    );
    if (walkingResult.route) {
      res.json(walkingResult.route);
      return;
    }

    res.json(
      buildFallbackRoute(
        originLatitude,
        originLongitude,
        destinationLatitude,
        destinationLongitude,
        walkingResult.reason
      )
    );
  } catch (error) {
    console.error("Kakao Map walking route API failed", error);
    res.status(500).json({
      ok: false,
      error: "Kakao Map walking route API failed",
      detail: error.message,
    });
  }
});

const guardians = registerGuardians(app, {
  store: fileStore(DATA_DIR),
  send(message) {
    initFirebase();
    return admin.messaging().send(message);
  },
});
function processGuardianTimers() {
  guardians.tick().catch(error => console.error("Guardian timer error", error.name));
}
processGuardianTimers();
setInterval(processGuardianTimers, 5000).unref();

const port = Number(process.env.PORT || 8080);
const host = process.env.HOST || "0.0.0.0";
app.listen(port, host, () => {
  console.log(`SafeWay push server listening on ${host}:${port}`);
});

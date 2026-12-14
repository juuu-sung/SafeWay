"use strict";

// Line-delimited JSON over pipes only. The production handlers never open an HTTP listener.
const { createInterface } = require("node:readline");
const { registerGuardians } = require("../../server/src/guardian");
const routes = new Map();
const pushes = [];
let offline = false;
let advance = 0;
const service = registerGuardians({ post: (url, route) => routes.set(url, route) }, {
  store: { load: () => ({}), save() {} },
  send: async message => {
    if (offline) throw new Error("simulated FCM outage");
    pushes.push(message.data);
  },
  now: () => Date.now() + advance,
  log() {},
});

async function run() {
  for await (const line of createInterface({ input: process.stdin })) {
    const { url, body } = JSON.parse(line);
    let http = 200, result;
    if (url === "/clock") {
      advance += body.advance || 0;
      offline = !!body.offline;
      await service.tick();
      result = { pushes };
    } else {
      await routes.get(url)({ body }, {
        status(code) { http = code; return this; },
        json(data) { result = data; },
      });
    }
    console.log(JSON.stringify({ http, result }));
  }
}
run().catch(error => { console.error(error); process.exitCode = 1; });

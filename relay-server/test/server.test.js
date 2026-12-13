import assert from "node:assert/strict";
import { once, on } from "node:events";
import { request } from "node:http";
import { test } from "node:test";
import { WebSocket } from "ws";
import { adaptHook } from "../src/adapters.js";
import { HARNESS_STATES, INTERACTION_STATES, normalizeTool, STATE_GROUPS, STATES } from "../src/protocol.js";
import { createRelayServer } from "../src/server.js";

const [nodeMajor, nodeMinor] = process.versions.node.split(".").map(Number);
const harnessStates = ["idle", "thinking", "working", "waiting", "done", "error"];
const interactionStates = ["held", "happy", "sleepy"];
const invalidStates = ["", "  ", null, 42, "unknown", "custom-state", "th\u0131nking", "idle\u0085"];

function assertProtocolGroups({ HARNESS_STATES, INTERACTION_STATES, STATES, STATE_GROUPS }) {
  assert.deepEqual(HARNESS_STATES, harnessStates);
  assert.deepEqual(INTERACTION_STATES, interactionStates);
  assert.deepEqual(STATES, [...harnessStates, ...interactionStates]);
  assert.deepEqual(STATE_GROUPS, [
    { label: "基础 Harness 状态", states: HARNESS_STATES },
    { label: "交互拓展状态", states: INTERACTION_STATES },
  ]);
}

async function start(t) {
  const server = createRelayServer().listen(0, "127.0.0.1");
  await once(server, "listening");
  const base = `http://127.0.0.1:${server.address().port}`;
  const sockets = [];
  t.after(async () => {
    await Promise.all(sockets.map(async (ws) => {
      if (ws.readyState === WebSocket.CLOSED) return;
      const closed = once(ws, "close");
      ws.terminate();
      await closed;
    }));
    await new Promise((resolve) => server.close(resolve));
  });
  return {
    base,
    async post(path, body) {
      const response = await fetch(base + path, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(body),
      });
      return { code: response.status, body: await response.json() };
    },
    async connect(query = "") {
      const ws = new WebSocket(base.replace("http:", "ws:") + "/ws" + query);
      sockets.push(ws);
      const messages = on(ws, "message", { signal: AbortSignal.timeout(5000), close: ["close"] });
      await once(ws, "open");
      return {
        ws,
        async next() {
          const { value, done } = await messages.next();
          assert.equal(done, false, "WebSocket closed before receiving a message");
          return JSON.parse(value[0].toString());
        },
        send(message) {
          ws.send(JSON.stringify(message));
        },
      };
    },
  };
}

test("tool normalization keeps arbitrary IDs and resolves all built-in aliases", () => {
  const groups = {
    dsh: ["dsh", "DeepSeek", "  DeepSeek__Harness  ", "deepseekharness", "DeepSeekHarness", "\uFEFFDeepSeek\u2003Harness\u00A0"],
    codex: ["CoDeX", "OpenAI Codex", "codex-cli", "--OpenAI_- Codex__"],
    "claude-code": ["claude-code", "  CLAUDE ", "claudecode", "claude\u2028code"],
    antigravity: ["antigravity", "Antigravity", "Google Antigravity", "agy"],
    "my-custom-tool": ["  My\t__Custom  Tool  "],
    cursor: ["CURSOR"],
    opencode: ["opencode"],
    "": ["  ", "___", "---", 12, null],
  };
  for (const [expected, inputs] of Object.entries(groups)) {
    for (const input of inputs) assert.equal(normalizeTool(input), expected);
  }
});

test("native hook mappings cover Claude Code, Codex, and dsh lifecycle events", () => {
  const claude = {
    UserPromptSubmit: "thinking", PreToolUse: "working", PostToolUse: "thinking",
    PostToolUseFailure: "error", PermissionRequest: "waiting", Notification: "waiting",
    Stop: "done", SubagentStop: "done", SessionStart: "idle", SessionEnd: "idle",
  };
  const codex = {
    "agent-turn-complete": "done", turn_complete: "done", completed: "done",
    "approval-requested": "waiting", waiting_approval: "waiting", waiting: "waiting",
    "tool-call": "working", exec: "working", command: "working", working: "working",
    "turn-started": "thinking", thinking: "thinking", reasoning: "thinking",
    error: "error", failed: "error", idle: "idle", "session-start": "idle", "session-end": "idle",
  };
  for (const [event, state] of Object.entries(claude)) {
    assert.equal(adaptHook("claude-code", { hook_event_name: event }).state, state, event);
    assert.equal(adaptHook("dsh", { event }).state, state, event);
  }
  for (const [type, state] of Object.entries(codex)) {
    assert.equal(adaptHook("codex", { type }).state, state, type);
    assert.equal(adaptHook("dsh", { type }).state, state, type);
  }
  for (const [field, value] of Object.entries({ state: "sleepy", status: "done", event: "thinking", type: "idle" })) {
    assert.equal(adaptHook("dsh", { [field]: value }).state, value);
  }
  assert.equal(adaptHook("dsh", { event: "unknown", next: "working" }), null);
  assert.equal(adaptHook("codex", { type: "unrecognized", event: "working" }).state, "working");
  assert.equal(adaptHook("claude-code", { event: "HELD" }), null);
});

test("Node protocol exports the two ordered state groups and their combined list", () => {
  assertProtocolGroups({ HARNESS_STATES, INTERACTION_STATES, STATES, STATE_GROUPS });
});

test("HTTP normalizes reports, validates input, and exposes health and recent events", async (t) => {
  const { base, post } = await start(t);
  const result = await post("/api/status", {
    tool: "  DeepSeek Harness ", state: "working", detail: "Testing",
    event: "exec", sessionId: "session-1", timestamp: 1733490000000,
  });
  const status = {
    tool: "dsh", state: "working", detail: "Testing",
    event: "exec", sessionId: "session-1", updatedAt: 1733490000000,
  };
  assert.deepEqual(result, { code: 200, body: { ok: true, status } });
  for (const bad of [
    null, [], { state: "idle" }, { tool: " ", state: "idle" }, { tool: "dsh" },
    { tool: "dsh", state: "idle", detail: 1 },
    { tool: "dsh", state: "idle", timestamp: "123" },
    { tool: "dsh", state: "idle", timestamp: 0.5 },
    { tool: "dsh", state: "idle", timestamp: Number.MAX_SAFE_INTEGER + 1 },
  ]) {
    assert.equal((await post("/api/status", bad)).code, 400);
  }
  assert.equal((await fetch(base + "/api/status", { method: "POST", body: "{" })).status, 400);
  const preflight = await fetch(base + "/api/status", { method: "OPTIONS" });
  assert.equal(preflight.status, 204);
  assert.equal(preflight.headers.get("access-control-allow-origin"), "*");
  assert.match(preflight.headers.get("access-control-allow-methods"), /POST/);
  const response = await fetch(base + "/api/status");
  assert.equal(response.headers.get("access-control-allow-origin"), "*");
  assert.deepEqual(await response.json(), {
    ok: true, tools: { dsh: status }, clients: [], recentEvents: [{ type: "state_update", ...status }],
  });
  const { ok, uptimeMs, wsClients } = await (await fetch(base + "/api/health")).json();
  assert.equal(ok, true);
  assert.ok(uptimeMs >= 0);
  assert.equal(wsClients, 0);
});

test("HTTP accepts and broadcasts exactly the nine normalized standard states", async (t) => {
  const { post, connect } = await start(t);
  const receiver = await connect();
  assert.deepEqual(await receiver.next(), { type: "snapshot", tools: {} });
  const samples = { idle: "IDLE", done: " Done ", held: "HELD" };
  for (const state of [...harnessStates, ...interactionStates]) {
    const result = await post("/api/status", { tool: "dsh", state: samples[state] ?? state });
    assert.equal(result.code, 200, state);
    assert.equal(result.body.status.state, state);
    assert.deepEqual(await receiver.next(), { type: "state_update", ...result.body.status });
  }
  for (const state of invalidStates) {
    assert.equal((await post("/api/status", { tool: "dsh", state })).code, 400, String(state));
  }
  receiver.send({ type: "ping", timestamp: 42 });
  assert.deepEqual(await receiver.next(), { type: "pong", timestamp: 42 });
});

test("HTTP clients requesting h2c can still use the regular HTTP API", {
  skip: nodeMajor < 24 || (nodeMajor === 24 && nodeMinor < 9) ? "Requires Node.js 24.9+" : false,
}, async (t) => {
  const { base } = await start(t);
  const response = await new Promise((resolve, reject) => {
    request(base + "/api/health", {
      headers: { Connection: "Upgrade, HTTP2-Settings", Upgrade: "h2c", "HTTP2-Settings": "" },
    }, resolve).on("error", reject).end();
  });
  assert.equal(response.statusCode, 200);
  const chunks = [];
  for await (const chunk of response) chunks.push(chunk);
  assert.equal(JSON.parse(Buffer.concat(chunks)).ok, true);
});

test("HTTP hook route uses the normalized adapter even when native events include a tool", async (t) => {
  const { base, post, connect } = await start(t);
  const receiver = await connect();
  assert.deepEqual(await receiver.next(), { type: "snapshot", tools: {} });
  const claude = await post("/api/hooks/CLAUDE", {
    hook_event_name: "PreToolUse", tool_name: "Bash", session_id: "session-2",
  });
  assert.equal(claude.code, 200);
  assert.deepEqual(claude.body.status, {
    tool: "claude-code", state: "working", detail: "Bash", event: "PreToolUse",
    sessionId: "session-2", updatedAt: claude.body.status.updatedAt,
  });
  assert.deepEqual(await receiver.next(), { type: "state_update", ...claude.body.status });
  const codex = await post("/api/hooks/OpenAI%20Codex", {
    event: "approval-requested", tool: "Custom Tool", message: "Allow?",
  });
  assert.equal(codex.code, 200);
  assert.equal(codex.body.status.tool, "codex");
  assert.equal((await receiver.next()).tool, "codex");
  assert.equal(codex.body.status.state, "waiting");
  assert.equal(codex.body.status.detail, "Allow?");
  const dsh = await post("/api/hooks/DeepSeek_Harness", { status: "completed" });
  assert.equal(dsh.body.status.tool, "dsh");
  assert.equal(dsh.body.status.state, "done");
  assert.deepEqual(await post("/api/hooks/dsh", { type: "unexpected" }), {
    code: 200, body: { ok: true, ignored: true },
  });
  assert.equal((await post("/api/hooks/codex", [])).code, 400);
  assert.equal((await receiver.next()).tool, "dsh");
  assert.equal((await post("/api/hooks/unknown", {})).code, 404);
  const { tools, recentEvents } = await (await fetch(base + "/api/status")).json();
  assert.equal(recentEvents.length, 3);
  assert.equal(tools.dsh.state, "done");
  assert.equal(tools.codex.state, "waiting");
  assert.deepEqual(Object.keys(tools).sort(), ["claude-code", "codex", "dsh"]);
});

test("Codex and dsh hooks accept all standard states and reject invalid direct states", async (t) => {
  const { post } = await start(t);
  for (const adapter of ["codex", "dsh"]) {
    const path = `/api/hooks/${adapter}`;
    for (const state of [...harnessStates, ...interactionStates]) {
      const result = await post(path, { state: ` ${state.toUpperCase()} ` });
      assert.equal(result.code, 200, state);
      assert.equal(result.body.status.state, state);
    }
    for (const state of invalidStates) {
      assert.equal((await post(path, { state })).code, 400, String(state));
    }
    assert.equal((await post(path, { status: "CUSTOM-STATE" })).code, 400);
    assert.equal((await post(path, { status: " HAPPY " })).body.status.state, "happy");
  }
});

test("WebSocket snapshots and updates honor subscriptions and isolate tool state", async (t) => {
  const { base, post, connect } = await start(t);
  const dsh = (await post("/api/status", { tool: "dsh", state: "idle", timestamp: 1 })).body.status;
  const codex = (await post("/api/status", { tool: "codex", state: "thinking", timestamp: 2 })).body.status;
  const all = await connect();
  const filtered = await connect("?client=pico&tools=DeepSeek,dsh");
  const empty = await connect("?tools=");
  assert.deepEqual(await all.next(), { type: "snapshot", tools: { dsh, codex } });
  assert.deepEqual(await filtered.next(), { type: "snapshot", tools: { dsh } });
  assert.deepEqual(await empty.next(), { type: "snapshot", tools: {} });
  const update = (await post("/api/status", {
    tool: "codex", state: "working", detail: "Running tests", timestamp: 3,
  })).body.status;
  assert.deepEqual(await all.next(), { type: "state_update", ...update });

  // A solicited pong provides an ordered boundary for detecting unwanted broadcasts.
  for (const client of [filtered, empty]) {
    client.send({ type: "ping", timestamp: 42 });
    assert.deepEqual(await client.next(), { type: "pong", timestamp: 42 });
  }
  const { tools } = await (await fetch(base + "/api/status")).json();
  assert.deepEqual(tools, { dsh, codex: update });
  const dshUpdate = (await post("/api/status", { tool: "dsh", state: "sleepy" })).body.status;
  assert.deepEqual(await filtered.next(), { type: "state_update", ...dshUpdate });
});

test("WebSocket registration updates debug inventory and supports native ping/pong", async (t) => {
  const { base, connect } = await start(t);
  const debug = await connect("?client=debug");
  assert.equal((await debug.next()).type, "snapshot");
  assert.equal((await debug.next()).type, "clients_update");
  const pico = await connect("?client=connecting&tools=DeepSeek");
  assert.equal((await pico.next()).type, "snapshot");
  assert.equal((await debug.next()).clients.length, 2);
  pico.send({ type: "register", clientId: "pico-spatialpet", pets: [{ petId: " deepseek ", tool: "deepseek" }] });
  const update = await debug.next();
  assert.equal(update.type, "clients_update");
  const client = update.clients.find(({ clientId }) => clientId === "pico-spatialpet");
  assert.ok(client.connectedAt > 0);
  assert.equal(client.registered, true);
  assert.equal(update.clients.find(({ clientId }) => clientId === "debug").registered, false);
  assert.deepEqual(client.subscribedTools, ["dsh"]);
  assert.deepEqual(client.pets, [{ petId: "deepseek", tool: "dsh" }]);
  const inventory = await (await fetch(base + "/api/status")).json();
  assert.deepEqual(inventory.clients, update.clients);
  assert.equal((await (await fetch(base + "/api/health")).json()).wsClients, 2);
  const pong = once(pico.ws, "pong", { signal: AbortSignal.timeout(5000) });
  pico.ws.ping("heartbeat");
  assert.equal((await pong)[0].toString(), "heartbeat");
  pico.send({ type: "ping", ts: 43 });
  assert.deepEqual(await pico.next(), { type: "pong", timestamp: 43 });
  pico.send({ type: "ping", timestamp: "bad" });
  assert.deepEqual(await pico.next(), { type: "pong" });
  pico.ws.close();
  assert.deepEqual((await debug.next()).clients.map(({ clientId }) => clientId), ["debug"]);
});

test("debug assets are served and non-asset paths cannot traverse the debug directory", async (t) => {
  const { base } = await start(t);
  for (const [path, contentType] of [
    ["/debug", "text/html"], ["/debug/", "text/html"], ["/debug/index.html", "text/html"],
    ["/debug/style.css", "text/css"], ["/debug/app.js", "text/javascript"],
    ["/debug/protocol.js", "text/javascript"],
  ]) {
    const response = await fetch(base + path);
    assert.equal(response.status, 200);
    assert.match(response.headers.get("content-type"), new RegExp(contentType));
    assert.ok((await response.text()).length > 0);
  }
  for (const path of [
    "/debug/../package.json", "/debug/../api/status", "/debug/%2e%2e/package.json",
    "/debug/%2e%2e%2fpackage.json", "/debug/..%5Cpackage.json", "/debug/%252e%252e/package.json",
    "/debug/missing.js",
  ]) {
    // Node's request path preserves dot segments that fetch would canonicalize.
    const response = await new Promise((resolve, reject) => {
      request(base, { path }, resolve).on("error", reject).end();
    });
    assert.equal(response.statusCode, 404, path);
    response.resume();
    await once(response, "end");
  }
});

test("debug protocol endpoint serves an ES module with both state groups", async (t) => {
  const { base } = await start(t);
  const response = await fetch(base + "/debug/protocol.js");
  assert.equal(response.status, 200);
  assert.match(response.headers.get("content-type"), /^text\/javascript\b/);
  const source = Buffer.from(await response.text()).toString("base64");
  const protocol = await import(`data:text/javascript;base64,${source}`);
  assertProtocolGroups(protocol);
  assert.equal(protocol.normalizeState(" HELD "), "held");
});

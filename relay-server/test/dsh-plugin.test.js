import assert from "node:assert/strict";
import { test } from "node:test";
import { apply, name } from "../integrations/dsh/spatialpet-hook.mjs";

function createMockCtx() {
  const listeners = new Map();
  const optionsSeen = [];
  return {
    optionsSeen,
    listeners,
    on(eventName, fn, options) {
      optionsSeen.push({ eventName, options });
      if (!listeners.has(eventName)) listeners.set(eventName, new Set());
      listeners.get(eventName).add(fn);
      return () => {
        listeners.get(eventName)?.delete(fn);
      };
    },
    emit(eventName, ...args) {
      for (const fn of [...(listeners.get(eventName) ?? [])]) {
        fn(...args);
      }
    },
    waterfall(eventName, arg, finalNext) {
      const fns = [...(listeners.get(eventName) ?? [])];
      let idx = 0;
      const step = () => (idx < fns.length ? fns[idx++](arg, step) : finalNext());
      return step();
    },
  };
}

test("dsh Cordis plugin subscribes globally, maps events, and passes user-questions/request next()", async () => {
  assert.equal(name, "spatialpet-hook");
  const ctx = createMockCtx();
  const sent = [];
  let currentTime = 10_000;

  apply(ctx, {
    relayUrl: "http://127.0.0.1:8765/",
    tool: "dsh",
    timeoutMs: 500,
    terminalGuardMs: 3000,
    now: () => currentTime,
    fetchImpl: async (url, init) => {
      sent.push({ url, body: JSON.parse(init.body) });
      return { ok: true };
    },
  });

  assert.ok(ctx.optionsSeen.every((entry) => entry.options?.global === true));

  const session = { id: "sess-1" };
  const agent = { id: "sess-1", session };

  ctx.emit("session/event", session, { type: "turn/start", data: { turn: 1 } });
  ctx.emit("session/event", session, { type: "tool/call", data: { name: "bash" } });
  ctx.emit("session/event", session, { type: "approval/asked", data: { toolName: "bash" } });
  ctx.emit("session/event", session, { type: "approval/decided", data: { outcome: "allowed-once" } });
  ctx.emit("tools/result", { name: "bash", agent }, { isError: false });

  const questionResult = await ctx.waterfall(
    "user-questions/request",
    { agent, questions: [] },
    async () => "user-answered",
  );
  assert.equal(questionResult, "user-answered");

  ctx.emit("session/event", session, { type: "turn/end", data: { reason: { kind: "completed" } } });

  assert.deepEqual(
    sent.map((item) => [item.url, item.body.state, item.body.event, item.body.detail]),
    [
      ["http://127.0.0.1:8765/api/status", "thinking", "turn/start", ""],
      ["http://127.0.0.1:8765/api/status", "working", "tool/call", "bash"],
      ["http://127.0.0.1:8765/api/status", "waiting", "approval/asked", "bash"],
      ["http://127.0.0.1:8765/api/status", "thinking", "approval/decided", "allowed-once"],
      ["http://127.0.0.1:8765/api/status", "thinking", "tools/result", "bash"],
      ["http://127.0.0.1:8765/api/status", "waiting", "user-questions/request", "ask_user_question"],
      ["http://127.0.0.1:8765/api/status", "done", "turn/end", "completed"],
    ],
  );
});

test("dsh Cordis plugin suppresses immediate idle after done/error and clears guard on running or timeout", () => {
  const ctx = createMockCtx();
  const states = [];
  let currentTime = 50_000;

  apply(ctx, {
    terminalGuardMs: 3000,
    now: () => currentTime,
    fetchImpl: async (_url, init) => {
      states.push(JSON.parse(init.body).state);
    },
  });

  const session = { id: "sess-guard" };
  const agent = { id: "sess-guard", session };

  // Completed turn followed immediately by agent/status idle -> idle must be suppressed
  ctx.emit("session/event", session, { type: "turn/end", data: { reason: { kind: "completed" } } });
  currentTime += 50;
  ctx.emit("agent/status", { agent, status: "idle" });
  assert.deepEqual(states, ["done"]);

  // After 3000ms window passes, idle is reported
  currentTime += 3000;
  ctx.emit("agent/status", { agent, status: "idle" });
  assert.deepEqual(states, ["done", "idle"]);

  // Error followed immediately by idle -> suppressed, then running clears guard
  ctx.emit("agent/error", { agent, error: new Error("boom") });
  currentTime += 100;
  ctx.emit("agent/status", { agent, status: "idle" });
  assert.deepEqual(states, ["done", "idle", "error"]);

  currentTime += 100;
  ctx.emit("agent/status", { agent, status: "running" });
  assert.deepEqual(states, ["done", "idle", "error", "thinking"]);
});

test("dsh Cordis plugin ignores network errors silently and stops emitting on dispose", async () => {
  const ctx = createMockCtx();
  let calls = 0;

  apply(ctx, {
    fetchImpl: () => {
      calls++;
      return Promise.reject(new Error("ECONNREFUSED"));
    },
  });

  const session = { id: "sess-err" };
  assert.doesNotThrow(() => {
    ctx.emit("session/event", session, { type: "turn/start", data: { turn: 1 } });
  });
  assert.equal(calls, 1);

  ctx.emit("dispose");
  ctx.emit("session/event", session, { type: "turn/start", data: { turn: 2 } });
  assert.equal(calls, 1);

  // Give microtask queue a tick to confirm no unhandledRejection occurs.
  await new Promise((resolve) => setTimeout(resolve, 10));
});

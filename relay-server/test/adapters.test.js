import assert from "node:assert/strict";
import { test } from "node:test";
import { adaptHook } from "../src/adapters.js";
import { STATES } from "../src/protocol.js";

test("Antigravity handles the six native events, cancellation and background work", () => {
  for (const [hookEventName, extra, state] of [
    ["SessionStart", {}, "idle"], ["PreInvocation", {}, "thinking"], ["PostInvocation", {}, "thinking"],
    ["PreToolUse", { toolCall: { name: "run_command" } }, "working"],
    ["PreToolUse", { toolCall: { name: "ask_question" } }, "waiting"],
    ["PostToolUse", {}, "thinking"], ["PostToolUse", { error: "command failed" }, "error"],
    ["Stop", { fullyIdle: false }, "working"], ["Stop", { terminationReason: "ERROR" }, "error"],
    ["Stop", { terminationReason: "USER_CANCELED" }, "idle"], ["Stop", { fullyIdle: true }, "done"],
  ]) {
    const status = adaptHook("antigravity", { hookEventName, ...extra, tool: "codex", conversationId: "agy1" });
    assert.equal(status.tool, "antigravity");
    assert.equal(status.sessionId, "agy1");
    assert.equal(status.state, state, hookEventName);
  }
  assert.equal(adaptHook("antigravity", { hookEventName: "Unsupported" }), null);
});

test("codex adapter supports hooks.json hook_event_name and legacy notify events", () => {
  const hookEvents = {
    SessionStart: "idle",
    UserPromptSubmit: "thinking",
    PreToolUse: "working",
    PostToolUse: "thinking",
    PermissionRequest: "waiting",
    Notification: "waiting",
    PreCompact: "thinking",
    PostCompact: "thinking",
    SubagentStart: "working",
    SubagentStop: "thinking",
    Stop: "done",
    Interrupt: "idle",
  };
  for (const [hook_event_name, expected] of Object.entries(hookEvents)) {
    const result = adaptHook("codex", { hook_event_name, tool_name: "shell", session_id: "cx-1" });
    assert.equal(result.tool, "codex");
    assert.equal(result.state, expected, hook_event_name);
    assert.equal(result.sessionId, "cx-1");
  }

  assert.equal(adaptHook("codex", { type: "agent-turn-complete", thread_id: "th-1" }).state, "done");
  for (const state of STATES) {
    assert.equal(adaptHook("codex", { state }).state, state);
  }
});

test("claude-code adapter covers extended lifecycle events", () => {
  const events = {
    StopFailure: "error",
    Elicitation: "waiting",
    ElicitationResult: "thinking",
    SubagentStart: "working",
    PreCompact: "thinking",
    PostCompact: "thinking",
    PostToolUseFailure: "error",
  };
  for (const [hook_event_name, expected] of Object.entries(events)) {
    assert.equal(adaptHook("claude-code", { hook_event_name }).state, expected, hook_event_name);
  }
});

test("dsh adapter supports native Cordis events, compound payloads, and standard 9 states", () => {
  const simple = {
    "turn/start": "thinking",
    "step/start": "thinking",
    "tool/call": "working",
    "tools/pre-execute": "working",
    "tool/result": "thinking",
    "tools/result": "thinking",
    "approval/asked": "waiting",
    "approval/request": "waiting",
    "user-questions/request": "waiting",
    "approval/decided": "thinking",
    "agent/error": "error",
  };
  for (const [event, expected] of Object.entries(simple)) {
    assert.equal(adaptHook("dsh", { event }).state, expected, event);
    assert.equal(adaptHook("dsh", { type: event }).state, expected, event);
  }

  assert.equal(adaptHook("dsh", { event: "turn/end", reason: { kind: "completed" } }).state, "done");
  assert.equal(adaptHook("dsh", { event: "turn/end", reason: { kind: "error" } }).state, "error");
  assert.equal(adaptHook("dsh", { event: "turn/end", reason: { kind: "aborted" } }).state, "idle");
  assert.equal(adaptHook("dsh", { event: "turn/end", reason: { kind: "blocked" } }).state, "idle");
  assert.equal(adaptHook("dsh", { event: "agent/status", status: "running" }).state, "thinking");
  assert.equal(adaptHook("dsh", { event: "agent/status", status: "idle" }).state, "idle");

  for (const state of STATES) {
    assert.equal(adaptHook("dsh", { state }).state, state);
  }
});

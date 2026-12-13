import { isObject, normalizeState, normalizeStatus } from "./protocol.js";

const claudeEvents = new Map([
  ["userpromptsubmit", "thinking"],
  ["pretooluse", "working"],
  ["posttooluse", "thinking"],
  ["posttoolusefailure", "error"],
  ["permissionrequest", "waiting"],
  ["notification", "waiting"],
  ["elicitation", "waiting"],
  ["elicitationresult", "thinking"],
  ["subagentstart", "working"],
  ["precompact", "thinking"],
  ["postcompact", "thinking"],
  ["stop", "done"],
  ["stopfailure", "error"],
  ["subagentstop", "done"],
  ["sessionstart", "idle"],
  ["sessionend", "idle"],
]);

const codexEvents = new Map([
  // Legacy notify events
  ["agent-turn-complete", "done"],
  ["turn-complete", "done"],
  ["completed", "done"],
  ["approval-requested", "waiting"],
  ["waiting-approval", "waiting"],
  ["tool-call", "working"],
  ["exec", "working"],
  ["command", "working"],
  ["turn-started", "thinking"],
  ["reasoning", "thinking"],
  ["failed", "error"],
  ["session-start", "idle"],
  ["session-end", "idle"],
  // Codex hooks.json hook_event_name events
  ["sessionstart", "idle"],
  ["sessionend", "idle"],
  ["userpromptsubmit", "thinking"],
  ["pretooluse", "working"],
  ["posttooluse", "thinking"],
  ["permissionrequest", "waiting"],
  ["notification", "waiting"],
  ["precompact", "thinking"],
  ["postcompact", "thinking"],
  ["subagentstart", "working"],
  ["subagentstop", "thinking"],
  ["stop", "done"],
  ["interrupt", "idle"],
]);

const dshNativeEvents = new Map([
  ["turn/start", "thinking"],
  ["step/start", "thinking"],
  ["tool/call", "working"],
  ["tools/pre-execute", "working"],
  ["tool/result", "thinking"],
  ["tools/result", "thinking"],
  ["approval/asked", "waiting"],
  ["approval/request", "waiting"],
  ["user-questions/request", "waiting"],
  ["approval/decided", "thinking"],
  ["agent/error", "error"],
]);

const dshEvents = new Map([
  ...codexEvents,
  ...claudeEvents,
  ...dshNativeEvents,
]);

const adapters = new Map([
  ["claude-code", { fields: ["hook_event_name", "event"], events: claudeEvents }],
  ["codex", { fields: ["hook_event_name", "type", "event", "status", "state"], events: codexEvents }],
  ["dsh", { fields: ["state", "status", "event", "type"], events: dshEvents }],
]);

export function hasAdapter(adapter) {
  return adapter === "antigravity" || adapters.has(adapter);
}

function adaptAntigravity(payload) {
  const event = firstString(payload.hookEventName, payload.hook_event_name, payload.event);
  const detail = firstString(payload.toolCall?.name);
  const failed = Boolean(firstString(payload.error));
  let state;
  switch (event) {
    case "SessionStart": state = "idle"; break;
    case "PreInvocation":
    case "PostInvocation": state = "thinking"; break;
    case "PreToolUse": state = detail === "ask_question" ? "waiting" : "working"; break;
    case "PostToolUse": state = failed ? "error" : "thinking"; break;
    case "Stop":
      if (payload.terminationReason === "USER_CANCELED") state = "idle";
      else if (failed || payload.terminationReason === "ERROR") state = "error";
      else state = payload.fullyIdle === false ? "working" : "done";
      break;
    default: return null;
  }
  return normalizeStatus({
    tool: "antigravity", state, event, detail,
    sessionId: firstString(payload.rootConversationId, payload.conversationId),
    timestamp: payload.timestamp,
  });
}

function firstString(...values) {
  return values.find((value) => typeof value === "string" && value.trim()) ?? "";
}

function resolveDshCompoundEvent(payload) {
  const event = firstString(payload.event, payload.type);
  const key = event.trim().toLowerCase();
  if (key === "turn/end") {
    const kind = typeof payload.reason?.kind === "string" ? payload.reason.kind.trim().toLowerCase() : "";
    if (kind === "error") return { state: "error", event };
    if (kind === "aborted" || kind === "blocked") return { state: "idle", event };
    if (kind === "completed" || kind === "max-tokens" || !kind) return { state: "done", event };
    return { state: "done", event };
  }
  if (key === "agent/status") {
    const status = typeof payload.status === "string" ? payload.status.trim().toLowerCase() : "";
    if (status === "running") return { state: "thinking", event };
    if (status === "idle") return { state: "idle", event };
  }
  return null;
}

function buildStatus(adapter, payload, state, event) {
  return normalizeStatus({
    tool: adapter,
    state,
    detail: firstString(payload.detail, payload.message, payload.tool_name, payload.toolName),
    event,
    sessionId: firstString(payload.sessionId, payload.session_id, payload.thread_id),
    timestamp: payload.timestamp,
  });
}

export function adaptHook(adapter, payload) {
  if (!isObject(payload)) throw new TypeError("Expected a JSON object");
  if (adapter === "antigravity") return adaptAntigravity(payload);
  const { fields, events } = adapters.get(adapter);
  const acceptsState = adapter !== "claude-code";
  if (acceptsState && Object.hasOwn(payload, "state") && !normalizeState(payload.state)) {
    throw new TypeError("Invalid state");
  }

  if (adapter === "dsh" && !Object.hasOwn(payload, "state")) {
    const compound = resolveDshCompoundEvent(payload);
    if (compound) return buildStatus(adapter, payload, compound.state, compound.event);
  }

  for (const field of fields) {
    const event = payload[field];
    if (typeof event !== "string") continue;
    const key = event.trim().toLowerCase().replace(/[\s_]+/gu, "-");
    const state = events.get(key) ?? (acceptsState ? normalizeState(event) : null);
    if (!state) continue;
    return buildStatus(adapter, payload, state, event);
  }
  if (acceptsState && Object.hasOwn(payload, "status")) throw new TypeError("Invalid state");
  return null;
}

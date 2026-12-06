import { isObject, normalizeState, normalizeStatus } from "./protocol.js";

const claudeEvents = new Map([
  ["userpromptsubmit", "thinking"],
  ["pretooluse", "working"],
  ["posttooluse", "thinking"],
  ["posttoolusefailure", "error"],
  ["permissionrequest", "waiting"],
  ["notification", "waiting"],
  ["stop", "done"],
  ["subagentstop", "done"],
  ["sessionstart", "idle"],
  ["sessionend", "idle"],
]);

const codexEvents = new Map([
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
]);

const adapters = new Map([
  ["claude-code", { fields: ["hook_event_name", "event"], events: claudeEvents }],
  ["codex", { fields: ["type", "event", "status", "state"], events: codexEvents }],
  ["dsh", {
    fields: ["state", "status", "event", "type"],
    events: new Map([...claudeEvents, ...codexEvents]),
  }],
]);

export function hasAdapter(adapter) {
  return adapters.has(adapter);
}

function firstString(...values) {
  return values.find((value) => typeof value === "string" && value.trim()) ?? "";
}

export function adaptHook(adapter, payload) {
  if (!isObject(payload)) throw new TypeError("Expected a JSON object");
  const { fields, events } = adapters.get(adapter);
  const acceptsState = adapter !== "claude-code";
  if (acceptsState && Object.hasOwn(payload, "state") && !normalizeState(payload.state)) {
    throw new TypeError("Invalid state");
  }

  for (const field of fields) {
    const event = payload[field];
    if (typeof event !== "string") continue;
    const key = event.trim().toLowerCase().replace(/[\s_]+/gu, "-");
    const state = events.get(key) ?? (acceptsState ? normalizeState(event) : null);
    if (!state) continue;
    return normalizeStatus({
      tool: payload.tool === undefined ? adapter : payload.tool,
      state,
      detail: firstString(payload.detail, payload.message, payload.tool_name),
      event,
      sessionId: firstString(payload.sessionId, payload.session_id, payload.thread_id),
      timestamp: payload.timestamp,
    });
  }
  if (acceptsState && Object.hasOwn(payload, "status")) throw new TypeError("Invalid state");
  return null;
}

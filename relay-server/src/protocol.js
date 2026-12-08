const aliases = new Map([
  ["deepseek", "dsh"],
  ["deepseek-harness", "dsh"],
  ["deepseekharness", "dsh"],
  ["openai-codex", "codex"],
  ["codex-cli", "codex"],
  ["claude", "claude-code"],
  ["claudecode", "claude-code"],
  ["google-antigravity", "antigravity"],
  ["agy", "antigravity"],
]);

export const HARNESS_STATES = Object.freeze(["idle", "thinking", "working", "waiting", "done", "error"]);
export const INTERACTION_STATES = Object.freeze(["held", "happy", "sleepy"]);
export const STATES = Object.freeze([...HARNESS_STATES, ...INTERACTION_STATES]);
export const STATE_GROUPS = Object.freeze([
  Object.freeze({ label: "基础 Harness 状态", states: HARNESS_STATES }),
  Object.freeze({ label: "交互拓展状态", states: INTERACTION_STATES }),
]);

export function normalizeState(raw) {
  if (typeof raw !== "string") return null;
  const state = raw.trim().toLowerCase();
  return STATES.includes(state) ? state : null;
}

export function normalizeTool(value) {
  if (typeof value !== "string") return "";
  const key = value.trim().toLowerCase().replace(/[\s_]+/gu, "-")
    .replace(/-+/g, "-").replace(/^-|-$/g, "");
  return aliases.get(key) ?? key;
}

export function isObject(value) {
  return value !== null && typeof value === "object" && !Array.isArray(value);
}

export function normalizeStatus(payload) {
  if (!isObject(payload)) throw new TypeError("Expected a JSON object");
  const tool = normalizeTool(payload.tool);
  if (!tool) throw new TypeError("tool must be a non-empty string");
  const state = normalizeState(payload.state);
  if (!state) throw new TypeError("Invalid state");
  const status = { tool, state };
  for (const field of ["detail", "event", "sessionId"]) {
    if (payload[field] !== undefined && typeof payload[field] !== "string") {
      throw new TypeError(`${field} must be a string`);
    }
    status[field] = payload[field] ?? "";
  }
  if (payload.timestamp !== undefined && !Number.isSafeInteger(payload.timestamp)) {
    throw new TypeError("timestamp must be a safe integer in milliseconds");
  }
  status.updatedAt = payload.timestamp ?? Date.now();
  return status;
}

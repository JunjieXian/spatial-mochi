const DEFAULT_RELAY_URL = "http://127.0.0.1:8765";
const DEFAULT_TOOL = "dsh";
const DEFAULT_TIMEOUT_MS = 800;
const DEFAULT_TERMINAL_GUARD_MS = 3000;

export const name = "spatialpet-hook";

function trimTrailingSlash(url) {
  return String(url || DEFAULT_RELAY_URL).replace(/\/+$/, "");
}

function extractDetail(value) {
  if (typeof value === "string") return value.trim().slice(0, 160);
  if (value && typeof value.message === "string") return value.message.trim().slice(0, 160);
  if (value && typeof value.code === "string") return value.code.trim().slice(0, 160);
  return "";
}

/**
 * Create a self-contained hook controller for DeepSeek Harness Cordis events.
 * Exported separately from `apply` so unit tests can exercise state mapping,
 * terminal anti-flush suppression, and silent failure handling directly.
 */
export function createHookController(config = {}) {
  const relayUrl = trimTrailingSlash(config.relayUrl ?? process.env.SPATIALPET_RELAY_URL ?? DEFAULT_RELAY_URL);
  const tool = typeof config.tool === "string" && config.tool.trim() ? config.tool.trim() : DEFAULT_TOOL;
  const timeoutMs = Number.isFinite(config.timeoutMs) && config.timeoutMs > 0
    ? config.timeoutMs
    : DEFAULT_TIMEOUT_MS;
  const terminalGuardMs = Number.isFinite(config.terminalGuardMs) && config.terminalGuardMs >= 0
    ? config.terminalGuardMs
    : DEFAULT_TERMINAL_GUARD_MS;
  const fetchImpl = typeof config.fetchImpl === "function" ? config.fetchImpl : globalThis.fetch;
  const now = typeof config.now === "function" ? config.now : Date.now;

  const lastTerminalBySession = new Map();
  let lastTerminalGlobal = 0;
  let disposed = false;

  function clearTerminalGuard(sessionId) {
    if (sessionId) lastTerminalBySession.delete(sessionId);
    lastTerminalGlobal = 0;
  }

  function markTerminal(sessionId) {
    const ts = now();
    if (sessionId) lastTerminalBySession.set(sessionId, ts);
    lastTerminalGlobal = ts;
  }

  function isWithinTerminalGuard(sessionId) {
    if (terminalGuardMs <= 0) return false;
    const ts = now();
    const sessionTs = sessionId ? (lastTerminalBySession.get(sessionId) ?? 0) : 0;
    const latest = Math.max(sessionTs, lastTerminalGlobal);
    return latest > 0 && (ts - latest) < terminalGuardMs;
  }

  function report(state, event, sessionId = "", detail = "") {
    if (disposed || typeof fetchImpl !== "function") return;
    if (state === "done" || state === "error") {
      markTerminal(sessionId);
    } else if (state !== "idle") {
      clearTerminalGuard(sessionId);
    }

    const payload = {
      tool,
      state,
      detail: typeof detail === "string" ? detail : "",
      event: typeof event === "string" ? event : "",
      sessionId: typeof sessionId === "string" ? sessionId : "",
      timestamp: now(),
    };

    try {
      const signal = typeof AbortSignal?.timeout === "function"
        ? AbortSignal.timeout(timeoutMs)
        : undefined;
      Promise.resolve(
        fetchImpl(`${relayUrl}/api/status`, {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify(payload),
          ...(signal ? { signal } : {}),
        }),
      ).catch(() => {});
    } catch {
      // Never throw or block the DeepSeek Harness host.
    }
  }

  function onAgentStatus(payload) {
    if (disposed || !payload) return;
    const sessionId = payload.agent?.id ?? payload.agent?.session?.id ?? "";
    if (payload.status === "running") {
      clearTerminalGuard(sessionId);
      report("thinking", "agent/status", sessionId);
      return;
    }
    if (payload.status === "idle") {
      if (isWithinTerminalGuard(sessionId)) return;
      report("idle", "agent/status", sessionId);
    }
  }

  function onAgentError(payload) {
    if (disposed || !payload) return;
    const sessionId = payload.agent?.id ?? payload.agent?.session?.id ?? "";
    report("error", "agent/error", sessionId, extractDetail(payload.error));
  }

  function onSessionEvent(session, event) {
    if (disposed || !event || typeof event.type !== "string") return;
    const sessionId = session?.id ?? "";
    const data = event.data ?? {};
    switch (event.type) {
      case "turn/start":
        clearTerminalGuard(sessionId);
        report("thinking", "turn/start", sessionId);
        break;
      case "step/start":
        clearTerminalGuard(sessionId);
        report("thinking", "step/start", sessionId);
        break;
      case "tool/call":
        report("working", "tool/call", sessionId, extractDetail(data.name));
        break;
      case "tool/result":
        report("thinking", "tool/result", sessionId, extractDetail(data.message?.name));
        break;
      case "approval/asked":
        report("waiting", "approval/asked", sessionId, extractDetail(data.toolName));
        break;
      case "approval/decided":
        report("thinking", "approval/decided", sessionId, extractDetail(data.outcome));
        break;
      case "turn/end": {
        const kind = typeof data.reason?.kind === "string" ? data.reason.kind : "";
        if (kind === "error") {
          report("error", "turn/end", sessionId, extractDetail(data.reason?.error));
        } else if (kind === "aborted" || kind === "blocked") {
          report("idle", "turn/end", sessionId, kind);
        } else {
          report("done", "turn/end", sessionId, kind || "completed");
        }
        break;
      }
      default:
        break;
    }
  }

  function onToolsResult(exec, result) {
    if (disposed || !exec) return;
    const sessionId = exec.agent?.id ?? exec.agent?.session?.id ?? "";
    const detail = extractDetail(exec.name) || (result?.isError ? "tool-error" : "");
    report("thinking", "tools/result", sessionId, detail);
  }

  function onUserQuestionsRequest(request, next) {
    try {
      if (!disposed) {
        const sessionId = request?.agent?.id ?? request?.agent?.session?.id ?? "";
        report("waiting", "user-questions/request", sessionId, "ask_user_question");
      }
    } catch {
      // Never block or throw inside a waterfall listener.
    }
    return typeof next === "function" ? next() : undefined;
  }

  function dispose() {
    disposed = true;
    lastTerminalBySession.clear();
    lastTerminalGlobal = 0;
  }

  return {
    onAgentStatus,
    onAgentError,
    onSessionEvent,
    onToolsResult,
    onUserQuestionsRequest,
    dispose,
  };
}

export function apply(ctx, config = {}) {
  const controller = createHookController(config);
  const listenOptions = { global: true };
  const disposers = [];

  const safeOn = (eventName, handler) => {
    try {
      const dispose = ctx.on(eventName, handler, listenOptions);
      if (typeof dispose === "function") disposers.push(dispose);
    } catch {
      // Ignore unsupported event names across dsh versions.
    }
  };

  safeOn("agent/status", (payload) => {
    try { controller.onAgentStatus(payload); } catch {}
  });
  safeOn("agent/error", (payload) => {
    try { controller.onAgentError(payload); } catch {}
  });
  safeOn("session/event", (session, event) => {
    try { controller.onSessionEvent(session, event); } catch {}
  });
  safeOn("tools/result", (exec, result) => {
    try { controller.onToolsResult(exec, result); } catch {}
  });
  safeOn("user-questions/request", (request, next) => controller.onUserQuestionsRequest(request, next));

  safeOn("dispose", () => {
    controller.dispose();
    for (const dispose of disposers.splice(0)) {
      try { dispose(); } catch {}
    }
  });
}

export default { name, apply };

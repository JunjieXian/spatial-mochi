import { normalizeTool, STATE_GROUPS } from "./protocol.js";

const titles = new Map([
  ["dsh", "DeepSeek Harness"],
  ["codex", "Codex"],
  ["claude-code", "Claude Code"],
  ["antigravity", "Antigravity"],
]);
const hooks = new Map([
  ["claude-code", ["hook_event_name", ["PreToolUse", "PermissionRequest", "Stop"]]],
  ["codex", ["type", ["tool-call", "approval-requested", "agent-turn-complete"]]],
  ["dsh", ["event", ["turn-started", "tool-call", "turn_complete"]]],
]);
const cards = new Map();
const container = document.querySelector("#cards");
const template = document.querySelector("#card-template");
const connection = document.querySelector("#connection");
const clientCount = document.querySelector("#client-count");
const bindings = document.querySelector("#bindings");
const stream = document.querySelector("#events");
const emptyStream = document.querySelector("#empty-stream");
let socket;

function setFeedback(element, message = "", error = false) {
  element.textContent = message;
  element.dataset.error = String(error);
  element.hidden = !message;
}

function updateCard(tool, status) {
  const card = addCard(tool);
  const current = card.querySelector(".current-state");
  current.textContent = status?.state.toUpperCase() ?? "未上报";
  current.dataset.state = status?.state ?? "";
  const detail = card.querySelector(".status-detail");
  detail.textContent = status?.detail ?? "";
  detail.hidden = !status?.detail;
  for (const button of card.querySelectorAll("[data-send-state]")) {
    button.setAttribute("aria-pressed", String(button.dataset.sendState === status?.state));
  }
}

async function send(card, path, payload) {
  const feedback = card.querySelector(".feedback");
  const buttons = card.querySelectorAll("button");
  for (const button of buttons) button.disabled = true;
  setFeedback(feedback, "发送中…");
  try {
    const detail = card.querySelector("input").value;
    const response = await fetch(path, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ ...payload, detail }),
    });
    const result = await response.json();
    if (!response.ok || !result.ok) throw new Error(result.error ?? `HTTP ${response.status}`);
    if (result.status && socket?.readyState !== WebSocket.OPEN) updateCard(result.status.tool, result.status);
    setFeedback(feedback, result.ignored ? "Hook 已忽略" : "已发送");
  } catch (error) {
    setFeedback(feedback, `发送失败：${error.message}`, true);
  } finally {
    for (const button of buttons) button.disabled = false;
  }
}

function addCard(tool) {
  if (cards.has(tool)) return cards.get(tool);
  const card = template.content.firstElementChild.cloneNode(true);
  const title = card.querySelector("h3");
  title.id = `tool-title-${cards.size}`;
  title.textContent = titles.get(tool) ?? tool;
  card.setAttribute("aria-labelledby", title.id);
  card.querySelector(".tool-id").textContent = titles.has(tool) ? tool : "";
  card.querySelector(".tool-id").hidden = !titles.has(tool);

  const stateGroups = card.querySelector(".state-groups");
  for (const { label, states } of STATE_GROUPS) {
    const group = document.createElement("fieldset");
    const legend = document.createElement("legend");
    legend.textContent = label;
    const buttons = document.createElement("div");
    buttons.className = "state-buttons";
    for (const state of states) {
      const button = document.createElement("button");
      button.type = "button";
      button.textContent = state.toUpperCase();
      button.dataset.sendState = state;
      button.dataset.state = state;
      button.setAttribute("aria-pressed", "false");
      button.addEventListener("click", () => send(card, "/api/status", { tool, state }));
      buttons.append(button);
    }
    group.append(legend, buttons);
    stateGroups.append(group);
  }
  const adapter = hooks.has(tool) ? tool : "dsh";
  const [field, events] = hooks.get(adapter);
  for (const event of events) {
    const button = document.createElement("button");
    button.type = "button";
    button.textContent = event;
    button.addEventListener("click", () => send(card, `/api/hooks/${adapter}`, { [field]: event, tool }));
    card.querySelector(".hook-buttons").append(button);
  }
  cards.set(tool, card);
  container.append(card);
  return card;
}

function updateClients(clients) {
  const picoClients = clients.filter(({ registered }) => registered);
  clientCount.textContent = picoClients.length;
  bindings.replaceChildren();
  for (const { clientId, pets } of picoClients) {
    const item = document.createElement("li");
    const tools = pets.map(({ petId, tool }) => `${petId} → ${tool}`).join(" · ");
    item.textContent = `${clientId} · ${tools || "尚未注册桌宠"}`;
    bindings.append(item);
  }
}

function logMessage(message) {
  const item = document.createElement("li");
  const time = document.createElement("time");
  const receivedAt = new Date();
  time.dateTime = receivedAt.toISOString();
  time.textContent = receivedAt.toLocaleTimeString();
  let summary = message.type;
  if (message.type === "snapshot") summary += ` · ${Object.keys(message.tools).length} 个工具`;
  if (message.type === "clients_update") summary += ` · ${message.clients.length} 个连接`;
  if (message.type === "state_update") {
    summary += ` · ${message.tool} → ${message.state.toUpperCase()}`;
    for (const text of [message.event, message.detail, message.sessionId]) {
      if (text) summary += ` · ${text}`;
    }
  }
  item.append(time, summary);
  stream.prepend(item);
  if (stream.childElementCount > 100) stream.lastElementChild.remove();
  emptyStream.hidden = true;
}

function connect() {
  const url = new URL("/ws?client=debug", location.href);
  url.protocol = location.protocol === "https:" ? "wss:" : "ws:";
  socket = new WebSocket(url);
  socket.addEventListener("open", () => {
    connection.dataset.state = "online";
    connection.textContent = "服务已连接";
  });
  socket.addEventListener("message", ({ data }) => {
    const message = JSON.parse(data);
    if (message.type === "snapshot") {
      for (const tool of cards.keys()) {
        if (!Object.hasOwn(message.tools, tool)) updateCard(tool);
      }
      for (const [tool, status] of Object.entries(message.tools)) updateCard(tool, status);
    }
    if (message.type === "state_update") updateCard(message.tool, message);
    if (message.type === "clients_update") updateClients(message.clients);
    logMessage(message);
  });
  socket.addEventListener("close", () => {
    connection.dataset.state = "offline";
    connection.textContent = "连接断开 · 正在重试";
    clientCount.textContent = "—";
    bindings.replaceChildren();
    setTimeout(connect, 1500);
  });
}

const addTool = document.querySelector("#add-tool");
addTool.addEventListener("submit", (event) => {
  event.preventDefault();
  const input = addTool.elements.tool;
  const key = normalizeTool(input.value);
  const feedback = document.querySelector("#add-feedback");
  if (!key) {
    setFeedback(feedback, "请输入 Tool ID。", true);
    input.focus();
    return;
  }
  const card = addCard(key);
  setFeedback(feedback);
  addTool.reset();
  card.querySelector(".detail input").focus();
});

document.querySelector("#clear-events").addEventListener("click", () => {
  stream.replaceChildren();
  emptyStream.textContent = "事件已清空，等待 WebSocket 消息…";
  emptyStream.hidden = false;
});

for (const tool of titles.keys()) addCard(tool);
connect();

import { readFile } from "node:fs/promises";
import { createServer } from "node:http";
import { randomUUID } from "node:crypto";
import { hostname } from "node:os";
import { performance } from "node:perf_hooks";
import { WebSocket, WebSocketServer } from "ws";
import { adaptHook, hasAdapter } from "./adapters.js";
import { isObject, normalizeStatus, normalizeTool } from "./protocol.js";
import { createStore } from "./store.js";

const maxPayload = 1024 * 1024;
const debugAssets = new Map([
  ["/debug", ["../debug/index.html", "text/html"]],
  ["/debug/", ["../debug/index.html", "text/html"]],
  ["/debug/index.html", ["../debug/index.html", "text/html"]],
  ["/debug/style.css", ["../debug/style.css", "text/css"]],
  ["/debug/app.js", ["../debug/app.js", "text/javascript"]],
  ["/debug/protocol.js", ["./protocol.js", "text/javascript"]],
]);

function json(response, code, data) {
  response.writeHead(code, { "Content-Type": "application/json; charset=utf-8" });
  response.end(JSON.stringify(data));
}

async function readJson(request) {
  const chunks = [];
  let size = 0;
  for await (const chunk of request.iterator({ destroyOnReturn: false })) {
    size += chunk.length;
    if (size > maxPayload) {
      request.resume();
      throw Object.assign(new Error("JSON body exceeds 1 MiB"), { statusCode: 413 });
    }
    chunks.push(chunk);
  }
  return JSON.parse(Buffer.concat(chunks).toString("utf8"));
}

export function createRelayServer() {
  const startedAt = performance.now();
  const store = createStore();
  const connections = new Map();
  const wss = new WebSocketServer({ noServer: true, maxPayload });

  function clients() {
    return [...connections.values()].map(({ clientId, connectedAt, subscribedTools, pets, registered }) => ({
      clientId,
      connectedAt,
      subscribedTools: subscribedTools === null ? null : [...subscribedTools],
      pets,
      registered,
    }));
  }

  function send(socket, data) {
    if (socket.readyState === WebSocket.OPEN) socket.send(JSON.stringify(data));
  }

  function broadcastClients() {
    const debugClients = [...connections].filter(([, connection]) => connection.debug);
    if (!debugClients.length) return;
    const message = { type: "clients_update", clients: clients() };
    for (const [socket] of debugClients) send(socket, message);
  }

  function publish(status) {
    const event = store.update(status);
    for (const [socket, { subscribedTools }] of connections) {
      if (subscribedTools === null || subscribedTools.has(status.tool)) send(socket, event);
    }
    return { ok: true, status };
  }

  async function handleRequest(request, response) {
    response.setHeader("Access-Control-Allow-Origin", "*");
    response.setHeader("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
    response.setHeader("Access-Control-Allow-Headers", "Content-Type");
    if (request.method === "OPTIONS") {
      response.writeHead(204).end();
      return;
    }

    // Match raw paths so dot segments and encoded separators cannot reach other routes.
    const path = request.url.split("?", 1)[0];
    if (request.method === "GET") {
      if (path === "/api/health") {
        return json(response, 200, {
          ok: true,
          service: "spatialpet-relay",
          hostName: hostname(),
          wsPath: "/ws",
          port: server.address()?.port ?? null,
          uptimeMs: Math.floor(performance.now() - startedAt),
          wsClients: connections.size,
        });
      }
      if (path === "/api/status") {
        return json(response, 200, { ok: true, tools: store.snapshot(), clients: clients(), recentEvents: store.recentEvents() });
      }
      const asset = debugAssets.get(path);
      if (asset) {
        const [file, contentType] = asset;
        const body = await readFile(new URL(file, import.meta.url));
        response.writeHead(200, { "Content-Type": `${contentType}; charset=utf-8` });
        return response.end(body);
      }
    }

    if (request.method === "POST") {
      if (path === "/api/status") {
        return json(response, 200, publish(normalizeStatus(await readJson(request))));
      }
      const hook = /^\/api\/hooks\/([^/]+)$/.exec(path);
      if (hook) {
        const adapter = normalizeTool(decodeURIComponent(hook[1]));
        if (!hasAdapter(adapter)) return json(response, 404, { ok: false, error: "Unknown hook adapter" });
        const status = adaptHook(adapter, await readJson(request));
        return json(response, 200, status ? publish(status) : { ok: true, ignored: true });
      }
    }
    return json(response, 404, { ok: false, error: "Not found" });
  }

  const server = createServer({
    shouldUpgradeCallback: (request) => request.headers.upgrade?.toLowerCase() === "websocket",
  }, (request, response) => {
    handleRequest(request, response).catch((error) => {
      const statusCode = error.statusCode ?? (
        error instanceof SyntaxError || error instanceof TypeError || error instanceof URIError ? 400 : 500
      );
      json(response, statusCode, { ok: false, error: statusCode === 500 ? "Internal server error" : error.message });
    });
  });

  server.on("upgrade", (request, socket, head) => {
    if (request.url.split("?", 1)[0] !== "/ws") {
      socket.end("HTTP/1.1 404 Not Found\r\nConnection: close\r\n\r\n");
      return;
    }
    wss.handleUpgrade(request, socket, head, (webSocket) => {
      wss.emit("connection", webSocket, request);
    });
  });
  server.on("close", () => wss.close());

  wss.on("connection", (socket, request) => {
    const { searchParams } = new URL(request.url, "http://localhost");
    const clientId = searchParams.get("client")?.trim();
    const tools = searchParams.get("tools");
    const connection = {
      clientId: clientId || randomUUID(),
      debug: clientId === "debug",
      connectedAt: Date.now(),
      subscribedTools: tools === null ? null : new Set(tools.split(",").map(normalizeTool).filter(Boolean)),
      pets: [],
      registered: false,
    };
    connections.set(socket, connection);
    send(socket, { type: "snapshot", tools: store.snapshot(connection.subscribedTools) });
    broadcastClients();

    socket.on("message", (data, isBinary) => {
      if (isBinary) return;
      let message;
      try {
        message = JSON.parse(data.toString());
      } catch {
        return;
      }
      if (!isObject(message)) return;
      if (message.type === "ping") {
        const timestamp = message.timestamp ?? message.ts;
        send(socket, { type: "pong", timestamp: Number.isSafeInteger(timestamp) ? timestamp : undefined });
      }
      if (message.type === "register" && typeof message.clientId === "string" &&
          message.clientId.trim() && Array.isArray(message.pets)) {
        connection.clientId = message.clientId.trim();
        connection.registered = true;
        connection.pets = message.pets
          .filter((pet) => isObject(pet) && typeof pet.petId === "string" && pet.petId.trim())
          .map(({ petId, tool }) => ({ petId: petId.trim(), tool: normalizeTool(tool) }))
          .filter(({ tool }) => tool);
        broadcastClients();
      }
    });
    socket.on("error", () => socket.terminate());
    socket.on("close", () => {
      connections.delete(socket);
      broadcastClients();
    });
  });

  return server;
}

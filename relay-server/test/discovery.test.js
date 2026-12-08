import assert from "node:assert/strict";
import { createSocket } from "node:dgram";
import { once } from "node:events";
import { test } from "node:test";
import {
  createDiscoveryResponder,
  DISCOVERY_REQUEST_TYPE,
  DISCOVERY_RESPONSE_TYPE,
} from "../src/discovery.js";
import { createRelayServer } from "../src/server.js";

test("GET /api/health returns service identification metadata for LAN discovery", async (t) => {
  const server = createRelayServer().listen(0, "127.0.0.1");
  await once(server, "listening");
  t.after(() => new Promise((resolve) => server.close(resolve)));

  const port = server.address().port;
  const response = await fetch(`http://127.0.0.1:${port}/api/health`);
  assert.equal(response.status, 200);
  const body = await response.json();

  assert.equal(body.ok, true);
  assert.equal(body.service, "spatialpet-relay");
  assert.equal(typeof body.hostName, "string");
  assert.ok(body.hostName.length > 0);
  assert.equal(body.wsPath, "/ws");
  assert.equal(body.port, port);
  assert.equal(typeof body.uptimeMs, "number");
  assert.equal(body.wsClients, 0);
});

test("UDP discovery responder answers discovery probes and ignores invalid packets", async (t) => {
  const responder = createDiscoveryResponder({
    wsPort: 8765,
    discoveryPort: 0,
    hostName: "test-workstation",
    getAddresses: () => ["192.168.1.42"],
  });
  const startResult = await responder.start();
  assert.equal(startResult.bound, true);
  assert.ok(startResult.port > 0);
  t.after(() => responder.close());

  const client = createSocket("udp4");
  t.after(() => new Promise((resolve) => client.close(() => resolve())));
  client.bind(0, "127.0.0.1");
  await once(client, "listening");

  const received = [];
  client.on("message", (msg) => {
    received.push(JSON.parse(msg.toString("utf8")));
  });

  // Invalid payloads should be ignored silently.
  client.send(Buffer.from("{not-json"), startResult.port, "127.0.0.1");
  client.send(Buffer.from(JSON.stringify({ type: "other_probe" })), startResult.port, "127.0.0.1");
  await new Promise((resolve) => setTimeout(resolve, 60));
  assert.equal(received.length, 0);

  // Valid discovery probe should receive structured relay metadata.
  const replyPromise = once(client, "message");
  client.send(
    Buffer.from(JSON.stringify({ type: DISCOVERY_REQUEST_TYPE, version: 1 })),
    startResult.port,
    "127.0.0.1",
  );
  const [replyBuf] = await replyPromise;
  const reply = JSON.parse(replyBuf.toString("utf8"));

  assert.deepEqual(reply, {
    type: DISCOVERY_RESPONSE_TYPE,
    version: 1,
    service: "spatialpet-relay",
    hostName: "test-workstation",
    port: 8765,
    wsPath: "/ws",
    addresses: ["192.168.1.42"],
  });
});

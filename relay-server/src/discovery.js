import { createSocket } from "node:dgram";
import { hostname, networkInterfaces } from "node:os";

export const DEFAULT_DISCOVERY_PORT = 8766;
export const DISCOVERY_REQUEST_TYPE = "spatialpet_discover";
export const DISCOVERY_RESPONSE_TYPE = "spatialpet_relay";
const MAX_DISCOVERY_PACKET_BYTES = 2048;

export function getLanIpv4Addresses() {
  const ips = [];
  for (const entries of Object.values(networkInterfaces())) {
    for (const entry of entries ?? []) {
      if (entry.family === "IPv4" && !entry.internal) {
        ips.push(entry.address);
      }
    }
  }
  return [...new Set(ips)];
}

/**
 * Creates a UDP LAN discovery responder that listens for `spatialpet_discover` probes
 * and replies directly to the sender with reachable relay metadata.
 */
export function createDiscoveryResponder({
  wsPort,
  discoveryPort = DEFAULT_DISCOVERY_PORT,
  wsPath = "/ws",
  hostName = hostname(),
  getAddresses = getLanIpv4Addresses,
  logger = console,
}) {
  let socket = null;
  let started = false;
  let closed = false;

  async function start() {
    if (closed) {
      return { bound: false, error: new Error("Discovery responder already closed") };
    }
    if (started && socket) {
      return { bound: true, port: socket.address().port };
    }

    const udp = createSocket({ type: "udp4", reuseAddr: true });
    socket = udp;

    udp.on("message", (msg, rinfo) => {
      if (msg.length === 0 || msg.length > MAX_DISCOVERY_PACKET_BYTES) return;
      let parsed;
      try {
        parsed = JSON.parse(msg.toString("utf8"));
      } catch {
        return;
      }
      if (!parsed || typeof parsed !== "object" || parsed.type !== DISCOVERY_REQUEST_TYPE) {
        return;
      }

      const payload = Buffer.from(
        JSON.stringify({
          type: DISCOVERY_RESPONSE_TYPE,
          version: 1,
          service: "spatialpet-relay",
          hostName,
          port: wsPort,
          wsPath,
          addresses: getAddresses(),
        }),
        "utf8",
      );
      udp.send(payload, rinfo.port, rinfo.address, (err) => {
        if (err && logger?.warn) {
          logger.warn(`SpatialPet Relay UDP discovery reply failed: ${err.message}`);
        }
      });
    });

    return await new Promise((resolve) => {
      const onError = (error) => {
        udp.removeListener("listening", onListening);
        socket = null;
        try {
          udp.close();
        } catch {}
        resolve({ bound: false, error });
      };

      const onListening = () => {
        udp.removeListener("error", onError);
        udp.on("error", (err) => {
          if (logger?.warn) {
            logger.warn(`SpatialPet Relay UDP discovery error: ${err.message}`);
          }
        });
        started = true;
        resolve({ bound: true, port: udp.address().port });
      };

      udp.once("error", onError);
      udp.once("listening", onListening);
      try {
        udp.bind(discoveryPort, "0.0.0.0");
      } catch (error) {
        onError(error);
      }
    });
  }

  async function close() {
    if (closed) return;
    closed = true;
    const current = socket;
    socket = null;
    if (!current) return;
    await new Promise((resolve) => {
      try {
        current.close(() => resolve());
      } catch {
        resolve();
      }
    });
  }

  return { start, close };
}

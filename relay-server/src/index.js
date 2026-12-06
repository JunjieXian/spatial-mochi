import { networkInterfaces } from "node:os";
import { createRelayServer } from "./server.js";

const host = process.env.HOST || "0.0.0.0";
const port = Number(process.env.PORT || 8765);
const server = createRelayServer();

server.on("error", (error) => {
  console.error(`SpatialPet Relay could not start: ${error.message}`);
  process.exitCode = 1;
});

server.listen(port, host, () => {
  const address = server.address();
  const lan = Object.values(networkInterfaces()).flat()
    .filter(({ family, internal }) => family === "IPv4" && !internal)
    .map(({ address: ip }) => ip);
  const endpoints = host === "0.0.0.0" || host === "::" ? ["localhost", ...new Set(lan)] : [host];
  console.log(`SpatialPet Relay listening on ${address.address}:${address.port}`);
  for (const endpoint of endpoints) {
    const hostname = endpoint.includes(":") ? `[${endpoint}]` : endpoint;
    console.log(`  WS    ws://${hostname}:${address.port}/ws`);
    console.log(`  Debug http://${hostname}:${address.port}/debug`);
  }
});

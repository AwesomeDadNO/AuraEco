// AuraCore's Matter bridge, built on matter.js (Apache-2.0).
//
// The opposite of aura-matter.mjs: this makes AuraCore itself a Matter device (a bridge) that Google Home,
// Apple Home, Alexa and SmartThings can add with a pairing code. Every light, switch and temperature or
// humidity sensor AuraCore knows (Hue, Tuya, Shelly, Nobø, Zigbee …) then shows up there too.
//
// AuraCore starts this with Node and supervises it. It listens on 127.0.0.1 only and answers only requests
// carrying AuraCore's token. AuraCore pushes the device list with /sync; what Google or Apple asked for
// comes back in the answer as commands, which AuraCore carries out.
//
// Environment: AURA_MATTER_PORT, AURA_MATTER_TOKEN, AURA_MATTER_DATA (storage folder),
//              AURA_BRIDGE_PASSCODE, AURA_BRIDGE_DISCRIMINATOR, AURA_BRIDGE_NAME, AURA_BRIDGE_UDP (Matter port).
//
// HTTP API (JSON):
//   GET    /health        { ok, commissioned, manual, qr, qr_svg, fabrics: [{ label, vendor }], devices }
//   POST   /sync { devices: [{ id, name, kind, on, level, value, device_class }] }  →  { commands: [{ id, action, value }] }
//   DELETE /fabrics       removes every controller (factory reset of the bridge)

import { createHash } from "node:crypto";
import http from "node:http";
import { Endpoint, Environment, Logger, LogLevel, ServerNode, VendorId } from "@matter/main";
import { BridgedDeviceBasicInformationServer } from "@matter/main/behaviors/bridged-device-basic-information";
import { DimmableLightDevice } from "@matter/main/devices/dimmable-light";
import { HumiditySensorDevice } from "@matter/main/devices/humidity-sensor";
import { OnOffLightDevice } from "@matter/main/devices/on-off-light";
import { OnOffPlugInUnitDevice } from "@matter/main/devices/on-off-plug-in-unit";
import { TemperatureSensorDevice } from "@matter/main/devices/temperature-sensor";
import { AggregatorEndpoint } from "@matter/main/endpoints/aggregator";
import { QrCode } from "@matter/types";

const port = Number(process.env.AURA_MATTER_PORT || 0);
const token = process.env.AURA_MATTER_TOKEN || "";
const dataDir = process.env.AURA_MATTER_DATA || "";
const passcode = Number(process.env.AURA_BRIDGE_PASSCODE || 0);
const discriminator = Number(process.env.AURA_BRIDGE_DISCRIMINATOR || 0);
const bridgeName = (process.env.AURA_BRIDGE_NAME || "AuraCore").slice(0, 32);
const udpPort = Number(process.env.AURA_BRIDGE_UDP || 5550);
if (!port || token.length < 16 || !dataDir || !passcode || discriminator < 0 || discriminator > 4095) {
  console.error("aura-bridge: AURA_MATTER_PORT, AURA_MATTER_TOKEN, AURA_MATTER_DATA, AURA_BRIDGE_PASSCODE and AURA_BRIDGE_DISCRIMINATOR are required");
  process.exit(2);
}

try { Logger.level = LogLevel.WARN; } catch { /* older logger API */ }

const environment = Environment.default;
environment.vars.set("path.root", dataDir);
environment.vars.set("storage.path", dataDir);

const serial = createHash("sha256").update(dataDir).digest("hex").slice(0, 16);
const server = await ServerNode.create({
  id: "aurabridge",
  network: { port: udpPort },
  commissioning: { passcode, discriminator },
  productDescription: { name: bridgeName, deviceType: AggregatorEndpoint.deviceType },
  basicInformation: {
    vendorName: "AuraSystems", vendorId: VendorId(0xfff1), productName: "AuraCore Bridge", productLabel: "AuraCore",
    productId: 0x8001, nodeLabel: bridgeName, serialNumber: "aura-" + serial, uniqueId: "aurabridge-" + serial,
  },
});
const aggregator = new Endpoint(AggregatorEndpoint, { id: "aura" });
await server.add(aggregator);

// ---- Devices ---------------------------------------------------------------

const bridged = new Map(); // AuraCore id -> { ep, type, last }
const commands = [];        // what controllers asked for since the last sync
let applying = 0;           // >0 while AuraCore's own state is written, so it is not echoed back as a command

const epID = (id) => "d" + createHash("sha1").update(id).digest("hex").slice(0, 20);

/** Which Matter device type an AuraCore device becomes, or null if it is not bridged. */
function typeOf(d) {
  if (d.kind === "light") return d.level != null ? "dimmable" : "light";
  if (d.kind === "switch") return "plug";
  if (d.kind === "sensor" && d.device_class === "temperature") return "temperature";
  if (d.kind === "sensor" && d.device_class === "humidity") return "humidity";
  return null;
}

const DEVICE = {
  dimmable: DimmableLightDevice, light: OnOffLightDevice, plug: OnOffPlugInUnitDevice,
  temperature: TemperatureSensorDevice, humidity: HumiditySensorDevice,
};

const lvl = (pct) => Math.max(1, Math.min(254, Math.round((pct / 100) * 254)));

function stateOf(type, d) {
  switch (type) {
    case "dimmable": return { onOff: { onOff: !!d.on }, levelControl: { currentLevel: lvl(d.level || 1) } };
    case "light": case "plug": return { onOff: { onOff: !!d.on } };
    case "temperature": return { temperatureMeasurement: { measuredValue: d.value == null ? null : Math.round(d.value * 100) } };
    case "humidity": return { relativeHumidityMeasurement: { measuredValue: d.value == null ? null : Math.round(Math.max(0, Math.min(100, d.value)) * 100) } };
  }
  return {};
}

function info(d) {
  const label = String(d.name || d.id).slice(0, 32);
  return { nodeLabel: label, productName: label, productLabel: label, uniqueId: epID(d.id), reachable: d.available !== false };
}

async function addDevice(d, type) {
  const ep = new Endpoint(DEVICE[type].with(BridgedDeviceBasicInformationServer), {
    id: epID(d.id), bridgedDeviceBasicInformation: info(d), ...stateOf(type, d),
  });
  await aggregator.add(ep);
  if (ep.events.onOff) {
    ep.events.onOff.onOff$Changed.on((on, _old, ctx) => {
      if (applying || ctx?.offline) return;
      commands.push({ id: d.id, action: on ? "on" : "off" });
    });
  }
  if (ep.events.levelControl) {
    ep.events.levelControl.currentLevel$Changed.on((level, _old, ctx) => {
      if (applying || ctx?.offline || level == null) return;
      commands.push({ id: d.id, action: "brightness", value: Math.max(1, Math.round((level / 254) * 100)) });
    });
  }
  bridged.set(d.id, { ep, type, last: "" });
}

async function sync(list) {
  const seen = new Set();
  for (const d of list.slice(0, 200)) {
    if (!d || typeof d.id !== "string") continue;
    const type = typeOf(d);
    if (!type) continue;
    seen.add(d.id);
    let b = bridged.get(d.id);
    if (b && b.type !== type) { await b.ep.delete(); bridged.delete(d.id); b = null; }
    if (!b) { await addDevice(d, type); b = bridged.get(d.id); }
    const next = JSON.stringify([stateOf(type, d), info(d)]);
    if (next === b.last) continue;
    b.last = next;
    applying++;
    try { await b.ep.set({ ...stateOf(type, d), bridgedDeviceBasicInformation: info(d) }); }
    finally { applying--; }
  }
  for (const [id, b] of bridged) {
    if (!seen.has(id)) { await b.ep.delete(); bridged.delete(id); }
  }
  return commands.splice(0);
}

// ---- Pairing code as an SVG (from matter.js' text QR code) --------------------

function qrSvg(text) {
  // matter.js draws the 21×21 code with half blocks; a filled half is a light module.
  const lines = QrCode.get(text).split("\n").filter(Boolean).slice(1, -1).map((l) => [...l].slice(1, -1));
  const N = 21, light = [];
  for (let y = 0; y < N; y++) light.push(new Array(N).fill(true));
  lines.forEach((chars, row) => chars.forEach((c, x) => {
    const top = c === "█" || c === "▀", bottom = c === "█" || c === "▄";
    if (row * 2 < N) light[row * 2][x] = top;
    if (row * 2 + 1 < N) light[row * 2 + 1][x] = bottom;
  }));
  let path = "";
  for (let y = 0; y < N; y++) for (let x = 0; x < N; x++) if (!light[y][x]) path += `M${x + 2} ${y + 2}h1v1h-1z`;
  return `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 ${N + 4} ${N + 4}" shape-rendering="crispEdges"><rect width="100%" height="100%" fill="#fff"/><path d="${path}" fill="#000"/></svg>`;
}

function health() {
  const codes = server.state.commissioning.pairingCodes;
  const fabrics = Object.values(server.state.commissioning.fabrics ?? {}).map((f) => ({ label: f.label || "", vendor: Number(f.rootVendorId ?? 0) }));
  return { ok: true, commissioned: !!server.state.commissioning.commissioned, manual: codes.manualPairingCode, qr: codes.qrPairingCode,
    qr_svg: qrSvg(codes.qrPairingCode), fabrics, devices: bridged.size };
}

// ---- HTTP ------------------------------------------------------------------

function send(res, status, body) {
  const data = JSON.stringify(body);
  res.writeHead(status, { "Content-Type": "application/json", "Content-Length": Buffer.byteLength(data) });
  res.end(data);
}

async function readBody(req) {
  let size = 0;
  const parts = [];
  for await (const chunk of req) {
    size += chunk.length;
    if (size > 2 * 1024 * 1024) throw new Error("request too large");
    parts.push(chunk);
  }
  return parts.length ? JSON.parse(Buffer.concat(parts).toString("utf8")) : {};
}

let queue = Promise.resolve(); // one sync at a time
const httpServer = http.createServer(async (req, res) => {
  if (req.headers.authorization !== `Bearer ${token}`) return send(res, 401, { error: "unauthorized" });
  try {
    const url = new URL(req.url, "http://127.0.0.1");
    if (req.method === "GET" && url.pathname === "/health") return send(res, 200, health());
    if (req.method === "POST" && url.pathname === "/sync") {
      const { devices } = await readBody(req);
      const run = queue.then(() => sync(Array.isArray(devices) ? devices : []));
      queue = run.catch(() => {});
      return send(res, 200, { commands: await run });
    }
    if (req.method === "DELETE" && url.pathname === "/fabrics") {
      send(res, 200, { ok: true });
      await server.factoryReset(); // matter.js restarts the node with no controllers and the same code
      return;
    }
    send(res, 404, { error: "not found" });
  } catch (e) {
    send(res, 400, { error: String(e?.message ?? e) });
  }
});

await server.start();
httpServer.listen(port, "127.0.0.1", () => console.log(`aura-bridge: ready on 127.0.0.1:${port}, Matter on UDP ${udpPort}`));

for (const signal of ["SIGINT", "SIGTERM"]) {
  process.on(signal, async () => {
    httpServer.close();
    try { await server.close(); } catch { /* shutting down anyway */ }
    process.exit(0);
  });
}

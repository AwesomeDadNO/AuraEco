// AuraCore's Matter controller helper, built on matter.js (Apache-2.0).
//
// AuraCore starts this with Node and supervises it. It joins Matter devices to AuraCore's own Matter
// fabric (as an extra controller next to Google Home / Apple Home), reads their state and sends
// commands. It listens on 127.0.0.1 only and answers only requests carrying AuraCore's token.
//
// Environment: AURA_MATTER_PORT, AURA_MATTER_TOKEN, AURA_MATTER_DATA (storage folder).
//
// HTTP API (JSON):
//   GET    /health                      { ok, nodes }
//   GET    /devices                     { devices: [{ id, node, name, kind, on, level, value, unit, available }] }
//   POST   /commission { code }         joins a device by its 11/21-digit pairing code or MT: QR text
//   POST   /command { id, action, value }  action: toggle | on | off | brightness (value 0–100)
//   DELETE /nodes/<nodeId>              removes the device from AuraCore's fabric

import http from "node:http";
import { Environment, Logger, LogLevel, NodeId } from "@matter/main";
import { GeneralCommissioning } from "@matter/main/clusters/general-commissioning";
import { ManualPairingCodeCodec, QrPairingCodeCodec } from "@matter/types";
import { CommissioningController } from "@project-chip/matter.js";

const port = Number(process.env.AURA_MATTER_PORT || 0);
const token = process.env.AURA_MATTER_TOKEN || "";
const dataDir = process.env.AURA_MATTER_DATA || "";
if (!port || token.length < 16 || !dataDir) {
  console.error("aura-matter: AURA_MATTER_PORT, AURA_MATTER_TOKEN and AURA_MATTER_DATA are required");
  process.exit(2);
}

try { Logger.level = LogLevel.WARN; } catch { /* older logger API */ }

const environment = Environment.default;
environment.vars.set("path.root", dataDir);
environment.vars.set("storage.path", dataDir); // matter.js keeps its fabric and node data here

const controller = new CommissioningController({
  environment: { environment, id: "auracore" },
  autoConnect: true,
  adminFabricLabel: "AuraCore",
});
await controller.start();

// ---- Devices ---------------------------------------------------------------

const nodes = new Map(); // nodeId (string) -> PairedNode

async function pairedNode(nodeId) {
  const key = String(nodeId);
  let node = nodes.get(key);
  if (!node) {
    node = await controller.getNode(NodeId(BigInt(key)));
    if (!node.isConnected) node.connect();
    nodes.set(key, node);
  }
  return node;
}

for (const id of controller.getCommissionedNodes()) {
  pairedNode(id).catch((e) => console.error("aura-matter: could not open node", String(id), e?.message ?? e));
}

function endpoints(node) {
  const out = [];
  const walk = (list) => { for (const ep of list) { out.push(ep); walk(ep.getChildEndpoints()); } };
  walk(node.getDevices());
  return out;
}

function nodeName(node, nodeId) {
  const info = (() => { try { return node.basicInformation ?? {}; } catch { return {}; } })();
  return info.nodeLabel || info.productLabel || info.productName || `Matter ${nodeId}`;
}

/** One Aura device per endpoint that is a light, plug or temperature/humidity sensor. */
function describe(nodeId, node) {
  const devices = [];
  const base = nodeName(node, nodeId);
  const eps = endpoints(node);
  for (const ep of eps) {
    const st = ep.state ?? {};
    const id = `${nodeId}:${ep.number}`;
    const name = eps.length > 1 && ep.name && !/^(MA-|endpoint)/i.test(ep.name) ? `${base} ${ep.name}` : base;
    const common = { id, node: String(nodeId), name, available: node.isConnected };
    if (st.onOff) {
      const level = st.levelControl?.currentLevel;
      devices.push({ ...common, kind: st.levelControl ? "light" : "switch", on: !!st.onOff.onOff,
        level: level == null ? null : Math.max(st.onOff.onOff ? 1 : 0, Math.round((level / 254) * 100)) });
    } else if (st.temperatureMeasurement) {
      const v = st.temperatureMeasurement.measuredValue;
      devices.push({ ...common, kind: "sensor", device_class: "temperature", value: v == null ? null : v / 100, unit: "°C" });
    } else if (st.relativeHumidityMeasurement) {
      const v = st.relativeHumidityMeasurement.measuredValue;
      devices.push({ ...common, kind: "sensor", device_class: "humidity", value: v == null ? null : v / 100, unit: "%" });
    }
  }
  return devices;
}

async function listDevices() {
  const out = [];
  for (const id of controller.getCommissionedNodes()) {
    try { out.push(...describe(String(id), await pairedNode(id))); }
    catch (e) { out.push({ id: `${id}:0`, node: String(id), name: `Matter ${id}`, kind: "switch", available: false, error: String(e?.message ?? e) }); }
  }
  return out;
}

function decodeCode(raw) {
  const code = String(raw || "").trim();
  if (/^MT:/i.test(code)) {
    const [qr] = QrPairingCodeCodec.decode(code.toUpperCase());
    return { passcode: qr.passcode, identifierData: { longDiscriminator: qr.discriminator } };
  }
  const digits = code.replace(/[^0-9]/g, "");
  if (digits.length !== 11 && digits.length !== 21) throw new Error("invalid pairing code");
  const manual = ManualPairingCodeCodec.decode(digits);
  return { passcode: manual.passcode, identifierData: { shortDiscriminator: manual.shortDiscriminator } };
}

async function commission(code) {
  const { passcode, identifierData } = decodeCode(code);
  const nodeId = await controller.commissionNode({
    commissioning: {
      regulatoryLocation: GeneralCommissioning.RegulatoryLocationType.IndoorOutdoor,
      regulatoryCountryCode: "XX",
    },
    discovery: { identifierData, discoveryCapabilities: { onIpNetwork: true } },
    passcode,
  });
  await pairedNode(nodeId);
  return String(nodeId);
}

async function command(id, action, value) {
  const [nodeId, epNo] = String(id).split(":");
  if (!/^\d+$/.test(nodeId || "") || !/^\d+$/.test(epNo || "")) throw new Error("invalid device id");
  const node = await pairedNode(nodeId);
  const ep = endpoints(node).find((e) => String(e.number) === epNo);
  if (!ep) throw new Error("unknown device");
  const c = ep.commands;
  switch (action) {
    case "toggle": return c.onOff.toggle();
    case "on": return c.onOff.on();
    case "off": return c.onOff.off();
    case "brightness": {
      const pct = Math.max(0, Math.min(100, Number(value)));
      if (!Number.isFinite(pct)) throw new Error("invalid brightness");
      if (pct === 0) return c.onOff.off();
      return c.levelControl.moveToLevelWithOnOff({ level: Math.max(1, Math.round((pct / 100) * 254)), transitionTime: null,
        optionsMask: {}, optionsOverride: {} });
    }
    default: throw new Error("invalid action");
  }
}

async function remove(nodeId) {
  if (!/^\d+$/.test(nodeId)) throw new Error("invalid node id");
  nodes.delete(nodeId);
  await controller.removeNode(NodeId(BigInt(nodeId)), true);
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
    if (size > 64 * 1024) throw new Error("request too large");
    parts.push(chunk);
  }
  return parts.length ? JSON.parse(Buffer.concat(parts).toString("utf8")) : {};
}

const server = http.createServer(async (req, res) => {
  if (req.headers.authorization !== `Bearer ${token}`) return send(res, 401, { error: "unauthorized" });
  try {
    const url = new URL(req.url, "http://127.0.0.1");
    if (req.method === "GET" && url.pathname === "/health") return send(res, 200, { ok: true, nodes: controller.getCommissionedNodes().length });
    if (req.method === "GET" && url.pathname === "/devices") return send(res, 200, { devices: await listDevices() });
    if (req.method === "POST" && url.pathname === "/commission") {
      const { code } = await readBody(req);
      return send(res, 200, { node: await commission(code) });
    }
    if (req.method === "POST" && url.pathname === "/command") {
      const { id, action, value } = await readBody(req);
      await command(id, action, value);
      return send(res, 200, { ok: true });
    }
    const m = url.pathname.match(/^\/nodes\/(\d+)$/);
    if (req.method === "DELETE" && m) { await remove(m[1]); return send(res, 200, { ok: true }); }
    send(res, 404, { error: "not found" });
  } catch (e) {
    send(res, 400, { error: String(e?.message ?? e) });
  }
});
server.listen(port, "127.0.0.1", () => console.log(`aura-matter: ready on 127.0.0.1:${port}`));

for (const signal of ["SIGINT", "SIGTERM"]) {
  process.on(signal, async () => {
    server.close();
    try { await controller.close(); } catch { /* shutting down anyway */ }
    process.exit(0);
  });
}

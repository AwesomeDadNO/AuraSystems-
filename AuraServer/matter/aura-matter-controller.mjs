// AuraServer Independent Matter Controller (built on Project CHIP matter.js, Apache-2.0).
// Runs locally on 127.0.0.1 with per-run Bearer token authentication and persistent 0700 fabric storage.
// Supports QR (MT:...) and 11/21-digit manual setup codes, device discovery, capability normalization,
// live attribute subscriptions over SSE, authorized cluster commands, Multi-Admin commissioning windows,
// and node removal.

import http from "node:http";
import { Environment, Logger, LogLevel, NodeId } from "@matter/main";
import { GeneralCommissioning } from "@matter/main/clusters/general-commissioning";
import { ManualPairingCodeCodec, QrPairingCodeCodec } from "@matter/types";
import { CommissioningController } from "@project-chip/matter.js";

const port = Number(process.env.AURA_MATTER_PORT || 0);
const token = process.env.AURA_MATTER_TOKEN || "";
const dataDir = process.env.AURA_MATTER_DATA || "";
const fabricLabel = (process.env.AURA_MATTER_FABRIC_LABEL || "AuraCore").slice(0, 32);

if (!port || token.length < 16 || !dataDir) {
  console.error("aura-matter-controller: AURA_MATTER_PORT, AURA_MATTER_TOKEN, AURA_MATTER_DATA required");
  process.exit(2);
}

try {
  Logger.level = LogLevel.WARN;
} catch {
  // older logger API
}

const environment = Environment.default;
environment.vars.set("path.root", dataDir);
environment.vars.set("storage.path", dataDir);

const controller = new CommissioningController({
  environment: { environment, id: "auraserver-matter" },
  autoConnect: true,
  adminFabricLabel: fabricLabel,
});
await controller.start();

const nodes = new Map(); // string(nodeId) -> PairedNode
const sseClients = new Set();

function broadcastSse(event, data) {
  const payload = `event: ${event}\ndata: ${JSON.stringify(data)}\n\n`;
  for (const res of sseClients) {
    try {
      res.write(payload);
    } catch {
      sseClients.delete(res);
    }
  }
}

async function pairedNode(nodeId) {
  const key = String(nodeId);
  let node = nodes.get(key);
  if (!node) {
    node = await controller.getNode(NodeId(BigInt(key)));
    if (!node.isConnected) node.connect();
    try {
      node.events?.attributeChanged?.on?.((evt) => {
        broadcastSse("attribute_changed", {
          node_id: key,
          path: evt?.path,
          value: evt?.value,
          endpoints: describeNode(key, node).endpoints,
        });
      });
    } catch {
      // ignore if event emitter shape differs
    }
    nodes.set(key, node);
  }
  return node;
}

for (const id of controller.getCommissionedNodes()) {
  pairedNode(id).catch((e) => console.error("aura-matter: failed opening node", String(id), e?.message ?? e));
}

function collectEndpoints(node) {
  const out = [];
  const walk = (list) => {
    for (const ep of list || []) {
      out.push(ep);
      walk(ep.getChildEndpoints?.());
    }
  };
  walk(node.getDevices?.() || []);
  return out;
}

function describeNode(nodeId, node) {
  const info = (() => {
    try {
      return node.basicInformation ?? {};
    } catch {
      return {};
    }
  })();
  const nodeName = info.nodeLabel || info.productLabel || info.productName || `Matter ${nodeId}`;
  const eps = collectEndpoints(node);
  const endpoints = [];

  for (const ep of eps) {
    const st = ep.state ?? {};
    const epId = `${nodeId}:${ep.number}`;
    const name = eps.length > 1 && ep.name && !/^(MA-|endpoint)/i.test(ep.name)
      ? `${nodeName} ${ep.name}`
      : nodeName;
    const available = !!node.isConnected;

    if (st.doorLock) {
      const lockStateNum = st.doorLock.lockState;
      const stateStr = lockStateNum === 1 ? "locked" : lockStateNum === 2 ? "unlocked" : "unknown";
      endpoints.push({
        id: epId,
        endpoint: ep.number,
        node_id: nodeId,
        name,
        domain: "lock",
        device_kind: "lock",
        state: stateStr,
        available,
        is_security_sensitive: true,
        capabilities: ["lock_unlock"],
        attributes: { lock_state: lockStateNum },
      });
    } else if (st.thermostat) {
      const tempC = st.thermostat.localTemperature != null ? st.thermostat.localTemperature / 100 : null;
      const heatC = st.thermostat.occupiedHeatingSetpoint != null ? st.thermostat.occupiedHeatingSetpoint / 100 : null;
      endpoints.push({
        id: epId,
        endpoint: ep.number,
        node_id: nodeId,
        name,
        domain: "climate",
        device_kind: "climate",
        state: String(st.thermostat.systemMode ?? "auto"),
        available,
        is_security_sensitive: false,
        capabilities: ["target_temperature", "hvac_mode"],
        attributes: { current_temperature: tempC, target_temperature: heatC, unit: "°C" },
      });
    } else if (st.windowCovering) {
      const pos = st.windowCovering.currentPositionLiftPercent100ths != null
        ? Math.round(st.windowCovering.currentPositionLiftPercent100ths / 100)
        : null;
      endpoints.push({
        id: epId,
        endpoint: ep.number,
        node_id: nodeId,
        name,
        domain: "cover",
        device_kind: "cover",
        state: pos === 0 ? "closed" : "open",
        available,
        is_security_sensitive: false,
        capabilities: ["open_close_stop", "position"],
        attributes: { current_position: pos },
      });
    } else if (st.fanControl) {
      endpoints.push({
        id: epId,
        endpoint: ep.number,
        node_id: nodeId,
        name,
        domain: "fan",
        device_kind: "fan",
        state: (st.fanControl.percentSetting ?? 0) > 0 ? "on" : "off",
        available,
        is_security_sensitive: false,
        capabilities: ["on_off", "fan_speed"],
        attributes: { percentage: st.fanControl.percentSetting ?? 0 },
      });
    } else if (st.onOff) {
      const hasLevel = !!st.levelControl;
      const level = st.levelControl?.currentLevel;
      const pct = level == null ? null : Math.max(st.onOff.onOff ? 1 : 0, Math.round((level / 254) * 100));
      const caps = hasLevel ? ["on_off", "brightness"] : ["on_off"];
      if (st.colorControl) caps.push("color_temp");
      endpoints.push({
        id: epId,
        endpoint: ep.number,
        node_id: nodeId,
        name,
        domain: hasLevel ? "light" : "switch",
        device_kind: hasLevel ? "light" : "switch",
        state: st.onOff.onOff ? "on" : "off",
        available,
        is_security_sensitive: false,
        capabilities: caps,
        attributes: { brightness_pct: pct },
      });
    } else if (st.temperatureMeasurement) {
      const v = st.temperatureMeasurement.measuredValue;
      const c = v == null ? null : v / 100;
      endpoints.push({
        id: epId,
        endpoint: ep.number,
        node_id: nodeId,
        name,
        domain: "sensor",
        device_kind: "temperature_sensor",
        state: c == null ? "unknown" : `${c}`,
        available,
        is_security_sensitive: false,
        capabilities: ["read_metric"],
        attributes: { value: c, unit: "°C" },
      });
    } else if (st.relativeHumidityMeasurement) {
      const v = st.relativeHumidityMeasurement.measuredValue;
      const h = v == null ? null : v / 100;
      endpoints.push({
        id: epId,
        endpoint: ep.number,
        node_id: nodeId,
        name,
        domain: "sensor",
        device_kind: "humidity_sensor",
        state: h == null ? "unknown" : `${h}`,
        available,
        is_security_sensitive: false,
        capabilities: ["read_metric"],
        attributes: { value: h, unit: "%" },
      });
    } else if (st.occupancySensing) {
      const occ = !!st.occupancySensing.occupancy?.occupied;
      endpoints.push({
        id: epId,
        endpoint: ep.number,
        node_id: nodeId,
        name,
        domain: "binary_sensor",
        device_kind: "motion_sensor",
        state: occ ? "on" : "off",
        available,
        is_security_sensitive: false,
        capabilities: ["read_metric"],
        attributes: {},
      });
    }
  }

  return {
    node_id: nodeId,
    name: nodeName,
    vendor_name: info.vendorName || "",
    product_name: info.productName || info.productLabel || "",
    serial_number: info.serialNumber || null,
    available: !!node.isConnected,
    endpoints,
  };
}

function decodeSetupCode(raw) {
  const code = String(raw || "").trim();
  if (/^MT:/i.test(code)) {
    const decoded = QrPairingCodeCodec.decode(code.toUpperCase());
    const qr = Array.isArray(decoded) ? decoded[0] : decoded;
    if (!qr || qr.passcode == null) throw new Error("Invalid Matter QR code");
    return { passcode: qr.passcode, identifierData: { longDiscriminator: qr.discriminator } };
  }
  const digits = code.replace(/[^0-9]/g, "");
  if (digits.length !== 11 && digits.length !== 21) {
    throw new Error("Invalid Matter pairing code (expected MT: QR string or 11/21-digit manual code)");
  }
  const manual = ManualPairingCodeCodec.decode(digits);
  return { passcode: manual.passcode, identifierData: { shortDiscriminator: manual.shortDiscriminator } };
}

async function commission(code) {
  const { passcode, identifierData } = decodeSetupCode(code);
  const nodeId = await controller.commissionNode({
    commissioning: {
      regulatoryLocation: GeneralCommissioning.RegulatoryLocationType.IndoorOutdoor,
      regulatoryCountryCode: "XX",
    },
    discovery: { identifierData, discoveryCapabilities: { onIpNetwork: true } },
    passcode,
  });
  const node = await pairedNode(nodeId);
  return describeNode(String(nodeId), node);
}

async function executeCommand(id, action, params = {}) {
  const [nodeId, epNo] = String(id).split(":");
  if (!/^\d+$/.test(nodeId || "") || !/^\d+$/.test(epNo || "")) {
    throw new Error("Invalid Matter device id (expected nodeId:endpoint)");
  }
  const node = await pairedNode(nodeId);
  const ep = collectEndpoints(node).find((e) => String(e.number) === epNo);
  if (!ep) throw new Error(`Unknown Matter endpoint ${id}`);
  const c = ep.commands;

  switch (action) {
    case "turn_on":
    case "on":
      await c.onOff.on();
      if (params.brightness != null && c.levelControl) {
        const pct = Math.max(1, Math.min(100, Number(params.brightness)));
        await c.levelControl.moveToLevelWithOnOff({
          level: Math.max(1, Math.round((pct / 100) * 254)),
          transitionTime: null,
          optionsMask: {},
          optionsOverride: {},
        });
      }
      break;
    case "turn_off":
    case "off":
      await c.onOff.off();
      break;
    case "toggle":
      await c.onOff.toggle();
      break;
    case "set_brightness": {
      const pct = Math.max(0, Math.min(100, Number(params.brightness ?? params.value ?? 50)));
      if (pct === 0) await c.onOff.off();
      else {
        await c.levelControl.moveToLevelWithOnOff({
          level: Math.max(1, Math.round((pct / 100) * 254)),
          transitionTime: null,
          optionsMask: {},
          optionsOverride: {},
        });
      }
      break;
    }
    case "lock":
      await c.doorLock.lockDoor({});
      break;
    case "unlock":
      await c.doorLock.unlockDoor({});
      break;
    case "open_cover":
      await c.windowCovering.upOrOpen();
      break;
    case "close_cover":
      await c.windowCovering.downOrClose();
      break;
    case "stop_cover":
      await c.windowCovering.stopMotion();
      break;
    default:
      throw new Error(`Unsupported Matter action '${action}'`);
  }

  // Allow Matter subscription attribute report to settle in PairedNode state
  await new Promise((r) => setTimeout(r, 200));
  return describeNode(nodeId, node);
}

function sendJson(res, status, body) {
  const data = JSON.stringify(body);
  res.writeHead(status, {
    "Content-Type": "application/json",
    "Content-Length": Buffer.byteLength(data),
  });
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
  if (req.headers.authorization !== `Bearer ${token}`) {
    return sendJson(res, 401, { error: "unauthorized" });
  }
  try {
    const url = new URL(req.url, "http://127.0.0.1");
    if (req.method === "GET" && url.pathname === "/health") {
      return sendJson(res, 200, {
        ok: true,
        state: "running",
        fabric_label: fabricLabel,
        commissioned_node_count: controller.getCommissionedNodes().length,
      });
    }
    if (req.method === "GET" && url.pathname === "/events") {
      res.writeHead(200, {
        "Content-Type": "text/event-stream",
        "Cache-Control": "no-cache",
        Connection: "keep-alive",
      });
      res.write(`event: ready\ndata: {"ok":true}\n\n`);
      sseClients.add(res);
      req.on("close", () => sseClients.delete(res));
      return;
    }
    if (req.method === "GET" && url.pathname === "/discover") {
      const found = await controller.discoverCommissionableDevices({}, { timeoutSeconds: 3 });
      return sendJson(res, 200, { devices: found || [] });
    }
    if (req.method === "GET" && url.pathname === "/nodes") {
      const list = [];
      for (const id of controller.getCommissionedNodes()) {
        try {
          list.push(describeNode(String(id), await pairedNode(id)));
        } catch (e) {
          list.push({
            node_id: String(id),
            name: `Matter ${id}`,
            available: false,
            error: String(e?.message ?? e),
            endpoints: [],
          });
        }
      }
      return sendJson(res, 200, { nodes: list });
    }
    if (req.method === "POST" && url.pathname === "/commission") {
      const { code } = await readBody(req);
      const node = await commission(code);
      return sendJson(res, 200, { node });
    }
    if (req.method === "POST" && url.pathname === "/command") {
      const { id, action, parameters } = await readBody(req);
      const node = await executeCommand(id, action, parameters || {});
      return sendJson(res, 200, { ok: true, node });
    }
    const maMatch = url.pathname.match(/^\/nodes\/(\d+)\/multi-admin$/);
    if (req.method === "POST" && maMatch) {
      const node = await pairedNode(maMatch[1]);
      if (typeof node.openEnhancedCommissioningWindow === "function") {
        const win = await node.openEnhancedCommissioningWindow(180);
        return sendJson(res, 200, {
          node_id: maMatch[1],
          manual_code: win?.manualPairingCode || null,
          qr_code: win?.qrPairingCode || null,
          ttl_secs: 180,
        });
      }
      return sendJson(res, 400, { error: "Node does not support openEnhancedCommissioningWindow" });
    }
    const delMatch = url.pathname.match(/^\/nodes\/(\d+)$/);
    if (req.method === "DELETE" && delMatch) {
      nodes.delete(delMatch[1]);
      await controller.removeNode(NodeId(BigInt(delMatch[1])), true);
      return sendJson(res, 200, { ok: true });
    }
    sendJson(res, 404, { error: "not found" });
  } catch (e) {
    sendJson(res, 400, { error: String(e?.message ?? e) });
  }
});

server.listen(port, "127.0.0.1", () => {
  console.log(`aura-matter-controller: ready on 127.0.0.1:${port}`);
});

for (const signal of ["SIGINT", "SIGTERM"]) {
  process.on(signal, async () => {
    server.close();
    try {
      await controller.close();
    } catch {
      // shutting down
    }
    process.exit(0);
  });
}

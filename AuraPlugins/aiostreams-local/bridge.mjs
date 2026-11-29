// AIOStreams (local) – an AuraStore test plugin.
//
// Runs a private AIOStreams on loopback and puts a small bridge in front of it on the home network:
//   /<token>/manifest.json            Stremio-compatible manifest with Aura's settings extension
//   /<token>/stream/<type>/<id>.json  stream lookups, forwarded to AIOStreams
//   /<token>/aura/settings            GET/PUT: the settings AuraBox shows natively (debrid, sources, results)
//   /api/v1/debrid|proxy|usenet/...   playback links AIOStreams hands out (they carry their own encrypted keys)
// Everything else is refused. The token in the path is the only key; keep the manifest link private.
// No dependencies beyond Node 24.

import http from 'node:http';
import { spawn } from 'node:child_process';
import crypto from 'node:crypto';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const AIO_DIR = process.env.AIOSTREAMS_DIR || path.join(HERE, '.aiostreams');
const DATA = process.env.AURA_PLUGIN_DATA || path.join(HERE, 'data');
const PORT = Number(process.env.PORT || 7010);
const AIO_PORT = Number(process.env.AIO_PORT || 7011);
const ST_PORT = Number(process.env.STREMTHRU_PORT || 7012);
const ST_BIN = process.env.STREMTHRU_BIN || path.join(HERE, '.stremthru', 'stremthru');
const HOST = process.env.AURA_HOST || lanAddress();
const PUBLIC = `http://${HOST}:${PORT}`;
const AIO = `http://127.0.0.1:${AIO_PORT}`;
const STATE_FILE = path.join(DATA, 'bridge.json');
const PLAYBACK = ['/api/v1/debrid/', '/api/v1/proxy/', '/api/v1/usenet/'];

// Debrid services with a single API key, and the stream sources offered in AuraBox.
const DEBRID = ['realdebrid', 'alldebrid', 'premiumize', 'torbox', 'debridlink', 'easydebrid', 'debrider', 'offcloud'];
const SOURCES = ['torrentio', 'comet', 'mediafusion', 'stremthruTorz', 'meteor', 'sootio', 'peerflix'];
const DEFAULT_SOURCES = ['torrentio', 'comet'];
const RESOLUTIONS = ['2160p', '1440p', '1080p', '720p', '576p', '480p', '360p', '240p', '144p'];

const TEXT = {
  en: {
    debrid: 'Debrid services', debridSub: 'Enter the API key for the services you use. Keys stay on this computer.',
    apiKey: 'API key', sources: 'Stream sources', sourcesSub: 'Addons AIOStreams asks for each title.',
    results: 'Results', maxRes: 'Highest resolution', any: 'Any', cachedOnly: 'Only instantly available (cached)',
    lowQuality: 'Hide cam and telesync releases', noService: 'Add at least one debrid service to get playable streams.',
  },
  nb: {
    debrid: 'Debrid-tjenester', debridSub: 'Skriv inn API-nøkkelen for tjenestene du bruker. Nøklene blir på denne maskinen.',
    apiKey: 'API-nøkkel', sources: 'Strømmekilder', sourcesSub: 'Tilleggene AIOStreams spør for hver tittel.',
    results: 'Resultater', maxRes: 'Høyeste oppløsning', any: 'Alle', cachedOnly: 'Bare klare til avspilling (cachet)',
    lowQuality: 'Skjul cam- og telesync-utgivelser', noService: 'Legg til minst én debrid-tjeneste for å få spillbare strømmer.',
  },
};

fs.mkdirSync(DATA, { recursive: true, mode: 0o700 });
const state = loadState();
let meta = null; // AIOStreams' own service and preset metadata
let aio = null;
let stremthru = null;

function loadState() {
  let s = {};
  try { s = JSON.parse(fs.readFileSync(STATE_FILE, 'utf8')); } catch { /* first run */ }
  s.token ||= crypto.randomBytes(18).toString('base64url');
  s.secretKey ||= crypto.randomBytes(32).toString('hex');
  s.password ||= crypto.randomBytes(24).toString('base64url');
  s.values ||= { maxResolution: '2160p', cachedOnly: true, excludeLowQuality: true, sources: DEFAULT_SOURCES, keys: {} };
  return s;
}

function saveState() {
  fs.writeFileSync(STATE_FILE, JSON.stringify(state, null, 2), { mode: 0o600 });
}

function lanAddress() {
  for (const list of Object.values(os.networkInterfaces())) {
    for (const a of list || []) if (a.family === 'IPv4' && !a.internal && !a.address.startsWith('169.254.')) return a.address;
  }
  return '127.0.0.1';
}

// ---- StremThru process ----------------------------------------------------------------------------
// AIOStreams talks to debrid services (TorBox and others) through StremThru. Its default is a public
// StremThru server; this runs our own on loopback instead, so the debrid key only goes to the debrid service.

function startStremThru() {
  if (!fs.existsSync(ST_BIN)) {
    console.error('StremThru is not built yet. Run ./setup.sh first.');
    process.exit(1);
  }
  const dir = path.join(DATA, 'stremthru');
  fs.mkdirSync(dir, { recursive: true, mode: 0o700 });
  stremthru = spawn(ST_BIN, [], {
    cwd: dir,
    env: {
      ...process.env,
      STREMTHRU_LISTEN_ADDR: `127.0.0.1:${ST_PORT}`,
      STREMTHRU_BASE_URL: `http://127.0.0.1:${ST_PORT}`,
      STREMTHRU_DATA_DIR: '.',
      STREMTHRU_DATABASE_URI: 'sqlite://./stremthru.db',
      STREMTHRU_LOG_LEVEL: process.env.STREMTHRU_LOG_LEVEL || 'WARN',
    },
    stdio: ['ignore', 'pipe', 'pipe'],
  });
  const log = (chunk) => String(chunk).split('\n').filter(Boolean).forEach((l) => console.log('[stremthru] ' + l.slice(0, 400)));
  stremthru.stdout.on('data', log);
  stremthru.stderr.on('data', log);
  stremthru.on('exit', (code) => { console.error(`StremThru stopped (${code}).`); aio?.kill(); process.exit(1); });
}

// ---- AIOStreams process ---------------------------------------------------------------------------

function startAIOStreams() {
  const entry = path.join(AIO_DIR, 'packages/server/dist/server.js');
  if (!fs.existsSync(entry)) {
    console.error('AIOStreams is not built yet. Run ./setup.sh first.');
    process.exit(1);
  }
  // Runs in the data folder: AIOStreams keeps its database, cache and reports relative to it.
  aio = spawn(process.execPath, [entry], {
    cwd: DATA,
    env: {
      ...process.env,
      BASE_URL: PUBLIC,
      PORT: String(AIO_PORT),
      SECRET_KEY: state.secretKey,
      // Relative ("./"): AIOStreams does not decode an absolute sqlite:// path, so a space becomes %20 on disk.
      DATABASE_URI: 'sqlite://./aiostreams.sqlite',
      BUILTIN_STREMTHRU_URL: `http://127.0.0.1:${ST_PORT}`,
      LOG_LEVEL: process.env.AIO_LOG_LEVEL || 'warn',
      ADDON_NAME: 'AIOStreams (local)',
    },
    stdio: ['ignore', 'pipe', 'pipe'],
  });
  const log = (chunk) => String(chunk).split('\n').filter(Boolean).forEach((l) => console.log('[aiostreams] ' + l.slice(0, 400)));
  aio.stdout.on('data', log);
  aio.stderr.on('data', log);
  aio.on('exit', (code) => { console.error(`AIOStreams stopped (${code}).`); process.exit(1); });
}

async function aioJSON(method, url, body, auth) {
  const headers = { 'Content-Type': 'application/json' };
  if (auth) headers.Authorization = 'Basic ' + Buffer.from(`${state.uuid}:${state.password}`).toString('base64');
  const res = await fetch(AIO + url, { method, headers, body: body ? JSON.stringify(body) : undefined, signal: AbortSignal.timeout(30000) });
  const json = await res.json().catch(() => ({}));
  if (!json.success) throw new Error(json.error?.message || `AIOStreams answered ${res.status}`);
  return json.data;
}

async function waitForAIOStreams() {
  for (let i = 0; i < 120; i++) {
    try {
      const data = await aioJSON('GET', '/api/v1/status');
      meta = data.settings;
      return;
    } catch { await new Promise((r) => setTimeout(r, 500)); }
  }
  throw new Error('AIOStreams did not start.');
}

// ---- Settings ↔ AIOStreams config -------------------------------------------------------------------

const preset = (id) => meta.presets.find((p) => p.ID === id);

function presetDefaults(id) {
  const options = {};
  for (const o of preset(id)?.OPTIONS || []) if (o.default !== undefined && o.default !== null) options[o.id] = o.default;
  return options;
}

function buildConfig(v) {
  const max = RESOLUTIONS.indexOf(v.maxResolution);
  return {
    addonName: 'AIOStreams (local)',
    services: DEBRID.filter((id) => v.keys[id]).map((id) => ({ id, enabled: true, credentials: { apiKey: v.keys[id] } })),
    presets: v.sources.filter((id) => preset(id)).map((id) => ({ type: id, instanceId: id, enabled: true, options: presetDefaults(id) })),
    formatter: { id: 'gdrive' },
    excludedResolutions: max > 0 ? RESOLUTIONS.slice(0, max) : [],
    excludedQualities: v.excludeLowQuality ? ['CAM', 'SCR', 'TS', 'TC'] : [],
    excludeUncached: !!v.cachedOnly,
    // Service Wrap: the addons (Torrentio, Comet, …) only find torrents; this AIOStreams checks the debrid
    // service and makes the playback links itself. The debrid key never leaves this computer, and playback
    // does not depend on a public addon server resolving the file (those answer with an error video when they fail).
    serviceWrap: { enabled: true },
    sortCriteria: {
      global: [
        { key: 'cached', direction: 'desc' },
        { key: 'resolution', direction: 'desc' },
        { key: 'quality', direction: 'desc' },
        { key: 'size', direction: 'desc' },
      ],
    },
  };
}

async function pushConfig() {
  const config = buildConfig(state.values);
  if (!state.uuid) {
    const data = await aioJSON('POST', '/api/v1/user', { config, password: state.password });
    state.uuid = data.uuid;
    state.encryptedPassword = data.encryptedPassword;
  } else {
    try {
      await aioJSON('PUT', '/api/v1/user', { config }, true);
      const data = await aioJSON('GET', '/api/v1/user', null, true);
      state.encryptedPassword = data.encryptedPassword;
    } catch (e) {
      // AIOStreams lost the configuration (new database): make it again from the saved settings.
      if (!/not found|does not exist|invalid.*(uuid|password)|credentials/i.test(e.message)) throw e;
      state.uuid = null;
      return pushConfig();
    }
  }
  saveState();
}

function settingsDoc(lang) {
  const t = TEXT[lang] || TEXT.en;
  const v = state.values;
  const services = meta.services || {};
  const doc = {
    schemaVersion: 1,
    sections: [
      {
        id: 'debrid', title: t.debrid, description: t.debridSub,
        fields: DEBRID.filter((id) => services[id]).map((id) => ({
          id: 'key.' + id, type: 'secret', label: services[id].name, placeholder: t.apiKey, set: !!v.keys[id],
        })),
      },
      {
        id: 'sources', title: t.sources, description: t.sourcesSub,
        fields: SOURCES.filter((id) => preset(id)).map((id) => ({
          id: 'source.' + id, type: 'toggle', label: preset(id).NAME,
          description: String(preset(id).DESCRIPTION || '').replace(/\s+/g, ' ').slice(0, 140), value: v.sources.includes(id),
        })),
      },
      {
        id: 'results', title: t.results,
        fields: [
          { id: 'maxResolution', type: 'select', label: t.maxRes, value: v.maxResolution,
            options: [{ value: 'any', label: t.any }, ...['2160p', '1080p', '720p'].map((r) => ({ value: r, label: r === '2160p' ? '4K' : r }))] },
          { id: 'cachedOnly', type: 'toggle', label: t.cachedOnly, value: !!v.cachedOnly },
          { id: 'excludeLowQuality', type: 'toggle', label: t.lowQuality, value: !!v.excludeLowQuality },
        ],
      },
    ],
  };
  if (!DEBRID.some((id) => v.keys[id])) doc.notice = t.noService;
  return doc;
}

function applyValues(values) {
  if (!values || typeof values !== 'object') throw new Error('values missing');
  const next = structuredClone(state.values);
  for (const [key, value] of Object.entries(values)) {
    if (key.startsWith('key.') && DEBRID.includes(key.slice(4))) {
      if (value === null) delete next.keys[key.slice(4)];
      else if (typeof value === 'string' && value.trim()) next.keys[key.slice(4)] = value.trim().slice(0, 300);
    } else if (key.startsWith('source.') && SOURCES.includes(key.slice(7)) && typeof value === 'boolean') {
      const id = key.slice(7);
      next.sources = value ? [...new Set([...next.sources, id])] : next.sources.filter((s) => s !== id);
    } else if (key === 'maxResolution' && ['any', '2160p', '1080p', '720p'].includes(value)) {
      next.maxResolution = value;
    } else if ((key === 'cachedOnly' || key === 'excludeLowQuality') && typeof value === 'boolean') {
      next[key] = value;
    } else {
      throw new Error('Unknown setting: ' + key);
    }
  }
  return next;
}

// ---- HTTP ---------------------------------------------------------------------------------------------

function send(res, status, body, type = 'application/json; charset=utf-8') {
  const data = typeof body === 'string' ? body : JSON.stringify(body);
  res.writeHead(status, { 'Content-Type': type, 'Content-Length': Buffer.byteLength(data), 'Cache-Control': 'no-store' });
  res.end(data);
}

function readBody(req, limit = 65536) {
  return new Promise((resolve, reject) => {
    let size = 0;
    const chunks = [];
    req.on('data', (c) => { size += c.length; if (size > limit) { reject(new Error('too large')); req.destroy(); } else chunks.push(c); });
    req.on('end', () => resolve(Buffer.concat(chunks).toString('utf8')));
    req.on('error', reject);
  });
}

// Forwards a request to AIOStreams as is (status, headers and body, redirects untouched).
function forward(req, res, target) {
  const up = http.request(AIO + target, { method: req.method, headers: { ...req.headers, host: `127.0.0.1:${AIO_PORT}` } }, (r) => {
    res.writeHead(r.statusCode || 502, r.headers);
    r.pipe(res);
  });
  up.on('error', () => { if (!res.headersSent) send(res, 502, { error: 'AIOStreams is not answering' }); else res.destroy(); });
  req.pipe(up);
}

// AIOStreams answers with hundreds of results and long descriptions (often several hundred KB).
// AuraBox only plays direct links, so send the best playable ones, already sorted, in a compact form.
const MAX_STREAMS = 40;
async function lookup(target) {
  const res = await fetch(AIO + target, { signal: AbortSignal.timeout(60000) });
  const body = await res.json().catch(() => ({}));
  const streams = (Array.isArray(body.streams) ? body.streams : [])
    .filter((s) => typeof s.url === 'string' && /^https?:\/\//.test(s.url) && !s.behaviorHints?.proxyHeaders)
    .slice(0, MAX_STREAMS)
    .map((s) => ({
      // AuraBox labels a source with the first line of `title`, else `name`; AIOStreams' name is the short one.
      name: String(s.name || '').replace(/\s+/g, ' ').trim().slice(0, 120),
      description: String(s.description || '').split('\n').slice(0, 3).join('\n').slice(0, 300),
      url: s.url,
      behaviorHints: { filename: s.behaviorHints?.filename, videoSize: s.behaviorHints?.videoSize },
    }));
  return { streams };
}

function manifest() {
  return {
    id: 'no.aura.local.aiostreams',
    version: '1.0.0',
    name: 'AIOStreams (local)',
    description: 'Your own AIOStreams on this computer, with debrid services and stream sources set up in AuraBox.',
    publisher: 'Local test plugin',
    resources: ['stream'],
    types: ['movie', 'series'],
    idPrefixes: ['tt'],
    catalogs: [],
    behaviorHints: { configurable: false },
    aura: { settings: { path: `/${state.token}/aura/settings` } },
  };
}

const server = http.createServer(async (req, res) => {
  const url = new URL(req.url, PUBLIC);
  const parts = url.pathname.split('/').filter(Boolean);
  try {
    if (PLAYBACK.some((p) => url.pathname.startsWith(p)) && (req.method === 'GET' || req.method === 'HEAD')) {
      return forward(req, res, url.pathname + url.search);
    }
    if (parts[0] !== state.token) return send(res, 404, { error: 'not found' });
    const rest = '/' + parts.slice(1).join('/');
    if (rest === '/manifest.json' && req.method === 'GET') return send(res, 200, manifest());
    const stream = rest.match(/^\/stream\/(movie|series)\/(tt\d{1,10}(?::\d{1,4}:\d{1,5})?)\.json$/);
    if (stream && req.method === 'GET') {
      if (!state.uuid) return send(res, 200, { streams: [] });
      return send(res, 200, await lookup(`/stremio/${state.uuid}/${encodeURIComponent(state.encryptedPassword)}/stream/${stream[1]}/${stream[2]}.json`));
    }
    if (rest === '/aura/settings') {
      const lang = String(req.headers['accept-language'] || 'en').slice(0, 2).toLowerCase();
      if (req.method === 'GET') return send(res, 200, settingsDoc(lang));
      if (req.method === 'PUT') {
        const body = JSON.parse(await readBody(req) || '{}');
        const previous = state.values;
        state.values = applyValues(body.values);
        try {
          await pushConfig();
        } catch (e) {
          state.values = previous;
          return send(res, 400, { ok: false, error: e.message });
        }
        return send(res, 200, { ok: true, settings: settingsDoc(lang) });
      }
    }
    send(res, 404, { error: 'not found' });
  } catch (e) {
    send(res, 400, { ok: false, error: e.message });
  }
});

startStremThru();
startAIOStreams();
await waitForAIOStreams();
await pushConfig().catch((e) => console.error('Could not save the AIOStreams config: ' + e.message));
server.listen(PORT, '0.0.0.0', () => {
  console.log('\nAIOStreams (local) is running.');
  console.log('Add this link in AuraBox → AuraStore → Add plugin (developer mode must allow local plugins):\n');
  console.log(`  ${PUBLIC}/${state.token}/manifest.json\n`);
});
for (const sig of ['SIGINT', 'SIGTERM']) process.on(sig, () => { aio?.kill(); stremthru?.kill(); process.exit(0); });

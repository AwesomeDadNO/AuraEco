// AuraCore dashboard. Plain JS, no build step. Uses only AuraCore's own /api/v1 endpoints.
// All text from the server goes in via textContent (h() below), never innerHTML.
// Every visible string is English and goes through t(); translations live in i18n.js.
'use strict';
(() => {
  const $ = (sel) => document.querySelector(sel);

  // ---- Language --------------------------------------------------------------

  const LANGS = window.AURA_LANGS || [['en', 'English', 'en-US']];
  const DICTS = window.AURA_I18N || {};
  function pickLang() {
    const saved = localStorage.getItem('aura.lang');
    if (saved && LANGS.some(([c]) => c === saved)) return saved;
    for (const l of navigator.languages || [navigator.language || 'en']) {
      let code = String(l).toLowerCase().split('-')[0];
      if (code === 'no' || code === 'nn') code = 'nb';
      if (LANGS.some(([c]) => c === code)) return code;
    }
    return 'en';
  }
  let lang = pickLang();
  const locale = () => (LANGS.find(([c]) => c === lang) || LANGS[0])[2];
  function t(s, vars) {
    const out = (DICTS[lang] && DICTS[lang][s]) || s;
    return vars ? out.replace(/\{(\w+)\}/g, (m, k) => (k in vars ? vars[k] : m)) : out;
  }
  /** Picks the singular or plural English source and translates it. */
  const tn = (n, one, many) => t(n === 1 ? one : many, { n: num(n) });
  function setLang(code) {
    lang = code;
    localStorage.setItem('aura.lang', code);
    applyStatic();
    render();
  }
  /** Static text in index.html: data-i18n, data-i18n-label (aria-label) and data-i18n-placeholder. */
  function applyStatic() {
    document.documentElement.lang = lang;
    document.querySelectorAll('[data-i18n]').forEach((el) => { el.textContent = t(el.dataset.i18n); });
    document.querySelectorAll('[data-i18n-label]').forEach((el) => { el.setAttribute('aria-label', t(el.dataset.i18nLabel)); });
    document.querySelectorAll('[data-i18n-placeholder]').forEach((el) => { el.placeholder = t(el.dataset.i18nPlaceholder); });
  }

  // ---- DOM helpers ---------------------------------------------------------

  function h(tag, attrs, ...kids) {
    const el = document.createElement(tag);
    for (const [k, v] of Object.entries(attrs || {})) {
      if (v == null || v === false) continue;
      if (k.startsWith('on') && typeof v === 'function') el.addEventListener(k.slice(2).toLowerCase(), v);
      else if (k === 'class') el.className = v;
      else if (k === 'value') el.value = v;
      else el.setAttribute(k, v === true ? '' : v);
    }
    for (const kid of kids.flat(Infinity)) {
      if (kid == null || kid === false) continue;
      el.append(kid instanceof Node ? kid : String(kid));
    }
    return el;
  }
  const svg = (d) => {
    const s = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
    s.setAttribute('viewBox', '0 0 24 24');
    s.setAttribute('aria-hidden', 'true');
    const p = document.createElementNS('http://www.w3.org/2000/svg', 'path');
    p.setAttribute('d', d);
    s.append(p);
    return s;
  };

  // ---- State & API ---------------------------------------------------------

  const TABS = [
    ['oversikt', 'Overview', 'M3 3h7v9H3zM14 3h7v5h-7zM14 12h7v9h-7zM3 16h7v5H3z'],
    ['hjem', 'Home', 'M3 11l9-8 9 8M5 10v10h14V10M10 20v-6h4v6'],
    ['media', 'Media', 'M9 18V5l12-2v13M9 18a3 3 0 1 1-6 0 3 3 0 0 1 6 0zM21 16a3 3 0 1 1-6 0 3 3 0 0 1 6 0z'],
    ['enheter', 'Devices', 'M4 5h16v10H4zM8 19h8M12 15v4'],
    ['synk', 'Sync', 'M21 12a9 9 0 0 1-15.5 6.2M3 12a9 9 0 0 1 15.5-6.2M18 2v4h-4M6 22v-4h4'],
    ['integrasjoner', 'Integrations', 'M10 13a5 5 0 0 0 7 0l3-3a5 5 0 0 0-7-7l-1 1M14 11a5 5 0 0 0-7 0l-3 3a5 5 0 0 0 7 7l1-1'],
    ['system', 'System', 'M4 21v-7M4 10V3M12 21v-9M12 8V3M20 21v-5M20 12V3M1 14h6M9 8h6M17 16h6'],
  ];
  const ICON = {
    library: 'M9 18V5l12-2v13M9 18a3 3 0 1 1-6 0 3 3 0 0 1 6 0zM21 16a3 3 0 1 1-6 0 3 3 0 0 1 6 0z',
    logout: 'M15 3h4a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2h-4M10 17l-5-5 5-5M5 12h11',
    light: 'M9 18h6M10 22h4M12 2a7 7 0 0 0-4 12.7V17h8v-2.3A7 7 0 0 0 12 2z',
    switch: 'M9 2v6M15 2v6M6 8h12v4a6 6 0 0 1-12 0zM12 18v4',
    fan: 'M12 12m-2 0a2 2 0 1 0 4 0a2 2 0 1 0-4 0M12 10c0-4 1-7 4-7s3 4-1 7M14 12c4 0 7 1 7 4s-4 3-7-1M12 14c0 4-1 7-4 7s-3-4 1-7M10 12c-4 0-7-1-7-4s4-3 7 1',
    cover: 'M4 4h16v16H4zM4 9h16M4 14h16',
    climate: 'M14 14.8V4a2 2 0 0 0-4 0v10.8a4 4 0 1 0 4 0z',
    lock: 'M5 11h14v10H5zM8 11V7a4 4 0 0 1 8 0v4',
    unlock: 'M5 11h14v10H5zM8 11V7a4 4 0 0 1 7.5-2',
    media: 'M3 5h18v12H3zM8 21h8',
    humidity: 'M12 3s6 6.5 6 11a6 6 0 0 1-12 0c0-4.5 6-11 6-11z',
    scene: 'M12 3l2.5 5.5L20 9l-4 4 1 6-5-3-5 3 1-6-4-4 5.5-.5z',
    doorbell: 'M7 2h10v20H7zM12 15a2.5 2.5 0 1 0 0-.01M10 6h4',
    camera: 'M3 7h13v10H3zM16 10l5-3v10l-5-3',
  };
  const store = { tab: 'oversikt', needLogin: false, code: null, syncProfile: null, logs: null, home: null, room: '', homeBusy: {} };

  class LoginNeeded extends Error {}

  async function api(path, { method = 'GET', body, headers = {} } = {}) {
    const res = await fetch(path, {
      method, cache: 'no-store', credentials: 'same-origin',
      headers: body !== undefined ? { 'Content-Type': 'application/json', ...headers } : headers,
      body: body !== undefined ? JSON.stringify(body) : undefined,
    });
    if (res.status === 401) throw new LoginNeeded();
    const data = await res.json().catch(() => ({}));
    if (!res.ok) throw new Error(data.detail || data.error || 'HTTP ' + res.status);
    return data;
  }
  async function tryApi(path) {
    try { return await api(path); } catch (e) {
      if (e instanceof LoginNeeded) store.needLogin = true;
      return null;
    }
  }

  function setSave(text, tone) {
    const el = $('#save-state');
    el.textContent = text;
    el.className = 'save-state' + (tone ? ' ' + tone : '');
    if (tone === 'ok') setTimeout(() => { if (el.textContent === text) el.textContent = ''; }, 2500);
  }

  async function load() {
    store.needLogin = false;
    const [state, settings, lib, ts, profiles, home] = await Promise.all([
      tryApi('/api/v1/state'), tryApi('/api/v1/settings'),
      tryApi('/api/v1/admin/library'), tryApi('/api/v1/tailscale/status'), tryApi('/api/v1/sync/manage/profiles'),
      tryApi('/api/v1/home'),
    ]);
    if (state && !state.setup_complete) { location.href = '/setup'; return; }
    Object.assign(store, { state, settings, lib, ts, home, profiles: profiles ? profiles.profiles || [] : null });
    if (store.needLogin) { showLogin(); return; }
    $('#login').hidden = true;
    render();
  }

  async function saveSettings(mutate) {
    if (!store.settings) return;
    const next = structuredClone(store.settings);
    mutate(next);
    setSave(t('Saving …'));
    try {
      store.settings = await api('/api/v1/settings', { method: 'PUT', body: next });
      setSave(t('Saved'), 'ok');
      renderHero();
    } catch (e) { handleError(e, t('Could not save')); }
  }

  /** Saves Home Assistant settings; a new address or token is checked by the server before it is kept. */
  async function saveHome(body) {
    setSave(t('Saving …'));
    try {
      store.home = await api('/api/v1/home/config', { method: 'PUT', body });
      setSave(t('Saved'), 'ok');
      renderHero();
      renderPage();
      return true;
    } catch (e) { handleError(e, t('Could not save')); return false; }
  }

  async function refreshHome() {
    const d = await tryApi('/api/v1/home');
    if (store.needLogin) return showLogin();
    if (d) store.home = d;
  }

  function handleError(e, prefix) {
    if (e instanceof LoginNeeded) { showLogin(); return; }
    setSave(prefix + ': ' + e.message, 'err');
  }

  // ---- Small components ----------------------------------------------------

  function card({ title, sub, cls = '', head } = {}, ...body) {
    return h('section', { class: 'card ' + cls },
      h('div', { class: 'card-head' },
        h('div', {}, h('h3', {}, title), sub ? h('div', { class: 'sub' }, sub) : null),
        head || null),
      ...body);
  }
  const big = (value, unit, huge) => h('div', { class: 'big' + (huge ? ' huge' : '') }, h('b', {}, value), unit ? h('span', {}, unit) : null);
  const row = (left, right) => h('div', { class: 'row' }, h('span', {}, left), h('span', { class: 'val' }, right));
  const pill = (text, tone) => h('span', { class: 'pill' + (tone ? ' ' + tone : '') }, text);
  const empty = (text) => h('p', { class: 'empty' }, text);
  const subhead = (text) => h('div', { class: 'subhead' }, text);
  const onOff = (on) => (on ? t('On') : t('Off'));

  function btn(label, onClick, cls = '') {
    const b = h('button', { type: 'button', class: 'btn ' + cls }, label);
    b.addEventListener('click', async () => {
      b.disabled = true;
      try { await onClick(b); } catch (e) { handleError(e, t('Error')); } finally { b.disabled = false; }
    });
    return b;
  }
  const linkBtn = (label, href, cls = '') => h('a', { class: 'btn ' + cls, href }, label);

  function switchBtn(label, checked, onToggle) {
    const b = h('button', { type: 'button', role: 'switch', class: 'switch', 'aria-checked': String(!!checked), 'aria-label': label });
    b.addEventListener('click', () => {
      const on = b.getAttribute('aria-checked') !== 'true';
      b.setAttribute('aria-checked', String(on));
      onToggle(on);
    });
    return b;
  }
  const sw = (label, checked, onToggle, help) =>
    h('div', { class: 'switch-row' }, h('div', {}, h('div', { class: 'label' }, label), help ? h('div', { class: 'help' }, help) : null), switchBtn(label, checked, onToggle));

  function input(value, onSave, { type = 'text', placeholder, min, max, step } = {}) {
    const el = h('input', { type, placeholder, min, max, step, value: value ?? '', spellcheck: 'false', autocomplete: 'off' });
    if (onSave) el.addEventListener('change', () => onSave(el.value.trim()));
    return el;
  }
  function select(options, value, onSave) {
    const el = h('select', {}, options.map(([v, l]) => h('option', { value: v }, l)));
    el.value = value ?? options[0][0];
    if (onSave) el.addEventListener('change', () => onSave(el.value));
    return el;
  }
  const field = (label, control, help) => h('label', { class: 'field' }, h('span', {}, label), control, help ? h('span', { class: 'help' }, help) : null);
  const secretInput = (isSet) => input('', null, { type: 'password', placeholder: isSet ? t('Saved – type to replace') : t('Not set') });
  function secret(label, isSet, onSave) {
    const el = secretInput(isSet);
    el.addEventListener('change', () => { const v = el.value.trim(); if (v) onSave(v); });
    return field(label, el);
  }

  function fmtDate(s) {
    if (!s) return t('Never');
    const d = new Date(s);
    if (isNaN(d) || d.getFullYear() < 2000) return t('Never');
    return d.toLocaleString(locale(), { dateStyle: 'medium', timeStyle: 'short' });
  }
  const num = (n, digits) => Number(n || 0).toLocaleString(locale(), digits != null ? { maximumFractionDigits: digits } : undefined);
  const deviceType = (type) => ({ PHONE: t('Phone'), TABLET: t('Tablet'), TV: 'TV', DESKTOP: t('Computer'), AMP: 'AuraAmp', REMOTE: t('Remote'), ADMIN: 'Admin' }[type] || type);

  function devices() {
    const map = (store.settings && store.settings.devices) || {};
    return Object.values(map).sort((a, b) => (a.name || '').localeCompare(b.name || '', locale()));
  }

  // ---- Actions ---------------------------------------------------------------

  async function newCode() {
    store.code = await api('/api/v1/devices/code', { method: 'POST' });
    renderHero();
    if (store.tab === 'enheter') renderPage();
  }
  function codeView() {
    const c = store.code;
    if (!c || !c.code || new Date(c.expires_at) < new Date()) return null;
    return h('div', { class: 'rows' },
      h('div', { class: 'code', 'aria-label': t('Pairing code') + ' ' + c.code }, [...String(c.code)].map((d) => h('span', {}, d))),
      h('span', { class: 'muted', style: 'font-size:13px' }, t('Valid until {time}', { time: new Date(c.expires_at).toLocaleTimeString(locale(), { timeStyle: 'short' }) })));
  }
  async function scanLibrary() {
    store.lib = await api('/api/v1/admin/library/scan', { method: 'POST' });
    setSave(t('Scan started'), 'ok');
    renderPage();
  }
  async function serverAction(action) {
    const q = action === 'restart' ? t('AuraCore will restart. Continue?') : t('AuraCore will quit and this page will stop responding. Continue?');
    if (!confirm(q)) return;
    await api('/api/v1/admin/server/' + action, { method: 'POST' });
    setSave(action === 'restart' ? t('Restarting …') : t('Quitting …'), 'ok');
    if (action === 'restart') setTimeout(load, 4000);
  }
  async function logout() {
    if (!confirm(t('Log out of AuraCore?'))) return;
    await fetch('/api/v1/logout', { method: 'POST', credentials: 'same-origin' });
    location.reload();
  }

  // ---- Smart home helpers ----------------------------------------------------

  const homeReady = () => !!store.home && (store.home.connected || !!(store.home.hue && store.home.hue.connected)
    || !!(store.home.matter && store.home.matter.state === 'running' && store.home.matter.devices > 0)
    || !!(store.home.nest && store.home.nest.connected)
    || !!(store.home.gree && store.home.gree.devices && store.home.gree.devices.length)
    || !!(store.home.tuya && store.home.tuya.connected));
  const homeLights = () => (store.home ? store.home.devices.filter((d) => d.kind === 'light') : []);
  function homeValue(d) {
    if (d.value == null) return '';
    const unit = d.unit || (d.kind === 'climate' ? '°' : '');
    return num(d.value, 1) + (unit.startsWith('°') || unit === '%' ? '' : ' ') + unit;
  }
  function homeState(d) {
    if (!d.available) return t('Unavailable');
    switch (d.kind) {
      case 'light': return d.on ? (d.brightness != null ? t('On · {n} %', { n: d.brightness }) : t('On')) : t('Off');
      case 'switch': case 'fan': return onOff(d.on);
      case 'cover': return d.on ? t('Open') : t('Closed');
      case 'lock': return d.on ? t('Unlocked') : t('Locked');
      case 'media': return d.on ? t('Playing') : d.state === 'off' ? t('Off') : t('Idle');
      case 'climate':
        if (d.modes && !d.on) return t('Off');
        return [d.modes ? modeName(d.mode) : null, d.target != null ? t('Target {n}°', { n: num(d.target, 1) }) : onOff(d.on)].filter(Boolean).join(' · ');
      case 'sensor':
        if (d.device_class === 'door') return d.on ? t('Open') : t('Closed');
        return d.device_class === 'humidity' ? t('Humidity') : t('Temperature');
      case 'doorbell': case 'camera': return d.last_event ? eventText(d.last_event) : t('No events yet');
      default: return d.state;
    }
  }
  async function homeDo(d, action, value, option) {
    store.homeBusy[d.id] = true;
    try {
      await api('/api/v1/home/action', { method: 'POST', body: { entity_id: d.id, action, value, option } });
      await new Promise((r) => setTimeout(r, 400)); // give Home Assistant a moment to report the new state
      await refreshHome();
    } catch (e) { handleError(e, t('Error')); }
    delete store.homeBusy[d.id];
    if (store.tab === 'hjem') renderPage();
  }

  const modeName = (m) => ({ auto: t('Auto'), cool: t('Cooling'), dry: t('Drying'), fan: t('Fan only'), heat: t('Heating') }[m] || m);
  const fanName = (f) => (f === 'auto' ? t('Auto') : f);

  function deviceTile(d) {
    const icon = d.kind === 'lock' ? (d.on ? ICON.unlock : ICON.lock) : d.kind === 'sensor' && d.device_class === 'humidity' ? ICON.humidity : ICON[d.kind] || ICON.switch;
    const lit = d.on && ['light', 'switch', 'fan', 'media', 'cover'].includes(d.kind);
    // Heat pumps (climate with modes) can be switched on and off from the tile.
    const toggles = (['light', 'switch', 'fan', 'cover', 'media'].includes(d.kind) || (d.kind === 'climate' && !!d.modes)) && d.available;
    const busy = !!store.homeBusy[d.id];
    const tile = h('div', { class: 'card tile' + (lit ? ' lit' : '') + (d.available ? '' : ' unavailable') },
      h('div', { class: 'tile-top' },
        h('span', { class: 'tile-icon' }, svg(icon)),
        toggles ? switchBtn(d.name, d.on, () => homeDo(d, 'toggle')) : null),
      d.kind === 'sensor' || d.kind === 'climate' ? big(homeValue(d) || '–') : null,
      h('div', { class: 'tile-text' },
        h('span', { class: 'tile-name' }, d.name),
        h('span', { class: 'tile-state' }, [store.room ? null : d.room, homeState(d)].filter(Boolean).join(' · '))));
    if (d.kind === 'light' && d.dimmable && d.available) {
      const r = h('input', { type: 'range', class: 'dim', min: 0, max: 100, step: 1, value: d.brightness ?? 0, 'aria-label': t('Brightness') + ' – ' + d.name });
      r.addEventListener('change', () => homeDo(d, 'brightness', Number(r.value)));
      tile.append(r);
    }
    if (d.kind === 'climate' && d.available && d.target != null) {
      const step = d.modes ? 1 : 0.5; // heat pumps take whole degrees
      tile.append(h('div', { class: 'actions' },
        btn('−', () => homeDo(d, 'temperature', d.target - step), 'small'),
        btn('+', () => homeDo(d, 'temperature', d.target + step), 'small')));
    }
    if (d.kind === 'climate' && d.available && d.modes) {
      tile.append(h('div', { class: 'fields' },
        field(t('Mode'), select(d.modes.map((m) => [m, modeName(m)]), d.mode, (v) => homeDo(d, 'mode', null, v))),
        d.fans ? field(t('Fan'), select(d.fans.map((f) => [f, fanName(f)]), d.fan, (v) => homeDo(d, 'fan', null, v))) : null));
    }
    if ((d.kind === 'doorbell' || d.kind === 'camera') && d.last_event && d.last_event.event_id) {
      const img = h('img', { class: 'event-shot', src: eventImage(d.last_event), alt: eventText(d.last_event), loading: 'lazy' });
      img.addEventListener('error', () => img.remove()); // not every model keeps snapshots
      tile.append(img);
    }
    if ((d.kind === 'doorbell' || d.kind === 'camera') && d.live && d.available) {
      tile.append(h('div', { class: 'actions' }, btn(t('Live view'), () => nestLive(d), 'small primary')));
    }
    if (d.kind === 'lock' && d.available) {
      tile.append(h('div', { class: 'actions' }, d.on
        ? btn(t('Lock'), () => homeDo(d, 'off'), 'small')
        : btn(t('Unlock'), async () => { if (confirm(t('Unlock {name}?', { name: d.name }))) await homeDo(d, 'on'); }, 'small')));
    }
    if (busy) tile.setAttribute('aria-busy', 'true');
    return tile;
  }

  function homeSetupCard(cls = '') {
    const hm = store.home || {};
    const addr = input(hm.address || '', null, { placeholder: 'http://homeassistant.local:8123' });
    const token = secretInput(hm.configured);
    const head = !hm.configured ? pill(t('Not set up')) : !hm.enabled ? pill(t('Off'))
      : hm.connected ? pill(t('Connected'), 'ok') : pill(t('Error'), 'err');
    return card({ title: 'Home Assistant', sub: t('Rooms, devices and scenes'), cls, head },
      hm.configured ? sw(t('Use Home Assistant'), hm.enabled, (on) => saveHome({ enabled: on })) : null,
      field(t('Address'), addr),
      field(t('Access token'), token, t('In Home Assistant: your profile → Security → Long-lived access tokens → Create token.')),
      hm.error ? h('span', { class: 'result err' }, hm.error) : null,
      hm.connected ? h('div', { class: 'rows' },
        row(t('Version'), hm.version || '–'),
        row(t('Devices'), num(hm.devices.length)),
        row(t('Rooms'), num(hm.rooms.length))) : null,
      h('div', { class: 'actions' }, btn(hm.configured ? t('Save') : t('Connect'), async () => {
        const body = { address: addr.value.trim(), enabled: true };
        if (token.value.trim()) body.api_key = token.value.trim();
        if (!body.address) return setSave(t('Enter the address of Home Assistant.'), 'err');
        if (!hm.configured && !body.api_key) return setSave(t('Enter an access token.'), 'err');
        await saveHome(body);
      }, 'primary')));
  }

  // ---- Google Nest -------------------------------------------------------------

  const eventLabel = (kind) => ({ chime: t('Doorbell rang'), person: t('Person seen'), motion: t('Motion'), sound: t('Sound') }[kind] || kind);
  function eventTime(s) {
    const d = new Date(s);
    if (isNaN(d)) return '';
    const today = new Date().toDateString() === d.toDateString();
    return today ? d.toLocaleTimeString(locale(), { timeStyle: 'short' }) : d.toLocaleString(locale(), { dateStyle: 'short', timeStyle: 'short' });
  }
  const eventText = (e) => eventLabel(e.kind) + ' · ' + eventTime(e.time);
  const eventImage = (e) => '/api/v1/home/nest/event-image?device=' + encodeURIComponent(e.device) + '&event=' + encodeURIComponent(e.event_id);

  /**
   * Live view of a Nest camera or doorbell over WebRTC. Google wants an offer with audio, video and a data
   * channel, in that order; the stream lasts five minutes and is extended while the window is open.
   */
  async function nestLive(d) {
    const video = h('video', { autoplay: true, playsinline: true, muted: true, class: 'live-video' });
    const status = h('span', { class: 'result' }, t('Connecting'));
    const overlay = h('div', { class: 'overlay', role: 'dialog', 'aria-label': d.name });
    let pc = null, session = '', extend = 0, closed = false;
    async function close() {
      if (closed) return;
      closed = true;
      clearInterval(extend);
      overlay.remove();
      if (pc) pc.close();
      if (session) api('/api/v1/home/nest/stream', { method: 'POST', body: { id: d.id, action: 'stop', session } }).catch(() => {});
    }
    overlay.append(h('div', { class: 'card live-card' },
      h('div', { class: 'card-head' }, h('div', {}, h('h3', {}, d.name), h('div', { class: 'sub' }, t('Live view'))),
        btn(t('Close'), close, 'small')),
      video, status));
    overlay.addEventListener('click', (ev) => { if (ev.target === overlay) close(); });
    overlay.addEventListener('keydown', (ev) => { if (ev.key === 'Escape') close(); });
    document.body.append(overlay);
    try {
      pc = new RTCPeerConnection();
      pc.addTransceiver('audio', { direction: 'recvonly' });
      pc.addTransceiver('video', { direction: 'recvonly' });
      pc.createDataChannel('dataSendChannel');
      pc.ontrack = (ev) => { if (ev.track.kind === 'video') { video.srcObject = ev.streams[0] || new MediaStream([ev.track]); status.textContent = ''; } };
      await pc.setLocalDescription(await pc.createOffer());
      // Google takes the whole offer at once, so wait (briefly) for the network candidates.
      await new Promise((resolve) => {
        if (pc.iceGatheringState === 'complete') return resolve();
        const done = () => { if (pc.iceGatheringState === 'complete') resolve(); };
        pc.addEventListener('icegatheringstatechange', done);
        setTimeout(resolve, 2500);
      });
      const r = await api('/api/v1/home/nest/stream', { method: 'POST', body: { id: d.id, offer: pc.localDescription.sdp } });
      if (closed) { api('/api/v1/home/nest/stream', { method: 'POST', body: { id: d.id, action: 'stop', session: r.session } }).catch(() => {}); return; }
      session = r.session;
      await pc.setRemoteDescription({ type: 'answer', sdp: r.answer });
      extend = setInterval(() => api('/api/v1/home/nest/stream', { method: 'POST', body: { id: d.id, action: 'extend', session } }).catch(() => {}), 4 * 60_000);
    } catch (e) {
      if (e instanceof LoginNeeded) { close(); return showLogin(); }
      status.className = 'result err';
      status.textContent = e.message;
    }
  }

  /** Google Nest setup: Device Access project, OAuth client, Pub/Sub subscription, then link the Google account. */
  function nestCard(cls = '') {
    const n = (store.home && store.home.nest) || {};
    const redirect = location.origin + '/api/v1/home/nest/callback';
    const head = !n.configured ? pill(t('Not set up')) : !n.linked ? pill(t('Not linked'), 'warn')
      : n.connected ? pill(t('Connected'), 'ok') : pill(t('Error'), 'err');
    const project = input(n.project_id || '', null, { placeholder: 'abc123-…' });
    const client = input(n.client_id || '', null, { placeholder: '….apps.googleusercontent.com' });
    const secretEl = secretInput(n.configured);
    const sub = input(n.subscription || '', null, { placeholder: 'projects/my-home/subscriptions/nest-events' });
    const link = (href, text) => h('a', { href, target: '_blank', rel: 'noopener noreferrer' }, text);
    const steps = h('ol', { class: 'steps' },
      h('li', {}, t('Register for Device Access (one-time fee of $5) and create a project:'), ' ', link('https://console.nest.google.com/device-access', 'Device Access Console')),
      h('li', {}, t('In Google Cloud, turn on the Smart Device Management API and create an OAuth client of the type Web application with this redirect address:'),
        ' ', link('https://console.cloud.google.com/apis/credentials', 'Google Cloud Console'),
        h('code', { class: 'copy' }, redirect)),
      h('li', {}, t('For events (doorbell, person, motion): turn on events in the Device Access project and create a Pub/Sub subscription to the topic shown there.')),
      h('li', {}, t('Fill in the fields below, save, and link your Google account.')));
    const local = /^(localhost|127\.0\.0\.1)(:|$)/.test(location.host);
    return card({ title: 'Google Nest', sub: t('Doorbell, cameras and thermostat'), cls, head },
      n.linked ? null : steps,
      n.linked || local ? null : h('span', { class: 'result err' }, t('Google only allows linking from the server itself. Open AuraCore at http://localhost on the server to link.')),
      n.error ? h('span', { class: 'result err' }, n.error) : null,
      n.connected ? h('div', { class: 'rows' },
        row(t('Devices'), num(store.home.devices.filter((d) => d.id.startsWith('nest:')).length)),
        row(t('Events'), n.events ? t('On') : n.subscription ? t('Waiting') : t('Off'))) : null,
      h('div', { class: 'fields' },
        field(t('Device Access project ID'), project),
        field(t('OAuth client ID'), client),
        field(t('OAuth client secret'), secretEl),
        field(t('Pub/Sub subscription (for events)'), sub)),
      h('div', { class: 'actions' },
        btn(t('Save'), async () => {
          const body = { project_id: project.value.trim(), client_id: client.value.trim(), subscription: sub.value.trim() };
          if (secretEl.value.trim()) body.client_secret = secretEl.value.trim();
          setSave(t('Saving …'));
          try { store.home = await api('/api/v1/home/nest/config', { method: 'PUT', body }); setSave(t('Saved'), 'ok'); renderHero(); renderPage(); }
          catch (e) { handleError(e, t('Could not save')); }
        }),
        n.configured ? linkBtn(n.linked ? t('Link again') : t('Link Google account'), '/api/v1/home/nest/link', n.linked ? '' : 'primary') : null,
        n.linked ? btn(t('Unlink'), async () => {
          if (!confirm(t('Unlink Google Nest from AuraCore?'))) return;
          store.home = await api('/api/v1/home/nest', { method: 'DELETE' });
          renderHero(); renderPage();
        }, 'danger') : null));
  }

  function eventsCard() {
    const events = ((store.home && store.home.events) || []).slice().reverse().slice(0, 12);
    if (!events.length) return null;
    return card({ title: t('Recent events'), sub: 'Google Nest', cls: 'wide' },
      h('div', { class: 'rows' }, events.map((e) => h('div', { class: 'row' },
        h('div', {}, h('div', { class: 'row-title' }, eventLabel(e.kind)), h('div', { class: 'row-sub' }, e.device_name || '')),
        h('span', { class: 'val' }, eventTime(e.time))))));
  }

  /** Matter: AuraCore's own Matter controller. Devices shared from Google Home / Apple Home join with their pairing code. */
  function matterCard(cls = '') {
    const m = (store.home && store.home.matter) || { state: 'off' };
    const stateText = { off: t('Off'), starting: t('Starting'), running: t('Running'), error: t('Error'), 'not bundled': t('Not included') }[m.state] || m.state;
    const head = pill(m.enabled ? stateText : t('Not set up'), m.state === 'running' ? 'ok' : m.state === 'error' ? 'err' : m.state === 'starting' ? 'warn' : '');
    const toggle = sw(t('Use Matter'), !!m.enabled, async (on) => {
      try {
        store.home = await api('/api/v1/home/matter', { method: 'PUT', body: { enabled: on } });
        setSave(t('Saved'), 'ok');
        // The controller needs a few seconds to start; look again afterwards.
        if (on) setTimeout(async () => { await refreshHome(); renderHero(); if (['hjem', 'integrasjoner'].includes(store.tab)) renderPage(); }, 5000);
      } catch (e) { handleError(e, t('Could not save')); }
      renderHero(); renderPage();
    });
    const body = [toggle];
    if (m.error) body.push(h('span', { class: 'result err' }, m.error));
    if (m.enabled && m.state === 'running') {
      const code = input('', null, { placeholder: '1234-567-8901' });
      const out = h('span', { class: 'result' });
      body.push(
        empty(t('In Google Home: device settings → Linked Matter apps & services → Link apps & services. In Apple Home: device settings → Turn on pairing mode. Then enter the code here.')),
        h('div', { class: 'inline' }, field(t('Pairing code'), code), btn(t('Add device'), async () => {
          if (code.value.replace(/[^0-9]/g, '').length < 11 && !/^MT:/i.test(code.value.trim())) {
            out.className = 'result err'; out.textContent = t('Enter the 11-digit pairing code.'); return;
          }
          out.className = 'result'; out.textContent = t('Adding the device … this can take up to a minute.');
          try {
            store.home = await api('/api/v1/home/matter/commission', { method: 'POST', body: { code: code.value.trim() } });
            setSave(t('Device added.'), 'ok');
            renderHero(); renderPage();
          } catch (e) {
            if (e instanceof LoginNeeded) return showLogin();
            out.className = 'result err'; out.textContent = e.message;
          }
        }, 'primary')),
        out);
      const nodes = {};
      for (const d of store.home.devices.filter((x) => x.id.startsWith('matter:'))) {
        const node = d.id.split(':')[1];
        nodes[node] = nodes[node] || d.name;
      }
      const ids = Object.keys(nodes);
      if (ids.length) {
        body.push(h('div', { class: 'rows' }, ids.map((node) => h('div', { class: 'row' },
          h('span', { class: 'row-title' }, nodes[node]),
          btn(t('Remove'), async () => {
            if (!confirm(t('Remove {name} from AuraCore? It keeps working in Google Home and Apple Home.', { name: nodes[node] }))) return;
            store.home = await api('/api/v1/home/matter/' + encodeURIComponent(node), { method: 'DELETE' });
            renderHero(); renderPage();
          }, 'small danger')))));
      }
    }
    return card({ title: 'Matter', sub: t('Add devices that are already in Google Home or Apple Home'), cls, head }, ...body);
  }

  /** Gree heat pumps (EWPE Smart / Gree+): found and paired on the home network, no account needed. */
  function greeCard(cls = '') {
    const g = (store.home && store.home.gree && store.home.gree.devices) || [];
    const out = h('span', { class: 'result' });
    const head = g.length ? pill(tn(g.length, '{n} heat pump', '{n} heat pumps'), 'ok') : pill(t('Not set up'));
    const rows = g.map((d) => {
      const name = input(d.name, null, { placeholder: t('Heat pump') });
      const room = input(d.room || '', null, { placeholder: t('Room') });
      return h('div', { class: 'row', style: 'flex-wrap:wrap' },
        h('div', {}, h('div', { class: 'row-title' }, d.name), h('div', { class: 'row-sub' }, [d.ip, d.available ? t('Online') : t('Unavailable')].join(' · '))),
        h('div', { class: 'inline' }, name, room,
          btn(t('Save'), async () => {
            await api('/api/v1/home/gree/' + encodeURIComponent(d.mac), { method: 'PUT', body: { name: name.value.trim(), room: room.value.trim() } });
            setSave(t('Saved'), 'ok');
            await refreshHome(); renderPage();
          }, 'small'),
          btn(t('Remove'), async () => {
            if (!confirm(t('Remove {name} from AuraCore? It keeps working in EWPE Smart.', { name: d.name }))) return;
            await api('/api/v1/home/gree/' + encodeURIComponent(d.mac), { method: 'DELETE' });
            await refreshHome(); renderHero(); renderPage();
          }, 'small danger')));
    });
    return card({ title: t('Heat pumps'), sub: 'Gree · EWPE Smart', cls, head },
      empty(t('AuraCore finds Gree heat pumps on your home network and controls them directly, without an account or the cloud. They keep working in EWPE Smart.')),
      h('div', { class: 'inline' }, btn(t('Find heat pumps'), async () => {
        out.className = 'result'; out.textContent = t('Searching …');
        try {
          const d = await api('/api/v1/home/gree/scan', { method: 'POST' });
          const n = (d.devices || []).length;
          out.className = 'result ' + (n ? 'ok' : 'err');
          out.textContent = n ? tn(n, '{n} heat pump found', '{n} heat pumps found') : t('No heat pumps found. Check that they are on the same network as AuraCore.');
          await refreshHome(); renderHero(); renderPage();
        } catch (e) {
          if (e instanceof LoginNeeded) return showLogin();
          out.className = 'result err'; out.textContent = e.message;
        }
      }, 'primary'), out),
      rows.length ? h('div', { class: 'rows' }, rows) : null);
  }

  /** Tuya (Smart Life): a free Tuya cloud project with the Smart Life account linked; AuraCore uses its keys. */
  function tuyaCard(cls = '') {
    const tu = (store.home && store.home.tuya) || {};
    const head = tu.connected ? pill(tn(tu.devices, '{n} device', '{n} devices'), 'ok') : tu.configured ? pill(t('Error'), 'err') : pill(t('Not set up'));
    const regions = [['eu', t('Central Europe')], ['eu-west', t('Western Europe')], ['us', t('Western America')], ['us-east', t('Eastern America')], ['cn', t('China')], ['in', t('India')]];
    const region = select(regions, tu.region || 'eu');
    const id = input(tu.access_id || '', null, { placeholder: t('Access ID / Client ID') });
    const sec = secretInput(tu.configured);
    const out = h('span', { class: 'result' });
    const steps = [
      t('Create a free account on iot.tuya.com and a cloud project (Smart Home, the data centre your Smart Life account uses).'),
      t('Under the project\'s Service API, make sure IoT Core is added.'),
      t('Under Devices → Link App Account, add your app account by scanning the QR code in Smart Life.'),
      t('Copy the Access ID and Access Secret from the project overview into the fields here.'),
    ];
    return card({ title: 'Tuya', sub: 'Smart Life · Tuya Smart', cls, head },
      h('ol', { class: 'steps', style: 'margin:0;padding-left:18px;font-size:13px;color:var(--muted)' }, steps.map((x) => h('li', {}, x))),
      h('div', { class: 'fields' }, field(t('Data centre'), region), field(t('Access ID'), id), field(t('Access secret'), sec)),
      tu.error ? h('span', { class: 'result err' }, tu.error) : null,
      h('div', { class: 'actions' },
        btn(tu.configured ? t('Save and test') : t('Connect'), async () => {
          out.className = 'result'; out.textContent = t('Connecting …');
          try {
            const d = await api('/api/v1/home/tuya', { method: 'PUT', body: { region: region.value, access_id: id.value.trim(), access_secret: sec.value.trim() } });
            out.className = 'result ok'; out.textContent = tn(d.devices, '{n} device found', '{n} devices found');
            await refreshHome(); renderHero(); renderPage();
          } catch (e) {
            if (e instanceof LoginNeeded) return showLogin();
            out.className = 'result err'; out.textContent = e.message;
          }
        }, 'primary'),
        tu.configured ? btn(t('Disconnect'), async () => {
          if (!confirm(t('Disconnect Tuya from AuraCore? The devices keep working in Smart Life.'))) return;
          await api('/api/v1/home/tuya', { method: 'DELETE' });
          await refreshHome(); renderHero(); renderPage();
        }, 'danger') : null,
        out));
  }

  /** Philips Hue: find the bridge, press its button, connect. AuraCore then talks to the bridge directly. */
  function hueSetupCard(cls = '') {
    const hue = (store.home && store.home.hue) || {};
    if (hue.configured) {
      const n = store.home.devices.filter((d) => d.id.startsWith('hue:')).length;
      return card({ title: 'Philips Hue', sub: t('Lights, rooms and scenes straight from the bridge'), cls,
        head: hue.connected ? pill(t('Connected'), 'ok') : pill(t('Error'), 'err') },
        hue.error ? h('span', { class: 'result err' }, hue.error) : null,
        h('div', { class: 'rows' }, row(t('Bridge'), hue.name || 'Hue'), row(t('IP address'), hue.address), hue.connected ? row(t('Devices'), num(n)) : null),
        h('div', { class: 'actions' }, btn(t('Disconnect'), async () => {
          if (!confirm(t('Disconnect the Hue bridge from AuraCore?'))) return;
          store.home = await api('/api/v1/home/hue', { method: 'DELETE' });
          renderHero(); renderPage();
        }, 'danger')));
    }
    const addr = input('', null, { placeholder: '192.168.1.20' });
    const out = h('span', { class: 'result' });
    return card({ title: 'Philips Hue', sub: t('Lights, rooms and scenes straight from the bridge'), cls, head: pill(t('Not set up')) },
      empty(t('Press the round button on the Hue bridge, then connect within 30 seconds.')),
      h('div', { class: 'inline' }, field(t('IP address'), addr), btn(t('Find bridge'), async () => {
        out.className = 'result'; out.textContent = t('Searching …');
        try {
          const d = await api('/api/v1/home/hue/discover', { method: 'POST' });
          const list = d.bridges || [];
          if (list.length) { addr.value = list[0].address; out.className = 'result ok'; out.textContent = t('Hue bridge found.'); }
          else { out.className = 'result err'; out.textContent = t('No Hue bridge found on the network. Enter its IP address.'); }
        } catch (e) {
          if (e instanceof LoginNeeded) return showLogin();
          out.className = 'result err'; out.textContent = e.message;
        }
      })),
      out,
      h('div', { class: 'actions' }, btn(t('Connect'), async () => {
        if (!addr.value.trim()) { out.className = 'result err'; out.textContent = t('No Hue bridge found on the network. Enter its IP address.'); return; }
        out.className = 'result'; out.textContent = t('Connecting');
        try {
          store.home = await api('/api/v1/home/hue/pair', { method: 'POST', body: { address: addr.value.trim() } });
          setSave(t('Saved'), 'ok');
          renderHero(); renderPage();
        } catch (e) {
          if (e instanceof LoginNeeded) return showLogin();
          out.className = 'result err';
          out.textContent = /link button/i.test(e.message) ? t('The link button was not pressed. Press it and click Connect again.') : e.message;
        }
      }, 'primary')));
  }

  // ---- Sidebar, top bar & quick menu ---------------------------------------

  function renderHero() {
    const st = store.state || {}, cfg = store.settings || {}, hm = store.home;
    const name = cfg.server_name || st.server_name || 'AuraCore';
    const status = (label, value, ok, tab) => h('button', { type: 'button', class: 'status-item', onClick: () => go(tab) },
      h('span', { class: 'dot' + (ok ? ' ok' : '') }), h('span', { class: 'label' }, label), h('span', { class: 'val' }, value));
    $('#status-list').replaceChildren(
      status(t('Devices'), num(st.devices_count), st.devices_count > 0, 'enheter'),
      status(t('Smart home'), homeReady() ? t('On') : hm && (hm.configured || (hm.hue && hm.hue.configured)) ? t('Error') : t('Off'), homeReady(), 'hjem'),
      status('Tailscale', onOff(st.tailscale_active), st.tailscale_active, 'integrasjoner'),
      status(t('Music (AMC)'), onOff(st.amc_active), st.amc_active, 'media'),
      status('AuraSync', onOff(st.aurasync_active), st.aurasync_active, 'synk'));
    $('#side-foot').replaceChildren(h('strong', {}, name), h('span', {}, 'AuraCore ' + (st.version || '') + ' · ' + location.host));
    $('#server-chip').replaceChildren(h('span', { class: 'dot ok' }), h('span', {}, name));
    $('#server-chip').title = t('AuraCore {version} is running', { version: st.version || '' });
    renderQuick();
  }

  // The quick menu is a small assistant: shortcut pills plus a text field for status questions.
  // It answers from AuraCore's own data with simple keyword rules (English and Norwegian) — no external AI service.
  store.chat = [];
  const say = (from, text, extra) => { store.chat.push({ from, text, ...extra }); if (store.chat.length > 40) store.chat.shift(); };

  function statusSummary() {
    const st = store.state || {}, lib = store.lib, ts = store.ts || {}, hm = store.home;
    const down = [];
    if (!st.amc_active) down.push(t('music (AMC)'));
    if (!st.aurasync_active) down.push('AuraSync');
    if (hm && hm.configured && hm.enabled && !hm.connected) down.push('Home Assistant');
    const lines = [
      t('AuraCore {version} is running.', { version: st.version || '' }),
      t('Devices: {n} paired.', { n: num(st.devices_count) }),
      ts.running ? t('Remote access: Tailscale is on.') : t('Remote access: off, home network only.'),
      lib ? t('Music: {n} tracks.', { n: num(lib.tracks) }) : t('Music: off.'),
      hm && hm.connected ? t('Smart home: {n} devices, {on} lights on.', { n: num(hm.devices.length), on: num(homeLights().filter((d) => d.on).length) }) : null,
    ].filter(Boolean);
    return (down.length ? t('Not everything is up – check {list}.', { list: down.join(', ') }) : t('Everything looks up.')) + '\n' + lines.join('\n');
  }

  async function answer(q) {
    const s = q.toLowerCase();
    const has = (re) => re.test(s);
    if (has(/log ?out|logg ?ut/)) return logout();
    if (has(/code|pair|kode|pare|paring|koble til/)) {
      await newCode();
      return say('bot', t('Here is a new pairing code. Enter it in AuraAmp or AuraBox.'), { code: true });
    }
    if (has(/scan|skann/)) {
      await scanLibrary();
      return say('bot', t('The music library scan has started.'));
    }
    if (has(/restart|start.*på nytt|omstart/)) return serverAction('restart');
    if (has(/\blogs?\b|logg/)) { go('system'); return say('bot', t('Logs opened under System.')); }

    await load(); // fresh status before answering
    const st = store.state || {}, ts = store.ts || {}, lib = store.lib, hm = store.home;
    if (has(/light|lamp|lys|smart|home assistant|hjem|room|rom/)) {
      if (!homeReady()) return say('bot', hm && hm.error ? t('Home Assistant does not answer: {error}', { error: hm.error }) : t('Home Assistant is not connected. Set it up under Integrations.'));
      const on = homeLights().filter((d) => d.on);
      return say('bot', on.length ? t('{n} lights are on:', { n: on.length }) + '\n' + on.map((d) => '• ' + d.name + (d.room ? ' (' + d.room + ')' : '')).join('\n') : t('All lights are off.'));
    }
    if (has(/tailscale|remote|fjern|utenfra|away|borte/)) {
      return say('bot', ts.running ? t('Tailscale is on.') + (ts.magic_dns ? ' ' + ts.magic_dns : '') + (ts.ip ? ' (' + ts.ip + ')' : '')
        : t('Tailscale is off. AuraCore can only be reached on the home network.') + (ts.error ? ' ' + ts.error : ''));
    }
    if (has(/amc|music|musikk|library|bibliotek|track|spor|album/)) {
      return say('bot', lib ? t('The music library is up: {tracks} tracks, {albums} albums and {artists} artists. Last scanned {date}.', { tracks: num(lib.tracks), albums: num(lib.albums), artists: num(lib.artists), date: fmtDate(lib.scanned_at) })
        : t('Music (AMC) is off. You can turn it on under Media.'));
    }
    if (has(/sync|synk|profile|profil/)) {
      return say('bot', st.aurasync_active ? t('AuraSync is on with {n} profiles.', { n: num(store.profiles ? store.profiles.length : 0) }) : t('AuraSync is off.'));
    }
    if (has(/device|enhet|tv|phone|telefon|ipad|mac|paired|paret/)) {
      const list = devices();
      return say('bot', list.length ? tn(list.length, '{n} device is paired:', '{n} devices are paired:') + '\n' + list.map((d) => '• ' + (d.name || d.id) + ' (' + deviceType(d.type) + ')').join('\n') : t('No devices are paired yet.'));
    }
    if (has(/version|versjon/)) return say('bot', 'AuraCore ' + (st.version || '') + '.');
    if (has(/up|status|running|work|down|ok|oppe|kjører|virker|fungerer|nede|alt/)) return say('bot', statusSummary());
    return say('bot', t('I cannot answer that yet. Try "is everything up?", "is Tailscale running?", "which lights are on?" or "make a pairing code".'));
  }

  /** shown: what the chat shows (the translated pill); q: what is matched (pills send their English text). */
  async function ask(q, shown) {
    q = q.trim();
    if (!q) return;
    say('me', shown || q);
    renderQuick();
    try { await answer(q); } catch (e) {
      if (e instanceof LoginNeeded) return showLogin();
      say('bot', t('Something went wrong: {error}', { error: e.message }));
    }
    renderQuick();
    const inp = $('#quick input');
    if (inp && !$('#quick').hidden) inp.focus();
  }

  function renderQuick() {
    const N = (s) => s; // marks a string for translation without translating it yet
    const pills = [N('Is everything up?'), N('Which lights are on?'), N('Make a pairing code'), N('Scan music'), N('Show logs')];
    const link = (label, icon, href) => h('a', { class: 'quick-link', href }, svg(icon), label);
    const msgs = [{ from: 'bot', text: t('Hi! Ask me whether something is up, or pick a shortcut.') }, ...store.chat];
    const log = h('div', { class: 'chat-log', 'aria-live': 'polite' }, msgs.map((m) =>
      h('div', { class: 'msg ' + m.from }, h('div', { class: 'bubble' }, m.text), m.code ? codeView() : null)));
    const askField = h('input', { class: 'input', placeholder: t('Ask something …'), 'aria-label': t('Ask AuraCore'), autocomplete: 'off' });
    const form = h('form', { class: 'chat-form' }, askField,
      h('button', { type: 'submit', class: 'icon-btn send', 'aria-label': t('Send') }, svg('M5 12h14M13 6l6 6-6 6')));
    form.addEventListener('submit', (ev) => { ev.preventDefault(); const v = askField.value; askField.value = ''; ask(v); });
    $('#quick').replaceChildren(
      h('div', { class: 'quick-head' }, h('img', { class: 'logo small', src: '/ui/logo.svg', alt: '' }),
        h('div', {}, h('h2', {}, 'AuraCore'), h('span', { class: 'muted', style: 'font-size:12px' }, t('Ask about status or pick a shortcut')))),
      log,
      h('div', { class: 'chat-pills' }, pills.map((label) => h('button', { type: 'button', class: 'chat-pill', onClick: () => ask(label, t(label)) }, t(label)))),
      form,
      h('div', { class: 'quick-links' },
        link(t('Music library'), ICON.library, '/library'),
        h('button', { type: 'button', class: 'quick-link', onClick: logout }, svg(ICON.logout), t('Log out'))));
    requestAnimationFrame(() => { log.scrollTop = log.scrollHeight; });
  }

  function toggleQuick(open) {
    const fab = $('#fab'), quick = $('#quick');
    open = open ?? quick.hidden;
    quick.hidden = !open;
    fab.setAttribute('aria-expanded', String(open));
    if (open) { renderQuick(); setTimeout(() => { const i = $('#quick input'); if (i) i.focus(); }, 0); }
  }

  function renderTabs() {
    $('#tabs').replaceChildren(...TABS.map(([id, label, icon]) =>
      h('button', { type: 'button', class: 'nav-item', 'aria-current': id === store.tab ? 'page' : null, onClick: () => go(id) }, svg(icon), t(label))));
  }

  function go(tab) {
    if (!TABS.some(([id]) => id === tab)) tab = 'oversikt';
    store.tab = tab;
    if (location.hash.slice(1) !== tab) history.replaceState(null, '', '#' + tab);
    renderTabs();
    renderPage();
    window.scrollTo({ top: 0 });
    if (tab === 'hjem') refreshHome().then(() => { if (store.tab === 'hjem') renderPage(); });
  }

  function render() { renderHero(); renderTabs(); renderPage(); tick(); }

  function renderPage() {
    $('#page-title').textContent = t(TABS.find(([id]) => id === store.tab)[1]);
    $('#page').replaceChildren(...PAGES[store.tab]().filter(Boolean));
  }

  // ---- Pages -----------------------------------------------------------------

  const PAGES = {
    oversikt() {
      const st = store.state || {}, lib = store.lib, ts = store.ts || {}, hm = store.home;
      const lightsOn = homeLights().filter((d) => d.on).length;
      return [
        card({ title: 'AuraCore', sub: t('Hub for the whole home'), cls: 'tall', head: pill(t('Running'), 'ok') },
          big(num(st.devices_count), st.devices_count === 1 ? t('device paired') : t('devices paired'), true),
          h('div', { class: 'rows' },
            row(t('Name'), st.server_name || '–'), row(t('Address'), location.host),
            row(t('Version'), st.version || '–'), row(t('Remote access'), st.tailscale_active ? 'Tailscale' : t('Local network only'))),
          h('div', { class: 'actions', style: 'margin-top:auto' }, btn(t('Connect device'), newCode, 'primary'), btn(t('See devices'), () => go('enheter')))),

        card({ title: t('Smart home'), sub: homeReady() ? tn(hm.devices.length, '{n} device', '{n} devices') + ' · ' + tn(hm.rooms.length, '{n} room', '{n} rooms') : t('Rooms, lights and scenes'),
          head: homeReady() ? pill(t('Connected'), 'ok') : hm && (hm.configured || (hm.hue && hm.hue.configured)) ? pill(t('Error'), 'err') : pill(t('Not set up')) },
          homeReady() ? big(num(lightsOn), lightsOn === 1 ? t('light on') : t('lights on')) : empty(hm && (hm.error || (hm.hue && hm.hue.error)) || t('Connect Home Assistant to see rooms, lights and scenes here.')),
          h('div', { class: 'actions' }, btn(homeReady() ? t('Open Home') : t('Set up'), () => go('hjem'), homeReady() ? '' : 'primary'))),

        card({ title: t('Music (AMC)'), sub: lib ? t('{albums} albums · {artists} artists', { albums: num(lib.albums), artists: num(lib.artists) }) : t('The music library'),
          head: lib ? pill(lib.scanning ? t('Scanning') : t('Running'), lib.scanning ? 'warn' : 'ok') : pill(t('Off')) },
          lib ? big(num(lib.tracks), t('tracks')) : empty(t('AMC is turned off. Turn it on under Media.')),
          lib ? row(t('Last scanned'), fmtDate(lib.scanned_at)) : null,
          h('div', { class: 'actions' }, lib ? btn(t('Scan now'), scanLibrary) : btn(t('Go to Media'), () => go('media')), lib ? linkBtn(t('Open'), '/library') : null)),

        card({ title: t('Remote access'), sub: 'Tailscale', head: pill(onOff(ts.running), ts.running ? 'ok' : '') },
          big(onOff(ts.running)),
          ts.running ? h('div', { class: 'rows' }, row(t('Name'), ts.magic_dns || ts.hostname || '–'), ts.ip ? row('IP', ts.ip) : null)
            : empty(ts.error || t('Only reachable on the home network.')),
          h('div', { class: 'actions' }, btn(t('Settings'), () => go('integrasjoner')))),

        card({ title: 'AuraSync', sub: t('Profiles, continue watching and likes'), head: pill(onOff(st.aurasync_active), st.aurasync_active ? 'ok' : '') },
          big(store.profiles ? num(store.profiles.length) : '–', t('profiles')),
          h('div', { class: 'actions' }, btn(t('See profiles'), () => go('synk')))),
      ];
    },

    hjem() {
      const hm = store.home;
      if (!homeReady()) {
        // Nothing connected yet: the two ways in (Home Assistant or a Hue bridge) side by side.
        const failing = hm && ((hm.configured && hm.enabled) || (hm.hue && hm.hue.configured));
        return [
          failing ? card({ title: t('Smart home'), cls: 'wide', head: pill(t('Error'), 'err') },
            h('span', { class: 'result err' }, hm.error || (hm.hue && hm.hue.error) || t('No answer')),
            h('div', { class: 'actions' }, btn(t('Try again'), async () => { await refreshHome(); renderPage(); }, 'primary'))) : null,
          homeSetupCard(),
          hueSetupCard(),
          matterCard(),
          nestCard(),
          greeCard(),
          tuyaCard(),
          card({ title: t('What you get'), sub: t('AuraCore as the hub for the whole home') },
            h('div', { class: 'rows' },
              row(t('Rooms and devices'), 'Home Assistant · Philips Hue · Matter · Google Nest'),
              row(t('Lights and scenes'), t('On, off and dimming from AuraCore, AuraBox and AuraAmp')),
              row(t('Cinema mode'), t('Lights dim when a movie starts on AuraBox')))),
        ];
      }
      if (store.room && !hm.rooms.includes(store.room)) store.room = '';
      const roomPill = (label, value) => h('button', { type: 'button', class: 'room-pill', 'aria-pressed': String(store.room === value), onClick: () => { store.room = value; renderPage(); } }, label);
      const list = hm.devices.filter((d) => !store.room || d.room === store.room);
      const scenes = hm.scenes.filter((d) => !store.room || !d.room || d.room === store.room);
      const cin = hm.cinema || {};
      const sceneOpts = [['', t('Do nothing')], ...hm.scenes.map((d) => [d.id, d.name])];
      const playback = devices().filter((d) => ['TV', 'DESKTOP', 'TABLET'].includes(d.type));
      const setCinema = (patch) => saveHome({ cinema: { ...cin, ...patch } });

      return [
        h('div', { class: 'wide-row' },
          h('div', { class: 'room-pills', role: 'group', 'aria-label': t('Rooms') }, roomPill(t('All'), ''), hm.rooms.map((r) => roomPill(r, r))),
          scenes.length ? h('div', { class: 'room-pills' }, scenes.map((d) =>
            h('button', { type: 'button', class: 'scene-pill', onClick: () => homeDo(d, 'activate') }, svg(ICON.scene), d.name))) : null),
        eventsCard(),
        ...(list.length ? list.map(deviceTile) : [card({ title: t('No devices'), cls: 'wide' }, empty(t('Home Assistant has no lights, switches or sensors in this room.')))]),
        card({ title: t('Cinema mode'), sub: t('Runs a scene when a movie starts, pauses or stops'), cls: 'wide',
          head: pill(cin.enabled ? t('On') : t('Off'), cin.enabled ? 'ok' : '') },
          sw(t('Cinema mode'), cin.enabled, (on) => setCinema({ enabled: on })),
          h('div', { class: 'fields' },
            field(t('Playback device'), select([['', t('Any Aura device')], ...playback.map((d) => [d.id, d.name])], cin.device_id || '', (v) => setCinema({ device_id: v }))),
            field(t('When a movie starts'), select(sceneOpts, cin.on_play || '', (v) => setCinema({ on_play: v }))),
            field(t('When paused'), select(sceneOpts, cin.on_pause || '', (v) => setCinema({ on_pause: v }))),
            field(t('When stopped'), select(sceneOpts, cin.on_stop || '', (v) => setCinema({ on_stop: v })))),
          hm.scenes.length ? null : empty(t('Create scenes in Home Assistant or the Hue app first, for example "Movie" and "Normal".'))),
      ];
    },

    media() {
      const cfg = store.settings;
      if (!cfg) return [card({ title: t('Media') }, empty(t('Could not read the settings.')))];
      const amc = cfg.amc || {}, meta = amc.metadata || {}, lib = store.lib;
      const setAMC = (fn) => saveSettings((c) => { c.amc = c.amc || {}; fn(c.amc); });
      const setMeta = (fn) => setAMC((a) => { a.metadata = a.metadata || {}; fn(a.metadata); });

      const metaOut = h('div', { class: 'cover-list' }), metaStatus = h('span', { class: 'result' });
      const metaQ = input('', null, { placeholder: t('Artist or album') });

      async function searchMeta() {
        const q = metaQ.value.trim();
        if (!q) return;
        metaStatus.className = 'result'; metaStatus.textContent = t('Searching MusicBrainz …'); metaOut.replaceChildren();
        try {
          const d = await api('/api/v1/metadata/search?q=' + encodeURIComponent(q));
          const albums = d.albums || [];
          metaStatus.textContent = albums.length ? tn(albums.length, '{n} result', '{n} results') : t('No results.');
          metaOut.replaceChildren(...albums.map((a) => h('figure', {},
            a.cover_url ? h('img', { src: a.cover_url, alt: '', loading: 'lazy', referrerpolicy: 'no-referrer' }) : h('div', { class: 'noimg' }),
            h('figcaption', {}, h('div', { class: 'row-title' }, a.title || '–'), h('div', { class: 'row-sub' }, [a.artist, a.year, a.type].filter(Boolean).join(' · '))))));
        } catch (e) {
          if (e instanceof LoginNeeded) return showLogin();
          metaStatus.className = 'result err'; metaStatus.textContent = e.message;
        }
      }

      return [
        card({ title: t('Music (AMC)'), sub: t('Local library for AuraAmp and AuraBox'), head: pill(onOff(amc.enabled !== false), amc.enabled !== false ? 'ok' : '') },
          lib ? big(num(lib.tracks), t('tracks')) : null,
          lib ? h('div', { class: 'rows' }, row(t('Albums · artists'), num(lib.albums) + ' · ' + num(lib.artists)), row(t('Last scanned'), fmtDate(lib.scanned_at)), lib.error ? row(t('Error'), lib.error) : null) : null,
          sw(t('AMC on'), amc.enabled !== false, (on) => setAMC((a) => { a.enabled = on; }), t('May need a restart of AuraCore')),
          field(t('Music folder'), input(cfg.music_dir, (v) => saveSettings((c) => { c.music_dir = v; }), { placeholder: '/path/to/music' })),
          field(t('Audio quality'), select([['High Quality', t('High quality')], ['Original', t('Original (FLAC)')], ['Standard', t('Standard (320 kbps MP3)')]],
            cfg.music_quality, (v) => saveSettings((c) => { c.music_quality = v; }))),
          h('div', { class: 'actions' }, lib ? btn(t('Scan now'), scanLibrary) : null, linkBtn(t('Open library'), '/library'))),

        card({ title: t('Movies and series'), sub: t('Folders AuraCore uses') },
          field(t('Movies and series'), input(cfg.media_dir, (v) => saveSettings((c) => { c.media_dir = v; }), { placeholder: '/path/to/movies' })),
          sw(t('Subtitles'), cfg.subtitles_enabled !== false, (on) => saveSettings((c) => { c.subtitles_enabled = on; }))),

        card({ title: 'Metadata', sub: 'MusicBrainz · Cover Art Archive' },
          sw('MusicBrainz', meta.musicbrainz !== false, (on) => setMeta((m) => { m.musicbrainz = on; })),
          sw(t('Cover art'), meta.cover_art !== false, (on) => setMeta((m) => { m.cover_art = on; })),
          field(t('Contact e-mail for MusicBrainz'), input(meta.contact, (v) => setMeta((m) => { m.contact = v; }), { type: 'email', placeholder: t('Optional') }),
            t('MusicBrainz asks apps that fetch data for a contact address.'))),

        card({ title: t('Search MusicBrainz'), cls: 'wide' },
          h('div', { class: 'inline' }, field(t('Search'), metaQ), btn(t('Search'), searchMeta, 'primary')),
          metaStatus, metaOut),
      ];
    },

    enheter() {
      const list = devices();
      const box = (store.settings && store.settings.aurabox) || {};
      const byId = Object.fromEntries(list.map((d) => [d.id, d.name]));
      const perms = (d) => [d.can_stream && t('Stream'), d.can_remote && t('Remote control'), d.can_download && t('Download'), d.can_invite && t('Invite')].filter(Boolean);
      const setBox = (fn) => saveSettings((c) => { c.aurabox = c.aurabox || {}; fn(c.aurabox); });

      // Tailscale control: which Aura devices are on the tailnet, and removing or blocking them.
      const tsBox = h('div', { class: 'rows' }, empty(t('Loading …')));
      async function refreshDevices() { await load(); }
      async function deviceAction(path, method, body, done) {
        const r = await api(path, { method, body });
        setSave(r.warning ? t('Done, but Tailscale answered: {error}', { error: r.warning }) : done, r.warning ? 'warn' : 'ok');
        await refreshDevices();
      }
      async function loadTailnet() {
        let d;
        try { d = await api('/api/v1/admin/tailnet/devices'); } catch (e) {
          if (e instanceof LoginNeeded) return showLogin();
          tsBox.replaceChildren(h('span', { class: 'result err' }, e.message)); return;
        }
        if (!d.configured) { tsBox.replaceChildren(empty(t('Add a Tailscale OAuth client under Integrations to see and remove devices here.'))); return; }
        if (d.error) { tsBox.replaceChildren(h('span', { class: 'result err' }, d.error)); return; }
        const nodes = d.nodes || [];
        tsBox.replaceChildren(...(nodes.length ? nodes.map((n) => h('div', { class: 'row' },
          h('div', {},
            h('div', { class: 'row-title' }, n.device_name || n.hostname || n.name),
            h('div', { class: 'row-sub' }, [n.hostname, (n.addresses || [])[0], n.os,
              n.online ? t('Online') : n.last_seen ? t('Last seen {date}', { date: fmtDate(n.last_seen) }) : null,
              n.device_name ? null : t('Not linked to a paired device')].filter(Boolean).join(' · '))),
          h('div', { class: 'actions' },
            n.blocked ? h('span', { class: 'tag' }, t('Blocked')) : null,
            btn(t('Remove from tailnet'), async () => {
              if (!confirm(t('Remove {name} from the tailnet? It loses access at once.', { name: n.device_name || n.hostname }))) return;
              await api('/api/v1/admin/tailnet/devices/' + encodeURIComponent(n.id), { method: 'DELETE' });
              setSave(t('Removed from the tailnet'), 'ok');
              await loadTailnet();
            }, 'small danger'))))
          : [empty(t('No Aura devices are on the tailnet.'))]));
      }
      queueMicrotask(loadTailnet);

      return [
        card({ title: t('Connect a new device'), sub: 'AuraAmp, AuraBox, AuraRemote' },
          empty(t('Make a code and enter it on the device. The code works once and expires after a short while.')),
          codeView(),
          h('div', { class: 'actions' }, btn(store.code ? t('New code') : t('Make pairing code'), newCode, 'primary'))),

        card({ title: t('Paired devices'), sub: tn(list.length, '{n} device', '{n} devices'), cls: 'wide' },
          list.length ? h('div', { class: 'rows' }, list.map((d) => h('div', { class: 'row' },
            h('div', {},
              h('div', { class: 'row-title' }, d.name || d.id),
              h('div', { class: 'row-sub' }, [deviceType(d.type), t('paired {date}', { date: fmtDate(d.paired_at) }),
                d.paired_via && d.paired_via !== 'admin' ? t('invited by {name}', { name: byId[d.paired_via] || d.paired_via }) : null].filter(Boolean).join(' · '))),
            h('div', { class: 'tags' }, perms(d).map((p) => h('span', { class: 'tag' }, p)),
              d.tailnet_blocked ? h('span', { class: 'tag' }, t('Tailscale blocked')) : null),
            h('div', { class: 'actions' },
              btn(d.tailnet_blocked ? t('Allow Tailscale') : t('Block Tailscale'), async () => {
                if (!d.tailnet_blocked && !confirm(t('Block Tailscale for {name}? It is taken off the tailnet now and cannot get a new key until you allow it again.', { name: d.name || d.id }))) return;
                await deviceAction('/api/v1/admin/devices/' + encodeURIComponent(d.id) + '/tailnet', 'POST', { blocked: !d.tailnet_blocked },
                  d.tailnet_blocked ? t('Tailscale allowed') : t('Tailscale blocked'));
              }, 'small'),
              btn(t('Remove'), async () => {
                if (!confirm(t('Remove {name} from AuraCore? It must be paired again to connect, and it is taken off the tailnet.', { name: d.name || d.id }))) return;
                await deviceAction('/api/v1/admin/devices/' + encodeURIComponent(d.id), 'DELETE', null, t('Device removed'));
              }, 'small danger'))))) : empty(t('No devices are connected yet.'))),

        card({ title: t('Tailscale devices'), sub: t('Aura devices on your tailnet'), cls: 'wide', head: btn(t('Refresh'), loadTailnet, 'small') }, tsBox),

        card({ title: 'AuraBox', sub: t('Settings sent to the TV') },
          field(t('Screen resolution'), select([['720p', '720p HD'], ['1080p', '1080p Full HD'], ['4K', '4K UHD']], box.display_output || '1080p', (v) => setBox((b) => { b.display_output = v; }))),
          field(t('Scale (%)'), input(box.ui_scale ? Math.round(box.ui_scale * 100) : 100, (v) => setBox((b) => { b.ui_scale = (parseFloat(v) || 100) / 100; }), { type: 'number', min: 50, max: 200, step: 5 })),
          sw(t('AuraBox interface'), box.enable_ui !== false, (on) => setBox((b) => { b.enable_ui = on; })),
          box.device_id ? row(t('Device ID'), box.device_id) : null,
          box.version ? row(t('Version'), box.version) : null),
      ];
    },

    synk() {
      const cfg = store.settings || {};
      const profiles = store.profiles;
      const statsBox = h('div', { class: 'fields' });
      const pick = profiles && profiles.length ? (store.syncProfile || profiles[0].profile_id) : 'p_admin';

      async function loadProfileState(id) {
        store.syncProfile = id;
        statsBox.replaceChildren(empty(t('Loading …')));
        try {
          const st = await api('/api/v1/sync/profile/' + encodeURIComponent(id) + '/state');
          const likes = st.likes || {};
          const nLikes = ['tracks', 'albums', 'artists', 'media'].reduce((n, k) => n + ((likes[k] || []).length), 0);
          const stat = (label, n) => h('div', { class: 'row', style: 'flex-direction:column;align-items:flex-start' }, h('span', { class: 'muted', style: 'font-size:13px' }, label), big(num(n)));
          statsBox.replaceChildren(stat(t('Continue watching'), (st.continue_watching || []).length), stat(t('Watchlist'), (st.watchlist || []).length),
            stat(t('Likes'), nLikes), stat(t('Playlists'), (st.playlists || []).length));
        } catch (e) {
          if (e instanceof LoginNeeded) return showLogin();
          statsBox.replaceChildren(h('span', { class: 'result err' }, e.message));
        }
      }
      queueMicrotask(() => loadProfileState(pick));

      async function manage(path, method, body) {
        await api('/api/v1/sync/manage/' + path, { method, body, headers: { 'X-Aura-Profile-Management': '1' } });
        const d = await tryApi('/api/v1/sync/manage/profiles');
        store.profiles = d ? d.profiles || [] : store.profiles;
        setSave(t('Saved'), 'ok');
        renderPage();
      }
      const label = (p) => [p.backup_device || t('Unknown device'), p.profile_id].join(' · ');

      return [
        card({ title: t('Synchronisation'), sub: t('How the apps are kept in step') },
          field(t('Sync interval (minutes)'), input(cfg.sync_frequency || 30, (v) => saveSettings((c) => { c.sync_frequency = parseInt(v, 10) || 30; }), { type: 'number', min: 1, max: 1440 })),
          sw(t('Local sync'), cfg.enable_local_sync !== false, (on) => saveSettings((c) => { c.enable_local_sync = on; }), t('Sync directly between devices on the home network'))),


        card({ title: t('Profile content'), sub: t('What is stored for one profile'),
          head: profiles && profiles.length ? select(profiles.map((p) => [p.profile_id, p.name]), pick, loadProfileState) : null },
          statsBox),

        card({ title: t('Profiles'), sub: profiles ? tn(profiles.length, '{n} saved', '{n} saved') : 'AuraSync', cls: 'wide' },
          !profiles ? empty(t('AuraSync is off, or the profiles could not be read.'))
            : !profiles.length ? empty(t('No saved profiles yet.'))
              : h('div', { class: 'rows' }, profiles.map((p) => {
                const path = 'profiles/' + encodeURIComponent(p.profile_id);
                const dupes = profiles.filter((o) => o.profile_id !== p.profile_id && o.age_group === p.age_group
                  && o.name.trim().toLowerCase() === p.name.trim().toLowerCase());
                const mergeSel = dupes.length ? select(dupes.map((o) => [o.profile_id, label(o)]), dupes[0].profile_id) : null;
                if (mergeSel) mergeSel.className = 'input';
                return h('div', { class: 'row', style: 'flex-wrap:wrap' },
                  h('div', {},
                    h('div', { class: 'row-title' }, p.name + (p.age_group === 'teen' ? ' · ' + t('Teen') : p.is_kids ? ' · ' + t('Kids') : '')),
                    h('div', { class: 'row-sub' }, label(p))),
                  h('div', { class: 'actions' },
                    p.has_backup ? btn(t('Delete backup'), async () => { if (confirm(t('Delete the backup of {name}?', { name: p.name }))) await manage(path + '/backup', 'DELETE'); }, 'small') : null,
                    !['p_admin', 'main', 'default'].includes(p.profile_id)
                      ? btn(t('Delete profile'), async () => { if (confirm(t('Delete {name} and all its sync data from AuraCore?', { name: p.name }))) await manage(path, 'DELETE'); }, 'small danger') : null,
                    mergeSel ? h('span', { style: 'display:inline-flex;gap:8px;align-items:center' }, mergeSel,
                      btn(t('Merge into this one'), async () => { if (confirm(t('Merge the profiles and keep the data from {name}?', { name: label(p) }))) await manage('merge', 'POST', { keep: p.profile_id, remove: mergeSel.value }); }, 'small')) : null));
              }))),
      ];
    },

    integrasjoner() {
      const cfg = store.settings || {}, tsCfg = cfg.tailscale || {}, ts = store.ts || {};
      const setTs = (fn) => saveSettings((c) => { c.tailscale = c.tailscale || {}; fn(c.tailscale); }).then(async () => { store.ts = await tryApi('/api/v1/tailscale/status'); });
      const oauthOut = h('span', { class: 'result' });
      async function testOAuth() {
        oauthOut.className = 'result'; oauthOut.textContent = t('Testing …');
        try {
          const d = await api('/api/v1/admin/tailscale/oauth/test', { method: 'POST' });
          oauthOut.className = 'result ' + (d.ok ? 'ok' : 'err');
          oauthOut.textContent = d.ok ? t('OAuth client accepted.') : d.detail;
        } catch (e) {
          if (e instanceof LoginNeeded) return showLogin();
          oauthOut.className = 'result err'; oauthOut.textContent = e.message;
        }
      }
      const soon = (name, text) => h('div', { class: 'row' }, h('div', {}, h('div', { class: 'row-title' }, name), h('div', { class: 'row-sub' }, text)), pill(t('Coming')));

      return [
        homeSetupCard(),
        hueSetupCard(),
        matterCard(),
        nestCard(),
        greeCard(),
        tuyaCard(),

        card({ title: 'Tailscale', sub: t('Remote access without opening ports'), head: pill(ts.running ? t('Connected') : tsCfg.enabled ? t('Connecting') : t('Off'), ts.running ? 'ok' : tsCfg.enabled ? 'warn' : '') },
          sw(t('{name} on', { name: 'Tailscale' }), !!tsCfg.enabled, (on) => setTs((x) => { x.enabled = on; })),
          field(t('Machine name'), input(tsCfg.hostname, (v) => setTs((x) => { x.hostname = v; }), { placeholder: 'auracore' })),
          secret(t('Auth key'), !!tsCfg.auth_key, (v) => setTs((x) => { x.auth_key = v; })),
          sw('HTTPS', !!tsCfg.https, (on) => setTs((x) => { x.https = on; })),
          subhead(t('Built-in Tailscale for Aura devices')),
          h('div', { class: 'muted', style: 'font-size:13px' }, t('Paired AuraBox devices then reach AuraCore from anywhere without the Tailscale app. In the Tailscale admin console, create an OAuth client under Settings → OAuth clients with write access to Auth Keys and Devices Core, and the device tag.')),
          field(t('OAuth client ID'), input(tsCfg.oauth_client_id, (v) => setTs((x) => { x.oauth_client_id = v.trim(); }))),
          secret(t('OAuth client secret'), !!tsCfg.oauth_client_secret, (v) => setTs((x) => { x.oauth_client_secret = v.trim(); })),
          field(t('Device tag'), input(tsCfg.device_tag, (v) => setTs((x) => { x.device_tag = v.trim(); }), { placeholder: 'tag:aurabox' })),
          h('div', { class: 'inline' }, btn(t('Test'), testOAuth), oauthOut),
          ts.running ? h('div', { class: 'rows' }, ts.magic_dns ? row(t('Address'), ts.magic_dns) : null, ts.ip ? row('IP', ts.ip) : null) : null,
          ts.error ? h('span', { class: 'result err' }, ts.error) : null),

        card({ title: t('More smart home'), sub: t('Coming later') },
          h('div', { class: 'rows' },
            soon('Zigbee (MQTT)', t('Through zigbee2mqtt')))),
      ];
    },

    system() {
      const st = store.state || {}, cfg = store.settings || {};
      const logBox = h('pre', { class: 'logbox' }, store.logs ?? t('Loading logs …'));
      async function loadLogs() {
        try {
          const d = await api('/api/v1/logs');
          store.logs = d.logs || t('No logs.');
        } catch (e) {
          if (e instanceof LoginNeeded) return showLogin();
          store.logs = t('Could not load logs: {error}', { error: e.message });
        }
        logBox.textContent = store.logs;
        logBox.scrollTop = logBox.scrollHeight;
      }
      queueMicrotask(loadLogs);
      return [
        card({ title: t('Server'), sub: 'AuraCore ' + (st.version || '') },
          field(t('Name'), input(cfg.server_name, (v) => saveSettings((c) => { c.server_name = v || 'AuraCore'; }))),
          h('div', { class: 'rows' }, row(t('Address'), location.host), row(t('Server ID'), st.server_id || '–')),
          h('div', { class: 'actions' }, btn(t('Restart'), () => serverAction('restart')), btn(t('Quit'), () => serverAction('quit'), 'danger'), btn(t('Log out'), logout))),

        card({ title: t('Language'), sub: t('Used on this page in this browser') },
          field(t('Language'), select(LANGS.map(([c, n]) => [c, n]), lang, setLang))),

        card({ title: t('Logs'), sub: t('The last 200 lines'), cls: 'wide', head: btn(t('Refresh'), loadLogs, 'small') }, logBox),
      ];
    },
  };

  // ---- Login -----------------------------------------------------------------

  function showLogin() {
    $('#login').hidden = false;
    const f = $('#login-form');
    setTimeout(() => f.username.focus(), 0);
  }
  $('#login-form').addEventListener('submit', async (ev) => {
    ev.preventDefault();
    const f = ev.target;
    $('#login-error').textContent = '';
    try {
      await api('/api/v1/login', { method: 'POST', body: { username: f.username.value, password: f.password.value } });
      f.password.value = '';
      await load();
    } catch (e) {
      $('#login-error').textContent = e instanceof LoginNeeded ? t('Wrong user name or password.') : e.message;
    }
  });

  // ---- Start -----------------------------------------------------------------

  function tick() {
    $('#clock').textContent = new Date().toLocaleString(locale(), { weekday: 'short', day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit' });
  }
  $('#refresh').addEventListener('click', () => { load(); });
  $('#fab').addEventListener('click', () => toggleQuick());
  document.addEventListener('click', (ev) => {
    if (!$('#quick').hidden && !ev.target.closest('#quick, #fab')) toggleQuick(false);
  });
  $('#quick').addEventListener('keydown', (ev) => { if (ev.key === 'Escape') { toggleQuick(false); $('#fab').focus(); } });
  window.addEventListener('hashchange', () => go(location.hash.slice(1)));
  store.tab = TABS.some(([id]) => id === location.hash.slice(1)) ? location.hash.slice(1) : 'oversikt';
  applyStatic();
  {
    const nest = new URLSearchParams(location.search).get('nest');
    if (nest) {
      history.replaceState(null, '', location.pathname + location.hash);
      setTimeout(() => setSave(nest === 'linked' ? t('Google Nest is linked.') : t('Google Nest could not be linked. Try again.'), nest === 'linked' ? 'ok' : 'err'), 300);
    }
  }
  tick();
  setInterval(tick, 30_000);
  let ticks = 0;
  setInterval(async () => {
    ticks++;
    if (document.hidden || !$('#quick').hidden) return;
    if (store.tab === 'oversikt') { if (ticks % 6 === 0) load(); }
    // Live-ish smart home: refresh every 10 s while the Home page is open, unless a slider is being dragged.
    else if (store.tab === 'hjem' && homeReady() && !document.activeElement.matches('input, select')) {
      const before = JSON.stringify({ ...store.home, updated_at: 0 });
      await refreshHome();
      // Redraw only when something changed, so a click is never lost to a redraw.
      if (store.tab === 'hjem' && JSON.stringify({ ...store.home, updated_at: 0 }) !== before) renderPage();
    }
  }, 10_000);
  load();
})();

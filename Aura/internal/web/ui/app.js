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

  const OLD_TABS = { oversikt: 'overview', hjem: 'home', strom: 'power', bibliotek: 'library', enheter: 'devices', synk: 'sync', integrasjoner: 'integrations' };
  const TABS = [
    ['overview', 'Overview', 'M3 3h7v9H3zM14 3h7v5h-7zM14 12h7v9h-7zM3 16h7v5H3z'],
    ['home', 'Home', 'M3 11l9-8 9 8M5 10v10h14V10M10 20v-6h4v6'],
    ['power', 'Power', 'M13 2L4 14h7l-1 8 9-12h-7z'],
    ['media', 'Media', 'M9 18V5l12-2v13M9 18a3 3 0 1 1-6 0 3 3 0 0 1 6 0zM21 16a3 3 0 1 1-6 0 3 3 0 0 1 6 0z'],
    ['library', 'Media library', 'M4 4h16v16H4zM4 8h16M4 16h16M8 4v4M8 16v4M16 4v4M16 16v4'],
    ['devices', 'Devices', 'M4 5h16v10H4zM8 19h8M12 15v4'],
    ['sync', 'Sync', 'M21 12a9 9 0 0 1-15.5 6.2M3 12a9 9 0 0 1 15.5-6.2M18 2v4h-4M6 22v-4h4'],
    ['integrations', 'Integrations', 'M10 13a5 5 0 0 0 7 0l3-3a5 5 0 0 0-7-7l-1 1M14 11a5 5 0 0 0-7 0l-3 3a5 5 0 0 0 7 7l1-1'],
    ['security', 'AuraGuard', 'M12 3l8 3v6c0 5-3.5 8.5-8 9.5-4.5-1-8-4.5-8-9.5V6zM9 12l2 2 4-4'],
    ['jarvis', 'Jarvis', 'M12 3l8 3v6c0 5-3.5 8.5-8 9.5-4.5-1-8-4.5-8-9.5V6zM9 12l2 2 4-4'],
    ['dnsfilter', 'DNS filter', 'M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18zM3 12h18M12 3c2.5 2.5 3.8 5.5 3.8 9s-1.3 6.5-3.8 9c-2.5-2.5-3.8-5.5-3.8-9S9.5 5.5 12 3z'],
    ['system', 'System', 'M4 21v-7M4 10V3M12 21v-9M12 8V3M20 21v-5M20 12V3M1 14h6M9 8h6M17 16h6'],
  ];
  // The menu: six sections (as in AuraBox and AuraAmp), each holding one or more pages shown as tabs under the
  // title. Filled icons, like the mockups.
  const GROUPS = [
    ['overview', 'Overview', 'M5.5 3.5h3a2 2 0 0 1 2 2v3a2 2 0 0 1-2 2h-3a2 2 0 0 1-2-2v-3a2 2 0 0 1 2-2zM15.5 3.5h3a2 2 0 0 1 2 2v3a2 2 0 0 1-2 2h-3a2 2 0 0 1-2-2v-3a2 2 0 0 1 2-2zM5.5 13.5h3a2 2 0 0 1 2 2v3a2 2 0 0 1-2 2h-3a2 2 0 0 1-2-2v-3a2 2 0 0 1 2-2zM15.5 13.5h3a2 2 0 0 1 2 2v3a2 2 0 0 1-2 2h-3a2 2 0 0 1-2-2v-3a2 2 0 0 1 2-2z', ['overview']],
    ['home', 'Home', 'M12 3.2 2.8 11a1 1 0 0 0 .65 1.76H5V20a1 1 0 0 0 1 1h4v-6h4v6h4a1 1 0 0 0 1-1v-7.24h1.55A1 1 0 0 0 21.2 11z', ['home', 'power']],
    ['media', 'Media', 'M12 2a10 10 0 1 0 0 20 10 10 0 0 0 0-20zM10 8.2v7.6l6-3.8z', ['media', 'library']],
    ['security', 'AuraGuard', 'M12 2 4 5v6c0 5.2 3.4 9.6 8 11 4.6-1.4 8-5.8 8-11V5zM10.6 15.6l-3.3-3.3 1.4-1.4 1.9 1.9 4.7-4.7 1.4 1.4z', ['security', 'jarvis', 'dnsfilter']],
    ['devices', 'Devices', 'M3 4h18a1 1 0 0 1 1 1v11a1 1 0 0 1-1 1H3a1 1 0 0 1-1-1V5a1 1 0 0 1 1-1zM4 6v9h16V6zM8 19h8v2H8z', ['devices', 'sync']],
    ['system', 'System', 'M19.14 12.94c.04-.3.06-.61.06-.94 0-.32-.02-.64-.07-.94l2.03-1.58a.49.49 0 0 0 .12-.61l-1.92-3.32a.49.49 0 0 0-.59-.22l-2.39.96c-.5-.38-1.03-.7-1.62-.94l-.36-2.54a.48.48 0 0 0-.48-.41h-3.84c-.24 0-.43.17-.47.41l-.36 2.54c-.59.24-1.13.57-1.62.94l-2.39-.96a.49.49 0 0 0-.59.22L2.74 8.87c-.12.21-.08.47.12.61l2.03 1.58c-.05.3-.09.63-.09.94s.02.64.07.94l-2.03 1.58a.49.49 0 0 0-.12.61l1.92 3.32c.12.22.37.29.59.22l2.39-.96c.5.38 1.03.7 1.62.94l.36 2.54c.05.24.24.41.48.41h3.84c.24 0 .44-.17.47-.41l.36-2.54c.59-.24 1.13-.56 1.62-.94l2.39.96c.22.08.47 0 .59-.22l1.92-3.32c.12-.22.07-.47-.12-.61zM12 15.6a3.6 3.6 0 1 1 0-7.2 3.6 3.6 0 0 1 0 7.2z', ['system', 'integrations']],
  ];
  const groupOf = (tab) => GROUPS.find((g) => g[3].includes(tab)) || GROUPS[0];
  const groupTabs = (g) => tabs().filter(([id]) => g[3].includes(id));
  const FI = {
    film: 'M3.5 10.5h17V19a1.5 1.5 0 0 1-1.5 1.5H5A1.5 1.5 0 0 1 3.5 19zM3.3 8.9 2.8 6.4a1.5 1.5 0 0 1 1.2-1.8L17.5 2a1.5 1.5 0 0 1 1.8 1.2l.4 2zM7.2 4.1l2.6 3.1 2.2-.4-2.6-3.1zM12.6 3.1l2.6 3.1 2.2-.4-2.6-3.1z',
    moon: 'M20.5 13.4A8.6 8.6 0 1 1 10.6 3.5a6.8 6.8 0 0 0 9.9 9.9z',
    power: 'M10.8 2.5h2.4v9.5h-2.4zM6.6 5.6l1.7 1.7a6.3 6.3 0 1 0 7.4 0l1.7-1.7a8.7 8.7 0 1 1-10.8 0z',
    star: 'M12 3l2.5 5.5L20 9l-4 4 1 6-5-3-5 3 1-6-4-4 5.5-.5z',
    prev: 'M6 5h2.2v14H6zM19.5 5.6v12.8L9.6 12z',
    next: 'M15.8 5H18v14h-2.2zM4.5 5.6 14.4 12l-9.9 6.4z',
    pause: 'M7 5h3.6v14H7zM13.4 5H17v14h-3.6z',
    play: 'M8 5.2 19 12 8 18.8z',
    disk: 'M12 3c4.4 0 8 1.3 8 3s-3.6 3-8 3-8-1.3-8-3 3.6-3 8-3zM4 6v12c0 1.7 3.6 3 8 3s8-1.3 8-3V6M4 12c0 1.7 3.6 3 8 3s8-1.3 8-3',
    shield: 'M12 3l8 3v6c0 5-3.5 8.5-8 9.5-4.5-1-8-4.5-8-9.5V6z',
    photo: 'M4 8h3l2-3h6l2 3h3v11H4zM12 16.5a3.5 3.5 0 1 0 0-7 3.5 3.5 0 0 0 0 7z',
    chevron: 'M9 6l6 6-6 6',
    back: 'M15 6l-6 6 6 6',
    note: 'M9 18V5l12-2v13M9 18a3 3 0 1 1-6 0 3 3 0 0 1 6 0zM21 16a3 3 0 1 1-6 0 3 3 0 0 1 6 0z',
  };
  // fsvg is a filled icon (the menu and the round player buttons); svg is a line icon.
  const fsvg = (d) => { const s = svg(d); s.classList.add('fill'); s.firstChild.setAttribute('fill-rule', 'evenodd'); return s; };

  // Modules are parts of AuraCore the owner switches on and off (System → Modules). Before the list has loaded,
  // everything shows as before.
  const moduleOn = (id) => { const m = store.modules && store.modules.find((x) => x.id === id); return m ? m.enabled : !store.modules; };
  const TAB_MODULE = { home: 'home', power: 'energy', library: 'media', dnsfilter: 'dns' };
  const tabs = () => TABS.filter(([id]) => !TAB_MODULE[id] || moduleOn(TAB_MODULE[id]));
  // Home-screen cards that belong to a module are left out while it is off.
  const CARD_MODULE = { homeclimate: 'home', quickscenes: 'home', home: 'home', climate: 'home', lights: 'home', scenes: 'home',
    events: 'home', media: 'home', power: 'energy', films: 'media', music: 'media' };
  const cardOn = (id) => !CARD_MODULE[id] || moduleOn(CARD_MODULE[id]);
  const MODULE_TEXT = {
    home: () => ['AuraHome', t('Lights, climate, scenes, Nest, Sonos and the Matter bridge')],
    media: () => ['AuraMediaEngine', t('Films, series and music: the library, streaming to Aura devices and tidying')],
    energy: () => [t('Energy'), t('Power price, Tibber and EV charging. The prices are for Norway only so far.')],
    dns: () => [t('DNS filter'), t('Blocks ads, trackers, malware and phishing for the whole home network, like Pi-hole. Stricter for children\'s devices.')],
  };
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
  const store = { tab: 'overview', needLogin: false, code: null, syncProfile: null, logs: null, home: null, room: '', homeBusy: {} };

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
    const [state, settings, lib, ts, profiles, , dashboard, mods] = await Promise.all([
      tryApi('/api/v1/state'), tryApi('/api/v1/settings'),
      tryApi('/api/v1/admin/library'), tryApi('/api/v1/tailscale/status'), tryApi('/api/v1/profiles'),
      null, tryApi('/api/v1/dashboard'), tryApi('/api/v1/modules'),
    ]);
    store.modules = mods ? mods.modules || [] : null;
    const home = moduleOn('home') ? await tryApi('/api/v1/home') : null;
    if (home) tryApi('/api/v1/home/automations').then((d) => { if (d) { store.autos = d.automations; if (store.tab === 'home' && !busyUI()) renderPage(); } });
    tryApi('/api/v1/system/status').then((d) => { store.sys = d; if (store.tab === 'overview' && !busyUI()) { renderHero(); renderPage(); } });
    tryApi('/api/v1/security').then((d) => { if (d) store.security = d; if (store.tab === 'overview' && !busyUI()) renderPage(); });
    if (moduleOn('dns')) tryApi('/api/v1/dns').then((d) => { if (d) { store.dns = d; renderHero(); } });
    const energy = moduleOn('energy') ? await tryApi('/api/v1/energy') : null;
    (settings && settings.media_manager && settings.media_manager.enabled ? api('/api/v1/media') : Promise.reject(new Error('off')))
      .then((d) => { store.mediaHome = d; }, () => { store.mediaHome = null; })
      .then(() => { if (store.tab === 'overview' && !document.activeElement.matches('input, select')) renderPage(); });
    if (state && !state.setup_complete) { location.href = '/setup'; return; }
    Object.assign(store, { state, settings, lib, ts, home, energy, dashboard: dashboard || {}, profiles: profiles ? profiles.profiles || [] : null });
    if (store.needLogin) { showLogin(); return; }
    $('#login').hidden = true;
    render();
    refreshInfo().then(() => { if (store.tab === 'overview' && !document.activeElement.matches('input, select')) renderPage(); });
  }
  async function refreshInfo() { const d = await tryApi('/api/v1/info'); if (d) store.info = d; }

  async function saveSettings(mutate) {
    if (!store.settings) return;
    const next = structuredClone(store.settings);
    mutate(next);
    setSave(t('Saving …'));
    try {
      store.settings = await api('/api/v1/settings', { method: 'PUT', body: next });
      setSave(t('Saved'), 'ok');
      renderHero();
      return true;
    } catch (e) { handleError(e, t('Could not save')); return false; }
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
    const au = await tryApi('/api/v1/home/automations');
    if (au) store.autos = au.automations;
  }

  function handleError(e, prefix) {
    if (e instanceof LoginNeeded) { showLogin(); return; }
    setSave(prefix + ': ' + e.message, 'err');
  }

  // ---- Small components ----------------------------------------------------

  function card({ title, sub, cls = '', head, menu } = {}, ...body) {
    const el = h('section', { class: 'card ' + cls },
      h('div', { class: 'card-head' },
        h('div', {}, h('h3', {}, title), sub ? h('div', { class: 'sub' }, sub) : null),
        head || null),
      ...body);
    if (menu) addMenu(el, menu);
    return el;
  }
  /** The ⋯ button in a card's corner: a short list of actions ([label, onClick], null entries skipped). */
  function addMenu(el, items) {
    const head = el.querySelector('.card-head');
    if (!head || head.querySelector('.card-menu')) return;
    const list = h('div', { class: 'menu-pop', role: 'menu', hidden: true });
    const open = (on) => { list.hidden = !on; b.setAttribute('aria-expanded', String(on)); };
    for (const it of items.filter(Boolean)) {
      list.append(h('button', { type: 'button', role: 'menuitem', class: 'menu-item' + (it[2] ? ' ' + it[2] : ''), onClick: () => { open(false); it[1](); } }, it[0]));
    }
    const b = h('button', { type: 'button', class: 'more-btn', 'aria-label': t('More'), 'aria-haspopup': 'menu', 'aria-expanded': 'false',
      onClick: (ev) => { ev.stopPropagation(); document.querySelectorAll('.menu-pop').forEach((m) => { if (m !== list) m.hidden = true; }); open(list.hidden); } },
      svg('M5 12h.01M12 12h.01M19 12h.01'));
    list.addEventListener('keydown', (ev) => { if (ev.key === 'Escape') { open(false); b.focus(); } });
    head.append(h('div', { class: 'card-menu' }, b, list));
  }
  document.addEventListener('click', (ev) => { if (!ev.target.closest('.card-menu')) document.querySelectorAll('.menu-pop').forEach((m) => { m.hidden = true; }); });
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

  // Browsers and password managers fill in fields on their own (a saved user name in a folder field, a saved
  // password in a key field). Fields therefore never look like a login form, and only save after the admin
  // has clicked or typed in them: something filled in by the browser is never saved.
  function guardAutofill(el) {
    el.setAttribute('data-lpignore', 'true');
    el.setAttribute('data-1p-ignore', '');
    el.setAttribute('data-form-type', 'other');
    const touch = () => { el.dataset.touched = '1'; };
    el.addEventListener('focus', touch);
    el.addEventListener('keydown', touch);
    el.addEventListener('paste', touch);
    return () => el.dataset.touched === '1';
  }
  function input(value, onSave, { type = 'text', placeholder, min, max, step } = {}) {
    const el = h('input', { type, placeholder, min, max, step, value: value ?? '', spellcheck: 'false',
      autocomplete: type === 'password' ? 'new-password' : 'off', name: 'aura-' + Math.random().toString(36).slice(2, 8) });
    const touched = guardAutofill(el);
    if (onSave) el.addEventListener('change', () => { if (touched()) onSave(el.value.trim()); });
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
    el.addEventListener('change', () => { const v = el.value.trim(); if (v && el.dataset.touched === '1') onSave(v); });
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
      return Object.values(map).sort((a, b) => (a.type || '').localeCompare(b.type || '') || (a.name || '').localeCompare(b.name || '', locale()));
  }

  // ---- Actions ---------------------------------------------------------------

  async function newCode() {
    store.code = await api('/api/v1/devices/code', { method: 'POST' });
    renderHero();
    if (store.tab === 'devices') renderPage();
  }
  function codeView() {
    const c = store.code;
    if (!c || !c.code || new Date(c.expires_at) < new Date()) return null;
    return h('div', { class: 'rows' },
      c.qr_png ? h('img', { src: c.qr_png, alt: t('Scan to connect to AuraCore'), width: 256, height: 256, style: 'background:white;border-radius:12px' }) : h('p', { class: 'result err' }, t(c.qr_error || 'Enable HTTPS in Security to show the pairing QR code.')),
      h('p', { class: 'help' }, t('Scan the QR code in AuraBox, or enter this six-digit code. No server key is needed.')),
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
    || ['dirigera', 'mqtt', 'tuya'].some((k) => store.home[k] && store.home[k].connected)
    || (store.home.devices && store.home.devices.some((d) => d.id.startsWith('tuya:'))));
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
      case 'media': return d.on ? t('Playing') : d.state === 'paused' ? t('Paused') : d.state === 'off' ? t('Off') : t('Idle');
      case 'climate':
        if (d.modes && !d.on) return t('Off');
        return [d.modes ? modeName(d.mode) : null, d.target != null ? t('Target {n}°', { n: num(d.target, 1) }) : onOff(d.on)].filter(Boolean).join(' · ');
      case 'sensor':
        if (d.device_class === 'door') return d.on ? t('Open') : t('Closed');
        if (d.device_class === 'binary' || d.device_class === 'motion' || d.device_class === 'occupancy') return d.on ? t('Motion') : t('No motion');
        return { humidity: t('Humidity'), radon: 'Radon', carbon_dioxide: 'CO₂', volatile_organic_compounds: 'VOC', pressure: t('Air pressure'),
          pm25: 'PM2.5', power: t('Power use') }[d.device_class] || (d.unit === '°C' ? t('Temperature') : d.state);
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
    if (store.tab === 'home') renderPage();
  }

  /** Sets several lights at once (dimmable ones to pct, the others on or off), then refreshes once. */
  async function setLights(list, pct) {
    if (!list.length) return;
    try {
      await Promise.all(list.map((d) => api('/api/v1/home/action', { method: 'POST', body: d.dimmable && pct > 0
        ? { entity_id: d.id, action: 'brightness', value: pct } : { entity_id: d.id, action: pct > 0 ? 'on' : 'off' } })));
      await new Promise((r) => setTimeout(r, 400));
      await refreshHome();
    } catch (e) { handleError(e, t('Error')); }
    renderPage();
  }

  const modeName = (m) => ({ auto: t('Auto'), cool: t('Cooling'), dry: t('Drying'), fan: t('Fan only'), heat: t('Heating'),
    normal: t('Week program'), comfort: t('Comfort'), eco: t('Eco'), away: t('Away') }[m] || m);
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
    if (d.kind === 'media' && d.media && d.available) tile.append(...mediaControls(d));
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

  /** What a speaker or TV plays, with volume and (for Sonos) skip; Chromecast can stop the app. */
  function mediaControls(d) {
    const m = d.media;
    const out = [];
    if (m.title || m.artist) out.push(h('div', { class: 'now-playing' }, m.title ? h('b', {}, m.title) : null, m.artist ? h('span', {}, m.artist) : null));
    if (m.volume != null) {
      const r = h('input', { type: 'range', class: 'dim', min: 0, max: 100, step: 1, value: m.volume, 'aria-label': t('Volume') + ' – ' + d.name });
      r.addEventListener('change', () => homeDo(d, 'volume', Number(r.value)));
      out.push(r);
    }
    const sonos = d.id.startsWith('sonos:');
    out.push(h('div', { class: 'actions' },
      sonos ? btn('⏮', () => homeDo(d, 'previous'), 'small') : null,
      btn(d.on ? t('Pause') : t('Play'), () => homeDo(d, d.on ? 'off' : 'on'), 'small'),
      sonos ? btn('⏭', () => homeDo(d, 'next'), 'small') : null,
      !sonos && d.state !== 'idle' ? btn(t('Stop'), () => homeDo(d, 'stop'), 'small') : null));
    return out;
  }

  /** AuraCore as a Matter bridge: its devices in Google Home, Apple Home, Alexa and SmartThings. */
  const BRIDGE_APPS = { 0x6006: 'Google Home', 0x1349: 'Apple Home', 0x1217: 'Amazon Alexa', 0x110a: 'SmartThings', 0xfff1: 'AuraCore' };
  async function refreshBridge() { const d = await tryApi('/api/v1/home/bridge'); if (d) store.bridge = d; }
  function bridgeCard() {
    const br = store.bridge;
    if (br === undefined) {
      store.bridge = null;
      refreshBridge().then(() => { if (['home', 'integrations'].includes(store.tab)) renderPage(); });
    }
    const b = br || {};
    const st = b.status || {};
    const put = async (body) => {
      try {
        store.bridge = await api('/api/v1/home/bridge', { method: 'PUT', body: { enabled: !!b.enabled, ...body } });
        if (body.enabled) setTimeout(async () => { await refreshBridge(); renderPage(); }, 6000);
      } catch (e) { handleError(e, t('Could not save')); }
      renderPage();
    };
    const head = !b.enabled ? pill(t('Off')) : b.state !== 'running' ? pill(b.state === 'error' ? t('Error') : t('Starting'), b.state === 'error' ? 'err' : 'warn')
      : st.commissioned ? pill(t('Paired'), 'ok') : pill(t('Ready to pair'), 'warn');
    const manual = (st.manual || '').replace(/^(\d{4})(\d{3})(\d{4})$/, '$1-$2-$3');
    const hidden = new Set(b.hidden || []);
    const devs = b.devices || [];
    return card({ title: t('Share with Google and Apple'), sub: t('AuraCore as a Matter bridge'), head },
      empty(t('Add AuraCore in Google Home, Apple Home, Alexa or SmartThings as a Matter device. Lights, plugs and temperature sensors from every system here then show up there too, and voice control works.')),
      sw(t('Matter bridge on'), !!b.enabled, (on) => put({ enabled: on })),
      b.error ? h('span', { class: 'result err' }, b.error) : null,
      b.enabled && b.state === 'running' && st.qr ? h('div', { class: 'bridge-pair' },
        h('img', { class: 'bridge-qr', src: 'data:image/svg+xml;base64,' + btoa(st.qr_svg), alt: t('Matter QR code') }),
        h('div', {},
          h('div', { class: 'row-sub' }, t('Pairing code')),
          h('b', { class: 'bridge-code' }, manual),
          h('ol', { class: 'steps', style: 'margin:8px 0 0;padding-left:18px;font-size:13px;color:var(--muted)' },
            h('li', {}, t('In Google Home or Apple Home: Add device → Matter.')),
            h('li', {}, t('Scan the code or type the number. Accept that it is not certified.')),
            h('li', {}, t('To add it to one more app, share it from the first app (Linked Matter apps).'))))) : null,
      (st.fabrics || []).length ? h('div', { class: 'rows' }, st.fabrics.map((f) => row(BRIDGE_APPS[f.vendor] || f.label || t('Matter app'), t('Connected')))) : null,
      b.enabled && devs.length ? subhead(tn(devs.length - devs.filter((d) => hidden.has(d.id)).length, '{n} device shared', '{n} devices shared')) : null,
      b.enabled && devs.length ? h('div', { class: 'rows bridge-devices' }, devs.map((d) => h('div', { class: 'row' },
        h('span', {}, d.name),
        switchBtn(d.name, !hidden.has(d.id), (on) => {
          const next = new Set(hidden);
          if (on) next.delete(d.id); else next.add(d.id);
          put({ hidden: [...next] });
        })))) : null,
      b.enabled && st.commissioned ? h('div', { class: 'actions' }, btn(t('Remove from all apps'), async () => {
        if (!confirm(t('Remove AuraCore from Google Home, Apple Home and every other Matter app? You can add it again with the same code.'))) return;
        await api('/api/v1/home/bridge/fabrics', { method: 'DELETE' });
        setTimeout(async () => { await refreshBridge(); renderPage(); }, 4000);
      }, 'danger')) : null);
  }

  /** Sonos speakers and Chromecast / Google TV on the home network. */
  function mediaCard() {
    const hm = store.home || {};
    const so = hm.sonos || {};
    const casts = (hm.devices || []).filter((d) => d.id.startsWith('cast:'));
    const ip = input('', null, { placeholder: '192.168.1.40' });
    const out = h('span', { class: 'result' });
    const run = async (fn) => {
      out.className = 'result'; out.textContent = t('Searching …');
      try {
        const d = await fn();
        out.className = 'result ok'; out.textContent = tn(d.devices, '{n} device found', '{n} devices found');
        await refreshHome(); renderHero(); renderPage();
      } catch (e) {
        if (e instanceof LoginNeeded) return showLogin();
        out.className = 'result err'; out.textContent = e.message;
      }
    };
    const forget = async (which) => { await api('/api/v1/home/media/' + which, { method: 'DELETE' }); await refreshHome(); renderHero(); renderPage(); };
    const n = (so.groups || 0) + casts.length;
    return card({ title: t('Speakers and TVs'), sub: 'Sonos · Chromecast · Google TV', head: n ? pill(tn(n, '{n} device', '{n} devices'), 'ok') : so.error ? pill(t('Error'), 'err') : pill(t('Not set up')) },
      empty(t('AuraCore finds them on the home network. You see what plays, and can pause, skip and change the volume.')),
      h('div', { class: 'rows' },
        row('Sonos', so.connected ? tn(so.groups, '{n} group', '{n} groups') : so.configured ? t('Not connected') : t('Not set up')),
        row('Chromecast', casts.length ? tn(casts.length, '{n} device', '{n} devices') : t('Not set up'))),
      so.error ? h('span', { class: 'result err' }, so.error) : null,
      h('div', { class: 'actions' },
        btn(t('Find Sonos'), () => run(() => api('/api/v1/home/media/sonos/scan', { method: 'POST' })), 'primary'),
        btn(t('Find Chromecast'), () => run(() => api('/api/v1/home/media/cast/scan', { method: 'POST' })), 'primary')),
      field(t('Sonos speaker address'), ip, t('Only needed if the search finds nothing, for example on a separate network for smart devices.')),
      h('div', { class: 'actions' },
        btn(t('Add'), () => run(() => api('/api/v1/home/media/sonos', { method: 'POST', body: { ip: ip.value.trim() } }))),
        so.configured ? btn(t('Remove Sonos'), () => forget('sonos'), 'danger') : null,
        casts.length ? btn(t('Remove Chromecast'), () => forget('cast'), 'danger') : null,
        out));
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
        if (on) setTimeout(async () => { await refreshHome(); renderHero(); if (['home', 'integrations'].includes(store.tab)) renderPage(); }, 5000);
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

  /** IKEA Dirigera: enter the hub's address, then press the action button on the hub. */
  function dirigeraCard() {
    const st = (store.home && store.home.dirigera) || {};
    const ip = input(st.ip || '', null, { placeholder: '192.168.1.30' });
    const out = h('span', { class: 'result' });
    return card({ title: 'IKEA Dirigera', sub: t('IKEA lights, plugs, blinds and sensors'), head: st.connected ? pill(tn(st.devices, '{n} device', '{n} devices'), 'ok') : st.configured ? pill(t('Error'), 'err') : pill(t('Not set up')) },
      empty(t('AuraCore talks to the IKEA hub on your home network. Find its IP address in your router or the IKEA Home smart app.')),
      field(t('IP address'), ip),
      st.error ? h('span', { class: 'result err' }, st.error) : null,
      h('div', { class: 'actions' },
        btn(t('Connect'), async () => {
          out.className = 'result'; out.textContent = t('Connecting …');
          try {
            await api('/api/v1/home/dirigera/start', { method: 'POST', body: { ip: ip.value.trim() } });
            out.className = 'result warn'; out.textContent = t('Now press the action button on the back of the hub.');
            for (let i = 0; i < 45; i++) {
              await new Promise((r) => setTimeout(r, 2000));
              const d = await api('/api/v1/home/dirigera/finish', { method: 'POST' });
              if (d.done) {
                out.className = 'result ok'; out.textContent = tn(d.devices, '{n} device found', '{n} devices found');
                await refreshHome(); renderHero(); renderPage();
                return;
              }
            }
            out.className = 'result err'; out.textContent = t('The button was not pressed in time. Try again.');
          } catch (e) {
            if (e instanceof LoginNeeded) return showLogin();
            out.className = 'result err'; out.textContent = e.message;
          }
        }, 'primary'),
        st.configured ? btn(t('Disconnect'), async () => { await api('/api/v1/home/dirigera', { method: 'DELETE' }); await refreshHome(); renderHero(); renderPage(); }, 'danger') : null,
        out));
  }

  /** Tuya LAN: Ledvance Smart+ Wi-Fi plugs and other Tuya devices on the local network. */
  function tuyaCard() {
    const plugs = (store.home && store.home.devices ? store.home.devices.filter((d) => d.id.startsWith('tuya:')) : []);
    const name = input('', null, { placeholder: 'Stue-plugg' });
    const devId = input('', null, { placeholder: 'bf... / 0123456789' });
    const locKey = input('', null, { placeholder: '16-character local key' });
    const ip = input('', null, { placeholder: t('Optional') });
    const out = h('span', { class: 'result' });

    const rows = plugs.map((d) => h('div', { class: 'row' },
      h('div', {},
        h('div', { class: 'row-title' }, d.name),
        h('div', { class: 'row-sub' }, d.id.replace('tuya:', '') + (d.available ? ' · ' + t('Connected') : ' · ' + t('Unavailable')))),
      h('div', { class: 'inline' },
        btn(d.on ? t('Turn off') : t('Turn on'), async () => {
          await homeDo(d, d.on ? 'off' : 'on');
          await refreshHome(); renderPage();
        }, d.on ? 'small' : 'small primary'),
        btn(t('Remove'), async () => {
          const rawId = d.id.replace('tuya:', '');
          await api('/api/v1/home/tuya/' + encodeURIComponent(rawId), { method: 'DELETE' });
          await refreshHome(); renderHero(); renderPage();
        }, 'small danger'))));

    return card({ title: 'Tuya LAN', sub: 'Ledvance Smart+ Wi-Fi', head: plugs.length ? pill(tn(plugs.length, '{n} device', '{n} devices'), 'ok') : pill(t('Not set up')) },
      empty(t('Direct local control of Ledvance Smart+ Wi-Fi plugs without cloud calls.')),
      h('div', { class: 'fields' },
        field(t('Name'), name),
        field(t('Device ID'), devId),
        field(t('Local Key'), locKey),
        field(t('IP address'), ip, t('Optional. Found automatically via UDP discovery on port 6666/6667 if omitted.'))),
      h('div', { class: 'actions' },
        btn(t('Add'), async () => {
          if (!devId.value.trim() || !locKey.value.trim()) {
            out.className = 'result err';
            out.textContent = t('Device ID and Local Key are required.');
            return;
          }
          out.className = 'result'; out.textContent = t('Saving …');
          try {
            await api('/api/v1/home/tuya', {
              method: 'PUT',
              body: {
                name: name.value.trim(),
                device_id: devId.value.trim(),
                local_key: locKey.value.trim(),
                ip: ip.value.trim(),
              },
            });
            name.value = ''; devId.value = ''; locKey.value = ''; ip.value = '';
            out.className = 'result ok'; out.textContent = t('Saved');
            await refreshHome(); renderHero(); renderPage();
          } catch (e) {
            if (e instanceof LoginNeeded) return showLogin();
            out.className = 'result err'; out.textContent = e.message;
          }
        }, 'primary'),
        out),
      rows.length ? h('div', { class: 'rows', style: 'margin-top:12px' }, rows) : null);
  }

  /** MQTT broker for zigbee2mqtt and Z-Wave JS UI. */
  function mqttCard() {
    const st = (store.home && store.home.mqtt) || {};
    const broker = input(st.broker || '', null, { placeholder: 'mqtt://192.168.1.10:1883' });
    const user = input('', null, { placeholder: t('Optional') });
    const pass = secretInput(st.configured);
    const prefix = input('', null, { placeholder: 'homeassistant' });
    const out = h('span', { class: 'result' });
    return card({ title: t('Zigbee and Z-Wave'), sub: 'MQTT · zigbee2mqtt · Z-Wave JS UI', head: st.connected ? pill(tn(st.devices, '{n} device', '{n} devices'), 'ok') : st.configured ? pill(t('Not connected'), 'err') : pill(t('Not set up')) },
      empty(t('Connect the MQTT broker that zigbee2mqtt or Z-Wave JS UI uses, with Home Assistant discovery turned on there. AuraCore then sees all their devices.')),
      h('div', { class: 'fields' }, field(t('Broker'), broker), field(t('User name'), user), field(t('Password'), pass), field(t('Discovery prefix'), prefix)),
      st.error ? h('span', { class: 'result err' }, st.error) : null,
      h('div', { class: 'actions' },
        btn(t('Connect'), async () => {
          out.className = 'result'; out.textContent = t('Connecting …');
          try {
            await api('/api/v1/home/mqtt', { method: 'PUT', body: { broker: broker.value.trim(), user: user.value.trim(), password: pass.value, prefix: prefix.value.trim() } });
            out.className = 'result ok'; out.textContent = t('Connected');
            setTimeout(async () => { await refreshHome(); renderHero(); renderPage(); }, 3000);
          } catch (e) {
            if (e instanceof LoginNeeded) return showLogin();
            out.className = 'result err'; out.textContent = e.message;
          }
        }, 'primary'),
        st.configured ? btn(t('Disconnect'), async () => { await api('/api/v1/home/mqtt', { method: 'DELETE' }); await refreshHome(); renderHero(); renderPage(); }, 'danger') : null,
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

  // What needs attention: a smart home that does not answer, devices that went offline, a failed backup.
  function computeAlerts() {
    const hm = store.home, out = [];
    if (hm && hm.configured && hm.enabled && !hm.connected) out.push([t('Home Assistant does not answer'), 'home']);
    if (hm && hm.dirigera && hm.dirigera.configured && !hm.dirigera.connected) out.push([t('The IKEA hub does not answer'), 'integrations']);
    if (hm && hm.hue && hm.hue.configured && !hm.hue.connected) out.push([t('The Hue bridge does not answer'), 'integrations']);
    for (const d of (hm && hm.devices) || []) if (d.kind === 'climate' && !d.available) out.push([t('{name} offline', { name: d.name }), 'home']);
    const bk = store.sys || store.backup;
    if (bk && (bk.backup_error || bk.last_error)) out.push([t('Backup failed'), 'system']);
    const fresh = moduleOn('dns') && store.dns ? (store.dns.devices || []).filter((d) => d.new).length : 0;
    if (fresh) out.push([tn(fresh, '{n} new device on the network', '{n} new devices on the network'), 'dnsfilter']);
    return out;
  }

  // The frame around the pages: the server at the bottom of the menu and the dot on the bell.
  function renderHero() {
    const st = store.state || {}, cfg = store.settings || {};
    const name = cfg.server_name || st.server_name || 'AuraCore';
    $('#side-foot').replaceChildren(h('span', { class: 'side-dot' }), h('span', {}, h('strong', {}, name), h('small', {}, 'AuraCore ' + (st.version || ''))));
    const n = computeAlerts().length;
    $('#bell-badge').hidden = !n;
    $('#bell').setAttribute('aria-label', n ? t('Notifications ({n} new)', { n: num(n) }) : t('Notifications'));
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
    const quick = $('#quick');
    open = open ?? quick.hidden;
    quick.hidden = !open;
    if (open) { renderQuick(); setTimeout(() => { const i = $('#quick input'); if (i) i.focus(); }, 0); }
  }

  function renderTabs() {
    const cur = groupOf(store.tab);
    const items = (cls) => GROUPS.filter((g) => groupTabs(g).length).map((g) =>
      h('button', { type: 'button', class: cls, 'aria-current': g === cur ? 'page' : null, 'aria-label': t(g[1]), onClick: () => go(groupTabs(g)[0][0]) },
        fsvg(g[2]), h('span', {}, t(g[1]))));
    $('#tabs').replaceChildren(...items('nav-item'));
    $('#bottom-nav').replaceChildren(...items('bottom-item'));
    const sub = groupTabs(cur);
    $('#sub-tabs').replaceChildren(...(sub.length > 1 ? sub.map(([id, label]) =>
      h('button', { type: 'button', class: 'room-pill', 'aria-pressed': String(id === store.tab), onClick: () => go(id) }, t(label))) : []));
  }

  function go(tab) {
    tab = OLD_TABS[tab] || tab; // addresses from before the pages had English names (#hjem → #home)
    if (!tabs().some(([id]) => id === tab)) tab = 'overview';
    store.tab = tab;
    if (location.hash.slice(1) !== tab) history.replaceState(null, '', '#' + tab);
    renderTabs();
    renderPage();
    window.scrollTo({ top: 0 });
    if (tab === 'home') refreshHome().then(() => { if (store.tab === 'home') renderPage(); });
    if (tab === 'library') refreshMM(true);
    if (tab === 'security') refreshSecurity();
    if (tab === 'jarvis') refreshJarvis();
    else closeJarvisConnections();
    if (tab === 'dnsfilter') refreshDNS();
  }

  function render() {
    if (!tabs().some(([id]) => id === store.tab)) { store.tab = 'overview'; history.replaceState(null, '', '#overview'); }
    renderHero(); renderTabs(); renderPage(); tick();
  }

  // The page is drawn again after changes; it keeps its scroll position, so the view does not jump.
  function renderPage() {
    const y = window.scrollY, same = $('#page').dataset.tab === store.tab;
    $('#page-title').textContent = t(groupOf(store.tab)[1]);
    $('#title-row').hidden = store.tab === 'overview';
    $('#page').dataset.tab = store.tab;
    $('#page').replaceChildren(...PAGES[store.tab]().filter(Boolean));
    layoutGrid();
    if (same && y) window.scrollTo(0, y);
  }
  // Background refreshes wait while someone is typing, choosing in a list or pressing a button.
  let lastPointer = 0;
  document.addEventListener('pointerdown', () => { lastPointer = Date.now(); }, true);
  const busyUI = () => document.activeElement.matches('input, select, textarea') || Date.now() - lastPointer < 800;

  // Masonry: every card spans as many 4 px grid rows as it is tall (plus the 16 px gap below it). Cards are
  // watched, so the layout follows when their content changes (images loading, rows added, a list folding out).
  const GRID_ROW = 4, GRID_GAP = 16;
  const gridWatch = new ResizeObserver((entries) => entries.forEach((e) => spanFor(e.target)));
  function spanFor(el) {
    if (el.parentElement !== $('#page')) return;
    const height = el.getBoundingClientRect().height;
    el.style.gridRowEnd = 'span ' + Math.max(1, Math.ceil((height + GRID_GAP) / GRID_ROW));
  }
  // Sliders fill orange up to their value.
  const fillSlider = (r) => r.style.setProperty('--p', ((Number(r.value) - Number(r.min || 0)) / ((Number(r.max) || 100) - Number(r.min || 0)) * 100) + '%');
  document.addEventListener('input', (ev) => { if (ev.target.matches && ev.target.matches('input.dim')) fillSlider(ev.target); });
  function layoutGrid() {
    document.querySelectorAll('input.dim').forEach(fillSlider);
    gridWatch.disconnect();
    for (const el of $('#page').children) { spanFor(el); gridWatch.observe(el); }
  }

  // ---- Home screen modules ----------------------------------------------------
  // The Overview page is a set of modules the admin can reorder (drag, or the arrows), add and remove,
  // plus shortcut buttons. The layout is saved in AuraCore (/api/v1/dashboard).

  const DEFAULT_MODULES = ['quickscenes', 'weather', 'network'];
  const dash = () => store.dashboard || {};
  const homeModules = () => {
    const saved = (dash().modules || []).filter((id) => MODULES[id]);
    return saved.length ? saved : DEFAULT_MODULES.filter((id) => MODULES[id]);
  };
  async function saveDashboard(next) {
    // Cards of a switched-off module are not shown, but stay where they were for when it is switched on again.
    if (next.modules) next = { ...next, modules: [...next.modules, ...homeModules().filter((id) => !cardOn(id) && !next.modules.includes(id))] };
    try {
      store.dashboard = await api('/api/v1/dashboard', { method: 'PUT', body: { modules: next.modules ?? null, shortcuts: next.shortcuts || [] } });
      setSave(t('Saved'), 'ok');
    } catch (e) { handleError(e, t('Could not save')); }
    renderPage();
  }
  const homeClimate = () => (store.home ? store.home.devices.filter((d) => d.kind === 'climate') : []);

  // ---- Overview: room hero, now playing, server status ------------------------------------------------------
  // As in the mockups (and in AuraBox and AuraAmp): the room in a big photo card with the next rooms peeking out
  // behind it, the rooms as pills, then what plays and how the server is doing, and what needs attention.

  const roomPhoto = (room) => '/api/v1/home/rooms/photo?room=' + encodeURIComponent(room) + '&v=' + (store.photoV || 0);
  const roomDevices = (room) => ((store.home && store.home.devices) || []).filter((d) => d.room === room);
  function roomTemp(room) {
    const list = roomDevices(room);
    const sensor = list.find((d) => d.kind === 'sensor' && d.value != null && (d.device_class === 'temperature' || /°C/.test(d.unit || '')));
    const climate = list.find((d) => d.kind === 'climate' && d.value != null);
    const v = sensor ? sensor.value : climate ? climate.value : null;
    return v == null ? null : num(v, 0) + ' °C';
  }
  const roomFacts = (room) => [roomTemp(room), tn(roomDevices(room).length, '{n} device', '{n} devices')].filter(Boolean).join(' · ');
  function sceneIcon(name) {
    const n = (name || '').toLowerCase();
    return /kino|cinema|film|movie|tv/.test(n) ? FI.film : /natt|night|sleep|sov|god ?natt/.test(n) ? FI.moon : /av$|off|alt av|all off/.test(n) ? FI.power : FI.star;
  }
  const roomScenes = (room) => {
    const all = (store.home && store.home.scenes) || [];
    const own = all.filter((d) => d.room === room);
    return (own.length ? own : all.filter((d) => !d.room)).slice(0, 2);
  };
  async function runScene(d, el) {
    if (el) el.classList.add('fired');
    try { await homeDo(d, 'activate'); setSave(t('{name} started', { name: d.name }), 'ok'); } finally { if (el) setTimeout(() => el.classList.remove('fired'), 1200); }
  }
  // A room photo, or (until one is added) a warm evening picture drawn in CSS.
  function photoLayer(room) {
    const img = h('img', { class: 'room-img', src: roomPhoto(room), alt: '', loading: 'lazy' });
    img.addEventListener('error', () => img.replaceWith(h('div', { class: 'room-img art', 'aria-hidden': 'true' })));
    return img;
  }
  function pickRoomPhoto(room) {
    const f = h('input', { type: 'file', accept: 'image/jpeg,image/png,image/webp', hidden: true });
    f.addEventListener('change', async () => {
      const file = f.files && f.files[0];
      if (!file) return;
      try {
        const res = await fetch(roomPhoto(room), { method: 'PUT', body: file, credentials: 'same-origin', headers: { 'Content-Type': file.type } });
        if (res.status === 401) return showLogin();
        if (!res.ok) throw new Error((await res.json().catch(() => ({}))).error || res.statusText);
        store.photoV = Date.now(); setSave(t('Saved'), 'ok'); renderPage();
      } catch (e) { handleError(e, t('Could not save')); }
    });
    document.body.append(f); f.click(); setTimeout(() => f.remove(), 60_000);
  }

  function roomHero() {
    const hm = store.home;
    const rooms = (homeReady() && hm.rooms) || [];
    if (!rooms.length) {
      const st = store.state || {}, cfg = store.settings || {};
      return h('section', { class: 'hero-stack wide-row' },
        h('div', { class: 'hero' }, h('div', { class: 'room-img art', 'aria-hidden': 'true' }),
          h('div', { class: 'hero-text' },
            h('h2', {}, cfg.server_name || st.server_name || 'AuraCore'),
            h('p', {}, moduleOn('home') ? t('Connect your smart home to see your rooms here.') : t('Everything in one place: films, music and the home.')),
            h('div', { class: 'hero-actions' }, moduleOn('home') ? h('button', { type: 'button', class: 'btn white', onClick: () => go('integrations') }, t('Set up smart home')) : null))));
    }
    const room = rooms.includes(store.heroRoom) ? store.heroRoom : rooms[0];
    const next = rooms.slice(rooms.indexOf(room) + 1).concat(rooms.slice(0, rooms.indexOf(room))).slice(0, 3);
    const open = () => { store.room = room; go('home'); };
    return h('section', { class: 'hero-stack wide-row', 'aria-label': t('Rooms') },
      next.map((r, i) => h('button', { type: 'button', class: 'hero-peek', style: '--i:' + (i + 1), 'aria-label': r, onClick: () => { store.heroRoom = r; renderPage(); } }, photoLayer(r))).reverse(),
      h('div', { class: 'hero' },
        photoLayer(room),
        h('button', { type: 'button', class: 'icon-btn glass hero-photo', 'aria-label': t('Change the photo of {room}', { room }), title: t('Change photo'), onClick: () => pickRoomPhoto(room) }, svg(FI.photo)),
        h('div', { class: 'hero-text' },
          h('h2', {}, room),
          h('p', {}, roomFacts(room)),
          h('div', { class: 'hero-actions' },
            h('button', { type: 'button', class: 'btn white', onClick: open }, t('Open room')),
            roomScenes(room).map((d) => h('button', { type: 'button', class: 'btn glass', onClick: (ev) => runScene(d, ev.currentTarget) }, fsvg(sceneIcon(d.name)), d.name))))));
  }

  // The top of a room's page: its photo, name and temperature, and round buttons for its scenes and "All off".
  function roomHeader(room) {
    const lights = roomDevices(room).filter((d) => d.kind === 'light' && d.available);
    const round = (icon, label, fn) => h('button', { type: 'button', class: 'scene-round', onClick: fn }, h('span', {}, fsvg(icon)), label);
    return h('section', { class: 'wide-row room-head' },
      h('div', { class: 'hero small' },
        photoLayer(room),
        h('button', { type: 'button', class: 'icon-btn glass hero-back', 'aria-label': t('All rooms'), onClick: () => { store.room = ''; renderPage(); } }, svg(FI.back)),
        h('button', { type: 'button', class: 'icon-btn glass hero-photo', 'aria-label': t('Change the photo of {room}', { room }), title: t('Change photo'), onClick: () => pickRoomPhoto(room) }, svg(FI.photo)),
        h('div', { class: 'hero-text' }, h('h2', {}, room), h('p', {}, roomFacts(room)))),
      h('div', { class: 'scene-rounds' },
        roomScenes(room).map((d) => round(sceneIcon(d.name), d.name, (ev) => runScene(d, ev.currentTarget))),
        lights.length ? round(FI.power, t('All off'), () => setLights(lights, 0)) : null));
  }

  function roomPills() {
    const rooms = (homeReady() && store.home.rooms) || [];
    if (!rooms.length) return null;
    const cur = rooms.includes(store.heroRoom) ? store.heroRoom : '';
    const pill = (label, value) => h('button', { type: 'button', class: 'room-pill', 'aria-pressed': String(cur === value), onClick: () => { store.heroRoom = value; renderPage(); } }, label);
    return h('div', { class: 'wide-row room-pills', role: 'group', 'aria-label': t('Rooms') }, pill(t('Overview'), ''), rooms.map((r) => pill(r, r)));
  }

  function nowPlayingCard() {
    const media = ((store.home && store.home.devices) || []).filter((d) => d.kind === 'media' && d.available && d.media && (d.media.title || d.media.artist));
    const now = media.find((d) => d.on) || media[0];
    if (!now) {
      const lib = store.lib, mh = store.mediaHome;
      const stats = [lib ? t('{n} tracks', { n: num(lib.tracks) }) : null, mh ? tn(mh.stats.movies || 0, '{n} film', '{n} films') : null].filter(Boolean);
      return h('div', { class: 'card np2 empty-np' },
        h('div', { class: 'np2-art' }, fsvg(FI.note)),
        h('div', { class: 'np2-text' }, h('b', {}, t('Nothing is playing')), h('span', {}, stats.length ? stats.join(' · ') : t('Sonos, Nest speakers and Aura devices show up here.'))),
        h('div', { class: 'np2-ctl' }, h('button', { type: 'button', class: 'btn glass small', onClick: () => go('media') }, t('Open media'))));
    }
    const sonos = now.id.startsWith('sonos:');
    const ctl = (icon, label, action, cls = '') => h('button', { type: 'button', class: 'round ' + cls, 'aria-label': label, onClick: () => homeDo(now, action) }, fsvg(icon));
    return h('div', { class: 'card np2' },
      h('div', { class: 'np2-art' + (now.on ? ' live' : '') }, fsvg(FI.note)),
      h('div', { class: 'np2-text' }, h('b', {}, now.media.title || now.name), h('span', {}, [now.media.artist, now.name, now.room].filter(Boolean).join(' · '))),
      h('div', { class: 'np2-ctl' },
        sonos ? ctl(FI.prev, t('Previous'), 'previous') : null,
        ctl(now.on ? FI.pause : FI.play, now.on ? t('Pause') : t('Play'), now.on ? 'off' : 'on', 'lead'),
        sonos ? ctl(FI.next, t('Next'), 'next') : null));
  }

  const fmtTB = (b) => (b >= 1e12 ? num(b / 1e12, 1) + ' TB' : num(b / 1e9, 0) + ' GB');
  function lastBackup() {
    const at = store.sys && store.sys.backup_at;
    if (!at) return t('No backup yet');
    const d = new Date(at), today = new Date().toDateString() === d.toDateString();
    return t('Last backup {time}', { time: today ? hhmm(at) : d.toLocaleDateString(locale(), { day: 'numeric', month: 'short' }) + ' ' + hhmm(at) });
  }
  function statusCards() {
    const sys = store.sys || {}, disk = (sys.disks || []).find((d) => d.media) || (sys.disks || [])[0];
    const sec = store.security || {}, guard = sec.guard || {}, tls = sec.tls || {};
    const https = !!(tls.enabled || tls.port || sec.page_encrypted);
    const tile = (icon, title, line1, line2, tab, tone) => h('button', { type: 'button', class: 'card status-tile' + (tone ? ' ' + tone : ''), onClick: () => go(tab) },
      h('span', { class: 'status-icon' }, svg(icon)),
      h('span', { class: 'status-text' }, h('b', {}, title), h('span', { class: 'status-main' }, line1), line2 ? h('small', {}, line2) : null));
    return [
      tile(FI.disk, 'AuraCore', disk ? t('{used} of {total}', { used: fmtTB(disk.total - disk.free), total: fmtTB(disk.total) }) : t('Running'), lastBackup(), 'system',
        disk && disk.free / disk.total < 0.1 ? 'warn' : ''),
      tile(FI.shield, 'AuraGuard', https ? t('HTTPS active') : t('HTTPS off'), guard.encrypted ? t('Secrets and log encrypted') : null, 'security', https ? '' : 'warn'),
    ];
  }

  function alertBar() {
    const a = computeAlerts()[0];
    if (!a) return null;
    return h('button', { type: 'button', class: 'alert-bar wide-row', onClick: () => go(a[1]) },
      h('span', { class: 'alert-dot' }), h('span', { class: 'alert-text' }, a[0]), h('span', { class: 'alert-link' }, t('See event'), svg(FI.chevron)));
  }

  function overviewTop() {
    return [
      roomHero(),
      roomPills(),
      h('section', { class: 'wide-row ov-row' },
        h('div', { class: 'ov-col np-col' }, h('h2', { class: 'sec-title' }, t('Now playing')), nowPlayingCard()),
        h('div', { class: 'ov-col st-col' }, h('h2', { class: 'sec-title' }, t('Server status')), h('div', { class: 'status-pair' }, statusCards()))),
      alertBar(),
    ];
  }

  const MODULES = {
    homeclimate: {
      name: () => t('Home & climate'), about: () => t('Rooms, a light dimmer, the thermostat and locks'), available: () => true, page: 'home',
      render() {
        const hm = store.home;
        if (!homeReady()) {
          return card({ title: t('Home & climate'), cls: 'wide' }, empty(t('Connect your smart home to control lights, heating and locks from here.')),
            h('div', { class: 'actions' }, btn(t('Set up'), () => go('home'), 'primary')));
        }
        const room = hm.rooms.includes(store.dashRoom) ? store.dashRoom : '';
        const inRoom = (d) => !room || d.room === room;
        const lights = hm.devices.filter((d) => d.kind === 'light' && d.available && inRoom(d));
        const lit = lights.filter((d) => d.on);
        const level = lit.length ? Math.round(lit.reduce((a, d) => a + (d.brightness ?? 100), 0) / lit.length) : 0;
        const climate = hm.devices.filter((d) => d.kind === 'climate' && inRoom(d))[0] || hm.devices.find((d) => d.kind === 'climate');
        const locks = hm.devices.filter((d) => d.kind === 'lock' && inRoom(d));
        const open = locks.filter((d) => d.on);
        const pill2 = (label, value) => h('button', { type: 'button', class: 'room-pill', 'aria-pressed': String(room === value), onClick: () => { store.dashRoom = value; renderPage(); } }, label);
        const dimmer = h('input', { type: 'range', class: 'dim', min: 0, max: 100, step: 5, value: level, 'aria-label': t('Quick light dimmer'), disabled: lights.length ? null : '' });
        dimmer.addEventListener('change', () => setLights(lights, Number(dimmer.value)));
        return card({ title: t('Home & climate'), cls: 'wide home-climate' },
          h('div', { class: 'hc' },
            h('div', { class: 'hc-main' },
              h('div', { class: 'room-pills' }, hm.rooms.slice(0, 6).map((r) => pill2(r, r)), pill2(t('All rooms'), '')),
              h('div', { class: 'dimmer-row' },
                h('span', { class: 'dimmer-label' }, t('Quick light dimmer')), dimmer,
                h('button', { type: 'button', class: 'bulb' + (lit.length ? ' on' : ''), 'aria-label': lit.length ? t('Turn off the lights') : t('Turn on the lights'),
                  disabled: lights.length ? null : '', onClick: () => setLights(lights, lit.length ? 0 : 100) }, svg(ICON.light))),
              h('div', { class: 'row-sub' }, lights.length ? tn(lit.length, '{n} light on', '{n} lights on') + ' · ' + tn(lights.length, '{n} light', '{n} lights') : t('No lights in this room.'))),
            climate ? h('button', { type: 'button', class: 'hc-side', onClick: () => go('home') },
              h('span', { class: 'hc-label' }, climate.name),
              h('b', { class: 'hc-temp' }, climate.value != null ? num(climate.value, 1) : climate.target != null ? num(climate.target, 1) : '–', h('sup', {}, '°C')),
              h('span', { class: 'hc-label' }, climate.target != null ? t('Target {n}°', { n: num(climate.target, 1) }) : homeState(climate))) : null,
            locks.length ? h('button', { type: 'button', class: 'hc-side', onClick: () => go('home') },
              h('span', { class: 'lock-ring' + (open.length ? ' open' : '') }, svg(open.length ? ICON.unlock : ICON.lock)),
              h('span', { class: 'hc-label' }, open.length ? tn(open.length, '{n} unlocked', '{n} unlocked') : t('All locked'))) : null));
      },
    },
    nowplaying: {
      name: () => t('Now playing & media'), about: () => t('Speakers, the music library and films'), available: () => true, page: 'media',
      render() {
        const playing = ((store.home && store.home.devices) || []).filter((d) => d.kind === 'media' && d.media && d.available);
        const now = playing.find((d) => d.on) || playing[0];
        const lib = store.lib, mh = store.mediaHome;
        const poster = mh && [...(mh.recent_movies || []), ...(mh.recent_shows || [])].find((m) => m.poster_url);
        const stats = [lib ? t('{n} tracks', { n: num(lib.tracks) }) : null, lib ? tn(lib.albums || 0, '{n} album', '{n} albums') : null,
          mh ? tn(mh.stats.movies || 0, '{n} film', '{n} films') : null, mh ? tn(mh.stats.shows || 0, '{n} series', '{n} series') : null].filter(Boolean);
        return card({ title: t('Now playing & media') },
          now ? h('div', { class: 'np' },
            h('button', { type: 'button', class: 'np-play', 'aria-label': now.on ? t('Pause') : t('Play'), onClick: () => homeDo(now, now.on ? 'off' : 'on') }, svg(now.on ? 'M8 5v14M16 5v14' : 'M7 4l13 8-13 8z')),
            h('div', { class: 'np-wave' + (now.on ? ' live' : ''), 'aria-hidden': 'true' }, Array.from({ length: 36 }, (_, i) => h('i', { style: '--h:' + (20 + ((i * 37) % 70)) + '%;--d:' + ((i % 7) * 0.11).toFixed(2) + 's' }))),
            h('div', { class: 'np-text' }, h('b', {}, now.media.title || now.name), h('span', {}, [now.media.artist, now.name].filter(Boolean).join(' · ')))) : null,
          h('div', { class: 'np-lib' },
            poster ? h('img', { class: 'np-cover', src: poster.poster_url, alt: '' }) : h('div', { class: 'np-cover empty' }, svg(ICON.library)),
            h('div', { class: 'np-stats' },
              h('div', { class: 'row-title' }, t('Library')),
              h('div', { class: 'row-sub' }, stats.length ? stats.join(' · ') : t('No library yet.')),
              h('div', { class: 'actions' },
                btn(t('Scan library'), async () => {
                  if (lib) await scanLibrary();
                  if (mh) await api('/api/v1/media/scan', { method: 'POST' });
                  setSave(t('Scanning'), 'ok');
                }, 'small'),
                btn(t('Open library'), () => go(mh ? 'library' : 'media'), 'small')))));
      },
    },
    network: {
      name: () => t('AuraSync & network'), about: () => t('Profiles, remote access and devices'), available: () => true, page: 'sync',
      render() {
        const st = store.state || {}, ts = store.ts || {}, profiles = store.profiles || [];
        const colors = ['#ff7a1a', '#3b82f6', '#22c55e', '#a855f7', '#ef4444', '#14b8a6'];
        return card({ title: t('AuraSync & network') },
          h('div', { class: 'net' },
            h('div', { class: 'avatars', 'aria-label': tn(profiles.length, '{n} profile', '{n} profiles') },
              profiles.slice(0, 5).map((p, i) => h('span', { class: 'avatar', title: p.name, style: 'background:' + colors[i % colors.length] }, (p.name || '?').trim().slice(0, 1).toUpperCase())),
              profiles.length > 5 ? h('span', { class: 'avatar more' }, '+' + (profiles.length - 5)) : null,
              !profiles.length ? h('span', { class: 'muted small' }, t('No profiles yet.')) : null),
            h('div', { class: 'net-text' },
              h('div', { class: 'row-title' }, ts.running ? t('Remote access on') : t('Home network only')),
              h('div', { class: 'row-sub mono' }, ts.running ? (ts.magic_dns || ts.ip || 'Tailscale') : location.host))),
          h('div', { class: 'rows' },
            row(t('Paired devices'), num(st.devices_count)),
            row('AuraSync', st.aurasync_active ? tn(profiles.length, '{n} profile', '{n} profiles') : t('Off')),
            row(t('Music (AMC)'), onOff(st.amc_active))));
      },
    },
    quickscenes: {
      name: () => t('Quick scenes'), about: () => t('Scenes and your shortcuts as big buttons'), available: () => true, page: 'home',
      render() {
        const scenes = ((store.home && store.home.scenes) || []).slice(0, 6);
        const shortcuts = (dash().shortcuts || []).slice(0, 6);
        if (!scenes.length && !shortcuts.length) {
          return card({ title: t('Quick scenes'), cls: 'wide' }, empty(t('Scenes from Home Assistant or Hue show up here, together with your shortcuts.')),
            h('div', { class: 'actions' }, btn(t('Edit home screen'), () => { store.editHome = true; renderPage(); }, 'small')));
        }
        return card({ title: t('Quick scenes'), cls: 'wide' },
          h('div', { class: 'scene-grid' },
            scenes.map((d) => h('button', { type: 'button', class: 'scene-btn', onClick: async (ev) => { ev.currentTarget.classList.add('fired'); await homeDo(d, 'activate'); setSave(t('{name} started', { name: d.name }), 'ok'); } },
              svg(ICON.scene), h('span', {}, d.name))),
            shortcuts.map((sc) => h('button', { type: 'button', class: 'scene-btn alt', onClick: () => runShortcut(sc) }, svg('M13 2L4 14h7l-1 8 9-12h-7z'), h('span', {}, sc.label)))));
      },
    },
    core: {
      name: () => 'AuraCore', about: () => t('Server, address and paired devices'), available: () => true,
      render() {
        const st = store.state || {};
        return card({ title: 'AuraCore', sub: t('Hub for the whole home'), head: pill(t('Running'), 'ok') },
          big(num(st.devices_count), st.devices_count === 1 ? t('device paired') : t('devices paired'), true),
          h('div', { class: 'rows' },
            row(t('Name'), st.server_name || '–'), row(t('Address'), location.host),
            row(t('Version'), st.version || '–'), row(t('Remote access'), st.tailscale_active ? 'Tailscale' : t('Local network only'))),
          h('div', { class: 'actions' }, btn(t('Connect device'), newCode, 'primary'), btn(t('See devices'), () => go('devices'))));
      },
    },
    shortcuts: {
      name: () => t('Shortcuts'), about: () => t('Your own buttons for pages, scenes, devices and actions'), available: () => true,
      render: () => shortcutsCard(),
    },
    home: {
      name: () => t('Smart home'), about: () => t('Lights on and the way into Home'), available: () => true,
      render() {
        const hm = store.home;
        const lightsOn = homeLights().filter((d) => d.on).length;
        return card({ title: t('Smart home'), sub: homeReady() ? tn(hm.devices.length, '{n} device', '{n} devices') + ' · ' + tn(hm.rooms.length, '{n} room', '{n} rooms') : t('Rooms, lights and scenes'),
          head: homeReady() ? pill(t('Connected'), 'ok') : hm && (hm.configured || (hm.hue && hm.hue.configured)) ? pill(t('Error'), 'err') : pill(t('Not set up')) },
          homeReady() ? big(num(lightsOn), lightsOn === 1 ? t('light on') : t('lights on')) : empty(hm && (hm.error || (hm.hue && hm.hue.error)) || t('Connect Home Assistant to see rooms, lights and scenes here.')),
          h('div', { class: 'actions' }, btn(homeReady() ? t('Open Home') : t('Set up'), () => go('home'), homeReady() ? '' : 'primary')));
      },
    },
    climate: {
      name: () => t('Heating and cooling'), about: () => t('Heat pumps and thermostats at a glance'), available: () => true,
      render() {
        const list = homeClimate();
        if (!list.length) return null;
        return card({ title: t('Heating and cooling'), sub: tn(list.length, '{n} device', '{n} devices') },
          h('div', { class: 'rows' }, list.map((d) => h('div', { class: 'row' },
            h('div', {}, h('div', { class: 'row-title' }, d.name), h('div', { class: 'row-sub' }, [d.room, homeState(d)].filter(Boolean).join(' · '))),
            h('div', { class: 'inline' },
              d.value != null ? h('span', { class: 'val' }, homeValue(d)) : null,
              d.available && d.modes ? switchBtn(d.name, d.on, () => homeDo(d, 'toggle')) : null)))));
      },
    },
    lights: {
      name: () => t('Lights'), about: () => t('The lights that are on, and all off'), available: () => true,
      render() {
        const on = homeLights().filter((d) => d.on && d.available);
        if (!homeReady()) return null;
        return card({ title: t('Lights'), sub: on.length ? tn(on.length, '{n} light on', '{n} lights on') : t('All lights are off.') },
          on.length ? h('div', { class: 'rows' }, on.slice(0, 12).map((d) => h('div', { class: 'row' },
            h('div', {}, h('div', { class: 'row-title' }, d.name), h('div', { class: 'row-sub' }, d.room || '')),
            switchBtn(d.name, true, () => homeDo(d, 'off'))))) : null,
          on.length ? h('div', { class: 'actions' }, btn(t('All off'), async () => { for (const d of on) await homeDo(d, 'off'); })) : null);
      },
    },
    scenes: {
      name: () => t('Scenes'), about: () => t('Start a scene with one click'), available: () => true,
      render() {
        const scenes = (store.home && store.home.scenes) || [];
        if (!scenes.length) return null;
        return card({ title: t('Scenes'), sub: tn(scenes.length, '{n} scene', '{n} scenes') },
          h('div', { class: 'room-pills' }, scenes.slice(0, 24).map((d) => h('button', { type: 'button', class: 'scene-pill', onClick: () => homeDo(d, 'activate') }, svg(ICON.scene), d.name))));
      },
    },
    events: {
      name: () => t('Recent events'), about: () => t('Doorbell and camera events'), available: () => true,
      render: () => eventsCard(),
    },
    music: {
      name: () => t('Music (AMC)'), about: () => t('The music library'), available: () => true,
      render() {
        const lib = store.lib;
        return card({ title: t('Music (AMC)'), sub: lib ? t('{albums} albums · {artists} artists', { albums: num(lib.albums), artists: num(lib.artists) }) : t('The music library'),
          head: lib ? pill(lib.scanning ? t('Scanning') : t('Running'), lib.scanning ? 'warn' : 'ok') : pill(t('Off')) },
          lib ? big(num(lib.tracks), t('tracks')) : empty(t('AMC is turned off. Turn it on under Media.')),
          lib ? row(t('Last scanned'), fmtDate(lib.scanned_at)) : null,
          h('div', { class: 'actions' }, lib ? btn(t('Scan now'), scanLibrary) : btn(t('Go to Media'), () => go('media')), lib ? linkBtn(t('Open'), '/library') : null));
      },
    },
    remote: {
      name: () => t('Remote access'), about: () => 'Tailscale', available: () => true,
      render() {
        const ts = store.ts || {};
        return card({ title: t('Remote access'), sub: 'Tailscale', head: pill(onOff(ts.running), ts.running ? 'ok' : '') },
          big(onOff(ts.running)),
          ts.running ? h('div', { class: 'rows' }, row(t('Name'), ts.magic_dns || ts.hostname || '–'), ts.ip ? row('IP', ts.ip) : null)
            : empty(ts.error || t('Only reachable on the home network.')),
          h('div', { class: 'actions' }, btn(t('Settings'), () => go('integrations'))));
      },
    },
    sync: {
      name: () => 'AuraSync', about: () => t('Profiles, continue watching and likes'), available: () => true,
      render() {
        const st = store.state || {};
        return card({ title: 'AuraSync', sub: t('Profiles, continue watching and likes'), head: pill(onOff(st.aurasync_active), st.aurasync_active ? 'ok' : '') },
          big(store.profiles ? num(store.profiles.length) : '–', t('profiles')),
          h('div', { class: 'actions' }, btn(t('See profiles'), () => go('sync'))));
      },
    },
    power: {
      name: () => t('Power price'), about: () => t('Price now, the day in bars, and charging'), available: () => moduleOn('energy'),
      render() {
        if (!moduleOn('energy')) return null;
        const e = store.energy;
        if (!e || !e.zone) return card({ title: t('Power price'), sub: t('Spot price per hour') }, empty(t('Pick your price zone to see the price per hour.')), h('div', { class: 'actions' }, btn(t('Set up'), () => go('power'), 'primary')));
        const charging = (e.chargers || []).filter((c) => c.state === 'charging');
        return card({ title: t('Power price'), sub: (ZONES().find(([z]) => z === e.zone) || [, e.zone])[1] },
          big(e.now ? kr(e.now.nok_per_kwh) : '–', 'kr/kWh'),
          priceBars(e.today, true),
          e.tibber && e.tibber.live_w != null ? row(t('Using now'), Math.round(e.tibber.live_w).toLocaleString(lang) + ' W') : null,
          charging.length ? row(t('Charging'), charging.map((c) => c.name + ' ' + kr(c.power_kw) + ' kW').join(', ')) : null,
          h('div', { class: 'actions' }, btn(t('Open Power'), () => go('power'))));
      },
    },
    weather: {
      name: () => t('Weather'), about: () => t('Yr forecast for your place'), available: () => true,
      render: () => weatherCard(),
    },
    departures: {
      name: () => t('Departures'), about: () => t('Next buses, trams and trains from Entur'), available: () => true,
      render: () => departuresCard(),
    },
    media: {
      name: () => t('Speakers and TVs'), about: () => t('What plays on Sonos and Chromecast'), available: () => true,
      render() {
        const list = ((store.home && store.home.devices) || []).filter((d) => d.kind === 'media' && d.media);
        if (!list.length) return null;
        const playing = list.filter((d) => d.on);
        return card({ title: t('Speakers and TVs'), sub: playing.length ? tn(playing.length, '{n} playing', '{n} playing') : t('Nothing is playing.') },
          h('div', { class: 'rows' }, list.slice(0, 8).map((d) => h('div', { class: 'row' },
            h('div', {}, h('div', { class: 'row-title' }, d.name), h('div', { class: 'row-sub' }, [d.media.title, d.media.artist].filter(Boolean).join(' · ') || homeState(d))),
            d.available ? btn(d.on ? t('Pause') : t('Play'), () => homeDo(d, d.on ? 'off' : 'on'), 'small') : null))));
      },
    },
    films: {
      name: () => t('Films and series'), about: () => 'AuraMediaEngine', available: () => true,
      render() {
        const d = store.mediaHome;
        if (!d) {
          return card({ title: t('Films and series'), sub: 'AuraMediaEngine', head: pill(t('Off')) },
            empty(t('AuraMediaEngine is turned off.')), h('div', { class: 'actions' }, btn(t('Set up'), () => go('library'))));
        }
        const st = d.stats || {};
        const recent = [...(d.recent_movies || []), ...(d.recent_shows || [])]
          .sort((a, b) => String(b.added_at).localeCompare(String(a.added_at))).slice(0, 6);
        return card({ title: t('Films and series'), sub: t('{movies} films · {shows} series', { movies: num(st.movies), shows: num(st.shows) }) },
          recent.length ? h('div', { class: 'poster-strip' }, recent.map((m) => posterFig(m, () => { store.mmLib.view = m.episode_count != null ? 'shows' : 'movies'; store.mmLib.open = m.id; go('library'); }))) : empty(t('Nothing found yet.')),
          h('div', { class: 'rows' },
            row(t('Home videos'), num(st.home_videos)), row(t('Music videos'), num(st.music_videos))),
          h('div', { class: 'actions' }, btn(t('Open library'), () => go('library'))));
      },
    },
    devices: {
      name: () => t('Paired devices'), about: () => t('AuraBox, AuraAmp and other paired devices'), available: () => true,
      render() {
        const list = devices();
        return card({ title: t('Paired devices'), sub: tn(list.length, '{n} device', '{n} devices') },
          list.length ? h('div', { class: 'rows' }, list.slice(0, 10).map((d) => h('div', { class: 'row' },
            h('div', {}, h('div', { class: 'row-title' }, d.name || d.id), h('div', { class: 'row-sub' }, deviceType(d.type)))))) : empty(t('No devices are connected yet.')),
          h('div', { class: 'actions' }, btn(t('See devices'), () => go('devices'))));
      },
    },
  };

  // ---- Weather (Yr) and departures (Entur) -----------------------------------------------

  const WX = [['thunder', '⛈'], ['snow', '🌨'], ['sleet', '🌨'], ['rain', '🌧'], ['fog', '🌫'], ['partlycloudy', '⛅'], ['fair', '🌤'], ['clearsky', '☀️'], ['cloudy', '☁️']];
  const wxIcon = (sym) => { if (!sym) return ''; const night = sym.endsWith('_night'); if (night && sym.startsWith('clearsky')) return '🌙'; return (WX.find(([k]) => sym.includes(k)) || [, '🌡'])[1]; };
  const deg = (v) => (v == null ? '–' : Math.round(v) + '°');
  const hhmm = (s) => new Date(s).toLocaleTimeString(locale(), { hour: '2-digit', minute: '2-digit' });

  function weatherCard() {
    const info = store.info;
    const wx = info && info.weather;
    if (!info || !info.place) return card({ title: t('Weather'), sub: 'Yr' }, empty(info ? t('Pick a place to see the forecast.') : t('Loading …')), info ? h('div', { class: 'actions' }, btn(t('Set up'), () => go('integrations'), 'primary')) : null);
    if (!wx || !wx.now) return card({ title: t('Weather'), sub: info.place }, empty(info.weather_error || t('No answer')));
    const days = (wx.days || []).slice(0, 5);
    return card({ title: t('Weather'), sub: info.place },
      h('div', { class: 'wx-now' }, h('span', { class: 'wx-icon', 'aria-hidden': 'true' }, wxIcon(wx.now.symbol)), big(deg(wx.now.temp)),
        h('div', { class: 'row-sub' }, t('Wind {n} m/s', { n: num(wx.now.wind_ms, 1) }), wx.now.rain_mm ? ' · ' + num(wx.now.rain_mm, 1) + ' mm' : '')),
      h('div', { class: 'wx-hours' }, (wx.hours || []).filter((_, i) => i % 3 === 0).slice(0, 8).map((x) =>
        h('div', {}, h('span', { class: 'row-sub' }, hhmm(x.time)), h('span', { 'aria-hidden': 'true' }, wxIcon(x.symbol)), h('b', {}, deg(x.temp))))),
      days.length ? h('div', { class: 'rows' }, days.map((d) => h('div', { class: 'row' },
        h('span', {}, new Date(d.date + 'T12:00').toLocaleDateString(locale(), { weekday: 'long' })),
        h('span', { class: 'val' }, wxIcon(d.symbol) + ' ' + deg(d.min) + ' / ' + deg(d.max) + (d.rain_mm ? ' · ' + num(d.rain_mm, 1) + ' mm' : ''))))) : null,
      h('div', { class: 'muted', style: 'font-size:11px' }, wx.credit || 'Yr / MET Norway'));
  }

  function departuresCard() {
    const info = store.info;
    const boards = (info && info.departures) || [];
    if (!boards.length) return card({ title: t('Departures'), sub: 'Entur' }, empty(info ? t('Pick the stops you use.') : t('Loading …')), info ? h('div', { class: 'actions' }, btn(t('Set up'), () => go('integrations'), 'primary')) : null);
    const mins = (s) => { const m = Math.round((new Date(s) - Date.now()) / 60000); return m <= 0 ? t('Now') : m < 15 ? t('{n} min', { n: m }) : hhmm(s); };
    return card({ title: t('Departures'), sub: 'Entur' },
      ...boards.map((b) => h('div', {},
        subhead(b.name),
        b.error ? h('span', { class: 'result err' }, b.error) : !b.departures.length ? empty(t('No departures soon.')) :
          h('div', { class: 'rows' }, b.departures.slice(0, 6).map((d) => h('div', { class: 'row' },
            h('div', { class: 'inline' }, h('span', { class: 'line-badge ' + (d.mode || '') }, d.line), h('span', {}, d.to)),
            h('span', { class: 'val' + (d.realtime ? ' live' : '') }, mins(d.time) + (d.platform ? ' · ' + d.platform : ''))))))));
  }

  /** Where the weather is for, and which stops the departure board shows. */
  function infoCard() {
    const info = store.info || {};
    const placeQ = input(info.place || '', null, { placeholder: t('Town or address') });
    const placeOut = h('div', { class: 'rows' });
    const stopQ = input('', null, { placeholder: t('Stop name') });
    const stopOut = h('div', { class: 'rows' });
    const stops = info.stops || [];
    const saveStops = async (list) => { store.info = await api('/api/v1/info/stops', { method: 'PUT', body: { stops: list } }); setSave(t('Saved'), 'ok'); renderPage(); };
    const search = async (q, path, outEl, pick) => {
      outEl.replaceChildren(h('span', { class: 'result' }, t('Searching …')));
      try {
        const d = await api(path + '?q=' + encodeURIComponent(q));
        const list = d.places || d.stops || [];
        outEl.replaceChildren(...(list.length ? list.map((x) => h('div', { class: 'row' }, h('span', {}, x.name), btn(t('Choose'), () => pick(x), 'small'))) : [empty(t('Nothing found.'))]));
      } catch (e) { outEl.replaceChildren(h('span', { class: 'result err' }, e.message)); }
    };
    return card({ title: t('Weather and departures'), sub: 'Yr · Entur', head: info.place ? pill(info.place, 'ok') : pill(t('Not set up')) },
      field(t('Place for the weather'), placeQ),
      h('div', { class: 'actions' }, btn(t('Search'), () => search(placeQ.value.trim(), '/api/v1/info/places/search', placeOut, async (p) => {
        store.info = await api('/api/v1/info/place', { method: 'PUT', body: { place: p.name, lat: p.lat, lon: p.lon } });
        setSave(t('Saved'), 'ok'); renderPage();
      }), 'primary')),
      placeOut,
      subhead(t('Stops on the departure board')),
      stops.length ? h('div', { class: 'rows' }, stops.map((x) => h('div', { class: 'row' }, h('span', {}, x.name),
        btn(t('Remove'), () => saveStops(stops.filter((y) => y.id !== x.id)), 'small danger')))) : empty(t('No stops yet.')),
      field(t('Add a stop'), stopQ),
      h('div', { class: 'actions' }, btn(t('Search'), () => search(stopQ.value.trim(), '/api/v1/info/stops/search', stopOut, (x) => saveStops([...stops.filter((y) => y.id !== x.id), x])), 'primary')),
      stopOut,
      h('div', { class: 'muted', style: 'font-size:11px' }, t('Weather from Yr (MET Norway), public transport from Entur.')));
  }

  /** In edit mode a module gets a drag handle, move buttons and remove; dropping one on another moves it there. */
  function editableModule(id, el, ids) {
    const move = (to) => {
      const list = ids.filter((x) => x !== id);
      list.splice(Math.max(0, Math.min(list.length, to)), 0, id);
      saveDashboard({ ...dash(), modules: list });
    };
    const at = ids.indexOf(id);
    el.classList.add('editing');
    el.draggable = true;
    el.dataset.module = id;
    el.addEventListener('dragstart', (e) => { e.dataTransfer.setData('text/plain', id); e.dataTransfer.effectAllowed = 'move'; el.classList.add('dragging'); });
    el.addEventListener('dragend', () => el.classList.remove('dragging'));
    el.addEventListener('dragover', (e) => { e.preventDefault(); el.classList.add('drop-target'); });
    el.addEventListener('dragleave', () => el.classList.remove('drop-target'));
    el.addEventListener('drop', (e) => {
      e.preventDefault();
      el.classList.remove('drop-target');
      const from = e.dataTransfer.getData('text/plain');
      if (!from || from === id) return;
      const list = ids.filter((x) => x !== from);
      list.splice(list.indexOf(id) + (ids.indexOf(from) < at ? 1 : 0), 0, from);
      saveDashboard({ ...dash(), modules: list });
    });
    const tools = h('div', { class: 'module-tools' },
      h('span', { class: 'drag-handle', title: t('Drag to move'), 'aria-hidden': 'true' }, '⠿'),
      btn('←', () => move(at - 1), 'small'),
      btn('→', () => move(at + 1), 'small'),
      btn(t('Remove'), () => saveDashboard({ ...dash(), modules: ids.filter((x) => x !== id) }), 'small danger'));
    el.prepend(tools);
    return el;
  }

  // Shortcuts: what a button can open or do.
  const SHORTCUT_ACTIONS = () => [
    ['pair', t('Make pairing code')], ['scan', t('Scan music')], ['lights-off', t('Turn off all lights')], ['logs', t('Show logs')],
  ];
  async function runShortcut(sc) {
    if (sc.kind === 'page') return go(sc.target);
    const hm = store.home;
    if (sc.kind === 'scene' || sc.kind === 'device') {
      const d = hm && [...hm.scenes, ...hm.devices].find((x) => x.id === sc.target);
      if (!d) return setSave(t('{name} is not available right now.', { name: sc.label }), 'warn');
      return homeDo(d, sc.kind === 'scene' ? 'activate' : 'toggle');
    }
    switch (sc.target) {
      case 'pair': return newCode();
      case 'scan': return scanLibrary();
      case 'logs': return go('system');
      case 'lights-off': for (const d of homeLights().filter((x) => x.on && x.available)) await homeDo(d, 'off'); return;
    }
  }

  function shortcutsCard() {
    const list = dash().shortcuts || [];
    const editing = !!store.editHome;
    const buttons = list.map((sc) => h('span', { class: 'shortcut' },
      h('button', { type: 'button', class: 'scene-pill', onClick: () => !editing && runShortcut(sc) }, sc.label),
      editing ? btn('×', () => saveDashboard({ ...dash(), modules: dash().modules, shortcuts: list.filter((x) => x.id !== sc.id) }), 'small danger') : null));
    const body = [list.length ? h('div', { class: 'room-pills' }, buttons) : empty(editing ? t('Add your first shortcut below.') : t('No shortcuts yet. Use Edit home screen to add some.'))];
    if (editing) {
      const hm = store.home || { scenes: [], devices: [] };
      const options = {
        page: tabs().map(([id, label]) => [id, t(label)]),
        scene: hm.scenes.map((d) => [d.id, d.name]),
        device: hm.devices.filter((d) => ['light', 'switch', 'fan', 'cover', 'media', 'climate'].includes(d.kind)).map((d) => [d.id, d.name + (d.room ? ' · ' + d.room : '')]),
        action: SHORTCUT_ACTIONS(),
      };
      const kinds = [['page', t('Page')], ['scene', t('Scene')], ['device', t('Device')], ['action', t('Action')]].filter(([k]) => options[k].length);
      let kind = kinds[0][0];
      const label = input('', null, { placeholder: t('Label') });
      const target = h('select');
      const fillTargets = () => {
        target.replaceChildren(...options[kind].map(([v, l]) => h('option', { value: v }, l)));
        label.value = options[kind][0] ? options[kind][0][1].split(' · ')[0] : '';
      };
      const kindSel = select(kinds, kind, (v) => { kind = v; fillTargets(); });
      target.addEventListener('change', () => { const o = options[kind].find(([v]) => v === target.value); if (o) label.value = o[1].split(' · ')[0]; });
      fillTargets();
      body.push(h('div', { class: 'fields' }, field(t('Type'), kindSel), field(t('Opens or runs'), target), field(t('Label'), label)),
        h('div', { class: 'actions' }, btn(t('Add shortcut'), () => {
          const text = label.value.trim();
          if (!text || !target.value) return;
          const id = 's' + Date.now().toString(36);
          saveDashboard({ ...dash(), modules: dash().modules, shortcuts: [...list, { id, label: text.slice(0, 40), kind, target: target.value }] });
        }, 'primary')));
    }
    return card({ title: t('Shortcuts'), sub: editing ? t('Add and remove buttons') : null }, ...body);
  }

  // ---- Power (price, Tibber, chargers) -------------------------------------------

  const ZONES = () => [['NO1', t('NO1 East')], ['NO2', t('NO2 South')], ['NO3', t('NO3 Central')], ['NO4', t('NO4 North')], ['NO5', t('NO5 West')]];
  const kr = (v) => (v == null ? '–' : v.toLocaleString(lang, { minimumFractionDigits: 2, maximumFractionDigits: 2 }));
  async function refreshEnergy() { store.energy = await tryApi('/api/v1/energy'); }
  async function energyPut(path, body, done) {
    try {
      store.energy = await api(path, { method: 'PUT', body });
      if (done) setSave(done, 'ok');
    } catch (e) { handleError(e, t('Could not save')); }
    renderPage();
  }

  /** Hourly price bars: today and tomorrow, the current hour marked, the cheapest third in green. */
  function priceBars(points, compact) {
    const hours = [];
    for (const p of points) {
      const start = new Date(p.start);
      const key = start.toISOString().slice(0, 13);
      const last = hours[hours.length - 1];
      if (last && last.key === key) { last.sum += p.nok_per_kwh; last.n++; } else hours.push({ key, start, sum: p.nok_per_kwh, n: 1 });
    }
    if (!hours.length) return null;
    const vals = hours.map((x) => x.sum / x.n);
    const max = Math.max(...vals, 0.01);
    const cheap = [...vals].sort((a, b) => a - b)[Math.floor(vals.length / 3)];
    const now = Date.now();
    return h('div', { class: 'price-bars' + (compact ? ' compact' : ''), role: 'img', 'aria-label': t('Price per hour') },
      hours.map((x, i) => {
        const v = vals[i];
        const isNow = now >= x.start.getTime() && now < x.start.getTime() + 3600e3;
        return h('div', { class: 'bar' + (isNow ? ' now' : v <= cheap ? ' cheap' : ''), style: 'height:' + Math.max(4, Math.round(v / max * 100)) + '%',
          title: x.start.toLocaleTimeString(lang, { hour: '2-digit', minute: '2-digit' }) + ' · ' + kr(v) + ' kr' });
      }));
  }

  function chargerCard(ch) {
    const sm = ch.smart || {};
    const state = { disconnected: t('No car'), waiting: t('Car connected'), charging: t('Charging'), paused: t('Paused'), completed: t('Done'), error: t('Error') }[ch.state] || t('Unknown');
    const hours = select([...Array(12)].map((_, i) => [String(i + 1), tn(i + 1, '{n} hour', '{n} hours')]), String(sm.hours || 4));
    const ready = select([...Array(24)].map((_, i) => [String(i), String(i).padStart(2, '0') + ':00']), String(sm.ready_by ?? 7));
    const saveSmart = (enabled) => api('/api/v1/energy/chargers/' + encodeURIComponent(ch.id) + '/smart', { method: 'PUT',
      body: { enabled, hours: Number(hours.value), ready_by: Number(ready.value) } }).then(async () => { setSave(t('Saved'), 'ok'); await refreshEnergy(); renderPage(); }, (e) => handleError(e, t('Could not save')));
    hours.addEventListener('change', () => sm.enabled && saveSmart(true));
    ready.addEventListener('change', () => sm.enabled && saveSmart(true));
    const chosen = (sm.hours_chosen || []).map((x) => new Date(x).toLocaleTimeString(lang, { hour: '2-digit', minute: '2-digit' })).join(', ');
    return card({ title: ch.name, sub: ch.provider + ' · ' + state, head: pill(ch.online ? (ch.state === 'charging' ? kr(ch.power_kw) + ' kW' : t('Online')) : t('Offline'), ch.state === 'charging' ? 'ok' : '') },
      h('div', { class: 'actions' },
        btn(t('Start charging'), () => api('/api/v1/energy/chargers/' + encodeURIComponent(ch.id) + '/action', { method: 'POST', body: { action: 'start' } }).then(async () => { await refreshEnergy(); renderPage(); }), 'small primary'),
        btn(t('Stop charging'), () => api('/api/v1/energy/chargers/' + encodeURIComponent(ch.id) + '/action', { method: 'POST', body: { action: 'stop' } }).then(async () => { await refreshEnergy(); renderPage(); }), 'small')),
      subhead(t('Smart charging')),
      sw(t('Charge in the cheapest hours'), !!sm.enabled, (on) => saveSmart(on), t('AuraCore pauses and resumes the charger itself while a car is plugged in.')),
      h('div', { class: 'fields' }, field(t('Hours needed'), hours), field(t('Ready by'), ready)),
      sm.enabled && chosen ? h('div', { class: 'muted', style: 'font-size:13px' }, t('Charges at {hours}.', { hours: chosen }) + (sm.charge_now ? ' ' + t('Charging now.') : '')) : null);
  }

  // ---- Pages -----------------------------------------------------------------

  // ---- AuraMediaEngine ------------------------------------------------------

  store.mmLib = { view: 'movies', q: '', items: null, total: 0, open: null, detail: null, plan: null, chosen: null };
  const MM_KINDS = () => [['auto', t('Work it out')], ['movies', t('Films')], ['series', t('Series')], ['home', t('Home videos')], ['music_videos', t('Music videos')]];
  const MM_LANGS = [['nb-NO', 'Norsk bokmål'], ['nn-NO', 'Norsk nynorsk'], ['en-US', 'English'], ['sv-SE', 'Svenska'], ['da-DK', 'Dansk'], ['de-DE', 'Deutsch'],
    ['fr-FR', 'Français'], ['es-ES', 'Español'], ['pt-PT', 'Português'], ['nl-NL', 'Nederlands'], ['pl-PL', 'Polski'], ['uk-UA', 'Українська'], ['ja-JP', '日本語']];
  const fmtSize = (b) => { const u = 'B KB MB GB TB'.split(' '); let i = 0; b = Number(b || 0); while (b >= 1024 && i < u.length - 1) { b /= 1024; i++; } return num(b, i > 2 ? 1 : 0) + ' ' + u[i]; };
  const fmtDur = (ms) => { if (!ms) return ''; const m = Math.round(ms / 60000); return m >= 60 ? t('{h} h {m} min', { h: Math.floor(m / 60), m: m % 60 }) : t('{m} min', { m }); };

  // What the page shows from the status: the page is drawn again only when this changes.
  const mmSig = (st) => st ? JSON.stringify([st.enabled, st.scanning, st.scanned_at, st.error, st.stats, st.tmdb.working, st.tmdb.error, st.tmdb.active, st.folders]) : '';
  async function refreshMM(lib) {
    const d = await tryApi('/api/v1/media/admin');
    if (store.needLogin) return showLogin();
    const was = store.mm && store.mm.status;
    store.mm = d;
    const st = d && d.status;
    // A finished scan or TMDB lookup brings new films: load the library again.
    const changed = was && st && (was.scanned_at !== st.scanned_at || (was.tmdb.working && !st.tmdb.working));
    if ((lib || changed) && st && st.enabled) await loadMMLib();
    const differs = lib || !was || mmSig(was) !== mmSig(st);
    if (differs && (store.tab === 'library' || store.tab === 'media') && !busyUI()) renderPage();
    // While AuraCore scans or fetches posters, follow along every two seconds.
    clearTimeout(store.mmPoll);
    if ((store.tab === 'library' || store.tab === 'media') && st && st.enabled && (st.scanning || st.tmdb.working || !st.scanned_at)) store.mmPoll = setTimeout(() => refreshMM(false), 2000);
  }
  /** Saves media settings and draws the page once. Turning the module on or changing folders starts a scan,
   *  which refreshMM follows; other settings need nothing more. */
  async function mmConfig(body) {
    setSave(t('Saving …'));
    const rescan = 'enabled' in body || 'folders' in body;
    try {
      store.mm = await api('/api/v1/media/config', { method: 'PUT', body });
      setSave(t('Saved'), 'ok');
      if (rescan && store.mm.status.enabled) await loadMMLib();
    } catch (e) { handleError(e, t('Could not save')); }
    renderPage();
    if (rescan) setTimeout(() => refreshMM(false), 1500);
  }
  async function loadMMLib() {
    const L = store.mmLib;
    const path = L.q.length >= 2 ? '/api/v1/media/search?q=' + encodeURIComponent(L.q)
      : { movies: '/api/v1/media/movies?limit=500', shows: '/api/v1/media/shows?limit=500', home: '/api/v1/media/home-videos?limit=500',
        music: '/api/v1/media/music-videos?limit=500', unsorted: '/api/v1/media/unsorted?limit=500' }[L.view];
    try {
      const d = await api(path);
      if (L.q.length >= 2) { L.items = [...(d.movies || []), ...(d.shows || []), ...(d.clips || [])]; L.total = L.items.length; } else { L.items = d.items || []; L.total = d.total || 0; }
      if (L.open) await openMM(L.open, true);
    } catch (e) { if (e instanceof LoginNeeded) showLogin(); else { L.items = []; L.error = e.message; } }
  }
  async function openMM(id, quiet) {
    const L = store.mmLib;
    L.open = id;
    const item = (L.items || []).find((x) => x.id === id) || (L.recent || []).find((x) => x.id === id);
    try {
      if (item && item.episode_count != null) L.detail = { type: 'show', ...(await api('/api/v1/media/shows/' + id)) };
      else if (item && item.versions != null) L.detail = { type: 'movie', ...(await api('/api/v1/media/movies/' + id)) };
      else if (item) L.detail = { type: 'clip', ...item };
      else { L.open = null; L.detail = null; }
    } catch (e) { L.open = null; L.detail = null; if (!quiet) handleError(e, t('Error')); }
    showMMDetail();
  }
  function posterFig(m, onClick) {
    const sub = [m.year, m.episode_count != null ? tn(m.episode_count, '{n} episode', '{n} episodes') : m.quality].filter(Boolean).join(' · ');
    return h('button', { type: 'button', class: 'poster', onClick },
      m.poster_url ? h('img', { src: m.poster_url, alt: '', loading: 'lazy' }) : h('div', { class: 'noposter' }, (m.title || '?').slice(0, 1)),
      h('span', { class: 'poster-title' }, m.title || '–'), sub ? h('span', { class: 'poster-sub' }, sub) : null);
  }
  function fixForm(f) {
    const g = f.guess || {};
    const kind = select([['movie', t('Film')], ['episode', t('Episode')], ['home', t('Home video')], ['music_video', t('Music video')], ['extra', t('Extra material')], ['other', t('Unsorted')]], g.kind);
    const title = input(g.title), year = input(g.year || '', null, { type: 'number', min: 1880, max: 2100 }), tmdb = input(g.tmdb_id || '', null, { type: 'number', placeholder: t('Optional') });
    const show = input(g.show), season = input(g.season ?? 1, null, { type: 'number', min: 0, max: 99 }), episode = input(g.episode || 1, null, { type: 'number', min: 1, max: 999 });
    const artist = input(g.artist);
    const wrap = h('div', { class: 'fix' });
    const draw = () => {
      const k = kind.value;
      wrap.replaceChildren(
        h('div', { class: 'fields' }, field(t('What is it?'), kind),
          k === 'episode' ? field(t('Series'), show) : null,
          k === 'episode' ? field(t('Season'), season) : null,
          k === 'episode' ? field(t('Episode'), episode) : null,
          k === 'music_video' ? field(t('Artist'), artist) : null,
          field(k === 'episode' ? t('Episode name') : t('Title'), title),
          k === 'movie' ? field(t('Year'), year) : null,
          k === 'movie' ? field(t('TMDB id'), tmdb, t('The number in the film\'s address on themoviedb.org.')) : null),
        h('div', { class: 'actions' },
          btn(t('Save'), async () => {
            await api('/api/v1/media/files/' + f.id, { method: 'PUT', body: { kind: k, title: title.value.trim(), year: Number(year.value) || 0, tmdb_id: Number(tmdb.value) || 0,
              show: show.value.trim(), season: Number(season.value) || 0, episode: Number(episode.value) || 0, artist: artist.value.trim() } });
            setSave(t('Saved'), 'ok');
            store.mmLib.open = null; store.mmLib.detail = null;
            setTimeout(() => refreshMM(true), 800);
          }, 'primary'),
          f.corrected ? btn(t('Use the file name again'), async () => { await api('/api/v1/media/files/' + f.id + '/correction', { method: 'DELETE' }); setTimeout(() => refreshMM(true), 800); }) : null));
    };
    kind.addEventListener('change', draw);
    draw();
    return wrap;
  }
  function fileBlock(f, label) {
    const tech = [f.quality, f.width ? f.width + '×' + f.height : '', fmtDur(f.duration_ms), (f.container || '').toUpperCase(), fmtSize(f.size)].filter(Boolean).join(' · ');
    const subs = (f.subtitles || []).map((s) => [s.lang ? s.lang.toUpperCase() : '?', s.forced ? t('forced') : '', s.sdh ? 'SDH' : ''].filter(Boolean).join(' '));
    const emb = (f.embedded_subtitles || []).map((s) => (s.lang || '?').toUpperCase());
    const fixBox = h('div', {});
    return h('div', { class: 'mm-file' },
      h('div', { class: 'row-title' }, label || f.title || '–'),
      h('div', { class: 'row-sub' }, tech),
      f.rel ? h('div', { class: 'row-sub mono' }, f.rel) : null,
      subs.length || emb.length ? h('div', { class: 'row-sub' }, t('Subtitles') + ': ' + [...subs, ...emb.map((x) => x + ' (' + t('built in') + ')')].join(', ')) : null,
      h('div', { class: 'actions' },
        h('a', { class: 'btn small', href: f.stream_url, target: '_blank', rel: 'noopener' }, t('Play')),
        f.guess ? btn(t('Fix'), () => { fixBox.replaceChildren(fixBox.childElementCount ? '' : fixForm(f)); }, 'small') : null,
        f.corrected ? pill(t('Corrected'), 'ok') : null),
      fixBox);
  }
  /** The film, series or video panel over the page (Escape or the backdrop closes it). */
  function showMMDetail() {
    const old = document.getElementById('mm-overlay');
    const d = store.mmLib.detail;
    if (!d) { if (old) old.remove(); return; }
    const closeIt = () => { store.mmLib.open = null; store.mmLib.detail = null; showMMDetail(); };
    const facts = [d.year, d.runtime ? fmtDur(d.runtime * 60000) : '', (d.genres || []).join(', '), d.rating ? '★ ' + num(d.rating, 1) : '',
      d.season_count ? tn(d.season_count, '{n} season', '{n} seasons') : ''].filter(Boolean).join(' · ');
    let body = [];
    if (d.type === 'movie') body = [...(d.files || []).map((f, i) => fileBlock(f, (d.files.length > 1 ? t('Version {n}', { n: i + 1 }) + ' · ' : '') + (f.edition || f.quality || t('Film')))),
      ...(d.extras && d.extras.length ? [subhead(t('Extra material')), ...d.extras.map((f) => fileBlock(f))] : [])];
    if (d.type === 'show') body = (d.seasons || []).map((s) => h('details', { class: 'mm-season', open: d.seasons.length === 1 ? '' : null },
      h('summary', {}, (s.number === 0 ? t('Specials') : t('Season {n}', { n: s.number })) + ' · ' + tn(s.episodes.length, '{n} episode', '{n} episodes')),
      ...s.episodes.map((e) => fileBlock(e, 'E' + String(e.episode).padStart(2, '0') + (e.episode_end ? '–E' + String(e.episode_end).padStart(2, '0') : '') + (e.title ? ' · ' + e.title : '')))));
    if (d.type === 'clip') body = [fileBlock(d, [d.artist, d.title].filter(Boolean).join(' – '))];
    const panel = h('div', { class: 'mm-panel', role: 'dialog', 'aria-modal': 'true', 'aria-label': d.title || t('Video'), tabindex: '-1' },
      h('div', { class: 'mm-hero' + (d.backdrop_url ? ' has-backdrop' : '') },
        d.backdrop_url ? h('img', { class: 'mm-backdrop', src: d.backdrop_url, alt: '' }) : null,
        h('button', { type: 'button', class: 'icon-btn mm-close', 'aria-label': t('Close'), onClick: closeIt }, svg('M6 6l12 12M18 6L6 18')),
        h('div', { class: 'mm-head' },
          d.poster_url ? h('img', { class: 'mm-poster', src: d.poster_url, alt: '' }) : null,
          h('div', { class: 'mm-text' },
            h('div', { class: 'mm-kind' }, d.type === 'show' ? t('Series') : d.type === 'movie' ? t('Film') : t('Video')),
            h('h2', {}, d.title || '–'),
            facts ? h('div', { class: 'mm-facts' }, facts) : null,
            d.tagline ? h('p', { class: 'mm-tagline' }, d.tagline) : null))),
      h('div', { class: 'mm-body' },
        d.overview ? h('p', { class: 'mm-overview' }, d.overview) : null,
        d.cast && d.cast.length ? h('div', { class: 'row-sub' }, t('Cast') + ': ' + d.cast.join(', ')) : null,
        !d.tmdb_id && (d.type === 'movie' || d.type === 'show') && store.mm && store.mm.status.tmdb.active ? h('p', { class: 'note' }, t('Not matched on TMDB.')) : null,
        ...body));
    const overlay = h('div', { class: 'mm-overlay', id: 'mm-overlay' }, panel);
    overlay.addEventListener('click', (ev) => { if (ev.target === overlay) closeIt(); });
    overlay.addEventListener('keydown', (ev) => { if (ev.key === 'Escape') closeIt(); });
    if (old) old.replaceWith(overlay); else document.body.append(overlay);
    panel.focus();
  }
  function mmSettings(st, s) {
    const folders = st.folders || [];
    const setFolders = (list) => mmConfig({ folders: list.map((f) => ({ path: f.path, kind: f.kind })) });
    const newPath = input('', null, { placeholder: '/Volumes/Media/Filmer' }), newKind = select(MM_KINDS(), 'auto');
    const tm = st.tmdb;
    return [
      card({ title: 'AuraMediaEngine', sub: t('Films, series, home videos and music videos from your own folders'), head: pill(onOff(st.enabled), st.enabled ? 'ok' : '') },
        sw(t('AuraMediaEngine on'), st.enabled, (on) => mmConfig({ enabled: on })),
        st.enabled ? h('div', { class: 'rows' },
          row(t('Films'), num(s.movies)), row(t('Series'), t('{shows} · {episodes} episodes', { shows: num(s.shows), episodes: num(s.episodes) })),
          row(t('Home videos'), num(s.home_videos)), row(t('Music videos'), num(s.music_videos)), row(t('Unsorted'), num(s.unsorted)),
          row(t('Size'), fmtSize(s.bytes)), row(t('Last scanned'), st.scanning ? t('Scanning') : fmtDate(st.scanned_at))) : empty(t('Point AuraCore at the folders with your videos. It works out what each file is and sorts it by itself.')),
        st.enabled ? h('div', { class: 'actions' }, btn(t('Scan now'), async () => { store.mm = await api('/api/v1/media/scan', { method: 'POST' }); setSave(t('Scanning'), 'ok'); setTimeout(() => refreshMM(true), 800); })) : null),

      card({ title: t('Media folders'), sub: t('AuraCore reads every folder below these') },
        folders.length ? h('div', { class: 'rows' }, folders.map((f, i) => h('div', { class: 'folder-row' },
          h('div', { class: 'folder-path' }, h('div', { class: 'mono' }, f.path), f.error ? h('div', { class: 'row-sub err' }, f.error) : null),
          select(MM_KINDS(), f.kind, (k) => setFolders(folders.map((x, j) => (j === i ? { ...x, kind: k } : x)))),
          btn(t('Remove'), () => setFolders(folders.filter((_, j) => j !== i)), 'small')))) : empty(t('No folders yet.')),
        h('div', { class: 'inline' }, field(t('Folder'), h('div', { class: 'path-input' }, newPath,
          btn(t('Browse …'), () => folderPicker(newPath.value.trim(), (p) => { newPath.value = p; newPath.dataset.touched = '1'; }), 'small'))), field(t('Contains'), newKind),
          btn(t('Add'), () => { if (newPath.value.trim()) setFolders([...folders, { path: newPath.value.trim(), kind: newKind.value }]); }, 'primary')),
        h('p', { class: 'help' }, t('"Work it out" sorts each file by its name and folder. Pick a kind when a folder only holds one kind of video.'))),

      card({ title: 'TMDB', sub: t('Posters, descriptions and episode names'), head: pill(tm.active ? (tm.working ? t('Fetching') : t('On')) : t('Off'), tm.active ? 'ok' : '') },
        tm.builtin ? h('p', { class: 'help' }, tm.key_set ? t('Uses your own key.') : t('Ready to use: AuraCore has AuraSystems\' TMDB key built in.')) : null,
        field(t('Language'), select(MM_LANGS, tm.language, (v) => mmConfig({ language: v }))),
        tm.active ? h('div', { class: 'rows' }, row(t('Matched'), num(tm.matched)), row(t('Not found'), num(tm.missing))) : null,
        tm.error ? h('p', { class: 'error' }, tm.error) : null,
        h('details', { class: 'more', open: !tm.builtin && !tm.key_set ? '' : null },
          h('summary', {}, tm.builtin ? t('Use your own TMDB key') : t('Add a TMDB key')),
          secret(t('TMDB API key'), tm.key_set, (v) => mmConfig({ tmdb_key: v })),
          h('ol', { class: 'steps' },
            h('li', {}, t('Make a free account on themoviedb.org.')),
            h('li', {}, t('Under Settings → API, ask for a key (personal use).')),
            h('li', {}, t('Paste the API key or the read access token here.'))),
          tm.key_set ? h('div', { class: 'actions' }, btn(t('Remove key'), () => mmConfig({ tmdb_key: '' }), 'small')) : null),
        h('p', { class: 'help' }, t('Only titles and years are sent to TMDB. Without a key, AuraCore uses the file names and any poster.jpg and .nfo files.')),
        h('div', { class: 'tmdb-credit' }, h('span', { class: 'tmdb-badge' }, 'TMDB'), h('span', {}, 'This product uses the TMDB API but is not endorsed or certified by TMDB.'))),
    ];
  }
  function tidyCard(st) {
    const L = store.mmLib, plan = L.plan;
    const rel = (p) => (st.organize.root && p.startsWith(st.organize.root + '/') ? p.slice(st.organize.root.length + 1) : p);
    const hist = (store.mm.history || []).slice(0, 5);
    const preview = async () => {
      const d = await api('/api/v1/media/tidy');
      L.plan = d.moves; L.chosen = new Set(d.moves.filter((m) => !m.problem).map((m) => m.id));
      renderPage();
    };
    const doMove = async () => {
      const ids = [...L.chosen];
      if (!ids.length) return;
      if (!confirm(tn(ids.length, 'Move {n} file now? You can undo it afterwards.', 'Move {n} files now? You can undo it afterwards.'))) return;
      const b = await api('/api/v1/media/tidy', { method: 'POST', body: { ids } });
      setSave(tn(b.moves.length, '{n} file moved', '{n} files moved') + (b.failed && b.failed.length ? ' · ' + tn(b.failed.length, '{n} failed', '{n} failed') : ''), b.failed && b.failed.length ? 'warn' : 'ok');
      L.plan = null;
      setTimeout(() => refreshMM(true), 800);
    };
    const kindName = { movie: t('Film'), episode: t('Episode'), home: t('Home video'), music_video: t('Music video'), extra: t('Extra material') };
    return card({ title: t('Tidy my files'), sub: t('Sort the files into folders by what they are'), cls: 'wide tidy-card', head: pill(onOff(st.organize.enabled), st.organize.enabled ? 'ok' : '') },
      sw(t('Let AuraCore tidy the files'), st.organize.enabled, (on) => mmConfig({ organize: { enabled: on, root: st.organize.custom || '' } }),
        t('Nothing is moved until you have seen the list and said yes. Every tidy-up can be undone.')),
      st.organize.enabled ? field(t('Tidy into this folder'), pathInput(st.organize.root, (v) => mmConfig({ organize: { enabled: true, root: v } }), '/Volumes/Media'),
        t('Gets the folders Movies, Series, Home Videos and Music Videos. It must be on the same disk as the files.')) : null,
      st.organize.enabled && !plan ? h('div', { class: 'actions' }, btn(t('Show what would be moved'), preview, 'primary')) : null,
      plan ? (plan.length ? h('div', { class: 'tidy-list' }, plan.map((m) => {
        const cb = h('input', { type: 'checkbox', disabled: m.problem ? '' : null, checked: L.chosen.has(m.id) ? '' : null });
        cb.addEventListener('change', () => { cb.checked ? L.chosen.add(m.id) : L.chosen.delete(m.id); });
        return h('label', { class: 'tidy-row' + (m.problem ? ' bad' : '') }, cb,
          h('div', {}, h('div', { class: 'row-sub mono' }, rel(m.from)), h('div', { class: 'mono' }, '→ ' + rel(m.to)),
            h('div', { class: 'row-sub' }, [kindName[m.kind], m.sidecars && m.sidecars.length ? tn(m.sidecars.length, '+ {n} file with it', '+ {n} files with it') : '', m.problem ? t(m.problem) : ''].filter(Boolean).join(' · '))));
      })) : empty(t('Everything is already in place.'))) : null,
      plan ? h('div', { class: 'actions' }, plan.length ? btn(t('Move the chosen files'), doMove, 'primary') : null, btn(t('Cancel'), () => { L.plan = null; renderPage(); })) : null,
      hist.length ? subhead(t('Earlier tidy-ups')) : null,
      hist.length ? h('div', { class: 'rows' }, hist.map((b) => h('div', { class: 'row' },
        h('span', {}, fmtDate(b.at) + ' · ' + tn(b.moves.length, '{n} file', '{n} files') + (b.undone ? ' · ' + t('undone') : '')),
        b.undone ? null : btn(t('Undo'), async () => {
          if (!confirm(t('Move these files back where they were?'))) return;
          await api('/api/v1/media/tidy/undo', { method: 'POST', body: { id: b.id } });
          setSave(t('Moved back'), 'ok');
          setTimeout(() => refreshMM(true), 800);
        }, 'small')))) : null);
  }

  // ---- Backup and restore -----------------------------------------------------

  async function backupPut(body) {
    setSave(t('Saving …'));
    try { store.backup = await api('/api/v1/backup', { method: 'PUT', body }); setSave(t('Saved'), 'ok'); } catch (e) { handleError(e, t('Could not save')); }
    renderPage();
  }
  /** Fetches a file with POST and hands it to the browser as a download. */
  async function downloadPost(path, body) {
    const res = await fetch(path, { method: 'POST', credentials: 'same-origin', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) });
    if (res.status === 401) throw new LoginNeeded();
    if (!res.ok) { const d = await res.json().catch(() => ({})); throw new Error(d.error || 'HTTP ' + res.status); }
    const name = (/filename="([^"]+)"/.exec(res.headers.get('Content-Disposition') || '') || [])[1] || 'AuraCore.aurabackup';
    const url = URL.createObjectURL(await res.blob());
    const a = h('a', { href: url, download: name });
    document.body.append(a); a.click(); a.remove();
    setTimeout(() => URL.revokeObjectURL(url), 10000);
  }
  function backupCard() {
    const b = store.backup;
    if (!b) return card({ title: t('Backup') }, empty(t('Loading …')));
    const pw = input('', null, { type: 'password', placeholder: b.password_set ? t('Saved – type to replace') : t('At least 8 characters') });
    const pw2 = input('', null, { type: 'password', placeholder: t('Repeat password') });
    const savePw = async () => {
      if (pw.value.length < 8) return setSave(t('The password needs at least 8 characters.'), 'err');
      if (pw.value !== pw2.value) return setSave(t('The passwords are not the same.'), 'err');
      await backupPut({ password: pw.value });
    };
    const files = b.files || [];
    return card({ title: t('Backup'), sub: t('Settings, devices, profiles, history and pairings in one file'), head: pill(b.auto ? t('Every night') : t('Off'), b.auto ? 'ok' : '') },
      h('p', { class: 'help' }, t('Use the file to move AuraCore to a new machine, or to get everything back after a reinstall or a crash. Media files themselves are not in it.')),
      subhead(t('Backup password')),
      h('div', { class: 'fields' }, field(t('Password'), pw), field(t('Repeat password'), pw2)),
      h('div', { class: 'actions' }, btn(b.password_set ? t('Change password') : t('Save password'), savePw)),
      h('p', { class: 'help' }, t('Write the password down somewhere safe. Without it, nobody can open the backup – not even you.')),
      sw(t('Back up every night'), b.auto, (on) => backupPut({ auto: on }), b.password_set ? null : t('Save a backup password first.')),
      h('div', { class: 'fields' },
        field(t('Backup folder'), pathInput(b.dir, (v) => backupPut({ dir: v }), b.default_dir), t('Pick another disk or a NAS, so a disk failure does not take the backups with it.')),
        field(t('Keep'), select([[7, '7'], [14, '14'], [30, '30'], [90, '90']].map(([v, l]) => [String(v), tn(Number(l), '{n} backup', '{n} backups')]), String(b.keep), (v) => backupPut({ keep: Number(v) })))),
      b.last_error ? h('p', { class: 'error' }, t('The last backup failed: {error}', { error: b.last_error })) : null,
      h('div', { class: 'actions' },
        btn(t('Back up now'), async () => {
          store.backup = await api('/api/v1/backup/now', { method: 'POST' });
          setSave(t('Backup saved'), 'ok'); renderPage();
        }, 'primary'),
        btn(t('Download a backup'), async () => { await downloadPost('/api/v1/backup/download', { password: '' }); setSave(t('Backup downloaded'), 'ok'); })),
      files.length ? subhead(t('Saved backups')) : null,
      files.length ? h('div', { class: 'rows' }, files.slice(0, 8).map((f) => h('div', { class: 'row' },
        h('div', {}, h('div', { class: 'row-title' }, fmtDate(f.at)), h('div', { class: 'row-sub' }, fmtSize(f.size))),
        h('a', { class: 'btn small', href: '/api/v1/backup/files/' + encodeURIComponent(f.name), download: f.name }, t('Download'))))) : null);
  }
  function restoreCard() {
    const R = store.restore || (store.restore = {});
    const err = h('p', { class: 'error', role: 'alert' }, R.error || '');
    if (R.restarting) return card({ title: t('Restore') }, h('div', { class: 'spinner' }), empty(t('AuraCore restarts with the backup. This takes a few seconds.')));
    if (!R.info) {
      const file = h('input', { type: 'file', accept: '.aurabackup' }), pw = input('', null, { type: 'password' });
      return card({ title: t('Restore'), sub: t('Bring back settings from a backup file') },
        field(t('Backup file'), file), field(t('Backup password'), pw), err,
        h('div', { class: 'actions' }, btn(t('Open backup'), async () => {
          const f = file.files[0];
          if (!f) return;
          const res = await fetch('/api/v1/restore/inspect', { method: 'POST', credentials: 'same-origin', headers: { 'X-Backup-Password': pw.value, 'Content-Type': 'application/octet-stream' }, body: f });
          const d = await res.json().catch(() => ({}));
          if (res.status === 401) return showLogin();
          if (!res.ok) { R.error = d.error || 'HTTP ' + res.status; renderPage(); return; }
          Object.assign(R, { info: d, password: pw.value, error: '' });
          renderPage();
        })));
    }
    const m = R.info.manifest, inputs = (R.info.paths || []).map((p) => ({ p, el: input(p.path) }));
    return card({ title: t('Restore {name}', { name: m.server_name || 'AuraCore' }), cls: 'wide' },
      h('div', { class: 'rows' }, row(t('Made'), fmtDate(m.created)), row(t('Version'), m.version || '–'), row(t('Paired devices'), num(m.devices)), row(t('Profiles'), num(m.profiles))),
      inputs.length ? subhead(t('Folders on this machine')) : null,
      ...inputs.map(({ p, el }) => field(t(p.label), h('div', { class: 'path-input' }, el,
        btn(t('Browse …'), () => folderPicker(el.value.trim(), (v) => { el.value = v; }), 'small')), p.exists ? null : t('Not found on this machine.'))),
      h('p', { class: 'note' }, t('Everything AuraCore has now is replaced by the backup. The current files are kept in a before-restore folder.')),
      R.info.bridge && !R.info.same_server ? h('p', { class: 'note' }, t('Turn off AuraCore on the old machine first, so the Matter bridge does not show up twice in Google Home and Apple Home.')) : null,
      err,
      h('div', { class: 'actions' },
        btn(t('Restore and restart'), async () => {
          if (!confirm(t('Replace everything with the backup and restart AuraCore?'))) return;
          await api('/api/v1/restore/apply', { method: 'POST', body: { password: R.password, paths: Object.fromEntries(inputs.map(({ p, el }) => [p.key, el.value.trim()])) } });
          R.restarting = true; renderPage();
          const started = Date.now();
          const poll = async () => {
            try { const r = await fetch('/api/v1/state', { cache: 'no-store' }); if (r.ok && Date.now() - started > 3000) { location.reload(); return; } } catch { /* restarting */ }
            setTimeout(poll, 1500);
          };
          setTimeout(poll, 2500);
        }, 'primary'),
        btn(t('Cancel'), () => { store.restore = {}; renderPage(); })));
  }

  // ---- Smart home page: grouped controls ---------------------------------------

  const roomOf = (d) => (store.room ? '' : d.room || '');
  /** One light: switch, name, level and (if dimmable) a slider. */
  function lightRow(d) {
    const slider = d.dimmable && d.available ? h('input', { type: 'range', class: 'dim', min: 1, max: 100, step: 1, value: d.on ? d.brightness ?? 100 : 0, 'aria-label': t('Brightness') + ' – ' + d.name }) : null;
    if (slider) slider.addEventListener('change', () => homeDo(d, Number(slider.value) > 0 ? 'brightness' : 'off', Number(slider.value)));
    return h('div', { class: 'ctl-row' + (d.available ? '' : ' unavailable') + (store.homeBusy[d.id] ? ' busy' : '') },
      d.available ? switchBtn(d.name, d.on, () => homeDo(d, 'toggle')) : h('span', { class: 'ctl-icon' }, svg(ICON.light)),
      h('div', { class: 'ctl-name' }, h('span', {}, d.name), roomOf(d) ? h('small', {}, roomOf(d)) : null),
      h('span', { class: 'ctl-val' }, !d.available ? t('Unavailable') : d.on ? (d.brightness != null ? d.brightness + '%' : t('On')) : t('Off')),
      slider || h('span'));
  }
  function lightingCard(lights) {
    if (!lights.length) return null;
    const on = lights.filter((d) => d.on && d.available);
    return card({ title: t('Lighting'), sub: tn(on.length, '{n} light on', '{n} lights on'),
      menu: [[t('Turn on all'), () => setLights(lights.filter((d) => d.available), 100)], [t('Turn off all'), () => setLights(lights.filter((d) => d.available), 0)]] },
      h('div', { class: 'ctl-list' }, lights.map(lightRow)));
  }

  /** A dial for a thermostat or heat pump: the arc shows the target between 10 and 30 °C. */
  function gauge(value, target) {
    const min = 10, max = 30, r = 78, cx = 100, cy = 100;
    const pt = (v) => {
      const a = (135 + 270 * (Math.min(max, Math.max(min, v)) - min) / (max - min)) * Math.PI / 180;
      return [cx + r * Math.cos(a), cy + r * Math.sin(a)];
    };
    const arc = (v) => { const [x0, y0] = pt(min), [x1, y1] = pt(v); const large = (270 * (v - min) / (max - min)) > 180 ? 1 : 0; return `M${x0} ${y0} A${r} ${r} 0 ${large} 1 ${x1} ${y1}`; };
    const ns = 'http://www.w3.org/2000/svg';
    const el = (tag, attrs) => { const e = document.createElementNS(ns, tag); for (const [k, v] of Object.entries(attrs)) e.setAttribute(k, v); return e; };
    const g = el('svg', { viewBox: '0 0 200 170', class: 'gauge', 'aria-hidden': 'true' });
    g.append(el('path', { d: arc(max), class: 'gauge-track' }));
    const v = target ?? value;
    if (v != null) {
      g.append(el('path', { d: arc(Math.max(min + 0.01, v)), class: 'gauge-fill' }));
      const [kx, ky] = pt(v);
      g.append(el('circle', { cx: kx, cy: ky, r: 9, class: 'gauge-knob' }));
    }
    return g;
  }
  function climateCard(list) {
    if (!list.length) return null;
    const d = list.find((x) => x.id === store.climatePick) || list[0];
    const wx = store.info && store.info.weather && store.info.weather.now;
    const step = d.modes ? 1 : 0.5;
    const shown = d.target ?? d.value;
    const others = list.filter((x) => x !== d);
    return card({ title: t('Climate'), sub: d.name + (roomOf(d) ? ' · ' + roomOf(d) : ''), head: d.available ? null : pill(t('Unavailable'), 'err') },
      h('div', { class: 'climate' },
        h('div', { class: 'gauge-wrap' }, gauge(d.value, d.target),
          h('div', { class: 'gauge-num' }, h('b', {}, shown != null ? num(shown, step < 1 ? 1 : 0) : '–'), h('sup', {}, '°C'))),
        d.available && d.target != null ? h('div', { class: 'climate-steps' },
          h('button', { type: 'button', class: 'round-btn', 'aria-label': t('Lower'), onClick: () => homeDo(d, 'temperature', d.target - step) }, '−'),
          h('button', { type: 'button', class: 'round-btn', 'aria-label': t('Higher'), onClick: () => homeDo(d, 'temperature', d.target + step) }, '+')) : null,
        h('div', { class: 'climate-temps' }, [d.value != null ? t('Indoor {n}°C', { n: num(d.value, 1) }) : null, wx ? t('Outdoor {n}°C', { n: num(wx.temp, 1) }) : null].filter(Boolean).join(' / ') || homeState(d)),
        d.available && d.modes ? h('div', { class: 'mode-btns' },
          d.modes.slice(0, 4).map((m) => h('button', { type: 'button', class: 'mode-btn', 'aria-pressed': String(d.on && d.mode === m), onClick: () => homeDo(d, 'mode', null, m) }, modeName(m))),
          h('button', { type: 'button', class: 'mode-btn', 'aria-pressed': String(!d.on), onClick: () => homeDo(d, d.on ? 'off' : 'on') }, d.on ? t('Off') : t('On'))) : null,
        d.available && d.fans ? field(t('Fan'), select(d.fans.map((f) => [f, fanName(f)]), d.fan, (v) => homeDo(d, 'fan', null, v))) : null),
      others.length ? h('div', { class: 'rows' }, others.map((x) => h('button', { type: 'button', class: 'row clip-row', onClick: () => { store.climatePick = x.id; renderPage(); } },
        h('span', {}, x.name), h('span', { class: 'val' }, [x.value != null ? num(x.value, 1) + '°' : null, homeState(x)].filter(Boolean).join(' · '))))) : null);
  }

  function securityCard(locks, doors, cams) {
    const events = ((store.home && store.home.events) || []).slice().reverse().slice(0, 4);
    if (!locks.length && !doors.length && !cams.length && !events.length) return null;
    const lockRow = (d) => h('div', { class: 'sec-row' },
      h('span', { class: 'sec-icon' }, svg(d.on ? ICON.unlock : ICON.lock)),
      h('span', { class: 'sec-name' }, d.name),
      !d.available ? h('span', { class: 'muted' }, t('Unavailable'))
        : d.on ? h('button', { type: 'button', class: 'state-pill', onClick: () => homeDo(d, 'off') }, t('Unlocked'))
          : h('button', { type: 'button', class: 'state-pill on', onClick: async () => { if (confirm(t('Unlock {name}?', { name: d.name }))) await homeDo(d, 'on'); } }, t('Locked')));
    const doorRow = (d) => h('div', { class: 'sec-row' }, h('span', { class: 'sec-icon' }, svg(ICON.cover)), h('span', { class: 'sec-name' }, d.name), h('span', { class: d.on ? 'warn-text' : 'muted' }, homeState(d)));
    const camRow = (d) => h('div', { class: 'sec-row' }, h('span', { class: 'sec-icon' }, svg(d.kind === 'doorbell' ? ICON.doorbell : ICON.camera)),
      h('span', { class: 'sec-name' }, d.name, h('small', {}, homeState(d))), d.live && d.available ? btn(t('Live view'), () => nestLive(d), 'small') : h('span'));
    return card({ title: t('Security & locks'), sub: locks.length ? (locks.some((d) => d.on) ? tn(locks.filter((d) => d.on).length, '{n} unlocked', '{n} unlocked') : t('All locked')) : null },
      h('div', { class: 'sec-list' }, locks.map(lockRow), doors.map(doorRow), cams.map(camRow)),
      events.length ? h('div', { class: 'event-list' }, events.map((e) => h('div', { class: 'event-row' },
        h('span', {}, eventLabel(e.kind) + (e.device_name ? ' – ' + e.device_name : '')), h('span', { class: 'muted' }, eventTime(e.time))))) : null);
  }

  function automationsCard(scenes) {
    const hm = store.home, cin = hm.cinema || {};
    const sceneOpts = [['', t('Do nothing')], ...hm.scenes.map((d) => [d.id, d.name])];
    const playback = devices().filter((d) => ['TV', 'DESKTOP', 'TABLET'].includes(d.type));
    const setCinema = (patch) => saveHome({ cinema: { ...cin, ...patch } });
    const own = (d) => d.custom && (hm.aura_scenes || []).find((x) => 'aurascene:' + x.id === d.id);
    return card({ title: t('Scenes & automations'), head: h('button', { type: 'button', class: 'btn small primary', onClick: () => sceneEditor(null) }, svg('M12 5v14M5 12h14'), t('New scene')) },
      scenes.length ? h('div', { class: 'ctl-list' }, scenes.map((d) => h('div', { class: 'ctl-row three' },
        h('span', { class: 'ctl-icon' }, svg(ICON.scene)),
        h('div', { class: 'ctl-name' }, h('span', {}, d.name), h('small', {}, [roomOf(d), d.custom ? 'AuraCore' : d.id.startsWith('hue:') ? 'Hue' : 'Home Assistant'].filter(Boolean).join(' · '))),
        own(d) ? btn(t('Edit'), () => sceneEditor(own(d)), 'small') : h('span'),
        btn(t('Run'), async () => { await homeDo(d, 'activate'); setSave(t('{name} started', { name: d.name }), 'ok'); }, 'small')))) : empty(t('Make your own scene from any device AuraCore knows: lights, heat pumps, plugs and speakers.')),
      h('div', { class: 'ctl-row two' },
        h('span', { class: 'ctl-icon' }, svg('M3 5h18v12H3zM8 21h8')),
        h('div', { class: 'ctl-name' }, h('span', {}, t('Cinema mode')), h('small', {}, t('Runs a scene when a movie starts, pauses or stops'))),
        switchBtn(t('Cinema mode'), cin.enabled, (on) => setCinema({ enabled: on }))),
      cin.enabled ? h('details', { class: 'more' }, h('summary', {}, t('Cinema mode settings')),
        h('div', { class: 'fields' },
          field(t('Playback device'), select([['', t('Any Aura device')], ...playback.map((d) => [d.id, d.name])], cin.device_id || '', (v) => setCinema({ device_id: v }))),
          field(t('When a movie starts'), select(sceneOpts, cin.on_play || '', (v) => setCinema({ on_play: v }))),
          field(t('When paused'), select(sceneOpts, cin.on_pause || '', (v) => setCinema({ on_pause: v }))),
          field(t('When stopped'), select(sceneOpts, cin.on_stop || '', (v) => setCinema({ on_stop: v }))))) : null);
  }

  function speakersCard(list) {
    if (!list.length) return null;
    return card({ title: t('Speakers and TVs'), sub: tn(list.filter((d) => d.on).length, '{n} playing', '{n} playing') },
      h('div', { class: 'ctl-list' }, list.map((d) => h('div', { class: 'speaker' + (d.available ? '' : ' unavailable') },
        h('div', { class: 'ctl-name' }, h('span', {}, d.name), h('small', {}, homeState(d))),
        ...(d.media && d.available ? mediaControls(d) : [])))));
  }

  function sensorsCard(list) {
    if (!list.length) return null;
    return card({ title: t('Sensors'), cls: list.length > 4 ? 'wide' : '' },
      h('div', { class: 'sensor-grid' }, list.map((d) => h('div', { class: 'sensor' + (d.available ? '' : ' unavailable') },
        h('b', {}, d.value != null ? homeValue(d) : homeState(d)),
        h('span', {}, d.name), h('small', {}, [roomOf(d), d.value != null ? homeState(d) : null].filter(Boolean).join(' · '))))));
  }

  function switchesCard(list) {
    if (!list.length) return null;
    return card({ title: t('Switches and plugs') },
      h('div', { class: 'ctl-list' }, list.map((d) => h('div', { class: 'ctl-row two' + (d.available ? '' : ' unavailable') },
        h('span', { class: 'ctl-icon' }, svg(ICON[d.kind] || ICON.switch)),
        h('div', { class: 'ctl-name' }, h('span', {}, d.name), h('small', {}, [roomOf(d), homeState(d)].filter(Boolean).join(' · '))),
        d.available ? switchBtn(d.name, d.on, () => homeDo(d, 'toggle')) : h('span')))));
  }

  // ---- AuraCore scenes: the editor ------------------------------------------------

  const SCENE_KINDS = ['light', 'switch', 'fan', 'cover', 'climate', 'media', 'lock', 'scene'];
  /** What a step can do with a device of this kind: [action, label]. */
  function stepActions(d) {
    switch (d.kind) {
      case 'light': return [['on', t('On')], ['off', t('Off')], ...(d.dimmable ? [['brightness', t('Brightness')]] : [])];
      case 'climate': return [...(d.target != null ? [['temperature', t('Temperature')]] : []), ...(d.modes ? [['mode', t('Mode')]] : []), ['off', t('Off')], ['on', t('On')]];
      case 'media': return [['on', t('Play')], ['off', t('Pause')], ['volume', t('Volume')]];
      case 'cover': return [['on', t('Open')], ['off', t('Close')]];
      case 'lock': return [['off', t('Lock')]];
      case 'scene': return [['activate', t('Run')]];
      default: return [['on', t('On')], ['off', t('Off')]];
    }
  }
  const stepDefault = (d) => ({ action: stepActions(d)[0][0], value: d.kind === 'light' ? (d.brightness || 60) : d.kind === 'climate' ? (d.target || 21) : d.kind === 'media' ? 30 : null, option: d.modes ? d.mode || d.modes[0] : '' });

  function sceneEditor(scene) {
    const hm = store.home;
    const devices = hm.devices.filter((d) => SCENE_KINDS.includes(d.kind)).concat(hm.scenes.filter((d) => !d.custom));
    const steps = new Map((scene ? scene.steps : []).map((st) => [st.entity_id, { action: st.action, value: st.value, option: st.option || '' }]));
    const ed = { name: scene ? scene.name : '', room: scene ? scene.room || '' : store.room || '', q: '' };
    const close = () => { document.getElementById('scene-overlay')?.remove(); };
    const err = h('p', { class: 'error', role: 'alert' });

    function control(d) {
      const st = steps.get(d.id);
      const acts = stepActions(d);
      const act = select(acts, st.action, (v) => { st.action = v; draw(); });
      if (acts.length === 1) act.disabled = true;
      let extra = null;
      if (st.action === 'brightness' || st.action === 'volume' || st.action === 'temperature') {
        const [min, max, step] = st.action === 'temperature' ? [5, 35, d.modes ? 1 : 0.5] : [1, 100, 1];
        if (st.value == null) st.value = stepDefault(d).value;
        const inp = h('input', { type: 'number', class: 'input step-num', min, max, step, value: st.value, 'aria-label': t('Value') });
        inp.addEventListener('change', () => { st.value = Number(inp.value); });
        extra = h('span', { class: 'step-val' }, inp, h('span', { class: 'muted' }, st.action === 'temperature' ? '°C' : '%'));
      }
      if (st.action === 'mode') extra = select(d.modes.map((m) => [m, modeName(m)]), st.option || d.modes[0], (v) => { st.option = v; });
      return h('div', { class: 'step-ctl' }, act, extra);
    }
    function draw() {
      const q = ed.q.toLowerCase();
      const shown = devices.filter((d) => !q || d.name.toLowerCase().includes(q) || (d.room || '').toLowerCase().includes(q));
      const rooms = [...new Set(shown.map((d) => d.room || ''))].sort((a, b) => (a === '') - (b === '') || a.localeCompare(b));
      const list = h('div', { class: 'scene-devices' }, rooms.map((room) => h('div', { class: 'scene-room' },
        h('div', { class: 'subhead' }, room || t('No room')),
        shown.filter((d) => (d.room || '') === room).map((d) => {
          const on = steps.has(d.id);
          const cb = h('input', { type: 'checkbox', checked: on ? '' : null, 'aria-label': d.name });
          cb.addEventListener('change', () => { if (cb.checked) steps.set(d.id, stepDefault(d)); else steps.delete(d.id); draw(); });
          return h('div', { class: 'scene-dev' + (on ? ' on' : '') },
            h('label', { class: 'scene-dev-name' }, cb, h('span', {}, d.name, h('small', {}, d.kind === 'scene' ? t('Scene') : homeState(d)))),
            on ? control(d) : null);
        }))));
      const name = input(ed.name, null, { placeholder: t('For example "Evening"') });
      name.addEventListener('input', () => { ed.name = name.value; });
      const room = select([['', t('No room')], ...hm.rooms.map((r) => [r, r])], ed.room, (v) => { ed.room = v; });
      const search = input(ed.q, null, { type: 'search', placeholder: t('Search devices') });
      search.addEventListener('input', () => { ed.q = search.value; const pos = search.selectionStart; draw(); const el = document.querySelector('#scene-overlay input[type=search]'); if (el) { el.focus(); el.setSelectionRange(pos, pos); } });
      const panel = h('div', { class: 'mm-panel scene-panel', role: 'dialog', 'aria-modal': 'true', 'aria-label': scene ? t('Edit scene') : t('New scene'), tabindex: '-1' },
        h('div', { class: 'scene-head' }, h('h2', {}, scene ? t('Edit scene') : t('New scene')),
          h('button', { type: 'button', class: 'icon-btn', 'aria-label': t('Close'), onClick: close }, svg('M6 6l12 12M18 6L6 18'))),
        h('div', { class: 'scene-body' },
          h('div', { class: 'fields' }, field(t('Name'), name), field(t('Room'), room)),
          h('p', { class: 'help' }, t('Tick the devices the scene should change and pick what each one does. Devices that are not ticked are left alone.')),
          h('div', { class: 'inline' }, field(t('Devices'), search),
            btn(t('Use how they are now'), async () => {
              if (!steps.size) { err.textContent = t('Tick some devices first.'); return; }
              const d = await api('/api/v1/home/scenes/capture', { method: 'POST', body: { devices: [...steps.keys()] } });
              for (const st of d.steps) steps.set(st.entity_id, { action: st.action, value: st.value, option: st.option || '' });
              draw();
            })),
          list,
          err),
        h('div', { class: 'scene-foot' },
          h('span', { class: 'muted small' }, tn(steps.size, '{n} device', '{n} devices')),
          scene ? btn(t('Delete'), async () => {
            if (!confirm(t('Delete the scene {name}?', { name: scene.name }))) return;
            await api('/api/v1/home/scenes/' + encodeURIComponent(scene.id), { method: 'DELETE' });
            close(); await refreshHome(); renderPage();
          }, 'danger') : null,
          btn(t('Cancel'), close),
          btn(t('Save scene'), async () => {
            err.textContent = '';
            const body = { id: scene ? scene.id : '', name: ed.name.trim(), room: ed.room,
              steps: [...steps].map(([id, st]) => ({ entity_id: id, action: st.action, ...(['brightness', 'volume', 'temperature'].includes(st.action) ? { value: Number(st.value) } : {}), ...(st.action === 'mode' ? { option: st.option } : {}) })) };
            try {
              await api('/api/v1/home/scenes', { method: 'PUT', body });
              close(); setSave(t('Saved'), 'ok'); await refreshHome(); renderPage();
            } catch (e) { if (e instanceof LoginNeeded) showLogin(); else err.textContent = e.message; }
          }, 'primary')));
      const overlay = h('div', { class: 'mm-overlay', id: 'scene-overlay' }, panel);
      overlay.addEventListener('click', (ev) => { if (ev.target === overlay) close(); });
      overlay.addEventListener('keydown', (ev) => { if (ev.key === 'Escape') close(); });
      const old = document.getElementById('scene-overlay');
      if (old) old.replaceWith(overlay); else { document.body.append(overlay); panel.focus(); }
    }
    draw();
  }

  // ---- Upload to the music and film folders ------------------------------------------

  const KIND_NAME = (k) => ({ music: t('Music'), movies: t('Films'), series: t('Series') }[k] || t('Films and series'));
  function uploadCard() {
    if (store.uploads === undefined) {
      store.uploads = null;
      tryApi('/api/v1/admin/upload').then((d) => { store.uploads = { targets: (d && d.targets) || [], target: '', dir: '', replace: false, queue: [] }; if (store.tab === 'library' && !busyUI()) renderPage(); });
    }
    const U = store.uploads;
    if (!U) return null;
    if (!U.targets.length) return card({ title: t('Add files') }, empty(t('Set up a music folder or a film folder first.')));
    if (!U.targets.some((x) => x.id === U.target)) U.target = U.targets[0].id;
    const target = U.targets.find((x) => x.id === U.target);
    const list = h('div', { class: 'upload-list' });
    const drawList = () => list.replaceChildren(...U.queue.slice(-12).map((f) => h('div', { class: 'upload-row ' + f.state },
      h('span', { class: 'upload-name' }, f.name),
      h('span', { class: 'muted small' }, f.state === 'done' ? t('Done') : f.state === 'error' ? f.error : f.state === 'sending' ? Math.round(f.pct) + ' %' : t('Waiting')),
      h('progress', { max: 100, value: f.state === 'done' ? 100 : Math.round(f.pct || 0) }))));
    drawList();
    const send = (f) => new Promise((resolve) => {
      const q = new URLSearchParams({ target: f.target, dir: f.dir, name: f.name, ...(f.replace ? { replace: '1' } : {}) });
      const x = new XMLHttpRequest();
      x.open('PUT', '/api/v1/admin/upload?' + q);
      x.setRequestHeader('Content-Type', 'application/octet-stream');
      x.upload.onprogress = (ev) => { if (ev.lengthComputable) { f.pct = (ev.loaded / ev.total) * 100; drawList(); } };
      x.onload = () => {
        if (x.status === 200) f.state = 'done';
        else if (x.status === 401) { f.state = 'error'; f.error = t('Log in first.'); }
        else { f.state = 'error'; try { f.error = JSON.parse(x.responseText).error; } catch { f.error = 'HTTP ' + x.status; } }
        drawList(); resolve();
      };
      x.onerror = () => { f.state = 'error'; f.error = t('The connection was lost.'); drawList(); resolve(); };
      f.state = 'sending'; f.pct = 0; drawList();
      x.send(f.file);
    });
    let running = false;
    async function run() {
      if (running) return;
      running = true;
      for (let f; (f = U.queue.find((x) => x.state === 'waiting'));) await send(f);
      running = false;
      const done = U.queue.filter((x) => x.state === 'done').length;
      if (done) setSave(tn(done, '{n} file added', '{n} files added'), 'ok');
    }
    const add = (files) => {
      for (const file of files) U.queue.push({ file, name: file.name, target: U.target, dir: U.dir.trim(), replace: U.replace, state: 'waiting', pct: 0 });
      drawList(); run();
    };
    const picker = h('input', { type: 'file', multiple: '', hidden: '' });
    picker.addEventListener('change', () => { add([...picker.files]); picker.value = ''; });
    const dirIn = input(U.dir, null, { placeholder: target.kind === 'music' ? t('For example "Artist/Album"') : t('For example "Film (2024)"') });
    dirIn.addEventListener('input', () => { U.dir = dirIn.value; });
    const drop = h('div', { class: 'upload-drop', tabindex: '0', role: 'button', 'aria-label': t('Choose files') },
      svg('M12 16V4M7 9l5-5 5 5M4 20h16'), h('b', {}, t('Drop files here or click to choose')),
      h('span', { class: 'muted small' }, target.kind === 'music' ? t('Music files, covers and lyrics') : t('Video files, subtitles and posters')));
    drop.addEventListener('click', () => picker.click());
    drop.addEventListener('keydown', (ev) => { if (ev.key === 'Enter' || ev.key === ' ') { ev.preventDefault(); picker.click(); } });
    drop.addEventListener('dragover', (ev) => { ev.preventDefault(); drop.classList.add('over'); });
    drop.addEventListener('dragleave', () => drop.classList.remove('over'));
    drop.addEventListener('drop', (ev) => { ev.preventDefault(); drop.classList.remove('over'); add([...ev.dataTransfer.files]); });
    return card({ title: t('Add files'), sub: t('Straight into the folders AuraCore looks after'), cls: 'wide' },
      h('div', { class: 'fields' },
        field(t('Folder'), select(U.targets.map((x) => [x.id, KIND_NAME(x.kind) + ' · ' + x.path]), U.target, (v) => { U.target = v; renderPage(); })),
        field(t('Into the subfolder'), dirIn, t('Made if it is not there. Leave empty for the folder itself.'))),
      drop, picker,
      sw(t('Replace files that are already there'), U.replace, (on) => { U.replace = on; }),
      list);
  }

  // ---- Automations: "when this happens, do that" ---------------------------------

  const AUTO_TRIGGERS = () => [['media', t('A film or show on an Aura device')], ['device', t('A device changes')], ['time', t('At a time of day')],
    ['doorbell', t('The doorbell rings')], ['person', t('A person is seen')], ['motion', t('Motion is seen')], ['sound', t('A sound is heard')]];
  const MEDIA_STATES = () => [['play', t('Starts')], ['pause', t('Pauses')], ['stop', t('Stops')]];
  const dayName = (i) => new Date(2024, 0, 7 + i).toLocaleDateString(locale(), { weekday: 'short' }); // 7 Jan 2024 was a Sunday
  const homeName = (id) => { const hm = store.home || { devices: [], scenes: [] }; const d = [...hm.devices, ...hm.scenes].find((x) => x.id === id); return d ? d.name : id; };
  const auraName = (id) => { const d = devices().find((x) => x.id === id); return d ? d.name : id; };

  /** One line saying when an automation runs. */
  function autoSummary(a) {
    const w = a.when || {};
    let s;
    switch (w.type) {
      case 'media': {
        const device = w.device ? auraName(w.device) : t('any Aura device');
        s = w.state === 'pause' ? t('When a film pauses on {device}', { device }) : w.state === 'stop' ? t('When a film stops on {device}', { device }) : t('When a film starts on {device}', { device });
        break;
      }
      case 'device': s = w.above != null ? t('When {device} goes above {n}', { device: homeName(w.device), n: w.above }) : w.below != null ? t('When {device} goes below {n}', { device: homeName(w.device), n: w.below })
        : w.state === 'on' ? t('When {device} turns on', { device: homeName(w.device) }) : w.state === 'off' ? t('When {device} turns off', { device: homeName(w.device) }) : t('When {device} is {state}', { device: homeName(w.device), state: w.state }); break;
      case 'time': s = t('Every day at {time}', { time: w.at }); break;
      default: s = (AUTO_TRIGGERS().find(([k]) => k === w.type) || ['', w.type])[1];
    }
    const o = a.only || {};
    const extra = [];
    if (o.from || o.to) extra.push((o.from || '00:00') + '–' + (o.to || '24:00'));
    if (o.days && o.days.length && o.days.length < 7) extra.push(o.days.map(dayName).join(' '));
    if (o.device) extra.push(t('if {device} is {state}', { device: homeName(o.device), state: o.state === 'on' ? t('On').toLowerCase() : o.state === 'off' ? t('Off').toLowerCase() : o.state }));
    return [s, ...extra].join(' · ');
  }

  function automationListCard() {
    const list = store.autos;
    if (!list) return null;
    const save = async (a) => { await api('/api/v1/home/automations', { method: 'PUT', body: a }); await refreshHome(); renderPage(); };
    return card({ title: t('Automations'), sub: t('When something happens, AuraCore does the rest'),
      head: h('button', { type: 'button', class: 'btn small primary', onClick: () => automationEditor(null) }, svg('M12 5v14M5 12h14'), t('New automation')) },
      list.length ? h('div', { class: 'ctl-list' }, list.map((a) => h('div', { class: 'ctl-row three' },
        switchBtn(a.name, a.enabled, (on) => save({ ...a, enabled: on }).catch((e) => handleError(e, t('Error')))),
        h('div', { class: 'ctl-name' }, h('span', {}, a.name), h('small', {}, autoSummary(a) + ' · ' + tn(a.do.length, '{n} step', '{n} steps'))),
        h('span', { class: 'inline' },
          btn(t('Try it'), async () => { await api('/api/v1/home/automations/' + encodeURIComponent(a.id) + '/run', { method: 'POST' }); setSave(t('{name} started', { name: a.name }), 'ok'); }, 'small'),
          btn(t('Edit'), () => automationEditor(a), 'small')))))
        : empty(t('For example: when a film starts on the TV in the evening, dim the living room lights.')));
  }

  function automationEditor(auto) {
    const hm = store.home;
    const a = auto ? JSON.parse(JSON.stringify(auto)) : { id: '', name: '', enabled: true, when: { type: 'media', state: 'play' }, only: {}, do: [] };
    a.only = a.only || {};
    const targets = hm.devices.filter((d) => SCENE_KINDS.includes(d.kind)).concat(hm.scenes);
    const steps = new Map(a.do.map((st) => [st.entity_id, { action: st.action, value: st.value, option: st.option || '', delay: st.delay || 0 }]));
    const playback = devices().filter((d) => ['TV', 'DESKTOP', 'TABLET'].includes(d.type));
    const cams = hm.devices.filter((d) => d.kind === 'camera' || d.kind === 'doorbell');
    const things = hm.devices.filter((d) => d.kind !== 'scene');
    let q = '';
    const close = () => { document.getElementById('auto-overlay')?.remove(); };
    const err = h('p', { class: 'error', role: 'alert' });
    const timeInput = (value, set) => { const el = h('input', { type: 'time', class: 'input', value: value || '' }); el.addEventListener('change', () => set(el.value)); return el; };
    const numInput = (value, set, opts = {}) => { const el = h('input', { type: 'number', class: 'input step-num', value: value ?? '', ...opts }); el.addEventListener('change', () => set(el.value === '' ? null : Number(el.value))); return el; };

    function whenFields() {
      const w = a.when;
      const kind = select(AUTO_TRIGGERS(), w.type, (v) => { a.when = { type: v, ...(v === 'media' ? { state: 'play' } : v === 'device' ? { state: 'on' } : v === 'time' ? { at: '07:00' } : {}) }; draw(); });
      const out = [field(t('When'), kind)];
      if (w.type === 'media') {
        out.push(field(t('Device'), select([['', t('Any Aura device')], ...playback.map((d) => [d.id, d.name])], w.device || '', (v) => { w.device = v; })),
          field(t('The film'), select(MEDIA_STATES(), w.state || 'play', (v) => { w.state = v; })));
      } else if (w.type === 'device') {
        const mode = w.above != null ? 'above' : w.below != null ? 'below' : w.state === 'off' ? 'off' : 'on';
        out.push(field(t('Device'), select([['', t('Pick a device')], ...things.map((d) => [d.id, d.name + (d.room ? ' · ' + d.room : '')])], w.device || '', (v) => { w.device = v; })),
          field(t('What happens'), select([['on', t('Turns on')], ['off', t('Turns off')], ['above', t('Reading goes above')], ['below', t('Reading goes below')]], mode, (v) => {
            delete w.above; delete w.below; delete w.state;
            if (v === 'above') w.above = 20; else if (v === 'below') w.below = 20; else w.state = v;
            draw();
          })));
        if (mode === 'above') out.push(field(t('Value'), numInput(w.above, (v) => { w.above = v; })));
        if (mode === 'below') out.push(field(t('Value'), numInput(w.below, (v) => { w.below = v; })));
      } else if (w.type === 'time') {
        out.push(field(t('Time'), timeInput(w.at, (v) => { w.at = v; })));
      } else {
        out.push(field(t('Device'), select([['', t('Any camera or doorbell')], ...cams.map((d) => [d.id, d.name])], w.device || '', (v) => { w.device = v; })));
      }
      return h('div', { class: 'fields' }, out);
    }

    function onlyFields() {
      const o = a.only;
      const days = h('div', { class: 'inline' }, [0, 1, 2, 3, 4, 5, 6].map((i) => {
        const cb = h('input', { type: 'checkbox', checked: !o.days || !o.days.length || o.days.includes(i) ? '' : null, 'aria-label': dayName(i) });
        cb.addEventListener('change', () => {
          const all = [...days.querySelectorAll('input')].map((x, j) => (x.checked ? j : -1)).filter((j) => j >= 0);
          o.days = all.length === 7 ? [] : all;
        });
        return h('label', { class: 'day-pick' }, cb, h('span', {}, dayName(i)));
      }));
      return h('div', {},
        h('div', { class: 'fields' },
          field(t('From'), timeInput(o.from, (v) => { o.from = v; })),
          field(t('To'), timeInput(o.to, (v) => { o.to = v; })),
          field(t('Only when'), select([['', t('Always')], ...things.map((d) => [d.id, d.name])], o.device || '', (v) => { o.device = v; if (v && !o.state) o.state = 'on'; draw(); })),
          o.device ? field(t('Is'), select([['on', t('On')], ['off', t('Off')]], o.state || 'on', (v) => { o.state = v; })) : null),
        h('div', { class: 'field day-row' }, h('span', {}, t('Days')), days));
    }

    function stepControl(d) {
      const st = steps.get(d.id);
      const acts = stepActions(d);
      const act = select(acts, st.action, (v) => { st.action = v; draw(); });
      if (acts.length === 1) act.disabled = true;
      let extra = null;
      if (['brightness', 'volume', 'temperature'].includes(st.action)) {
        if (st.value == null) st.value = stepDefault(d).value;
        extra = h('span', { class: 'step-val' }, numInput(st.value, (v) => { st.value = v; }, st.action === 'temperature' ? { min: 5, max: 35, step: 0.5 } : { min: 1, max: 100 }),
          h('span', { class: 'muted' }, st.action === 'temperature' ? '°C' : '%'));
      }
      if (st.action === 'mode') extra = select(d.modes.map((m) => [m, modeName(m)]), st.option || d.modes[0], (v) => { st.option = v; });
      const delay = h('span', { class: 'step-val' }, h('span', { class: 'muted' }, t('after')), numInput(st.delay, (v) => { st.delay = Math.max(0, Math.min(3600, Math.round(v || 0))); }, { min: 0, max: 3600, 'aria-label': t('Delay in seconds') }), h('span', { class: 'muted' }, t('s')));
      return h('div', { class: 'step-ctl' }, act, extra, delay);
    }

    function draw() {
      const ql = q.toLowerCase();
      const shown = targets.filter((d) => !ql || d.name.toLowerCase().includes(ql) || (d.room || '').toLowerCase().includes(ql) || steps.has(d.id));
      const rooms = [...new Set(shown.map((d) => d.room || ''))].sort((x, y) => (x === '') - (y === '') || x.localeCompare(y));
      const list = h('div', { class: 'scene-devices' }, rooms.map((room) => h('div', { class: 'scene-room' },
        h('div', { class: 'subhead' }, room || t('No room')),
        shown.filter((d) => (d.room || '') === room).map((d) => {
          const on = steps.has(d.id);
          const cb = h('input', { type: 'checkbox', checked: on ? '' : null, 'aria-label': d.name });
          cb.addEventListener('change', () => { if (cb.checked) steps.set(d.id, { ...stepDefault(d), delay: 0 }); else steps.delete(d.id); draw(); });
          return h('div', { class: 'scene-dev' + (on ? ' on' : '') },
            h('label', { class: 'scene-dev-name' }, cb, h('span', {}, d.name, h('small', {}, d.kind === 'scene' ? t('Scene') : homeState(d)))),
            on ? stepControl(d) : null);
        }))));
      const name = input(a.name, null, { placeholder: t('For example "Film in the evening"') });
      name.addEventListener('input', () => { a.name = name.value; });
      const search = input(q, null, { type: 'search', placeholder: t('Search devices') });
      search.addEventListener('input', () => { q = search.value; const pos = search.selectionStart; draw(); const el = document.querySelector('#auto-overlay input[type=search]'); if (el) { el.focus(); el.setSelectionRange(pos, pos); } });
      const title = auto ? t('Edit automation') : t('New automation');
      const panel = h('div', { class: 'mm-panel scene-panel', role: 'dialog', 'aria-modal': 'true', 'aria-label': title, tabindex: '-1' },
        h('div', { class: 'scene-head' }, h('h2', {}, title),
          h('button', { type: 'button', class: 'icon-btn', 'aria-label': t('Close'), onClick: close }, svg('M6 6l12 12M18 6L6 18'))),
        h('div', { class: 'scene-body' },
          h('div', { class: 'fields' }, field(t('Name'), name)),
          subhead(t('When')), whenFields(),
          subhead(t('Only if')), onlyFields(),
          subhead(t('Do this')),
          h('p', { class: 'help' }, t('Tick what the automation should change. A delay in seconds lets a step wait, for example lights off a minute after the film stops. Locks can only be locked.')),
          field(t('Devices and scenes'), search),
          list,
          err),
        h('div', { class: 'scene-foot' },
          h('span', { class: 'muted small' }, tn(steps.size, '{n} step', '{n} steps')),
          auto ? btn(t('Delete'), async () => {
            if (!confirm(t('Delete the automation {name}?', { name: auto.name }))) return;
            await api('/api/v1/home/automations/' + encodeURIComponent(auto.id), { method: 'DELETE' });
            close(); await refreshHome(); renderPage();
          }, 'danger') : null,
          btn(t('Cancel'), close),
          btn(t('Save automation'), async () => {
            err.textContent = '';
            const body = { ...a, name: a.name.trim(),
              do: [...steps].map(([id, st]) => ({ entity_id: id, action: st.action, ...(['brightness', 'volume', 'temperature'].includes(st.action) ? { value: Number(st.value) } : {}), ...(st.action === 'mode' ? { option: st.option } : {}), ...(st.delay ? { delay: st.delay } : {}) })) };
            try {
              await api('/api/v1/home/automations', { method: 'PUT', body });
              close(); setSave(t('Saved'), 'ok'); await refreshHome(); renderPage();
            } catch (e) { if (e instanceof LoginNeeded) showLogin(); else err.textContent = e.message; }
          }, 'primary')));
      const overlay = h('div', { class: 'mm-overlay', id: 'auto-overlay' }, panel);
      overlay.addEventListener('click', (ev) => { if (ev.target === overlay) close(); });
      overlay.addEventListener('keydown', (ev) => { if (ev.key === 'Escape') close(); });
      const old = document.getElementById('auto-overlay');
      if (old) old.replaceWith(overlay); else { document.body.append(overlay); panel.focus(); }
    }
    draw();
  }

  // ---- Films and TV: playback, who sees what, display ----------------------------

  const AGE_OPTS = () => [[6, t('Up to {n} years', { n: 6 })], [9, t('Up to {n} years', { n: 9 })], [12, t('Up to {n} years', { n: 12 })], [15, t('Up to {n} years', { n: 15 })], [18, t('Up to {n} years', { n: 18 })], [99, t('No limit')]];
  const SUB_LANGS = [['no', 'Norsk'], ['en', 'English'], ['sv', 'Svenska'], ['da', 'Dansk'], ['de', 'Deutsch'], ['fr', 'Français'], ['es', 'Español'], ['pt', 'Português'], ['nl', 'Nederlands'], ['pl', 'Polski'], ['uk', 'Українська'], ['ru', 'Русский'], ['ja', '日本語']];
  function filmsTvCards() {
    const mm = store.mm;
    const pb = mm.playback || {}, ac = mm.access || {}, ds = mm.display || {};
    const setPb = (patch) => mmConfig({ playback: { ...pb, ...patch } });
    const setAc = (patch) => mmConfig({ access: { ...ac, ...patch } });
    const setDs = (patch) => mmConfig({ display: { ...ds, ...patch } });
    const sections = ds.sections && ds.sections.length ? ds.sections : ['movies', 'shows', 'home', 'music'];
    const toggleSection = (id, on) => setDs({ sections: on ? [...new Set([...sections, id])] : sections.filter((x) => x !== id) });
    return [
      card({ title: t('Playback'), sub: t('What Aura apps pick when a film starts') },
        h('div', { class: 'fields' },
          field(t('Audio language'), select([['', t('Original language')], ...SUB_LANGS], pb.audio_lang || '', (v) => setPb({ audio_lang: v })), t('Used when the film has that language as a track.')),
          field(t('Subtitle language'), select([['', t('Same as the TMDB language')], ...SUB_LANGS], pb.subtitle_lang || '', (v) => setPb({ subtitle_lang: v })))),
        field(t('Show subtitles'), select([['auto', t('When the audio is in another language')], ['always', t('Always')], ['forced', t('Only forced (signs and foreign lines)')], ['off', t('Never')]], pb.subtitle_mode || 'auto', (v) => setPb({ subtitle_mode: v }))),
        field(t('When a film has several versions'), select([['best', t('Best quality')], ['2160p', '4K (2160p)'], ['1080p', 'Full HD (1080p)'], ['720p', 'HD (720p)']], pb.quality || 'best', (v) => setPb({ quality: v })), t('Pick 1080p for TVs that are not 4K, or to save bandwidth outside the home.')),
        h('p', { class: 'help' }, t('The viewer can still change audio and subtitles while watching.'))),
      card({ title: t('Who sees what'), sub: t('Age limits for kids and teen profiles') },
        h('div', { class: 'fields' },
          field(t('Kids profiles'), select(AGE_OPTS().map(([v, l]) => [String(v), l]), String(ac.kids_max_age || 6), (v) => setAc({ kids_max_age: Number(v) }))),
          field(t('Teen profiles'), select(AGE_OPTS().map(([v, l]) => [String(v), l]), String(ac.teen_max_age || 15), (v) => setAc({ teen_max_age: Number(v) })))),
        sw(t('Show films without an age rating to kids'), !!ac.show_unrated_to_kids, (on) => setAc({ show_unrated_to_kids: on }), t('Home-made and unknown films have no rating.')),
        sw(t('Home videos only for adults'), ac.home_videos === 'adults', (on) => setAc({ home_videos: on ? 'adults' : 'all' })),
        field(t('Age ratings from'), select([['', t('Same as the TMDB language ({country})', { country: mm.default_country || 'US' })], ['NO', 'Norge'], ['SE', 'Sverige'], ['DK', 'Danmark'], ['FI', 'Suomi'], ['DE', 'Deutschland'], ['GB', 'United Kingdom'], ['US', 'United States']], ac.country || '', (v) => setAc({ country: v })),
          t('Ratings come from TMDB. Profiles and their age group are set under Sync.')),
        h('div', { class: 'actions' }, btn(t('Go to profiles'), () => go('sync'), 'small'))),
      card({ title: t('Library on Aura devices'), sub: t('How films and series show on AuraBox and the apps') },
        subhead(t('Sections')),
        [['movies', t('Films')], ['shows', t('Series')], ['home', t('Home videos')], ['music', t('Music videos')]].map(([id, label]) => sw(label, sections.includes(id), (on) => toggleSection(id, on))),
        field(t('Sort by'), select([['title', t('Title')], ['added', t('Recently added')], ['year', t('Year')]], ds.sort || 'title', (v) => setDs({ sort: v }))),
        sw(t('Show "Recently added"'), !ds.hide_recent, (on) => setDs({ hide_recent: !on }))),
    ];
  }

  // ---- Folder picker: browse the folders on the machine AuraCore runs on --------------------

  function folderPicker(start, onPick) {
    const close = () => document.getElementById('folder-overlay')?.remove();
    const st = { path: start || '', data: null, error: '' };
    async function open(path) {
      try {
        st.data = await api('/api/v1/folders' + (path ? '?path=' + encodeURIComponent(path) : ''));
        st.path = st.data.path; st.error = '';
      } catch (e) {
        if (e instanceof LoginNeeded) { close(); return showLogin(); }
        st.error = e.message;
        if (!st.data && path) return open(''); // a path that no longer exists: start at home
      }
      draw();
    }
    function draw() {
      const d = st.data || { folders: [], roots: [] };
      const crumbs = (st.path || '').split(/[\\/]/).filter(Boolean);
      const sep = d.separator || '/';
      const panel = h('div', { class: 'mm-panel folder-panel', role: 'dialog', 'aria-modal': 'true', 'aria-label': t('Choose a folder'), tabindex: '-1' },
        h('div', { class: 'scene-head' }, h('h2', {}, t('Choose a folder')),
          h('button', { type: 'button', class: 'icon-btn', 'aria-label': t('Close'), onClick: close }, svg('M6 6l12 12M18 6L6 18'))),
        h('div', { class: 'folder-roots' }, (d.roots || []).map((r) => h('button', { type: 'button', class: 'room-pill', 'aria-pressed': String(st.path === r.path), onClick: () => open(r.path) }, r.name))),
        h('div', { class: 'folder-crumbs mono' },
          sep === '/' ? h('button', { type: 'button', class: 'crumb', onClick: () => open('/') }, '/') : null,
          crumbs.map((c, i) => [h('button', { type: 'button', class: 'crumb', onClick: () => open((sep === '/' ? '/' : '') + crumbs.slice(0, i + 1).join(sep) + (sep === '/' ? '' : sep)) }, c), i < crumbs.length - 1 ? h('span', { class: 'muted' }, sep) : null])),
        h('div', { class: 'folder-list' },
          d.parent ? h('button', { type: 'button', class: 'folder-row up', onClick: () => open(d.parent) }, svg('M15 18l-6-6 6-6'), t('Up one level')) : null,
          st.error ? h('p', { class: 'error' }, st.error) : null,
          (d.folders || []).length ? d.folders.map((f) => h('button', { type: 'button', class: 'folder-row', onClick: () => open(f.path) }, svg('M3 6h6l2 2h10v11H3z'), h('span', {}, f.name)))
            : !st.error && st.data ? h('p', { class: 'muted small' }, t('No folders in here.')) : null),
        h('div', { class: 'scene-foot' },
          h('span', { class: 'mono small folder-chosen' }, st.path),
          btn(t('Cancel'), close),
          btn(t('Choose this folder'), () => { close(); onPick(st.path); }, 'primary')));
      const overlay = h('div', { class: 'mm-overlay', id: 'folder-overlay' }, panel);
      overlay.addEventListener('click', (ev) => { if (ev.target === overlay) close(); });
      overlay.addEventListener('keydown', (ev) => { if (ev.key === 'Escape') close(); });
      const old = document.getElementById('folder-overlay');
      if (old) old.replaceWith(overlay); else { document.body.append(overlay); panel.focus(); }
    }
    open(start);
  }
  /** A folder path field with a Browse button; onSave gets the path (typed or picked). */
  function pathInput(value, onSave, placeholder) {
    const el = input(value, onSave, { placeholder });
    return h('div', { class: 'path-input' }, el,
      btn(t('Browse …'), () => folderPicker(el.value.trim() || value || '', (p) => { el.value = p; el.dataset.touched = '1'; if (onSave) onSave(p); }), 'small'));
  }

  // ---- Security ----------------------------------------------------------------

  let jarvisEvents, jarvisSocket;
  const jarvisMessages = [];
  function closeJarvisConnections() {
    if (jarvisEvents) jarvisEvents.close();
    if (jarvisSocket) jarvisSocket.close();
    jarvisEvents = jarvisSocket = null;
  }
  function startJarvisStream() {
    if (jarvisEvents || store.tab !== 'jarvis' || store.needLogin) return;
    const connection = jarvisEvents = new EventSource('/api/v1/jarvis/stream');
    connection.onmessage = ({ data }) => {
      if (jarvisEvents !== connection || store.tab !== 'jarvis') return;
      store.jarvisAgent = JSON.parse(data);
      if (store.jarvisAgent.sentinel) {
        const changed = JSON.stringify(store.jarvis) !== JSON.stringify(store.jarvisAgent.sentinel);
        store.jarvis = store.jarvisAgent.sentinel;
        if (changed && !busyUI()) renderPage();
      }
      drawJarvisLive();
    };
    connection.onerror = () => {
      if (jarvisEvents !== connection) return;
      const live = $('#jarvis-live');
      if (live) live.textContent = t('Live status is temporarily unavailable.');
    };
  }
  async function refreshJarvis() {
    try { store.jarvis = await api('/api/v1/jarvis'); }
    catch (_) { store.jarvis = { available: false, error: 'Jarvis is unavailable.' }; }
    if (store.tab === 'jarvis') { renderPage(); startJarvisStream(); }
  }
  async function controlJarvis(body) {
    try { store.jarvis = await api('/api/v1/jarvis', { method: 'POST', body }); setSave(t('Saved'), 'ok'); }
    catch (e) { setSave(e.message, 'error'); }
    renderPage();
  }
  function drawJarvisLive() {
    const live = $('#jarvis-live'), agent = store.jarvisAgent;
    if (!live || !agent) return;
    const state = agent.state ?? '';
    const task = agent.current_task ?? '';
    live.replaceChildren(
      h('p', {}, state + (task ? ' · ' + task : '')),
      h('p', {}, agent.reasoning_summary ?? ''),
      agent.confidence == null ? null : h('p', {}, t('Confidence'), ' ', Math.round(agent.confidence * 100) + '%'),
      agent.last_audit ? h('p', {}, t('Last audit'), ' ', fmtDate(agent.last_audit)) : null,
      (agent.events ?? []).filter(Boolean).length ? h('ul', {}, (agent.events ?? []).filter(Boolean).map(event => h('li', {}, event ?? ''))) : null,
      h('h3', {}, t('Pending patches')),
      ...(agent.pending_patches || []).map(patch => h('details', { open: live.querySelector('[data-patch="' + patch.id + '"][open]') != null, 'data-patch': patch.id },
        h('summary', {}, patch.path ?? ''), h('p', {}, patch.explanation ?? ''), h('p', {}, patch.tests ?? ''),
        h('pre', { style: 'overflow:auto;max-height:16rem' }, patch.diff ?? ''),
        h('div', { class: 'actions' },
          btn(t('Approve'), () => decideJarvisPatch(patch, 'approved')),
          btn(t('Reject'), () => decideJarvisPatch(patch, 'rejected'))))),
      (agent.pending_patches || []).length ? null : h('p', { class: 'muted' }, t('No pending patches.')));
  }
  async function decideJarvisPatch(patch, decision) {
    try {
      await api('/api/v1/jarvis/patches/' + patch.id, { method: 'POST', body: { decision } });
      store.jarvisAgent.pending_patches = store.jarvisAgent.pending_patches.filter(item => item.id !== patch.id);
      if (decision === 'approved') {
        addJarvisMessage('Jarvis', t('Approval saved. The diff is ready to download.'));
        const url = URL.createObjectURL(new Blob([patch.diff], { type: 'text/x-diff' }));
        h('a', { href: url, download: 'jarvis-' + patch.id + '.patch' }).click();
        setTimeout(() => URL.revokeObjectURL(url), 1000);
      }
      drawJarvisLive();
    } catch (error) { setSave(error.message, 'error'); }
  }
  function addJarvisMessage(speaker, message) {
    jarvisMessages.push([speaker, message]);
    if (jarvisMessages.length > 30) jarvisMessages.shift();
    const output = $('#jarvis-terminal-output');
    if (!output) return;
    output.replaceChildren(...jarvisMessages.map(([name, text]) =>
      h('p', { style: 'white-space:pre-wrap;overflow-wrap:anywhere' }, h('strong', {}, name + ' '), text)));
    output.scrollTop = output.scrollHeight;
  }
  function sendJarvisMessage(message) {
    addJarvisMessage(t('You'), message);
    if (!jarvisSocket || jarvisSocket.readyState > WebSocket.OPEN) {
      const endpoint = new URL('/api/v1/jarvis/terminal', location.href);
      endpoint.protocol = location.protocol === 'https:' ? 'wss:' : 'ws:';
      jarvisSocket = new WebSocket(endpoint);
      jarvisSocket.onmessage = ({ data }) => {
        const { reply, error } = JSON.parse(data);
        addJarvisMessage('Jarvis', reply ?? error ?? '');
      };
      jarvisSocket.onerror = () => addJarvisMessage('Jarvis', t('Terminal connection unavailable.'));
    }
    const socket = jarvisSocket;
    const send = () => socket.send(JSON.stringify({ message }));
    if (socket.readyState === WebSocket.OPEN) send();
    else socket.addEventListener('open', send, { once: true });
  }
  function jarvisAssistant() {
    const draft = h('input', { type: 'text', 'aria-label': t('Jarvis message'), maxlength: 1500,
      placeholder: t('Message Jarvis'), value: store.jarvisDraft || '',
      onInput: event => { store.jarvisDraft = event.target.value; } });
    const live = h('div', { id: 'jarvis-live' }, t('Connecting to live status …'));
    const output = h('div', { id: 'jarvis-terminal-output', role: 'log', style: 'max-height:18rem;overflow:auto' });
    output.replaceChildren(...jarvisMessages.map(([name, text]) =>
      h('p', { style: 'white-space:pre-wrap;overflow-wrap:anywhere' }, h('strong', {}, name + ' '), text)));
    queueMicrotask(() => { if (live.isConnected) { drawJarvisLive(); startJarvisStream(); } });
    return [
      card({ title: t('Live status'), cls: 'wide' }, live),
      card({ title: t('Jarvis terminal'), cls: 'wide' }, output,
        h('a', { class: 'btn small', href: '/api/v1/jarvis/reviews', target: '_blank', rel: 'noopener' }, t('View review history')),
        h('form', { class: 'actions', onSubmit: event => {
          event.preventDefault();
          const message = draft.value.trim();
          if (!message) return;
          draft.value = ''; store.jarvisDraft = '';
          sendJarvisMessage(message);
        } }, draft, h('button', { type: 'submit', class: 'btn primary' }, t('Send'))),
        h('p', { class: 'muted' }, '/status · /review · /intel · /rule <text> · /profile <text> · /remember <text> · /memories · /edit-memory <id> <text> · /forget <id>')),
    ];
  }

  async function refreshSecurity() {
    const d = await tryApi('/api/v1/security');
    if (store.needLogin) return showLogin();
    store.security = d;
    if (store.tab === 'security' && !busyUI()) renderPage();
  }
  const SEC_TEXT = () => ({
    'login:': [t('Login protection'), t('Five wrong passwords lock the sender out, longer each time. Wrong pairing codes do the same, and many of them cancel every open code.')],
    'browser:': [t('Protection against other websites'), t('Web pages on other sites cannot act as the admin, and a device that only claims to be this machine is refused.')],
    'lan:off': [t('Traffic on the home network is not encrypted'), t('HTTPS is off, so Aura devices talk to AuraCore without encryption on the home network.')],
    'lan:required': [t('Only encrypted connections'), t('AuraCore refuses Aura devices that do not use HTTPS or Tailscale.')],
    'lan:on': [t('Encrypted on the home network'), t('Aura devices talk to AuraCore over HTTPS, checked against AuraCore\'s own key.')],
    'remote:off': [t('Not reachable from outside'), t('AuraCore is only reachable on the home network.')],
    'remote:https': [t('Remote access through Tailscale with HTTPS'), t('From outside, AuraCore is only reachable through Tailscale, encrypted end to end.')],
    'remote:on': [t('Remote access through Tailscale'), t('From outside, AuraCore is only reachable through Tailscale, which encrypts everything.')],
    'backup:none': [t('No backup password'), t('Without backups, a broken disk or a break-in can cost you everything. Set a backup password and turn on nightly backups.')],
    'backup:manual': [t('Nightly backups are off'), t('Turn on nightly backups, preferably to another disk or a NAS.')],
    'backup:auto': [t('Nightly encrypted backups'), t('Backups are encrypted with your backup password.')],
  });
  const SEC_EVENT = () => ({
    login_failed: t('Wrong password'), login_locked: t('Locked out after wrong passwords'),
    pairing_failed: t('Wrong pairing code'), pairing_locked: t('Locked out after wrong pairing codes'),
    codes_cancelled: t('All pairing codes cancelled'), cross_site: t('Refused a request from another website'),
    two_factor_on: t('Two-factor login turned on'), two_factor_off: t('Two-factor login turned off'), login_recovery_code: t('Logged in with a recovery code'),
  });

  // ---- QR code -----------------------------------------------------------------------------------------------
  // A small QR encoder for the authenticator link: byte mode, error correction level M, versions 1–10 (up to 213
  // bytes). It is made here in the page, so the two-factor secret never goes anywhere else.
  // QR_M[version] = [error correction codewords per block, [[blocks, data codewords per block], …]].
  const QR_M = [null, [10, [[1, 16]]], [16, [[1, 28]]], [26, [[1, 44]]], [18, [[2, 32]]], [24, [[2, 43]]], [16, [[4, 27]]],
    [18, [[4, 31]]], [22, [[2, 38], [2, 39]]], [22, [[3, 36], [2, 37]]], [26, [[4, 43], [1, 44]]]];
  const QR_ALIGN = [null, [], [6, 18], [6, 22], [6, 26], [6, 30], [6, 34], [6, 22, 38], [6, 24, 42], [6, 26, 46], [6, 28, 50]];
  function qrMatrix(text) {
    const bytes = new TextEncoder().encode(text);
    const capOf = (v) => QR_M[v][1].reduce((a, [n, k]) => a + n * k, 0);
    let ver = 1;
    while (ver <= 10 && 4 + (ver < 10 ? 8 : 16) + 8 * bytes.length > capOf(ver) * 8) ver++;
    if (ver > 10) return null;
    const [ecLen, groups] = QR_M[ver];
    const dataCap = capOf(ver);

    // The data: mode, length, bytes, terminator, padding.
    const bits = [];
    const put = (v, n) => { for (let i = n - 1; i >= 0; i--) bits.push((v >>> i) & 1); };
    put(4, 4); put(bytes.length, ver < 10 ? 8 : 16); bytes.forEach((b) => put(b, 8));
    put(0, Math.min(4, dataCap * 8 - bits.length));
    while (bits.length % 8) bits.push(0);
    const data = [];
    for (let i = 0; i < bits.length; i += 8) data.push(bits.slice(i, i + 8).reduce((a, b) => (a << 1) | b, 0));
    for (let p = 0; data.length < dataCap; p++) data.push(p % 2 ? 0x11 : 0xec);

    // Reed–Solomon error correction over GF(256).
    const EXP = new Array(512), LOG = new Array(256);
    for (let i = 0, x = 1; i < 255; i++) { EXP[i] = x; LOG[x] = i; x <<= 1; if (x & 0x100) x ^= 0x11d; }
    for (let i = 255; i < 512; i++) EXP[i] = EXP[i - 255];
    const mul = (a, b) => (a && b ? EXP[LOG[a] + LOG[b]] : 0);
    let gen = [1];
    for (let i = 0; i < ecLen; i++) {
      const next = new Array(gen.length + 1).fill(0);
      gen.forEach((g, j) => { next[j] ^= g; next[j + 1] ^= mul(g, EXP[i]); });
      gen = next;
    }
    const ecOf = (block) => {
      const r = block.concat(new Array(ecLen).fill(0));
      for (let i = 0; i < block.length; i++) { const c = r[i]; if (c) for (let j = 0; j < gen.length; j++) r[i + j] ^= mul(gen[j], c); }
      return r.slice(block.length);
    };
    const blocks = [];
    let off = 0;
    for (const [n, k] of groups) for (let b = 0; b < n; b++) { blocks.push(data.slice(off, off + k)); off += k; }
    const ecs = blocks.map(ecOf);
    const stream = [];
    const maxK = Math.max(...blocks.map((b) => b.length));
    for (let i = 0; i < maxK; i++) blocks.forEach((b) => { if (i < b.length) stream.push(b[i]); });
    for (let i = 0; i < ecLen; i++) ecs.forEach((e) => stream.push(e[i]));

    // The fixed patterns.
    const size = ver * 4 + 17;
    const m = Array.from({ length: size }, () => new Array(size).fill(0));
    const fn = Array.from({ length: size }, () => new Array(size).fill(false));
    const set = (r, c, v) => { m[r][c] = v ? 1 : 0; fn[r][c] = true; };
    const finder = (r, c) => {
      for (let i = -1; i <= 7; i++) for (let j = -1; j <= 7; j++) {
        const rr = r + i, cc = c + j;
        if (rr < 0 || cc < 0 || rr >= size || cc >= size) continue;
        set(rr, cc, i >= 0 && i <= 6 && j >= 0 && j <= 6 && (i === 0 || i === 6 || j === 0 || j === 6 || (i >= 2 && i <= 4 && j >= 2 && j <= 4)));
      }
    };
    finder(0, 0); finder(0, size - 7); finder(size - 7, 0);
    for (let i = 8; i < size - 8; i++) { set(6, i, i % 2 === 0); set(i, 6, i % 2 === 0); }
    const al = QR_ALIGN[ver], first = al[0], last = al[al.length - 1];
    for (const r of al) for (const c of al) {
      if ((r === first && c === first) || (r === first && c === last) || (r === last && c === first)) continue;
      for (let i = -2; i <= 2; i++) for (let j = -2; j <= 2; j++) set(r + i, c + j, Math.max(Math.abs(i), Math.abs(j)) !== 1);
    }
    const bch = (v, poly, deg) => { let r = v << deg; const top = Math.floor(Math.log2(poly)); for (let i = Math.floor(Math.log2(r || 1)); i >= top; i--) if (r & (1 << i)) r ^= poly << (i - top); return (v << deg) | r; };
    if (ver >= 7) {
      const vb = bch(ver, 0x1f25, 12);
      for (let i = 0; i < 18; i++) { const b = (vb >> i) & 1; set(Math.floor(i / 3), size - 11 + (i % 3), b); set(size - 11 + (i % 3), Math.floor(i / 3), b); }
    }
    const drawFormat = (mat, mask) => {
      const f = bch(mask, 0x537, 10) ^ 0x5412; // level M is 00
      const b = (i) => (f >> i) & 1;
      for (let i = 0; i <= 5; i++) mat[i][8] = b(i);
      mat[7][8] = b(6); mat[8][8] = b(7); mat[8][7] = b(8);
      for (let i = 9; i < 15; i++) mat[8][14 - i] = b(i);
      for (let i = 0; i < 8; i++) mat[8][size - 1 - i] = b(i);
      for (let i = 8; i < 15; i++) mat[size - 15 + i][8] = b(i);
      mat[size - 8][8] = 1;
    };
    drawFormat(m, 0);
    for (let i = 0; i < 9; i++) { fn[i][8] = fn[8][i] = true; }
    for (let i = 0; i < 8; i++) { fn[8][size - 1 - i] = true; fn[size - 1 - i][8] = true; }

    // The data, in two-column zigzags from the bottom right.
    let k = 0;
    for (let right = size - 1; right >= 1; right -= 2) {
      if (right === 6) right = 5;
      for (let vert = 0; vert < size; vert++) for (let j = 0; j < 2; j++) {
        const x = right - j, up = ((right + 1) & 2) === 0, y = up ? size - 1 - vert : vert;
        if (!fn[y][x] && k < stream.length * 8) { m[y][x] = (stream[k >>> 3] >> (7 - (k & 7))) & 1; k++; }
      }
    }

    // The mask that leaves the fewest confusing patterns.
    const MASKS = [(x, y) => (x + y) % 2 === 0, (x, y) => y % 2 === 0, (x) => x % 3 === 0, (x, y) => (x + y) % 3 === 0,
      (x, y) => (Math.floor(x / 3) + Math.floor(y / 2)) % 2 === 0, (x, y) => ((x * y) % 2) + ((x * y) % 3) === 0,
      (x, y) => (((x * y) % 2) + ((x * y) % 3)) % 2 === 0, (x, y) => (((x + y) % 2) + ((x * y) % 3)) % 2 === 0];
    const penalty = (mat) => {
      let p = 0, dark = 0;
      const lines = [];
      for (let i = 0; i < size; i++) { lines.push(mat[i].join('')); lines.push(mat.map((r) => r[i]).join('')); }
      for (const l of lines) {
        for (const run of l.match(/0+|1+/g)) if (run.length >= 5) p += run.length - 2;
        p += 40 * ((l.match(/(?=10111010000)/g) || []).length + (l.match(/(?=00001011101)/g) || []).length);
      }
      for (let y = 0; y < size; y++) for (let x = 0; x < size; x++) {
        dark += mat[y][x];
        if (y < size - 1 && x < size - 1) { const s = mat[y][x] + mat[y][x + 1] + mat[y + 1][x] + mat[y + 1][x + 1]; if (s === 0 || s === 4) p += 3; }
      }
      return p + 10 * Math.floor(Math.abs((dark * 100) / (size * size) - 50) / 5);
    };
    let best = null, bestP = Infinity;
    MASKS.forEach((fnMask, mask) => {
      const mat = m.map((r) => r.slice());
      for (let y = 0; y < size; y++) for (let x = 0; x < size; x++) if (!fn[y][x] && fnMask(x, y)) mat[y][x] ^= 1;
      drawFormat(mat, mask);
      const p = penalty(mat);
      if (p < bestP) { bestP = p; best = mat; }
    });
    return best;
  }
  /** The QR code for text as an SVG (dark on white, with the quiet zone around it). */
  function qrSvg(text, px = 200) {
    const mat = qrMatrix(text);
    if (!mat) return null;
    const n = mat.length + 8;
    const s = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
    s.setAttribute('viewBox', '0 0 ' + n + ' ' + n);
    s.setAttribute('width', px); s.setAttribute('height', px);
    s.setAttribute('shape-rendering', 'crispEdges');
    s.setAttribute('class', 'qr');
    let d = '';
    mat.forEach((row, y) => row.forEach((v, x) => { if (v) d += 'M' + (x + 4) + ' ' + (y + 4) + 'h1v1h-1z'; }));
    const bg = document.createElementNS('http://www.w3.org/2000/svg', 'rect');
    bg.setAttribute('width', n); bg.setAttribute('height', n); bg.setAttribute('fill', '#fff');
    const p = document.createElementNS('http://www.w3.org/2000/svg', 'path');
    p.setAttribute('d', d); p.setAttribute('fill', '#000');
    s.append(bg, p);
    return s;
  }

  /** Two-factor login: the code from an authenticator app after the password. */
  function twoFactorCard() {
    const a = (store.settings && store.settings.admin) || {};
    const reload = async () => { store.settings = await api('/api/v1/settings'); renderPage(); };
    if (store.twoFA && store.twoFA.codes) {
      const codes = store.twoFA.codes;
      return card({ title: t('Two-factor login'), sub: t('On'), cls: 'wide' },
        h('p', { class: 'help' }, t('Save these recovery codes somewhere safe, for example in a password manager. Each one logs in once if the phone is lost. They are shown only now.')),
        h('div', { class: 'recovery-codes mono' }, codes.map((c) => h('span', {}, c))),
        h('div', { class: 'actions' },
          btn(t('Copy'), async () => { await navigator.clipboard.writeText(codes.join('\n')); setSave(t('Copied'), 'ok'); }, 'small'),
          btn(t('Done'), async () => { store.twoFA = null; await reload(); }, 'small primary')));
    }
    if (store.twoFA && store.twoFA.secret) {
      const code = input('', null, { placeholder: '123456' });
      code.setAttribute('inputmode', 'numeric');
      code.setAttribute('autocomplete', 'one-time-code');
      const err = h('p', { class: 'error', role: 'alert' });
      const grouped = store.twoFA.secret.match(/.{1,4}/g).join(' ');
      return card({ title: t('Two-factor login'), sub: t('Setting up'), cls: 'wide' },
        h('ol', { class: 'steps' },
          h('li', {}, t('Open an authenticator app on your phone (Google Authenticator, Microsoft Authenticator, 1Password, Bitwarden …) and add an account.')),
          h('li', {}, t('Scan this code with the app:'), h('div', { class: 'qr-box' }, qrSvg(store.twoFA.uri, 200)),
            h('div', { class: 'help' }, t('Or type in this key, or open the link on the phone:')), h('div', { class: 'mono totp-key' }, grouped),
            h('a', { href: store.twoFA.uri, class: 'small' }, t('Open in the authenticator app'))),
          h('li', {}, t('Type the 6-digit code the app shows.'))),
        h('div', { class: 'inline' }, field(t('Code'), code),
          btn(t('Turn on'), async () => {
            err.textContent = '';
            try {
              const d = await api('/api/v1/admin/2fa/confirm', { method: 'POST', body: { code: code.value.trim() } });
              store.twoFA = { codes: d.recovery_codes }; renderPage();
            } catch (e) { if (e instanceof LoginNeeded) showLogin(); else err.textContent = e.message; }
          }, 'primary'),
          btn(t('Cancel'), () => { store.twoFA = null; renderPage(); })),
        err);
    }
    if (a.two_factor) {
      return card({ title: t('Two-factor login'), sub: t('On'), head: pill(t('On'), 'ok') },
        h('p', { class: 'help' }, t('Logging in from another device asks for the code from your authenticator app after the password.')),
        h('div', { class: 'rows' }, row(t('Recovery codes left'), num(a.recovery_codes_left || 0))),
        h('div', { class: 'actions' }, btn(t('Turn off'), async () => {
          const pw = prompt(t('Type your password to turn off two-factor login.'));
          if (!pw) return;
          await api('/api/v1/admin/2fa/off', { method: 'POST', body: { password: pw } });
          setSave(t('Saved'), 'ok'); await reload();
        }, 'small danger')));
    }
    return card({ title: t('Two-factor login'), sub: t('Off'), head: pill(t('Off'), 'warn') },
      h('p', { class: 'help' }, t('Ask for a code from an authenticator app after the password, so a stolen password is not enough. This computer keeps getting in without logging in.')),
      h('div', { class: 'actions' }, btn(t('Turn on'), async () => {
        const d = await api('/api/v1/admin/2fa/start', { method: 'POST' });
        store.twoFA = { secret: d.secret, uri: d.uri }; renderPage();
      }, 'small primary')));
  }
  function securityText(c) {
    if (c.id === 'lan' && c.variant === 'partial') {
      return [t('Some devices are not encrypted yet'), t('Update the Aura app on these devices so they use HTTPS: {names}.', { names: (c.names || []).join(', ') })];
    }
    if (c.id === 'dns' && c.variant === 'on') {
      const n = c.numbers || {};
      return [t('The home network is filtered'), t('AuraGuard\'s DNS filter blocked {blocked} of {queries} lookups today.', { blocked: num(n.blocked || 0), queries: num(n.queries || 0) })];
    }
    if (c.id === 'dns') return [t('The DNS filter is not running'), c.detail];
    if (c.id === 'devices') {
      const n = c.numbers || {};
      return [tn(n.devices || 0, '{n} paired device', '{n} paired devices'),
        t('{remote} may control the home and play to others, {maintain} may restart AuraCore and make backups. Remove devices you no longer use.', { remote: num(n.remote || 0), maintain: num(n.maintain || 0) })];
    }
    return SEC_TEXT()[c.id + ':' + (c.variant || '')] || [c.title, c.detail];
  }

  // ---- AuraGuard DNS filter ------------------------------------------------------------------------------------

  async function refreshDNS() {
    const [d, q] = await Promise.all([tryApi('/api/v1/dns'), tryApi(dnsQueryPath())]);
    if (store.needLogin) return showLogin();
    store.dns = d; store.dnsQ = q;
    if (store.tab === 'dnsfilter' && !busyUI()) renderPage();
  }
  const dnsQueryPath = () => {
    const f = store.dnsFilter || {};
    return '/api/v1/dns/queries?n=100' + (f.client ? '&client=' + encodeURIComponent(f.client) : '') + (f.blocked ? '&blocked=1' : '');
  };
  async function dnsSave(change, done) {
    const cfg = JSON.parse(JSON.stringify(store.dns.settings));
    change(cfg);
    try {
      store.dns = await api('/api/v1/dns/settings', { method: 'PUT', body: cfg });
      setSave(done || t('Saved'), 'ok');
    } catch (e) {
      if (e instanceof LoginNeeded) return showLogin();
      setSave(e.message, 'err');
    }
    renderPage();
  }
  const DNS_MODES = () => [['normal', t('Normal')], ['strict', t('Strict (children)')], ['off', t('Off')]];
  const DNS_CATS = () => ({ ads: t('Ads and trackers'), malware: t('Malware'), phishing: t('Phishing'), adult: t('Adult sites'), gambling: t('Gambling'), other: t('Other') });
  const DNS_RESULT = () => ({ ok: [t('Allowed'), ''], cached: [t('Allowed'), ''], blocked: [t('Blocked'), 'err'], safesearch: [t('Safe search'), 'ok'], local: [t('Home network'), ''], failed: [t('Failed'), 'warn'] });
  const dnsListName = (id) => {
    if (id === 'custom') return t('Your own block list');
    const l = ((store.dns && store.dns.settings.lists) || []).find((x) => x.id === id);
    return l ? l.name : id;
  };
  const dnsDeviceName = (ip) => {
    const d = ((store.dns && store.dns.devices) || []).find((x) => x.ip === ip);
    return d && d.name ? d.name : ip;
  };
  const timeOnly = (s) => new Date(s).toLocaleTimeString(locale(), { hour: '2-digit', minute: '2-digit', second: '2-digit' });

  // Where the DNS setting is in common routers. Menu names are as the routers show them (often in English).
  const ROUTERS = [
    ['ASUS', 'LAN → DHCP Server → DNS Server 1'],
    ['TP-Link', 'Advanced → Network → DHCP Server → Primary DNS'],
    ['Netgear', 'Advanced → Setup → LAN Setup (Use Router as DHCP Server) → DNS, or Internet → Domain Name Server'],
    ['AVM FRITZ!Box', 'Heimnetz → Netzwerk → Netzwerkeinstellungen → IPv4-Einstellungen → Lokaler DNS-Server'],
    ['Ubiquiti UniFi', 'Settings → Networks → (your network) → DHCP Service Management → DNS Server'],
    ['Google Nest Wifi', 'Google Home → Wi-Fi → Settings → Advanced networking → DNS → Custom'],
    ['eero', 'eero app → Settings → Network settings → DNS → Customised DNS'],
    ['Linksys', 'Connectivity → Local Network → DHCP Server → Static DNS 1'],
    ['Zyxel', 'Network Setting → Home Networking → LAN Setup → DNS Values'],
    ['MikroTik', 'IP → DHCP Server → Networks → DNS Servers'],
  ];
  function routerGuide(addr, addr6) {
    return h('details', { class: 'more' }, h('summary', {}, t('Help for your router')),
      h('p', { class: 'help' }, t('Set the DNS server to {ip}. Roughly where it is; the menus differ between models:', { ip: addr })),
      h('div', { class: 'rows' }, ROUTERS.map(([brand, path]) => row(brand, h('span', { class: 'router-path' }, path)))),
      h('p', { class: 'help' }, t('If the router only lets you change the DNS server under Internet/WAN, it still works, but every device shows up as the router and all get the same setting.')),
      h('p', { class: 'help' }, t('Some routers from internet providers do not let you change DNS at all. Then set the DNS server on each device by hand, or ask the provider to put the router in bridge mode and use your own router.')),
      h('p', { class: 'help' }, addr6 ? t('If your network uses IPv6, the router may hand out its own IPv6 DNS server too. Turn that off, or set it to {ip}.', { ip: addr6 })
        : t('If your network uses IPv6, the router may hand out its own IPv6 DNS server too. Turn that off in the router\'s IPv6 settings.')),
      h('p', { class: 'help' }, t('Browsers and phones with their own encrypted DNS (Secure DNS, Private DNS) go around the filter. Turn it off on the devices you want filtered.')));
  }

  function dnsPage() {
    const d = store.dns;
    if (!d) { refreshDNS(); return [card({ title: t('DNS filter') }, empty(t('Loading …')))]; }
    const s = d.settings, st = d.status, today = d.stats;
    const running = !!st.listening;
    const pct = today.queries ? Math.round((today.blocked * 100) / today.queries) : 0;
    const maxHour = Math.max(1, ...today.hours.map((x) => x[0]));
    const addr = (d.addresses || [])[0] || location.hostname;
    const seen = d.devices || [];
    const onlyRouter = !!s.router && seen.length > 0 && seen.every((x) => x.ip === s.router);

    const status = card({ title: t('DNS filter'), sub: t('Blocks ads, trackers, malware and phishing for every device on the network'), cls: 'wide',
      head: pill(running ? t('Running') : t('Not running'), running ? 'ok' : 'err') },
      st.error ? h('p', { class: 'help err' }, st.error) : null,
      h('div', { class: 'dns-numbers' },
        h('div', {}, big(num(today.queries)), h('span', { class: 'muted' }, t('Lookups today'))),
        h('div', {}, big(num(today.blocked)), h('span', { class: 'muted' }, t('Blocked today ({pct} %)', { pct: num(pct) }))),
        h('div', {}, big(num(st.domains)), h('span', { class: 'muted' }, t('Domains on the lists')))),
      h('div', { class: 'dns-hours', 'aria-label': t('Lookups per hour today') }, today.hours.map((x, i) =>
        h('div', { class: 'dns-hour', title: i + ':00 · ' + num(x[0]) + ' / ' + num(x[1]) },
          h('span', { class: 'q', style: 'height:' + Math.round((x[0] * 100) / maxHour) + '%' }),
          h('span', { class: 'b', style: 'height:' + Math.round((x[1] * 100) / maxHour) + '%' })))),
      (today.top_blocked || []).length ? subhead(t('Most blocked today')) : null,
      (today.top_blocked || []).length ? h('div', { class: 'rows' }, today.top_blocked.map((c) => row(h('span', { class: 'mono' }, c.key), num(c.n)))) : null,
      h('div', { class: 'actions' }, btn(t('Refresh'), refreshDNS, 'small')));

    const setup = card({ title: t('Put the filter to work'), sub: t('Your router tells every device which DNS server to use') },
      h('ol', { class: 'steps' },
        h('li', {}, t('Open your router\'s settings and find the DNS server under DHCP or LAN.')),
        h('li', {}, t('Set it to {ip} and leave the second DNS server empty, or devices go around the filter.', { ip: addr })),
        h('li', {}, t('Devices pick it up when they reconnect to Wi-Fi or restart.'))),
      h('p', { class: 'help' }, t('To try it on one device first, set that device\'s DNS server to {ip} by hand.', { ip: addr })),
      (d.addresses || []).length > 1 ? row(t('This machine\'s addresses'), h('span', { class: 'mono' }, d.addresses.join(', '))) : null,
      h('p', { class: 'help' }, t('Give this machine a fixed address in the router, so the filter keeps working after a restart.')),
      onlyRouter ? h('p', { class: 'help err' }, t('Every lookup comes from the router, so the filter cannot tell devices apart. The router passes lookups on instead of handing out AuraCore: set the DNS server under DHCP/LAN, not under Internet/WAN.')) : null,
      routerGuide(addr, (d.addresses_v6 || [])[0]),
      field(t('Router address (optional)'), input(s.router || '', (v) => dnsSave((c) => { c.router = v; })),
        t('Names on the home network (printer.lan, the router\'s own names) are asked there. Without it they are answered as unknown.')));

    const lists = card({ title: t('Block lists'), sub: t('Maintained lists, updated every day'),
      head: btn(t('Update now'), async () => { await api('/api/v1/dns/lists/refresh', { method: 'POST' }); setSave(t('Updating the lists …'), 'ok'); setTimeout(refreshDNS, 4000); }, 'small') },
      ...(s.lists || []).map((l, i) => {
        const ls = st.lists[l.id] || {};
        const info = [DNS_CATS()[l.category] || l.category, l.enabled ? tn(ls.domains || 0, '{n} domain', '{n} domains') : null,
          l.enabled && ls.updated ? t('updated {date}', { date: fmtDate(ls.updated) }) : null].filter(Boolean).join(' · ');
        return h('div', { class: 'dns-list' },
          sw(l.name, l.enabled, (on) => dnsSave((c) => { c.lists[i].enabled = on; }), info),
          h('div', { class: 'dns-list-meta' },
            l.kids_only ? pill(t('Children only'), 'warn') : null,
            ls.error && l.enabled ? h('span', { class: 'help err' }, ls.error) : null,
            (d.default_lists || []).some((x) => x.id === l.id) ? null : btn(t('Remove'), () => dnsSave((c) => { c.lists.splice(i, 1); }), 'small danger')));
      }),
      (() => {
        const name = input('', null, { placeholder: t('Name') }), url = input('', null, { placeholder: 'https://…' });
        const cat = select(Object.entries(DNS_CATS()), 'other');
        const kids = h('input', { type: 'checkbox' });
        return h('details', { class: 'more' }, h('summary', {}, t('Add a list')),
          field(t('Name'), name), field(t('Address of the list'), url, t('Hosts files, plain domain lists and simple Adblock lists work.')),
          field(t('Category'), cat), h('label', { class: 'check' }, kids, h('span', {}, t('Only for devices set to strict'))),
          h('div', { class: 'actions' }, btn(t('Add'), () => {
            const u = url.value.trim();
            if (!u) return;
            return dnsSave((c) => { c.lists.push({ id: 'list-' + Date.now().toString(36), name: name.value.trim() || u, url: u, category: cat.value, enabled: true, kids_only: kids.checked }); }, t('Added'));
          }, 'primary small')));
      })(),
      (d.default_lists || []).length && (s.lists || []).length !== (d.default_lists || []).length || (s.lists || []).some((l, i) => !d.default_lists[i] || d.default_lists[i].url !== l.url)
        ? h('div', { class: 'actions' }, btn(t('Back to the standard lists'), () => confirm(t('Use the standard lists again? Lists you added are removed.')) && dnsSave((c) => { c.lists = d.default_lists; }), 'small')) : null);

    const devs = (d.devices || []).slice().sort((a, b) => (b.new ? 1 : 0) - (a.new ? 1 : 0));
    const known = async (body) => { store.dns = await api('/api/v1/dns/devices/known', { method: 'POST', body }); setSave(t('Saved'), 'ok'); renderHero(); renderPage(); };
    const newCount = devs.filter((x) => x.new).length;
    const devices = card({ title: t('Devices'), sub: t('Strict blocks adult and gambling sites as well and turns on safe search in Google, Bing, DuckDuckGo and YouTube'), cls: 'wide',
      head: newCount ? btn(t('Mark all as known'), () => known({ all: true }), 'small') : null },
      newCount ? h('p', { class: 'help' }, t('New devices are marked. Check that you know them; an unknown device may be a neighbour on your Wi-Fi.')) : null,
      field(t('Devices not listed here'), select(DNS_MODES(), s.default_mode, (v) => dnsSave((c) => { c.default_mode = v; }))),
      devs.length ? h('div', { class: 'dns-devices' }, devs.map((x) => {
        const name = input(x.name || '', (v) => api('/api/v1/dns/devices', { method: 'PUT', body: { ip: x.ip, name: v, mode: x.mode || '' } }).then((r) => { store.dns = r; setSave(t('Saved'), 'ok'); renderPage(); }), { placeholder: t('Name') });
        const mode = select([['', t('Default')], ...DNS_MODES()], x.mode || '', (v) => api('/api/v1/dns/devices', { method: 'PUT', body: { ip: x.ip, name: x.name || '', mode: v } }).then((r) => { store.dns = r; setSave(t('Saved'), 'ok'); renderPage(); }));
        return h('div', { class: 'dns-device' + (x.new ? ' new' : '') },
          h('div', {}, name, h('div', { class: 'row-sub mono' }, x.ip + ' · ' + (x.new ? t('first seen {date}', { date: fmtDate(x.first) }) : t('last seen {date}', { date: fmtDate(x.last) })))),
          mode,
          h('div', { class: 'dns-device-acts' },
            x.new ? pill(t('New'), 'warn') : null,
            x.new ? btn(t('Known'), () => known({ ips: [x.ip] }), 'small') : null,
            btn(t('Lookups'), () => { store.dnsFilter = { client: x.ip }; refreshDNS(); }, 'small')));
      })) : empty(t('No device has asked yet. Devices show up here once the router hands out AuraCore as DNS.')));

    const own = (() => {
      const block = h('textarea', { rows: 6, spellcheck: 'false', placeholder: 'example.com' }, (s.block || []).join('\n'));
      const allow = h('textarea', { rows: 6, spellcheck: 'false', placeholder: 'example.com' }, (s.allow || []).join('\n'));
      const lines = (el) => el.value.split(/\s+/).map((x) => x.trim()).filter(Boolean);
      const test = input('', null, { placeholder: 'ads.example.com' });
      const testMode = select(DNS_MODES().filter((m) => m[0] !== 'off'), s.default_mode === 'strict' ? 'strict' : 'normal');
      const out = h('p', { class: 'help' });
      return card({ title: t('Your own rules'), sub: t('One domain per line. Everything under a domain counts too.') },
        field(t('Always block'), block), field(t('Never block'), allow, t('Put a site here if the filter breaks it.')),
        h('div', { class: 'actions' }, btn(t('Save'), () => dnsSave((c) => { c.block = lines(block); c.allow = lines(allow); }), 'primary small')),
        subhead(t('Check a domain')),
        h('div', { class: 'inline' }, field(t('Domain'), test), field(t('Setting'), testMode),
          btn(t('Check'), async () => {
            const v = await api('/api/v1/dns/check?name=' + encodeURIComponent(test.value.trim()) + '&mode=' + testMode.value);
            out.textContent = v.allowed ? t('Allowed: it is on your never-block list.')
              : v.blocked ? t('Blocked by {list}.', { list: dnsListName(v.list) })
              : v.safe_host ? t('Sent to safe search ({host}).', { host: v.safe_host })
              : t('Allowed.');
          }, 'small')),
        out);
    })();

    const upstream = (() => {
      const ups = h('textarea', { rows: 3, spellcheck: 'false' }, (s.upstreams || []).join('\n'));
      const listen = input(s.listen || ':53', null);
      return card({ title: t('Where lookups go'), sub: t('Names the filter lets through are asked here, encrypted') },
        field(t('Upstream DNS servers'), ups, t('One per line, tried in order. https:// addresses are encrypted (DNS over HTTPS); a plain IP address is not.')),
        sw(t('Keep no list of lookups'), !!s.hide_queries, (on) => dnsSave((c) => { c.hide_queries = on; }), t('Only the counts are kept, not which sites each device looked up.')),
        h('details', { class: 'more' }, h('summary', {}, t('Advanced')),
          field(t('Answer on'), listen, t('Address and port. :53 is every network on this machine; DNS always uses port 53.'))),
        h('div', { class: 'actions' },
          btn(t('Save'), () => dnsSave((c) => { c.upstreams = ups.value.split(/\s+/).filter(Boolean); c.listen = listen.value.trim(); }), 'primary small'),
          btn(t('Standard servers'), () => dnsSave((c) => { c.upstreams = d.default_upstreams; }), 'small')));
    })();

    const f = store.dnsFilter || {};
    const qs = (store.dnsQ && store.dnsQ.queries) || [];
    const R = DNS_RESULT();
    const lookups = card({ title: t('Latest lookups'), sub: f.client ? dnsDeviceName(f.client) : t('All devices'), cls: 'wide',
      head: h('div', { class: 'inline' },
        f.client ? btn(t('All devices'), () => { store.dnsFilter = { blocked: f.blocked }; refreshDNS(); }, 'small') : null,
        btn(f.blocked ? t('Show all') : t('Only blocked'), () => { store.dnsFilter = { ...f, blocked: !f.blocked }; refreshDNS(); }, 'small')) },
      s.hide_queries ? empty(t('Lookups are not kept (see Where lookups go).'))
        : qs.length ? h('div', { class: 'dns-queries' }, qs.map((q) => {
          const [label, tone] = R[q.result] || [q.result, ''];
          const blocked = q.result === 'blocked';
          return h('div', { class: 'dns-q' },
            h('span', { class: 'muted mono' }, timeOnly(q.at)),
            h('span', { class: 'dns-q-name' }, h('span', { class: 'mono' }, q.name), h('span', { class: 'row-sub' }, dnsDeviceName(q.client) + ' · ' + q.type + (q.list ? ' · ' + dnsListName(q.list) : ''))),
            pill(label, tone),
            blocked ? btn(t('Allow'), () => dnsSave((c) => { c.allow = [...(c.allow || []), q.name]; }, t('Allowed')), 'small')
              : q.result === 'ok' || q.result === 'cached' ? btn(t('Block'), () => dnsSave((c) => { c.block = [...(c.block || []), q.name]; }, t('Blocked')), 'small') : h('span'));
        })) : empty(t('Nothing yet.')));

    return [status, setup, devices, lists, own, upstream, lookups];
  }

  const PAGES = {
    dnsfilter() { return dnsPage(); },
    jarvis() {
      const state = store.jarvis;
      if (!state) return [card({ title: 'Jarvis' }, empty(t('Loading …'))), ...jarvisAssistant()];
      return [card({ title: 'Jarvis', sub: t('Local monitoring alongside AuraGuard'), cls: 'wide' },
        h('p', {}, state.available ? (state.running ? t('Running') : t('Stopped')) : t(state.error || 'Jarvis is unavailable.')),
        state.available ? h('div', { class: 'rows' },
          h('div', { class: 'row' }, t('Mode'), h('strong', {}, state.mode === 'LIVE' ? t('Active defence') : t('Monitoring only'))),
          h('div', { class: 'row' }, t('Observed devices'), h('strong', {}, num(state.protected_devices || 0))),
          h('div', { class: 'row' }, t('Security events received'), h('strong', {}, num(state.event_count || 0))),
          h('div', { class: 'row' }, t('Blocked'), h('strong', {}, num(state.blocked_threats || 0))),
          h('div', { class: 'row' }, t('Latest event'), h('span', {}, state.last_event || t('Nothing yet.')))) : null,
        h('p', { class: 'muted' }, t('Stopping Jarvis leaves AuraGuard protection active.')),
        h('div', { class: 'actions' },
          state.available ? btn(state.running ? t('Stop Jarvis') : t('Start Jarvis'), () => controlJarvis({ enabled: !state.running }), state.running ? 'danger' : 'primary') : null,
          state.available ? btn(state.mode === 'LIVE' ? t('Use monitoring only') : t('Enable active defence'), () => controlJarvis({ mode: state.mode === 'LIVE' ? 'DRY_RUN' : 'LIVE' })) : null,
          btn(t('Refresh'), refreshJarvis, 'small'),
          state.available ? h('a', { class: 'btn small', href: '/api/v1/jarvis/page', target: '_blank', rel: 'noopener' }, t('Open Jarvis report')) : null)),
        ...jarvisAssistant(),
      ];
    },
    security() {
      const d = store.security;
      if (!d) { refreshSecurity(); return [card({ title: t('Security') }, empty(t('Loading …')))]; }
      const checks = d.checks || [], events = d.events || [];
      const good = checks.filter((c) => c.status === 'ok').length;
      const worst = checks.some((c) => c.status === 'bad') ? 'bad' : checks.some((c) => c.status === 'warn') ? 'warn' : 'ok';
      const evText = SEC_EVENT();
      return [
        card({ title: t('AuraSecurity'), cls: 'wide sec-overview' },
          h('div', { class: 'sec-score ' + worst },
            h('span', { class: 'sec-shield', 'aria-hidden': 'true' }, svg('M12 3l8 3v6c0 5-3.5 8.5-8 9.5-4.5-1-8-4.5-8-9.5V6zM9 12l2 2 4-4')),
            h('div', {}, h('b', {}, t('{ok} of {all} in order', { ok: num(good), all: num(checks.length) })),
              h('span', { class: 'muted' }, worst === 'ok' ? t('Everything AuraCore checks is in order.') : t('Some things need your attention.')))),
          h('div', { class: 'sec-list' }, checks.map((c) => {
            const [title, detail] = securityText(c);
            return h('div', { class: 'sec-check ' + c.status },
              h('span', { class: 'sec-dot', 'aria-hidden': 'true' }),
              h('div', {}, h('div', { class: 'row-title' }, title), h('div', { class: 'row-sub' }, detail)),
              c.status !== 'ok' && c.tab ? btn(t('Fix'), () => go(c.tab), 'small') : c.tab ? btn(t('Open'), () => go(c.tab), 'small') : h('span'));
          }))),
        card({ title: t('Encryption on the home network'), sub: d.tls ? t('HTTPS on port {port}', { port: d.tls.port }) : t('HTTPS is off') },
          d.tls ? h('div', { class: 'rows' },
                        row(t('This page'), d.page_encrypted ? t('Encrypted') : t('Not encrypted'))) : null,
          h('p', { class: 'help' }, t('Connect devices by scanning the QR code or entering the six-digit pairing code. Server identity is verified automatically.')),
          !d.tls && d.can_enable_https ? h('div', { class: 'actions' }, btn(t('Enable HTTPS'), async () => {
            try {
              store.security = await api('/api/v1/security', { method: 'PUT', body: { enable_https: true } });
              setSave(t('HTTPS enabled'), 'ok'); renderPage();
            } catch (error) { setSave(error.message, 'err'); }
          }, 'primary')) : null,
          !d.tls && d.https_error ? h('p', { class: 'result err' }, d.https_error) : null,
          d.tls && !d.page_encrypted ? h('div', { class: 'actions' }, h('a', { class: 'btn small', href: 'https://' + location.hostname + ':' + d.tls.port + '/#security' }, t('Open the encrypted address'))) : null,
          sw(t('AuraGuard'), d.auraguard_enabled !== false, async (on) => {
            try {
              store.security = await api('/api/v1/security', { method: 'PUT', body: { auraguard_enabled: on } });
              setSave(t('Saved'), 'ok'); renderPage();
            } catch (error) { setSave(error.message, 'err'); renderPage(); }
          }, t('Takes effect when AuraCore restarts.')),
          d.tls ? sw(t('Only encrypted connections'), !!d.require_tls, async (on) => {
            if (on && !confirm(t('Aura devices with an old app lose their connection until the app is updated. Turn on?'))) { renderPage(); return; }
            store.security = await api('/api/v1/security', { method: 'PUT', body: { require_tls: on } });
            setSave(t('Saved'), 'ok'); renderPage();
          }, t('Turn on when every Aura device has the new app (the list above shows which do not).')) : null),
        twoFactorCard(),
        card({ title: t('Recent security events'), sub: t('Refused logins, lock-outs and refused requests'), cls: 'wide' },
          events.length ? h('div', { class: 'rows' }, events.slice(0, 50).map((e) => h('div', { class: 'row' },
            h('div', {}, h('div', { class: 'row-title' }, evText[e.kind] || e.kind), h('div', { class: 'row-sub mono' }, e.from + (e.detail ? ' · ' + e.detail : ''))),
            h('span', { class: 'val' }, fmtDate(e.at))))) : empty(t('Nothing has happened yet.')),
          h('div', { class: 'actions' }, btn(t('Refresh'), refreshSecurity, 'small'))),
      ];
    },
    library() {
      const mm = store.mm;
      if (!mm) { refreshMM(true); return [card({ title: 'AuraMediaEngine' }, empty(t('Loading …')))]; }
      const st = mm.status, L = store.mmLib, s = st.stats || {};
      const ready = st.enabled && (st.folders || []).length > 0;
      if (!ready) L.section = 'settings'; // stays on Settings while the module is being set up, also after turning it on
      const section = L.section || 'library';
      const tabs = h('div', { class: 'wide-row mm-tabs' }, h('div', { class: 'room-pills', role: 'tablist' },
        [['library', t('Library')], ['settings', t('Settings')], ['tidy', t('Tidy my files')]].map(([id, label]) =>
          h('button', { type: 'button', role: 'tab', class: 'room-pill', 'aria-pressed': String(section === id), 'aria-selected': String(section === id), disabled: !ready && id !== 'settings' ? '' : null,
            onClick: () => { L.section = id; renderPage(); } }, label))));
      if (section === 'tidy') return [tabs, tidyCard(st)];
      if (section === 'settings') return [tabs, ...mmSettings(st, s), ...(st.enabled ? filmsTvCards() : []), uploadCard()].filter(Boolean);

      const views = [['movies', t('Films'), s.movies], ['shows', t('Series'), s.shows], ['home', t('Home videos'), s.home_videos], ['music', t('Music videos'), s.music_videos], ['unsorted', t('Unsorted'), s.unsorted]];
      const q = input(L.q, null, { type: 'search', placeholder: t('Search') });
      let timer;
      q.addEventListener('input', () => { clearTimeout(timer); timer = setTimeout(async () => { L.q = q.value.trim(); await loadMMLib(); renderPage(); const el = document.querySelector('.mm-search input'); if (el) { el.focus(); el.setSelectionRange(el.value.length, el.value.length); } }, 300); });
      const items = L.items;
      const list = L.view === 'home' || L.view === 'music' || L.view === 'unsorted'
        ? h('div', { class: 'rows' }, (items || []).map((f) => h('button', { type: 'button', class: 'row clip-row', onClick: () => openMM(f.id) },
          h('div', {}, h('div', { class: 'row-title' }, [f.artist, f.title].filter(Boolean).join(' – ') || '–'),
            h('div', { class: 'row-sub' }, [f.date ? fmtDate(f.date) : '', fmtDur(f.duration_ms), f.quality, f.rel].filter(Boolean).join(' · '))),
          h('span', { class: 'val' }, fmtSize(f.size)))))
        : h('div', { class: 'poster-grid' }, (items || []).map((m) => posterFig(m, () => openMM(m.id))));
      if (L.open && L.detail && !document.getElementById('mm-overlay')) queueMicrotask(showMMDetail);
      return [tabs, uploadCard(), card({ title: t('Library'), cls: 'wide mm-library',
        sub: [tn(s.movies || 0, '{n} film', '{n} films'), tn(s.shows || 0, '{n} series', '{n} series'), fmtSize(s.bytes), st.scanning ? t('Scanning') : ''].filter(Boolean).join(' · '),
        head: h('div', { class: 'mm-search' }, q) },
        L.q.length >= 2 ? null : h('div', { class: 'room-pills' }, views.map(([id, label, n]) => h('button', { type: 'button', class: 'room-pill', 'aria-pressed': String(L.view === id),
          onClick: async () => { L.view = id; L.items = null; renderPage(); await loadMMLib(); renderPage(); } }, label, h('span', { class: 'count' }, num(n || 0))))),
        items == null ? empty(t('Loading …')) : items.length ? list : empty(L.q ? t('No results.') : t('Nothing here yet.')))];
    },
    overview() {
      const editing = !!store.editHome;
      const ids = homeModules().filter(cardOn);
      const cards = ids.map((id) => {
        const el = MODULES[id] && MODULES[id].render();
        if (el && !editing) {
          const at = ids.indexOf(id), moveTo = (to) => { const list = ids.filter((x) => x !== id); list.splice(Math.max(0, to), 0, id); saveDashboard({ ...dash(), modules: list }); };
          addMenu(el, [
            MODULES[id].page ? [t('Open'), () => go(MODULES[id].page)] : null,
            at > 0 ? [t('Move up'), () => moveTo(at - 1)] : null,
            at < ids.length - 1 ? [t('Move down'), () => moveTo(at + 1)] : null,
            [t('Remove from home screen'), () => saveDashboard({ ...dash(), modules: ids.filter((x) => x !== id) }), 'danger'],
          ]);
        }
        return el ? (editing ? editableModule(id, el, ids) : el) : (editing ? editableModule(id, card({ title: MODULES[id].name() }, empty(t('Nothing to show yet.'))), ids) : null);
      });
      const bar = h('div', { class: 'wide-row home-bar' },
        h('div', { class: 'actions' }, editing
          ? [btn(t('Done'), () => { store.editHome = false; renderPage(); }, 'primary'),
            btn(t('Reset to default'), async () => {
              if (!confirm(t('Put the home screen back to the default modules and remove all shortcuts?'))) return;
              await saveDashboard({ modules: null, shortcuts: [] });
            })]
          : btn(t('Edit home screen'), () => { store.editHome = true; renderPage(); }, 'small')));
      const hidden = Object.keys(MODULES).filter((id) => !ids.includes(id) && cardOn(id) && MODULES[id].available());
      const add = editing && hidden.length ? card({ title: t('Add a module'), sub: t('Pick what the home screen shows') },
        h('div', { class: 'rows' }, hidden.map((id) => h('div', { class: 'row' },
          h('div', {}, h('div', { class: 'row-title' }, MODULES[id].name()), h('div', { class: 'row-sub' }, MODULES[id].about())),
          btn(t('Add'), () => saveDashboard({ ...dash(), modules: [...ids, id] }), 'small primary'))))) : null;
      return [...overviewTop(), bar, ...cards, add];
    },

    power() {
      const e = store.energy || { today: [], tomorrow: [], chargers: [], tibber: {}, easee: {}, zaptec: {} };
      const tb = e.tibber || {};
      const zone = select([['', t('Not set')], ...ZONES()], e.zone || '', (v) => energyPut('/api/v1/energy/price', { zone: v, include_vat: e.include_vat }, t('Saved')));
      const priceCard = card({ title: t('Power price'), sub: e.zone ? (ZONES().find(([z]) => z === e.zone) || [, e.zone])[1] : t('Spot price per hour'), cls: 'wide',
        head: e.now ? pill(kr(e.now.nok_per_kwh) + ' kr/kWh', 'ok') : null },
        h('div', { class: 'fields' }, field(t('Price zone'), zone),
          sw(t('Include VAT (25 %)'), !!e.include_vat, (on) => energyPut('/api/v1/energy/price', { zone: e.zone || '', include_vat: on }, t('Saved')), t('Northern Norway (NO4) has no VAT on power.'))),
        e.price_error ? h('span', { class: 'result err' }, e.price_error) : null,
        e.zone ? big(e.now ? kr(e.now.nok_per_kwh) : '–', 'kr/kWh ' + t('right now')) : empty(t('Pick your price zone to see the price per hour.')),
        e.today.length ? h('div', {}, subhead(t('Today')), priceBars(e.today)) : null,
        e.tomorrow.length ? h('div', {}, subhead(t('Tomorrow')), priceBars(e.tomorrow)) : e.zone ? h('div', { class: 'muted', style: 'font-size:13px' }, t('Tomorrow\'s prices come around 13:00.')) : null,
        h('div', { class: 'muted', style: 'font-size:12px' }, t('Spot price without grid rent. Prices from hvakosterstrommen.no.')));

      const tibberToken = secretInput(tb.configured);
      const tibberCard = card({ title: 'Tibber', sub: tb.home || t('Price incl. taxes, consumption and Pulse'), head: tb.connected ? pill(t('Connected'), 'ok') : tb.configured ? pill(t('Error'), 'err') : pill(t('Not set up')) },
        tb.connected ? h('div', { class: 'rows' },
          tb.live_w != null ? row(t('Using now'), Math.round(tb.live_w).toLocaleString(lang) + ' W') : null,
          tb.price_now != null ? row(t('Your price now'), kr(tb.price_now) + ' kr/kWh') : null,
          tb.consumption && tb.consumption.length ? row(t('Last 24 hours'), kr(tb.consumption.reduce((a, x) => a + x.kwh, 0)) + ' kWh · ' + kr(tb.consumption.reduce((a, x) => a + x.cost, 0)) + ' kr') : null) : null,
        tb.error ? h('span', { class: 'result err' }, tb.error) : null,
        empty(t('Make a personal access token on developer.tibber.com and paste it here.')),
        field(t('Access token'), tibberToken),
        h('div', { class: 'actions' },
          btn(t('Connect'), () => tibberToken.value.trim() && energyPut('/api/v1/energy/tibber', { token: tibberToken.value.trim() }, t('Connected')), 'primary'),
          tb.configured ? btn(t('Disconnect'), async () => { await api('/api/v1/energy/tibber', { method: 'DELETE' }); await refreshEnergy(); renderPage(); }, 'danger') : null));

      const account = (name, path, a) => {
        const user = input(a.user || '', null, { placeholder: t('E-mail') });
        const pass = h('input', { class: 'input', type: 'password', autocomplete: 'new-password', 'data-lpignore': 'true', 'data-1p-ignore': '', placeholder: t('Password') });
        return card({ title: name, sub: t('EV charger'), head: a.configured ? (a.error ? pill(t('Error'), 'err') : pill(t('Connected'), 'ok')) : pill(t('Not set up')) },
          a.error ? h('span', { class: 'result err' }, a.error) : null,
          h('div', { class: 'fields' }, field(t('E-mail'), user), field(t('Password'), pass)),
          h('div', { class: 'actions' },
            btn(t('Connect'), () => user.value.trim() && pass.value && energyPut(path, { user: user.value.trim(), password: pass.value }, t('Connected')), 'primary'),
            a.configured ? btn(t('Disconnect'), async () => { await api(path, { method: 'DELETE' }); await refreshEnergy(); renderPage(); }, 'danger') : null));
      };
      return [priceCard, ...e.chargers.map(chargerCard), tibberCard,
        account('Easee', '/api/v1/energy/easee', e.easee || {}), account('Zaptec', '/api/v1/energy/zaptec', e.zaptec || {})];
    },

    home() {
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
          dirigeraCard(),
          tuyaCard(),
          mqttCard(),
          mediaCard(),
          bridgeCard(),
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
      const of = (...kinds) => list.filter((d) => kinds.includes(d.kind));
      const doors = list.filter((d) => d.kind === 'sensor' && d.device_class === 'door');
      const sensors = list.filter((d) => d.kind === 'sensor' && d.device_class !== 'door');
      const known = ['light', 'climate', 'lock', 'camera', 'doorbell', 'media', 'sensor', 'switch', 'fan', 'cover', 'scene'];
      const cards = [
        lightingCard(of('light')),
        climateCard(of('climate')),
        securityCard(of('lock'), doors, of('camera', 'doorbell')),
        automationsCard(scenes),
        automationListCard(),
        speakersCard(of('media')),
        sensorsCard(sensors),
        switchesCard(of('switch', 'fan', 'cover')),
        ...list.filter((d) => !known.includes(d.kind)).map(deviceTile),
      ].filter(Boolean);
      return [
        store.room ? roomHeader(store.room) : null,
        h('div', { class: 'wide-row page-bar' },
          h('div', { class: 'room-pills', role: 'group', 'aria-label': t('Rooms') }, roomPill(t('All rooms'), ''), hm.rooms.map((r) => roomPill(r, r))),
          h('button', { type: 'button', class: 'btn primary', onClick: () => go('integrations') }, svg('M12 5v14M5 12h14'), t('Add device'))),
        ...(cards.length ? cards : [card({ title: t('No devices'), cls: 'wide' }, empty(t('Home Assistant has no lights, switches or sensors in this room.')))]),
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
          field(t('Music folder'), pathInput(cfg.music_dir, (v) => saveSettings((c) => { c.music_dir = v; }), '/path/to/music')),
          field(t('Audio quality'), select([['High Quality', t('High quality')], ['Original', t('Original (FLAC)')], ['Standard', t('Standard (320 kbps MP3)')]],
            cfg.music_quality, (v) => saveSettings((c) => { c.music_quality = v; }))),
          h('div', { class: 'actions' }, lib ? btn(t('Scan now'), scanLibrary) : null, linkBtn(t('Open library'), '/library'))),

        ...(store.mm ? mmSettings(store.mm.status, store.mm.status.stats || {}).slice(0, 2) : (refreshMM(false), [card({ title: t('Films and series') }, empty(t('Loading …')))])),
        card({ title: t('Films and series'), sub: t('More settings') },
          sw(t('Subtitles'), cfg.subtitles_enabled !== false, (on) => saveSettings((c) => { c.subtitles_enabled = on; })),
          h('p', { class: 'help' }, t('Playback, age limits, TMDB and tidying are under Media library → Settings.')),
          h('div', { class: 'actions' }, btn(t('Go to Media library'), () => { store.mmLib.section = 'settings'; go('library'); }))),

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

    devices() {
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
      async function editProfileAccess(device) {
        try {
          const answer = await api('/api/v1/profiles');
          const profiles = new Map([['p_admin', t('Main profile')]]);
          for (const profile of answer.profiles || []) profiles.set(profile.profile_id, profile.name);
          const granted = device.sync_profiles ?? ['p_admin'];
          const choices = new Map();
          const items = [...new Set([...granted, ...profiles.keys()])].filter((id) => profiles.has(id)).map((id) => {
            const checkbox = h('input', { type: 'checkbox', checked: granted.includes(id) });
            choices.set(id, checkbox);
            return h('label', { class: 'row' }, checkbox, h('span', {}, profiles.get(id)));
          });
          const manage = h('input', { type: 'checkbox', checked: device.can_manage_profiles });
          const feedback = h('p', { class: 'help', role: 'status' });
          const dialog = h('dialog', { class: 'card profile-access-dialog', 'aria-label': t('Profile access') });
          const save = btn(t('Save'), async () => {
            save.disabled = true;
            try {
              await api('/api/v1/admin/devices/' + encodeURIComponent(device.id) + '/profiles', {
                method: 'PUT', headers: { 'X-Aura-Profile-Management': '1' },
                body: { profiles: [...choices].filter(([, box]) => box.checked).map(([id]) => id), manage_profiles: manage.checked },
              });
              dialog.close();
              await refreshDevices();
              setSave(t('Saved'), 'ok');
            } catch (e) {
              feedback.textContent = e.message || t('Could not save');
              save.disabled = false;
            }
          }, 'primary');
          dialog.append(h('h3', {}, t('Profile access'), ' · ', device.name || device.id),
            h('p', { class: 'help' }, t('Selected profiles can sync on this device.')),
            h('div', { class: 'rows' }, items),
            h('label', { class: 'row' }, manage, h('span', {}, t('Allow this device to manage all profiles'))),
            feedback, h('div', { class: 'actions' }, btn(t('Cancel'), () => dialog.close()), save));
          dialog.addEventListener('close', () => dialog.remove(), { once: true });
          document.body.append(dialog);
          dialog.showModal();
        } catch (e) { handleError(e, t('Could not load')); }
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
            h('div', { class: 'row-sub' }, [n.device_type ? deviceType(n.device_type) : null, n.platform, n.tailnet_tag || (n.tags || []).join(', '), n.hostname, (n.addresses || [])[0], n.os,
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
          empty(t('Scan the QR code in the app, or enter the six-digit code. Both methods expire after a short while.')),
          codeView(),
          h('div', { class: 'actions' }, btn(store.code ? t('New QR and code') : t('Show QR and pairing code'), newCode, 'primary'))),

        card({ title: t('Paired devices'), sub: tn(list.length, '{n} device', '{n} devices'), cls: 'wide' },
          list.length ? h('div', { class: 'rows' }, list.map((d) => h('div', { class: 'row' },
            h('div', {},
              h('div', { class: 'row-title' }, d.name || d.id),
              h('div', { class: 'row-sub' }, [deviceType(d.type), d.platform, d.tailnet_tag, t('paired {date}', { date: fmtDate(d.paired_at) }),
                d.paired_via && d.paired_via !== 'admin' ? t('invited by {name}', { name: byId[d.paired_via] || d.paired_via }) : null].filter(Boolean).join(' · '))),
            h('div', { class: 'tags' }, perms(d).map((p) => h('span', { class: 'tag' }, p)),
              d.tailnet_blocked ? h('span', { class: 'tag' }, t('Tailscale blocked')) : null),
            h('div', { class: 'actions' },
              btn(t('Profile access'), () => editProfileAccess(d), 'small'),
              store.state?.auraguard_pairing ? btn(t('AuraGuard pairing'), async () => {
                try {
                  const offer = await api('/api/v1/admin/devices/' + encodeURIComponent(d.id) + '/auraguard/offer', {
                    method: 'POST', headers: { 'X-Aura-Profile-Management': '1' },
                  });
                  prompt(t('Copy this one-time offer to AuraBox on the selected device.'), JSON.stringify(offer));
                } catch (error) { setSave(error.message, 'err'); }
              }, 'small') : null,

              String(d.type).toUpperCase() === 'TV' ? btn(
                d.can_maintain ? t('Revoke TV maintenance') : t('Allow TV maintenance'), async () => {
                  if (!d.can_maintain && !confirm(t('Allow this TV to restart AuraCore, make backups and read recent errors?'))) return;
                  await deviceAction('/api/v1/admin/devices/' + encodeURIComponent(d.id) + '/maintenance', 'PUT', { enabled: !d.can_maintain },
                    t('Saved'));
                }, 'small') : null,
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

    sync() {
      const cfg = store.settings || {};
      const profiles = store.profiles;
      const statsBox = h('div', { class: 'fields' });
      const pick = profiles && profiles.length ? (store.syncProfile || profiles[0].profile_id) : 'p_admin';

      async function loadProfileState(id) {
        store.syncProfile = id;
        statsBox.replaceChildren(empty(t('Loading …')));
        try {
          const st = await api('/api/v1/profiles/' + encodeURIComponent(id) + '/state');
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
                return h('div', { class: 'row' },
                  h('div', {}, h('div', { class: 'row-title' }, p.name),
                    h('div', { class: 'row-sub' }, p.profile_id)));
              }))),
      ];
    },

    integrations() {
      const cfg = store.settings || {}, tsCfg = cfg.tailscale || {}, ts = store.ts || {};
      const setTs = (fn) => saveSettings((c) => { c.tailscale = c.tailscale || {}; fn(c.tailscale); }).then(async (saved) => { store.ts = await tryApi('/api/v1/tailscale/status'); if (saved === false) renderPage(); });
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

      function tailscaleSettingsCard() {
        return card({ title: 'Tailscale', sub: t('Remote access without opening ports'), head: pill(ts.running ? t('Connected') : tsCfg.enabled ? t('Connecting') : t('Off'), ts.running ? 'ok' : tsCfg.enabled ? 'warn' : '') },
          sw(t('{name} on', { name: 'Tailscale' }), !!tsCfg.enabled, (on) => setTs((x) => { x.enabled = on; })),
          field(t('Machine name'), input(tsCfg.hostname, (v) => setTs((x) => { x.hostname = v; }), { placeholder: 'auracore' })),
          secret(t('Auth key'), !!tsCfg.auth_key, (v) => setTs((x) => { x.auth_key = v; })),
          sw('HTTPS', !!tsCfg.https, (on) => setTs((x) => { x.https = on; }), t('Needs MagicDNS and HTTPS certificates turned on in the Tailscale admin console (the DNS page). No OAuth client is needed for it.')),
          h('div', { class: 'muted', style: 'font-size:13px' }, t('This is all remote access needs: install the Tailscale app on the phone, tablet or TV and sign in to the same tailnet.')),
          h('details', { class: 'more', open: tsCfg.oauth_client_id ? '' : null },
            h('summary', {}, t('Optional: built-in Tailscale for Aura devices')),
            h('div', { class: 'muted', style: 'font-size:13px' }, t('Only needed if paired AuraBox and AuraAmp devices should reach AuraCore away from home without the Tailscale app. To use it, create an OAuth client in the Tailscale admin console under Settings → OAuth clients with write access to Auth Keys and Devices Core, and the device tag.')),
            field(t('OAuth client ID'), input(tsCfg.oauth_client_id, (v) => setTs((x) => { x.oauth_client_id = v.trim(); }))),
            secret(t('OAuth client secret'), !!tsCfg.oauth_client_secret, (v) => setTs((x) => { x.oauth_client_secret = v.trim(); })),
            field(t('Device tag'), input(tsCfg.device_tag, (v) => setTs((x) => { x.device_tag = v.trim(); }), { placeholder: 'tag:desktop' })),
            h('div', { class: 'inline' }, btn(t('Test'), testOAuth), oauthOut)),
          ts.running ? h('div', { class: 'rows' }, ts.magic_dns ? row(t('Address'), ts.magic_dns) : null, ts.ip ? row('IP', ts.ip) : null) : null,
          ts.error ? h('span', { class: 'result err' }, ts.error) : null);
      }
      const choices = [
        ['homeassistant', 'Home Assistant', () => [homeSetupCard()]],
        ['hue', 'Philips Hue', () => [hueSetupCard()]],
        ['matter', 'Matter', () => [matterCard()]],
        ['nest', 'Google Nest', () => [nestCard()]],
        ['dirigera', 'IKEA DIRIGERA', () => [dirigeraCard()]],
        ['tuya', 'Tuya', () => [tuyaCard()]],
        ['mqtt', 'MQTT', () => [mqttCard()]],
        ['media', 'Speakers and TVs', () => [mediaCard()]],
        ['bridge', 'Google and Apple', () => [bridgeCard()]],
        ['info', 'External sources', () => [infoCard()]],
        ['tailscale', 'Tailscale', () => [tailscaleSettingsCard()]],
      ];
      const saved = localStorage.getItem('aura.integrationTab');
      const selected = choices.find(([id]) => id === saved) || choices[0];
      function selectIntegration(id, focus = false) {
        localStorage.setItem('aura.integrationTab', id);
        renderPage();
        if (focus) queueMicrotask(() => document.getElementById('integration-tab-' + id)?.focus());
      }
      const navigation = h('div', { class: 'wide-row mm-tabs' },
        h('div', { class: 'room-pills', role: 'tablist', 'aria-label': t('Integrations') },
          choices.map(([id, label], index) => h('button', {
            type: 'button', id: 'integration-tab-' + id, role: 'tab', class: 'room-pill',
            tabindex: selected[0] === id ? '0' : '-1', 'aria-selected': String(selected[0] === id),
            'aria-controls': 'integration-panel', onClick: () => selectIntegration(id, true),
            onKeydown: (event) => {
              const next = event.key === 'ArrowRight' ? (index + 1) % choices.length
                : event.key === 'ArrowLeft' ? (index + choices.length - 1) % choices.length
                : event.key === 'Home' ? 0 : event.key === 'End' ? choices.length - 1 : -1;
              if (next >= 0) { event.preventDefault(); selectIntegration(choices[next][0], true); }
            },
          }, t(label)))));
      return [navigation, h('div', { id: 'integration-panel', role: 'tabpanel',
        class: 'grid wide', 'aria-labelledby': 'integration-tab-' + selected[0] },
        ...selected[2]().filter(Boolean))];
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
      if (!store.backup) tryApi('/api/v1/backup').then((d) => { if (d) { store.backup = d; if (store.tab === 'system') renderPage(); } });
      return [
        backupCard(),
        restoreCard(),
        modulesCard(),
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

  /** The parts of AuraCore that can be switched on and off. */
  function modulesCard() {
    const list = store.modules || [];
    if (!list.length) return null;
    return card({ title: t('Modules'), sub: t('Parts of AuraCore you can switch on and off') },
      ...list.map((m) => {
        const [name, about] = MODULE_TEXT[m.id] ? MODULE_TEXT[m.id]() : [m.name, ''];
        const page = MODULE_PAGE[m.id];
        return h('div', { class: 'module-row' }, sw(name, m.enabled, async (on) => {
          try {
            const d = await api('/api/v1/modules/' + encodeURIComponent(m.id), { method: 'PUT', body: { enabled: on } });
            store.modules = d.modules || [];
            if (m.id === 'energy') store.energy = on ? await tryApi('/api/v1/energy') : null;
            if (m.id === 'home') store.home = on ? await tryApi('/api/v1/home') : null;
            if (m.id === 'media') await load();
            if (m.id === 'dns') store.dns = null;
            setSave(t('Saved'), 'ok');
          } catch (e) {
            if (e instanceof LoginNeeded) return showLogin();
            setSave(e.message, 'err');
          }
          renderTabs(); renderPage();
        }, about),
        m.enabled && page ? btn(t('Settings') + ' ›', () => go(page), 'small') : null);
      }));
  }
  // Where each module's own settings are.
  const MODULE_PAGE = { home: 'integrations', media: 'library', energy: 'power', dns: 'dnsfilter' };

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
      const res = await fetch('/api/v1/login', { method: 'POST', cache: 'no-store', credentials: 'same-origin', headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ username: f.username.value, password: f.password.value, code: f.code.value.trim() }) });
      const data = await res.json().catch(() => ({}));
      if (!res.ok) {
        if (data.error === 'code_needed' || data.error === 'wrong_code') {
          $('#login-code').hidden = false;
          f.code.value = '';
          f.code.focus();
          $('#login-error').textContent = data.error === 'code_needed' ? t('Enter the code from your authenticator app, or a recovery code.') : t('The code is wrong or already used.');
          return;
        }
        $('#login-error').textContent = res.status === 401 ? t('Wrong user name or password.') : (data.detail || data.error || 'HTTP ' + res.status);
        return;
      }
      f.password.value = '';
      f.code.value = '';
      $('#login-code').hidden = true;
      await load();
    } catch (e) {
      $('#login-error').textContent = e.message;
    }
  });

  // ---- Start -----------------------------------------------------------------

  function tick() {}

  // ---- Top bar: search, notifications, account ----------------------------------------------------------------

  // Search finds pages, rooms, devices, scenes and films. Enter with nothing found asks AuraCore (the assistant).
  function searchResults(q) {
    q = q.trim().toLowerCase();
    if (!q) return [];
    const hm = store.home || {}, out = [];
    const has = (x) => (x || '').toLowerCase().includes(q);
    for (const [id, label] of tabs()) if (has(t(label))) out.push([t(label), t('Page'), () => go(id)]);
    for (const r of hm.rooms || []) if (has(r)) out.push([r, t('Room'), () => { store.room = r; go('home'); }]);
    for (const d of hm.scenes || []) if (has(d.name)) out.push([d.name, t('Scene'), () => runScene(d)]);
    for (const d of hm.devices || []) if (has(d.name)) out.push([d.name, [d.room, homeState(d)].filter(Boolean).join(' · '), () => { store.room = d.room || ''; go('home'); }]);
    const mh = store.mediaHome;
    for (const m of mh ? [...(mh.recent_movies || []), ...(mh.recent_shows || [])] : []) if (has(m.title)) out.push([m.title, t('Film or series'), () => { go('library'); openMM(m.id); }]);
    return out.slice(0, 8);
  }
  function closePops(except) {
    for (const [pop, btnId] of [['#search-pop', '#search-input'], ['#bell-pop', '#bell'], ['#me-pop', '#me']]) {
      if (pop === except) continue;
      $(pop).hidden = true;
      $(btnId).setAttribute('aria-expanded', 'false');
    }
  }
  function showSearch() {
    const q = $('#search-input').value, list = searchResults(q), pop = $('#search-pop');
    if (!q.trim()) { pop.hidden = true; $('#search-input').setAttribute('aria-expanded', 'false'); return; }
    const pick = (fn) => { $('#search-input').value = ''; pop.hidden = true; fn(); };
    pop.replaceChildren(
      ...list.map(([title, sub, fn]) => h('button', { type: 'button', class: 'pop-item', role: 'option', onClick: () => pick(fn) }, h('b', {}, title), h('small', {}, sub))),
      h('button', { type: 'button', class: 'pop-item ask', onClick: () => pick(() => { toggleQuick(true); ask(q); }) },
        h('b', {}, t('Ask AuraCore: “{q}”', { q: q.trim() })), h('small', {}, t('Status, devices, music and more'))));
    closePops('#search-pop');
    pop.hidden = false;
    $('#search-input').setAttribute('aria-expanded', 'true');
  }
  $('#search-input').addEventListener('input', showSearch);
  $('#search-input').addEventListener('keydown', (ev) => {
    if (ev.key === 'Escape') { ev.target.value = ''; showSearch(); }
    if (ev.key === 'Enter') { const first = $('#search-pop .pop-item'); if (first) first.click(); }
    if (ev.key === 'ArrowDown') { const first = $('#search-pop .pop-item'); if (first) { ev.preventDefault(); first.focus(); } }
  });

  const EVENT_TEXT = () => ({
    'home.added': t('New device'), 'home.removed': t('Device removed'), 'home.chime': t('Doorbell rang'), 'home.person': t('Person seen'),
    'home.motion': t('Motion'), 'media.play': t('Started playing'), 'link.paired': t('Device paired'), 'link.removed': t('Device removed'),
    'guard.login_failed': t('Wrong password'), 'guard.login_locked': t('Login locked'), 'guard.pairing_failed': t('Wrong pairing code'),
    'guard.cross_site': t('Request from another site refused'), 'core.module': t('Module switched'), 'guard.new_device': t('New device on the network'),
  });
  // eventLine is one event in words: "Module switched · AuraHome on", "New device · Taklampe".
  function eventLine(e, known) {
    const d = e.data || {};
    if (e.kind === 'core.module') {
      const m = (store.modules || []).find((x) => x.id === e.subject);
      return known[e.kind] + ' · ' + (m ? m.name : e.subject) + ' ' + (d.enabled ? t('on') : t('off'));
    }
    const what = d.device_name || d.name || d.title || (e.kind === 'guard.new_device' ? d.ip : '');
    return known[e.kind] + (what ? ' · ' + what : '');
  }
  async function showBell() {
    const pop = $('#bell-pop');
    if (!pop.hidden) { closePops(); return; }
    closePops('#bell-pop');
    const draw = (events) => {
      const alerts = computeAlerts();
      const known = EVENT_TEXT();
      const evs = (events || []).filter((e) => known[e.kind]).slice(0, 10);
      pop.replaceChildren(
        h('div', { class: 'pop-head' }, t('Notifications')),
        ...alerts.map(([text, tab]) => h('button', { type: 'button', class: 'pop-item alert', onClick: () => { closePops(); go(tab); } }, h('b', {}, text), h('small', {}, t('Needs attention')))),
        ...evs.map((e) => e.kind === 'guard.new_device' && moduleOn('dns')
          ? h('button', { type: 'button', class: 'pop-item', onClick: () => { closePops(); go('dnsfilter'); } }, h('b', {}, eventLine(e, known)), h('small', {}, fmtDate(e.at)))
          : h('div', { class: 'pop-item quiet' },
            h('b', {}, eventLine(e, known)),
            h('small', {}, fmtDate(e.at)))),
        !alerts.length && !evs.length ? h('p', { class: 'empty pop-empty' }, t('Nothing new.')) : '',
        h('button', { type: 'button', class: 'pop-item more', onClick: () => { closePops(); go('security'); } }, h('b', {}, t('See everything in AuraGuard'))));
    };
    draw(store.events);
    pop.hidden = false;
    $('#bell').setAttribute('aria-expanded', 'true');
    const d = await tryApi('/api/v1/eventlog?limit=40');
    if (d) { store.events = d.events; if (!pop.hidden) draw(d.events); }
  }
  function showMe() {
    const pop = $('#me-pop');
    if (!pop.hidden) { closePops(); return; }
    closePops('#me-pop');
    const st = store.state || {}, cfg = store.settings || {};
    pop.replaceChildren(
      h('div', { class: 'pop-head' }, h('b', {}, (cfg.admin && cfg.admin.username) || t('Administrator')), h('small', {}, cfg.server_name || st.server_name || 'AuraCore')),
      h('label', { class: 'pop-field' }, h('span', {}, t('Language')), select(LANGS.map(([c, n]) => [c, n]), lang, setLang)),
      h('button', { type: 'button', class: 'pop-item', onClick: () => { closePops(); toggleQuick(true); } }, h('b', {}, t('Ask AuraCore'))),
      h('button', { type: 'button', class: 'pop-item', onClick: () => { closePops(); go('security'); } }, h('b', {}, 'AuraGuard')),
      h('button', { type: 'button', class: 'pop-item danger', onClick: logout }, h('b', {}, t('Log out'))));
    pop.hidden = false;
    $('#me').setAttribute('aria-expanded', 'true');
  }
  $('#bell').addEventListener('click', showBell);
  $('#me').addEventListener('click', showMe);
  $('#gear').addEventListener('click', () => go('system'));
  document.addEventListener('click', (ev) => {
    if (!ev.target.closest('.pop-wrap, .search')) closePops();
    if (!$('#quick').hidden && !ev.target.closest('#quick, .search, .pop-wrap')) toggleQuick(false);
  });
  document.addEventListener('keydown', (ev) => { if (ev.key === 'Escape') closePops(); });
  $('#quick').addEventListener('keydown', (ev) => { if (ev.key === 'Escape') { toggleQuick(false); $('#search-input').focus(); } });
  window.addEventListener('hashchange', () => go(location.hash.slice(1)));
  { const h0 = OLD_TABS[location.hash.slice(1)] || location.hash.slice(1); store.tab = TABS.some(([id]) => id === h0) ? h0 : 'overview'; if (h0 !== location.hash.slice(1)) history.replaceState(null, '', '#' + store.tab); }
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
    if (store.tab === 'overview') { if (ticks % 6 === 0) load(); }
    // Live-ish smart home: refresh every 10 s while the Home page is open, unless a slider is being dragged.
    else if (store.tab === 'home' && homeReady() && !document.activeElement.matches('input, select')) {
      const before = JSON.stringify({ ...store.home, updated_at: 0 });
      await refreshHome();
      // Redraw only when something changed, so a click is never lost to a redraw.
      if (store.tab === 'home' && JSON.stringify({ ...store.home, updated_at: 0 }) !== before) renderPage();
    }
  }, 10_000);
  load();
})();

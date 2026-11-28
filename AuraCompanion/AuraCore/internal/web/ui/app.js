// AuraCore dashboard. Plain JS, no build step. Uses only the existing /api/v1 endpoints.
// All text from the server goes in via textContent (h() below), never innerHTML.
'use strict';
(() => {
  const $ = (sel) => document.querySelector(sel);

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
    ['oversikt', 'Oversikt'], ['hjem', 'Hjem'], ['media', 'Media'], ['enheter', 'Enheter'],
    ['synk', 'Synk'], ['integrasjoner', 'Integrasjoner'], ['system', 'System'],
  ];
  const store = { tab: 'oversikt', needLogin: false, code: null, syncProfile: null, syncState: null, logs: null };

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
    const [state, settings, aio, lib, ts, profiles] = await Promise.all([
      tryApi('/api/v1/state'), tryApi('/api/v1/settings'), tryApi('/api/v1/admin/aiostreams/config'),
      tryApi('/api/v1/admin/library'), tryApi('/api/v1/tailscale/status'), tryApi('/api/v1/sync/manage/profiles'),
    ]);
    if (state && !state.setup_complete) { location.href = '/setup'; return; }
    Object.assign(store, { state, settings, aio, lib, ts, profiles: profiles ? profiles.profiles || [] : null });
    if (store.needLogin) { showLogin(); return; }
    $('#login').hidden = true;
    render();
  }

  async function saveSettings(mutate) {
    if (!store.settings) return;
    const next = structuredClone(store.settings);
    mutate(next);
    setSave('Lagrer …');
    try {
      store.settings = await api('/api/v1/settings', { method: 'PUT', body: next });
      setSave('Lagret', 'ok');
      renderHero();
    } catch (e) { handleError(e, 'Kunne ikke lagre'); }
  }

  async function saveAIO(mutate, debrid) {
    const cur = (store.aio && store.aio.aiostreams) || {};
    const next = {
      enabled: cur.enabled ?? true, sync_on_pairing: cur.sync_on_pairing ?? true,
      max_resolution: cur.max_resolution || '', preferred_audio: cur.preferred_audio || '',
      preferred_subtitles: cur.preferred_subtitles || '', enabled_scrapers: cur.enabled_scrapers || [],
      sorter_keys: cur.sorter_keys || [], filter_dupes: cur.filter_dupes ?? true,
    };
    if (mutate) mutate(next);
    setSave('Lagrer …');
    try {
      store.aio = await api('/api/v1/admin/aiostreams/config', {
        method: 'PUT', body: debrid ? { debrid_accounts: debrid } : { aiostreams: next },
      });
      setSave('Lagret', 'ok');
    } catch (e) { handleError(e, 'Kunne ikke lagre'); }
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

  function btn(label, onClick, cls = '') {
    const b = h('button', { type: 'button', class: 'btn ' + cls }, label);
    b.addEventListener('click', async () => {
      b.disabled = true;
      try { await onClick(b); } catch (e) { handleError(e, 'Feil'); } finally { b.disabled = false; }
    });
    return b;
  }
  const linkBtn = (label, href, cls = '') => h('a', { class: 'btn ' + cls, href }, label);

  function sw(label, checked, onToggle, help) {
    const b = h('button', { type: 'button', role: 'switch', class: 'switch', 'aria-checked': String(!!checked), 'aria-label': label });
    b.addEventListener('click', () => {
      const on = b.getAttribute('aria-checked') !== 'true';
      b.setAttribute('aria-checked', String(on));
      onToggle(on);
    });
    return h('div', { class: 'switch-row' }, h('div', {}, h('div', { class: 'label' }, label), help ? h('div', { class: 'help' }, help) : null), b);
  }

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

  function secret(label, isSet, onSave) {
    return field(label, input('', (v) => { if (v) onSave(v); }, { type: 'password', placeholder: isSet ? 'Lagret – skriv for å bytte' : 'Ikke satt' }));
  }

  function fmtDate(s) {
    if (!s) return 'Aldri';
    const d = new Date(s);
    if (isNaN(d) || d.getFullYear() < 2000) return 'Aldri';
    return d.toLocaleString('nb-NO', { dateStyle: 'medium', timeStyle: 'short' });
  }
  const num = (n) => Number(n || 0).toLocaleString('nb-NO');
  const DEVICE_TYPES = { PHONE: 'Telefon', TABLET: 'Nettbrett', TV: 'TV', DESKTOP: 'Datamaskin', AMP: 'AuraAmp', REMOTE: 'Fjernkontroll', ADMIN: 'Admin' };
  const runtimeText = (s) => ({ running: 'Kjører', starting: 'Starter', stopped: 'Stoppet', 'not bundled': 'Ikke med', disabled: 'Av' }[s] || s || 'Ukjent');

  function devices() {
    const map = (store.settings && store.settings.devices) || {};
    return Object.values(map).sort((a, b) => (a.name || '').localeCompare(b.name || '', 'nb'));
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
      h('div', { class: 'code', 'aria-label': 'Paringskode ' + c.code }, [...String(c.code)].map((d) => h('span', {}, d))),
      h('span', { class: 'muted', style: 'font-size:13px' }, 'Gyldig til ' + new Date(c.expires_at).toLocaleTimeString('nb-NO', { timeStyle: 'short' })));
  }
  async function scanLibrary() {
    store.lib = await api('/api/v1/admin/library/scan', { method: 'POST' });
    setSave('Skanning startet', 'ok');
    renderPage();
  }
  async function serverAction(action) {
    const q = action === 'restart' ? 'AuraCore starter på nytt. Fortsette?' : 'AuraCore avsluttes, og dette grensesnittet slutter å svare. Fortsette?';
    if (!confirm(q)) return;
    await api('/api/v1/admin/server/' + action, { method: 'POST' });
    setSave(action === 'restart' ? 'Starter på nytt …' : 'Avslutter …', 'ok');
    if (action === 'restart') setTimeout(load, 4000);
  }
  async function logout() {
    if (!confirm('Logge ut av AuraCore?')) return;
    await fetch('/api/v1/logout', { method: 'POST', credentials: 'same-origin' });
    location.reload();
  }
  async function testEndpoint(path, out) {
    out.className = 'result';
    out.textContent = 'Tester …';
    try {
      const d = await api(path, { method: 'POST' });
      out.className = 'result ' + (d.ok ? 'ok' : 'err');
      out.textContent = d.detail || (d.ok ? 'OK' : 'Feil');
    } catch (e) {
      if (e instanceof LoginNeeded) return showLogin();
      out.className = 'result err';
      out.textContent = e.message;
    }
  }

  // ---- Hero & chrome ---------------------------------------------------------

  function renderHero() {
    const st = store.state || {}, cfg = store.settings || {};
    $('#hero-name').textContent = cfg.server_name || st.server_name || 'AuraCore';
    $('#hero-sub').textContent = 'AuraCore ' + (st.version || '') + ' · ' + location.host;
    const chip = (text, ok) => h('span', { class: 'chip' }, h('span', { class: 'dot' + (ok ? ' ok' : '') }), text);
    $('#hero-chips').replaceChildren(
      chip(num(st.devices_count) + (st.devices_count === 1 ? ' enhet' : ' enheter'), st.devices_count > 0),
      chip('Tailscale ' + (st.tailscale_active ? 'på' : 'av'), st.tailscale_active),
      chip('AMC ' + (st.amc_active ? 'på' : 'av'), st.amc_active),
      chip('AuraSync ' + (st.aurasync_active ? 'på' : 'av'), st.aurasync_active));
    $('#hero-pair').replaceChildren(...[
      h('div', { style: 'font-size:17px;font-weight:500' }, 'Koble til ny enhet'),
      h('span', { class: 'muted', style: 'font-size:13px;line-height:1.5' }, 'Lag en kode og skriv den inn i AuraAmp eller AuraBox. Koden virker én gang.'),
      codeView(),
      h('div', { class: 'actions' }, btn(store.code ? 'Ny kode' : 'Lag paringskode', newCode, 'primary')),
    ].filter(Boolean));
    $('#hero-foot').replaceChildren(
      linkBtn('Musikkbibliotek', '/library', 'small'),
      linkBtn('Gammelt grensesnitt', '/legacy', 'small'),
      btn('Logg ut', logout, 'small'));
  }

  function renderTabs() {
    $('#tabs').replaceChildren(...TABS.map(([id, label]) =>
      h('button', { type: 'button', class: 'tab', 'aria-current': id === store.tab ? 'page' : null, onClick: () => go(id) }, label)));
  }

  function go(tab) {
    if (!TABS.some(([id]) => id === tab)) tab = 'oversikt';
    store.tab = tab;
    if (location.hash.slice(1) !== tab) history.replaceState(null, '', '#' + tab);
    renderTabs();
    renderPage();
    window.scrollTo({ top: 0 });
  }

  function render() { renderHero(); renderTabs(); renderPage(); }

  function renderPage() {
    $('#page-title').textContent = TABS.find(([id]) => id === store.tab)[1];
    $('#page').replaceChildren(...PAGES[store.tab]().filter(Boolean));
  }

  // ---- Pages -----------------------------------------------------------------

  const PAGES = {
    oversikt() {
      const st = store.state || {}, lib = store.lib, ts = store.ts || {}, aio = store.aio || {};
      const debridSet = (aio.debrid_accounts || []).filter((a) => a.configured).length;
      const scrapers = ((aio.aiostreams || {}).enabled_scrapers || []).length;
      const rt = (aio.runtime || {}).state;
      return [
        card({ title: 'AuraCore', sub: 'Hub for hele hjemmet', cls: 'tall', head: pill('Kjører', 'ok') },
          big(num(st.devices_count), st.devices_count === 1 ? 'enhet paret' : 'enheter paret', true),
          h('div', { class: 'rows' },
            row('Navn', st.server_name || '–'), row('Adresse', location.host),
            row('Versjon', st.version || '–'), row('Fjerntilgang', st.tailscale_active ? 'Tailscale' : 'Kun lokalt nett')),
          h('div', { class: 'actions', style: 'margin-top:auto' }, btn('Koble til enhet', newCode, 'primary'), btn('Se enheter', () => go('enheter')))),

        card({ title: 'Musikk (AMC)', sub: lib ? num(lib.albums) + ' album · ' + num(lib.artists) + ' artister' : 'Musikkbiblioteket',
          head: lib ? pill(lib.scanning ? 'Skanner' : 'Kjører', lib.scanning ? 'warn' : 'ok') : pill('Av') },
          lib ? big(num(lib.tracks), 'spor') : empty('AMC er slått av. Slå den på under Media.'),
          lib ? row('Sist skannet', fmtDate(lib.scanned_at)) : null,
          h('div', { class: 'actions' }, lib ? btn('Skann nå', scanLibrary) : btn('Gå til Media', () => go('media')), lib ? linkBtn('Åpne', '/library') : null)),

        card({ title: 'Fjerntilgang', sub: 'Tailscale', head: pill(ts.running ? 'På' : 'Av', ts.running ? 'ok' : '') },
          big(ts.running ? 'På' : 'Av'),
          ts.running ? h('div', { class: 'rows' }, row('Navn', ts.magic_dns || ts.hostname || '–'), ts.ip ? row('IP', ts.ip) : null)
            : empty(ts.error || 'Bare tilgjengelig på hjemmenettet.'),
          h('div', { class: 'actions' }, btn('Innstillinger', () => go('integrasjoner')))),

        card({ title: 'AuraStreams', sub: 'Filmer og serier', head: pill(runtimeText(rt), rt === 'running' ? 'ok' : '') },
          big(num(scrapers), scrapers === 1 ? 'kilde' : 'kilder'),
          row('Debrid-kontoer', debridSet ? num(debridSet) + ' koblet til' : 'Ingen'),
          h('div', { class: 'actions' }, btn('Test oppslag', () => go('media')))),

        card({ title: 'AuraSync', sub: 'Profiler, fortsett å se og likes', head: pill(st.aurasync_active ? 'På' : 'Av', st.aurasync_active ? 'ok' : '') },
          big(store.profiles ? num(store.profiles.length) : '–', 'profiler'),
          h('div', { class: 'actions' }, btn('Se profiler', () => go('synk')))),

        card({ title: 'Smarthjem', sub: 'Rom, lys og scener', head: pill('Kommer') },
          empty('Her kommer rommene dine med lys, klima og scener – fra Home Assistant, Hue og Matter.'),
          h('div', { class: 'actions' }, btn('Les mer', () => go('hjem')))),
      ];
    },

    hjem() {
      return [
        card({ title: 'Smarthjem', sub: 'Under arbeid', cls: 'wide', head: pill('Kommer') },
          empty('AuraCore blir huben for hele hjemmet. Første steg er å importere rom og enheter fra Home Assistant, så lokale integrasjoner som Philips Hue og Shelly, og deretter Matter – der enhetene fortsetter å virke i Google Home og Apple Hjem.'),
          h('div', { class: 'rows' },
            row('Home Assistant', 'Import av rom og enheter'),
            row('Philips Hue, Shelly', 'Lokalt, finnes automatisk'),
            row('Matter', 'Del fra Google Home eller Apple Hjem'),
            row('Kinomodus', 'Lyset dempes når film starter på AuraBox'))),
      ];
    },

    media() {
      const cfg = store.settings;
      if (!cfg) return [card({ title: 'Media' }, empty('Fikk ikke lest innstillingene.'))];
      const amc = cfg.amc || {}, meta = amc.metadata || {}, ix = amc.indexer || {}, lib = store.lib;
      const setAMC = (fn) => saveSettings((c) => { c.amc = c.amc || {}; fn(c.amc); });
      const setIx = (fn) => setAMC((a) => { a.indexer = a.indexer || {}; fn(a.indexer); });
      const setMeta = (fn) => setAMC((a) => { a.metadata = a.metadata || {}; fn(a.metadata); });

      const prowlarrOut = h('span', { class: 'result' }), slskOut = h('span', { class: 'result' }), ytOut = h('span', { class: 'result' });
      const testOut = h('div', { class: 'rows' });
      const testId = input('tmdb:movie:550', null);
      const metaOut = h('div', { class: 'cover-list' }), metaStatus = h('span', { class: 'result' });
      const metaQ = input('', null, { placeholder: 'Artist eller album' });

      async function testLookup() {
        testOut.replaceChildren(empty('Søker …'));
        const q = testId.value.trim() || 'tmdb:movie:550';
        try {
          const d = await api('/api/v1/admin/aiostreams/test?media_id=' + encodeURIComponent(q));
          const list = d.resolved_streams || [];
          testOut.replaceChildren(...(list.length ? list.slice(0, 12).map((s) =>
            h('div', { class: 'row' }, h('div', {}, h('div', { class: 'row-title' }, s.title || '–'), h('div', { class: 'row-sub' }, [s.source, s.quality].filter(Boolean).join(' · ')))))
            : [empty('Ingen strømmer funnet for ' + q + '.')]));
        } catch (e) {
          if (e instanceof LoginNeeded) return showLogin();
          testOut.replaceChildren(h('span', { class: 'result err' }, e.message));
        }
      }
      async function searchMeta() {
        const q = metaQ.value.trim();
        if (!q) return;
        metaStatus.className = 'result'; metaStatus.textContent = 'Søker i MusicBrainz …'; metaOut.replaceChildren();
        try {
          const d = await api('/api/v1/metadata/search?q=' + encodeURIComponent(q));
          const albums = d.albums || [];
          metaStatus.textContent = albums.length ? albums.length + ' treff' : 'Ingen treff.';
          metaOut.replaceChildren(...albums.map((a) => h('figure', {},
            a.cover_url ? h('img', { src: a.cover_url, alt: '', loading: 'lazy', referrerpolicy: 'no-referrer' }) : h('div', { class: 'noimg' }),
            h('figcaption', {}, h('div', { class: 'row-title' }, a.title || '–'), h('div', { class: 'row-sub' }, [a.artist, a.year, a.type].filter(Boolean).join(' · '))))));
        } catch (e) {
          if (e instanceof LoginNeeded) return showLogin();
          metaStatus.className = 'result err'; metaStatus.textContent = e.message;
        }
      }

      return [
        card({ title: 'Musikk (AMC)', sub: 'Lokalt bibliotek for AuraAmp og AuraBox', head: pill(amc.enabled !== false ? 'På' : 'Av', amc.enabled !== false ? 'ok' : '') },
          lib ? big(num(lib.tracks), 'spor') : null,
          lib ? h('div', { class: 'rows' }, row('Album · artister', num(lib.albums) + ' · ' + num(lib.artists)), row('Sist skannet', fmtDate(lib.scanned_at)), lib.error ? row('Feil', lib.error) : null) : null,
          sw('AMC på', amc.enabled !== false, (on) => setAMC((a) => { a.enabled = on; }), 'Kan kreve omstart av AuraCore'),
          field('Musikkmappe', input(cfg.music_dir, (v) => saveSettings((c) => { c.music_dir = v; }), { placeholder: '/sti/til/musikk' })),
          field('Lydkvalitet', select([['High Quality', 'Høy kvalitet'], ['Original', 'Original (FLAC)'], ['Standard', 'Standard (320 kbps MP3)']],
            cfg.music_quality, (v) => saveSettings((c) => { c.music_quality = v; }))),
          h('div', { class: 'actions' }, lib ? btn('Skann nå', scanLibrary) : null, linkBtn('Åpne bibliotek', '/library'))),

        card({ title: 'Filmer og nedlastinger', sub: 'Mapper AuraCore bruker' },
          field('Filmer og serier', input(cfg.media_dir, (v) => saveSettings((c) => { c.media_dir = v; }), { placeholder: '/sti/til/filmer' })),
          field('Nedlastinger', input(cfg.download_dir, (v) => saveSettings((c) => { c.download_dir = v; }), { placeholder: '/sti/til/nedlastinger' }))),

        card({ title: 'AuraStreams', sub: 'Strømmer slås opp på serveren – appene trenger ingen nøkler' },
          field('Strømmemodus', select([['TorBox Active', 'TorBox'], ['RealDebrid Active', 'Real-Debrid'], ['AllDebrid Active', 'AllDebrid'], ['Direct Only', 'Kun direkte strømmer']],
            cfg.streams_mode, (v) => saveSettings((c) => { c.streams_mode = v; }))),
          sw('Undertekster', cfg.subtitles_enabled !== false, (on) => saveSettings((c) => { c.subtitles_enabled = on; })),
          subhead('Test oppslag'),
          h('div', { class: 'inline' }, field('Media-ID', testId, 'F.eks. tmdb:movie:550'), btn('Test', testLookup, 'primary')),
          testOut),

        card({ title: 'Musikkilder', sub: 'Hvor AMC henter musikk fra', cls: 'wide' },
          sw('Knaben', !ix.no_knaben, (on) => setIx((i) => { i.no_knaben = !on; })),
          subhead('Prowlarr'),
          sw('Prowlarr på', !!ix.enabled, (on) => setIx((i) => { i.enabled = on; })),
          h('div', { class: 'fields' },
            field('Adresse', input(ix.url, (v) => setIx((i) => { i.url = v; }), { placeholder: 'http://localhost:9696' })),
            secret('API-nøkkel', !!ix.api_key, (v) => setIx((i) => { i.api_key = v; }))),
          h('div', { class: 'inline' }, btn('Test Prowlarr', () => testEndpoint('/api/v1/indexer/test', prowlarrOut)), prowlarrOut),
          subhead('Soulseek (slskd)'),
          sw('Soulseek på', !!ix.soulseek_enabled, (on) => setIx((i) => { i.soulseek_enabled = on; })),
          h('div', { class: 'fields' },
            field('Adresse', input(ix.slskd_url, (v) => setIx((i) => { i.slskd_url = v; }), { placeholder: 'http://localhost:5030' })),
            secret('API-nøkkel', !!ix.slskd_api_key, (v) => setIx((i) => { i.slskd_api_key = v; }))),
          h('div', { class: 'inline' }, btn('Test Soulseek', () => testEndpoint('/api/v1/soulseek/test', slskOut)), slskOut),
          subhead('YouTube'),
          sw('YouTube på', !!ix.youtube_enabled, (on) => setIx((i) => { i.youtube_enabled = on; })),
          h('div', { class: 'fields' },
            field('yt-dlp', input(ix.ytdlp_path, (v) => setIx((i) => { i.ytdlp_path = v; }), { placeholder: 'yt-dlp' })),
            field('Lydformat', input(ix.audio_format, (v) => setIx((i) => { i.audio_format = v; }), { placeholder: 'mp3' })),
            field('Cobalt-adresse', input(ix.cobalt_url, (v) => setIx((i) => { i.cobalt_url = v; }), { placeholder: 'Valgfri' }))),
          h('div', { class: 'inline' }, btn('Test YouTube', () => testEndpoint('/api/v1/youtube/test', ytOut)), ytOut)),

        card({ title: 'Metadata', sub: 'MusicBrainz og Cover Art Archive' },
          sw('MusicBrainz', meta.musicbrainz !== false, (on) => setMeta((m) => { m.musicbrainz = on; })),
          sw('Omslagsbilder', meta.cover_art !== false, (on) => setMeta((m) => { m.cover_art = on; })),
          field('Kontakt-e-post for MusicBrainz', input(meta.contact, (v) => setMeta((m) => { m.contact = v; }), { type: 'email', placeholder: 'Valgfri' }),
            'MusicBrainz ber om en kontaktadresse fra apper som henter data.')),

        card({ title: 'Søk i MusicBrainz', cls: 'wide' },
          h('div', { class: 'inline' }, field('Søk', metaQ), btn('Søk', searchMeta, 'primary')),
          metaStatus, metaOut),
      ];
    },

    enheter() {
      const list = devices();
      const box = (store.settings && store.settings.aurabox) || {};
      const byId = Object.fromEntries(list.map((d) => [d.id, d.name]));
      const perms = (d) => [d.can_stream && 'Strømme', d.can_remote && 'Fjernkontroll', d.can_download && 'Laste ned', d.can_invite && 'Invitere'].filter(Boolean);
      const setBox = (fn) => saveSettings((c) => { c.aurabox = c.aurabox || {}; fn(c.aurabox); });
      return [
        card({ title: 'Koble til ny enhet', sub: 'AuraAmp, AuraBox og AuraRemote' },
          empty('Lag en kode og skriv den inn på enheten. Koden virker én gang og går ut etter kort tid.'),
          codeView(),
          h('div', { class: 'actions' }, btn(store.code ? 'Ny kode' : 'Lag paringskode', newCode, 'primary'))),

        card({ title: 'Sammenkoblede enheter', sub: list.length + (list.length === 1 ? ' enhet' : ' enheter'), cls: 'wide' },
          list.length ? h('div', { class: 'rows' }, list.map((d) => h('div', { class: 'row' },
            h('div', {},
              h('div', { class: 'row-title' }, d.name || d.id),
              h('div', { class: 'row-sub' }, [DEVICE_TYPES[d.type] || d.type, 'paret ' + fmtDate(d.paired_at),
                d.paired_via && d.paired_via !== 'admin' ? 'invitert av ' + (byId[d.paired_via] || d.paired_via) : null].filter(Boolean).join(' · ')),
            ),
            h('div', { class: 'tags' }, perms(d).map((p) => h('span', { class: 'tag' }, p)))))) : empty('Ingen enheter er koblet til ennå.')),

        card({ title: 'AuraBox', sub: 'Innstillinger som sendes til TV-en' },
          field('Skjermoppløsning', select([['720p', '720p HD'], ['1080p', '1080p Full HD'], ['4K', '4K UHD']], box.display_output || '1080p', (v) => setBox((b) => { b.display_output = v; }))),
          field('Skalering (%)', input(box.ui_scale ? Math.round(box.ui_scale * 100) : 100, (v) => setBox((b) => { b.ui_scale = (parseFloat(v) || 100) / 100; }), { type: 'number', min: 50, max: 200, step: 5 })),
          sw('AuraBox-grensesnitt', box.enable_ui !== false, (on) => setBox((b) => { b.enable_ui = on; })),
          box.device_id ? row('Enhets-ID', box.device_id) : null,
          box.version ? row('Versjon', box.version) : null),
      ];
    },

    synk() {
      const cfg = store.settings || {};
      const profiles = store.profiles;
      const statsBox = h('div', { class: 'fields' });
      const pick = profiles && profiles.length ? (store.syncProfile || profiles[0].profile_id) : 'p_admin';

      async function loadProfileState(id) {
        store.syncProfile = id;
        statsBox.replaceChildren(empty('Henter …'));
        try {
          const st = await api('/api/v1/sync/profile/' + encodeURIComponent(id) + '/state');
          const likes = st.likes || {};
          const nLikes = ['tracks', 'albums', 'artists', 'media'].reduce((n, k) => n + ((likes[k] || []).length), 0);
          const stat = (label, n) => h('div', { class: 'row', style: 'flex-direction:column;align-items:flex-start' }, h('span', { class: 'muted', style: 'font-size:13px' }, label), big(num(n)));
          statsBox.replaceChildren(stat('Fortsett å se', (st.continue_watching || []).length), stat('Watchlist', (st.watchlist || []).length),
            stat('Likes', nLikes), stat('Spillelister', (st.playlists || []).length));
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
        setSave('Lagret', 'ok');
        renderPage();
      }
      const label = (p) => [p.backup_device || 'Ukjent enhet', p.profile_id].join(' · ');

      return [
        card({ title: 'Synkronisering', sub: 'Hvordan appene holdes i takt' },
          field('Synk-intervall (minutter)', input(cfg.sync_frequency || 30, (v) => saveSettings((c) => { c.sync_frequency = parseInt(v, 10) || 30; }), { type: 'number', min: 1, max: 1440 })),
          sw('Lokal synk', cfg.enable_local_sync !== false, (on) => saveSettings((c) => { c.enable_local_sync = on; }), 'Synk direkte mellom enheter på hjemmenettet'),
          sw('Send profiler til nye enheter', ((store.aio || {}).aiostreams || {}).sync_on_pairing ?? true,
            (on) => { saveAIO((a) => { a.sync_on_pairing = on; }); saveSettings((c) => { c.aiostreams = c.aiostreams || {}; c.aiostreams.sync_on_pairing = on; }); })),

        card({ title: 'Profilinnhold', sub: 'Det som er lagret for én profil',
          head: profiles && profiles.length ? select(profiles.map((p) => [p.profile_id, p.name]), pick, loadProfileState) : null },
          statsBox),

        card({ title: 'Profiler', sub: profiles ? profiles.length + ' lagret' : 'AuraSync', cls: 'wide' },
          !profiles ? empty('AuraSync er slått av, eller profilene kunne ikke leses.')
            : !profiles.length ? empty('Ingen lagrede profiler ennå.')
              : h('div', { class: 'rows' }, profiles.map((p) => {
                const path = 'profiles/' + encodeURIComponent(p.profile_id);
                const dupes = profiles.filter((o) => o.profile_id !== p.profile_id && o.age_group === p.age_group
                  && o.name.trim().toLowerCase() === p.name.trim().toLowerCase());
                const mergeSel = dupes.length ? select(dupes.map((o) => [o.profile_id, label(o)]), dupes[0].profile_id) : null;
                if (mergeSel) mergeSel.className = 'input';
                return h('div', { class: 'row', style: 'flex-wrap:wrap' },
                  h('div', {},
                    h('div', { class: 'row-title' }, p.name + (p.age_group === 'teen' ? ' · Ungdom' : p.is_kids ? ' · Barn' : '')),
                    h('div', { class: 'row-sub' }, label(p))),
                  h('div', { class: 'actions' },
                    p.has_backup ? btn('Slett backup', async () => { if (confirm('Slette backupen til ' + p.name + '?')) await manage(path + '/backup', 'DELETE'); }, 'small') : null,
                    !['p_admin', 'main', 'default'].includes(p.profile_id)
                      ? btn('Slett profil', async () => { if (confirm('Slette ' + p.name + ' og alle synkdata for profilen fra AuraCore?')) await manage(path, 'DELETE'); }, 'small danger') : null,
                    mergeSel ? h('span', { style: 'display:inline-flex;gap:8px;align-items:center' }, mergeSel,
                      btn('Slå sammen hit', async () => { if (confirm('Slå sammen profilene og behold dataene fra ' + label(p) + '?')) await manage('merge', 'POST', { keep: p.profile_id, remove: mergeSel.value }); }, 'small')) : null));
              }))),
      ];
    },

    integrasjoner() {
      const cfg = store.settings || {}, tsCfg = cfg.tailscale || {}, ts = store.ts || {}, aio = store.aio || {};
      const accounts = Object.fromEntries((aio.debrid_accounts || []).map((a) => [a.provider_id, a]));
      const scrapers = (aio.aiostreams || {}).enabled_scrapers || [];
      const setTs = (fn) => saveSettings((c) => { c.tailscale = c.tailscale || {}; fn(c.tailscale); }).then(async () => { store.ts = await tryApi('/api/v1/tailscale/status'); });
      const providers = [['torbox', 'TorBox'], ['realdebrid', 'Real-Debrid'], ['alldebrid', 'AllDebrid'], ['premiumize', 'Premiumize']];
      const sources = [['torrentio', 'Torrentio'], ['comet', 'Comet'], ['mediafusion', 'MediaFusion'], ['knaben', 'Knaben']];
      const soon = (name, text) => h('div', { class: 'row' }, h('div', {}, h('div', { class: 'row-title' }, name), h('div', { class: 'row-sub' }, text)), pill('Kommer'));

      return [
        card({ title: 'Tailscale', sub: 'Fjerntilgang uten å åpne porter', head: pill(ts.running ? 'Tilkoblet' : tsCfg.enabled ? 'Kobler til' : 'Av', ts.running ? 'ok' : tsCfg.enabled ? 'warn' : '') },
          sw('Tailscale på', !!tsCfg.enabled, (on) => setTs((t) => { t.enabled = on; })),
          field('Maskinnavn', input(tsCfg.hostname, (v) => setTs((t) => { t.hostname = v; }), { placeholder: 'auracore' })),
          secret('Auth-nøkkel', !!tsCfg.auth_key, (v) => setTs((t) => { t.auth_key = v; })),
          sw('HTTPS', !!tsCfg.https, (on) => setTs((t) => { t.https = on; })),
          ts.running ? h('div', { class: 'rows' }, ts.magic_dns ? row('Adresse', ts.magic_dns) : null, ts.ip ? row('IP', ts.ip) : null) : null,
          ts.error ? h('span', { class: 'result err' }, ts.error) : null),

        card({ title: 'Debrid', sub: 'Skytjenester for rask strømming' },
          h('div', { class: 'rows' }, providers.map(([id, name]) => {
            const a = accounts[id] || {};
            const key = input('', null, { type: 'password', placeholder: a.configured ? 'Lagret – skriv for å bytte' : 'API-nøkkel' });
            key.className = 'input';
            return h('div', { class: 'row', style: 'flex-direction:column;align-items:stretch' },
              h('div', { style: 'display:flex;justify-content:space-between;align-items:center;gap:8px' },
                h('span', { class: 'row-title' }, name), pill(a.configured ? (a.account_name || 'Tilkoblet') : 'Ikke satt', a.configured ? 'ok' : '')),
              h('div', { style: 'display:flex;gap:8px' }, key,
                btn('Lagre', async () => {
                  const v = key.value.trim();
                  if (!v) return;
                  await saveAIO(null, [{ provider_id: id, enabled: true, api_key: v }]);
                  renderPage();
                }, 'small')));
          }))),

        card({ title: 'Strømmekilder', sub: 'Brukes av AIOStreams', head: pill(runtimeText((aio.runtime || {}).state), (aio.runtime || {}).state === 'running' ? 'ok' : '') },
          sources.map(([id, name]) => sw(name, scrapers.includes(id), (on) => saveAIO((a) => {
            const set = new Set(a.enabled_scrapers);
            if (on) set.add(id); else set.delete(id);
            a.enabled_scrapers = [...set];
          })))),

        card({ title: 'Smarthjem', sub: 'Importer rom og enheter' },
          h('div', { class: 'rows' },
            soon('Home Assistant', 'Rom, enheter og navn'),
            soon('Philips Hue', 'Lokalt via Hue-broen'),
            soon('Matter', 'Fra Google Home og Apple Hjem'),
            soon('Zigbee (MQTT)', 'Via zigbee2mqtt'))),
      ];
    },

    system() {
      const st = store.state || {}, cfg = store.settings || {};
      const logBox = h('pre', { class: 'logbox' }, store.logs ?? 'Henter logger …');
      async function loadLogs() {
        try {
          const d = await api('/api/v1/logs');
          store.logs = d.logs || 'Ingen logger.';
        } catch (e) {
          if (e instanceof LoginNeeded) return showLogin();
          store.logs = 'Kunne ikke hente logger: ' + e.message;
        }
        logBox.textContent = store.logs;
        logBox.scrollTop = logBox.scrollHeight;
      }
      queueMicrotask(loadLogs);
      return [
        card({ title: 'Server', sub: 'AuraCore ' + (st.version || '') },
          field('Navn', input(cfg.server_name, (v) => saveSettings((c) => { c.server_name = v || 'AuraCore'; }))),
          h('div', { class: 'rows' }, row('Adresse', location.host), row('Server-ID', st.server_id || '–')),
          h('div', { class: 'actions' }, btn('Start på nytt', () => serverAction('restart')), btn('Avslutt', () => serverAction('quit'), 'danger'))),

        card({ title: 'Grensesnitt', sub: 'Det gamle grensesnittet ligger der til det nye kan alt' },
          h('div', { class: 'actions' }, linkBtn('Gammelt grensesnitt', '/legacy'), btn('Logg ut', logout))),

        card({ title: 'Logger', sub: 'De siste 200 linjene', cls: 'wide', head: btn('Oppdater', loadLogs, 'small') }, logBox),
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
      $('#login-error').textContent = e instanceof LoginNeeded ? 'Feil brukernavn eller passord.' : e.message;
    }
  });

  // ---- Start -----------------------------------------------------------------

  function tick() {
    $('#clock').textContent = new Date().toLocaleString('nb-NO', { weekday: 'short', day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit' });
  }
  $('#refresh').addEventListener('click', () => { load(); });
  window.addEventListener('hashchange', () => go(location.hash.slice(1)));
  store.tab = TABS.some(([id]) => id === location.hash.slice(1)) ? location.hash.slice(1) : 'oversikt';
  tick();
  setInterval(tick, 30_000);
  setInterval(() => { if (!document.hidden && store.tab === 'oversikt') load(); }, 60_000);
  load();
})();

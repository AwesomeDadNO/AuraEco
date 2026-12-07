// AuraCore's first start: start fresh, or restore a backup (a new machine, a reinstall, after a crash).
// Same look and translations as the admin page; every string goes through t() and lives in i18n.js.
'use strict';
(() => {
  const LANGS = window.AURA_LANGS || [['en', 'English', 'en-US']];
  const DICTS = window.AURA_I18N || {};
  let lang = localStorage.getItem('aura.lang');
  if (!LANGS.some(([c]) => c === lang)) {
    lang = 'en';
    for (const l of navigator.languages || [navigator.language || 'en']) {
      let code = String(l).toLowerCase().split('-')[0];
      if (code === 'no' || code === 'nn') code = 'nb';
      if (LANGS.some(([c]) => c === code)) { lang = code; break; }
    }
  }
  const locale = () => (LANGS.find(([c]) => c === lang) || LANGS[0])[2];
  const t = (s, vars) => {
    const out = (DICTS[lang] && DICTS[lang][s]) || s;
    return vars ? out.replace(/\{(\w+)\}/g, (m, k) => (k in vars ? vars[k] : m)) : out;
  };
  function h(tag, attrs, ...kids) {
    const el = document.createElement(tag);
    for (const [k, v] of Object.entries(attrs || {})) {
      if (v == null || v === false) continue;
      if (k.startsWith('on')) el.addEventListener(k.slice(2).toLowerCase(), v);
      else if (k === 'class') el.className = v;
      else el.setAttribute(k, v === true ? '' : v);
    }
    for (const k of kids.flat()) if (k != null && k !== false) el.append(k.nodeType ? k : document.createTextNode(String(k)));
    return el;
  }
  const field = (label, control, help) => h('label', { class: 'field' }, h('span', {}, label), control, help ? h('span', { class: 'help' }, help) : null);
  const inp = (attrs) => h('input', { spellcheck: 'false', autocomplete: 'off', ...attrs });
  async function post(path, body, headers = {}) {
    const res = await fetch(path, { method: 'POST', body, headers });
    const data = await res.json().catch(() => ({}));
    if (!res.ok) throw new Error(data.error || 'HTTP ' + res.status);
    return data;
  }

  const state = { view: 'choose', file: null, info: null, password: '' };
  const root = document.getElementById('setup');

  function shell(...body) {
    const langSel = h('select', { 'aria-label': t('Language') }, LANGS.map(([c, name]) => h('option', { value: c, selected: c === lang }, name)));
    langSel.addEventListener('change', () => { lang = langSel.value; localStorage.setItem('aura.lang', lang); render(); });
    document.documentElement.lang = lang;
    return [
      h('header', { class: 'setup-head' }, h('div', { class: 'brand' }, h('img', { class: 'logo', src: '/ui/logo.svg', alt: '' }), h('span', {}, 'AuraCore')), langSel),
      ...body,
    ];
  }

  function choose() {
    const option = (title, text, icon, onClick, primary) => h('button', { type: 'button', class: 'setup-choice' + (primary ? ' primary' : ''), onClick },
      h('span', { class: 'setup-icon', 'aria-hidden': 'true' }, icon), h('span', {}, h('b', {}, title), h('span', { class: 'muted' }, text)));
    return shell(
      h('h1', {}, t('Welcome to AuraCore')),
      h('p', { class: 'lead muted' }, t('The heart of your Aura system: music, films, smart home and profiles for every Aura device in the house.')),
      h('div', { class: 'setup-choices' },
        option(t('Start fresh'), t('Set up a new AuraCore.'), '✦', () => { state.view = 'fresh'; render(); }, true),
        option(t('Restore from a backup'), t('Moving to a new machine, or after a reinstall or crash.'), '↺', () => { state.view = 'restore'; render(); })));
  }

  function fresh() {
    const name = inp({ value: 'AuraCore', required: true }), user = inp({ value: 'admin', required: true, autocomplete: 'username' });
    const pw = inp({ type: 'password', required: true, autocomplete: 'new-password' }), pw2 = inp({ type: 'password', required: true, autocomplete: 'new-password' });
    const music = inp({ placeholder: '/Users/name/Music' });
    const err = h('p', { class: 'error', role: 'alert' });
    const form = h('form', { class: 'card setup-card' },
      h('h2', {}, t('Start fresh')),
      field(t('Server name'), name, t('Shown on every Aura device.')),
      h('div', { class: 'fields' }, field(t('User name'), user), field(t('Password'), pw)),
      field(t('Repeat password'), pw2),
      field(t('Music folder'), music, t('Optional. Films, series and more are added later under Media library.')),
      err,
      h('div', { class: 'actions' }, h('button', { type: 'submit', class: 'btn primary' }, t('Finish setup')), h('button', { type: 'button', class: 'btn', onClick: () => { state.view = 'choose'; render(); } }, t('Back'))));
    form.addEventListener('submit', async (e) => {
      e.preventDefault();
      err.textContent = '';
      if (pw.value.length < 8) { err.textContent = t('The password needs at least 8 characters.'); return; }
      if (pw.value !== pw2.value) { err.textContent = t('The passwords are not the same.'); return; }
      try {
        await post('/api/v1/setup', JSON.stringify({ server_name: name.value.trim(), username: user.value.trim(), password: pw.value, music_dir: music.value.trim() }), { 'Content-Type': 'application/json' });
        location.href = '/';
      } catch (ex) { err.textContent = ex.message; }
    });
    return shell(form);
  }

  function restore() {
    const err = h('p', { class: 'error', role: 'alert' });
    const back = h('button', { type: 'button', class: 'btn', onClick: () => { Object.assign(state, { view: 'choose', info: null, file: null }); render(); } }, t('Back'));
    if (!state.info) {
      const file = inp({ type: 'file', accept: '.aurabackup', required: true });
      const pw = inp({ type: 'password', required: true, autocomplete: 'current-password' });
      const form = h('form', { class: 'card setup-card' },
        h('h2', {}, t('Restore from a backup')),
        field(t('Backup file'), file, t('A .aurabackup file from AuraCore → System → Backup.')),
        field(t('Backup password'), pw),
        err,
        h('div', { class: 'actions' }, h('button', { type: 'submit', class: 'btn primary' }, t('Open backup')), back));
      form.addEventListener('submit', async (e) => {
        e.preventDefault();
        err.textContent = '';
        const f = file.files[0];
        if (!f) return;
        try {
          state.info = await post('/api/v1/restore/inspect', f, { 'X-Backup-Password': pw.value, 'Content-Type': 'application/octet-stream' });
          state.password = pw.value;
          render();
        } catch (ex) { err.textContent = ex.message; }
      });
      return shell(form);
    }
    const m = state.info.manifest, paths = state.info.paths || [];
    const date = new Date(m.created).toLocaleString(locale(), { dateStyle: 'long', timeStyle: 'short' });
    const inputs = paths.map((p) => ({ p, el: inp({ value: p.path }) }));
    const row = (a, b) => h('div', { class: 'row' }, h('span', {}, a), h('span', { class: 'val' }, b));
    const go = h('button', { type: 'button', class: 'btn primary' }, t('Restore and restart'));
    go.addEventListener('click', async () => {
      go.disabled = true;
      err.textContent = '';
      try {
        const paths = Object.fromEntries(inputs.map(({ p, el }) => [p.key, el.value.trim()]));
        await post('/api/v1/restore/apply', JSON.stringify({ password: state.password, paths }), { 'Content-Type': 'application/json' });
        state.view = 'restarting';
        render();
        waitForRestart();
      } catch (ex) { err.textContent = ex.message; go.disabled = false; }
    });
    return shell(h('section', { class: 'card setup-card' },
      h('h2', {}, t('Restore {name}', { name: m.server_name || 'AuraCore' })),
      h('div', { class: 'rows' },
        row(t('Made'), date), row(t('Version'), m.version || '–'), row(t('Paired devices'), String(m.devices)), row(t('Profiles'), String(m.profiles))),
      paths.length ? h('h3', {}, t('Folders on this machine')) : null,
      paths.length ? h('p', { class: 'muted small' }, t('The paths from the old machine. Change them to where the files are on this one.')) : null,
      ...inputs.map(({ p, el }) => field(t(p.label), el, p.exists ? null : t('Not found on this machine.'))),
      state.info.bridge ? h('p', { class: 'note' }, t('Turn off AuraCore on the old machine first, so the Matter bridge does not show up twice in Google Home and Apple Home.')) : null,
      state.info.tailscale ? h('p', { class: 'note' }, t('This machine joins Tailscale as a new device.')) : null,
      h('p', { class: 'muted small' }, t('Afterwards, log in with the administrator account from the backup.')),
      err,
      h('div', { class: 'actions' }, go, back)));
  }

  function waitForRestart() {
    const started = Date.now();
    const poll = async () => {
      try {
        const res = await fetch('/api/v1/state', { cache: 'no-store' });
        const d = await res.json();
        if (d.setup_complete) { location.href = '/'; return; }
      } catch { /* still restarting */ }
      if (Date.now() - started > 120000) { state.view = 'stuck'; render(); return; }
      setTimeout(poll, 1500);
    };
    setTimeout(poll, 2500);
  }

  function render() {
    let body;
    switch (state.view) {
      case 'fresh': body = fresh(); break;
      case 'restore': body = restore(); break;
      case 'restarting': body = shell(h('section', { class: 'card setup-card center' }, h('div', { class: 'spinner', 'aria-hidden': 'true' }), h('h2', {}, t('Restoring …')), h('p', { class: 'muted' }, t('AuraCore restarts with the backup. This takes a few seconds.')))); break;
      case 'stuck': body = shell(h('section', { class: 'card setup-card' }, h('h2', {}, t('Start AuraCore again')), h('p', { class: 'muted' }, t('The backup is ready. Start AuraCore again to finish restoring it.')))); break;
      default: body = choose();
    }
    root.replaceChildren(...body);
  }
  render();
})();

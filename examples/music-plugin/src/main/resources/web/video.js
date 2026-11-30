import { mountPersistence } from "./persistence.js";
import { createPreview } from './preview.js';
export async function mountVideo(root, api) {
  let disposed = false, busy = false, bots = [], selected, timer, revision = 0, firstLoad = true;
  const abort = new AbortController();
  root.innerHTML = `
    <div class="music-layout">
      <aside class="music-sidebar">
        <section class="panel music-box music-library">
          <div class="music-section-head"><h2>Video-Bots</h2><span id="video-count" class="music-counter">0</span></div>
          <div id="video-list" class="music-bot-list" aria-label="Video-Bot auswählen"></div>
          <p id="video-empty" class="music-empty">Noch kein Video-Bot verbunden. Verbinde deinen ersten Bot, um loszulegen.</p>
        </section>
        <details class="panel music-box music-settings" id="video-create-details" open>
          <summary>Video-Bot verbinden</summary>
          <form id="video-create" class="music-form">
            <label>Video-Bot-ID<input name="id" required pattern="[a-z](?:[a-z0-9_]|-){0,19}" maxlength="20" placeholder="kino" autocomplete="off"></label>
            <label>Video-Anzeigename<input name="nickname" minlength="3" maxlength="30" placeholder="Cerberus Video" autocomplete="off"></label>
            <label>Video-Channel<select name="channelId" required></select></label>
            <label>Video-Channel-Passwort<input name="channelPassword" type="password" autocomplete="off"></label>
            <button class="music-primary">Video-Bot verbinden</button>
          </form>
        </details>
        <details class="panel music-box music-settings" id="video-connection-details"><summary>Verbindung verwalten</summary>
          <p id="video-client" class="music-muted"></p>
          <fieldset id="video-connection" disabled><legend class="music-sr">Video-Verbindung ändern</legend>
            <form id="video-move-form" class="music-form"><label>Video-Ziel-Channel<select name="channelId" required></select></label><label>Video-Ziel-Passwort<input name="channelPassword" type="password" autocomplete="off"></label><button>Video-Bot verschieben</button><small>Beendet den Stream und leert die Warteschlange.</small></form>
            <button type="button" id="video-remove" class="music-danger music-separated">Video-Bot entfernen</button>
          </fieldset>
        </details>
      </aside>
      <div class="music-main">
        <div id="video-error" class="music-error" role="alert" hidden></div>
        <p id="video-notice" class="music-notice" role="status" aria-live="polite"></p>
        <section class="panel music-player video-player" aria-labelledby="video-player-heading">
          <div class="music-player-head"><div><span class="music-eyebrow">VIDEOPLAYER</span><h2 id="video-player-heading">Video abspielen</h2></div><span id="video-phase" class="music-status">Kein Video-Bot gewählt</span></div>
          <div class="video-stage" id="video-stage" data-preview="off">
            <video id="video-screen" autoplay playsinline muted aria-label="Live-Vorschau des ausgewählten Video-Bots"></video>
            <div class="video-stage-empty"><span class="video-screen-symbol" aria-hidden="true">▶</span><strong>Dein Stream. Direkt hier.</strong><p>Öffne die Live-Vorschau zur laufenden Wiedergabe.</p></div>
            <span class="video-live-badge">LIVE</span>
          </div>
          <div class="video-preview-toolbar"><p id="video-preview-state" role="status">Vorschau ausgeschaltet</p><div class="music-actions"><button type="button" id="video-preview-toggle">Live-Vorschau öffnen</button><button type="button" id="video-preview-sound" disabled>Vorschau-Ton einschalten</button><button type="button" id="video-preview-fullscreen" disabled>Vollbild</button></div></div>
          <div class="music-player-body">
            <span class="music-eyebrow">AKTUELLES VIDEO</span><h3 id="video-title">Video bereitstellen</h3><p id="video-status" class="music-muted"></p>
            <details class="music-source-details"><summary>Quelle anzeigen</summary><p id="video-current" class="music-source"></p></details>
            <p id="video-problem" class="music-error" role="alert" hidden></p>
            <fieldset id="video-controls" disabled><legend class="music-sr">Video-Bot steuern</legend>
              <div class="music-transport"><button type="button" class="music-primary music-play-button" id="video-pause" data-video-action="pause">Video pausieren</button><button type="button" data-video-action="skip">Nächstes Video</button><button type="button" data-video-action="stop">Video stoppen & Queue leeren</button></div>
              <form id="video-volume-form" class="music-volume-form"><label for="video-volume">Video-Lautstärke in %<div class="music-volume-control"><input id="video-volume-range" type="range" min="0" max="100" value="25" aria-label="Video-Bot-Lautstärkeregler"><input id="video-volume" name="volume" type="number" min="0" max="100" value="25" required></div></label><button>Video-Lautstärke setzen</button></form>
            </fieldset>
          </div>
        </section>
        <section class="panel music-box music-source-box"><div class="music-section-head"><h2>Was möchtest du abspielen?</h2><span class="music-muted">YouTube · Video-Link · Datei</span></div>
          <form id="video-source-form" class="music-form"><label>Videoquelle<input id="video-source" name="source" required maxlength="8192" placeholder="Link einfügen oder Dateinamen eingeben" autocomplete="off"></label><div class="music-actions"><button class="music-primary" name="mode" value="play">Video jetzt abspielen</button><button name="mode" value="enqueue">Video zur Queue hinzufügen</button></div><small>„Jetzt abspielen“ ersetzt die laufende Wiedergabe und die Warteschlange.</small></form>
        </section>
        <section class="panel music-box music-queue-box"><div class="music-section-head"><h2>Video-Warteschlange</h2><span id="video-queue-count" class="music-counter">0</span></div><ol id="video-queue"></ol><p id="video-queue-empty" class="music-empty">Noch nichts geplant. Füge das nächste Video zur Queue hinzu.</p></section>
      </div>
    </div>`;
  const find = selector => root.querySelector(selector);
  const text = (selector, value) => { find(selector).textContent = value; };
  const error = message => { text('#video-error', message || ''); find('#video-error').hidden = !message; };
  const chosen = () => bots.find(bot => bot.id === selected);
  const preview = createPreview(find('.video-player'), api, api.notify);
  let persistence;
  function locks() {
    persistence?.render(chosen(), busy);
    find('#video-controls').disabled = busy || !chosen()?.connected;
    find('#video-connection').disabled = busy || !chosen();
    for (const element of find('#video-source-form').elements) element.disabled = busy || !chosen()?.connected;
    for (const element of find('#video-create').elements) element.disabled = busy || root.dataset.available !== 'true';
    for (const element of find('#video-list').children) element.disabled = busy;
    root.setAttribute('aria-busy', String(busy));
  }
  function render() {
    if (!chosen()) selected = bots[0]?.id;
    const list = find('#video-list');
    for (const element of [...list.children]) if (!bots.some(bot => bot.id === element.dataset.id)) element.remove();
    for (const bot of bots) {
      let button = [...list.children].find(element => element.dataset.id === bot.id);
      if (!button) { button = document.createElement('button'); button.type = 'button'; button.className = 'music-bot'; button.dataset.id = bot.id; button.innerHTML = '<span class="music-bot-icon" aria-hidden="true">▶</span><span class="music-bot-info"><strong></strong><small></small></span><span class="music-bot-dot"></span>'; button.onclick = () => { selected = bot.id; find('#video-volume').dataset.dirty = ''; render(); }; list.append(button); }
      button.querySelector('strong').textContent = bot.id; button.querySelector('small').textContent = (bot.permanent ? 'Permanent · ' : 'Temporär · ') + (bot.title || (bot.connected ? 'Verbunden · Channel ' + bot.channelId : 'Getrennt'));
      button.dataset.connected = String(bot.connected); button.setAttribute('aria-label', bot.id + (bot.connected ? ' · verbunden' : ' · getrennt')); button.setAttribute('aria-pressed', String(bot.id === selected));
    }
    text('#video-count', bots.length); find('#video-empty').hidden = bots.length > 0;
    const bot = chosen();
    text('#video-phase', bot ? ({ LOADING: 'Lädt …', PLAYING: 'Stream läuft', PAUSED: 'Pausiert', ERROR: 'Fehler', STOPPED: 'Bereit' }[bot.phase] || bot.phase) : 'Kein Video-Bot gewählt');
    find('#video-phase').dataset.phase = bot?.phase || 'STOPPED';
    text('#video-title', bot?.title || 'Video bereitstellen'); text('#video-current', bot?.current || '');
    text('#video-status', bot ? `${bot.id} · Channel ${bot.channelId} · ${bot.viewers} / 4 TS-Zuschauer · ${bot.previewViewers || 0} Webvorschauen` : 'Wähle einen Bot oder verbinde einen neuen.');
    text('#video-client', bot ? `Client ${bot.clientId} · Channel ${bot.channelId}` : 'Kein Bot gewählt.');
    text('#video-problem', [bot?.error, bot?.viewerError].filter(Boolean).join(' ')); find('#video-problem').hidden = !find('#video-problem').textContent;
    find('#video-pause').dataset.videoAction = bot?.paused ? 'resume' : 'pause'; text('#video-pause', bot?.paused ? 'Video fortsetzen' : 'Video pausieren');
    if (!find('#video-volume').dataset.dirty && document.activeElement !== find('#video-volume') && document.activeElement !== find('#video-volume-range')) { find('#video-volume').value = String(bot?.volume ?? 25); find('#video-volume-range').value = String(bot?.volume ?? 25); }
    find('#video-queue').replaceChildren(...(bot?.queued || []).map(source => { const li = document.createElement('li'); li.textContent = source; return li; }));
    text('#video-queue-count', bot?.queued?.length || 0); find('#video-queue-empty').hidden = !!bot?.queued?.length;
    preview.update(bot); locks();
  }
  async function refresh() {
    const current = ++revision; const response = await api.request('/video', { signal: abort.signal });
    if (disposed || current !== revision) return;
    bots = response.bots; root.dataset.available = String(response.available);
    if (firstLoad) { find('#video-create-details').open = bots.length === 0; firstLoad = false; }
    if (!response.available) error('Video-Worker fehlt in dieser Installation. Installiere die vollständige Distribution.'); render();
  }
  async function write(path, body, message, method = 'POST') {
    if (busy || disposed) return; busy = true; revision++; locks(); error(); text('#video-notice', 'Video-Aktion läuft …');
    try {
      const result = await api.request(path, { method, signal: abort.signal, ...(body === undefined ? {} : { body: JSON.stringify(body) }) });
      if (disposed) return;
      if (path === '/video') { selected = result.id; find('#video-create-details').open = false; find('#video-create [name="channelPassword"]').value = ''; }
      if (body?.action === 'volume') find('#video-volume').dataset.dirty = '';
      if (body?.action === 'move') find('#video-move-form [name="channelPassword"]').value = '';
      if (path.endsWith('/settings')) persistence.saved();
      text('#video-notice', message); api.notify(message, 'success'); await refresh();
    } catch (failure) { if (!disposed) { error(failure.message); text('#video-notice', 'Status vor erneutem Senden prüfen.'); } }
    finally { if (!disposed) { busy = false; locks(); } }
  }
  const path = () => `/video/${encodeURIComponent(selected)}`;
  const action = (body, message) => write(path() + '/actions', body, message);
  persistence = mountPersistence(root, 'video', write, action);
  find('#video-create').onsubmit = event => { event.preventDefault(); const data = new FormData(event.currentTarget); void write('/video', { id: data.get('id'), nickname: data.get('nickname'), channelId: Number(data.get('channelId')), channelPassword: data.get('channelPassword') || null, ...persistence.create(data) }, 'Video-Bot verbunden.'); };
  find('#video-source-form').onsubmit = event => { event.preventDefault(); const mode = event.submitter?.value || 'play'; void action({ action: mode, source: find('#video-source').value.trim() }, mode === 'play' ? 'Video wird geladen.' : 'Video zur Queue hinzugefügt.'); };
  for (const button of root.querySelectorAll('[data-video-action]')) button.onclick = () => { void action({ action: button.dataset.videoAction }, 'Video-Aktion ausgeführt.'); };
  const volume = find('#video-volume'), range = find('#video-volume-range');
  volume.oninput = () => { volume.dataset.dirty = 'true'; range.value = volume.value; }; range.oninput = () => { volume.dataset.dirty = 'true'; volume.value = range.value; };
  find('#video-volume-form').onsubmit = event => { event.preventDefault(); void action({ action: 'volume', volume: Number(volume.value) }, 'Video-Lautstärke gesetzt.'); };
  find('#video-move-form').onsubmit = event => { event.preventDefault(); const data = new FormData(event.currentTarget); void action({ action: 'move', channelId: Number(data.get('channelId')), channelPassword: data.get('channelPassword') || null }, 'Bot-Channel aktualisiert.'); };
  find('#video-remove').onclick = () => { void write(path(), undefined, 'Video-Bot und gespeichertes Profil entfernt.', 'DELETE'); };
  try {
    await refresh(); const channels = await api.request('/channels', { signal: abort.signal });
    if (!disposed) for (const select of root.querySelectorAll('select[name="channelId"]')) for (const channel of channels) { const option = document.createElement('option'); option.value = String(channel.id); option.textContent = `${channel.name} (#${channel.id})`; select.append(option); }
  } catch (failure) { if (!disposed) error(failure.message); }
  async function poll() { if (disposed) return; if (!busy) try { await refresh(); } catch (failure) { if (!disposed) error(failure.message); } if (!disposed) timer = setTimeout(poll, 2500); }
  if (!disposed) timer = setTimeout(poll, 2500);
  const cleanup = () => { disposed = true; preview.dispose(); abort.abort(); clearTimeout(timer); root.replaceChildren(); };
  cleanup.setVisible = visible => { if (!visible) void preview.close(); }; return cleanup;
}

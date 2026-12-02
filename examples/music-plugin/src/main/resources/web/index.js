import { mountPersistence } from "./persistence.js";
import { mountVideo } from "./video.js";

export async function mount(root, api) {
  let disposed = false;
  let busy = false;
  let bots = [];
  let selected;
  let timer;
  let revision = 0;
  let firstLoad = true;
  let pollingError = false;
  const abort = new AbortController();
  root.innerHTML = `
    <div class="music-layout">
      <aside class="music-sidebar">
        <section class="panel music-box" aria-labelledby="music-bots-title">
          <div class="music-section-head"><h2 id="music-bots-title">Deine Bots</h2><span id="music-count" class="music-muted">Lädt …</span></div>
          <div id="music-bots" class="music-bot-list" aria-label="Musik-Bot auswählen"></div>
          <p id="music-empty" hidden>Noch kein Musik-Bot verbunden. Erstelle einen Bot in deinem Musik-Channel.</p>
        </section>
        <details class="panel music-box" id="music-create-details" open>
          <summary>Bot verbinden</summary>
          <form id="music-create" class="music-form">
            <div><label>Bot-ID<input aria-describedby="music-id-help" name="id" required pattern="[a-z](?:[a-z0-9_]|-){0,19}" maxlength="20" placeholder="radio" autocomplete="off"></label><small id="music-id-help">Kleinbuchstaben, Ziffern, _ und −; maximal 20 Zeichen.</small></div>
            <label>Anzeigename<input name="nickname" minlength="3" maxlength="30" placeholder="Cerberus Music radio" autocomplete="off"></label>
            <label>TeamSpeak-Server<select name="target"><option value="main">Hauptserver</option><option value="external">Externer Server</option></select></label>
            <div data-external-create class="music-form" hidden>
              <label>Server-Adresse<input name="serverHost" maxlength="253" placeholder="ts.example.org" autocomplete="off"></label>
              <label>Voice-Port (UDP)<input name="serverPort" type="number" min="1" max="65535" value="9987"></label>
              <label>Server-Passwort <span class="music-muted">(optional)</span><input name="serverPassword" type="password" maxlength="1024" autocomplete="off"></label>
              <label>Start-Channel-ID<input name="externalChannelId" type="number" min="0" max="2147483647" value="0"></label>
              <small>0 = Standardchannel beim Beitritt. Für einen anderen Channel seine ID auf dem externen Server angeben. Es wird kein ServerQuery-Zugang benötigt.</small>
            </div>
            <label data-main-create>Start-Channel<select name="channelId" required aria-label="Start-Channel"></select></label>
            <label>Channel-Passwort <span class="music-muted">(optional)</span><input name="channelPassword" type="password" autocomplete="off"></label>
            <button type="submit" class="music-primary">Bot verbinden</button>
          </form>
        </details>
      </aside>
      <div class="music-main">
        <div id="music-error" class="music-error" role="alert" hidden></div>
        <p id="music-notice" role="status" aria-live="polite" class="music-notice"></p>
        <section class="panel music-player audio-player" aria-labelledby="music-player-title">
          <div class="music-player-head"><div><span class="music-eyebrow">MUSIKPLAYER</span><h2 id="music-player-title">Wiedergabe</h2></div><span id="music-phase" class="music-status">Kein Bot gewählt</span></div>
          <div class="music-now-playing"><div class="music-artwork"><span class="music-disc" aria-hidden="true"></span><img id="music-artwork" alt="Cover des aktuellen Titels" referrerpolicy="no-referrer" hidden></div><div class="music-track-info"><span class="music-eyebrow">JETZT LÄUFT</span><h3 id="music-title">Musik bereitstellen</h3><p id="music-subtitle" class="music-muted">Verbinde einen Bot oder wähle ihn links aus.</p><span id="music-source-kind" class="music-source-kind">Audio</span></div></div>
          <div class="music-player-body">
          <details class="music-source-details"><summary>Quelle anzeigen</summary><p id="music-current" class="music-source"></p></details>
          <p id="music-playback-error" class="music-error" role="alert" hidden></p>
          <p id="music-presentation-error" class="music-error" hidden></p>
          <fieldset id="music-controls" disabled>
            <legend class="music-sr">Ausgewählten Musik-Bot steuern</legend>
            <div class="music-transport">
              <button type="button" class="music-primary music-play-button" data-action="pause" id="music-pause">Pausieren</button>
              <button type="button" data-action="skip">Nächster Titel</button>
              <button type="button" data-action="stop">Stoppen & Queue leeren</button>
            </div>
            <form id="music-source-form" class="music-form music-separated">
              <div><label>Musikquelle<input aria-describedby="music-source-help" id="music-source" name="source" required maxlength="8192" placeholder="YouTube-Link, Radio-URL oder Dateiname" autocomplete="off"></label><small id="music-source-help">Lokale Dateien liegen im Musik-Dateiverzeichnis des Servers.</small></div>
              <div class="music-actions"><button type="submit" name="mode" value="play" class="music-primary">Jetzt abspielen</button><button type="submit" name="mode" value="enqueue">Zur Queue hinzufügen</button></div>
              <small>„Jetzt abspielen“ ersetzt die laufende Wiedergabe und die Warteschlange.</small>
            </form>
            <form id="music-volume-form" class="music-volume-form music-separated">
              <label for="music-volume">Lautstärke in %<div class="music-volume-control"><input id="music-volume-range" type="range" min="0" max="100" value="50" aria-label="Musik-Bot-Lautstärkeregler"><input name="volume" id="music-volume" type="number" min="0" max="100" required value="50"></div></label><button type="submit">Lautstärke setzen</button>
            </form>
          </fieldset>
          </div>
        </section>
        <section class="panel music-box music-queue-box" aria-labelledby="music-queue-title">
          <div class="music-section-head"><h2 id="music-queue-title">Warteschlange</h2><span id="music-queue-count" class="music-muted">0 Titel</span></div>
          <ol id="music-queue"></ol><p id="music-queue-empty" class="music-muted">Die Warteschlange ist leer.</p>
        </section>
        <details class="panel music-box music-settings" id="music-connection-details">
          <summary id="music-connection-title">Verbindung verwalten</summary>
          <p id="music-client" class="music-muted">Kein Bot gewählt.</p>
          <fieldset id="music-connection" disabled>
            <legend class="music-sr">Bot-Verbindung ändern</legend>
            <form id="music-move-form" class="music-form music-separated">
              <label data-main-move>Ziel-Channel<select name="channelId" required aria-label="Ziel-Channel"></select></label>
              <label data-external-move hidden>Ziel-Channel-ID auf dem externen Server<input name="externalChannelId" type="number" min="1" max="2147483647" placeholder="Channel-ID"></label>
              <label>Passwort des Ziel-Channels <span class="music-muted">(optional)</span><input name="channelPassword" type="password" autocomplete="off"></label>
              <button type="submit">In Channel verschieben</button>
            </form>
            <button type="button" id="music-remove" class="music-danger music-separated">Bot entfernen</button>
            <small>Trennt den Voice-Client und entfernt seine Warteschlange.</small>
          </fieldset>
        </details>
      </div>
    </div>`;
  const audioPanel = document.createElement("div");
  while (root.firstChild) audioPanel.append(root.firstChild);
  const sourcePanel = document.createElement('section'); sourcePanel.className = 'panel music-box music-source-box';
  sourcePanel.innerHTML = '<div class="music-section-head"><h2>Was möchtest du hören?</h2><span class="music-muted">YouTube · Radio · Datei</span></div>';
  const sourceForm = audioPanel.querySelector('#music-source-form'); sourceForm.classList.remove('music-separated'); sourcePanel.append(sourceForm);
  audioPanel.querySelector('.music-main').insertBefore(sourcePanel, audioPanel.querySelector('[aria-labelledby="music-queue-title"]'));
  const videoPanel = document.createElement("div"); videoPanel.hidden = true;
  const modes = document.createElement("div"); modes.className = "music-actions music-mode-nav"; modes.setAttribute("aria-label", "Wiedergabeart");
  let disposeVideo;
  const audioMode = document.createElement("button"); audioMode.type = "button"; audioMode.textContent = "Audio-Bots"; audioMode.setAttribute("aria-pressed", "true");
  const videoMode = document.createElement("button"); videoMode.type = "button"; videoMode.textContent = "Video-Bots"; videoMode.setAttribute("aria-pressed", "false");
  audioMode.onclick = () => { audioPanel.hidden = false; videoPanel.hidden = true; disposeVideo?.setVisible?.(false); audioMode.setAttribute("aria-pressed", "true"); videoMode.setAttribute("aria-pressed", "false"); };
  videoMode.onclick = () => { audioPanel.hidden = true; videoPanel.hidden = false; audioMode.setAttribute("aria-pressed", "false"); videoMode.setAttribute("aria-pressed", "true"); };
  modes.append(audioMode, videoMode); root.append(modes, audioPanel, videoPanel);
  disposeVideo = await mountVideo(videoPanel, api);
  const find = (selector) => audioPanel.querySelector(selector);
  const text = (selector, value) => {
    find(selector).textContent = value;
  };
  const buttons = new Map();
  function showError(message = "") {
    text("#music-error", message);
    find("#music-error").hidden = !message;
  }
  function selectedBot() {
    return bots.find((bot) => bot.id === selected);
  }
  let persistence;
  function locks() {
    persistence?.render(selectedBot(), busy);
    find("#music-controls").disabled = busy || !selectedBot()?.connected;
    find("#music-connection").disabled = busy || !selectedBot();
    for (const input of find('#music-source-form').elements) input.disabled = busy || !selectedBot()?.connected;
    const external = find('#music-create [name="target"]').value === 'external';
    find('[data-external-create]').hidden = !external;
    find('[data-main-create]').hidden = external;
    for (const input of find("#music-create").elements) {
      input.disabled = busy || (!!input.closest('[data-external-create]') && !external) ||
        (!!input.closest('[data-main-create]') && external) ||
        (input.type === "submit" && !external && !find('#music-create [name="channelId"]').value);
      if (['serverHost', 'serverPort', 'externalChannelId'].includes(input.name)) input.required = external;
    }
    const externalBot = !!selectedBot()?.external;
    find('[data-main-move]').hidden = externalBot;
    find('[data-external-move]').hidden = !externalBot;
    find('#music-move-form [name="channelId"]').disabled = externalBot;
    const externalChannel = find('#music-move-form [name="externalChannelId"]');
    externalChannel.disabled = !externalBot;
    externalChannel.required = externalBot;
    for (const button of buttons.values()) button.disabled = busy;
    root.setAttribute("aria-busy", String(busy));
  }
  function render() {
    if (!bots.some((bot) => bot.id === selected)) selected = bots[0]?.id;
    for (const [id, button] of buttons)
      if (!bots.some((bot) => bot.id === id)) {
        button.remove();
        buttons.delete(id);
      }
    for (const bot of bots) {
      let button = buttons.get(bot.id);
      if (!button) {
        button = document.createElement("button");
        button.type = "button";
        button.className = "music-bot";
        button.addEventListener("click", () => {
          selected = bot.id;
          find("#music-volume").dataset.dirty = "";
          render();
        });
        buttons.set(bot.id, button);
        find("#music-bots").append(button);
      }
      if (!button.firstChild) button.innerHTML = '<span class="music-bot-icon" aria-hidden="true">♫</span><span class="music-bot-info"><strong></strong><small></small></span><span class="music-bot-dot"></span>';
      button.querySelector('strong').textContent = bot.id;
      button.querySelector('small').textContent = (bot.permanent ? 'Permanent · ' : 'Temporär · ') + (bot.external ? 'Extern · ' : '') + (bot.metadata?.title || (bot.connected ? 'Verbunden' : 'Getrennt'));
      button.dataset.connected = String(bot.connected);
      button.setAttribute('aria-label', bot.id + (bot.connected ? ' · verbunden' : ' · getrennt'));
      button.setAttribute("aria-pressed", String(bot.id === selected));
    }
    text(
      "#music-count",
      `${bots.filter((bot) => bot.connected).length} / ${bots.length} online`,
    );
    find("#music-empty").hidden = bots.length > 0;
    const bot = selectedBot();
    const moveForm = find('#music-move-form');
    if (moveForm.dataset.bot !== bot?.id) {
      moveForm.dataset.bot = bot?.id || '';
      moveForm.elements.externalChannelId.value = bot?.channelId > 0 ? String(bot.channelId) : '';
      moveForm.elements.channelPassword.value = '';
    }
    const phase = !bot
      ? "Kein Bot gewählt"
      : !bot.connected
        ? "Getrennt"
        : bot.paused
          ? "Pausiert"
          : {
              LOADING: "Lädt …",
              PLAYING: "Spielt",
              ERROR: "Fehler",
              STOPPED: "Bereit",
            }[bot.phase] || "Bereit";
    text("#music-phase", phase);
    find('#music-phase').dataset.phase = bot?.phase || 'STOPPED';
    find('.audio-player').dataset.playing = String(bot?.phase === 'PLAYING' && !bot?.paused);
    const artwork = find('#music-artwork');
    const artworkUrl = bot?.metadata?.artworkUrl;
    const safeArtwork = typeof artworkUrl === 'string' && /^https:\/\//i.test(artworkUrl) ? artworkUrl : '';
    if (artwork.dataset.source !== safeArtwork) {
      artwork.dataset.source = safeArtwork; artwork.hidden = true; artwork.removeAttribute('src');
      if (safeArtwork) { artwork.onload = () => { artwork.hidden = false; }; artwork.onerror = () => { artwork.hidden = true; }; artwork.src = safeArtwork; }
    }
    const source = bot?.current || '';
    text('#music-source-kind', /(?:youtube\.com|youtu\.be)/i.test(source) ? 'YouTube' : /^https?:/i.test(source) ? 'Stream / Radio' : source ? 'Lokale Datei' : 'Audio');
    text(
      "#music-title",
      bot?.metadata?.title ||
        (bot?.current
          ? "Wiedergabe"
          : bot
            ? "Bereit für Musik"
            : "Musik bereitstellen"),
    );
    text(
      "#music-subtitle",
      bot
        ? [bot.id, bot.metadata?.artist, bot.metadata?.station]
            .filter(Boolean)
            .join(" · ")
        : "Verbinde einen Bot oder wähle ihn links aus.",
    );
    text("#music-current", bot?.current || "");
    text(
      "#music-client",
      bot
        ? `Bot ${bot.id} · ${bot.external ? `${bot.server.host.includes(':') ? `[${bot.server.host}]` : bot.server.host}:${bot.server.port}` : 'Hauptserver'} · Client-ID ${bot.clientId} · ${bot.channelId ? `Channel ${bot.channelId}` : 'Standardchannel beim Beitritt'} · ${bot.connected ? "Verbunden" : "Getrennt"} · ${bot.volume} % Lautstärke`
        : "Kein Bot gewählt.",
    );
    for (const [selector, error] of [
      ["#music-playback-error", bot?.error],
      [
        "#music-presentation-error",
        bot?.presentationError
          ? `Beschreibung / Avatar: ${bot.presentationError}`
          : null,
      ],
    ]) {
      text(selector, error || "");
      find(selector).hidden = !error;
    }
    const pause = find("#music-pause");
    pause.dataset.action = bot?.paused ? "resume" : "pause";
    pause.textContent = bot?.paused ? "Fortsetzen" : "Pausieren";
    const volume = find("#music-volume");
    if (!volume.dataset.dirty && document.activeElement !== volume && document.activeElement !== find('#music-volume-range')) {
      volume.value = String(bot?.volume ?? 50); find('#music-volume-range').value = volume.value;
    }
    const items = bot?.queued || [];
    find("#music-queue").replaceChildren(
      ...items.map((source) => {
        const li = document.createElement("li");
        li.textContent = source;
        return li;
      }),
    );
    text("#music-queue-count", `${items.length} Titel`);
    find("#music-queue-empty").hidden = items.length > 0;
    locks();
  }
  async function refresh() {
    const current = ++revision;
    const result = await api.request("/bots", { signal: abort.signal });
    if (disposed || current !== revision) return;
    bots = result;
    if (firstLoad) {
      find("#music-create-details").open = bots.length === 0;
      firstLoad = false;
    }
    if (pollingError) {
      pollingError = false;
      showError();
    }
    render();
  }
  async function write(path, body, message, method = "POST") {
    if (busy || disposed) return;
    busy = true;
    pollingError = false;
    revision++;
    locks();
    showError();
    text("#music-notice", "Aktion wird ausgeführt …");
    try {
      const result = await api.request(path, {
        method,
        signal: abort.signal,
        ...(body === undefined ? {} : { body: JSON.stringify(body) }),
      });
      if (disposed) return;
      if (path === "/bots") {
        selected = result.id;
        find("#music-create-details").open = false;
        find('#music-create [name="channelPassword"]').value = "";
        find('#music-create [name="serverPassword"]').value = "";
      }
      if (body?.action === "volume") find("#music-volume").dataset.dirty = "";
      if (body?.action === "move")
        find('#music-move-form [name="channelPassword"]').value = "";
      text("#music-notice", message);
      if (path.endsWith("/settings")) persistence.saved();
      api.notify(message, "success");
      await refresh();
    } catch (error) {
      if (!disposed) {
        showError(error.message);
        text("#music-notice", "Status vor erneutem Senden prüfen.");
      }
    } finally {
      if (!disposed) {
        busy = false;
        locks();
      }
    }
  }
  const botPath = () => `/bots/${encodeURIComponent(selected)}`;
  const action = (body, message) =>
    write(`${botPath()}/actions`, body, message);
  persistence = mountPersistence(audioPanel, "music", write, action);
  find('#music-create [name="target"]').addEventListener('change', locks);
  find("#music-create").addEventListener("submit", (event) => {
    event.preventDefault();
    const data = new FormData(event.currentTarget);
    void write(
      "/bots",
      {
        id: data.get("id"),
        nickname: data.get("nickname"),
        channelId: Number(data.get(data.get('target') === 'external' ? 'externalChannelId' : 'channelId')),
        channelPassword: data.get("channelPassword") || null,
        externalServer: data.get('target') === 'external' ? {
          host: String(data.get('serverHost')).trim().replace(/^\[([^\]]+)\]$/, '$1'),
          port: Number(data.get('serverPort')),
          password: data.get('serverPassword') || null,
        } : null,
        ...persistence.create(data),
      },
      "Musik-Bot verbunden.",
    );
  });
  for (const button of root.querySelectorAll("[data-action]"))
    button.addEventListener("click", () => {
      const messages = {
        pause: "Pausiert.",
        resume: "Wiedergabe fortgesetzt.",
        skip: "Titel übersprungen.",
        stop: "Wiedergabe gestoppt und Warteschlange geleert.",
      };
      void action(
        { action: button.dataset.action },
        messages[button.dataset.action],
      );
    });
  find("#music-source-form").addEventListener("submit", (event) => {
    event.preventDefault();
    const mode = event.submitter?.value || "play";
    void action(
      { action: mode, source: find("#music-source").value.trim() },
      mode === "play"
        ? "Wiedergabe wird geladen."
        : "Zur Warteschlange hinzugefügt.",
    );
  });
  find("#music-volume").addEventListener("input", (event) => {
    event.target.dataset.dirty = "true";
    find('#music-volume-range').value = event.target.value;
  });
  find('#music-volume-range').addEventListener('input', event => {
    find('#music-volume').dataset.dirty = 'true'; find('#music-volume').value = event.target.value;
  });
  find("#music-volume-form").addEventListener("submit", (event) => {
    event.preventDefault();
    void action(
      { action: "volume", volume: Number(find("#music-volume").value) },
      "Lautstärke gesetzt.",
    );
  });
  find("#music-move-form").addEventListener("submit", (event) => {
    event.preventDefault();
    const data = new FormData(event.currentTarget);
    void action(
      {
        action: "move",
        channelId: Number(data.get(selectedBot()?.external ? 'externalChannelId' : 'channelId')),
        channelPassword: data.get("channelPassword") || null,
      },
      "Bot-Channel aktualisiert.",
    );
  });
  find("#music-remove").addEventListener("click", () => {
    void write(botPath(), undefined, "Musik-Bot und gespeichertes Profil entfernt.", "DELETE");
  });
  try {
    await refresh();
    try {
      const channels = await api.request("/channels", { signal: abort.signal });
      if (!disposed)
        for (const select of audioPanel.querySelectorAll(
          'select[name="channelId"]',
        )) {
          for (const channel of channels) {
            const option = document.createElement("option");
            option.value = String(channel.id);
            option.textContent = `${channel.name} (#${channel.id})`;
            select.append(option);
          }
        }
    } catch (error) {
      if (!disposed)
        showError(`Channels konnten nicht geladen werden: ${error.message}`);
    }
    if (!disposed) locks();
  } catch (error) {
    if (!disposed) showError(error.message);
  }
  async function poll() {
    if (disposed) return;
    if (!busy)
      try {
        await refresh();
      } catch (error) {
        if (!disposed) {
          pollingError = true;
          showError(
            `Status konnte nicht aktualisiert werden: ${error.message}`,
          );
        }
      }
    if (!disposed) timer = setTimeout(poll, 4000);
  }
  if (!disposed) timer = setTimeout(poll, 4000);
  return () => {
    disposed = true;
    revision++;
    clearTimeout(timer);
    abort.abort();
    disposeVideo?.();
    root.replaceChildren();
  };
}

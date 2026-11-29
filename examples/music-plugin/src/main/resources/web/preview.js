/** Receives the bot's encoded VP8/Opus stream; no camera, microphone or YouTube embed. */
export function createPreview(root, api, notify) {
  const video = root.querySelector('#video-screen');
  const button = root.querySelector('#video-preview-toggle');
  const message = root.querySelector('#video-preview-state');
  const sound = root.querySelector('#video-preview-sound');
  const full = root.querySelector('#video-preview-fullscreen');
  let current, bot, sequence = 0, disposed = false;
  const say = text => { message.textContent = text; };
  function reset() {
    video.srcObject?.getTracks().forEach(track => track.stop()); video.srcObject = null; video.muted = true;
    root.dataset.preview = 'off'; button.textContent = 'Live-Vorschau öffnen'; button.disabled = !bot?.streamId || bot.phase !== 'PLAYING';
    sound.disabled = full.disabled = true; sound.textContent = 'Vorschau-Ton einschalten';
  }
  async function close(text = 'Vorschau ausgeschaltet') {
    sequence++; const old = current; current = null;
    if (old) {
      clearTimeout(old.timer); clearTimeout(old.deadline); old.abort.abort(); old.pc.close();
      // Idle expiry also releases sessions when the page disappears before DELETE arrives.
      if (old.session) void api.request(old.path + '/' + old.session, { method: 'DELETE', keepalive: true }).catch(() => {});
    }
    reset(); say(text);
  }
  async function start() {
    if (current) { await close(); return; }
    if (!bot?.streamId || bot.phase !== 'PLAYING') return;
    if (!globalThis.RTCPeerConnection) { say('Dieser Browser unterstützt keine Live-Vorschau.'); return; }
    const stamp = ++sequence;
    const pc = new RTCPeerConnection({ iceServers: [{ urls: 'stun:stun.l.google.com:19302' }], bundlePolicy: 'max-bundle' });
    const entry = { pc, abort: new AbortController(), path: `/video/${encodeURIComponent(bot.id)}/preview`, botId: bot.id, streamId: bot.streamId, cursor: 0, outgoing: [], candidateChain: Promise.resolve() };
    current = entry; root.dataset.preview = 'connecting'; button.disabled = true; say('Live-Verbindung wird aufgebaut …');
    const valid = () => !disposed && current === entry && sequence === stamp;
    const request = (suffix, options = {}) => api.request(entry.path + (entry.session ? '/' + entry.session : '') + suffix, { signal: entry.abort.signal, ...options });
    async function fail() { if (valid()) { await close('Vorschau nicht erreichbar. Öffentliche Video-IP und UDP-Freigaben prüfen.'); notify('Live-Vorschau konnte nicht verbunden werden.', 'error'); } }
    async function sendCandidates() {
      if (!entry.session || !entry.answered || !valid() || !entry.outgoing.length) return;
      const candidates = entry.outgoing.splice(0, 16);
      entry.candidateChain = entry.candidateChain.then(async () => {
        if (!valid()) return;
        await request('/candidates', { method: 'POST', body: JSON.stringify({ candidates }) });
      });
      await entry.candidateChain;
    }
    pc.onicecandidate = event => {
      if (!event.candidate || !valid()) return;
      entry.outgoing.push({ candidate: event.candidate.candidate, sdpMid: event.candidate.sdpMid, sdpMLineIndex: event.candidate.sdpMLineIndex }); void sendCandidates().catch(fail);
    };
    pc.ontrack = event => {
      if (!valid()) return;
      if (!video.srcObject) video.srcObject = event.streams[0] || new MediaStream();
      if (!video.srcObject.getTracks().includes(event.track)) video.srcObject.addTrack(event.track);
      void video.play().catch(() => { if (valid()) say('Wiedergabe im Browser blockiert. Vorschau erneut öffnen.'); });
    };
    pc.onconnectionstatechange = () => {
      if (!valid()) return;
      if (pc.connectionState === 'connected') { clearTimeout(entry.deadline); root.dataset.preview = 'live'; sound.disabled = full.disabled = false; say('Live vom Bot · Vorschau zunächst stumm'); }
      if (['failed','disconnected','closed'].includes(pc.connectionState)) void fail();
    };
    async function incoming(result) {
      for (const c of result.candidates || []) { if (!valid()) return; await pc.addIceCandidate(c); }
      entry.cursor = result.cursor;
    }
    async function poll() {
      if (!valid()) return;
      try { await incoming(await request(`?after=${entry.cursor}`)); }
      catch { if (valid()) await close('Die Wiedergabe wurde beendet oder gewechselt. Vorschau erneut öffnen.'); return; }
      if (valid()) entry.timer = setTimeout(poll, 1500);
    }
    try {
      const offer = await request('', { method: 'POST' });
      if (!valid()) { void api.request(entry.path + '/' + offer.session, { method: 'DELETE' }).catch(() => {}); return; }
      entry.session = offer.session;
      await pc.setRemoteDescription({ type: 'offer', sdp: offer.offer });
      await pc.setLocalDescription(await pc.createAnswer());
      await request('/answer', { method: 'POST', body: JSON.stringify({ sdp: pc.localDescription.sdp }) });
      entry.answered = true; await sendCandidates(); await incoming(offer);
      if (!valid()) return;
      button.disabled = false; button.textContent = 'Vorschau schließen';
      if (pc.connectionState !== 'connected') entry.deadline = setTimeout(fail, 25000); void poll();
    } catch { await fail(); }
  }
  button.onclick = () => { void start(); };
  sound.onclick = () => { video.muted = !video.muted; sound.textContent = video.muted ? 'Vorschau-Ton einschalten' : 'Vorschau stummschalten'; };
  full.onclick = () => { void video.requestFullscreen?.().catch(() => say('Vollbild ist in diesem Browser nicht verfügbar.')); };
  reset();
  return {
    update(next) {
      bot = next;
      if (current && (current.botId !== bot?.id || current.streamId !== bot?.streamId || !['PLAYING','PAUSED'].includes(bot?.phase))) void close('Wiedergabe gewechselt. Vorschau erneut öffnen.');
      button.disabled = !current && (!bot?.streamId || bot.phase !== 'PLAYING');
      if (!current && bot?.phase === 'PAUSED') say('Video pausiert. Für die Vorschau Wiedergabe fortsetzen.');
    },
    close,
    dispose() { disposed = true; void close(); },
  };
}

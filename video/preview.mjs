import { randomUUID } from 'node:crypto';

/** Authenticated web viewers reuse the encoder. No extra TS client or YouTube player is created. */
export class PreviewSessions {
  constructor(createPeer, transformOffer, changed, { limit = 2, idleMs = 45000 } = {}) {
    this.createPeer = createPeer; this.transformOffer = transformOffer; this.changed = changed;
    this.limit = limit; this.idleMs = idleMs; this.sessions = new Map(); this.closed = false;
    this.timer = setInterval(() => this.expire(), 1000); this.timer.unref();
  }
  expire(now = Date.now()) {
    for (const entry of this.sessions.values()) if (now - entry.touched > this.idleMs || now - entry.created > 7200000) void this.remove(entry);
  }
  get(owner, id) {
    this.expire(); const entry = this.sessions.get(id);
    if (this.closed || !entry || entry.owner !== owner) throw new Error('Video-Vorschau ist beendet. Vorschau neu öffnen.');
    entry.touched = Date.now(); return entry;
  }
  async open(owner) {
    if (!/^[a-f0-9]{64}$/.test(owner)) throw new Error('Video-Vorschau benötigt eine gültige Anmeldung.');
    this.expire();
    if (this.closed) throw new Error('Video-Vorschau ist beendet.');
    if (this.sessions.size >= this.limit) throw new Error('Video-Vorschau ist ausgelastet. Höchstens zwei Webvorschauen gleichzeitig.');
    const entry = { ...this.createPeer(), owner, id: randomUUID(), candidates: [], received: 0, created: Date.now(), touched: Date.now() };
    this.sessions.set(entry.id, entry);
    entry.pc.onIceCandidate.subscribe(c => { if (c && entry.candidates.length < 64) entry.candidates.push(c); });
    entry.pc.connectionStateChange.subscribe(state => {
      if (['failed', 'disconnected', 'closed'].includes(state)) void this.remove(entry);
      this.changed();
    });
    try {
      await entry.pc.setLocalDescription(await entry.pc.createOffer());
      if (this.sessions.get(entry.id) !== entry) throw new Error('Video-Vorschau wurde beendet.');
      return { session: entry.id, offer: this.transformOffer(entry.pc.localDescription.sdp), ...this.describe(entry, 0) };
    } catch { await this.remove(entry); throw new Error('Video-Vorschau konnte nicht verbunden werden. UDP-Freigaben prüfen.'); }
  }
  describe(entry, after) {
    if (!Number.isInteger(after) || after < 0 || after > entry.candidates.length) throw new Error('Video-Vorschau: ungültiger Kandidatenstand.');
    return { session: entry.id, state: entry.pc.connectionState, cursor: entry.candidates.length,
      candidates: entry.candidates.slice(after).map(c => ({ candidate: this.transformOffer('a=' + c.candidate).slice(2), sdpMid: c.sdpMid ?? null, sdpMLineIndex: c.sdpMLineIndex ?? null })) };
  }
  poll(owner, id, after = 0) { return this.describe(this.get(owner, id), after); }
  async answer(owner, id, sdp) {
    const entry = this.get(owner, id);
    if (entry.answered || typeof sdp !== 'string' || sdp.length > 16000 || !sdp.startsWith('v=0')) throw new Error('Video-Vorschau: ungültige Antwort.');
    entry.answered = true;
    try { await entry.pc.setRemoteDescription({ type: 'answer', sdp }); }
    catch { await this.remove(entry); throw new Error('Video-Vorschau: Aushandlung fehlgeschlagen.'); }
    return { accepted: true };
  }
  async candidates(owner, id, candidates) {
    const entry = this.get(owner, id);
    if (!Array.isArray(candidates) || candidates.length > 16 || candidates.reduce((sum, c) => sum + (typeof c?.candidate === 'string' ? c.candidate.length : 0), 0) > 8192 || entry.received + candidates.length > 64 || candidates.some(c => !c || typeof c.candidate !== 'string' || c.candidate.length > 2048 || !c.candidate.startsWith('candidate:') || /[\x00-\x1f]/.test(c.candidate) || (c.sdpMid != null && (typeof c.sdpMid !== 'string' || c.sdpMid.length > 32 || /[\x00-\x1f]/.test(c.sdpMid))) || (c.sdpMLineIndex != null && (!Number.isInteger(c.sdpMLineIndex) || c.sdpMLineIndex < 0 || c.sdpMLineIndex > 2)))) throw new Error('Video-Vorschau: ungültige ICE-Kandidaten.');
    entry.received += candidates.length;
    // mDNS host candidates can wait for DNS. Never block playback commands behind
    // that lookup; another host/reflexive candidate may already be connected.
    for (const c of candidates) void entry.pc.addIceCandidate(c).catch(() => {});
    return { accepted: true };
  }
  write(kind, packet) { for (const entry of this.sessions.values()) if (entry.pc.connectionState === 'connected') entry[kind].writeRtp(packet); }
  connected() { return [...this.sessions.values()].filter(e => e.pc.connectionState === 'connected').length; }
  async remove(entry) {
    if (this.sessions.get(entry.id) !== entry) return;
    this.sessions.delete(entry.id); entry.audio.stop(); entry.video.stop(); await entry.pc.close(); this.changed();
  }
  async disconnect(owner, id) { await this.remove(this.get(owner, id)); return { closed: true }; }
  async close() { this.closed = true; clearInterval(this.timer); await Promise.allSettled([...this.sessions.values()].map(e => this.remove(e))); }
}

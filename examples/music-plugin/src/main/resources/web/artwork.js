/** Cover first, then the exact avatar uploaded by the bot, then the record placeholder. */
export function mountArtwork(image, placeholder, api) {
  let key;
  let generation = 0;
  let active;
  let disposed = false;
  const avatars = new Map();
  function clear() {
    image.hidden = true;
    image.removeAttribute('src');
    image.removeAttribute('data-kind');
    placeholder.hidden = false;
  }
  function coverUrl(value) {
    try {
      const url = new URL(value);
      return url.protocol === 'https:' && !url.username && !url.password ? url.href : null;
    } catch { return null; }
  }
  // Decode off-screen so an old load/error event cannot change a newly selected bot.
  async function load(source, signal) {
    return new Promise((resolve, reject) => {
      const candidate = new Image();
      candidate.referrerPolicy = 'no-referrer';
      const timer = setTimeout(() => finish(new Error('Image timeout')), 5000);
      const cancelled = () => finish(new DOMException('Abgebrochen', 'AbortError'));
      function finish(error) {
        clearTimeout(timer);
        candidate.onload = candidate.onerror = null;
        signal.removeEventListener('abort', cancelled);
        if (error) { candidate.removeAttribute('src'); reject(error); }
        else resolve(candidate.src);
      }
      signal.addEventListener('abort', cancelled, { once: true });
      candidate.onload = () => finish(candidate.naturalWidth ? null : new Error('Empty image'));
      candidate.onerror = () => finish(new Error('Image unavailable'));
      if (signal.aborted) cancelled();
      else candidate.src = source;
    });
  }
  return {
    update(bot) {
      if (disposed) return;
      const cover = coverUrl(bot?.metadata?.artworkUrl);
      const next = JSON.stringify([bot?.id, cover, bot?.avatarRevision]);
      if (next === key) return;
      key = next;
      const current = ++generation;
      active?.abort();
      active = new AbortController();
      const signal = active.signal;
      clear();
      if (!bot) return;
      const show = async (source, kind, alt) => {
        const decoded = await load(source, signal);
        if (disposed || generation !== current) return;
        image.src = decoded;
        image.alt = alt;
        image.dataset.kind = kind;
        image.hidden = false;
        placeholder.hidden = true;
      };
      void (async () => {
        if (cover) {
          try { await show(cover, 'cover', `Cover: ${bot.metadata?.title || 'Aktueller Titel'}`); return; }
          catch { if (signal.aborted) return; }
        }
        if (!bot.avatarRevision) return;
        try {
          const cacheKey = `${bot.id}:${bot.avatarRevision}`;
          let avatar = avatars.get(cacheKey);
          if (!avatar) {
            avatar = await api.request(`/bots/${encodeURIComponent(bot.id)}/avatar`, { signal });
            if (disposed || generation !== current) return;
            if (!/^data:image\/jpeg;base64,[A-Za-z0-9+/]+=*$/.test(avatar?.dataUrl || '') || avatar.dataUrl.length > 90000)
              throw new Error('Invalid avatar');
            avatars.set(`${bot.id}:${avatar.revision}`, avatar);
            while (avatars.size > 8) avatars.delete(avatars.keys().next().value);
          }
          await show(avatar.dataUrl, 'avatar', `Avatar von ${bot.nickname || bot.id}`);
        } catch {
          // Retry transient avatar failures on the next status refresh, without disrupting playback.
          if (!disposed && generation === current && !signal.aborted) key = undefined;
        }
      })();
    },
    dispose() {
      disposed = true;
      generation++;
      active?.abort();
      avatars.clear();
      clear();
    },
  };
}

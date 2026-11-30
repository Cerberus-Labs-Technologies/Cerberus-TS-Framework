/** Shared audio/video profile controls. Polling never overwrites unsaved edits. */
export function mountPersistence(root, prefix, write, action) {
  const create = root.querySelector(`#${prefix}-create`);
  const fields = () => `<label>Lebensdauer<select name="permanent"><option value="false">Temporär · bis zum Neustart</option><option value="true">Permanent · automatisch starten</option></select></label><label>Startquelle <span class="music-muted">(optional)</span><input name="startSource" maxlength="8192" placeholder="YouTube-Link, Radio-URL oder Dateiname" autocomplete="off"></label><small>Permanente Bots verbinden sich beim Framework-Start im gespeicherten Channel und spielen diese Quelle. Ohne Quelle verbinden sie sich ohne Wiedergabe. Channel und Lautstärke werden bei Änderungen mitgespeichert.</small>`;
  const creation = document.createElement('div'); creation.className = 'music-form'; creation.innerHTML = fields();
  create.insertBefore(creation, create.querySelector('button'));
  const connection = root.querySelector(`#${prefix}-connection`);
  const form = document.createElement('form'); form.className = 'music-form music-separated'; form.id = `${prefix}-persistence`;
  form.innerHTML = fields() + '<button type="submit">Startverhalten speichern</button><button type="button" data-reconnect>Erneut verbinden</button><small>Pause und Stoppen ändern die Startquelle nicht. „Bot entfernen“ löscht auch das gespeicherte Profil.</small>';
  connection.prepend(form);
  let selected, dirty = false;
  form.addEventListener('input', () => { dirty = true; });
  form.addEventListener('change', () => { dirty = true; });
  form.onsubmit = event => {
    event.preventDefault();
    const data = new FormData(form);
    void write(`/${prefix === 'music' ? 'bots' : 'video'}/${encodeURIComponent(selected)}/settings`, {
      permanent: data.get('permanent') === 'true', startSource: String(data.get('startSource') || '').trim() || null,
    }, 'Startverhalten gespeichert.');
  };
  form.querySelector('[data-reconnect]').onclick = () => { void action({ action: 'connect' }, 'Bot neu verbunden.'); };
  return {
    create(data) { return { permanent: data.get('permanent') === 'true', startSource: String(data.get('startSource') || '').trim() || null }; },
    saved() { dirty = false; },
    render(bot, busy) {
      if (bot?.id !== selected) { selected = bot?.id; dirty = false; }
      if (!dirty) {
        form.elements.permanent.value = String(!!bot?.permanent);
        form.elements.startSource.value = bot?.startSource || '';
      }
      for (const element of form.elements) element.disabled = busy || !bot;
      form.querySelector('[data-reconnect]').hidden = !bot || bot.connected;
    },
  };
}

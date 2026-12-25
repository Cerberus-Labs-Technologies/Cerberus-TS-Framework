import { useEffect, useRef, useState, type FormEvent } from "react";
import { UploadIcon } from "@radix-ui/react-icons";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { type Api, type Plugin, type PluginPage, useResource } from "@/lib/api";

const labels: Record<string, string> = {
  ENABLED: "Aktiv",
  DISABLED: "Deaktiviert",
  INSTALLED: "Installiert",
  LOADED: "Geladen",
  ERROR: "Fehler",
  RESTART_REQUIRED: "Neustart nötig",
};
export function PluginsPage({
  api,
  refresh,
  pages,
  onChanged,
}: {
  api: Api;
  refresh: number;
  pages: PluginPage[];
  onChanged: () => void;
}) {
  const plugins = useResource<Plugin[]>(api, "/api/web/plugins", refresh);
  const [file, setFile] = useState<File>();
  const [activate, setActivate] = useState(true);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string>();
  const [notice, setNotice] = useState<string>();
  const [deleting, setDeleting] = useState<string>();
  const picker = useRef<HTMLInputElement>(null);
  const lock = useRef(false);
  const mounted = useRef(true);
  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
    };
  }, []);
  async function run(action: () => Promise<void>) {
    if (lock.current) return;
    lock.current = true;
    setBusy(true);
    setError(undefined);
    setNotice(undefined);
    try {
      await action();
    } catch (failure) {
      if (mounted.current)
        setError(
          failure instanceof Error
            ? failure.message
            : "Plugin-Aktion fehlgeschlagen.",
        );
    } finally {
      lock.current = false;
      if (mounted.current) {
        setBusy(false);
        plugins.retry();
        onChanged();
      }
    }
  }
  async function upload(event: FormEvent) {
    event.preventDefault();
    if (!file) return;
    if (
      !file.name.endsWith(".jar") ||
      file.size > 32 * 1024 * 1024 ||
      !file.size
    ) {
      setError("Wähle eine JAR-Datei mit maximal 32 MiB.");
      return;
    }
    const selected = file,
      enable = activate;
    await run(async () => {
      const plugin = await api.request<Plugin>(
        `/api/web/plugins/upload?filename=${encodeURIComponent(selected.name)}`,
        {
          method: "POST",
          headers: { "Content-Type": "application/java-archive" },
          body: selected,
        },
      );
      if (mounted.current) {
        setFile(undefined);
        if (picker.current) picker.current.value = "";
      }
      if (enable && !plugin.restartRequired) {
        try {
          await api.request(
            `/api/web/plugins/${encodeURIComponent(plugin.id)}/enable`,
            { method: "POST" },
          );
        } catch (failure) {
          throw new Error(
            `Plugin installiert. ${failure instanceof Error ? failure.message : "Aktivierung fehlgeschlagen."}`,
          );
        }
      }
      if (mounted.current)
        setNotice(
          plugin.restartRequired
            ? "Plugin installiert. Neue Datenbank-Entitäten werden beim nächsten Bot-Start eingebunden."
            : enable
              ? "Plugin hinzugefügt und direkt aktiviert."
              : "Plugin hinzugefügt. Du kannst es jetzt aktivieren.",
        );
    });
  }
  const active = plugins.data?.filter((plugin) => plugin.enabled).length ?? 0;
  return (
    <div className="plugin-management" aria-busy={busy}>
      {error && (
        <p className="inline-error" role="alert">
          {error}
        </p>
      )}
      {notice && (
        <p className="admin-notice" role="status">
          {notice}
        </p>
      )}
      <div className="plugin-layout">
        <section aria-labelledby="plugin-list-heading">
          <div className="list-heading">
            <h2 id="plugin-list-heading">Installierte Plugins</h2>
            <span className="text-muted-foreground">
              {active} von {plugins.data?.length ?? 0} aktiv
            </span>
          </div>
          {plugins.error && (
            <div className="plugin-list-feedback">
              <p className="inline-error" role="alert">
                {plugins.error}
              </p>
              <Button variant="outline" onClick={plugins.retry}>
                Erneut laden
              </Button>
            </div>
          )}
          {!plugins.data && plugins.loading ? (
            <p className="plugin-list-feedback" role="status">
              Plugins werden geladen …
            </p>
          ) : !plugins.data?.length ? (
            <div className="plugin-list-feedback">
              <h3>Keine Plugins installiert</h3>
              <p className="admin-help">
                Lade eine JAR-Datei hoch. Neue Plugins lassen sich direkt ohne
                Bot-Neustart aktivieren.
              </p>
            </div>
          ) : (
            <div className="plugin-list">
              {plugins.data.map((plugin) => {
                const requiredActive = plugin.requiredBy.filter((id) =>
                  plugins.data?.some(
                    (other) => other.id === id && other.loaded,
                  ),
                );
                return (
                  <article
                    className="plugin-row"
                    key={plugin.id}
                    aria-label={`Plugin ${plugin.name}`}
                  >
                    <div className="min-w-0 flex-1">
                      <div className="plugin-title">
                        <h3>{plugin.name}</h3>
                        <span className="text-muted-foreground">
                          v{plugin.version}
                        </span>
                        <span
                          className="plugin-state"
                          data-state={plugin.enabled ? "on" : plugin.state}
                        >
                          <span
                            className="status-dot"
                            data-connected={plugin.enabled}
                          />
                          {labels[plugin.state] || plugin.state}
                        </span>
                      </div>
                      <p className="plugin-description">
                        {plugin.description || plugin.id}
                      </p>
                      <p className="admin-help">
                        {[
                          plugin.filename,
                          plugin.authors.length &&
                            `von ${plugin.authors.join(", ")}`,
                          plugin.bundled && "mitgeliefert",
                        ]
                          .filter(Boolean)
                          .join(", ")}
                      </p>
                      {plugin.dependencies.length > 0 && (
                        <p className="admin-help">
                          Benötigt: {plugin.dependencies.join(", ")}
                        </p>
                      )}
                      {plugin.requiredBy.length > 0 && (
                        <p className="admin-help">
                          Benötigt von: {plugin.requiredBy.join(", ")}. Vor dem
                          Löschen zuerst diese Plugins entfernen.
                        </p>
                      )}
                      {plugin.error && (
                        <p className="inline-error mt-3" role="alert">
                          {plugin.error}
                        </p>
                      )}
                      {plugin.restartRequired && !plugin.error && (
                        <p className="admin-help">
                          Neue Datenbank-Entitäten benötigen einen Bot-Neustart.
                        </p>
                      )}
                      {plugin.id === "music" && plugin.enabled && (
                        <p className="admin-help">
                          Deaktivieren trennt die Musik- und Video-Bots dieses
                          Plugins.
                        </p>
                      )}
                      <div className="plugin-actions">
                        {plugin.enabled || plugin.loaded ? (
                          <Button
                            variant="outline"
                            disabled={busy || requiredActive.length > 0}
                            title={
                              requiredActive.length
                                ? `Zuerst deaktivieren: ${requiredActive.join(", ")}`
                                : undefined
                            }
                            onClick={() =>
                              void run(async () => {
                                await api.request(
                                  `/api/web/plugins/${encodeURIComponent(plugin.id)}/disable`,
                                  { method: "POST" },
                                );
                                if (mounted.current)
                                  setNotice(`${plugin.name} deaktiviert.`);
                              })
                            }
                          >
                            Deaktivieren
                          </Button>
                        ) : (
                          <Button
                            disabled={busy || plugin.restartRequired}
                            onClick={() =>
                              void run(async () => {
                                await api.request(
                                  `/api/web/plugins/${encodeURIComponent(plugin.id)}/enable`,
                                  { method: "POST" },
                                );
                                if (mounted.current)
                                  setNotice(`${plugin.name} aktiviert.`);
                              })
                            }
                          >
                            Aktivieren
                          </Button>
                        )}
                        {pages
                          .filter(
                            (page) =>
                              page.plugin === plugin.id && plugin.enabled,
                          )
                          .map((page) => (
                            <Button variant="outline" asChild key={page.id}>
                              <a href={`#/plugins/${page.plugin}/${page.id}`}>
                                {page.title} öffnen
                              </a>
                            </Button>
                          ))}
                        <Button
                          variant="outline"
                          className="plugin-delete"
                          disabled={busy || plugin.requiredBy.length > 0}
                          onClick={() => setDeleting(plugin.id)}
                        >
                          Löschen
                        </Button>
                      </div>
                      {deleting === plugin.id && (
                        <div
                          className="plugin-delete-confirm"
                          role="group"
                          aria-label={`Löschen von ${plugin.name} bestätigen`}
                        >
                          <p className="font-bold">{plugin.name} löschen?</p>
                          <p className="admin-help">
                            Das Plugin wird deaktiviert und seine JAR-Datei
                            entfernt. Konfiguration und Plugin-Daten bleiben
                            erhalten.
                            {plugin.bundled
                              ? " Es bleibt auch nach einem Pelikan-Neustart entfernt."
                              : ""}
                          </p>
                          <div className="plugin-actions">
                            <Button
                              variant="destructive"
                              disabled={busy}
                              onClick={() =>
                                void run(async () => {
                                  await api.request(
                                    `/api/web/plugins/${encodeURIComponent(plugin.id)}`,
                                    { method: "DELETE" },
                                  );
                                  if (mounted.current) {
                                    setDeleting(undefined);
                                    setNotice(
                                      `${plugin.name} gelöscht. Plugin-Daten bleiben erhalten.`,
                                    );
                                  }
                                })
                              }
                            >
                              Endgültig löschen
                            </Button>
                            <Button
                              variant="outline"
                              disabled={busy}
                              onClick={() => setDeleting(undefined)}
                            >
                              Abbrechen
                            </Button>
                          </div>
                        </div>
                      )}
                    </div>
                  </article>
                );
              })}
            </div>
          )}
          <p className="admin-help plugin-note">
            Aktivieren lädt das Plugin direkt. Deaktivieren entfernt seine
            Befehle, Listener, Aufgaben und Web-Seiten. Der Zustand bleibt nach
            einem Bot-Neustart erhalten.
          </p>
        </section>
        <section className="panel" aria-labelledby="plugin-upload-heading">
          <div className="panel-heading">
            <h2 id="plugin-upload-heading">Plugin hinzufügen</h2>
          </div>
          <form className="plugin-upload-form" onSubmit={upload}>
            <div className="space-y-2">
              <label htmlFor="plugin-jar" className="admin-label">
                Plugin-JAR
              </label>
              <Input
                ref={picker}
                id="plugin-jar"
                type="file"
                accept=".jar,application/java-archive"
                disabled={busy}
                required
                onChange={(event) => setFile(event.target.files?.[0])}
                aria-describedby="plugin-upload-help"
              />
              <p id="plugin-upload-help" className="admin-help">
                Mit plugin.yml oder META-INF/cerberus.properties, höchstens 32
                MiB. Installiere nur Plugins aus vertrauenswürdigen Quellen.
              </p>
            </div>
            <label className="plugin-autoload">
              <input
                type="checkbox"
                checked={activate}
                disabled={busy}
                onChange={(event) => setActivate(event.target.checked)}
              />
              <span>Nach dem Upload direkt aktivieren</span>
            </label>
            <Button type="submit" disabled={busy || !file}>
              <UploadIcon />
              {busy
                ? "Aktion läuft …"
                : activate
                  ? "Hochladen & aktivieren"
                  : "Plugin hochladen"}
            </Button>
          </form>
        </section>
      </div>
    </div>
  );
}

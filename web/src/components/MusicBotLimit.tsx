import { useEffect, useRef, useState } from "react";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { type Api } from "@/lib/api";

type Limits = {
  maxBots: number;
  allocatedBots: number;
  minBots: number;
  upperBound: number;
};
const endpoint = "/api/web/music/settings";

export function MusicBotLimit({
  api,
  editable,
  refresh,
}: {
  api: Api;
  editable: boolean;
  refresh: number;
}) {
  const [limits, setLimits] = useState<Limits>();
  const [draft, setDraft] = useState<string>();
  const [busy, setBusy] = useState(false);
  const [loadError, setLoadError] = useState<string>();
  const [writeError, setWriteError] = useState<string>();
  const error = writeError || loadError;
  const [notice, setNotice] = useState<string>();
  const [retry, setRetry] = useState(0);
  const revision = useRef(0);
  const saving = useRef<AbortController | null>(null);
  useEffect(
    () => () => {
      saving.current?.abort();
      revision.current++;
    },
    [api],
  );
  useEffect(() => {
    if (busy) return;
    const abort = new AbortController();
    let timer: ReturnType<typeof setTimeout>;
    async function load() {
      const current = ++revision.current;
      try {
        const result = await api.request<Limits>(endpoint, {
          signal: abort.signal,
        });
        if (!abort.signal.aborted && current === revision.current) {
          setLimits(result);
          setLoadError(undefined);
        }
      } catch (failure) {
        if (!abort.signal.aborted && current === revision.current)
          setLoadError(
            failure instanceof Error
              ? failure.message
              : "Limit konnte nicht geladen werden.",
          );
      } finally {
        if (!abort.signal.aborted) timer = setTimeout(load, 6000);
      }
    }
    void load();
    return () => {
      abort.abort();
      clearTimeout(timer);
    };
  }, [api, refresh, retry, busy]);
  const value = draft ?? (limits ? String(limits.maxBots) : "");
  const valid =
    /^\d+$/.test(value) && Number(value) >= 1 && Number(value) <= 32;
  async function save(event: React.FormEvent) {
    event.preventDefault();
    if (!editable || !limits || !valid || saving.current) return;
    const abort = new AbortController();
    saving.current = abort;
    revision.current++;
    setBusy(true);
    setLoadError(undefined);
    setWriteError(undefined);
    setNotice(undefined);
    try {
      const result = await api.request<Limits>(endpoint, {
        method: "PUT",
        body: JSON.stringify({ maxBots: Number(value) }),
        signal: abort.signal,
      });
      if (!abort.signal.aborted) {
        setLimits(result);
        setDraft(undefined);
        setNotice("Musik-Bot-Limit gespeichert und sofort angewendet.");
      }
    } catch (failure) {
      if (!abort.signal.aborted)
        setWriteError(
          failure instanceof Error
            ? failure.message
            : "Limit konnte nicht gespeichert werden.",
        );
    } finally {
      if (saving.current === abort) saving.current = null;
      if (!abort.signal.aborted) setBusy(false);
    }
  }
  return (
    <section
      className="panel music-limit-panel"
      aria-labelledby="music-limit-title"
      aria-busy={busy}
    >
      <div>
        <h2 id="music-limit-title">Musik-Bot-Limit</h2>
        <p>
          {limits
            ? `Aktuelles Limit: ${limits.maxBots} · Belegte Plätze: ${limits.allocatedBots}`
            : "Limit wird geladen …"}
        </p>
        <p id="music-limit-help">
          1 bis 32 Bots. Ein niedrigeres Limit lässt vorhandene Bots verbunden.
          Neue Bots sind erst unterhalb des Limits möglich.
        </p>
        <details>
          <summary>Welche Bots zählen?</summary>
          <p>
            Alle Audio-Bots des gemeinsamen Musikdienstes zählen, auch
            permanente und externe Bots. Getrennte Bots geben ihren Platz beim
            Entfernen frei; gespeicherte, noch nicht gestartete Profile belegen
            keinen Platz. Private Musikdienste von Plugins und Video-Bots haben
            eigene Grenzen.
          </p>
        </details>
        {limits && limits.allocatedBots > limits.maxBots && (
          <p className="admin-notice" role="status">
            Das Limit ist überschritten. Vorhandene Bots laufen weiter; entferne
            Bots oder erhöhe das Limit, um weitere zu verbinden.
          </p>
        )}
      </div>
      {editable ? (
        <form onSubmit={save} className="music-limit-form">
          <label htmlFor="music-max-bots">Maximale Anzahl der Musikbots</label>
          <Input
            id="music-max-bots"
            type="number"
            min="1"
            max="32"
            step="1"
            required
            aria-describedby="music-limit-help"
            value={value}
            onChange={(event) => {
              setDraft(event.target.value);
              setNotice(undefined);
            }}
            disabled={!limits || busy}
          />
          <Button
            type="submit"
            disabled={
              !limits || busy || !valid || Number(value) === limits.maxBots
            }
          >
            {busy ? "Wird gespeichert …" : "Limit speichern"}
          </Button>
        </form>
      ) : (
        <p>Nur Administratoren können dieses Limit ändern.</p>
      )}
      {error && (
        <div className="inline-error" role="alert">
          <p>{error}</p>
          <Button
            variant="outline"
            type="button"
            disabled={busy}
            onClick={() => {
              setWriteError(undefined);
              setRetry((value) => value + 1);
            }}
          >
            Erneut laden
          </Button>
        </div>
      )}
      {notice && (
        <p className="admin-notice" role="status">
          {notice}
        </p>
      )}
    </section>
  );
}

import { useState, type ReactNode } from "react";
import { PauseIcon, PlayIcon, TrackNextIcon } from "@radix-ui/react-icons";
import { Button } from "@/components/ui/button";
import { ChannelTree } from "@/components/ChannelTree";
import { Empty, InlineError, LoadingRows } from "@/components/States";
import {
  useResource,
  type Api,
  type Channel,
  type Client,
  type MusicBot,
  type Status,
} from "@/lib/api";

export function Overview({
  api,
  refresh,
  status,
  statusError,
  onRetryStatus,
  tools,
  musicPage,
  canControlMusic,
}: {
  api: Api;
  refresh: number;
  status?: Status;
  statusError?: string;
  onRetryStatus: () => void;
  tools: ReactNode;
  musicPage?: string;
  canControlMusic: boolean;
}) {
  const channels = useResource<Channel[]>(api, "/api/web/channels", refresh);
  const clients = useResource<Client[]>(api, "/api/web/clients", refresh);
  const music = useResource<MusicBot[]>(api, "/api/web/music", refresh);
  const [selected, setSelected] = useState<number>();
  const channel = channels.data?.find((item) => item.id === selected);
  const parent = channels.data?.find((item) => item.id === channel?.parentId);
  const online =
    clients.data?.length ??
    (status?.onlineClients != null && status.queryClients != null
      ? Math.max(0, status.onlineClients - status.queryClients)
      : undefined);
  const headline = statusError
    ? "Keine aktuellen Daten"
    : !status
      ? "Server wird abgefragt"
      : !status.connected
        ? "Keine Verbindung zum Server"
        : online == null
          ? "Verbunden"
          : `${online}${status.maxClients ? ` von ${status.maxClients}` : ""} online`;
  return (
    <>
      <div className="sheet-head">
        <p className="headline">{headline}</p>
        {tools}
      </div>
      <InlineError message={statusError} retry={onRetryStatus} />
      <div className="overview-grid">
        <section aria-labelledby="overview-channels">
          <h2 id="overview-channels" className="section-title">
            Wer ist wo
          </h2>
          <InlineError message={channels.error} retry={channels.retry} />
          {!channels.data && channels.loading ? (
            <LoadingRows />
          ) : channels.data?.length ? (
            <ChannelTree
              channels={channels.data}
              clients={clients.data ?? []}
              selected={selected}
              onSelect={(id) =>
                setSelected((current) => (current === id ? undefined : id))
              }
            />
          ) : (
            <Empty title="Keine Channels geladen">
              Sobald eine TeamSpeak-Verbindung besteht, erscheint hier deine
              Channelstruktur.
            </Empty>
          )}
        </section>
        <div className="overview-aside">
          <section aria-labelledby="overview-music">
            <h2 id="overview-music" className="section-title">
              {music.data?.some((bot) => bot.current && !bot.paused)
                ? "Jetzt läuft"
                : "Musik"}
            </h2>
            <InlineError message={music.error} retry={music.retry} />
            {music.data?.length ? (
              <div className="grid gap-3">
                {[...music.data]
                  .sort((a, b) => Number(!!b.current) - Number(!!a.current))
                  .map((bot) => (
                    <NowPlaying
                      key={bot.id}
                      api={api}
                      bot={bot}
                      controls={canControlMusic}
                      onChanged={music.retry}
                    />
                  ))}
              </div>
            ) : (
              !music.error && (
                <p className="text-muted-foreground">
                  {music.data
                    ? "Noch kein Musik-Bot verbunden."
                    : "Musik-Bots werden geladen …"}
                </p>
              )
            )}
            {musicPage && (
              <a className="text-link mt-3" href={musicPage}>
                Musik-Bots verwalten
              </a>
            )}
          </section>
          <section aria-labelledby="overview-detail">
            <h2 id="overview-detail" className="section-title">
              {channel ? channel.name : "Server"}
            </h2>
            {channel ? (
              <dl className="detail-list">
                <div>
                  <dt>Verbundene Clients</dt>
                  <dd>{channel.clients ?? "Unbekannt"}</dd>
                </div>
                <div>
                  <dt>Übergeordneter Channel</dt>
                  <dd>
                    {parent?.name ??
                      (channel.parentId ? `#${channel.parentId}` : "Keiner")}
                  </dd>
                </div>
                <div>
                  <dt>Channel-ID</dt>
                  <dd>{channel.id}</dd>
                </div>
              </dl>
            ) : (
              <dl className="detail-list">
                <div>
                  <dt>Channels</dt>
                  <dd>{channels.data?.length ?? "Unbekannt"}</dd>
                </div>
                <div>
                  <dt>TeamSpeak-Version</dt>
                  <dd>{status?.version ?? "Unbekannt"}</dd>
                </div>
                <div>
                  <dt>Server-ID</dt>
                  <dd>{status?.serverId ?? "Unbekannt"}</dd>
                </div>
              </dl>
            )}
          </section>
        </div>
      </div>
    </>
  );
}

function NowPlaying({
  api,
  bot,
  controls,
  onChanged,
}: {
  api: Api;
  bot: MusicBot;
  controls: boolean;
  onChanged: () => void;
}) {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string>();
  async function act(action: "pause" | "resume" | "skip") {
    setBusy(true);
    setError(undefined);
    try {
      await api.request(
        `/api/plugins/music/bots/${encodeURIComponent(bot.id)}/actions`,
        { method: "POST", body: JSON.stringify({ action }) },
      );
      onChanged();
    } catch (failure) {
      setError(
        failure instanceof Error
          ? failure.message
          : "Der Musik-Bot hat nicht geantwortet.",
      );
    } finally {
      setBusy(false);
    }
  }
  if (!bot.current && !bot.error)
    return (
      <p className="idle-bot">
        <strong>{bot.id}</strong>
        <span>{bot.connected ? "Spielt gerade nichts" : "Getrennt"}</span>
      </p>
    );
  const credits = [bot.metadata?.artist, bot.metadata?.station]
    .filter(Boolean)
    .join(", ");
  return (
    <article className="now-playing" aria-label={`Musik-Bot ${bot.id}`}>
      <p className="now-playing-title">
        {bot.metadata?.title ??
          (bot.current ? "Audio läuft" : "Keine Wiedergabe")}
      </p>
      {credits && <p className="now-playing-credits">{credits}</p>}
      <p className="now-playing-bot">
        {bot.id}
        {!bot.connected
          ? ", getrennt"
          : bot.paused
            ? ", pausiert"
            : `, Lautstärke ${bot.volume} %`}
      </p>
      {(error || bot.error) && (
        <p className="now-playing-error" role={error ? "alert" : undefined}>
          {error || bot.error}
        </p>
      )}
      {controls && bot.connected && bot.current && (
        <div className="now-playing-actions">
          <Button
            variant="gold"
            disabled={busy}
            onClick={() => void act(bot.paused ? "resume" : "pause")}
          >
            {bot.paused ? <PlayIcon /> : <PauseIcon />}
            {bot.paused ? "Fortsetzen" : "Pausieren"}
          </Button>
          <Button
            variant="on-dark"
            disabled={busy}
            onClick={() => void act("skip")}
          >
            <TrackNextIcon />
            Nächster Titel
          </Button>
        </div>
      )}
    </article>
  );
}

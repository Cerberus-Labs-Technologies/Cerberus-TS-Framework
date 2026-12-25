import { useRef, useState, type FormEvent } from "react";
import {
  EditorSections,
  FormLabel,
  json,
  useOperation,
} from "@/components/Administration";
import {
  DoneNotice,
  Empty,
  InlineError,
  LoadingRows,
  SearchRow,
} from "@/components/States";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import {
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from "@/components/ui/table";
import { useResource, type Api, type Channel, type Client } from "@/lib/api";
import { useRevealEditor } from "@/lib/reveal";

/** The server reuses client IDs, so only both together name a connection. */
type Person = Client & { uniqueId: string };
const groups = (client: Client) =>
  client.serverGroups.map((group) => `#${group}`).join(", ") || "Keine";

export function ClientsPage({
  api,
  refresh,
  canAdminister,
}: {
  api: Api;
  refresh: number;
  canAdminister: boolean;
}) {
  const clients = useResource<Client[]>(api, "/api/web/clients", refresh);
  const channels = useResource<Channel[]>(api, "/api/web/channels", refresh);
  const [search, setSearch] = useState("");
  const [selected, setSelected] = useState<Person>();
  const [section, setSection] = useState("poke");
  const [banned, setBanned] = useState<string>();
  const editor = useRef<HTMLElement>(null);
  const opener = useRef<HTMLButtonElement>(null);
  useRevealEditor(editor, selected && `${selected.id} ${selected.uniqueId}`);
  const channelName = (id: number) =>
    channels.data?.find((channel) => channel.id === id)?.name ?? `#${id}`;
  const filtered = clients.data?.filter((client) =>
    client.nickname
      .toLocaleLowerCase("de")
      .includes(search.toLocaleLowerCase("de")),
  );
  // After a reconnect the same person is back under another client ID.
  const same = clients.data?.filter(
    (client) => client.uniqueId === selected?.uniqueId,
  );
  const connected =
    same?.find((client) => client.id === selected?.id) ?? same?.[0];
  const list = (
    <section aria-label="Verbundene Clients">
      {banned && (
        <DoneNotice key={banned}>
          {banned} <a href="#/moderation">Zur Bannliste</a>
        </DoneNotice>
      )}
      <SearchRow
        label="Clients suchen"
        placeholder="Nach Namen filtern"
        value={search}
        onChange={setSearch}
        shown={filtered?.length}
        total={clients.data?.length}
        one="Client"
        many="Clients"
      />
      <InlineError message={clients.error} retry={clients.retry} />
      {!clients.data && clients.loading ? (
        <LoadingRows />
      ) : filtered?.length ? (
        <Table className="stacked-table clients-table">
          <TableHeader>
            <TableRow>
              <TableHead>Client</TableHead>
              <TableHead>Channel</TableHead>
              {!selected && (
                <>
                  <TableHead>Servergruppen</TableHead>
                  <TableHead className="text-right">Client-ID</TableHead>
                </>
              )}
              {canAdminister && (
                <TableHead>
                  <span className="sr-only">Aktion</span>
                </TableHead>
              )}
            </TableRow>
          </TableHeader>
          <TableBody>
            {filtered.map((client) => {
              const open = Boolean(selected) && client.id === connected?.id;
              return (
                <TableRow
                  key={client.id}
                  data-state={open ? "selected" : undefined}
                >
                  <TableCell>
                    <span className="flex min-w-0 items-center gap-3">
                      <span className="client-initial" aria-hidden="true">
                        {client.nickname.slice(0, 1).toUpperCase()}
                      </span>
                      <span className="client-nickname">{client.nickname}</span>
                    </span>
                  </TableCell>
                  <TableCell data-label="Channel">
                    {channelName(client.channelId)}
                  </TableCell>
                  {!selected && (
                    <>
                      <TableCell data-label="Servergruppen">
                        {groups(client)}
                      </TableCell>
                      <TableCell data-label="Client-ID" className="text-right">
                        {client.id}
                      </TableCell>
                    </>
                  )}
                  {canAdminister && (
                    <TableCell className="row-action">
                      {client.uniqueId && (
                        <Button
                          variant="outline"
                          aria-label={`${client.nickname} verwalten`}
                          aria-expanded={open}
                          onClick={(event) => {
                            opener.current = event.currentTarget;
                            setBanned(undefined);
                            setSelected(open ? undefined : (client as Person));
                          }}
                        >
                          Verwalten
                        </Button>
                      )}
                    </TableCell>
                  )}
                </TableRow>
              );
            })}
          </TableBody>
        </Table>
      ) : (
        <Empty
          title={
            search ? "Kein Client passt zur Suche" : "Keine Clients verbunden"
          }
        >
          {search
            ? "Versuche einen anderen Namen."
            : "Verbundene Benutzer und Voice-Bots erscheinen hier. Query-Verbindungen sind ausgeblendet."}
        </Empty>
      )}
    </section>
  );
  return (
    <div className={selected && "admin-layout clients-layout"}>
      {list}
      {selected && (
        <section
          ref={editor}
          className="panel editor-panel"
          aria-labelledby="client-editor"
        >
          <div className="panel-heading">
            <h2 id="client-editor">
              {connected?.nickname ?? selected.nickname}
            </h2>
            <Button
              variant="outline"
              onClick={() => {
                setSelected(undefined);
                opener.current?.focus();
              }}
            >
              Schließen
            </Button>
          </div>
          <ClientEditor
            key={`${selected.id} ${selected.uniqueId}`}
            api={api}
            person={selected}
            connected={connected}
            channels={channels.data ?? []}
            section={section}
            onSection={setSection}
            onChanged={clients.retry}
            onBanned={(message) => {
              setSelected(undefined);
              setBanned(message);
              clients.retry();
            }}
          />
        </section>
      )}
    </div>
  );
}

const durations: [seconds: number, label: string][] = [
  [600, "10 Minuten"],
  [3600, "1 Stunde"],
  [86400, "1 Tag"],
  [604800, "7 Tage"],
  [2592000, "30 Tage"],
  [0, "Dauerhaft"],
];
function ClientEditor({
  api,
  person,
  connected,
  channels,
  section,
  onSection,
  onChanged,
  onBanned,
}: {
  api: Api;
  person: Person;
  connected?: Client;
  channels: Channel[];
  section: string;
  onSection: (value: string) => void;
  onChanged: () => void;
  onBanned: (message: string) => void;
}) {
  const op = useOperation();
  const [message, setMessage] = useState(""),
    [channelId, setChannelId] = useState(""),
    [kickReason, setKickReason] = useState(""),
    [seconds, setSeconds] = useState(86400),
    [banReason, setBanReason] = useState(""),
    [includeIp, setIncludeIp] = useState(false);
  const nickname = connected?.nickname ?? person.nickname;
  const act = async (action: string, body: object, success: string) => {
    const done = await op.run(
      (signal) =>
        api.request(
          `/api/web/clients/${connected?.id}/${action}`,
          json("POST", { uniqueId: person.uniqueId, ...body }, signal),
        ),
      success,
    );
    onChanged();
    return done;
  };
  const kick = (from: "channel" | "server") =>
    act(
      "kick",
      { from, reason: kickReason },
      from === "server" ? "Vom Server gekickt." : "Aus dem Channel gekickt.",
    );
  async function ban(event: FormEvent) {
    event.preventDefault();
    const duration = durations.find(([value]) => value === seconds)![1];
    const done = `${nickname} ist ${seconds ? `für ${duration}` : "dauerhaft"} gebannt.`;
    if (
      await op.run(
        (signal) =>
          api.request(
            "/api/web/bans",
            json(
              "POST",
              {
                uniqueId: person.uniqueId,
                clientId: connected?.id,
                seconds,
                reason: banReason,
                includeIp: includeIp && Boolean(connected),
              },
              signal,
            ),
          ),
        done,
      )
    )
      onBanned(done);
  }
  const reasonHelp = "Bekommt die Person angezeigt. Höchstens 80 Zeichen.";
  const present = [
    {
      id: "poke",
      title: "Anstupsen",
      content: (
        <form
          onSubmit={async (event) => {
            event.preventDefault();
            if (await act("poke", { message }, "Angestupst.")) setMessage("");
          }}
        >
          <fieldset disabled={op.busy} className="admin-form">
            <legend className="sr-only">{nickname} anstupsen</legend>
            <FormLabel
              label="Nachricht"
              help="Öffnet sich als Fenster im TeamSpeak-Client. Höchstens 100 Zeichen."
            >
              <Input
                required
                maxLength={100}
                value={message}
                onChange={(event) => setMessage(event.target.value)}
              />
            </FormLabel>
            <Button type="submit">Client anstupsen</Button>
          </fieldset>
        </form>
      ),
    },
    {
      id: "move",
      title: "Verschieben",
      content: (
        <form
          onSubmit={async (event) => {
            event.preventDefault();
            const target = channels.find(({ id }) => id === Number(channelId));
            if (
              await act(
                "move",
                { channelId: Number(channelId) },
                `Nach ${target?.name ?? `#${channelId}`} verschoben.`,
              )
            )
              setChannelId("");
          }}
        >
          <fieldset disabled={op.busy} className="admin-form">
            <legend className="sr-only">{nickname} verschieben</legend>
            <FormLabel label="Ziel-Channel">
              <select
                required
                value={channelId}
                onChange={(event) => setChannelId(event.target.value)}
              >
                <option value="">Channel wählen</option>
                {channels
                  .filter(({ id }) => id !== connected?.channelId)
                  .map(({ id, name }) => (
                    <option key={id} value={id}>
                      {name} (#{id})
                    </option>
                  ))}
              </select>
            </FormLabel>
            <Button type="submit">Client verschieben</Button>
          </fieldset>
        </form>
      ),
    },
    {
      id: "kick",
      title: "Kicken",
      content: (
        <form
          onSubmit={(event) => {
            event.preventDefault();
            void kick("channel");
          }}
        >
          <fieldset disabled={op.busy} className="admin-form">
            <legend className="sr-only">{nickname} kicken</legend>
            <FormLabel label="Grund" help={reasonHelp}>
              <Input
                maxLength={80}
                value={kickReason}
                onChange={(event) => setKickReason(event.target.value)}
              />
            </FormLabel>
            {/* Enter takes the milder one. */}
            <div className="admin-actions">
              <Button type="submit">Aus dem Channel kicken</Button>
              <Button
                type="button"
                variant="destructive"
                onClick={() => void kick("server")}
              >
                Vom Server kicken
              </Button>
            </div>
          </fieldset>
        </form>
      ),
    },
  ];
  const banning = {
    id: "ban",
    title: "Bannen",
    content: (
      <form onSubmit={ban}>
        <fieldset disabled={op.busy} className="admin-form">
          <legend className="sr-only">{nickname} bannen</legend>
          <FormLabel label="Dauer">
            <select
              value={seconds}
              onChange={(event) => setSeconds(Number(event.target.value))}
            >
              {durations.map(([value, label]) => (
                <option key={value} value={value}>
                  {label}
                </option>
              ))}
            </select>
          </FormLabel>
          <FormLabel label="Grund" help={reasonHelp}>
            <Input
              maxLength={80}
              value={banReason}
              onChange={(event) => setBanReason(event.target.value)}
            />
          </FormLabel>
          {connected && (
            <div>
              <label className="admin-check">
                <input
                  type="checkbox"
                  checked={includeIp}
                  onChange={(event) => setIncludeIp(event.target.checked)}
                  aria-describedby="ban-ip-help"
                />
                Auch die IP-Adresse sperren
              </label>
              <p id="ban-ip-help" className="admin-help">
                Gebannt wird die TeamSpeak-Identität. Die IP-Sperre erschwert
                eine neue Identität, trifft aber jeden unter dieser Adresse.
              </p>
            </div>
          )}
          <Button type="submit" variant="destructive">
            Client bannen
          </Button>
        </fieldset>
      </form>
    ),
  };
  return (
    <div className="admin-body">
      <dl className="detail-list client-details">
        {connected && (
          <>
            <div>
              <dt>Servergruppen</dt>
              <dd>{groups(connected)}</dd>
            </div>
            <div>
              <dt>Client-ID</dt>
              <dd>{connected.id}</dd>
            </div>
          </>
        )}
        <div>
          <dt>Eindeutige ID</dt>
          <dd>{person.uniqueId}</dd>
        </div>
      </dl>
      {op.feedback}
      {!connected && (
        <p className="admin-note" role="status">
          Nicht mehr verbunden. Bannen geht weiterhin.
        </p>
      )}
      {connected ? (
        <EditorSections
          label="Aktionen"
          value={section}
          onChange={onSection}
          sections={[...present, banning]}
        />
      ) : (
        banning.content
      )}
    </div>
  );
}

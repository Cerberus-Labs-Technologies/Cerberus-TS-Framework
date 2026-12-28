import { useRef, useState, type FormEvent } from "react";
import {
  EditorSections,
  ErrorBox,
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
  useResource,
  type Api,
  type BotAccess,
  type BotCommand,
  type BotGroup,
  type BotPermissions,
  type BotPerson,
  type BotRight,
  type Client,
} from "@/lib/api";
import { useRevealEditor } from "@/lib/reveal";

const root = "/api/web/bot-permissions";
const accessPath = (uniqueId: string) =>
  `${root}/access?uniqueId=${encodeURIComponent(uniqueId)}`;
/** Neither a permission nor an identity can look like this. */
const other = " other";
const byName = (a: string, b: string) => a.localeCompare(b, "de");
const list = (names: string[]) => new Intl.ListFormat("de").format(names);
const count = (value: number, one: string, many: string) =>
  `${value} ${value === 1 ? one : many}`;

type Person = { uniqueId: string; name: string; entry?: BotPerson };
/** Everybody with an entry first, then who is connected and has none. */
function listPeople(data: BotPermissions, clients: Client[] = []): Person[] {
  const online = new Map(
    clients.flatMap((client) =>
      client.uniqueId ? [[client.uniqueId, client.nickname] as const] : [],
    ),
  );
  const stored = data.people.map((entry) => ({
    uniqueId: entry.uniqueId,
    name: online.get(entry.uniqueId) ?? entry.nickname ?? entry.uniqueId,
    entry,
  }));
  const known = new Set(data.people.map((entry) => entry.uniqueId));
  const rest = [...online]
    .filter(([uniqueId]) => !known.has(uniqueId))
    .map(([uniqueId, name]) => ({ uniqueId, name }));
  const sorted = <T extends Person>(people: T[]) =>
    people.sort((a, b) => byName(a.name, b.name));
  return [...sorted(stored), ...sorted(rest)];
}
function summary({ entry }: Person) {
  if (!entry) return "Keine eigenen Rechte";
  if (entry.permissions.some(({ name, value }) => name === "*" && value > 0))
    return "Vollzugriff";
  return [
    entry.permissions.length &&
      count(entry.permissions.length, "Recht", "Rechte"),
    entry.groups.length && count(entry.groups.length, "Gruppe", "Gruppen"),
  ]
    .filter(Boolean)
    .join(", ");
}
const covers = (entry: string, permission: string) =>
  entry === "*" ||
  entry === permission ||
  (entry.endsWith(".*") && permission.startsWith(entry.slice(0, -1)));
const unlocks = (commands: BotCommand[], entry: string) =>
  commands.filter(({ permission }) => permission && covers(entry, permission));
const inherits = (groups: BotGroup[], from: string, target: string): boolean =>
  groups
    .find(({ id }) => id === from)
    ?.parents.some((id) => id === target || inherits(groups, id, target)) ??
  false;

export function BotPermissionsPage({
  api,
  refresh,
}: {
  api: Api;
  refresh: number;
}) {
  const [view, setView] = useState<"people" | "groups">("people");
  const [changed, setChanged] = useState(0);
  const permissions = useResource<BotPermissions>(api, root, refresh + changed);
  const clients = useResource<Client[]>(
    api,
    "/api/web/clients",
    refresh,
    15000,
  );
  const props = permissions.data && {
    api,
    refresh: refresh + changed,
    data: permissions.data,
    people: listPeople(permissions.data, clients.data),
    onChanged: () => setChanged((value) => value + 1),
  };
  return (
    <div className="admin-page bot-permissions">
      <div className="segments" role="group" aria-label="Bereich">
        {(["people", "groups"] as const).map((value) => (
          <button
            key={value}
            type="button"
            className="segment"
            aria-pressed={view === value}
            onClick={() => setView(value)}
          >
            {value === "people" ? "Personen" : "Gruppen"}
          </button>
        ))}
      </div>
      {(permissions.error || clients.error) && (
        <InlineError
          message={permissions.error || clients.error}
          retry={permissions.error ? permissions.retry : clients.retry}
        />
      )}
      {!props ? (
        permissions.loading && <LoadingRows />
      ) : view === "people" ? (
        <People {...props} />
      ) : (
        <Groups {...props} />
      )}
    </div>
  );
}
type ViewProps = {
  api: Api;
  refresh: number;
  data: BotPermissions;
  people: Person[];
  onChanged: () => void;
};
type SectionProps = { section: string; onSection: (value: string) => void };

/** One operation per editor, so that a new message replaces the previous one. */
function useChange(api: Api, onChanged: () => void) {
  const op = useOperation();
  return {
    ...op,
    change: async (
      method: string,
      path: string,
      body: object,
      success: string,
    ) => {
      const done = await op.run(
        (signal) => api.request(root + path, json(method, body, signal)),
        success,
      );
      onChanged();
      return done;
    },
  };
}

function People({ people, ...props }: ViewProps) {
  const [search, setSearch] = useState("");
  const [selected, setSelected] = useState<Person>();
  const [adding, setAdding] = useState(false);
  const [section, setSection] = useState("rights");
  const editor = useRef<HTMLElement>(null);
  useRevealEditor(editor, adding ? other : selected?.uniqueId);
  const shown = people.filter(({ name, uniqueId }) =>
    `${name} ${uniqueId}`
      .toLocaleLowerCase("de")
      .includes(search.toLocaleLowerCase("de")),
  );
  // Somebody without rights who has left is in no list, but stays open here.
  const person = selected && {
    ...selected,
    entry: undefined,
    ...people.find(({ uniqueId }) => uniqueId === selected.uniqueId),
  };
  return (
    <div className="admin-layout">
      <section aria-labelledby="people-list">
        <div className="list-heading">
          <h2 id="people-list">Personen</h2>
          <Button
            variant="outline"
            onClick={() => {
              setAdding(true);
              setSelected(undefined);
            }}
          >
            Person per ID öffnen
          </Button>
        </div>
        <SearchRow
          label="Personen suchen"
          placeholder="Name oder eindeutige ID"
          value={search}
          onChange={setSearch}
          shown={shown.length}
          total={people.length}
          one="Person"
          many="Personen"
        />
        {shown.length ? (
          <div className="admin-list">
            {shown.map((item) => (
              <button
                key={item.uniqueId}
                type="button"
                className="admin-list-item"
                aria-pressed={item.uniqueId === selected?.uniqueId}
                onClick={() => {
                  setSelected(item);
                  setAdding(false);
                }}
              >
                <span>{item.name}</span>
                <small>{summary(item)}</small>
              </button>
            ))}
          </div>
        ) : (
          <Empty
            title={
              search ? "Keine Person passt zur Suche" : "Noch keine Personen"
            }
          >
            Wer nicht verbunden ist und keine Rechte hat, lässt sich über die
            eindeutige ID öffnen.
          </Empty>
        )}
      </section>
      <section
        ref={editor}
        className="panel editor-panel"
        aria-labelledby="person-editor"
      >
        <div className="panel-heading">
          <h2 id="person-editor">
            {adding
              ? "Person per ID öffnen"
              : (person?.name ?? "Person bearbeiten")}
          </h2>
        </div>
        {adding ? (
          <FindPerson
            api={props.api}
            prefix={props.data.prefix}
            onFound={(found) => {
              setSelected(found);
              setAdding(false);
            }}
          />
        ) : person ? (
          <PersonEditor
            key={person.uniqueId}
            person={person}
            section={section}
            onSection={setSection}
            {...props}
          />
        ) : (
          <p className="editor-hint">
            Wähle in der Liste eine Person, um ihre Rechte und Gruppen zu ändern
            und zu sehen, welche Befehle sie nutzen darf.
          </p>
        )}
      </section>
    </div>
  );
}
function FindPerson({
  api,
  prefix,
  onFound,
}: {
  api: Api;
  prefix: string;
  onFound: (person: Person) => void;
}) {
  const op = useOperation();
  const [uniqueId, setUniqueId] = useState("");
  return (
    <div className="admin-body">
      {op.feedback}
      <form
        onSubmit={async (event) => {
          event.preventDefault();
          const id = uniqueId.trim();
          let name = id;
          if (
            await op.run(async (signal) => {
              const found = await api.request<BotAccess>(accessPath(id), {
                signal,
              });
              name = found.nickname ?? id;
            }, "")
          )
            onFound({ uniqueId: id, name });
        }}
      >
        <fieldset disabled={op.busy} className="admin-form">
          <legend className="sr-only">Person per ID öffnen</legend>
          <FormLabel
            label="Eindeutige ID"
            help={`Der Bot nennt sie der Person im Chat auf ${prefix}whoami.`}
          >
            <Input
              required
              autoComplete="off"
              spellCheck={false}
              value={uniqueId}
              onChange={(event) => setUniqueId(event.target.value)}
            />
          </FormLabel>
          <Button type="submit">Person öffnen</Button>
        </fieldset>
      </form>
    </div>
  );
}
function PersonEditor({
  api,
  refresh,
  data,
  person,
  section,
  onSection,
  onChanged,
}: Omit<ViewProps, "people"> & { person: Person } & SectionProps) {
  const { change, busy, feedback } = useChange(api, onChanged);
  const { uniqueId, entry } = person;
  const access = useResource<BotAccess>(
    api,
    accessPath(uniqueId),
    refresh,
    15000,
  );
  const joined = entry?.groups ?? [];
  const linked =
    access.data?.groups.filter(({ id }) => !joined.includes(id)) ?? [];
  const available = data.groups.filter(({ id }) => !joined.includes(id));
  const [group, setGroup] = useState("");
  return (
    <div className="admin-body">
      <dl className="detail-list client-details">
        <div>
          <dt>Eindeutige ID</dt>
          <dd>{uniqueId}</dd>
        </div>
      </dl>
      {feedback}
      <EditorSections
        label="Bereiche der Person"
        value={section}
        onChange={onSection}
        sections={[
          {
            id: "rights",
            title: "Rechte",
            content: (
              <RightsEditor
                data={data}
                rights={entry?.permissions ?? []}
                fixed={entry?.fixed}
                busy={busy}
                onSet={(permission, value) =>
                  change(
                    "PUT",
                    "/people/permissions",
                    { uniqueId, permission, value },
                    "Recht gespeichert.",
                  )
                }
                onRemove={(permission) =>
                  change(
                    "DELETE",
                    "/people/permissions",
                    { uniqueId, permission },
                    "Recht entfernt.",
                  )
                }
              />
            ),
          },
          {
            id: "groups",
            title: "Gruppen",
            content: (
              <section aria-label="Gruppen der Person">
                <ErrorBox message={access.error} />
                <div className="admin-rights">
                  {joined.map((id) => (
                    <div key={id} className="admin-permission">
                      <strong>{id}</strong>
                      <Button
                        variant="outline"
                        disabled={busy}
                        aria-label={`Aus Gruppe ${id} entfernen`}
                        onClick={() =>
                          void change(
                            "DELETE",
                            "/people/groups",
                            { uniqueId, group: id },
                            "Aus der Gruppe entfernt.",
                          )
                        }
                      >
                        Entfernen
                      </Button>
                    </div>
                  ))}
                  {linked.map(({ id }) => (
                    <div key={id} className="admin-permission">
                      <div>
                        <strong>{id}</strong>
                        <p className="admin-help">
                          Über die verknüpfte TeamSpeak-Servergruppe
                        </p>
                      </div>
                    </div>
                  ))}
                  {!joined.length && !linked.length && (
                    <p className="admin-help">In keiner Gruppe.</p>
                  )}
                </div>
                {available.length ? (
                  <form
                    onSubmit={async (event) => {
                      event.preventDefault();
                      if (
                        await change(
                          "PUT",
                          "/people/groups",
                          { uniqueId, group },
                          "Gruppe zugewiesen.",
                        )
                      )
                        setGroup("");
                    }}
                  >
                    <fieldset disabled={busy} className="admin-form">
                      <legend>Gruppe zuweisen</legend>
                      <FormLabel label="Gruppe">
                        <select
                          required
                          value={group}
                          onChange={(event) => setGroup(event.target.value)}
                        >
                          <option value="">Gruppe wählen</option>
                          {available.map(({ id }) => (
                            <option key={id}>{id}</option>
                          ))}
                        </select>
                      </FormLabel>
                      <Button type="submit">Gruppe zuweisen</Button>
                    </fieldset>
                  </form>
                ) : (
                  !data.groups.length && (
                    <p className="admin-help">
                      Es gibt noch keine Gruppe. Oben unter „Gruppen“ kannst du
                      eine anlegen.
                    </p>
                  )
                )}
              </section>
            ),
          },
          {
            id: "commands",
            title: "Befehle",
            content: <Commands data={data} access={access} />,
          },
        ]}
      />
    </div>
  );
}
function Commands({
  data,
  access,
}: {
  data: BotPermissions;
  access: { data?: BotAccess; error?: string; loading: boolean };
}) {
  const free = data.commands.filter(({ permission }) => !permission);
  // Commands with the same demand always share the same answer.
  const demands = new Map<string, BotCommand[]>();
  for (const command of data.commands)
    if (command.permission) {
      const key = `${command.permission} ${command.minimum}`;
      demands.set(key, [...(demands.get(key) ?? []), command]);
    }
  const reason = (
    command: BotCommand,
    { allowed, value, entry, groups }: BotAccess["commands"][number],
  ) => {
    if (value === null || !entry) return `Es fehlt ${command.permission}.`;
    const source = groups.length
      ? `Gruppe ${groups.join(", übernommen von ")}`
      : "eigenes Recht";
    if (allowed) return `Durch ${entry} (${source}).`;
    if (value <= 0) return `Verboten durch ${entry} (${source}).`;
    return `Verlangt den Wert ${command.minimum}, ${entry} gibt nur ${value} (${source}).`;
  };
  return (
    <section aria-label="Nutzbare Befehle">
      <ErrorBox message={access.error} />
      {access.data?.complete === false && (
        <p className="admin-note" role="status">
          Ohne TeamSpeak-Verbindung fehlen Rechte aus verknüpften Servergruppen.
        </p>
      )}
      {!access.data ? (
        access.loading && <LoadingRows />
      ) : (
        <div className="admin-rights">
          {[...demands].map(([key, commands]) => {
            const result = access.data?.commands.find(
              ({ name }) => name === commands[0].name,
            );
            return (
              result && (
                <div key={key} className="admin-permission">
                  <div>
                    <code>
                      {commands
                        .map(({ name }) => data.prefix + name)
                        .join(", ")}
                    </code>
                    <p className="admin-help">{reason(commands[0], result)}</p>
                  </div>
                  <span className="bot-verdict" data-allowed={result.allowed}>
                    {result.allowed ? "Erlaubt" : "Nicht erlaubt"}
                  </span>
                </div>
              )
            );
          })}
        </div>
      )}
      {free.length > 0 && (
        <p className="admin-help">
          Ohne Recht nutzbar:{" "}
          {free.map(({ name }) => data.prefix + name).join(", ")}
        </p>
      )}
    </section>
  );
}

function RightsEditor({
  data,
  rights,
  fixed = false,
  parents = [],
  busy,
  onSet,
  onRemove,
}: {
  data: BotPermissions;
  rights: BotRight[];
  fixed?: boolean;
  parents?: string[];
  busy: boolean;
  onSet: (permission: string, value: number) => Promise<boolean>;
  onRemove: (permission: string) => Promise<boolean>;
}) {
  const [choice, setChoice] = useState(""),
    [typed, setTyped] = useState(""),
    [allow, setAllow] = useState(true),
    [value, setValue] = useState<string>();
  const names = (commands: BotCommand[]) =>
    commands.map(({ name }) => data.prefix + name).join(", ");
  const known = [
    ...new Set(data.commands.flatMap(({ permission }) => permission ?? [])),
  ].sort(byName);
  const permission = choice === other ? typed.trim() : choice;
  const unlocked = permission ? unlocks(data.commands, permission) : [];
  const needed = Math.max(1, ...unlocked.map(({ minimum }) => minimum));
  const effect = ({ name, value }: BotRight) => {
    if (fixed && name === "*")
      return "Steht in der Bot-Konfiguration und wird bei jedem Start gesetzt.";
    if (name === "*")
      return value > 0 ? "Schaltet alle Befehle frei." : "Sperrt alle Befehle.";
    const commands = unlocks(data.commands, name);
    if (!commands.length) return "Kein geladener Befehl verlangt es.";
    return value > 0
      ? `Schaltet ${names(commands)} frei.`
      : `Sperrt ${names(commands)}.`;
  };
  async function submit(event: FormEvent) {
    event.preventDefault();
    if (await onSet(permission, allow ? Number(value ?? needed) : 0)) {
      setChoice("");
      setTyped("");
      setAllow(true);
      setValue(undefined);
    }
  }
  return (
    <section aria-label="Rechte bearbeiten">
      <div className="admin-rights">
        {rights.map((right) => (
          <div key={right.name} className="admin-permission">
            <div>
              <code>{right.name}</code>
              <p className="admin-help">
                {right.value <= 0
                  ? "Verboten"
                  : right.value === 1
                    ? "Erlaubt"
                    : `Erlaubt mit Wert ${right.value}`}
                . {effect(right)}
              </p>
            </div>
            {!(fixed && right.name === "*") && (
              <Button
                variant="outline"
                disabled={busy}
                aria-label={`Recht ${right.name} entfernen`}
                onClick={() => void onRemove(right.name)}
              >
                Entfernen
              </Button>
            )}
          </div>
        ))}
        {!rights.length && <p className="admin-help">Keine eigenen Rechte.</p>}
        {parents.length > 0 && (
          <p className="admin-help">
            Übernimmt die Rechte von {list(parents)}.
          </p>
        )}
      </div>
      <form onSubmit={submit}>
        <fieldset disabled={busy} className="admin-form">
          <legend>Recht hinzufügen</legend>
          <FormLabel
            label="Recht"
            help={
              choice && choice !== other && choice !== "*"
                ? `Gilt für ${names(unlocked)}.`
                : undefined
            }
          >
            <select
              required
              value={choice}
              onChange={(event) => {
                setChoice(event.target.value);
                setValue(undefined);
              }}
            >
              <option value="">Recht wählen</option>
              {known.map((name) => (
                <option key={name} value={name}>
                  {name}
                </option>
              ))}
              {!fixed && (
                <option value="*">Vollzugriff auf alle Befehle</option>
              )}
              <option value={other}>Anderes Recht eingeben</option>
            </select>
          </FormLabel>
          {choice === other && (
            <FormLabel
              label="Name des Rechts"
              help={
                unlocked.length
                  ? `Gilt für ${names(unlocked)}.`
                  : "Mit .* am Ende gilt es für alles darunter, zum Beispiel cerberus.*"
              }
            >
              <Input
                required
                autoComplete="off"
                spellCheck={false}
                value={typed}
                onChange={(event) => setTyped(event.target.value)}
              />
            </FormLabel>
          )}
          <div
            className="admin-actions bot-effect"
            role="radiogroup"
            aria-label="Wirkung"
          >
            {[true, false].map((option) => (
              <label key={String(option)} className="admin-check">
                <input
                  type="radio"
                  name="effect"
                  checked={allow === option}
                  onChange={() => setAllow(option)}
                />
                {option ? "Erlauben" : "Verbieten"}
              </label>
            ))}
          </div>
          {allow && (choice === other || needed > 1) && (
            <FormLabel
              label="Wert"
              help={
                needed > 1
                  ? `Mindestens ein Befehl verlangt den Wert ${needed}.`
                  : "1 genügt, solange das Plugin nichts anderes verlangt."
              }
            >
              <Input
                type="number"
                required
                min={1}
                max={2147483647}
                value={value ?? needed}
                onChange={(event) => setValue(event.target.value)}
              />
            </FormLabel>
          )}
          <Button type="submit">Recht hinzufügen</Button>
        </fieldset>
      </form>
    </section>
  );
}

function Groups({ people, ...props }: ViewProps) {
  const { data, api, onChanged } = props;
  const [selected, setSelected] = useState<string>();
  const [creating, setCreating] = useState(false);
  const [section, setSection] = useState("rights");
  const [deleted, setDeleted] = useState<string>();
  const editor = useRef<HTMLElement>(null);
  useRevealEditor(editor, creating ? other : selected);
  const group = data.groups.find(({ id }) => id === selected);
  const open = (id?: string) => {
    setSelected(id);
    setCreating(!id);
    setDeleted(undefined);
  };
  return (
    <div className="admin-layout">
      <section aria-labelledby="bot-group-list">
        {deleted && (
          <DoneNotice key={deleted}>
            Die Gruppe „{deleted}“ ist gelöscht.
          </DoneNotice>
        )}
        <div className="list-heading">
          <h2 id="bot-group-list">Gruppen</h2>
          <Button variant="outline" onClick={() => open()}>
            Neue Gruppe
          </Button>
        </div>
        {data.groups.length ? (
          <div className="admin-list">
            {[...data.groups]
              .sort((a, b) => byName(a.id, b.id))
              .map((item) => (
                <button
                  key={item.id}
                  type="button"
                  className="admin-list-item"
                  aria-pressed={!creating && item.id === selected}
                  onClick={() => open(item.id)}
                >
                  <span>{item.id}</span>
                  <small>
                    {count(item.permissions.length, "Recht", "Rechte")},{" "}
                    {count(item.members.length, "Mitglied", "Mitglieder")}
                  </small>
                </button>
              ))}
          </div>
        ) : (
          <Empty title="Noch keine Gruppen">
            Eine Gruppe bündelt Rechte für mehrere Personen oder für alle in
            einer TeamSpeak-Servergruppe.
          </Empty>
        )}
      </section>
      <section
        ref={editor}
        className="panel editor-panel"
        aria-labelledby="bot-group-editor"
      >
        <div className="panel-heading">
          <h2 id="bot-group-editor">
            {creating ? "Neue Gruppe" : (group?.id ?? "Gruppe bearbeiten")}
          </h2>
        </div>
        {creating ? (
          <CreateGroup
            api={api}
            onChanged={onChanged}
            onCreated={(id) => {
              open(id);
              setSection("rights");
            }}
          />
        ) : group ? (
          <GroupEditor
            key={group.id}
            group={group}
            people={people}
            section={section}
            onSection={setSection}
            onDeleted={() => {
              setSelected(undefined);
              setDeleted(group.id);
            }}
            {...props}
          />
        ) : (
          <p className="editor-hint">
            Wähle in der Liste eine Gruppe, um Rechte und Mitglieder zu ändern
            oder sie mit einer Servergruppe zu verknüpfen.
          </p>
        )}
      </section>
    </div>
  );
}
function CreateGroup({
  api,
  onChanged,
  onCreated,
}: {
  api: Api;
  onChanged: () => void;
  onCreated: (id: string) => void;
}) {
  const { change, busy, feedback } = useChange(api, onChanged);
  const [name, setName] = useState("");
  return (
    <div className="admin-body">
      {feedback}
      <form
        onSubmit={async (event) => {
          event.preventDefault();
          const group = name.trim();
          if (await change("POST", "/groups", { group }, "Gruppe erstellt."))
            onCreated(group);
        }}
      >
        <fieldset disabled={busy} className="admin-form">
          <legend className="sr-only">Neue Gruppe</legend>
          <FormLabel
            label="Gruppenname"
            help="Lässt sich später nicht ändern. Höchstens 40 Zeichen."
          >
            <Input
              required
              maxLength={40}
              value={name}
              onChange={(event) => setName(event.target.value)}
            />
          </FormLabel>
          <Button type="submit">Gruppe erstellen</Button>
        </fieldset>
      </form>
    </div>
  );
}
type ServerGroup = { id: number; name: string; type: number | null };
function GroupEditor({
  api,
  refresh,
  data,
  people,
  group,
  section,
  onSection,
  onChanged,
  onDeleted,
}: ViewProps & { group: BotGroup; onDeleted: () => void } & SectionProps) {
  const { change, busy, feedback } = useChange(api, onChanged);
  const serverGroups = useResource<ServerGroup[]>(
    api,
    "/api/web/groups/server",
    refresh,
    60000,
  );
  const [member, setMember] = useState(""),
    [typed, setTyped] = useState(""),
    [link, setLink] = useState<string>(),
    [parent, setParent] = useState("");
  const nameOf = (uniqueId: string) =>
    people.find((person) => person.uniqueId === uniqueId)?.name ?? uniqueId;
  const linkedName =
    group.serverGroup &&
    (serverGroups.data?.find(({ id }) => id === group.serverGroup)?.name ??
      `#${group.serverGroup}`);
  const missing =
    group.serverGroup !== null &&
    serverGroups.data?.every(({ id }) => id !== group.serverGroup);
  const heirs = data.groups.filter(({ parents }) => parents.includes(group.id));
  const affected = [
    group.members.length > 0 &&
      count(group.members.length, "Mitglied", "Mitglieder"),
    linkedName && `die Servergruppe „${linkedName}“`,
    ...heirs.map(({ id }) => `die Gruppe „${id}“`),
  ].filter((item): item is string => Boolean(item));
  const candidates = data.groups.filter(
    ({ id }) =>
      id !== group.id &&
      !group.parents.includes(id) &&
      !inherits(data.groups, id, group.id),
  );
  const body = { group: group.id };
  return (
    <div className="admin-body">
      {feedback}
      <EditorSections
        label="Bereiche der Gruppe"
        value={section}
        onChange={onSection}
        sections={[
          {
            id: "rights",
            title: "Rechte",
            content: (
              <>
                <RightsEditor
                  data={data}
                  rights={group.permissions}
                  parents={group.parents}
                  busy={busy}
                  onSet={(permission, value) =>
                    change(
                      "PUT",
                      "/groups/permissions",
                      { ...body, permission, value },
                      "Recht gespeichert.",
                    )
                  }
                  onRemove={(permission) =>
                    change(
                      "DELETE",
                      "/groups/permissions",
                      { ...body, permission },
                      "Recht entfernt.",
                    )
                  }
                />
              </>
            ),
          },
          {
            id: "members",
            title: "Mitglieder",
            content: (
              <section aria-label="Mitglieder der Gruppe">
                {linkedName && (
                  <p>
                    Die Rechte gelten auch für alle in der Servergruppe „
                    {linkedName}“.
                  </p>
                )}
                <div className="admin-rights">
                  {[...group.members]
                    .sort((a, b) => byName(nameOf(a), nameOf(b)))
                    .map((uniqueId) => (
                      <div key={uniqueId} className="admin-permission">
                        <strong>{nameOf(uniqueId)}</strong>
                        <Button
                          variant="outline"
                          disabled={busy}
                          aria-label={`${nameOf(uniqueId)} aus der Gruppe entfernen`}
                          onClick={() =>
                            void change(
                              "DELETE",
                              "/people/groups",
                              { ...body, uniqueId },
                              "Aus der Gruppe entfernt.",
                            )
                          }
                        >
                          Entfernen
                        </Button>
                      </div>
                    ))}
                  {!group.members.length && (
                    <p className="admin-help">Noch keine Mitglieder.</p>
                  )}
                </div>
                <form
                  onSubmit={async (event) => {
                    event.preventDefault();
                    const uniqueId = member === other ? typed.trim() : member;
                    if (
                      await change(
                        "PUT",
                        "/people/groups",
                        { ...body, uniqueId },
                        "Mitglied hinzugefügt.",
                      )
                    ) {
                      setMember("");
                      setTyped("");
                    }
                  }}
                >
                  <fieldset disabled={busy} className="admin-form">
                    <legend>Mitglied hinzufügen</legend>
                    <FormLabel label="Person">
                      <select
                        required
                        value={member}
                        onChange={(event) => setMember(event.target.value)}
                      >
                        <option value="">Person wählen</option>
                        {people
                          .filter(
                            ({ uniqueId }) => !group.members.includes(uniqueId),
                          )
                          .map(({ uniqueId, name }) => (
                            <option key={uniqueId} value={uniqueId}>
                              {name}
                            </option>
                          ))}
                        <option value={other}>Andere Person per ID</option>
                      </select>
                    </FormLabel>
                    {member === other && (
                      <FormLabel label="Eindeutige ID">
                        <Input
                          required
                          autoComplete="off"
                          spellCheck={false}
                          value={typed}
                          onChange={(event) => setTyped(event.target.value)}
                        />
                      </FormLabel>
                    )}
                    <Button type="submit">Mitglied hinzufügen</Button>
                  </fieldset>
                </form>
              </section>
            ),
          },
          {
            id: "general",
            title: "Allgemein",
            content: (
              <div className="bot-general">
                <form
                  onSubmit={async (event) => {
                    event.preventDefault();
                    const value = link ?? String(group.serverGroup ?? "");
                    if (
                      await change(
                        "PUT",
                        "/groups/server-group",
                        { ...body, serverGroup: value ? Number(value) : null },
                        value
                          ? "Servergruppe verknüpft."
                          : "Verknüpfung aufgehoben.",
                      )
                    )
                      setLink(undefined);
                  }}
                >
                  <fieldset disabled={busy} className="admin-form">
                    <legend>Mit einer Servergruppe verknüpfen</legend>
                    <ErrorBox message={serverGroups.error} />
                    <FormLabel
                      label="TeamSpeak-Servergruppe"
                      help="Wer in dieser Servergruppe ist, hat automatisch die Rechte dieser Bot-Gruppe."
                    >
                      <select
                        value={link ?? group.serverGroup ?? ""}
                        onChange={(event) => setLink(event.target.value)}
                      >
                        <option value="">Keine</option>
                        {serverGroups.data
                          ?.filter(({ type }) => type === 1)
                          .map(({ id, name }) => (
                            <option key={id} value={id}>
                              {name} (#{id})
                            </option>
                          ))}
                        {group.serverGroup !== null &&
                          (missing || !serverGroups.data) && (
                            <option value={group.serverGroup}>
                              #{group.serverGroup}
                              {missing && " (nicht mehr vorhanden)"}
                            </option>
                          )}
                      </select>
                    </FormLabel>
                    <Button type="submit">Servergruppe speichern</Button>
                  </fieldset>
                </form>
                <section aria-label="Übernommene Rechte">
                  <h3>Rechte übernehmen</h3>
                  {group.parents.length > 0 && (
                    <div className="admin-rights">
                      {group.parents.map((id) => (
                        <div key={id} className="admin-permission">
                          <strong>{id}</strong>
                          <Button
                            variant="outline"
                            disabled={busy}
                            aria-label={`Rechte von ${id} nicht mehr übernehmen`}
                            onClick={() =>
                              void change(
                                "DELETE",
                                "/groups/parents",
                                { ...body, parent: id },
                                "Übernahme beendet.",
                              )
                            }
                          >
                            Entfernen
                          </Button>
                        </div>
                      ))}
                    </div>
                  )}
                  {candidates.length ? (
                    <form
                      onSubmit={async (event) => {
                        event.preventDefault();
                        if (
                          await change(
                            "PUT",
                            "/groups/parents",
                            { ...body, parent },
                            `Rechte von ${parent} übernommen.`,
                          )
                        )
                          setParent("");
                      }}
                    >
                      <fieldset disabled={busy} className="admin-form">
                        <legend className="sr-only">Rechte übernehmen</legend>
                        <FormLabel label="Von Gruppe">
                          <select
                            required
                            value={parent}
                            onChange={(event) => setParent(event.target.value)}
                          >
                            <option value="">Gruppe wählen</option>
                            {candidates.map(({ id }) => (
                              <option key={id}>{id}</option>
                            ))}
                          </select>
                        </FormLabel>
                        <Button type="submit">Rechte übernehmen</Button>
                      </fieldset>
                    </form>
                  ) : (
                    <p className="admin-help">
                      Keine weitere Gruppe, von der sich Rechte übernehmen
                      lassen.
                    </p>
                  )}
                </section>
                <details className="admin-danger">
                  <summary>Gruppe löschen</summary>
                  <p>
                    „{group.id}“ wird dauerhaft gelöscht.{" "}
                    {affected.length
                      ? `Ihre Rechte entfallen für ${list(affected)}.`
                      : "Niemand nutzt sie."}
                  </p>
                  <Button
                    variant="destructive"
                    disabled={busy}
                    onClick={async () => {
                      if (
                        await change(
                          "DELETE",
                          "/groups",
                          body,
                          "Gruppe gelöscht.",
                        )
                      )
                        onDeleted();
                    }}
                  >
                    Endgültig löschen
                  </Button>
                </details>
              </div>
            ),
          },
        ]}
      />
    </div>
  );
}

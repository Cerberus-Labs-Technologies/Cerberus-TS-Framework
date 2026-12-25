import { useState } from "react";
import { json, useOperation } from "@/components/Administration";
import {
  DoneNotice,
  Empty,
  InlineError,
  LoadingRows,
  SearchRow,
} from "@/components/States";
import { Button } from "@/components/ui/button";
import {
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from "@/components/ui/table";
import {
  ApiError,
  useResource,
  type Api,
  type AuditEntry,
  type Ban,
} from "@/lib/api";

type Props = { api: Api; refresh: number };
export function ModerationPage(props: Props) {
  const [view, setView] = useState<"bans" | "audit">("bans");
  return (
    <div className="admin-page">
      <div className="segments" role="group" aria-label="Bereich">
        <button
          type="button"
          className="segment"
          aria-pressed={view === "bans"}
          onClick={() => setView("bans")}
        >
          Bannliste
        </button>
        <button
          type="button"
          className="segment"
          aria-pressed={view === "audit"}
          onClick={() => setView("audit")}
        >
          Protokoll
        </button>
      </div>
      {view === "bans" ? <BanList {...props} /> : <AuditLog {...props} />}
    </div>
  );
}
const time = (seconds: number) =>
  new Date(seconds * 1000).toLocaleString("de-DE", {
    dateStyle: "medium",
    timeStyle: "short",
  });
const matches = (search: string, values: (string | null)[]) =>
  values.some((value) =>
    value?.toLocaleLowerCase("de").includes(search.toLocaleLowerCase("de")),
  );

const targets = (ban: Ban) =>
  [
    ban.uniqueId && "Identität",
    ban.myTeamSpeakId && "myTeamSpeak-Konto",
    ban.ip && `IP-Adresse ${ban.ip}`,
    ban.name && `Name ${ban.name}`,
  ].filter((value): value is string => Boolean(value));
/** One ban of a client becomes one rule per target. Lifting only one of them would leave the person locked out. */
function group(bans: Ban[]): Ban[][] {
  const result = new Map<string, Ban[]>();
  for (const ban of bans) {
    const key = JSON.stringify(
      ban.nickname
        ? [ban.nickname, ban.createdAt, ban.seconds, ban.reason, ban.invoker]
        : ban.id,
    );
    result.set(key, [...(result.get(key) ?? []), ban]);
  }
  return [...result.values()].sort(
    ([a], [b]) => (b.createdAt ?? 0) - (a.createdAt ?? 0) || b.id - a.id,
  );
}
function BanList({ api, refresh }: Props) {
  const bans = useResource<Ban[]>(api, "/api/web/bans", refresh);
  const [search, setSearch] = useState("");
  const [lifted, setLifted] = useState<string>();
  const op = useOperation();
  const entries = bans.data && group(bans.data);
  const shown = entries?.filter((rules) =>
    rules.some((ban) =>
      matches(search, [
        ban.nickname,
        ban.uniqueId,
        ban.ip,
        ban.name,
        ban.reason,
        ban.invoker,
      ]),
    ),
  );
  async function lift(rules: Ban[], name: string) {
    setLifted(undefined);
    const done = await op.run(async (signal) => {
      for (const ban of rules)
        await api
          .request(`/api/web/bans/${ban.id}`, json("DELETE", undefined, signal))
          .catch((error) => {
            // Expired or lifted elsewhere in the meantime: the goal is reached.
            if (!(error instanceof ApiError && error.status === 404))
              throw error;
          });
    }, "");
    if (done) setLifted(`${name} ist nicht mehr gebannt.`);
    bans.retry();
  }
  return (
    <section aria-label="Bannliste">
      {lifted && <DoneNotice key={lifted}>{lifted}</DoneNotice>}
      {op.feedback}
      <InlineError message={bans.error} retry={bans.retry} />
      {!entries ? (
        bans.loading && <LoadingRows />
      ) : !entries.length ? (
        <Empty title="Niemand ist gebannt">
          Bannen kannst du jemanden unter <a href="#/clients">Clients</a>.
        </Empty>
      ) : (
        <>
          <SearchRow
            label="Banns suchen"
            placeholder="Name, IP-Adresse oder Grund"
            value={search}
            onChange={setSearch}
            shown={shown?.length}
            total={entries.length}
            one="Bann"
            many="Banns"
          />
          {shown?.length ? (
            <Table className="stacked-table">
              <TableHeader>
                <TableRow>
                  <TableHead>Gebannt</TableHead>
                  <TableHead>Gesperrt</TableHead>
                  <TableHead>Grund</TableHead>
                  <TableHead>Bis</TableHead>
                  <TableHead>Von</TableHead>
                  <TableHead>
                    <span className="sr-only">Aktion</span>
                  </TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                {shown.map((rules) => {
                  const [ban] = rules;
                  const name =
                    ban.nickname ??
                    ban.name ??
                    ban.ip ??
                    ban.uniqueId ??
                    `Bann ${ban.id}`;
                  return (
                    <TableRow key={ban.id}>
                      <TableCell>
                        <span className="client-nickname">{name}</span>
                      </TableCell>
                      <TableCell data-label="Gesperrt">
                        <span>
                          {rules.flatMap(targets).map((target) => (
                            <span key={target} className="block">
                              {target}
                            </span>
                          ))}
                        </span>
                      </TableCell>
                      <TableCell data-label="Grund">
                        <span>{ban.reason || "Keiner"}</span>
                      </TableCell>
                      <TableCell data-label="Bis">
                        {ban.seconds && ban.createdAt
                          ? time(ban.createdAt + ban.seconds)
                          : "Dauerhaft"}
                      </TableCell>
                      <TableCell data-label="Von">
                        <span>{ban.invoker ?? "Unbekannt"}</span>
                      </TableCell>
                      <TableCell className="row-action">
                        <Button
                          variant="outline"
                          disabled={op.busy}
                          aria-label={`Bann für ${name} aufheben`}
                          onClick={() => void lift(rules, name)}
                        >
                          Aufheben
                        </Button>
                      </TableCell>
                    </TableRow>
                  );
                })}
              </TableBody>
            </Table>
          ) : (
            <Empty title="Kein Bann passt zur Suche">
              Versuche einen anderen Begriff.
            </Empty>
          )}
        </>
      )}
    </section>
  );
}
const page = 50;
function AuditLog({ api, refresh }: Props) {
  const audit = useResource<AuditEntry[]>(
    api,
    "/api/web/audit",
    refresh,
    15000,
  );
  const [search, setSearch] = useState("");
  const [limit, setLimit] = useState(page);
  const shown = audit.data?.filter((entry) =>
    matches(search, [entry.actor, entry.action, entry.detail]),
  );
  return (
    <section aria-label="Protokoll">
      <InlineError message={audit.error} retry={audit.retry} />
      {!audit.data ? (
        audit.loading && <LoadingRows />
      ) : !audit.data.length ? (
        <Empty title="Noch keine Änderungen">
          Hier steht künftig, wer im Webinterface am Server, an Plugins oder an
          Konten etwas geändert hat. Die Musiksteuerung steht nicht im
          Protokoll.
        </Empty>
      ) : (
        <>
          <SearchRow
            label="Protokoll durchsuchen"
            placeholder="Konto, Aktion oder Ziel"
            value={search}
            onChange={(value) => {
              setSearch(value);
              setLimit(page);
            }}
            shown={shown?.length}
            total={audit.data.length}
            one="Eintrag"
            many="Einträge"
          />
          {shown?.length ? (
            <Table className="stacked-table">
              <TableHeader>
                <TableRow>
                  <TableHead>Was</TableHead>
                  <TableHead>Wer</TableHead>
                  <TableHead>Wann</TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                {shown.slice(0, limit).map((entry, index) => (
                  <TableRow key={`${entry.time}-${shown.length - index}`}>
                    <TableCell>
                      <span className="client-nickname">{entry.action}</span>
                      {entry.detail && (
                        <span className="block">{entry.detail}</span>
                      )}
                      {!entry.confirmed && (
                        <span className="audit-unclear">
                          Ohne Bestätigung vom Server, Ergebnis prüfen
                        </span>
                      )}
                    </TableCell>
                    <TableCell data-label="Wer">
                      <span>{entry.actor}</span>
                    </TableCell>
                    <TableCell data-label="Wann">{time(entry.time)}</TableCell>
                  </TableRow>
                ))}
              </TableBody>
            </Table>
          ) : (
            <Empty title="Kein Eintrag passt zur Suche">
              Versuche einen anderen Begriff.
            </Empty>
          )}
          {shown && shown.length > limit && (
            <Button
              variant="outline"
              className="mt-5"
              onClick={() => setLimit(limit + page)}
            >
              Ältere anzeigen
            </Button>
          )}
        </>
      )}
    </section>
  );
}

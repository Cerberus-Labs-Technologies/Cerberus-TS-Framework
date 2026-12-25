import { AuthPage } from "@/components/AuthPage";
import { WebAccountsPage } from "@/components/WebAccountsPage";
import {
  authRequest,
  roleName,
  type WebSession,
  type AuthStatus,
} from "@/lib/auth";
import { ApiError } from "@/lib/api";
import { ThemeSelect } from "@/components/ThemeSelect";
import { PluginsPage } from "@/components/PluginsPage";
import { ChannelEditor, GroupsPage } from "@/components/Administration";
import { ChannelTree } from "@/components/ChannelTree";
import { Overview } from "@/components/Overview";
import { Bands, Folder, Mark } from "@/components/Shell";
import { Empty, InlineError, LoadingRows } from "@/components/States";
import {
  useCallback,
  useEffect,
  useLayoutEffect,
  useMemo,
  useRef,
  useState,
} from "react";
import {
  Cross2Icon,
  ExitIcon,
  HamburgerMenuIcon,
  ReloadIcon,
} from "@radix-ui/react-icons";
import { cn } from "cn";
import { useRevealEditor } from "@/lib/reveal";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import {
  Sheet,
  SheetContent,
  SheetHeader,
  SheetTitle,
  SheetTrigger,
} from "@/components/ui/sheet";
import {
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from "@/components/ui/table";
import {
  Tooltip,
  TooltipContent,
  TooltipProvider,
  TooltipTrigger,
} from "@/components/ui/tooltip";
import { PluginView } from "@/components/PluginView";
import {
  createApi,
  useResource,
  type Api,
  type Channel,
  type Client,
  type PluginPage,
  type Status,
} from "@/lib/api";

function ClientsPage({ api, refresh }: { api: Api; refresh: number }) {
  const clients = useResource<Client[]>(api, "/api/web/clients", refresh);
  const channels = useResource<Channel[]>(api, "/api/web/channels", refresh);
  const [search, setSearch] = useState("");
  const filtered = clients.data?.filter((client) =>
    client.nickname
      .toLocaleLowerCase("de")
      .includes(search.toLocaleLowerCase("de")),
  );
  return (
    <>
      <div className="search-row">
        <div className="search-field">
          <Label htmlFor="client-search">Clients suchen</Label>
          <Input
            id="client-search"
            type="search"
            value={search}
            onChange={(event) => setSearch(event.target.value)}
            placeholder="Nach Namen filtern"
          />
        </div>
        {filtered && clients.data && (
          <p className="text-muted-foreground" role="status">
            {search
              ? `${filtered.length} von ${clients.data.length} Clients`
              : `${clients.data.length} ${clients.data.length === 1 ? "Client" : "Clients"}`}
          </p>
        )}
      </div>
      <InlineError message={clients.error} retry={clients.retry} />
      {!clients.data && clients.loading ? (
        <LoadingRows />
      ) : filtered?.length ? (
        <Table className="clients-table">
          <TableHeader>
            <TableRow>
              <TableHead>Client</TableHead>
              <TableHead>Channel</TableHead>
              <TableHead>Servergruppen</TableHead>
              <TableHead className="text-right">Client-ID</TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            {filtered.map((client) => (
              <TableRow key={client.id}>
                <TableCell>
                  <span className="flex min-w-0 items-center gap-3">
                    <span className="client-initial" aria-hidden="true">
                      {client.nickname.slice(0, 1).toUpperCase()}
                    </span>
                    <span className="client-nickname">{client.nickname}</span>
                  </span>
                </TableCell>
                <TableCell data-label="Channel">
                  {channels.data?.find(
                    (channel) => channel.id === client.channelId,
                  )?.name ?? `#${client.channelId}`}
                </TableCell>
                <TableCell data-label="Servergruppen">
                  {client.serverGroups.map((group) => `#${group}`).join(", ") ||
                    "Keine"}
                </TableCell>
                <TableCell data-label="Client-ID" className="text-right">
                  {client.id}
                </TableCell>
              </TableRow>
            ))}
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
    </>
  );
}

function ChannelsPage({ api, refresh }: { api: Api; refresh: number }) {
  const channels = useResource<Channel[]>(api, "/api/web/channels", refresh);
  const clients = useResource<Client[]>(api, "/api/web/clients", refresh);
  const [selected, setSelected] = useState<number>();
  const [creating, setCreating] = useState(false);
  const [section, setSection] = useState("general");
  const [notice, setNotice] = useState("");
  const editor = useRef<HTMLElement>(null);
  const channel = channels.data?.find((item) => item.id === selected);
  useRevealEditor(editor, creating ? "new" : selected);
  return (
    <div className="admin-layout">
      <section aria-labelledby="channel-list">
        <div className="list-heading">
          <h2 id="channel-list">Alle Channels</h2>
          <Button
            variant="outline"
            onClick={() => {
              setCreating(true);
              setSelected(undefined);
              setNotice("");
            }}
          >
            Neuer Channel
          </Button>
        </div>
        <InlineError message={channels.error} retry={channels.retry} />
        {!channels.data && channels.loading ? (
          <LoadingRows />
        ) : channels.data?.length ? (
          <ChannelTree
            channels={channels.data}
            clients={clients.data ?? []}
            selected={selected}
            onSelect={(id) => {
              setSelected(id);
              setCreating(false);
              setNotice("");
            }}
          />
        ) : (
          <Empty title="Keine Channels geladen">
            Prüfe die TeamSpeak-Verbindung oder erstelle einen Channel.
          </Empty>
        )}
      </section>
      <section
        ref={editor}
        className="panel editor-panel"
        aria-labelledby="channel-editor"
      >
        <div className="panel-heading">
          <h2 id="channel-editor">
            {creating
              ? "Neuer Channel"
              : (channel?.name ?? "Channel bearbeiten")}
          </h2>
          {channel && <span className="heading-id">ID {channel.id}</span>}
        </div>
        <p role="status" className="admin-notice editor-notice">
          {notice}
        </p>
        {creating || channel ? (
          <ChannelEditor
            key={`${creating ? "new" : selected}-${refresh}`}
            api={api}
            channel={creating ? undefined : channel}
            channels={channels.data ?? []}
            section={section}
            onSection={setSection}
            onSaved={(id) => {
              setSelected(id);
              setCreating(false);
              setNotice("Channel gespeichert.");
              channels.retry();
            }}
            onDeleted={() => {
              setSelected(undefined);
              setNotice("Channel gelöscht.");
              channels.retry();
            }}
          />
        ) : (
          <p className="editor-hint">
            Wähle in der Liste einen Channel, um Einstellungen, Position und
            Rechte zu ändern.
          </p>
        )}
      </section>
    </div>
  );
}
const states: Record<string, string> = {
  LOADING: "Startet",
  CONNECTING: "Verbindet",
  STOPPING: "Wird beendet",
  STOPPED: "Beendet",
};
const descriptions: Record<string, string> = {
  "/clients": "Benutzer und Voice-Bots auf deinem TeamSpeak-Server.",
  "/channels": "Channels anlegen, einsortieren und ihre Rechte verwalten.",
  "/groups": "Server- und Channelgruppen, ihre Rechte und Mitglieder.",
  "/account": "Dein Passwort und die Zugänge zur Weboberfläche.",
  "/plugins": "Erweiterungen deiner Cerberus-Instanz.",
};

function Workspace({
  auth,
  session,
  onSession,
  onLogout,
  onExpired,
}: {
  auth: string | WebSession;
  session?: WebSession;
  onSession: (value: WebSession) => void;
  onLogout: () => void;
  onExpired: () => void;
}) {
  const api = useMemo(() => createApi(auth), [auth]);
  const [refresh, setRefresh] = useState(0);
  const status = useResource<Status>(api, "/api/web/status", refresh);
  const pages = useResource<PluginPage[]>(api, "/api/web/pages", refresh);
  const [path, setPath] = useState(location.hash.slice(1) || "/");
  const [menuOpen, setMenuOpen] = useState(false);
  const mobileSidebar = useRef<HTMLDivElement>(null);
  const [notice, setNotice] = useState<{
    text: string;
    kind: "success" | "error";
  }>();
  useEffect(() => {
    const update = () => {
      setPath(location.hash.slice(1) || "/");
      setMenuOpen(false);
    };
    addEventListener("hashchange", update);
    return () => removeEventListener("hashchange", update);
  }, []);
  // Without this, a page keeps the scroll offset of the previous page or the login form.
  // The braces matter: newer browsers return a promise, which React would take for a cleanup.
  useLayoutEffect(() => {
    scrollTo({ top: 0, behavior: "instant" });
  }, [path]);
  const notify = useCallback(
    (text: string, kind: "success" | "error" = "success") =>
      setNotice({ text, kind }),
    [],
  );
  const navigation = [
    { path: "/", label: "Übersicht" },
    { path: "/clients", label: "Clients" },
    { path: "/channels", label: "Channels" },
    { path: "/groups", label: "Gruppen" },
    { path: "/plugins", label: "Plugins" },
    ...(session
      ? [
          {
            path: "/account",
            label: session.user.role === "ADMIN" ? "Benutzer & Konto" : "Konto",
          },
        ]
      : []),
  ];
  const extensions = (pages.data ?? []).map((page) => ({
    page,
    path: `/plugins/${page.plugin}/${page.id}`,
  }));
  const pluginPage = extensions.find((item) => item.path === path)?.page;
  const active = navigation.find((item) => item.path === path);
  const waitingForPage =
    path.startsWith("/plugins/") && !pages.data && pages.loading;
  const heading =
    pluginPage?.title ??
    active?.label ??
    (waitingForPage ? "Erweiterung wird geladen" : "Seite nicht gefunden");
  // The tab sits where the page sits in the navigation, like tabs in a register.
  const order = [...navigation, ...extensions].map((item) => item.path);
  const position =
    Math.max(0, order.indexOf(path)) / Math.max(1, order.length - 1);
  const connected = Boolean(status.data?.connected) && !status.error;
  const connectionLabel = status.error
    ? "Status unbekannt"
    : !status.data
      ? "Status wird geladen"
      : connected
        ? "Verbunden"
        : (states[status.data.state] ?? "Getrennt");
  const musicPage = extensions.find(
    (item) => item.page.plugin === "music" && item.page.id === "control",
  );
  const sidebar = (
    <>
      <div className="sidebar-brand">
        <a href="#/" aria-label="Cerberus TS Übersicht">
          <Mark />
        </a>
        <p className="server-chip">
          {status.data?.serverName ?? "TeamSpeak-Server"}
        </p>
      </div>
      <nav aria-label="Hauptnavigation" className="sidebar-nav">
        {navigation.map((item) => (
          <a
            key={item.path}
            href={`#${item.path}`}
            onClick={() => setMenuOpen(false)}
            className={cn("nav-item", path === item.path && "nav-item-active")}
            aria-current={path === item.path ? "page" : undefined}
          >
            {item.label}
          </a>
        ))}
        {extensions.length > 0 && (
          <>
            <p className="nav-label">Erweiterungen</p>
            {extensions.map((item) => (
              <a
                key={item.path}
                href={`#${item.path}`}
                onClick={() => setMenuOpen(false)}
                className={cn(
                  "nav-item",
                  path === item.path && "nav-item-active",
                )}
                aria-current={path === item.path ? "page" : undefined}
              >
                <span className="truncate">{item.page.title}</span>
              </a>
            ))}
          </>
        )}
      </nav>
      <div className="sidebar-bottom">
        <div className="min-w-0 flex-1">
          <p className="truncate font-bold">
            {session?.user.username ?? "API-Zugang"}
          </p>
          <p className="truncate text-sm">
            {session ? roleName(session.user.role) : "Mit Token angemeldet"}
          </p>
        </div>
        <Tooltip>
          <TooltipTrigger asChild>
            <Button
              variant="ghost"
              size="icon"
              aria-label="Vom Webinterface abmelden"
              onClick={onLogout}
            >
              <ExitIcon />
            </Button>
          </TooltipTrigger>
          <TooltipContent>Abmelden</TooltipContent>
        </Tooltip>
      </div>
    </>
  );
  const tools = (
    <div className="sheet-tools">
      <span className="connection-label">
        <span className="status-dot" data-connected={connected} />
        {connectionLabel}
      </span>
      <Button
        variant="outline"
        aria-label="Daten aktualisieren"
        onClick={() => setRefresh((value) => value + 1)}
        disabled={status.loading}
      >
        <ReloadIcon />
        Aktualisieren
      </Button>
    </div>
  );
  return (
    <div className="app-shell">
      <Bands />
      <a
        className="skip-link"
        href="#main"
        onClick={(event) => {
          // The hash is the router's address; jumping must not change the page.
          event.preventDefault();
          document.getElementById("main")?.focus();
        }}
      >
        Zum Inhalt
      </a>
      <aside className="desktop-sidebar">{sidebar}</aside>
      <div className="app-content">
        <header className="app-topbar">
          <div className="mobile-brand">
            <Sheet open={menuOpen} onOpenChange={setMenuOpen}>
              <SheetTrigger asChild>
                <Button
                  variant="ghost"
                  size="icon"
                  aria-label="Navigation öffnen"
                >
                  <HamburgerMenuIcon className="size-5" />
                </Button>
              </SheetTrigger>
              <SheetContent
                aria-describedby={undefined}
                onOpenAutoFocus={(event) => {
                  const target =
                    mobileSidebar.current?.querySelector<HTMLAnchorElement>(
                      'nav a[aria-current="page"]',
                    ) ??
                    mobileSidebar.current?.querySelector<HTMLAnchorElement>(
                      "nav a",
                    );
                  if (target) {
                    event.preventDefault();
                    target.focus();
                  }
                }}
                side="left"
                className="mobile-drawer"
              >
                <SheetHeader className="sr-only">
                  <SheetTitle>Navigation</SheetTitle>
                </SheetHeader>
                <div ref={mobileSidebar} className="mobile-sidebar">
                  {sidebar}
                </div>
              </SheetContent>
            </Sheet>
            <Mark />
          </div>
          <ThemeSelect />
        </header>
        <main id="main" tabIndex={-1}>
          <Folder tab={<h1>{heading}</h1>} position={position}>
            {path !== "/" && (
              <div className="sheet-head">
                <p className="sheet-lead">
                  {pluginPage?.description ||
                    descriptions[path] ||
                    (waitingForPage
                      ? ""
                      : pluginPage
                        ? `Erweiterung aus dem Plugin ${pluginPage.pluginName}.`
                        : "Diese Seite ist nicht mehr registriert.")}
                </p>
                {tools}
              </div>
            )}
            {notice && (
              <div
                className={cn(
                  "notice",
                  notice.kind === "error" && "notice-error",
                )}
                role={notice.kind === "error" ? "alert" : "status"}
              >
                <span>{notice.text}</span>
                <Button
                  variant="ghost"
                  size="icon"
                  aria-label="Meldung schließen"
                  onClick={() => setNotice(undefined)}
                >
                  <Cross2Icon />
                </Button>
              </div>
            )}
            {path !== "/" && (
              <InlineError message={status.error} retry={status.retry} />
            )}
            {path === "/account" && session ? (
              <WebAccountsPage
                key={refresh}
                session={session}
                onSession={onSession}
                onExpired={onExpired}
              />
            ) : pluginPage ? (
              <PluginView
                page={pluginPage}
                canAdminister={!session || session.user.role === "ADMIN"}
                api={api}
                notify={notify}
                refresh={refresh}
              />
            ) : waitingForPage ? (
              <LoadingRows />
            ) : path === "/" ? (
              <Overview
                api={api}
                refresh={refresh}
                status={status.data}
                statusError={status.error}
                onRetryStatus={status.retry}
                tools={tools}
                musicPage={musicPage && `#${musicPage.path}`}
                canControlMusic={
                  Boolean(musicPage) && session?.user.role !== "VIEWER"
                }
              />
            ) : path === "/clients" ? (
              <ClientsPage api={api} refresh={refresh} />
            ) : path === "/channels" ? (
              <ChannelsPage api={api} refresh={refresh} />
            ) : path === "/groups" ? (
              <GroupsPage api={api} refresh={refresh} />
            ) : path === "/plugins" ? (
              <PluginsPage
                api={api}
                refresh={refresh}
                pages={pages.data ?? []}
                onChanged={pages.retry}
              />
            ) : (
              <Empty title="Seite nicht gefunden">
                Wähle eine Seite in der Navigation.
              </Empty>
            )}
            <InlineError message={pages.error} retry={pages.retry} />
            <footer className="workspace-footer">
              <span>Cerberus TS 2.0</span>
              <span>
                {status.updated
                  ? `Status abgerufen um ${status.updated.toLocaleTimeString("de-DE", { hour: "2-digit", minute: "2-digit", second: "2-digit" })}`
                  : "Status wird abgerufen"}
              </span>
            </footer>
          </Folder>
        </main>
      </div>
    </div>
  );
}
export default function App() {
  const [auth, setAuth] = useState<string | WebSession>();
  const [status, setStatus] = useState<AuthStatus>();
  const [checking, setChecking] = useState(true);
  const [error, setError] = useState<string>();
  const expired = useCallback(() => {
    setAuth(undefined);
    setError("Deine Sitzung wurde beendet. Bitte erneut anmelden.");
  }, []);
  const restore = useCallback(async () => {
    setChecking(true);
    setError(undefined);
    try {
      const [nextStatus, nextSession] = await Promise.all([
        authRequest<AuthStatus>("/status"),
        authRequest<WebSession>("/session").catch((error) => {
          if (error instanceof ApiError && error.status === 401)
            return undefined;
          throw error;
        }),
      ]);
      setStatus(nextStatus);
      setAuth(nextSession);
    } catch (error) {
      setError(
        error instanceof Error
          ? error.message
          : "Anmeldung konnte nicht geladen werden.",
      );
    } finally {
      setChecking(false);
    }
  }, []);
  useEffect(() => {
    void restore();
  }, [restore]);
  useEffect(() => {
    addEventListener("cerberus-session-expired", expired);
    return () => removeEventListener("cerberus-session-expired", expired);
  }, [expired]);
  async function tokenLogin(value: string) {
    await createApi(value).request<Status>("/api/web/status");
    setAuth(value);
  }
  async function logout() {
    try {
      if (auth && typeof auth !== "string")
        await authRequest("/logout", "POST", undefined, auth.csrfToken);
    } catch (error) {
      if (!(error instanceof ApiError && error.status === 401)) {
        setError(
          "Abmelden fehlgeschlagen. Verbindung prüfen und erneut versuchen.",
        );
        return;
      }
    }
    setAuth(undefined);
    location.hash = "/";
    void restore();
  }
  return (
    <TooltipProvider>
      {checking ? (
        <div className="auth-restoring" role="status">
          <Bands />
          <Mark />
          <span className="sr-only">Anmeldung wird geprüft …</span>
        </div>
      ) : auth ? (
        <>
          {error && (
            <div className="inline-error auth-global-error" role="alert">
              {error}
            </div>
          )}
          <Workspace
            auth={auth}
            session={typeof auth === "string" ? undefined : auth}
            onSession={setAuth}
            onLogout={() => void logout()}
            onExpired={expired}
          />
        </>
      ) : (
        <AuthPage
          status={status}
          onSession={setAuth}
          onToken={tokenLogin}
          error={error}
          retry={() => void restore()}
        />
      )}
    </TooltipProvider>
  );
}

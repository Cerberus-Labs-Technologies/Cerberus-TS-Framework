import { backups } from "./backups.js";
import {
  accountSelect,
  ask,
  button,
  duration,
  el,
  field,
  gigabytes,
  input,
  json,
  percent,
  run,
  say,
  segments,
  setting,
  size,
} from "./dom.js";
import { files } from "./files.js";

const LINES = 1000;
const STATES = {
  running: "Läuft",
  starting: "Startet",
  stopping: "Stoppt",
  offline: "Gestoppt",
  creating: "Wird angelegt",
  installing: "Wird eingerichtet",
  install_failed: "Einrichtung fehlgeschlagen",
  reinstall_failed: "Einrichtung fehlgeschlagen",
  suspended: "Gesperrt",
  restoring_backup: "Backup wird eingespielt",
  transferring: "Zieht um",
  maintenance: "Node wird gewartet",
  unknown: "Zustand unbekannt",
};
/** While the panel keeps a server locked, only these explanations make sense. */
const BLOCKED = {
  creating: "Der Server wird gerade angelegt.",
  installing:
    "Das Spiel wird heruntergeladen und eingerichtet. Das dauert je nach Spiel ein paar Minuten, danach startet der Server von selbst.",
  install_failed:
    "Das Spiel ließ sich nicht einrichten. Versuche es noch einmal oder lösche den Server.",
  reinstall_failed:
    "Das Spiel ließ sich nicht neu einrichten. Versuche es noch einmal.",
  suspended: "Der Server wurde im Panel gesperrt.",
  restoring_backup:
    "Das Backup wird eingespielt. Solange bleibt der Server gestoppt.",
  transferring: "Der Server zieht auf eine andere Node um.",
  maintenance:
    "Die Node wird gewartet. Der Server ist solange nicht bedienbar.",
};
const FAILED = ["install_failed", "reinstall_failed"];

/** One server in the list; opened, it shows everything there is to do with it. */
export class ServerCard {
  constructor({ api, refresh, admin, select, state }) {
    Object.assign(this, { api, refresh, admin, select, overview: state });
    this.title = el("span");
    this.toggleButton = el(
      "button",
      {
        type: "button",
        class: "game-toggle",
        "aria-expanded": "false",
        onclick: () => this.toggle(!this.isOpen()),
      },
      this.title,
    );
    this.state = el("span", { class: "game-state" });
    this.address = el("span", { class: "game-address" });
    this.copy = button("Kopieren", () => this.copyAddress(), "game-link");
    this.owner = el("span", { class: "game-muted" });
    this.memory = meter("RAM");
    this.cpu = meter("CPU");
    this.disk = meter("Speicher");
    this.start = this.powerButton("Starten", "start", "game-primary");
    this.stop = this.powerButton("Stoppen", "stop");
    this.restart = this.powerButton("Neustart", "restart");
    this.kill = this.powerButton("Sofort beenden", "kill", "game-danger");
    this.body = el("div", { class: "game-body", hidden: true });
    this.node = el(
      "article",
      { class: "game-server" },
      el(
        "div",
        { class: "game-server-head" },
        el(
          "div",
          { class: "game-server-name" },
          el("h2", {}, this.toggleButton),
          el(
            "div",
            { class: "game-server-facts" },
            this.state,
            el(
              "span",
              { class: "game-address-group" },
              this.address,
              this.copy,
            ),
            this.owner,
          ),
        ),
        el(
          "div",
          { class: "game-actions" },
          this.start,
          this.stop,
          this.restart,
          this.kill,
        ),
      ),
      el(
        "div",
        { class: "game-meters" },
        this.memory.node,
        this.cpu.node,
        this.disk.node,
      ),
      this.body,
    );
  }
  get id() {
    return this.server?.id;
  }
  powerButton(text, signal, kind) {
    const node = button(
      text,
      () =>
        run(this.api, node, async () => {
          await this.request("/power", json("POST", { signal }));
          await this.refresh();
        }),
      kind,
    );
    return node;
  }
  request(path, options) {
    return this.api.request(`/servers/${this.id}${path}`, options);
  }
  async copyAddress() {
    try {
      await navigator.clipboard.writeText(this.server.address);
      this.api.notify("Adresse kopiert.");
    } catch {
      getSelection().selectAllChildren(this.address);
    }
  }
  isOpen() {
    return !this.body.hidden;
  }
  toggle(open) {
    if (open === this.isOpen() || (!open && this.areas?.blocked())) return;
    this.body.hidden = !open;
    this.toggleButton.setAttribute("aria-expanded", String(open));
    this.node.toggleAttribute("data-open", open);
    this.closeBody();
    this.select(this);
    if (open) this.drawBody();
  }
  close() {
    this.closeBody();
  }
  closeBody() {
    this.areas?.close();
    this.areas = undefined;
    this.mode = undefined;
    this.body.replaceChildren();
  }

  update(server) {
    this.server = server;
    say(this.title, server.name);
    say(this.address, server.address || "Noch keine Adresse");
    this.address.hidden = !server.address && server.state === "unknown";
    this.copy.hidden = !server.address;
    this.owner.hidden = !this.admin;
    if (this.admin)
      say(
        this.owner,
        server.owner
          ? `Gehört ${server.owner.name}${server.owner.deleted ? " (Konto gelöscht)" : ""}`
          : "Gehört niemandem",
      );
    this.live(server.state, server.usage);
    if (this.isOpen()) this.drawBody();
  }
  /** Called with every answer of the list and, more often, of an open console. */
  live(state, usage) {
    const { server } = this;
    const blocked = state in BLOCKED;
    this.node.dataset.state = blocked
      ? FAILED.includes(state)
        ? "failed"
        : "busy"
      : state;
    say(
      this.state,
      state === "running" && usage?.uptime
        ? `Läuft seit ${duration(usage.uptime)}`
        : (STATES[state] ?? state),
    );
    this.start.hidden = state !== "offline";
    this.stop.hidden = !["running", "starting"].includes(state);
    this.restart.hidden = this.stop.hidden;
    this.kill.hidden = state !== "stopping";
    this.memory.set(
      usage &&
        `${usage.memory ? size(usage.memory) : 0} von ${limit(server.memory, "GB")}`,
      usage && share(usage.memory, server.memory * 1024 * 1024),
      limit(server.memory, "GB"),
    );
    this.cpu.node.hidden = server.cpu === null;
    this.cpu.set(
      usage &&
        `${percent(usage.cpu)}${server.cpu ? ` von ${percent(server.cpu)}` : ""}`,
      usage && share(usage.cpu, server.cpu),
      server.cpu ? percent(server.cpu) : "unbegrenzt",
    );
    this.disk.node.hidden = server.disk === null;
    this.disk.set(
      usage && `${size(usage.disk)} von ${limit(server.disk, "GB")}`,
      usage && share(usage.disk, server.disk * 1024 * 1024),
      limit(server.disk, "GB"),
    );
  }

  /** Rebuilds the content only when the server becomes locked or free again. */
  drawBody() {
    const { state } = this.server;
    const mode = state in BLOCKED ? state : "ready";
    if (mode === this.mode) return;
    this.closeBody();
    this.mode = mode;
    if (mode !== "ready") {
      const repeat = button("Noch einmal einrichten", () =>
        run(this.api, repeat, async () => {
          await this.request("/reinstall", json("POST"));
          await this.refresh();
        }),
      );
      this.body.append(
        el("p", { class: "game-muted", text: BLOCKED[mode] }),
        FAILED.includes(mode)
          ? el("div", { class: "game-actions" }, repeat)
          : "",
        ...this.danger(false),
      );
      return;
    }
    const context = { api: this.api, card: this, base: `/servers/${this.id}` };
    this.areas = segments(
      `Bereiche von ${this.server.name}`,
      [
        {
          id: "console",
          label: "Konsole",
          open: (host) => console_(host, context),
        },
        { id: "files", label: "Dateien", open: (host) => files(host, context) },
        {
          id: "backups",
          label: "Backups",
          open: (host) => backups(host, context),
        },
        {
          id: "settings",
          label: "Einstellungen",
          open: (host) => this.settings(host),
        },
      ],
      "console",
    );
    this.body.append(this.areas.bar, this.areas.host);
  }

  settings(host) {
    let closed = false;
    const form = el("form", {
      class: "game-form",
      "aria-label": "Einstellungen",
    });
    form.append(
      el("p", { class: "game-muted", text: "Einstellungen werden geladen …" }),
    );
    host.append(form, ...this.danger(true));
    const draw = (data) => {
      const name = input({ value: data.name, required: true, maxlength: "60" });
      const image = el(
        "select",
        {},
        (data.images.some((entry) => entry.image === data.image)
          ? data.images
          : [{ label: data.image, image: data.image }, ...data.images]
        ).map((entry) =>
          el("option", {
            value: entry.image,
            text: entry.label,
            selected: entry.image === data.image,
          }),
        ),
      );
      const open = data.variables
        .filter((variable) => variable.editable)
        .map((variable) => ({ variable, ...setting(variable) }));
      const fixed = data.variables.filter((variable) => !variable.editable);
      const save = el("button", {
        type: "submit",
        class: "game-primary",
        text: "Einstellungen speichern",
      });
      form.replaceChildren(
        el(
          "div",
          { class: "game-fields" },
          field("Name", name),
          data.images.length > 1 && field("Laufzeitumgebung", image),
          open.map((entry) => entry.node),
        ),
        fixed.length
          ? el(
              "details",
              {},
              el("summary", { text: "Vom Spiel festgelegt" }),
              el(
                "dl",
                { class: "game-facts" },
                fixed.map((variable) =>
                  el(
                    "div",
                    {},
                    el("dt", { text: variable.name }),
                    el("dd", { text: variable.value || "Leer" }),
                  ),
                ),
              ),
            )
          : "",
        el("p", {
          class: "game-muted",
          text: "Änderungen gelten ab dem nächsten Start. Eine andere Spielversion lädt meist erst „Neu installieren“ herunter.",
        }),
        el("div", { class: "game-actions" }, save),
      );
      form.onsubmit = (event) => {
        event.preventDefault();
        run(this.api, save, async () => {
          const changed = open
            .map((entry) => [entry.variable, entry.read()])
            .filter(([variable, value]) => value !== variable.value);
          const saved = await this.request(
            "/settings",
            json("PUT", {
              name: name.value,
              image: image.value,
              variables: Object.fromEntries(
                changed.map(([variable, value]) => [variable.key, value]),
              ),
            }),
          );
          this.api.notify("Einstellungen gespeichert.");
          if (!closed) draw(saved);
          await this.refresh();
        });
      };
    };
    const load = () =>
      this.request("/settings")
        .then((data) => closed || draw(data))
        .catch((error) => {
          if (closed || error.name === "AbortError") return;
          form.replaceChildren(
            el("p", {
              class: "game-error",
              role: "alert",
              text: error.message,
            }),
            el("div", { class: "game-actions" }, button("Erneut laden", load)),
          );
        });
    load();
    return () => {
      closed = true;
    };
  }

  /** Rare and far-reaching actions, each closed until it is wanted. */
  danger(ready) {
    const { api, server, admin } = this;
    const section = (title, text, ...content) =>
      el(
        "details",
        { class: "game-danger-zone" },
        el("summary", { text: title }),
        el("p", { text }),
        content,
      );
    const sections = [];
    if (admin && server.id) {
      const owner = accountSelect(this.overview().accounts, server.owner?.id);
      const save = button("Konto zuweisen", () =>
        run(api, save, async () => {
          await this.request(
            "/owner",
            json("PUT", { account: owner.value || null }),
          );
          api.notify("Der Server hat ein neues Konto.");
          await this.refresh();
        }),
      );
      sections.push(
        section(
          "Konto ändern",
          "Das neue Konto verwaltet den Server ab sofort, das bisherige sieht ihn nicht mehr. Sein Kontingent begrenzt nur neue Server.",
          field("Gehört", owner),
          el("div", { class: "game-actions" }, save),
        ),
      );
    }
    if (ready) {
      const host = el("div");
      sections.push(
        section(
          "Neu installieren",
          "Das Spiel wird noch einmal eingerichtet. Dabei können Dateien überschrieben werden. Lege vorher ein Backup an, wenn dir etwas daran wichtig ist.",
          host,
          button("Neu installieren", (event) =>
            ask(host, api, {
              instead: event.currentTarget,
              title: `„${this.server.name}“ jetzt neu installieren?`,
              text: "Der Server wird dafür gestoppt. Starte ihn danach wieder.",
              action: "Jetzt neu installieren",
              run: async () => {
                await this.request("/reinstall", json("POST"));
                await this.refresh();
              },
            }),
          ),
        ),
      );
    }
    if (server.deletable && server.id) {
      const host = el("div");
      sections.push(
        section(
          "Server löschen",
          "Welt, Dateien und alle Backups werden endgültig gelöscht.",
          host,
          button(
            "Server löschen",
            (event) =>
              ask(host, api, {
                instead: event.currentTarget,
                title: `„${this.server.name}“ endgültig löschen?`,
                action: "Endgültig löschen",
                name: this.server.name,
                run: async () => {
                  const { name } = this.server;
                  await this.request(
                    "",
                    json("DELETE", { expectedName: name }),
                  );
                  api.notify(`„${name}“ wurde gelöscht.`);
                  await this.refresh();
                },
              }),
            "game-danger",
          ),
        ),
      );
    }
    return sections;
  }
}

const share = (used, total) => (total ? Math.min(1, used / total) : 0);
const limit = (megabytes, unit) =>
  megabytes ? `${gigabytes(megabytes)} ${unit}` : "unbegrenzt";
function meter(label) {
  const value = el("span");
  const fill = el("i");
  const node = el(
    "div",
    { class: "game-meter" },
    el("span", { class: "game-meter-label", text: label }),
    value,
    el("span", { class: "game-meter-bar", "aria-hidden": "true" }, fill),
  );
  return {
    node,
    set(text, part, otherwise) {
      say(value, text || otherwise);
      fill.style.width = `${Math.round((part || 0) * 100)}%`;
      fill.toggleAttribute("data-full", (part || 0) >= 0.9);
    },
  };
}

/** The node's own output on a black stage, with a line to type commands. */
function console_(host, { api, card, base }) {
  let closed = false;
  let timer;
  let epoch = 0;
  let last = 0;
  let state;
  const history = [];
  let position = 0;
  const note = el("p", { class: "game-console-note", role: "status" });
  const eula = el("div", { class: "game-notice", hidden: true });
  const agree = button(
    "Zustimmen und starten",
    () =>
      run(api, agree, async () => {
        await api.request(`${base}/eula`, json("POST"));
        eula.hidden = true;
        await poll();
      }),
    "game-primary",
  );
  eula.append(
    el("strong", { text: "Minecraft braucht deine Zustimmung" }),
    el(
      "p",
      {},
      "Der Server startet erst, wenn du der ",
      el("a", {
        href: "https://aka.ms/MinecraftEULA",
        target: "_blank",
        rel: "noopener noreferrer",
        class: "game-link",
        text: "EULA von Mojang",
      }),
      " zustimmst.",
    ),
    el("div", { class: "game-actions" }, agree),
  );
  const output = el("div", {
    class: "game-output",
    tabindex: "0",
    role: "log",
    "aria-live": "off",
    "aria-label": "Konsole",
  });
  const command = input({
    "aria-label": "Befehl",
    maxlength: "1000",
    spellcheck: "false",
    autocapitalize: "off",
    class: "game-command",
  });
  const send = el("button", { type: "submit", text: "Senden" });
  const form = el(
    "form",
    {
      class: "game-command-line",
      onsubmit: (event) => {
        event.preventDefault();
        const text = command.value.trim();
        if (!text) return;
        run(api, send, async () => {
          await api.request(`${base}/command`, json("POST", { command: text }));
          if (history.at(-1) !== text) history.push(text);
          position = history.length;
          command.value = "";
          await poll();
        });
      },
    },
    el("span", { "aria-hidden": "true", text: ">" }),
    command,
    send,
  );
  command.addEventListener("keydown", (event) => {
    const step = { ArrowUp: -1, ArrowDown: 1 }[event.key];
    if (!step || !history.length) return;
    event.preventDefault();
    position = Math.min(history.length, Math.max(0, position + step));
    command.value = history[position] ?? "";
  });
  host.append(eula, el("div", { class: "game-console" }, output, note, form));

  function draw(view) {
    // Someone reading further up is not dragged back down by new lines.
    const follows =
      output.scrollHeight - output.scrollTop - output.clientHeight < 40;
    if (view.epoch !== epoch) {
      output.replaceChildren();
      last = 0;
    }
    epoch = view.epoch;
    const fresh = view.lines.filter((line) => line.number > last);
    if (fresh.length) {
      last = fresh.at(-1).number;
      output.append(
        ...fresh.map((line) => el("div", { text: line.text || " " })),
      );
      while (output.childElementCount > LINES) output.firstChild.remove();
      if (follows) output.scrollTop = output.scrollHeight;
    }
    eula.hidden = !view.eula;
    if (view.connected && view.state) {
      if (state && state !== view.state) card.refresh().catch(() => {});
      state = view.state;
      card.live(view.state, view.usage);
    }
    const off = !view.connected || view.state === "offline";
    command.disabled = off;
    send.disabled = off;
    command.placeholder = off ? "" : "Befehl eingeben";
    say(
      note,
      view.problem ??
        (!view.connected
          ? "Verbindung zur Konsole wird aufgebaut …"
          : view.state === "offline"
            ? "Der Server ist gestoppt und nimmt keine Befehle an."
            : ""),
    );
    note.hidden = !note.textContent;
  }
  let asking;
  /** Several callers share one request, so answers never arrive in the wrong order. */
  function poll() {
    clearTimeout(timer);
    asking ??= (async () => {
      try {
        if (!document.hidden) {
          const view = await api.request(
            `${base}/console?epoch=${epoch}&after=${last}`,
          );
          if (!closed) draw(view);
        }
      } catch (error) {
        if (!closed && error.name !== "AbortError") {
          say(note, error.message);
          note.hidden = false;
        }
      } finally {
        asking = undefined;
        if (!closed) timer = setTimeout(poll, 1000);
      }
    })();
    return asking;
  }
  say(note, "Verbindung zur Konsole wird aufgebaut …");
  poll();
  return () => {
    closed = true;
    clearTimeout(timer);
  };
}

import { administration } from "./admin.js";
import {
  accountSelect,
  amount,
  button,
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
} from "./dom.js";
import { ServerCard } from "./server.js";

const POLL = 5000;

export async function mount(root, api) {
  let disposed = false;
  let timer;
  let latest;
  let areas;
  let kind;
  let revision = 0;
  const listeners = new Set();
  root.replaceChildren();

  /** Everything on this page is drawn from this one answer. */
  async function refresh() {
    clearTimeout(timer);
    const own = ++revision;
    try {
      const data = await api.request("/servers");
      if (disposed || own !== revision) return;
      latest = data;
      draw();
      listeners.forEach((listener) => listener(data));
    } catch (error) {
      if (disposed || error.name === "AbortError" || own !== revision) return;
      if (!latest) throw error;
      listeners.forEach((listener) => listener(latest, error.message));
    } finally {
      if (!disposed && own === revision) timer = setTimeout(poll, POLL);
    }
  }
  const poll = () => {
    if (document.hidden) timer = setTimeout(poll, POLL);
    else refresh().catch(() => {});
  };
  const visible = () => {
    if (!document.hidden && latest) refresh().catch(() => {});
  };
  document.addEventListener("visibilitychange", visible);

  /** The areas are built once per kind of access; within them each part updates itself. */
  function draw() {
    const next = `${latest.access}/${latest.connected}`;
    if (next === kind) return;
    kind = next;
    areas?.close();
    areas = undefined;
    if (latest.access === "none") return empty(NOT_ENABLED);
    if (latest.access === "member") {
      if (!latest.connected) return empty(NOT_CONNECTED);
      const host = el("div", { class: "game-stack" });
      areas = { close: servers(host) };
      return root.replaceChildren(host);
    }
    const context = { api, refresh, state: () => latest, open: show };
    areas = segments(
      "Bereich",
      [
        ...(latest.connected
          ? [
              { id: "servers", label: "Server", open: servers },
              ...administration(context),
            ]
          : administration(context).filter((area) => area.id === "connection")),
      ],
      latest.connected ? "servers" : "connection",
    );
    root.replaceChildren(...(latest.connected ? [areas.bar] : []), areas.host);
  }
  const show = (id) => areas.show(id);
  const empty = (text) =>
    root.replaceChildren(el("p", { class: "game-empty", text }));

  function servers(host) {
    const cards = new Map();
    let opened;
    const admin = latest.access === "admin";
    const figures = el("div", { class: "game-figures" });
    const add = button(
      "",
      () => (latest.templates.length ? toggleForm(true) : show("templates")),
      "game-primary",
    );
    const full = el("p", { class: "game-muted", hidden: true });
    const problem = el("p", {
      class: "game-error",
      role: "alert",
      hidden: true,
    });
    const formHost = el("div");
    const search = input({
      type: "search",
      placeholder: "Name, Adresse oder Konto",
      "aria-label": "Server suchen",
      hidden: true,
      oninput: () => update(latest),
    });
    const list = el("div", { class: "game-list" });
    const none = el("p", { class: "game-empty", hidden: true });
    const rest = el("div", { class: "game-stack" });
    host.append(
      el("div", { class: "game-head" }, figures, add),
      full,
      problem,
      formHost,
      search,
      list,
      none,
      rest,
    );
    let form;
    function toggleForm(open) {
      form?.remove();
      form = open
        ? create(latest, () => toggleForm(false), created)
        : undefined;
      update(latest);
      if (form) {
        formHost.replaceChildren(form);
        form.querySelector("input:not(:disabled), button")?.focus();
      } else add.focus();
    }
    async function created(id) {
      toggleForm(false);
      await refresh();
      [...cards.values()].find((card) => card.id === id)?.toggle(true);
    }
    const select = (card) => {
      if (opened && opened !== card) opened.toggle(false);
      opened = card.isOpen() ? card : undefined;
    };
    function update(data, error) {
      if (!data.connected || data.access === "none") return;
      problem.hidden = !error && !data.problem;
      say(problem, error ?? data.problem ?? "");
      drawFigures(figures, data, admin);
      const taken = !admin && data.used.servers >= data.quota.maxServers;
      const possible = data.templates.length > 0;
      add.hidden = Boolean(form) || taken || (!possible && !admin);
      full.hidden = Boolean(form) || (!taken && possible);
      say(
        full,
        !possible
          ? admin
            ? "Lege zuerst eine Vorlage an. Aus ihr entstehen die Server."
            : "Es gibt noch keine Vorlage. Sobald ein Administrator eine angelegt hat, kannst du hier Server erstellen."
          : data.quota?.maxServers === 0
            ? "Dein Konto darf keine Server erstellen."
            : "Dein Platz ist belegt. Lösche einen Server, um einen anderen zu erstellen.",
      );
      say(add, possible ? "Server erstellen" : "Vorlage anlegen");
      search.hidden = data.servers.length < 8 && !search.value;
      const wanted = search.value.trim().toLocaleLowerCase("de");
      const shown = data.servers
        .filter((server) =>
          `${server.name} ${server.address ?? ""} ${server.owner?.name ?? ""}`
            .toLocaleLowerCase("de")
            .includes(wanted),
        )
        .sort((a, b) => a.name.localeCompare(b.name, "de"));
      for (const [key, card] of cards)
        if (!data.servers.some((server) => server.key === key)) {
          card.close();
          card.node.remove();
          cards.delete(key);
          if (opened === card) opened = undefined;
        }
      const first = cards.size === 0;
      shown.forEach((server, index) => {
        let card = cards.get(server.key);
        if (!card) {
          card = new ServerCard({
            api,
            refresh,
            admin,
            select,
            state: () => latest,
          });
          cards.set(server.key, card);
        }
        card.update(server);
        // Moving a node resets its scroll position and focus, so it happens only when the order changed.
        if (list.children[index] !== card.node)
          list.insertBefore(card.node, list.children[index] ?? null);
      });
      while (list.children.length > shown.length) list.lastChild.remove();
      if (first && shown.length === 1 && !admin)
        cards.get(shown[0].key).toggle(true);
      none.hidden =
        shown.length > 0 || Boolean(form) || taken || (!possible && !admin);
      say(
        none,
        wanted
          ? "Kein Server passt zu dieser Suche."
          : admin
            ? "Noch hat niemand einen Gameserver."
            : "Du hast noch keinen Gameserver. Erstelle deinen ersten, er startet danach von selbst.",
      );
      if (admin) drawRest(rest, data, { api, refresh });
    }
    listeners.add(update);
    update(latest);
    return () => {
      listeners.delete(update);
      cards.forEach((card) => card.close());
    };
  }

  /** @returns the form for a new server */
  function create(data, cancel, created) {
    let settings = [];
    let template;
    const free = data.quota
      ? data.quota.maxMemory - data.used.memory
      : Number.POSITIVE_INFINITY;
    const submit = el("button", {
      type: "submit",
      class: "game-primary",
      text: "Server erstellen",
      disabled: true,
    });
    const name = input({ required: true, maxlength: "60", name: "name" });
    const options = el("div", { class: "game-fields" });
    const details = el(
      "div",
      { class: "game-stack", hidden: true },
      field(
        "Name",
        name,
        "So heißt der Server hier. Du kannst ihn später ändern.",
      ),
      options,
    );
    const choose = (chosen) => {
      template = chosen;
      details.hidden = false;
      submit.disabled = false;
      settings = chosen.variables.map((variable) => ({
        key: variable.key,
        ...setting(variable),
      }));
      options.replaceChildren(...settings.map((entry) => entry.node));
    };
    const choices = data.templates.map((entry) => {
      const fits = entry.memory <= free;
      const radio = el("input", {
        type: "radio",
        name: "template",
        value: entry.id,
        required: true,
        disabled: !fits,
        onchange: () => choose(entry),
      });
      return el(
        "label",
        { class: "game-choice" },
        radio,
        el(
          "span",
          {},
          el("strong", { text: entry.name }),
          entry.description && el("span", { text: entry.description }),
          el("small", {
            text: fits
              ? `${gigabytes(entry.memory)} GB RAM, ${percent(entry.cpu)} CPU, ${gigabytes(entry.disk)} GB Speicher`
              : `Braucht ${gigabytes(entry.memory)} GB RAM, dir bleiben noch ${gigabytes(Math.max(0, free))} GB.`,
          }),
        ),
      );
    });
    const form = el(
      "form",
      {
        class: "panel game-form",
        "aria-label": "Server erstellen",
        onsubmit: (event) => {
          event.preventDefault();
          run(api, submit, async () => {
            const { id } = await api.request(
              "/servers",
              json("POST", {
                template: template.id,
                name: name.value,
                variables: Object.fromEntries(
                  settings.map((entry) => [entry.key, entry.read()]),
                ),
              }),
            );
            api.notify(
              `„${name.value.trim()}“ wird eingerichtet und startet danach.`,
            );
            await created(id);
          });
        },
      },
      el(
        "fieldset",
        {},
        el("legend", { text: "Vorlage" }),
        el("div", { class: "game-choices" }, choices),
      ),
      details,
      el("div", { class: "game-actions" }, submit, button("Abbrechen", cancel)),
    );
    // A single possible template needs no decision.
    const possible = data.templates.filter((entry) => entry.memory <= free);
    if (possible.length === 1) {
      form.querySelector("input[type=radio]:not(:disabled)").checked = true;
      choose(possible[0]);
    }
    return form;
  }

  await refresh();
  return () => {
    disposed = true;
    clearTimeout(timer);
    document.removeEventListener("visibilitychange", visible);
    areas?.close();
    root.replaceChildren();
  };
}

const NOT_ENABLED =
  "Dein Konto ist noch nicht für Gameserver freigeschaltet. Ein Administrator kann das unter „Gameserver“ im Bereich „Berechtigte“ nachholen.";
const NOT_CONNECTED =
  "Gameserver sind noch nicht eingerichtet. Ein Administrator muss zuerst das Panel verbinden.";

function drawFigures(host, data, admin) {
  const texts = admin
    ? [amount(data.servers.length, "Server", "Server")]
    : [
        `${data.used.servers} von ${data.quota.maxServers} ${data.quota.maxServers === 1 ? "Server" : "Servern"}`,
        `${gigabytes(data.used.memory)} von ${gigabytes(data.quota.maxMemory)} GB RAM`,
      ];
  while (host.children.length < texts.length) host.append(el("strong"));
  texts.forEach((text, index) => say(host.children[index], text));
}

/** What an administrator has to tidy up: servers nobody owns here yet, and entries whose server is gone. */
function drawRest(host, data, { api, refresh }) {
  const signature = JSON.stringify([data.unassigned, data.gone, data.accounts]);
  if (host.dataset.signature === signature) return;
  host.dataset.signature = signature;
  const unassigned = data.unassigned.map((server) => {
    const owner = accountSelect(data.accounts, null);
    owner.setAttribute("aria-label", `Konto für ${server.name}`);
    const take = button("Zuweisen", () =>
      run(api, take, async () => {
        await api.request(
          `/servers/${server.id}/owner`,
          json("PUT", { account: owner.value || null }),
        );
        api.notify(`„${server.name}“ wurde übernommen.`);
        await refresh();
      }),
    );
    return el(
      "li",
      {},
      el(
        "span",
        {},
        el("strong", { text: server.name }),
        el("small", { text: server.address || "Ohne Adresse" }),
      ),
      owner,
      take,
    );
  });
  const gone = data.gone.map((server) => {
    const forget = button("Eintrag entfernen", () =>
      run(api, forget, async () => {
        await api.request(`/admin/entries/${server.key}`, json("DELETE"));
        await refresh();
      }),
    );
    return el(
      "li",
      {},
      el(
        "span",
        {},
        el("strong", { text: server.name }),
        el("small", {
          text: server.owner ? `Gehörte ${server.owner}` : "Ohne Konto",
        }),
      ),
      forget,
    );
  });
  host.replaceChildren(
    ...[
      [
        "Noch niemandem zugewiesen",
        "Diese Server gehören im Panel dem technischen Benutzer, stehen hier aber noch bei keinem Konto. Löschen lassen sie sich nur im Panel.",
        unassigned,
      ],
      [
        "Im Panel gelöscht",
        "Diese Server gibt es nicht mehr. Der Eintrag belegt keinen Platz.",
        gone,
      ],
    ]
      .filter(([, , rows]) => rows.length)
      .map(([title, text, rows]) =>
        el(
          "section",
          { class: "game-rest" },
          el("h2", { text: title }),
          el("p", { class: "game-muted", text }),
          el("ul", {}, rows),
        ),
      ),
  );
}

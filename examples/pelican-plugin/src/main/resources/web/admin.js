import {
  amount,
  ask,
  button,
  check,
  el,
  field,
  gigabytes,
  input,
  json,
  run,
  say,
  setting,
} from "./dom.js";

const megabytes = (control) => Math.round(Number(control.value) * 1024);
const words = (control) => control.value.split(/[\s,;]+/).filter(Boolean);
const loading = () =>
  el("p", { class: "game-muted", role: "status", text: "Wird geladen …" });

/** The areas only an administrator has. Each loads its data when it is opened. */
export function administration(context) {
  const { api } = context;
  /** Loads into the host and offers another try when that fails. */
  const area = (draw) => (host) => {
    let closed = false;
    async function load() {
      host.replaceChildren(loading());
      try {
        const data = await api.request("/admin");
        if (!closed) draw(host, data, load, () => closed);
      } catch (error) {
        if (closed || error.name === "AbortError") return;
        host.replaceChildren(
          el("p", { class: "game-error", role: "alert", text: error.message }),
          el("div", { class: "game-actions" }, button("Erneut laden", load)),
        );
      }
    }
    load();
    return () => {
      closed = true;
    };
  };
  return [
    {
      id: "templates",
      label: "Vorlagen",
      open: area((...rest) => templates(context, ...rest)),
    },
    {
      id: "accounts",
      label: "Berechtigte",
      open: area((...rest) => accounts(context, ...rest)),
    },
    {
      id: "connection",
      label: "Verbindung",
      open: area((...rest) => connection(context, ...rest)),
    },
  ];
}

// ---- Templates: list on the left, editor on the right

function templates({ api, refresh }, host, data, reload, closed) {
  let eggs;
  let shown = 0;
  const list = el("div", {
    class: "game-select-list",
    role: "group",
    "aria-label": "Vorlagen",
  });
  const editor = el("div");
  const add = button("Neue Vorlage", () => edit(undefined), "game-primary");
  host.replaceChildren(
    el(
      "div",
      { class: "game-split" },
      el(
        "div",
        { class: "game-stack" },
        list,
        data.templates.length === 0 &&
          el("p", {
            class: "game-muted",
            text: "Eine Vorlage legt fest, welches Spiel ein Server bekommt und wie groß er ist. Wer berechtigt ist, wählt daraus.",
          }),
        el("div", { class: "game-actions" }, add),
      ),
      editor,
    ),
  );
  const rows = data.templates.map((entry) => {
    const node = button("", () => edit(entry));
    node.append(
      el("strong", { text: entry.template.name }),
      el("small", {
        text: `${entry.template.eggName}, ${gigabytes(entry.template.memory)} GB RAM, ${amount(entry.servers, "Server", "Server")}${entry.template.offered ? "" : ", nicht angeboten"}`,
      }),
    );
    node.dataset.id = entry.template.id;
    return node;
  });
  list.append(...rows);

  async function edit(entry) {
    const own = ++shown;
    rows.forEach((row) =>
      row.setAttribute(
        "aria-pressed",
        String(row.dataset.id === entry?.template.id),
      ),
    );
    editor.replaceChildren(loading());
    try {
      eggs ??= await api.request("/admin/eggs");
      const egg =
        entry && (await api.request(`/admin/eggs/${entry.template.egg}`));
      if (closed() || own !== shown) return;
      form(entry, egg);
      if (matchMedia("(max-width: 1279px)").matches)
        editor.scrollIntoView({ block: "start" });
    } catch (error) {
      if (closed() || own !== shown || error.name === "AbortError") return;
      editor.replaceChildren(
        el("p", { class: "game-error", role: "alert", text: error.message }),
      );
    }
  }
  function form(entry, loaded) {
    const template = entry?.template;
    let egg = loaded;
    let choices = [];
    const name = input({
      required: true,
      maxlength: "60",
      value: template?.name ?? "",
      placeholder: "Minecraft mit 4 GB",
    });
    const description = input({
      maxlength: "300",
      value: template?.description ?? "",
      placeholder: "Reicht für etwa zehn Personen.",
    });
    const game = el(
      "select",
      { required: true },
      el("option", {
        value: "",
        text: "Bitte wählen",
        disabled: true,
        selected: !template,
      }),
      eggs.map((option) =>
        el("option", {
          value: String(option.id),
          text: option.name,
          selected: option.id === template?.egg,
        }),
      ),
    );
    const image = el("select", { required: true });
    const amountOf = (value, properties) =>
      input({
        type: "number",
        required: true,
        value: String(value),
        ...properties,
      });
    const memory = amountOf(template ? template.memory / 1024 : 4, {
      min: "0.125",
      max: "1024",
      step: "any",
    });
    const cpu = amountOf(template?.cpu ?? 200, {
      min: "10",
      max: "12800",
      step: "1",
    });
    const disk = amountOf(template ? template.disk / 1024 : 10, {
      min: "0.25",
      max: "10240",
      step: "any",
    });
    const copies = amountOf(template?.backups ?? 2, {
      min: "0",
      max: "50",
      step: "1",
    });
    const ports = input({
      required: true,
      value: template?.ports.join(", ") ?? "",
      placeholder: "25565-25600",
      spellcheck: "false",
    });
    const tags = input({
      value: template?.tags.join(", ") ?? "",
      spellcheck: "false",
    });
    const offered = check(
      "Zum Erstellen anbieten",
      template?.offered ?? true,
      {},
      "Ohne Haken bleiben vorhandene Server bestehen, neue lassen sich daraus nicht erstellen.",
    );
    const variables = el("div", { class: "game-variables" });
    const save = el("button", {
      type: "submit",
      class: "game-primary",
      text: template ? "Vorlage speichern" : "Vorlage anlegen",
    });
    function drawEgg() {
      image.replaceChildren(
        ...(egg?.images ?? []).map((option) =>
          el("option", {
            value: option.image,
            text: option.label,
            selected: option.image === template?.image,
          }),
        ),
      );
      const stored = new Map(
        template?.egg === egg?.id
          ? template?.variables.map((variable) => [variable.key, variable])
          : [],
      );
      choices = (egg?.variables ?? []).map((variable) => {
        const old = stored.get(variable.key);
        const control = setting(variable, old?.value ?? variable.value);
        const open = check(
          "Darf geändert werden",
          variable.editable && (old?.editable ?? false),
          {
            disabled: !variable.editable,
            "aria-label": `${variable.name} darf geändert werden`,
          },
          variable.editable ? undefined : "Das Egg erlaubt es nicht.",
        );
        // What owners may change can stay empty here, because the form for a new server asks them for it.
        const value = control.node.querySelector(":required");
        const demand = () => {
          if (value) value.required = !open.box.checked;
        };
        open.box.addEventListener("change", demand);
        demand();
        return {
          key: variable.key,
          node: el("div", {}, control.node, open.node),
          read: () => ({
            key: variable.key,
            value: control.read(),
            editable: open.box.checked,
          }),
        };
      });
      variables.replaceChildren(...choices.map((choice) => choice.node));
      settings.hidden = !choices.length;
      save.disabled = !egg;
    }
    game.addEventListener("change", async () => {
      egg = undefined;
      drawEgg();
      const wanted = game.value;
      try {
        const found = await api.request(`/admin/eggs/${wanted}`);
        if (closed() || game.value !== wanted) return;
        egg = found;
        drawEgg();
      } catch (error) {
        if (error.name !== "AbortError") api.notify(error.message, "error");
      }
    });
    const settings = el(
      "section",
      {},
      el("h3", { text: "Einstellungen des Spiels" }),
      el("p", {
        class: "game-muted",
        text: "Mit diesen Werten starten neue Server. Was freigegeben ist, können Besitzer beim Erstellen und später ändern.",
      }),
      variables,
    );
    const question = el("div");
    editor.replaceChildren(
      el(
        "form",
        {
          class: "panel game-form",
          "aria-label": template ? `Vorlage ${template.name}` : "Neue Vorlage",
          onsubmit: (event) => {
            event.preventDefault();
            run(api, save, async () => {
              const body = {
                name: name.value.trim(),
                description: description.value,
                egg: egg.id,
                image: image.value,
                memory: megabytes(memory),
                cpu: Number(cpu.value),
                disk: megabytes(disk),
                backups: Number(copies.value),
                ports: words(ports),
                tags: words(tags),
                offered: offered.box.checked,
                variables: choices.map((choice) => choice.read()),
              };
              await api.request(
                template
                  ? `/admin/templates/${template.id}`
                  : "/admin/templates",
                json(template ? "PUT" : "POST", body),
              );
              api.notify(
                template
                  ? "Vorlage gespeichert. Sie gilt für neue Server."
                  : "Vorlage angelegt.",
              );
              await refresh();
              if (!closed()) reload();
            });
          },
        },
        el("h2", { text: template ? template.name : "Neue Vorlage" }),
        el(
          "div",
          { class: "game-fields" },
          field("Spiel", game, "Die Liste kommt aus den Eggs im Panel."),
          field("Laufzeitumgebung", image),
          field("Name", name),
          field("Beschreibung (freiwillig)", description),
          field("RAM in GB", memory),
          field("CPU in %", cpu, "100 % entsprechen einem Kern."),
          field("Speicher in GB", disk),
          field("Backups pro Server", copies),
          field(
            "Ports",
            ports,
            "Einzelne Ports oder Bereiche. Jeder Server bekommt einen freien Port daraus, den die Node auch freigegeben haben muss.",
          ),
          field(
            "Node-Tags (freiwillig)",
            tags,
            "Nur Nodes mit einem dieser Tags kommen infrage.",
          ),
        ),
        settings,
        offered.node,
        question,
        el(
          "div",
          { class: "game-actions" },
          save,
          template &&
            button(
              "Vorlage löschen",
              () =>
                ask(question, api, {
                  title: `„${template.name}“ löschen?`,
                  text: "Vorhandene Server verhindern das Löschen. Biete die Vorlage dann stattdessen nicht mehr an.",
                  action: "Vorlage löschen",
                  run: async () => {
                    await api.request(
                      `/admin/templates/${template.id}`,
                      json("DELETE"),
                    );
                    await refresh();
                    if (!closed()) reload();
                  },
                }),
              "game-danger",
            ),
          !template &&
            button("Abbrechen", () => {
              shown++;
              editor.replaceChildren();
              add.focus();
            }),
        ),
      ),
    );
    drawEgg();
    (template ? name : game).focus();
  }
}

// ---- Accounts and what they may use

const ROLES = { MUSIC: "Musik", GAMESERVER: "Gameserver", VIEWER: "Nur lesen" };
function accounts({ api, refresh }, host, data, reload, closed) {
  if (!data.accounts.length)
    return host.replaceChildren(
      el("p", {
        class: "game-empty",
        text: "Es gibt noch kein Konto, das du freischalten könntest. Lass die Person sich registrieren und schalte sie unter „Benutzer & Konto“ frei. Mit der Rolle „Gameserver“ sieht sie nur diese Seite.",
      }),
      el(
        "div",
        { class: "game-actions" },
        button("Zu den Benutzern", () => api.navigate("/account")),
      ),
    );
  host.replaceChildren(
    el("p", {
      class: "game-muted",
      text: "Lege pro Konto fest, wie viele Server es haben darf und wie viel RAM sie zusammen bekommen. Administratoren haben keine Grenze.",
    }),
    el(
      "ul",
      { class: "game-accounts" },
      data.accounts.map((account) => {
        const servers = input({
          type: "number",
          min: "0",
          max: "100",
          required: true,
          value: String(account.grant?.maxServers ?? 1),
        });
        const memory = input({
          type: "number",
          min: "0",
          max: "1024",
          step: "any",
          required: true,
          value: String((account.grant?.maxMemory ?? 4096) / 1024),
        });
        const save = el("button", {
          type: "submit",
          class: account.grant ? "" : "game-primary",
          text: account.grant ? "Speichern" : "Freischalten",
        });
        const question = el("div");
        const path = `/admin/accounts/${encodeURIComponent(account.id)}`;
        const revoke = button(
          "Sperren",
          () =>
            ask(question, api, {
              title: `${account.name} sperren?`,
              text: account.servers
                ? `${amount(account.servers, "Server bleibt", "Server bleiben")} bestehen und ${account.servers === 1 ? "läuft" : "laufen"} weiter. ${account.name} kommt nicht mehr daran, bis du das Konto wieder freischaltest.`
                : "Das Konto kann danach keine Server mehr erstellen.",
              action: "Sperren",
              run: async () => {
                await api.request(path, json("DELETE"));
                await refresh();
                if (!closed()) reload();
              },
            }),
          "game-danger",
        );
        return el(
          "li",
          {},
          el(
            "form",
            {
              "aria-label": account.name,
              onsubmit: (event) => {
                event.preventDefault();
                run(api, save, async () => {
                  await api.request(
                    path,
                    json("PUT", {
                      maxServers: Number(servers.value),
                      maxMemory: megabytes(memory),
                    }),
                  );
                  api.notify(
                    account.grant
                      ? `Grenzen für ${account.name} gespeichert.`
                      : `${account.name} ist freigeschaltet.`,
                  );
                  await refresh();
                  if (!closed()) reload();
                });
              },
            },
            el(
              "span",
              {},
              el("strong", { text: account.name }),
              el("small", {
                text: [
                  `Rolle ${ROLES[account.role] ?? account.role}`,
                  account.status !== "ACTIVE" && "Konto nicht aktiv",
                  account.grant
                    ? amount(account.servers, "Server", "Server")
                    : "nicht freigeschaltet",
                ]
                  .filter(Boolean)
                  .join(", "),
              }),
            ),
            field("Server", servers),
            field("RAM in GB", memory),
            el("div", { class: "game-actions" }, save, account.grant && revoke),
          ),
          question,
        );
      }),
    ),
  );
}

// ---- Connection

function connection({ api, refresh, open }, host, data, reload, closed) {
  const known = data.connection;
  const address = input({
    type: "url",
    required: true,
    value: known?.panelUrl ?? "",
    placeholder: "https://panel.example.org",
    spellcheck: "false",
  });
  const secret = () =>
    input({
      type: "password",
      required: !known,
      maxlength: "200",
      autocomplete: "new-password",
      spellcheck: "false",
    });
  const client = secret();
  const application = secret();
  const hint = el("p", { class: "game-muted" });
  // Keys stay with their address, so another one needs them again.
  const adapt = () => {
    const same =
      Boolean(known) &&
      address.value.trim().replace(/\/+$/, "") === known.panelUrl;
    for (const control of [client, application]) {
      control.required = !same;
      control.placeholder = same ? "Gespeichert" : "";
    }
    hint.hidden = !known;
    say(
      hint,
      same
        ? `Verbunden. Neue Server gehören im Panel dem Benutzer „${known.owner}“.`
        : "Für eine andere Adresse werden beide Schlüssel neu gebraucht.",
    );
  };
  address.addEventListener("input", adapt);
  const save = el("button", {
    type: "submit",
    class: "game-primary",
    text: "Prüfen und speichern",
  });
  host.replaceChildren(
    el(
      "div",
      { class: "game-split game-split-even" },
      el(
        "form",
        {
          class: "panel game-form",
          "aria-label": "Verbindung zum Panel",
          onsubmit: (event) => {
            event.preventDefault();
            run(api, save, async () => {
              await api.request(
                "/admin/connection",
                json("PUT", {
                  panelUrl: address.value,
                  clientKey: client.value,
                  applicationKey: application.value,
                }),
              );
              api.notify("Das Panel ist verbunden.");
              await refresh();
              // The first connection opens the other areas and replaces this one.
              if (!known) open("templates");
              else if (!closed()) reload();
            });
          },
        },
        el("h2", { text: "Pelican-Panel" }),
        hint,
        field(
          "Adresse",
          address,
          "So, wie sie im Browser steht. Die Konsole nimmt Verbindungen nur unter dieser Adresse an.",
        ),
        field(
          "Client-Schlüssel",
          client,
          "Beginnt mit pacc_ und gehört dem eigenen Panel-Benutzer ohne Rolle.",
        ),
        field(
          "Application-Schlüssel",
          application,
          "Beginnt mit papp_ und gehört einem Administrator.",
        ),
        el("div", { class: "game-actions" }, save),
      ),
      el(
        "section",
        {},
        el("h2", {
          text: "So bereitest du das Panel vor",
        }),
        el(
          "ol",
          { class: "game-steps" },
          [
            "Lege im Adminbereich des Panels einen eigenen Benutzer an, zum Beispiel „cerberus-ts“, ohne Rolle. Ihm gehören alle Server, die hier entstehen.",
            "Melde dich als dieser Benutzer an und erstelle im Profil unter „API Keys“ einen Schlüssel. Lass die erlaubten IP-Adressen leer oder trage die des Bots ein.",
            "Erstelle als Administrator im Adminbereich unter „API Keys“ einen Application-Schlüssel mit „Servers: Read & Write“, „Eggs: Read“ und „Users: Read“.",
            "Gib auf der Node genügend Ports frei. Aus ihnen bekommt jeder Server einen.",
          ].map((text) => el("li", { text })),
        ),
        el("p", {
          class: "game-muted",
          text: "Die Schlüssel werden nur auf dem Bot gespeichert und hier nie wieder angezeigt. Wer Gameserver verwaltet, sieht weder sie noch die Adresse.",
        }),
      ),
    ),
  );
  adapt();
}

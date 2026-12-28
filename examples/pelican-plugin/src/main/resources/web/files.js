import {
  amount,
  ask,
  button,
  date,
  el,
  encode,
  field,
  input,
  json,
  percent,
  run,
  say,
  size,
} from "./dom.js";

const EDITABLE = 1024 * 1024;
const ARCHIVE = /\.(zip|tar|tgz|gz|bz2|xz|7z|rar)$/i;
const BINARY =
  /\.(jar|zip|tar|tgz|gz|bz2|xz|7z|rar|png|jpe?g|gif|webp|dat|dat_old|mca|db|sqlite|so|dll|exe|pak|ogg|mp3|class)$/i;
const join = (directory, name) =>
  `${directory === "/" ? "" : directory}/${name}`;

/** Files of one server. Selecting something shows what can be done with it. */
export function files(host, { api, base }) {
  let closed = false;
  let directory = "/";
  let entries = [];
  let revision = 0;
  let upload;
  /** Set while a file is open; asks what to do when it has changes. */
  let unsaved;
  const selected = new Set();
  const crumbs = el("nav", { class: "game-crumbs", "aria-label": "Ordner" });
  const picker = el("input", {
    type: "file",
    multiple: true,
    hidden: true,
    onchange: () => {
      send([...picker.files]);
      picker.value = "";
    },
  });
  const tools = el(
    "div",
    { class: "game-actions" },
    button("Hochladen", () => picker.click(), "game-primary"),
    button("Neuer Ordner", () =>
      naming("Neuer Ordner", "", "Ordner anlegen", (name) =>
        post("/folder", { directory, name }),
      ),
    ),
    button("Neue Datei", () =>
      naming("Neue Datei", "", "Datei anlegen", (name) => create(name)),
    ),
  );
  const actions = el("div", {
    class: "game-selection",
    role: "group",
    "aria-label": "Auswahl",
    hidden: true,
  });
  const question = el("div");
  const progress = el("div", { class: "game-upload", hidden: true });
  const status = el("p", { class: "game-muted", role: "status" });
  const list = el("ul", { class: "game-files" });
  const browser = el(
    "div",
    { class: "game-stack" },
    crumbs,
    tools,
    picker,
    progress,
    actions,
    question,
    status,
    list,
  );
  const editor = el("div", { hidden: true });
  host.append(browser, editor);

  const request = (path, options) =>
    api.request(`${base}/files${path}`, options);
  async function post(path, body) {
    await request(path, json("POST", body));
    await load();
  }
  async function load(target = directory) {
    const own = ++revision;
    // Cleared now and not when the answer arrives: by then a new question may be open.
    question.replaceChildren();
    say(status, "Ordner wird geladen …");
    status.hidden = false;
    try {
      const found = await request(`?directory=${encode(target)}`);
      if (closed || own !== revision) return;
      // Reloading the same folder keeps what is selected and still there.
      for (const name of selected)
        if (target !== directory || !found.some((entry) => entry.name === name))
          selected.delete(name);
      directory = target;
      entries = found.sort(
        (a, b) =>
          a.file - b.file ||
          a.name.localeCompare(b.name, "de", { numeric: true }),
      );
      draw();
    } catch (error) {
      if (closed || own !== revision || error.name === "AbortError") return;
      say(status, error.message);
      if (!entries.length)
        list.replaceChildren(
          el(
            "li",
            {},
            button("Erneut laden", () => load(target)),
          ),
        );
    }
  }
  function draw() {
    const parts = directory.split("/").filter(Boolean);
    crumbs.replaceChildren(
      ...["Serverordner", ...parts].map((name, index) => {
        const path = `/${parts.slice(0, index).join("/")}`;
        return index === parts.length
          ? el("strong", { text: name, "aria-current": "true" })
          : button(name, () => load(path), "game-link");
      }),
    );
    say(status, "Dieser Ordner ist leer.");
    status.hidden = entries.length > 0;
    list.replaceChildren(
      ...entries.map((entry) => {
        const path = join(directory, entry.name);
        const opens =
          entry.file && entry.size <= EDITABLE && !BINARY.test(entry.name);
        const name = !entry.file
          ? button(entry.name, () => load(path), "game-file-name")
          : opens
            ? button(entry.name, () => edit(path), "game-file-name")
            : el("a", {
                class: "game-file-name",
                href: api.url(`${base}/files/download?file=${encode(path)}`),
                download: entry.name,
                text: entry.name,
              });
        name.dataset.kind = entry.file ? "file" : "folder";
        return el(
          "li",
          {},
          el("input", {
            type: "checkbox",
            "aria-label": `${entry.name} auswählen`,
            checked: selected.has(entry.name),
            onchange: (event) => {
              if (event.target.checked) selected.add(entry.name);
              else selected.delete(entry.name);
              question.replaceChildren();
              drawActions();
            },
          }),
          name,
          el("span", {
            class: "game-muted",
            text: entry.file ? size(entry.size) : "Ordner",
          }),
          el("span", {
            class: "game-muted game-file-date",
            text: date(entry.modified),
          }),
        );
      }),
    );
    drawActions();
  }
  function drawActions() {
    const chosen = entries.filter((entry) => selected.has(entry.name));
    const [first] = chosen;
    const names = chosen.map((entry) => entry.name);
    const single = chosen.length === 1;
    actions.hidden = !first;
    if (!first) return;
    const pack = button("Als Archiv packen", () =>
      run(api, pack, async () => {
        const { name } = await request(
          "/compress",
          json("POST", { directory, names }),
        );
        api.notify(`„${name}“ wurde angelegt.`);
        await load();
      }),
    );
    const unpack = button("Entpacken", () =>
      run(api, unpack, async () => {
        await post("/decompress", { directory, name: first.name });
        api.notify(`„${first.name}“ wurde entpackt.`);
      }),
    );
    actions.replaceChildren(
      el("strong", {
        text: single
          ? first.name
          : amount(chosen.length, "Eintrag", "Einträge"),
      }),
      ...[
        single &&
          first.file &&
          el("a", {
            class: "game-button",
            href: api.url(
              `${base}/files/download?file=${encode(join(directory, first.name))}`,
            ),
            download: first.name,
            text: "Herunterladen",
          }),
        single &&
          button("Umbenennen oder verschieben", () =>
            naming(
              "Neuer Name oder Pfad",
              first.name,
              "Umbenennen",
              (name) =>
                post("/rename", {
                  from: join(directory, first.name),
                  to: name.startsWith("/") ? name : join(directory, name),
                }),
              "Mit einem Pfad wie /plugins/alt.jar landet der Eintrag in einem anderen Ordner.",
            ),
          ),
        single && first.file && ARCHIVE.test(first.name) && unpack,
        pack,
        button(
          "Löschen",
          () =>
            ask(question, api, {
              title: single
                ? `„${first.name}“ löschen?`
                : `${chosen.length} Einträge löschen?`,
              text: chosen.some((entry) => !entry.file)
                ? "Der Inhalt von Ordnern wird mitgelöscht. Das lässt sich nicht rückgängig machen."
                : "Das lässt sich nicht rückgängig machen.",
              action: "Löschen",
              run: () => post("/delete", { directory, names }),
            }),
          "game-danger",
        ),
      ].filter(Boolean),
    );
  }
  function naming(label, value, action, done, help) {
    const name = input({
      value,
      required: true,
      maxlength: "1000",
      spellcheck: "false",
    });
    const submit = el("button", {
      type: "submit",
      class: "game-primary",
      text: action,
    });
    const form = el(
      "form",
      {
        class: "game-ask",
        onsubmit: (event) => {
          event.preventDefault();
          run(api, submit, async () => {
            await done(name.value.trim());
            if (form.isConnected) question.replaceChildren();
          });
        },
      },
      field(label, name, help),
      el(
        "div",
        { class: "game-actions" },
        submit,
        button("Abbrechen", () => question.replaceChildren()),
      ),
    );
    question.replaceChildren(form);
    name.focus();
    // The ending of a file name usually stays.
    name.setSelectionRange(
      0,
      value.lastIndexOf(".") > 0 ? value.lastIndexOf(".") : value.length,
    );
  }
  async function create(name) {
    if (entries.some((entry) => entry.name === name))
      throw new Error(`„${name}“ gibt es hier schon.`);
    const path = join(directory, name);
    await request(`/content?file=${encode(path)}`, {
      method: "PUT",
      body: "",
      headers: { "Content-Type": "text/plain" },
    });
    await load();
    await edit(path);
  }

  // ---- Uploading, one file after the other

  async function send(chosen) {
    if (!chosen.length || upload) return;
    const existing = chosen.filter((file) =>
      entries.some((entry) => entry.name === file.name),
    );
    if (existing.length)
      return ask(question, api, {
        title:
          existing.length === 1
            ? `„${existing[0].name}“ ersetzen?`
            : `${existing.length} vorhandene Dateien ersetzen?`,
        text: "Im Ordner gibt es schon etwas mit diesem Namen.",
        action: "Ersetzen",
        run: () => void transfer(chosen),
      });
    return transfer(chosen);
  }
  async function transfer(chosen) {
    upload = new AbortController();
    const target = directory;
    const label = el("span");
    const fill = el("i");
    progress.replaceChildren(
      label,
      el("span", { class: "game-meter-bar", "aria-hidden": "true" }, fill),
      button("Abbrechen", () => upload.abort()),
    );
    progress.hidden = false;
    let done = 0;
    try {
      for (const file of chosen) {
        const show = (loaded) => {
          const part = file.size ? loaded / file.size : 1;
          say(
            label,
            part < 1
              ? `${file.name}: ${percent(part * 100)} von ${size(file.size)}`
              : `${file.name}: wird auf dem Server gespeichert …`,
          );
          fill.style.width = `${part * 100}%`;
        };
        show(0);
        await api.upload(
          `${base}/files/upload?directory=${encode(target)}&name=${encode(file.name)}`,
          file,
          { signal: upload.signal, onProgress: show },
        );
        done++;
      }
      api.notify(
        done === 1
          ? `„${chosen[0].name}“ wurde hochgeladen.`
          : `${done} Dateien wurden hochgeladen.`,
      );
    } catch (error) {
      if (!closed && error.name !== "AbortError")
        api.notify(`„${chosen[done].name}“: ${error.message}`, "error");
    } finally {
      upload = undefined;
      progress.hidden = true;
      if (!closed && target === directory) await load();
    }
  }
  const carriesFiles = (event) =>
    [...event.dataTransfer.types].includes("Files");
  browser.addEventListener("dragover", (event) => {
    if (!carriesFiles(event)) return;
    event.preventDefault();
    browser.dataset.drop = "";
  });
  browser.addEventListener("dragleave", (event) => {
    if (!browser.contains(event.relatedTarget)) delete browser.dataset.drop;
  });
  browser.addEventListener("drop", (event) => {
    if (!carriesFiles(event)) return;
    event.preventDefault();
    delete browser.dataset.drop;
    // A dropped folder arrives without a type and cannot be read as a file.
    const items = [...event.dataTransfer.items].map((item) =>
      item.webkitGetAsEntry?.(),
    );
    if (items.some((item) => item?.isDirectory))
      return api.notify(
        "Ordner lassen sich nur als Archiv hochladen. Packe ihn vorher als ZIP.",
        "error",
      );
    send([...event.dataTransfer.files]);
  });

  // ---- Editing

  async function edit(path) {
    let content;
    try {
      ({ content } = await request(`/content?file=${encode(path)}`));
    } catch (error) {
      if (!closed && error.name !== "AbortError")
        api.notify(error.message, "error");
      return;
    }
    if (closed) return;
    // The text field turns every line ending into \n, so the original one is put back when saving.
    const windows = content.includes("\r\n");
    const text = el("textarea", {
      class: "game-editor",
      spellcheck: "false",
      "aria-label": `Inhalt von ${path}`,
    });
    text.value = content;
    let saved = text.value;
    const save = button(
      "Speichern",
      () =>
        run(api, save, async () => {
          const value = text.value;
          await request(`/content?file=${encode(path)}`, {
            method: "PUT",
            body: windows ? value.replaceAll("\n", "\r\n") : value,
            headers: { "Content-Type": "text/plain" },
          });
          saved = value;
          api.notify("Datei gespeichert.");
        }),
      "game-primary",
    );
    const pending = el("div");
    const leave = () => {
      unsaved = undefined;
      editor.hidden = true;
      editor.replaceChildren();
      browser.hidden = false;
      load();
    };
    unsaved = () => {
      if (text.value === saved) return false;
      ask(pending, api, {
        title: "Änderungen verwerfen?",
        text: "Diese Datei hat Änderungen, die noch nicht gespeichert sind.",
        action: "Verwerfen",
        run: async () => leave(),
      });
      return true;
    };
    const close = button("Schließen", () => unsaved() || leave());
    text.addEventListener("keydown", (event) => {
      if ((event.ctrlKey || event.metaKey) && event.key.toLowerCase() === "s") {
        event.preventDefault();
        save.click();
      }
    });
    editor.replaceChildren(
      el(
        "div",
        { class: "game-stack" },
        el("strong", { class: "game-path", text: path }),
        text,
        pending,
        el("div", { class: "game-actions" }, save, close),
      ),
    );
    editor.hidden = false;
    browser.hidden = true;
    text.focus();
    text.setSelectionRange(0, 0);
  }

  load();
  return Object.assign(
    () => {
      closed = true;
      upload?.abort();
    },
    { blocked: () => unsaved?.() ?? false },
  );
}

import {
  ask,
  button,
  check,
  date,
  el,
  field,
  input,
  json,
  run,
  say,
  size,
} from "./dom.js";

/** Copies of one server, made and restored by its node. */
export function backups(host, { api, card, base }) {
  let closed = false;
  let timer;
  const count = el("p", { class: "game-muted" });
  const name = input({ maxlength: "100", placeholder: "Vor dem Umbau" });
  const add = el("button", {
    type: "submit",
    class: "game-primary",
    text: "Backup erstellen",
  });
  const form = el(
    "form",
    {
      class: "game-inline-form",
      onsubmit: (event) => {
        event.preventDefault();
        run(api, add, async () => {
          await api.request(
            `${base}/backups`,
            json("POST", { name: name.value.trim() }),
          );
          name.value = "";
          await load();
        });
      },
    },
    field("Name (freiwillig)", name),
    add,
  );
  const list = el("ul", { class: "game-backups" });
  host.append(count, form, list);
  form.hidden = true;

  async function load() {
    clearTimeout(timer);
    try {
      const found = await api.request(`${base}/backups`);
      if (closed) return;
      draw(found);
      // A running backup finishes on its own; until then the list keeps looking. The same goes for a limit nobody knows yet.
      if (
        card.server.backups === null ||
        found.some((backup) => backup.state === "running")
      )
        timer = setTimeout(load, 4000);
    } catch (error) {
      if (closed || error.name === "AbortError") return;
      say(count, error.message);
      list.replaceChildren(el("li", {}, button("Erneut laden", load)));
    }
  }
  let shown;
  function draw(found) {
    const used = found.filter((backup) => backup.state !== "failed").length;
    const limit = card.server.backups;
    form.hidden = limit === null || used >= limit;
    say(
      count,
      limit === null
        ? ""
        : limit === 0
          ? "Für diesen Server sind keine Backups vorgesehen."
          : used >= limit
            ? `${used} von ${limit} Backups belegt. Lösche eines, um ein neues zu erstellen.`
            : `${used} von ${limit} Backups belegt.`,
    );
    // An open question must not disappear because the list was refreshed.
    const signature = JSON.stringify(found);
    if (signature === shown) return;
    shown = signature;
    list.replaceChildren(...found.map(row));
  }
  function row(backup) {
    const question = el("div");
    const path = `${base}/backups/${backup.id}`;
    const clean = check(
      "Vorher alle Dateien des Servers löschen",
      false,
      {},
      "Ohne diese Option bleiben Dateien stehen, die nicht im Backup sind.",
    );
    const restore = button("Wiederherstellen", () =>
      ask(question, api, {
        title: `„${backup.name}“ wiederherstellen?`,
        text: "Der Server wird gestoppt und bekommt den Stand dieses Backups. Neuere Änderungen an denselben Dateien gehen verloren.",
        content: clean.node,
        action: "Wiederherstellen",
        run: async () => {
          await api.request(
            `${path}/restore`,
            json("POST", { name: backup.name, truncate: clean.box.checked }),
          );
          api.notify("Das Backup wird eingespielt.");
          await card.refresh();
        },
      }),
    );
    const remove = button(
      "Löschen",
      () =>
        ask(question, api, {
          title: `„${backup.name}“ löschen?`,
          text: "Das Backup lässt sich danach nicht mehr wiederherstellen.",
          action: "Backup löschen",
          run: async () => {
            await api.request(path, json("DELETE", { name: backup.name }));
            await load();
          },
        }),
      "game-danger",
    );
    return el(
      "li",
      {},
      el(
        "div",
        { class: "game-backup" },
        el(
          "span",
          {},
          el("strong", { text: backup.name }),
          el("small", {
            text:
              backup.state === "running"
                ? "Wird gerade erstellt"
                : backup.state === "failed"
                  ? `${date(backup.createdAt)}, fehlgeschlagen`
                  : `${date(backup.createdAt)}, ${size(backup.size)}`,
          }),
        ),
        el(
          "div",
          { class: "game-actions" },
          backup.state === "done" && restore,
          backup.state === "done" &&
            el("a", {
              class: "game-button",
              href: api.url(`${path}/download`),
              download: "",
              text: "Herunterladen",
            }),
          backup.state !== "running" && !backup.locked && remove,
        ),
      ),
      question,
    );
  }
  load();
  return () => {
    closed = true;
    clearTimeout(timer);
  };
}

/** Small building blocks for this page. Text always goes in as text, never as HTML. */
export function el(tag, properties = {}, ...children) {
  const node = document.createElement(tag);
  for (const [name, value] of Object.entries(properties)) {
    if (value === undefined || value === null || value === false) continue;
    if (name.startsWith("on")) node.addEventListener(name.slice(2), value);
    else if (name === "class") node.className = value;
    else if (name === "text") node.textContent = value;
    else if (name in node && name !== "list" && typeof value !== "string")
      node[name] = value;
    else node.setAttribute(name, value === true ? "" : value);
  }
  node.append(...children.flat().filter(Boolean));
  return node;
}
export const button = (text, onclick, kind = "") =>
  el("button", { type: "button", class: kind, text, onclick });
export const json = (method, body) => ({
  method,
  ...(body === undefined ? {} : { body: JSON.stringify(body) }),
});
/** The host refuses addresses with two dots in a row, but a file may well be called "a..b". */
export const encode = (value) =>
  encodeURIComponent(value).replaceAll("..", "%2E%2E");
/** Sets text only when it changed, so a selection in it survives polling. */
export function say(node, text) {
  if (node.textContent !== text) node.textContent = text;
}

let ids = 0;
/** A labelled control. `help` is announced together with it. */
export function field(label, control, help) {
  control.id ||= `game-field-${++ids}`;
  const parts = [el("label", { for: control.id, text: label }), control];
  if (help) {
    const hint = el("small", { id: `${control.id}-help`, text: help });
    control.setAttribute("aria-describedby", hint.id);
    parts.push(hint);
  }
  return el("div", { class: "game-field" }, parts);
}
export function check(label, checked, properties = {}, help) {
  const box = el("input", { type: "checkbox", checked, ...properties });
  const node = el(
    "label",
    { class: "game-check" },
    box,
    el(
      "span",
      {},
      el("strong", { text: label }),
      help && el("small", { text: help }),
    ),
  );
  return { node, box };
}
export const input = (properties) =>
  el("input", { autocomplete: "off", ...properties });

// ---- Numbers

const number = (value, digits) =>
  value.toLocaleString("de-DE", { maximumFractionDigits: digits });
export function size(bytes) {
  if (bytes < 1024) return `${bytes} Byte`;
  const units = ["KB", "MB", "GB", "TB"];
  let unit = -1;
  do {
    bytes /= 1024;
    unit++;
  } while (bytes >= 1024 && unit < units.length - 1);
  return `${number(bytes, bytes < 10 ? 1 : 0)} ${units[unit]}`;
}
export const gigabytes = (megabytes) => number(megabytes / 1024, 2);
export const amount = (value, one, many) =>
  `${value} ${value === 1 ? one : many}`;
export const percent = (value) => `${number(value, 0)} %`;
export function duration(milliseconds) {
  const minutes = Math.floor(milliseconds / 60000);
  if (minutes < 1) return "wenigen Sekunden";
  if (minutes < 60) return amount(minutes, "Minute", "Minuten");
  if (minutes < 48 * 60)
    return amount(Math.floor(minutes / 60), "Stunde", "Stunden");
  return amount(Math.floor(minutes / 1440), "Tag", "Tagen");
}
export const date = (value) =>
  new Date(value).toLocaleString("de-DE", {
    dateStyle: "medium",
    timeStyle: "short",
  });

// ---- Actions

/** Blocks the button while its action runs and shows a failure next to it. */
export async function run(api, control, action) {
  if (control.disabled) return false;
  const focused = document.activeElement === control;
  control.disabled = true;
  control.setAttribute("aria-busy", "true");
  try {
    await action();
    return true;
  } catch (error) {
    if (error.name !== "AbortError") api.notify(error.message, "error");
    return false;
  } finally {
    control.disabled = false;
    control.removeAttribute("aria-busy");
    if (focused && control.isConnected) control.focus();
  }
}
/**
 * Asks in place, right where the action was chosen. With `name` the button stays locked until that was typed.
 * Only one question is open per host; `instead` is hidden as long as it is.
 */
export function ask(host, api, options) {
  const origin = document.activeElement;
  const { instead } = options;
  if (instead) instead.hidden = true;
  const close = () => {
    host.replaceChildren();
    if (instead) instead.hidden = false;
    if (origin?.isConnected) origin.focus();
  };
  const confirm = button(
    options.action,
    () =>
      run(api, confirm, async () => {
        await options.run();
        close();
      }),
    options.danger === false ? "game-primary" : "game-danger",
  );
  const typed =
    options.name && input({ spellcheck: "false", "data-confirm": "" });
  if (typed) {
    confirm.disabled = true;
    typed.addEventListener("input", () => {
      // Phones like to add a space after a word.
      confirm.disabled = typed.value.trim() !== options.name.trim();
    });
    typed.addEventListener("keydown", (event) => {
      if (event.key === "Enter") {
        event.preventDefault();
        confirm.click();
      }
    });
  }
  const box = el(
    "div",
    { class: "game-ask", role: "group", "aria-label": options.title },
    el("strong", { text: options.title }),
    options.text && el("p", { text: options.text }),
    options.content,
    typed && field(`Zur Bestätigung „${options.name}“ eingeben`, typed),
    el("div", { class: "game-actions" }, confirm, button("Abbrechen", close)),
  );
  box.addEventListener("keydown", (event) => {
    if (event.key === "Escape") {
      event.stopPropagation();
      close();
    }
  });
  host.replaceChildren(box);
  (typed || confirm).focus();
  box.scrollIntoView({ block: "nearest" });
}
/**
 * Named areas of which one is visible. `open` builds the content whenever it is chosen and may return a cleanup. A cleanup
 * with a `blocked` function is asked first and can keep its area open, for example because of unsaved text.
 */
export function segments(label, items, initial) {
  const host = el("div", { class: "game-segment-body" });
  let current;
  let cleanup;
  const buttons = new Map();
  function show(id) {
    const item = items.find((entry) => entry.id === id);
    if (!item || id === current || cleanup?.blocked?.()) return;
    cleanup?.();
    current = id;
    for (const [key, node] of buttons)
      node.setAttribute("aria-pressed", String(key === id));
    host.replaceChildren();
    cleanup = item.open(host);
  }
  const bar = el(
    "div",
    { class: "game-segments", role: "group", "aria-label": label },
    items.map((item) => {
      const node = button(item.label, () => show(item.id));
      buttons.set(item.id, node);
      return node;
    }),
  );
  if (initial) show(initial);
  return {
    bar,
    host,
    show,
    blocked: () => Boolean(cleanup?.blocked?.()),
    close: () => {
      cleanup?.();
      cleanup = undefined;
      current = undefined;
    },
  };
}

/** Who a server belongs to; `current` is the account's id. */
export function accountSelect(accounts, current) {
  return el(
    "select",
    {},
    el("option", { value: "", text: "Niemand", selected: !current }),
    accounts.map((account) =>
      el("option", {
        value: account.id,
        text: account.name,
        selected: account.id === current,
      }),
    ),
  );
}

// ---- Settings of a game

const rule = (rules, name) =>
  rules.find((entry) => entry.startsWith(`${name}:`))?.slice(name.length + 1);
/** Builds the fitting control from the rules the game defines for a setting. */
export function setting(variable, value = variable.value) {
  const { rules } = variable;
  const choices = rule(rules, "in")?.split(",");
  const required = rules.includes("required");
  let control;
  let read = () => control.value;
  if (choices) {
    const known = [...(required ? [] : [""]), ...choices];
    if (!known.includes(value)) known.unshift(value);
    control = el(
      "select",
      {},
      known.map((choice) =>
        el("option", {
          value: choice,
          text: choice || "Keine Angabe",
          selected: choice === value,
        }),
      ),
    );
  } else if (rules.includes("boolean")) {
    const { node, box } = check(
      variable.name,
      value === "1" || value === "true",
      { "data-key": variable.key },
      variable.description,
    );
    return { node, read: () => (box.checked ? "1" : "0") };
  } else {
    const whole = rules.includes("integer");
    const numeric = whole || rules.includes("numeric");
    const [low, high] = rule(rules, "between")?.split(",") ?? [
      rule(rules, "min"),
      rule(rules, "max"),
    ];
    control = input({
      type: numeric ? "number" : "text",
      value,
      required,
      ...(numeric
        ? { min: low, max: high, step: whole ? "1" : "any" }
        : { maxlength: high, spellcheck: "false" }),
    });
  }
  control.dataset.key = variable.key;
  return { node: field(variable.name, control, variable.description), read };
}

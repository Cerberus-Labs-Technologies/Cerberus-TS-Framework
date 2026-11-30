import { useEffect, useState } from "react";
import { MoonIcon, SunIcon } from "@radix-ui/react-icons";

type Theme = "system" | "light" | "dark";
const valid = (value: string | null | undefined): Theme =>
  value === "light" || value === "dark" ? value : "system";

export function ThemeSelect() {
  const [theme, setTheme] = useState<Theme>(() => valid(document.documentElement.dataset.themeChoice));
  useEffect(() => {
    const preference = matchMedia("(prefers-color-scheme: dark)");
    const apply = () => {
      const dark = theme === "dark" || theme === "system" && preference.matches;
      document.documentElement.classList.toggle("dark", dark);
      document.documentElement.dataset.themeChoice = theme;
      document.documentElement.style.colorScheme = dark ? "dark" : "light";
      document.querySelector('meta[name="theme-color"]')?.setAttribute("content", dark ? "#111722" : "#ffffff");
    };
    const changed = (event: StorageEvent) => {
      if (event.key === "cerberus-theme" || event.key === null) setTheme(valid(event.newValue));
    };
    apply();
    preference.addEventListener("change", apply);
    window.addEventListener("storage", changed);
    return () => { preference.removeEventListener("change", apply); window.removeEventListener("storage", changed); };
  }, [theme]);
  return <label className="theme-select">
    <span className="sr-only">Farbschema</span>
    <MoonIcon className="hidden dark:block" aria-hidden="true" />
    <SunIcon className="dark:hidden" aria-hidden="true" />
    <select aria-label="Farbschema" value={theme} onChange={event => {
      const choice = valid(event.target.value);
      try { localStorage.setItem("cerberus-theme", choice); } catch { /* Still usable without storage. */ }
      setTheme(choice);
    }}>
      <option value="system">System</option><option value="light">Hell</option><option value="dark">Dunkel</option>
    </select>
  </label>;
}

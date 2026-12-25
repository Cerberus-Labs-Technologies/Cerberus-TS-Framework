import { useState, type FormEvent } from "react";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { ThemeSelect } from "@/components/ThemeSelect";
import { Bands, Folder, Mark } from "@/components/Shell";
import { authRequest, type AuthStatus, type WebSession } from "@/lib/auth";

export function AuthPage({
  status,
  onSession,
  onToken,
  error: initialError,
  retry,
}: {
  status?: AuthStatus;
  onSession: (value: WebSession) => void;
  onToken: (value: string) => Promise<void>;
  error?: string;
  retry: () => void;
}) {
  const [mode, setMode] = useState<"login" | "register">("login");
  const [username, setUsername] = useState(""),
    [password, setPassword] = useState(""),
    [confirm, setConfirm] = useState(""),
    [code, setCode] = useState(""),
    [remember, setRemember] = useState(true),
    [token, setToken] = useState("");
  const [pending, setPending] = useState(false),
    [error, setError] = useState(""),
    [notice, setNotice] = useState("");
  const setup = !!status?.setupRequired;
  const registration = setup || mode === "register";
  async function submit(event: FormEvent) {
    event.preventDefault();
    setError("");
    setNotice("");
    if (registration && password !== confirm) {
      setError("Die Passwörter stimmen nicht überein.");
      return;
    }
    setPending(true);
    try {
      if (registration) {
        const result = await authRequest<{ pending: boolean; message: string }>(
          "/register",
          "POST",
          { username, password, ...(setup ? { setupCode: code } : {}) },
        );
        if (result.pending) {
          setNotice(result.message);
          setPassword("");
          setConfirm("");
          setMode("login");
          return;
        }
      }
      onSession(
        await authRequest<WebSession>("/login", "POST", {
          username,
          password,
          remember,
        }),
      );
    } catch (error) {
      setError(
        error instanceof Error ? error.message : "Anmeldung fehlgeschlagen.",
      );
    } finally {
      setPending(false);
    }
  }
  return (
    <div className="login-page">
      <Bands arriving />
      <a
        className="skip-link"
        href="#login"
        onClick={(event) => {
          event.preventDefault();
          document.getElementById("username")?.focus();
        }}
      >
        Zum Inhalt
      </a>
      <header className="login-topbar">
        <ThemeSelect />
      </header>
      <main id="login" className="login-main">
        <Folder tab={<Mark />} className="login-folder">
          <section aria-labelledby="sign-in-title">
            <h1 id="sign-in-title" className="login-title">
              {setup
                ? "Admin-Konto einrichten"
                : registration
                  ? "Konto registrieren"
                  : "Am Bot anmelden"}
            </h1>
            <p className="login-lead">
              {setup
                ? "Einmalig einrichten. Danach meldest du dich mit Benutzername und Passwort an."
                : registration
                  ? "Nach der Registrierung schaltet ein Administrator dein Konto frei."
                  : "Deine Sitzung bleibt beim Neuladen erhalten."}
            </p>
            {initialError && (
              <div className="inline-error mt-5" role="alert">
                {initialError}
                <Button variant="outline" onClick={retry}>
                  Erneut versuchen
                </Button>
              </div>
            )}
            <form className="mt-7" onSubmit={submit}>
              <fieldset
                disabled={pending || !status}
                className="auth-fieldset space-y-5"
              >
                <div className="space-y-2">
                  <Label htmlFor="username">Benutzername</Label>
                  <Input
                    id="username"
                    autoComplete="username"
                    required
                    minLength={3}
                    maxLength={32}
                    pattern="[A-Za-z0-9][A-Za-z0-9_.\-]{2,31}"
                    value={username}
                    onChange={(event) => setUsername(event.target.value)}
                    spellCheck={false}
                  />
                  {registration && (
                    <p className="admin-help">
                      3–32 Buchstaben, Ziffern, Punkt, _ oder −.
                    </p>
                  )}
                </div>
                <div className="space-y-2">
                  <Label htmlFor="password">Passwort</Label>
                  <Input
                    id="password"
                    type="password"
                    required
                    minLength={registration ? 12 : undefined}
                    maxLength={128}
                    autoComplete={
                      registration ? "new-password" : "current-password"
                    }
                    value={password}
                    onChange={(event) => setPassword(event.target.value)}
                  />
                  {registration && (
                    <p className="admin-help">
                      Mindestens 12 Zeichen. Passwortmanager und Einfügen sind
                      erlaubt.
                    </p>
                  )}
                </div>
                {registration && (
                  <div className="space-y-2">
                    <Label htmlFor="confirm-password">
                      Passwort wiederholen
                    </Label>
                    <Input
                      id="confirm-password"
                      type="password"
                      required
                      minLength={12}
                      maxLength={128}
                      autoComplete="new-password"
                      value={confirm}
                      onChange={(event) => setConfirm(event.target.value)}
                    />
                  </div>
                )}
                {setup && (
                  <div className="space-y-2">
                    <Label htmlFor="setup-code">Einrichtungscode</Label>
                    <Input
                      id="setup-code"
                      required
                      autoComplete="off"
                      autoCapitalize="none"
                      autoCorrect="off"
                      spellCheck={false}
                      value={code}
                      onChange={(event) => setCode(event.target.value)}
                    />
                    <p className="admin-help">
                      In der Pelikan-/Framework-Konsole einmalig{" "}
                      <code>web-setup</code> eingeben und die Ausgabe kopieren.
                      Der jeweils neueste Code gilt 15 Minuten, bis zum nächsten
                      Framework-Neustart. Die vollständige Ausgabezeile ist auch
                      erlaubt.
                    </p>
                  </div>
                )}
                {!registration && (
                  <label className="admin-check">
                    <input
                      type="checkbox"
                      checked={remember}
                      onChange={(event) => setRemember(event.target.checked)}
                    />
                    Angemeldet bleiben (30 Tage)
                  </label>
                )}
                <Button
                  size="lg"
                  className="w-full"
                  disabled={pending || !status}
                >
                  {pending
                    ? "Wird geprüft …"
                    : setup
                      ? "Admin-Konto erstellen"
                      : registration
                        ? "Registrieren"
                        : "Anmelden"}
                </Button>
              </fieldset>
              {error && (
                <p className="login-error" role="alert">
                  {error}
                </p>
              )}
              {notice && (
                <p className="admin-notice mt-4" role="status">
                  {notice}
                </p>
              )}
            </form>
            {!setup && status && (
              <Button
                disabled={pending}
                variant="link"
                className="mt-4 px-0"
                onClick={() => {
                  setMode(mode === "login" ? "register" : "login");
                  setError("");
                  setNotice("");
                  setPassword("");
                  setConfirm("");
                }}
              >
                {registration
                  ? "Zur Anmeldung"
                  : "Noch kein Konto? Registrieren"}
              </Button>
            )}
            <details className="auth-legacy">
              <summary>Bestehenden API-Token verwenden</summary>
              <form
                className="mt-4 space-y-3"
                onSubmit={async (event) => {
                  event.preventDefault();
                  setPending(true);
                  setError("");
                  try {
                    await onToken(token.trim());
                  } catch (error) {
                    setError(
                      error instanceof Error
                        ? error.message
                        : "Anmeldung fehlgeschlagen.",
                    );
                  } finally {
                    setPending(false);
                  }
                }}
              >
                <Label htmlFor="access-token">Zugriffstoken</Label>
                <Input
                  id="access-token"
                  type="password"
                  autoComplete="off"
                  required
                  value={token}
                  onChange={(event) => setToken(event.target.value)}
                />
                <Button disabled={pending} variant="outline" className="w-full">
                  Mit Token anmelden
                </Button>
                <p className="admin-help">
                  Für bestehende Zugänge. Diese Anmeldung wird nicht dauerhaft
                  gespeichert.
                </p>
              </form>
            </details>
          </section>
        </Folder>
      </main>
    </div>
  );
}

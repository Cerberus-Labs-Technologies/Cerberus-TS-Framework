import { useEffect, useState, type FormEvent } from "react";
import {
  authRequest,
  roleName,
  type WebSession,
  type WebUser,
} from "@/lib/auth";
import { ApiError } from "@/lib/api";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";

export function WebAccountsPage({
  session,
  onSession,
  onExpired,
}: {
  session: WebSession;
  onSession: (value: WebSession) => void;
  onExpired: () => void;
}) {
  const [users, setUsers] = useState<WebUser[]>([]),
    [error, setError] = useState(""),
    [notice, setNotice] = useState(""),
    [busy, setBusy] = useState(false);
  const [current, setCurrent] = useState(""),
    [password, setPassword] = useState(""),
    [confirm, setConfirm] = useState("");
  const admin = session.user.role === "ADMIN";
  async function refresh() {
    if (admin) setUsers(await authRequest<WebUser[]>("/users"));
  }
  useEffect(() => {
    let disposed = false;
    if (admin)
      authRequest<WebUser[]>("/users")
        .then((value) => {
          if (!disposed) setUsers(value);
        })
        .catch((error) => {
          if (!disposed) setError(error.message);
        });
    return () => {
      disposed = true;
    };
  }, [admin]);
  async function change(action: () => Promise<void>) {
    setBusy(true);
    setError("");
    setNotice("");
    try {
      await action();
    } catch (error) {
      if (error instanceof ApiError && error.status === 401) onExpired();
      else
        setError(
          error instanceof Error ? error.message : "Aktion fehlgeschlagen.",
        );
    } finally {
      setBusy(false);
    }
  }
  async function passwordChange(event: FormEvent) {
    event.preventDefault();
    if (password !== confirm) {
      setError("Die Passwörter stimmen nicht überein.");
      return;
    }
    await change(async () => {
      const next = await authRequest<WebSession>(
        "/password",
        "POST",
        { currentPassword: current, newPassword: password },
        session.csrfToken,
      );
      onSession(next);
      setCurrent("");
      setPassword("");
      setConfirm("");
      setNotice("Passwort geändert. Alle anderen Sitzungen wurden abgemeldet.");
    });
  }
  return (
    <div className="admin-page">
      {error && (
        <div className="inline-error" role="alert">
          {error}
        </div>
      )}
      {notice && (
        <p className="admin-notice" role="status">
          {notice}
        </p>
      )}
      <section className="panel account-panel">
        <div className="panel-heading">
          <h2>Mein Konto</h2>
          <span className="text-sm text-muted-foreground">
            {session.user.username}, {roleName(session.user.role)}
          </span>
        </div>
        <form onSubmit={passwordChange} className="admin-body">
          <fieldset disabled={busy} className="auth-fieldset admin-form">
            <legend>Passwort ändern</legend>
            <div className="admin-field">
              <Label htmlFor="old-password">Aktuelles Passwort</Label>
              <Input
                id="old-password"
                type="password"
                autoComplete="current-password"
                maxLength={128}
                required
                value={current}
                onChange={(event) => setCurrent(event.target.value)}
              />
            </div>
            <div className="admin-two">
              <div className="admin-field">
                <Label htmlFor="new-password">Neues Passwort</Label>
                <Input
                  id="new-password"
                  type="password"
                  autoComplete="new-password"
                  minLength={12}
                  maxLength={128}
                  required
                  value={password}
                  onChange={(event) => setPassword(event.target.value)}
                />
              </div>
              <div className="admin-field">
                <Label htmlFor="repeat-password">
                  Neues Passwort wiederholen
                </Label>
                <Input
                  id="repeat-password"
                  type="password"
                  autoComplete="new-password"
                  minLength={12}
                  maxLength={128}
                  required
                  value={confirm}
                  onChange={(event) => setConfirm(event.target.value)}
                />
              </div>
            </div>
            <p className="admin-help">
              Mindestens 12 Zeichen. Eine Änderung meldet alle anderen Geräte
              ab.
            </p>
            <Button type="submit" className="justify-self-start">
              Passwort ändern
            </Button>
          </fieldset>
        </form>
      </section>
      {admin && (
        <section className="panel account-panel">
          <div className="panel-heading">
            <h2>Web-Benutzer</h2>
            <span className="text-sm text-muted-foreground">
              {users.filter((user) => user.status === "PENDING").length} warten
              auf Freigabe
            </span>
          </div>
          <p className="admin-help accounts-intro">
            Neue Registrierungen müssen freigegeben werden. „Musiksteuerung“
            darf Audio-/Videobots bedienen, „Lesen“ nur Daten ansehen.
            „Gameserver“ sieht nur die Gameserver-Seite; wie viele Server ein
            Konto erstellen darf, steht dort unter „Berechtigte“. Nur
            Administratoren verwalten Server, Plugins und Benutzer.
            Rechteänderungen beenden bestehende Sitzungen des betroffenen
            Kontos.
          </p>
          <div className="accounts-list">
            {users.map((user) => (
              <AccountRow
                key={user.id + user.role + user.status}
                user={user}
                busy={busy}
                save={(role, status) =>
                  change(async () => {
                    await authRequest(
                      "/users/" + encodeURIComponent(user.id),
                      "PUT",
                      { role, status },
                      session.csrfToken,
                    );
                    if (
                      user.id === session.user.id &&
                      (role !== user.role || status !== user.status)
                    ) {
                      onExpired();
                      return;
                    }
                    await refresh();
                    setNotice("Benutzer gespeichert.");
                  })
                }
                remove={() =>
                  change(async () => {
                    await authRequest(
                      "/users/" + encodeURIComponent(user.id),
                      "DELETE",
                      undefined,
                      session.csrfToken,
                    );
                    if (user.id === session.user.id) {
                      onExpired();
                      return;
                    }
                    await refresh();
                    setNotice("Benutzer gelöscht.");
                  })
                }
              />
            ))}
          </div>
        </section>
      )}
    </div>
  );
}
function AccountRow({
  user,
  busy,
  save,
  remove,
}: {
  user: WebUser;
  busy: boolean;
  save: (role: WebUser["role"], status: WebUser["status"]) => Promise<void>;
  remove: () => Promise<void>;
}) {
  const [role, setRole] = useState(user.role),
    [status, setStatus] = useState(user.status),
    [confirm, setConfirm] = useState(false);
  return (
    <article className="account-row" aria-label={"Benutzer " + user.username}>
      <form
        className="account-form"
        onSubmit={(event) => {
          event.preventDefault();
          void save(role, status);
        }}
      >
        <strong>{user.username}</strong>
        <label className="admin-field">
          Rolle
          <select
            aria-label={"Rolle für " + user.username}
            value={role}
            disabled={busy}
            onChange={(event) => setRole(event.target.value as WebUser["role"])}
          >
            <option value="VIEWER">Lesen</option>
            <option value="MUSIC">Musiksteuerung</option>
            <option value="GAMESERVER">Gameserver</option>
            <option value="ADMIN">Administrator</option>
          </select>
        </label>
        <label className="admin-field">
          Status
          <select
            aria-label={"Status für " + user.username}
            value={status}
            disabled={busy}
            onChange={(event) =>
              setStatus(event.target.value as WebUser["status"])
            }
          >
            <option value="PENDING">Wartet auf Freigabe</option>
            <option value="ACTIVE">Aktiv</option>
            <option value="DISABLED">Deaktiviert</option>
          </select>
        </label>
        <Button disabled={busy} variant="outline">
          Speichern
        </Button>
        <Button
          disabled={busy}
          type="button"
          variant="ghost"
          onClick={() => setConfirm(!confirm)}
        >
          Löschen
        </Button>
      </form>
      {confirm && (
        <div className="plugin-delete-confirm">
          <p>
            Benutzer „{user.username}“ und alle zugehörigen Sitzungen löschen?
          </p>
          <div className="admin-actions mt-3">
            <Button
              disabled={busy}
              variant="destructive"
              onClick={() => void remove()}
            >
              Endgültig löschen
            </Button>
            <Button
              disabled={busy}
              variant="outline"
              onClick={() => setConfirm(false)}
            >
              Abbrechen
            </Button>
          </div>
        </div>
      )}
    </article>
  );
}

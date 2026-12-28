import { ApiError } from "./api";
export type WebUser = {
  id: string;
  username: string;
  role: "ADMIN" | "MUSIC" | "GAMESERVER" | "VIEWER";
  status: "ACTIVE" | "PENDING" | "DISABLED";
  createdAt: number;
};
export type WebSession = {
  user: WebUser;
  csrfToken: string;
  expiresAt: number;
};
export type AuthStatus = { setupRequired: boolean; registration: boolean };
export const roleName = (role: WebUser["role"]) =>
  ({
    ADMIN: "Administrator",
    MUSIC: "Musiksteuerung",
    GAMESERVER: "Gameserver",
    VIEWER: "Lesen",
  })[role];
export async function authRequest<T>(
  path: string,
  method = "GET",
  body?: unknown,
  csrfToken?: string,
): Promise<T> {
  const response = await fetch("/api/auth" + path, {
    method,
    credentials: "same-origin",
    cache: "no-store",
    headers: {
      "X-Cerberus-Client": "web",
      ...(body === undefined ? {} : { "Content-Type": "application/json" }),
      ...(csrfToken ? { "X-CSRF-Token": csrfToken } : {}),
    },
    ...(body === undefined ? {} : { body: JSON.stringify(body) }),
  }).catch(() => {
    throw new ApiError(
      0,
      "Der Bot ist nicht erreichbar. Prüfe die Verbindung.",
    );
  });
  if (!response.ok) {
    const value = await response.json().catch(() => null);
    throw new ApiError(
      response.status,
      value?.error || "Anfrage fehlgeschlagen.",
    );
  }
  return response.status === 204 ? (undefined as T) : response.json();
}

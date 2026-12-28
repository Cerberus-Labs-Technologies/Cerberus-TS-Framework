import { useCallback, useEffect, useState } from "react"

export class ApiError extends Error {
  constructor(public readonly status: number, message: string) { super(message) }
}
export type UploadOptions = { signal?: AbortSignal; onProgress?: (sent: number, total: number) => void }
export type Api = {
  request<T>(path: string, options?: RequestInit): Promise<T>
  /** Sends a file as it is. Only this way the browser reports how far it got. */
  upload<T>(path: string, file: Blob, options?: UploadOptions): Promise<T>
}
const unreachable = "Der Bot ist nicht erreichbar. Prüfe die Verbindung."
export function createApi(auth: string | {csrfToken: string}): Api {
  function failed(status: number, message?: string) {
    if (status === 401 && typeof auth !== "string") window.dispatchEvent(new Event("cerberus-session-expired"))
    return new ApiError(status, status === 401 ? (typeof auth === "string" ? "Dein Token ist ungültig, abgelaufen oder für diese Aktion nicht berechtigt." : "Deine Sitzung ist abgelaufen. Bitte erneut anmelden.") : message ?? `Anfrage fehlgeschlagen (${status}).`)
  }
  return {
    upload<T>(path: string, file: Blob, { signal, onProgress }: UploadOptions = {}): Promise<T> {
      if (!path.startsWith("/api/") || path.includes("..")) return Promise.reject(new Error("Ungültiger API-Pfad"))
      return new Promise<T>((resolve, reject) => {
        const request = new XMLHttpRequest()
        const cancelled = () => reject(new DOMException("Abgebrochen", "AbortError"))
        if (signal?.aborted) return cancelled()
        const stop = () => request.abort()
        signal?.addEventListener("abort", stop, { once: true })
        request.open("POST", path)
        request.setRequestHeader("Content-Type", "application/octet-stream")
        if (typeof auth === "string") request.setRequestHeader("Authorization", `Bearer ${auth}`)
        else request.setRequestHeader("X-CSRF-Token", auth.csrfToken)
        request.upload.onprogress = event => onProgress?.(event.loaded, file.size)
        request.onabort = cancelled
        request.onerror = () => reject(new ApiError(0, unreachable))
        request.onload = () => {
          let value: { error?: string } | undefined
          try { value = request.responseText ? JSON.parse(request.responseText) : undefined } catch { /* not JSON */ }
          if (request.status >= 200 && request.status < 300) resolve(value as T)
          else reject(failed(request.status, value?.error))
        }
        request.onloadend = () => signal?.removeEventListener("abort", stop)
        request.send(file)
      })
    },
    async request<T>(path: string, options: RequestInit = {}): Promise<T> {
      if (!path.startsWith("/api/") || path.includes("..")) throw new Error("Ungültiger API-Pfad")
      const headers = new Headers(options.headers)
      if (typeof auth === "string") headers.set("Authorization", `Bearer ${auth}`)
      else if ((options.method || "GET") !== "GET") headers.set("X-CSRF-Token", auth.csrfToken)
      if (options.body && !headers.has("Content-Type")) headers.set("Content-Type", "application/json")
      let response: Response
      try { response = await fetch(path, { ...options, headers, credentials: typeof auth === "string" ? "omit" : "same-origin", cache: "no-store" }) }
      catch (error) {
        if (error instanceof DOMException && error.name === "AbortError") throw error
        throw new ApiError(0, unreachable)
      }
      if (!response.ok) {
        const value = await response.json().catch(() => null)
        throw failed(response.status, value?.error)
      }
      return response.status === 204 ? undefined as T : await response.json() as T
    },
  }
}
/** Without a path nothing is requested. */
export function useResource<T>(api: Api, path: string | undefined, refresh: number, interval = 6000) {
  const [data, setData] = useState<T>()
  const [error, setError] = useState<string>()
  const [loading, setLoading] = useState(true)
  const [updated, setUpdated] = useState<Date>()
  const [retry, setRetry] = useState(0)
  useEffect(() => {
    if (!path) return
    const address = path
    let disposed = false
    let timer: ReturnType<typeof setTimeout>
    const abort = new AbortController()
    async function load() {
      if (disposed) return
      setLoading(true)
      try {
        const result = await api.request<T>(address, { signal: abort.signal })
        if (!disposed) { setData(result); setError(undefined); setUpdated(new Date()) }
      } catch (error) {
        if (!disposed && !(error instanceof DOMException && error.name === "AbortError")) setError(error instanceof Error ? error.message : "Daten konnten nicht geladen werden.")
      } finally {
        if (!disposed) { setLoading(false); timer = setTimeout(load, interval) }
      }
    }
    void load()
    return () => { disposed = true; clearTimeout(timer); abort.abort() }
  }, [api, path, refresh, retry, interval])
  return { data, error, loading: Boolean(path) && loading, updated, retry: useCallback(() => setRetry(value => value + 1), []) }
}

export type Status = {
  state: string; connected: boolean; serverId: number; serverName: string | null; version: string | null
  maxClients: number | null; onlineClients: number | null; queryClients: number | null
}
export type Client = { id: number; channelId: number; databaseId: number | null; uniqueId: string | null; nickname: string; serverGroups: number[] }
export type Channel = { id: number; parentId: number; name: string; order: number | null; clients: number | null }
export type Ban = { id: number; uniqueId: string | null; ip: string | null; name: string | null; myTeamSpeakId: string | null; nickname: string | null; reason: string; invoker: string | null; createdAt: number | null; seconds: number }
export type AuditEntry = { time: number; actor: string; action: string; detail: string | null; confirmed: boolean }
export type BotRight = { name: string; value: number }
export type BotCommand = { name: string; description: string; permission: string | null; minimum: number }
export type BotPerson = { uniqueId: string; nickname: string | null; fixed: boolean; permissions: BotRight[]; groups: string[] }
export type BotGroup = { id: string; permissions: BotRight[]; parents: string[]; serverGroup: number | null; members: string[] }
export type BotPermissions = { prefix: string; commands: BotCommand[]; people: BotPerson[]; groups: BotGroup[] }
/** `groups` leads from a group of the person to the one that holds `entry`; empty for an entry of their own. */
export type BotAccess = {
  nickname: string | null; complete: boolean; groups: { id: string; direct: boolean }[]
  commands: { name: string; allowed: boolean; value: number | null; entry: string | null; groups: string[] }[]
}
export type Plugin = {
  id: string; name: string; version: string; description: string; authors: string[]
  filename: string; enabled: boolean; loaded: boolean; state: string
  dependencies: string[]; requiredBy: string[]; bundled: boolean; restartRequired: boolean; error: string | null
}
export type PluginPage = { plugin: string; pluginName: string; id: string; title: string; description: string; module: string; stylesheet: string | null; order: number }
export type MusicBot = { id: string; connected: boolean; clientId: number; current: string | null; queued: string[]; paused: boolean; volume: number; error: string | null; metadata: { title: string; artist?: string; station?: string } | null; phase: string }

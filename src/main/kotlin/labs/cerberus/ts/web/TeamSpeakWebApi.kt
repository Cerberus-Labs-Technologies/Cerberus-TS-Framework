package labs.cerberus.ts.web

import labs.cerberus.ts.query.*
import labs.cerberus.ts.rest.RestException
import labs.cerberus.ts.teamspeak.TeamSpeakServer

/** Shared by the web APIs that act on the server: readable errors instead of bare Query codes. */
abstract class TeamSpeakWebApi internal constructor(protected val server: TeamSpeakServer) {
    protected fun positive(id: Int) { if (id <= 0) throw RestException(400, "Eine positive ID ist erforderlich.") }
    protected fun <T> query(action: () -> T): T {
        if (!server.isConnected) throw RestException(503, "Die TeamSpeak-Verbindung ist unterbrochen.")
        try { return action() }
        catch (e: QueryException) {
            if (e.error.id in 0xA00..0xAFF) throw RestException(403, "Dem Query-Bot fehlen TeamSpeak-Rechte (Code ${e.error.id}).")
            throw RestException(409, "TeamSpeak hat den Vorgang abgelehnt (Code ${e.error.id}: ${e.error.message.take(120)}).")
        } catch (_: QueryDisconnectedException) { throw RestException(503, "Die TeamSpeak-Verbindung ist unterbrochen.") }
    }
    protected fun run(name: String, params: Map<String, String> = emptyMap(), options: Set<String> = emptySet()) =
        server.execute(QueryCommand(name, params, options, scope = if (name == "permissionlist") QueryScope.INSTANCE else QueryScope.VIRTUAL_SERVER)).checked()
    protected fun rows(name: String, params: Map<String, String> = emptyMap(), options: Set<String> = emptySet()): List<QueryRow> =
        try { run(name, params, options).rows } catch (e: QueryException) { if (e.error.id == 1281) emptyList() else throw e }
}

package app.zxtune.fs.provider

import android.net.Uri
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

internal class SearchSessions(
    private val scope: CoroutineScope,
    private val onChanged: (String) -> Unit = {},
    private val search: suspend (Key, (Schema.Content.File) -> Unit) -> Unit,
) {
    data class Key(val directory: Uri, val query: String)
    data class Lease(val client: String, val sessionId: String, val attachmentId: String)

    sealed interface Status {
        data object Running : Status
        data object Complete : Status
        data class Failed(val message: String?) : Status
    }

    data class Page(val offset: Int, val hits: List<Schema.Content.File>, val status: Status) {
        val nextOffset get() = offset + hits.size
    }

    private class Session(val key: Key, val id: String) {
        val hits = ArrayList<Schema.Content.File>()
        var status: Status = Status.Running
        var clients = 0
        lateinit var worker: Job
    }

    private val lock = Any()
    private val sessions = HashMap<Key, Session>()
    private data class Client(val lease: Lease, val session: Session, val unlink: () -> Unit)

    private val clients = HashMap<String, Client>()
    private var closed = false

    fun attach(
        client: String,
        key: Key,
        attempt: String = UUID.randomUUID().toString(),
        link: (Lease) -> (() -> Unit) = { {} },
    ): Lease {
        val (lease, session, retired) = synchronized(lock) {
            check(!closed)
            val existing = sessions[key]?.takeUnless { it.status is Status.Failed }
            val id = existing?.id ?: UUID.randomUUID().toString()
            val lease = Lease(client, id, attempt)
            val unlink = link(lease)
            val session = existing ?: Session(key, id).also { created ->
                created.worker = scope.launch(start = CoroutineStart.LAZY) { run(created) }
                sessions[key] = created
            }
            ++session.clients
            val retired = clients.put(client, Client(lease, session, unlink))?.let(::drop)
            Triple(lease, session, retired)
        }
        retired?.invoke()
        session.worker.start()
        return lease
    }

    fun detach(lease: Lease) = detach(lease.client, lease.attachmentId, lease.sessionId)

    fun detach(client: String, attempt: String, sessionId: String? = null) {
        val retired = synchronized(lock) {
            val current = clients[client] ?: return
            if (current.lease.attachmentId != attempt ||
                sessionId != null && current.lease.sessionId != sessionId) {
                return
            }
            clients.remove(client)
            drop(current)
        }
        retired()
    }

    fun close() {
        val retired = synchronized(lock) {
            closed = true
            clients.values.map(::drop).also { clients.clear() }
        }
        retired.forEach { it() }
    }

    fun read(lease: Lease, offset: Int, limit: Int): Page? = synchronized(lock) {
        clients[lease.client]?.takeIf { it.lease == lease }?.session
            ?.takeIf { offset in 0..it.hits.size }?.page(offset, limit)
    }

    private fun Session.page(offset: Int, limit: Int): Page {
        require(offset in 0..hits.size && limit in 1..MAX_PAGE_SIZE)
        val count = minOf(limit, hits.size - offset)
        return Page(offset, hits.subList(offset, offset + count).toList(), status)
    }

    private fun drop(client: Client): () -> Unit {
        val session = client.session
        val worker = if (--session.clients == 0) {
            if (sessions[session.key] === session) sessions.remove(session.key)
            session.worker
        } else {
            null
        }
        return {
            worker?.cancel()
            client.unlink()
        }
    }

    private suspend fun run(session: Session) {
        val status = try {
            search(session.key) { hit ->
                val appended = synchronized(lock) {
                    if (sessions[session.key] === session && session.status == Status.Running) {
                        session.hits.add(hit)
                        true
                    } else {
                        false
                    }
                }
                if (appended) onChanged(session.id)
            }
            Status.Complete
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
            Status.Failed(e.message)
        } catch (e: Exception) {
            Status.Failed(e.message)
        }
        val finished = synchronized(lock) {
            if (sessions[session.key] === session) {
                session.status = status
                true
            } else {
                false
            }
        }
        if (finished) onChanged(session.id)
    }

    companion object {
        const val MAX_PAGE_SIZE = 128
    }
}

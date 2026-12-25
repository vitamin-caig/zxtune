package app.zxtune.fs.provider

import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.IBinder
import app.zxtune.rpc.ParcelableBinder
import java.io.Closeable

internal class SearchSessionPort(private val sessions: SearchSessions) : Closeable {
    fun call(method: String, args: Bundle?): Bundle? = when (method) {
        ATTACH -> attach(requireNotNull(args))

        DETACH -> {
            requireNotNull(args)
            sessions.detach(
                requireNotNull(args.getString(CLIENT)),
                requireNotNull(args.getString(ATTACHMENT))
            )
            Bundle()
        }

        else -> null
    }

    private fun attach(args: Bundle): Bundle {
        @Suppress("DEPRECATION")
        val owner = requireNotNull(ParcelableBinder.deserialize(args.getParcelable(OWNER)))
        val client = requireNotNull(args.getString(CLIENT))
        val attempt = requireNotNull(args.getString(ATTACHMENT))
        val key = SearchSessions.Key(
            Uri.parse(requireNotNull(args.getString(DIRECTORY))),
            requireNotNull(args.getString(QUERY)),
        )
        val lease = sessions.attach(client, key, attempt) { attached ->
            val death = IBinder.DeathRecipient { sessions.detach(attached) }
            owner.linkToDeath(death, 0)
            val unlink = { owner.unlink(death) }
            unlink
        }
        return Bundle().apply {
            putString(CLIENT, client)
            putString(SESSION, lease.sessionId)
            putString(ATTACHMENT, lease.attachmentId)
        }
    }

    fun read(uri: Uri): MatrixCursor? {
        val lease = SearchSessions.Lease(
            requireNotNull(uri.getQueryParameter(CLIENT)),
            requireNotNull(uri.pathSegments.getOrNull(1)),
            requireNotNull(uri.getQueryParameter(ATTACHMENT)),
        )
        val offset = requireNotNull(uri.getQueryParameter(OFFSET)).toInt()
        val page = sessions.read(lease, offset, SearchSessions.MAX_PAGE_SIZE) ?: return null
        val metadata = Bundle().apply {
            when (val status = page.status) {
                SearchSessions.Status.Running -> putBoolean(RUNNING, true)

                SearchSessions.Status.Complete -> Unit

                is SearchSessions.Status.Failed -> {
                    putString(ERROR, status.message ?: "Search failed")
                }
            }
        }
        return object : MatrixCursor(Schema.Content.COLUMNS, page.hits.size) {
            override fun getExtras() = metadata
        }.apply {
            page.hits.forEach { addRow(it.serialize()) }
        }
    }

    override fun close() = sessions.close()

    private fun IBinder.unlink(death: IBinder.DeathRecipient) {
        // A death callback may have already been delivered.
        try {
            unlinkToDeath(death, 0)
        } catch (_: NoSuchElementException) {
        }
    }

    companion object {
        const val ATTACH = "attachSearch"
        const val DETACH = "detachSearch"
        const val CLIENT = "client"
        const val OWNER = "owner"
        const val DIRECTORY = "directory"
        const val QUERY = "query"
        const val SESSION = "session"
        const val ATTACHMENT = "attachment"
        const val OFFSET = "offset"
        const val RUNNING = "running"
        const val ERROR = "error"

        fun Bundle.lease() = SearchSessions.Lease(
            requireNotNull(getString(CLIENT)),
            requireNotNull(getString(SESSION)),
            requireNotNull(getString(ATTACHMENT))
        )
    }
}

/**
 * @file
 * @brief VFS provider query helper
 * @author vitamin.caig@gmail.com
 */
package app.zxtune.fs.provider

import android.content.ContentResolver
import android.content.UriMatcher
import android.net.Uri
import androidx.core.net.toUri
import app.zxtune.BuildConfig

/*
 * ${path} is full data uri (including subpath in fragment) stored as string
 *
 * content://app.zxtune.vfs/resolve/${path} - resolve the target and its parents, target first
 * content://app.zxtune.vfs/listing/${path} - get directory content by full path
 * content://app.zxtune.vfs/search/${path}?query=${query} - start search
 * content://app.zxtune.vfs/file/${path}?size=${size} - get information/content of track file
 * content://app.zxtune.vfs/notification/${path} - get path-related notification
 */
internal class Query private constructor(val providerUri: Uri, val type: Type?) {
    enum class Type(val path: String, val mime: String) {
        RESOLVE("resolve", MIME_ITEMS_SET),

        LISTING("listing", MIME_ITEMS_SET),

        SEARCH("search", MIME_ITEMS_SET),

        FILE("file", MIME_ITEM),

        NOTIFICATION("notification", MIME_NOTIFICATION),
    }

    val path: Uri
        get() {
            require(type != null) { "Wrong URI: $providerUri" }
            return providerUri.pathSegments.getOrNull(1)?.toUri() ?: Uri.EMPTY
        }

    val searchQuery: String
        get() = providerUri.takeIf { type == Type.SEARCH }?.getQueryParameter(QUERY_PARAM)
            ?: throw IllegalArgumentException("Wrong search URI: $providerUri")

    val fileSize: Long
        get() = providerUri.takeIf { type == Type.FILE }?.getQueryParameter(SIZE_PARAM)
            ?.toLongOrNull() ?: throw IllegalArgumentException("Wrong file URI: $providerUri")

    fun withClientId(id: String) =
        Query(providerUri.buildUpon().appendQueryParameter("clientId", id).build(), type)

    companion object {
        private const val AUTHORITY = "${BuildConfig.APPLICATION_ID}.vfs"
        private const val QUERY_PARAM = "query"
        private const val SIZE_PARAM = "size"
        private const val ITEM_SUBTYPE = "vnd.$AUTHORITY.item"
        private const val NOTIFICATION_SUBTYPE = "vnd.$AUTHORITY.notification"
        private const val MIME_ITEM = "${ContentResolver.CURSOR_ITEM_BASE_TYPE}/$ITEM_SUBTYPE"
        private const val MIME_ITEMS_SET = "${ContentResolver.CURSOR_DIR_BASE_TYPE}/$ITEM_SUBTYPE"
        private const val MIME_NOTIFICATION =
            "${ContentResolver.CURSOR_ITEM_BASE_TYPE}/$NOTIFICATION_SUBTYPE"
        private val uriTemplate = UriMatcher(UriMatcher.NO_MATCH).apply {
            Type.entries.forEach {
                addURI(AUTHORITY, it.path, it.ordinal)
                addURI(AUTHORITY, "${it.path}/*", it.ordinal)
            }
        }

        fun parse(uri: Uri) = Query(uri, Type.entries.getOrNull(uriTemplate.match(uri)))

        fun forResolve(uri: Uri) = build(Type.RESOLVE, uri)

        fun forListing(uri: Uri) = build(Type.LISTING, uri)

        fun forSearch(uri: Uri, query: String) = build(Type.SEARCH, uri) {
            appendQueryParameter(QUERY_PARAM, query)
        }

        private fun build(type: Type, uri: Uri, params: Uri.Builder.() -> Unit = {}) =
            Query(makeUri(type, uri).apply(params).build(), type)

        fun fileUriFor(uri: Uri, size: Long): Uri =
            makeUri(Type.FILE, uri).appendQueryParameter(SIZE_PARAM, size.toString()).build()

        fun notificationUriFor(uri: Uri): Uri = makeUri(Type.NOTIFICATION, uri).build()

        private fun makeUri(type: Type, uri: Uri) =
            Uri.Builder().scheme(ContentResolver.SCHEME_CONTENT).authority(AUTHORITY)
                .encodedPath(type.path).appendPath(uri.toString())
    }
}

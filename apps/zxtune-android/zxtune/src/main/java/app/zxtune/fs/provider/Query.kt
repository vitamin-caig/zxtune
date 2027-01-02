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
 * content://app.zxtune.vfs/resolve/${path}?browse=1 - resolve only what the browser needs
 * content://app.zxtune.vfs/listing/${path} - get directory content by full path
 * Resolve and listing accept ?result=1 for content without progress notifications.
 * content://app.zxtune.vfs/feed/${path} - VfsExtensions.FEED values
 * content://app.zxtune.vfs/search/${path}?query=${query} - start search
 * content://app.zxtune.vfs/file/${path}?size=${size} - get information/content of track file
 * content://app.zxtune.vfs/notification/${path} - get path-related notification
 */
internal object Query {
    enum class Type(val path: String, val mime: String) {
        RESOLVE("resolve", MIME_ITEMS_SET),

        LISTING("listing", MIME_ITEMS_SET),

        FEED("feed", MIME_ITEMS_SET),

        SEARCH("search", MIME_ITEMS_SET),

        FILE("file", MIME_ITEM),

        NOTIFICATION("notification", MIME_NOTIFICATION),
    }

    private const val AUTHORITY = "${BuildConfig.APPLICATION_ID}.vfs"
    private const val QUERY_PARAM = "query"
    private const val BROWSE_PARAM = "browse"
    private const val CLIENT_ID_PARAM = "clientId"
    private const val RESULT_PARAM = "result"
    private const val INDEX_PARAM = "index"
    private const val SIZE_PARAM = "size"
    private const val ITEM_SUBTYPE = "vnd.$AUTHORITY.item"
    private const val NOTIFICATION_SUBTYPE = "vnd.$AUTHORITY.notification"
    private const val MIME_ITEM = "${ContentResolver.CURSOR_ITEM_BASE_TYPE}/$ITEM_SUBTYPE"
    private const val MIME_ITEMS_SET = "${ContentResolver.CURSOR_DIR_BASE_TYPE}/$ITEM_SUBTYPE"
    private const val MIME_NOTIFICATION =
        "${ContentResolver.CURSOR_ITEM_BASE_TYPE}/$NOTIFICATION_SUBTYPE"
    private val uriTemplate = UriMatcher(UriMatcher.NO_MATCH).apply {
        Type.entries.forEach {
            // Empty path for empty root url
            addURI(AUTHORITY, it.path, it.ordinal)
            addURI(AUTHORITY, "${it.path}/*", it.ordinal)
        }
    }

    fun getUriType(uri: Uri) = Type.entries.getOrNull(uriTemplate.match(uri))

    fun getPathFrom(uri: Uri): Uri = when (getUriType(uri)) {
        Type.RESOLVE, Type.LISTING, Type.FEED, Type.SEARCH, Type.FILE, Type.NOTIFICATION ->
            uri.pathSegments.getOrNull(1)?.toUri() ?: Uri.EMPTY

        else -> throw IllegalArgumentException("Wrong URI: $uri")
    }

    fun getQueryFrom(uri: Uri) =
        uri.takeIf { getUriType(uri) == Type.SEARCH }?.getQueryParameter(QUERY_PARAM)
            ?: throw IllegalArgumentException("Wrong search URI: $uri")

    fun getSizeFrom(uri: Uri) =
        uri.takeIf { getUriType(uri) == Type.FILE }?.getQueryParameter(SIZE_PARAM)?.toLongOrNull()
            ?: throw IllegalArgumentException("Wrong file URI: $uri")

    fun resolveUriFor(uri: Uri) = makeSimpleUri(Type.RESOLVE, uri)

    fun browseUriFor(uri: Uri): Uri =
        makeUri(Type.RESOLVE, uri).appendQueryParameter(BROWSE_PARAM, "1").build()

    fun isBrowse(uri: Uri) = uri.getQueryParameter(BROWSE_PARAM) == "1"

    fun withClientId(uri: Uri, clientId: String): Uri =
        uri.buildUpon().appendQueryParameter(CLIENT_ID_PARAM, clientId).build()

    fun resultOnly(uri: Uri): Uri = uri.buildUpon().appendQueryParameter(RESULT_PARAM, "1").build()

    fun isResultOnly(uri: Uri) = uri.getQueryParameter(RESULT_PARAM) == "1"

    fun withoutIndexing(uri: Uri): Uri =
        uri.buildUpon().appendQueryParameter(INDEX_PARAM, "0").build()

    fun allowsIndexing(uri: Uri) = uri.getQueryParameter(INDEX_PARAM) != "0"

    fun listingUriFor(uri: Uri) = makeSimpleUri(Type.LISTING, uri)

    // Separate from listing progress notifications, which share the query's path.
    // TODO: Publish this URI when a VFS folder listing changes.
    fun listingChangesUriFor(uri: Uri): Uri = makeUri("listing-changes", uri).build()

    fun feedUriFor(uri: Uri) = makeSimpleUri(Type.FEED, uri)

    fun searchUriFor(uri: Uri, query: String): Uri =
        makeUri(Type.SEARCH, uri).appendQueryParameter(QUERY_PARAM, query).build()

    fun searchSessionUri(id: String): Uri = makeUri("search-session", Uri.EMPTY)
        .encodedPath("search-session/$id").build()

    fun isSearchSession(uri: Uri) = uri.authority == AUTHORITY &&
        uri.pathSegments.firstOrNull() == "search-session"

    fun fileUriFor(uri: Uri, size: Long): Uri =
        makeUri(Type.FILE, uri).appendQueryParameter(SIZE_PARAM, size.toString()).build()

    fun notificationUriFor(uri: Uri) = makeSimpleUri(Type.NOTIFICATION, uri)

    private fun makeUri(type: Type, uri: Uri) = makeUri(type.path, uri)

    private fun makeUri(path: String, uri: Uri) =
        Uri.Builder().scheme(ContentResolver.SCHEME_CONTENT).authority(AUTHORITY)
            .encodedPath(path).appendPath(uri.toString())

    private fun makeSimpleUri(type: Type, uri: Uri): Uri = makeUri(type, uri).build()
}

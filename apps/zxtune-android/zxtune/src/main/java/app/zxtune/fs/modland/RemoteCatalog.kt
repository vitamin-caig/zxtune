/**
 * @file
 * @brief Remote implementation of catalog
 * @author vitamin.caig@gmail.com
 */

package app.zxtune.fs.modland

import android.net.Uri
import androidx.core.net.toUri
import app.zxtune.Logger
import app.zxtune.fs.HtmlUtils
import app.zxtune.fs.Jsoup.findFirstText
import app.zxtune.fs.api.Cdn
import app.zxtune.fs.api.Proxy
import app.zxtune.fs.http.MultisourceHttpProvider
import app.zxtune.utils.ProgressCallback
import app.zxtune.utils.StubProgressCallback
import java.io.IOException
import java.util.regex.Pattern
import org.jsoup.nodes.Document

/**
 * There's additional api gate for xbmc plugin at
 * http://www.exotica.org.uk/mediawiki/extensions/ExoticASearch/Modland_xbmc.php
 * but it seems to be not working and has no such wide catalogue as http gate does.
 */

private val LOG = Logger(RemoteCatalog::class.java.name)
private val PAGINATOR: Pattern =
    Pattern.compile("Browsing (.+?) - (\\d+) results? - showing page (\\d+) of (\\d+).")

open class RemoteCatalog(val http: MultisourceHttpProvider) : Catalog {

    private val authors by lazy { BaseGrouping("aut", "Modules from author ") }
    private val collections by lazy { BaseGrouping("col", "Modules from collection ") }
    private val formats by lazy { BaseGrouping("for", "Modules in format ") }

    override fun getAuthors(): Catalog.Grouping = authors

    override fun getCollections(): Catalog.Grouping = collections

    override fun getFormats(): Catalog.Grouping = formats

    private inner class BaseGrouping(val tag: String, val headerPrefix: String) : Catalog.Grouping {
        override fun queryGroups(
            filter: String,
            visitor: Catalog.Visitor<Group>,
            progress: ProgressCallback
        ) {
            LOG.d { "queryGroups(type=$tag, filter=$filter)" }
            var total = 0
            var done = 0
            loadPages(getGroupsUri(tag, filter)) { _, results, doc ->
                if (total == 0) {
                    total = results
                }
                done += parseGroups(doc, visitor)
                progress.onProgressUpdate(done, total)
                true
            }
        }

        override fun getGroup(id: Int): Group {
            LOG.d { "getGroup(type=$tag, id=$id)" }
            val resultRef = arrayOfNulls<Group>(1)
            loadPages(getTracksUri(tag, id)) { header, results, _ ->
                if (header.startsWith(headerPrefix)) {
                    val name = header.substring(headerPrefix.length)
                    resultRef[0] = Group(id, name, results)
                }
                false
            }
            return resultRef[0] ?: throw IOException("Failed to find group with id=$id")
        }

        override fun queryTracks(
            id: Int,
            visitor: Catalog.Visitor<Track>,
            progress: ProgressCallback
        ) {
            LOG.d { "queryGroupTracks(type=$tag, id=$id)" }
            var total = 0
            var done = 0
            loadPages(getTracksUri(tag, id), requirePaginator = true) { _, results, doc ->
                if (total == 0) {
                    total = results
                }
                val tracks = parseTracks(doc) { track ->
                    if (results == 0) throw IOException("Modland empty page contains tracks")
                    visitor.accept(track)
                }
                if (tracks == 0 && results > 0) {
                    throw IOException("Missing tracks on Modland page")
                }
                done += tracks
                progress.onProgressUpdate(done, total)
                tracks != 0
            }
        }

        override fun findTrack(id: Int, filename: String): Track? {
            LOG.d { "getGroupTrack(type=$tag, id=$id, filename=$filename)" }
            var result: Track? = null
            queryTracks(id, {
                if (it.filename == filename) {
                    result = it
                }
            }, StubProgressCallback.instance())
            return result
        }
    }

    companion object {

        @JvmStatic
        fun getTrackUris(id: String) = arrayOf(
            Cdn.modland(id),
            "https://ftp.amigascne.org/mirrors/ftp.modland.com$id".toUri()
        )
    }

    private fun loadPages(
        query: Uri,
        requirePaginator: Boolean = false,
        onPage: (title: String, results: Int, doc: Document) -> Boolean
    ) {
        var lastPage = 0
        for (pg in 1..Int.MAX_VALUE) {
            val doc = HtmlUtils.parseDoc(readPage(query, pg))
            val hdr = doc.findFirstText("table>caption")
            val matcher = PAGINATOR.matcher(hdr.orEmpty())
            if (!matcher.find()) {
                if (pg == 1 && !requirePaginator) break
                throw IOException("Missing paginator for Modland page $pg")
            }
            LOG.d { "Load page: $hdr" }
            val header = matcher.group(1) ?: break
            val count = matcher.group(2)?.toIntOrNull()
            val page = matcher.group(3)?.toIntOrNull()
            val totalPages = matcher.group(4)?.toIntOrNull()
            if (count == null || page != pg || totalPages == null) {
                throw IOException("Invalid paginator structure")
            }
            if (requirePaginator && (pg > totalPages || totalPages < lastPage)) {
                throw IOException("Invalid Modland page $pg of $totalPages")
            }
            lastPage = totalPages
            if (requirePaginator && count == 0 && (pg != 1 || totalPages != 1)) {
                throw IOException("Unexpected empty Modland page $pg of $totalPages")
            }
            if (onPage(header, count, doc) && pg < totalPages) {
                continue
            }
            break
        }
    }

    private fun readPage(base: Uri, start: Int) =
        base.buildUpon().appendQueryParameter("pg", start.toString()).build().let { uri ->
            http.getInputStream(arrayOf(Proxy.uriFor(uri), uri))
        }
}

private fun getMainUriBuilder() =
    Uri.Builder().scheme("https").authority("www.exotica.org.uk").path("mediawiki/index.php")
        .appendQueryParameter("title", "Special:Modland")

private fun getGroupsUri(type: String, filter: String) =
    getMainUriBuilder().appendQueryParameter("md", "b_$type").appendQueryParameter("st", filter)
        .build()

private fun getTracksUri(type: String, id: Int) =
    getMainUriBuilder().appendQueryParameter("md", type).appendQueryParameter("id", id.toString())
        .build()

private fun parseGroups(doc: Document, visitor: Catalog.Visitor<Group>) =
    doc.select("table:has(>caption)>tbody>tr:has(>td>a[href*=md=])").onEach { el ->
        val nameEl = el.child(0).child(0)
        val countEl = el.child(1)
        val id = HtmlUtils.getQueryInt(nameEl, "id") ?: return@onEach
        val name = nameEl.text()
        val tracks = HtmlUtils.tryGetInteger(countEl.text()) ?: return@onEach
        if (name.isNotEmpty()) {
            visitor.accept(Group(id, name, tracks))
        }
    }.size

private fun parseTracks(doc: Document, visitor: Catalog.Visitor<Track>): Int =
    doc.select("table:has(>caption)>tbody>tr").count { el ->
        val path = el.select("td > a[href]").firstNotNullOfOrNull { link ->
            link.attr("href").toUri().encodedQuery?.split('&')
                ?.firstOrNull { it.substringBefore('=') == "file" }
                ?.substringAfter('=', "")
        } ?: return@count false
        val size = el.children().getOrNull(4)?.text()?.let(HtmlUtils::tryGetInteger)
        if (!path.startsWith("pub/modules/") || size == null) {
            throw IOException("Invalid Modland track row")
        }
        val track = Track("/$path", size)
        if (track.filename.isEmpty()) throw IOException("Missing Modland track filename")
        visitor.accept(track)
        true
    }

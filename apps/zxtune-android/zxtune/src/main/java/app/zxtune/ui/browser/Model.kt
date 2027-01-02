package app.zxtune.ui.browser

import android.app.Application
import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.os.OperationCanceledException
import androidx.annotation.VisibleForTesting
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.zxtune.Logger
import app.zxtune.R
import app.zxtune.analytics.Analytics
import app.zxtune.fs.provider.Schema
import app.zxtune.fs.provider.SearchSessions
import app.zxtune.fs.provider.VfsProviderClient
import app.zxtune.playback.SearchSelection
import app.zxtune.ui.utils.FilteredListState
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.runningFold
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.job
import kotlinx.coroutines.launch

/*
TODO:
- icons for files
- per-item progress and error status
- parallel browsing
*/
// public for provider
class Model @VisibleForTesting internal constructor(
    application: Application,
    private val providerClient: VfsProviderClient,
    private val ioDispatcher: CoroutineDispatcher,
    defaultDispatcher: CoroutineDispatcher,
    private val searchClient: VfsProviderClient,
) : AndroidViewModel(application) {

    private sealed interface Content
    private data class ListingContent(
        val breadcrumbs: List<BreadcrumbsEntry>,
        val entries: List<ListingEntry>,
    ) : Content {
        val uri: Uri
            get() = breadcrumbs.lastOrNull()?.uri ?: Uri.EMPTY
    }

    @JvmInline
    private value class FilterContent(val value: String) : Content

    class State private constructor(
        val breadcrumbs: List<BreadcrumbsEntry>,
        private val listing: FilteredListState<ListingEntry>
    ) {
        constructor() : this(emptyList(), FilteredListState(Companion::matchEntry))

        val uri: Uri
            get() = breadcrumbs.lastOrNull()?.uri ?: Uri.EMPTY

        val entries
            get() = listing.entries

        val filter
            get() = listing.filter

        fun withContent(breadcrumbs: List<BreadcrumbsEntry>, entries: List<ListingEntry>) =
            State(breadcrumbs, listing.withContent(entries))

        fun withFilter(filter: String) = listing.withFilter(filter).let {
            if (listing === it) {
                this
            } else {
                State(breadcrumbs, it)
            }
        }
    }

    data class Notification(val message: String, val action: Intent?,)

    // Use SharedFlow(replay=1) to support initial value absence - no redundant data in _state
    // Current directory content snapshot. Use SharedFlow to support re-sending in cancelSearch
    private val _content =
        MutableSharedFlow<ListingContent>(replay = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    // Fast filter. Should be state to get scheduled value instead of delayed real from _state
    private val _filter =
        MutableSharedFlow<FilterContent>(replay = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    private val visibleContent = MutableSharedFlow<ListingContent>(
        replay = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    // Mixin. Should be state in order to get latest content
    @OptIn(FlowPreview::class)
    private val _state = merge(
        visibleContent,
        _filter.debounce(500)
    ).runningFold(EMPTY_STATE) { state, update ->
        when (update) {
            is FilterContent -> {
                LOG.d { "Filtering with '${update.value}'" }
                state.withFilter(update.value)
            }

            is ListingContent -> state.withContent(update.breadcrumbs, update.entries)
        }
    }.flowOn(defaultDispatcher).stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        EMPTY_STATE
    )

    // Notifications. Should be state to get latest value
    @OptIn(ExperimentalCoroutinesApi::class)
    private val _notifications =
        _content.map { it.uri }.distinctUntilChanged().flatMapLatest { uri ->
            providerClient.observeNotifications(uri).map {
                it?.run {
                    Notification(message, action)
                }
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    // Operation progress. Should be state to get current value
    private val _progress = MutableStateFlow<Int?>(null)

    // Possible errors
    private val _errors = Channel<String>(capacity = Channel.CONFLATED) {
        LOG.d { "Ignored error '$it'" }
    }
    data class PlaybackEvent(val uri: Uri, val search: SearchSelection? = null)

    private val _toPlay = Channel<PlaybackEvent>(capacity = Channel.CONFLATED) {
        LOG.d { "Ignored playback of $it" }
    }

    private val progressLock = Any()
    private var activeTask: Job? = null
    private class ActiveSearch(
        val generation: Long,
        val directory: Uri,
        val query: String,
        val job: Job
    ) {
        var session: String? = null
        var running = true
    }

    private var searchGeneration = 0L
    private var activeSearch: ActiveSearch? = null

    @Suppress("UNUSED")
    constructor(application: Application) : this(
        application,
        VfsProviderClient(application),
        Dispatchers.IO,
        Dispatchers.Default,
        VfsProviderClient(application)
    )

    val state: Flow<State>
        get() = _state

    val progress: Flow<Int?> get() = _progress

    val notification: Flow<Notification?>
        get() = _notifications

    val errors
        get() = _errors.receiveAsFlow()

    val playbackEvents
        get() = _toPlay.receiveAsFlow()

    fun initialize(uri: Uri) {
        if (_state.value.uri == Uri.EMPTY) {
            executeAsync(BrowseTask(uri))
        }
    }

    fun browse(uri: Uri) {
        Analytics.sendBrowserEvent(uri, Analytics.BrowserAction.BROWSE)
        executeAsync(BrowseTask(uri))
    }

    internal fun browse(entry: ListingEntry) {
        executeAsync {
            val search = activeSearch
            val hit = entry.searchHit
            if (search?.generation != hit?.generation) return@executeAsync null
            val selection = hit?.let {
                val current = checkNotNull(search)
                SearchSelection(
                    current.directory,
                    current.query,
                    checkNotNull(current.session),
                    it.offset
                )
            }
            Analytics.sendBrowserEvent(entry.uri, Analytics.BrowserAction.BROWSE)
            BrowseTask(entry.uri, selection)
        }
    }

    fun browseParent() = _state.value.takeIf { it.breadcrumbs.size > 1 }?.run {
        Analytics.sendBrowserEvent(uri, Analytics.BrowserAction.BROWSE_PARENT)
        executeAsync(BrowseParentTask(breadcrumbs))
    } ?: run {
        Analytics.sendBrowserEvent(Uri.EMPTY, Analytics.BrowserAction.BROWSE_PARENT)
        browse(Uri.EMPTY)
    }

    fun search(query: String) {
        val job = synchronized(progressLock) {
            val listing = _content.replayCache.lastOrNull()
            val directory = listing?.uri ?: Uri.EMPTY
            val breadcrumbs = listing?.breadcrumbs.orEmpty()
            Analytics.sendBrowserEvent(directory, Analytics.BrowserAction.SEARCH)
            endSearchLocked()
            activeTask?.cancel()
            activeTask = null
            val generation = ++searchGeneration
            _progress.value = -1
            visibleContent.tryEmit(ListingContent(breadcrumbs, emptyList()))
            viewModelScope.launch(
                ioDispatcher + exceptionHandler + CoroutineName("search"),
                start = CoroutineStart.LAZY
            ) {
                collectSearch(directory, breadcrumbs, query, generation)
            }.also { activeSearch = ActiveSearch(generation, directory, query, it) }
        }
        job.start()
    }

    fun cancelSearch() {
        val previous = synchronized(progressLock) {
            endSearchLocked()
            restoreListingLocked()
            val previous = activeTask
            activeTask = null
            _progress.value = null
            previous
        }
        previous?.cancel()
    }

    private fun endSearchLocked() {
        val previous = activeSearch
        activeSearch = null
        previous?.job?.cancel()
    }

    private fun restoreListingLocked() {
        visibleContent.tryEmit(
            _content.replayCache.lastOrNull() ?: ListingContent(emptyList(), emptyList())
        )
    }

    var filter: String
        get() = _filter.replayCache.lastOrNull()?.value ?: ""
        set(value) {
            _filter.tryEmit(FilterContent(value.trim()))
        }

    private interface AsyncOperation {
        val description: String
        suspend fun execute()
    }

    private val exceptionHandler = CoroutineExceptionHandler { ctx, e ->
        LOG.w(e) { "Failed ${ctx[CoroutineName]?.name}" }
        if (e !is OperationCanceledException) {
            with((e.cause ?: e).message ?: e.javaClass.name) {
                _errors.trySend(this)
            }
        }
    }

    private fun executeAsync(op: AsyncOperation) = executeAsync { op }

    private fun executeAsync(create: () -> AsyncOperation?) {
        val (job, previous) = synchronized(progressLock) {
            val op = create() ?: return
            val job = viewModelScope.launch(
                ioDispatcher + exceptionHandler + CoroutineName(op.description),
                start = CoroutineStart.LAZY
            ) {
                try {
                    LOG.d { "Started ${op.description}" }
                    op.execute()
                    LOG.d { "Finished ${op.description}" }
                } finally {
                    synchronized(progressLock) {
                        if (activeTask === coroutineContext.job) {
                            activeTask = null
                            _progress.value = if (activeSearch?.running == true) -1 else null
                        }
                    }
                }
            }
            val previous = activeTask
            activeTask = job
            _progress.value = -1
            job to previous
        }
        previous?.cancel()
        job.start()
    }

    private fun updateProgress(job: Job, done: Int, total: Int) {
        synchronized(progressLock) {
            if (activeTask === job) {
                _progress.value = if (done == -1 || total == 0) done else 100 * done / total
            }
        }
    }

    @VisibleForTesting
    suspend fun updateContent(breadcrumbs: List<BreadcrumbsEntry>, entries: List<ListingEntry>) =
        synchronized(progressLock) { publishListing(ListingContent(breadcrumbs, entries)) }

    private fun publishListing(content: ListingContent) {
        endSearchLocked()
        _content.tryEmit(content)
        visibleContent.tryEmit(content)
    }

    private inner class BrowseTask(
        private val uri: Uri,
        private val search: SearchSelection? = null
    ) : AsyncOperation {

        override val description
            get() = "browse ${uri.takeUnless { it == Uri.EMPTY }?.toString() ?: "root"}"

        override suspend fun execute() {
            val job = currentCoroutineContext().job
            val chain = resolveChain(uri)
            val content = chain?.takeIf { it.isNotEmpty() }?.let {
                ListingContent(it.filterNot { crumb -> crumb.uri == Uri.EMPTY }, getEntries(uri))
            }
            synchronized(progressLock) {
                if (activeTask !== job) return
                if (content != null) publishListing(content)
                if (chain == null) _toPlay.trySend(PlaybackEvent(uri, search))
            }
        }
    }

    private inner class BrowseParentTask(private val items: List<BreadcrumbsEntry>) :
        AsyncOperation {

        override val description
            get() = "browse parent"

        override suspend fun execute() {
            for (idx in items.size - 2 downTo 0) {
                if (tryBrowseAt(idx)) {
                    break
                }
            }
        }

        private suspend fun tryBrowseAt(idx: Int): Boolean {
            val uri = items[idx].uri
            try {
                val job = currentCoroutineContext().job
                val entries = getEntries(uri)
                synchronized(progressLock) {
                    if (activeTask ===
                        job) {
                        publishListing(ListingContent(items.subList(0, idx + 1), entries))
                    }
                }
                return true
            } catch (e: CancellationException) {
                throw e
            } catch (e: OperationCanceledException) {
                throw e
            } catch (e: Exception) {
                LOG.w(e) { "Skipping $uri while navigating up" }
            }
            return false
        }
    }

    private suspend fun collectSearch(
        directory: Uri,
        breadcrumbs: List<BreadcrumbsEntry>,
        query: String,
        generation: Long,
    ) {
        var attachment: VfsProviderClient.SearchAttachment? = null
        try {
            val lease = searchClient.attachSearch(directory, query).also { attachment = it }
            val content = ArrayList<ListingEntry>()
            lease.pages().collect { page ->
                page.hits.forEachIndexed { index, file ->
                    content.add(makeFile(file).copy(
                        searchHit = ListingEntry.SearchHit(generation, page.offset + index),
                    ))
                }
                synchronized(progressLock) {
                    val search = activeSearch
                    if (search?.generation == generation) {
                        search.session = lease.sessionId
                        visibleContent.tryEmit(ListingContent(breadcrumbs, content.toList()))
                    }
                }
                (page.status as? SearchSessions.Status.Failed)?.let {
                    throw IOException(it.message)
                }
            }
            synchronized(progressLock) {
                activeSearch?.takeIf { it.generation == generation }?.let {
                    it.running = false
                    finishSearchProgressLocked()
                }
            }
            awaitCancellation()
        } finally {
            synchronized(progressLock) {
                if (activeSearch?.generation == generation) {
                    activeSearch = null
                    finishSearchProgressLocked()
                    restoreListingLocked()
                }
            }
            try {
                attachment?.detach()
            } catch (e: IOException) {
                LOG.w(e) { "Failed to detach Browser search" }
            }
        }
    }

    private fun finishSearchProgressLocked() {
        if (activeTask == null) _progress.value = null
    }

    private suspend fun resolveChain(uri: Uri): List<BreadcrumbsEntry>? {
        val job = currentCoroutineContext().job
        val result = ArrayList<BreadcrumbsEntry>()
        var playable = false
        providerClient.resolveForBrowse(uri, object : VfsProviderClient.ListingCallback {
            override fun onProgress(status: Schema.Status.Progress) =
                updateProgress(job, status.done, status.total)

            override fun onDir(dir: Schema.Content.Dir) {
                add(dir.uri, dir.name, dir.icon, dir.hasFeed)
            }

            override fun onFile(file: Schema.Content.File) {
                add(file.uri, file.name, file.icon, true)
            }

            private fun add(uri: Uri, name: String, icon: Uri?, canPlay: Boolean) {
                if (result.isEmpty() && canPlay) playable = true
                if (!playable) {
                    val iconRes = icon?.takeIf {
                        it.scheme ==
                            ContentResolver.SCHEME_ANDROID_RESOURCE
                    }
                        ?.lastPathSegment?.toIntOrNull()
                    result.add(BreadcrumbsEntry(uri, name, iconRes))
                }
            }
        })
        return result.asReversed().takeUnless { playable }
    }

    private suspend fun getEntries(uri: Uri) = ArrayList<ListingEntry>().apply {
        val job = currentCoroutineContext().job
        providerClient.list(uri, object : VfsProviderClient.ListingCallback {
            override fun onProgress(status: Schema.Status.Progress) =
                updateProgress(job, status.done, status.total)

            override fun onDir(dir: Schema.Content.Dir) {
                add(makeFolder(dir))
            }

            override fun onFile(file: Schema.Content.File) {
                add(makeFile(file))
            }
        })
    }

    companion object {
        private val LOG = Logger(Model::class.java.name)

        private val EMPTY_STATE = State()

        private fun matchEntry(entry: ListingEntry, filter: String) =
            entry.title.contains(filter, true) || entry.description.contains(filter, true)

        private fun makeFolder(dir: Schema.Content.Dir) = dir.run {
            ListingEntry.makeFolder(uri, name, description, icon?.asListingEntryIcon())
        }

        private fun makeFile(file: Schema.Content.File) = file.run {
            ListingEntry.makeFile(
                uri,
                name,
                description,
                details,
                type.asIcon(),
                icon?.asListingEntryIcon(),
            )
        }

        private fun Uri.asListingEntryIcon() = when (scheme) {
            ContentResolver.SCHEME_ANDROID_RESOURCE -> lastPathSegment?.toInt()?.let {
                ListingEntry.DrawableIcon(it)
            }

            else -> ListingEntry.LoadableIcon(this)
        }

        private fun Schema.Content.File.Type.asIcon() = when (this) {
            Schema.Content.File.Type.REMOTE -> R.drawable.ic_browser_file_remote
            Schema.Content.File.Type.UNKNOWN -> R.drawable.ic_browser_file_unknown
            Schema.Content.File.Type.TRACK -> R.drawable.ic_browser_file_track
            Schema.Content.File.Type.ARCHIVE -> R.drawable.ic_browser_file_archive
            Schema.Content.File.Type.UNSUPPORTED -> null
        }
    }
}

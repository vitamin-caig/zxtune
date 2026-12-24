package app.zxtune

import androidx.core.os.OperationCanceledException as CompatCancellationException
import app.zxtune.core.Identifier
import app.zxtune.core.Module
import app.zxtune.core.Scanner
import app.zxtune.playback.FileItem
import app.zxtune.playback.PlayableItem
import app.zxtune.utils.isBlockingCancellation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal suspend fun <T> withRingtoneItem(
    id: Identifier,
    io: CoroutineDispatcher = Dispatchers.IO,
    load: (Identifier) -> Module = Scanner::loadExact,
    useItem: suspend (PlayableItem) -> T,
): T {
    // Keep ownership if cancellation prevents the loaded item from crossing dispatchers.
    var item: FileItem? = null
    try {
        try {
            withContext(io) {
                val module = load(id)
                try {
                    ensureActive()
                } catch (e: CancellationException) {
                    module.release()
                    throw e
                }
                item = FileItem(id, module)
                ensureActive()
            }
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            throw e
        }
        return useItem(checkNotNull(item))
    } catch (e: Exception) {
        if (e.isBlockingCancellation() || e is CompatCancellationException) {
            throw CancellationException(e.message, e)
        }
        throw e
    } finally {
        item?.release()
    }
}

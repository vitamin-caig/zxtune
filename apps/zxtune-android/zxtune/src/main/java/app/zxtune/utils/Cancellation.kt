package app.zxtune.utils

import android.os.OperationCanceledException
import java.nio.channels.ClosedByInterruptException
import kotlin.coroutines.cancellation.CancellationException

internal fun Throwable.isThreadInterruption() =
    this is InterruptedException || this is ClosedByInterruptException

internal fun Throwable.isBlockingCancellation() =
    this is OperationCanceledException || isThreadInterruption()

internal fun Throwable.rethrowCancellation(
    mapCoroutineCancellation: (CancellationException) -> Throwable = { it }
) {
    when (this) {
        is OperationCanceledException -> throw this
        is CancellationException -> throw mapCoroutineCancellation(this)
    }
}

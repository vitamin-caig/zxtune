package app.zxtune.utils

import android.os.OperationCanceledException
import java.nio.channels.ClosedByInterruptException
import kotlin.coroutines.cancellation.CancellationException

internal fun Throwable.isThreadInterruption() =
    this is InterruptedException || this is ClosedByInterruptException

internal fun Throwable.rethrowCancellation() {
    if (this is OperationCanceledException || this is CancellationException) throw this
}

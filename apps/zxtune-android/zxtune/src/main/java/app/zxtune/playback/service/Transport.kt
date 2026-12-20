package app.zxtune.playback.service

import app.zxtune.Releaseable
import app.zxtune.sound.PcmTarget
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineDispatcher

internal class PlayerTransport(
    private val source: PcmSource,
    private val outputFactory: PcmTarget.Factory,
    private val renderDispatcher: CoroutineDispatcher,
    private val writeDispatcher: CoroutineDispatcher,
) {
    private val player = AtomicReference<Player?>()

    fun prepare() {
        if (player.get() != null) return
        val target = outputFactory.create()
        try {
            check(target.sampleRate == source.sampleRate) { "Output sample rate changed" }
            player.set(PlayerImpl(source, target, renderDispatcher, writeDispatcher))
        } catch (e: Throwable) {
            target.release()
            throw e
        }
    }

    fun start(id: Player.RunId, onSettled: (Player.Settlement) -> Unit): Boolean =
        player.get()?.start(id, onSettled) ?: false

    fun readSpectrum(id: Player.RunId, levels: ByteArray) =
        player.get()?.readSpectrum(id, levels) ?: 0

    fun watchTransition(
        id: Player.RunId,
        token: PcmSource.Token,
        onMatched: (Player.Position) -> Unit,
    ) = player.get()?.watchTransition(id, token, onMatched) ?: Releaseable {}

    fun stop(id: Player.RunId) = player.get()?.stop(id) ?: Unit

    suspend fun close() {
        player.getAndSet(null)?.close()
    }
}

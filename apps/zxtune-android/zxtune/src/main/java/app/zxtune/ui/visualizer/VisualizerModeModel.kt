package app.zxtune.ui.visualizer

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.zxtune.preferences.Preferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class VisualizerModeModel(app: Application) : AndroidViewModel(app) {
    private val selected = MutableStateFlow<VisualizerMode?>(null)
    private val pendingSaves = Channel<VisualizerMode>(Channel.CONFLATED)
    val mode = selected.asStateFlow()

    init {
        viewModelScope.launch {
            val prefs = Preferences.getDataStore(app)
            selected.value = withContext(Dispatchers.IO) {
                VisualizerMode.entries.getOrElse(prefs.getInt(PREF_KEY, -1)) {
                    VisualizerMode.TRACKER
                }
            }
            for (mode in pendingSaves) {
                withContext(Dispatchers.IO) { prefs.putInt(PREF_KEY, mode.ordinal) }
            }
        }
    }

    fun selectNext() {
        val next = selected.value?.nextOf() ?: return
        selected.value = next
        pendingSaves.trySend(next)
    }

    private companion object {
        const val PREF_KEY = "ui.visualizer"
    }
}

internal enum class VisualizerMode {
    OFF,
    SPECTRUM,
    TRACKER;

    val label
        get() = "VisualizerMode: $name"

    fun nextOf() = when (this) {
        OFF -> SPECTRUM
        SPECTRUM -> TRACKER
        TRACKER -> OFF
    }
}

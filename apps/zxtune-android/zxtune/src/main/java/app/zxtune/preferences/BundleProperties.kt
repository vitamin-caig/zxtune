package app.zxtune.preferences

import android.os.Bundle
import app.zxtune.Logger
import app.zxtune.core.PropertiesAccessor
import app.zxtune.utils.getUntyped

internal fun Bundle.readPropertiesFrom(
    source: PropertiesAccessor,
    log: Logger,
    excludedKeys: Set<String> = emptySet(),
) {
    for (key in keySet()) {
        if (key in excludedKeys) continue
        when (val default = getUntyped(key)) {
            is String -> source.getProperty(key, default).let {
                log.d { "get prop[$key, $default]=$it" }
                putString(key, it)
            }

            is Long -> source.getProperty(key, default).let {
                log.d { "get prop[$key, $default]=$it" }
                putLong(key, it)
            }

            is Int -> source.getProperty(key, default.toLong()).let {
                log.d { "get prop[$key, $default]=$it" }
                putInt(key, it.toInt())
            }
        }
    }
}

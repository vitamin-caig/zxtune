/**
 *
 * @file
 *
 * @brief
 *
 * @author vitamin.caig@gmail.com
 */
package app.zxtune

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.RingtoneManager
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import app.zxtune.analytics.Analytics
import app.zxtune.core.Identifier
import app.zxtune.core.Properties
import app.zxtune.core.render
import app.zxtune.device.ui.Notifications
import app.zxtune.playback.PlayableItem
import app.zxtune.sound.Frequency
import app.zxtune.sound.SamplesSource
import app.zxtune.sound.SamplesTarget
import app.zxtune.sound.WaveWriteSamplesTarget
import app.zxtune.utils.getParcelableExtraCompat
import app.zxtune.utils.runCatchingCancellable
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun renderFullDuration(
    player: app.zxtune.core.Player,
    target: SamplesTarget,
    seconds: Int
) {
    val buffer = ShortArray(target.sampleRate * SamplesSource.Channels.COUNT)
    repeat(seconds) {
        val rendered = player.render(buffer)
        if (rendered < buffer.size) {
            buffer.fill(0, rendered)
        }
        target.writeSamples(buffer)
    }
}

class RingtoneService : LifecycleService() {

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lifecycleScope.launch {
            onHandleIntent(intent)
            stopSelf(startId)
        }
        return super.onStartCommand(intent, flags, startId)
    }

    private suspend fun onHandleIntent(intent: Intent?) {
        if (ACTION_MAKERINGTONE == intent?.action) {
            val module = requireNotNull(intent.getParcelableExtraCompat<Uri>(EXTRA_MODULE))
            val seconds = intent.getLongExtra(EXTRA_DURATION_SECONDS, DEFAULT_DURATION_SECONDS)
            createRingtone(module, seconds.toInt())
        }
    }

    private suspend fun createRingtone(source: Uri, seconds: Int) {
        runCatchingCancellable {
            withRingtoneItem(Identifier(source)) { item ->
                val target = getTargetLocation(getModuleId(item), seconds)
                convert(item, seconds, target)
                val title = withContext(Dispatchers.IO) { setAsRingtone(item, seconds, target) }
                Notifications.sendEvent(
                    applicationContext,
                    R.drawable.ic_stat_notify_ringtone,
                    R.string.ringtone_changed,
                    title
                )
            }
            Analytics.sendSocialEvent(source, "app.zxtune", Analytics.SocialAction.RINGTONE)
        }.onFailure {
            if (it !is Exception) throw it
            makeToast(it)
        }
    }

    private suspend fun getTargetLocation(moduleId: Long, seconds: Int) =
        withContext(Dispatchers.IO) {
            val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_RINGTONES)
            if (dir.mkdirs()) {
                LOG.d { "Created ringtones directory" }
            }
            val filename = "${moduleId}_$seconds.wav"
            LOG.d { "Dir: $dir filename: $filename" }
            File(dir, filename)
        }

    private suspend fun makeToast(e: Throwable) {
        LOG.w(e) { "Failed to create ringtone" }
        val msg = e.cause?.message ?: e.message
        val txt = getString(R.string.ringtone_creating_failed, msg)
        makeToast(txt, Toast.LENGTH_LONG)
    }

    private suspend fun makeToast(text: String, duration: Int) = withContext(
        Dispatchers.Main.immediate
    ) {
        Toast.makeText(applicationContext, text, duration).show()
    }

    private suspend fun convert(item: PlayableItem, limit: Int, location: File) =
        withContext(Dispatchers.IO) {
            makeToast(getString(R.string.ringtone_create_started), Toast.LENGTH_SHORT)
            val target = WaveWriteSamplesTarget(location.absolutePath)

            target.use {
                val sampleRate = target.sampleRate
                item.createPlayer(Frequency(sampleRate)).use {
                    position = TimeStamp.EMPTY
                    setProperty(Properties.Sound.LOOPED, 1)
                    target.start()
                    renderFullDuration(this, target, limit)
                    target.stop()
                }
            }
        }

    private fun setAsRingtone(item: PlayableItem, limit: Int, path: File): String {
        val values = createRingtoneData(item, limit, path)
        val ringtoneUri = createOrUpdateRingtone(values)
        RingtoneManager.setActualDefaultRingtoneUri(
            this,
            RingtoneManager.TYPE_RINGTONE,
            ringtoneUri
        )
        return values.getAsString(MediaStore.MediaColumns.TITLE)
    }

    private fun createOrUpdateRingtone(values: ContentValues): Uri {
        val path = values.getAsString(MediaStore.MediaColumns.DATA)
        val tableUri = checkNotNull(MediaStore.Audio.Media.getContentUriForPath(path))
        return contentResolver.query(
            tableUri,
            arrayOf(MediaStore.MediaColumns._ID),
            "${MediaStore.MediaColumns.DATA} = ?",
            arrayOf(path),
            null
        )?.use { query ->
            if (query.moveToFirst()) {
                val id = query.getLong(0)
                ContentUris.withAppendedId(tableUri, id).also {
                    LOG.d { "Use indexed ringtone $it" }
                }
            } else {
                null
            }
        } ?: checkNotNull(contentResolver.insert(tableUri, values).also {
            LOG.d { "Registered new ringtone at $it" }
        })
    }

    companion object {
        private val TAG = RingtoneService::class.java.name
        private val LOG = Logger(TAG)
        private val ACTION_MAKERINGTONE = "$TAG.makeringtone"
        private const val EXTRA_MODULE = "module"
        private const val EXTRA_DURATION_SECONDS = "duration"
        private const val DEFAULT_DURATION_SECONDS: Long = 30

        fun execute(context: Context, module: Uri, duration: TimeStamp) {
            val intent = Intent(context, RingtoneService::class.java).apply {
                action = ACTION_MAKERINGTONE
                putExtra(EXTRA_MODULE, module)
                putExtra(EXTRA_DURATION_SECONDS, duration.toSeconds())
            }
            context.startService(intent)
        }

        private fun getModuleId(item: PlayableItem) = item.properties.getProperty(
            "CRC" /*ZXTune.Module.Attributes.CRC*/,
            item.track.dataId.hashCode().toLong()
        )

        private fun createRingtoneData(item: PlayableItem, seconds: Int, path: File) =
            ContentValues().apply {
                put(MediaStore.MediaColumns.DATA, path.absolutePath)
                val filename = item.track.dataId.displayFilename
                put(MediaStore.MediaColumns.DISPLAY_NAME, filename)
                put(MediaStore.Audio.Media.DURATION, seconds * 1000)
                val title = Util.formatTrackTitle(item.track.author, item.track.title, filename)
                put(MediaStore.MediaColumns.TITLE, "$title ($seconds)")
                put(MediaStore.Audio.Media.IS_RINGTONE, true)
                put(MediaStore.Audio.Media.IS_NOTIFICATION, false)
                put(MediaStore.Audio.Media.IS_ALARM, false)
                put(MediaStore.Audio.Media.IS_MUSIC, false)
                put(MediaStore.Audio.Media.MIME_TYPE, "audio/x-wav")
            }
    }
}

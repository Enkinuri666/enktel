package tv.enktel.app.player

import android.content.Context
import android.content.Intent
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService

/**
 * Keeps playback alive with the app in the background, when the viewer has
 * asked for that.
 *
 * ### Why a service, and why only sometimes
 *
 * [PlaybackSession] publishes a plain `MediaSession`, which is everything the
 * app needs while it is on screen: transport controls on the Fire TV overlay
 * and the lock screen, and "what's playing" for Alexa and Assistant. It is not
 * enough once the app is in the background. Android, and Fire OS more
 * aggressively, reclaims a backgrounded process that has no foreground
 * service, so "Background audio" — the setting that exists so a news or sport
 * feed keeps playing with the screen off — stopped whenever the system wanted
 * the memory back.
 *
 * `MediaSessionService` is the platform's answer. With the session added to
 * it, Media3 promotes the service to the foreground (with the media
 * notification Android requires) while the player is playing, and drops it
 * again when playback pauses or stops. Media3 1.10+ builds it on
 * `LifecycleService`, so nothing here needs its own coroutine scope.
 *
 * It runs only while "Background audio" is on. With it off nothing changes:
 * leaving the app still ends playback and hands the line's connection back
 * (see [ConnectionSlot]), and no notification appears.
 *
 * ### Ownership
 *
 * The session belongs to [PlaybackSession], which builds and releases it with
 * the engine. This service only holds it: Media3 removes a session from the
 * service automatically when the session is released, and this service never
 * releases one itself.
 */
@UnstableApi
class BackgroundPlaybackService : MediaSessionService() {

    override fun onCreate() {
        super.onCreate()
        running = this
        setListener(object : MediaSessionService.Listener {
            override fun onForegroundServiceStartNotAllowedException() {
                // Android would not let playback into the foreground (the app
                // was no longer on screen, or a device policy said no). Media3
                // has already caught the exception, so this is only a record:
                // playback carries on while the app is visible and ends on
                // leaving it, as it does with the setting off.
                android.util.Log.w("BackgroundPlayback", "Android refused the playback foreground service")
            }
        })
        current?.let { runCatching { addSession(it) } }
    }

    /**
     * `mediaPlayback` has no time allowance today, unlike the app's `dataSync`
     * services, but if Android ever ends it this pauses and stops rather than
     * have the app killed a few seconds later.
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        runCatching { current?.player?.pause() }
        stopSelf()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = current

    override fun onDestroy() {
        if (running === this) running = null
        super.onDestroy()
    }

    companion object {
        @Volatile private var current: MediaSession? = null
        @Volatile private var running: BackgroundPlaybackService? = null

        /**
         * The session to keep alive, and whether to keep anything alive.
         *
         * Called when a session is built and whenever the setting changes.
         * Starts the service from a foreground moment — playback starting, or
         * the setting being flipped in Settings — because Android does not let
         * an app start a service from the background.
         */
        fun sync(context: Context, session: MediaSession?, enabled: Boolean) {
            current = session
            if (!enabled || session == null) {
                stop(context)
                return
            }
            val svc = running
            if (svc != null) {
                runCatching { svc.addSession(session) }
            } else {
                runCatching {
                    context.startService(Intent(context, BackgroundPlaybackService::class.java))
                }.onFailure {
                    android.util.Log.w("BackgroundPlayback", "could not start the playback service", it)
                }
            }
        }

        /** Playback has ended: nothing left to keep alive. */
        fun stop(context: Context) {
            current = null
            if (running != null) {
                runCatching { context.stopService(Intent(context, BackgroundPlaybackService::class.java)) }
            }
        }
    }
}

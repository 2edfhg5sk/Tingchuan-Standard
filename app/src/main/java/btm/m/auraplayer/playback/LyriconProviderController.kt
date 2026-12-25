// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.playback

import android.content.Context
import android.os.SystemClock
import btm.m.auraplayer.R
import btm.m.auraplayer.data.AppJournal
import io.github.proify.lyricon.provider.ConnectionListener
import io.github.proify.lyricon.provider.ConnectionStatus
import io.github.proify.lyricon.provider.LyriconProvider
import io.github.proify.lyricon.provider.ProviderLogo
import io.github.proify.lyricon.provider.ProviderMetadata
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class LyriconProviderConnection { DISABLED, CONNECTING, CONNECTED, DISCONNECTED }

/** The app has one Lyricon session, shared by standalone output and HyperLyrics Enhanced. */
class LyriconProviderController(context: Context) {
    private val app = context.applicationContext
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val mutableConnection = MutableStateFlow(LyriconProviderConnection.DISABLED)
    val connection = mutableConnection.asStateFlow()
    private val mutableLines = MutableStateFlow<Int?>(null)
    val lineCount = mutableLines.asStateFlow()

    // Main-thread requests, SDK callbacks and playback ticks only signal the IO worker.
    // Changing the token invalidates callbacks from an earlier registration.
    @Volatile private var requested: Any? = null
    @Volatile private var latest: LyriconFrame? = null
    private var session: Session? = null

    private inner class Session(val token: Any, val provider: LyriconProvider) : ConnectionListener {
        val reset = AtomicBoolean(true)
        var publisher: LyriconPublisher? = null
        private fun changed() {
            if (token !== requested) return
            reset.set(true)
            wake.trySend(Unit)
        }
        override fun onConnected(provider: LyriconProvider) = changed()
        override fun onReconnected(provider: LyriconProvider) = changed()
        override fun onDisconnected(provider: LyriconProvider) = changed()
        override fun onConnectTimeout(provider: LyriconProvider) = changed()
        fun close() {
            runCatching { provider.service.removeConnectionListener(this) }
            runCatching { publisher?.clear() }
            runCatching { provider.unregister() }
            runCatching { provider.destroy() }
            mutableLines.value = null
        }
    }

    init {
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            for (ignored in wake) {
                try {
                    sync()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    session?.close()
                    session = null
                    latest = null
                    status(if (requested != null) LyriconProviderConnection.DISCONNECTED else LyriconProviderConnection.DISABLED)
                    AppJournal.activity("ISLAND_STATE", "lyriconFailure=" + error.javaClass.simpleName)
                }
            }
        }
    }

    fun setEnabled(value: Boolean) {
        if ((requested != null) == value) return
        requested = if (value) Any() else null
        if (!value) latest = null
        wake.trySend(Unit)
    }

    fun retryRegistration() {
        if (requested == null) return
        requested = Any()
        wake.trySend(Unit)
    }

    internal fun updatePlayback(frame: LyriconFrame) {
        if (requested == null) return
        latest = frame
        wake.trySend(Unit)
    }

    private fun sync() {
        val token = requested
        if (session?.token !== token) {
            session?.close()
            session = null
        }
        if (token == null) {
            status(LyriconProviderConnection.DISABLED)
            return
        }
        val current = session ?: run {
            status(LyriconProviderConnection.CONNECTING)
            val provider = createLyricon(app, ProviderLogo.fromDrawable(app, R.drawable.ic_aura),
                ProviderMetadata.of("name" to "听川", "description" to "听川 · 逐字歌词、翻译、罗马音与对唱"))
            val created = Session(token, provider)
            session = created
            // Resend the latest frame ourselves, with a fresh clock and the current privacy options.
            provider.autoSync = false
            provider.service.addConnectionListener(created)
            if (!provider.register() && provider.service.connectionStatus != ConnectionStatus.CONNECTED) {
                status(LyriconProviderConnection.DISCONNECTED)
                return
            }
            created
        }
        if (token !== requested) return
        if (current.reset.getAndSet(false)) current.publisher = null
        val state = when (current.provider.service.connectionStatus) {
            ConnectionStatus.CONNECTED -> LyriconProviderConnection.CONNECTED
            ConnectionStatus.CONNECTING -> LyriconProviderConnection.CONNECTING
            else -> LyriconProviderConnection.DISCONNECTED
        }
        status(state)
        if (state != LyriconProviderConnection.CONNECTED) {
            mutableLines.value = null
            current.publisher = null
            latest = null
            return
        }
        val frame = latest ?: return
        val out = current.publisher ?: LyriconPublisher(current.provider.player).also { current.publisher = it }
        out.publish(frame, SystemClock.elapsedRealtime())
        mutableLines.value = if (frame.song == null) null else out.lineCount
    }

    private fun status(next: LyriconProviderConnection) {
        if (mutableConnection.value == next) return
        mutableConnection.value = next
        AppJournal.activity("ISLAND_STATE", "lyricon=" + next.name)
    }
}

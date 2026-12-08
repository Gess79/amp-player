package io.github.gess79.amp.ui.nowplaying

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.gess79.amp.data.db.TrackEntity
import io.github.gess79.amp.data.library.LibraryRepository
import io.github.gess79.amp.data.settings.UserSettings
import io.github.gess79.amp.loudness.LoudnessRepository
import io.github.gess79.amp.playback.PlayerController
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

data class QueueInfo(
    val generation: Int,
    val progressLabel: String,
    val currentIndex: Int,
    val sourceId: String,
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class NowPlayingViewModel @Inject constructor(
    private val player: PlayerController,
    private val library: LibraryRepository,
    private val loudnessRepository: LoudnessRepository,
    settings: UserSettings,
) : ViewModel() {
    val playback = player.uiState

    val queueInfo: StateFlow<QueueInfo?> = player.shuffleState
        .map { persisted ->
            persisted?.queue?.let {
                QueueInfo(it.generation, it.progressLabel, it.currentIndex, it.sourceId)
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val queueTracks: StateFlow<List<TrackEntity>> = player.shuffleState
        .flatMapLatest { persisted ->
            flow {
                val ids = persisted?.queue?.trackIds.orEmpty()
                emit(if (ids.isEmpty()) emptyList() else library.getTracksByIds(ids))
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Peak envelope for the current track, only when the loudness scan already stored one. */
    val waveform: StateFlow<ByteArray?> = playback
        .flatMapLatest { ui ->
            val id = ui.mediaId?.toLongOrNull()
            if (id == null) {
                flow { emit(null) }
            } else {
                loudnessRepository.observe(id).flatMapLatest { entry ->
                    flow {
                        val track = library.getTrack(id)
                        val peaks = if (
                            track != null &&
                            entry != null &&
                            loudnessRepository.isWaveformCurrent(entry, track)
                        ) {
                            entry.waveform
                        } else {
                            null
                        }
                        emit(peaks)
                    }
                }
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val isFavorite: StateFlow<Boolean> = playback
        .flatMapLatest { ui ->
            flow {
                val id = ui.mediaId?.toLongOrNull()
                emit(if (id == null) false else library.isFavorite(id))
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    fun playPause() {
        player.playPause()
    }

    fun skipToNext() {
        player.skipToNext()
    }

    fun skipToPrevious() {
        player.skipToPrevious()
    }
    fun seekTo(ms: Long) = player.seekTo(ms)
    fun toggleFavorite() = player.toggleFavorite()
    fun toggleShuffle() = player.toggleShuffle()

    /** Milliseconds left on the sleep timer, or null when it is off. Ticks once a second. */
    val sleepRemainingMs: StateFlow<Long?> = settings.sleepTimerEndEpochMs
        .flatMapLatest { end ->
            flow {
                if (end == null) {
                    emit(null)
                    return@flow
                }
                while (true) {
                    val left = end - System.currentTimeMillis()
                    if (left <= 0L) {
                        emit(null)
                        return@flow
                    }
                    emit(left)
                    delay(1_000L)
                }
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun toggleSleepTimer() {
        val running = (sleepRemainingMs.value ?: 0L) > 0L
        player.setSleepTimerMinutes(if (running) 0 else 30)
    }

    val shuffleEnabled: StateFlow<Boolean> = player.shuffleState
        .map { it?.shuffleEnabled == true }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)
}

package com.offerpk.musicdownloader.podcast

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the Podcast screen shows for the Urdu language choice. */
sealed interface PodcastUrduState {
    data object Idle : PodcastUrduState
    data object LoadingCaptions : PodcastUrduState

    /** Captions found; the ~30 MB model is not on the phone yet. */
    data object ModelNeeded : PodcastUrduState
    data object DownloadingModel : PodcastUrduState
    data class Translating(val done: Int, val total: Int) :
        PodcastUrduState

    /**
     * Urdu sentences ready. [currentText] is the sentence at the
     * player clock (shown on screen, RTL); [voiceReady] false
     * means text-only because no Urdu TTS voice is installed.
     */
    data class Ready(
        val currentText: String?,
        val voiceReady: Boolean,
        val manualCaptions: Boolean,
        val voiceState: PodcastUrduSpeaker.State =
            if (voiceReady) {
                PodcastUrduSpeaker.State.READY
            } else {
                PodcastUrduSpeaker.State.VOICE_MISSING
            },
    ) : PodcastUrduState

    /** Honest fallback: original voice keeps playing, said plainly. */
    data class Fallback(val kind: PodcastUrduPolicy.Fallback) :
        PodcastUrduState
}

/**
 * Podcast Urdu (v3.67 Hissa 5) orchestrator: captions (manual
 * first, else auto original-language) -> on-phone ML Kit
 * translation -> Urdu TTS following the player clock. The
 * original voice is ducked only while Urdu truly speaks, and
 * restored on pause/stop/language change/fallback — the podcast
 * itself, its download, Library and categories are never touched.
 *
 * Sync is approximate by design (machine translation read aloud,
 * not dubbing): each sentence is spoken inside its video window,
 * late sentences are skipped rather than piled up, and a seek,
 * pause or speed change re-syncs from the new position.
 */
class PodcastUrduController(
    context: Context,
    /** Apply a volume to the podcast player (1f = original). */
    private val setOriginalVolume: (Float) -> Unit,
) {
    private val appContext = context.applicationContext
    private val fetcher = PodcastCaptionFetcher(appContext)
    private val translator = PodcastUrduTranslator()

    // v4.33: verified translations persist in filesDir
    // (bounded, hash-checked, verdict-checked — see
    // PodcastUrduStore), so a restart reaches Ready with
    // no network instead of translating all over again.
    private val urduStore = PodcastUrduStore(
        File(appContext.filesDir, "podcast_urdu"),
    )
    private val speaker = PodcastUrduSpeaker(appContext).also {
        it.onUtteranceDone = { restoreVolume() }
    }
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main,
    )

    private val _state =
        MutableStateFlow<PodcastUrduState>(PodcastUrduState.Idle)
    val state: StateFlow<PodcastUrduState> = _state.asStateFlow()

    private var job: Job? = null
    // v3.98 generation token: a superseded episode's async
    // work must never publish over the new episode.
    private var generation: Int = 0
    private fun current(gen: Int, id: String): Boolean =
        gen == generation && videoId == id
    private var videoId: String? = null

    /**
     * Episode Urdu is currently bound to, or null when idle
     * (v3.71): the activity-level driver starts Urdu only
     * when this differs from the playing episode, so a
     * Fallback (no captions / model missing) is never
     * retried in a loop by the tick driver.
     */
    val activeVideoId: String? get() = videoId
    private var sentences: List<CaptionSentence> = emptyList()
    private var urduTexts: List<String> = emptyList()
    private var manualCaptions: Boolean = false
    private var volumeChoice: PodcastOriginalVolume =
        PodcastOriginalVolume.MUTED
    private var lastPositionMs: Long = -1L
    private var lastVoiceCheckMs: Long = 0L
    private var lastTickRealMs: Long = 0L
    // v4.38: speed at the previous tick, so a mid-sentence
    // speed change re-rates the speaking sentence once.
    private var lastSpeed: Float = 1f
    private var ducked: Boolean = false

    // Translated sentences remembered for this app session only,
    // so replaying the same podcast does not translate twice.
    // Bounded LRU (v3.98): 3 episodes, manual flag kept with
    // the entry so a replay never shows the last flag.
    private data class CachedUrdu(
        val sentences: List<CaptionSentence>,
        val urdu: List<String>,
        val manual: Boolean,
    )
    private val sessionCache =
        object : LinkedHashMap<String, CachedUrdu>(4, 0.75f, true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<String, CachedUrdu>,
            ): Boolean = size > 3
        }

    fun setVolumeChoice(choice: PodcastOriginalVolume) {
        volumeChoice = choice
        if (ducked) setOriginalVolume(choice.volume)
    }

    /** Begin (or restart) Urdu for [videoId]. Original keeps playing. */
    fun start(videoId: String, choice: PodcastOriginalVolume) {
        if (this.videoId == videoId &&
            _state.value !is PodcastUrduState.Idle &&
            _state.value !is PodcastUrduState.Fallback
        ) {
            setVolumeChoice(choice)
            return
        }
        stopSpeech(restoreVolume = true)
        generation++
        val gen = generation
        this.videoId = videoId
        volumeChoice = choice
        sentences = emptyList()
        urduTexts = emptyList()
        lastPositionMs = -1L
        job?.cancel()
        _state.value = PodcastUrduState.LoadingCaptions
        job = scope.launch { prepare(videoId, gen, userPressedDownload = false) }
    }

    /**
     * The user pressed "download the Urdu model": only then, and
     * only on an unmetered connection, may ~30 MB move.
     */
    fun downloadModel() {
        val id = videoId ?: return
        if (!PodcastUrduPolicy.mayDownloadModel(
                userPressedDownload = true,
                unmeteredConnection = isUnmetered(),
            )
        ) {
            _state.value = PodcastUrduState.Fallback(
                PodcastUrduPolicy.Fallback.MODEL_MISSING,
            )
            return
        }
        job?.cancel()
        generation++
        val gen = generation
        _state.value = PodcastUrduState.DownloadingModel
        job = scope.launch {
            translator.downloadModel()
                .onSuccess {
                    if (current(gen, id)) {
                        prepare(id, gen, userPressedDownload = true)
                    }
                }
                .onFailure {
                    if (current(gen, id)) {
                        _state.value = PodcastUrduState.Fallback(
                            PodcastUrduPolicy.Fallback.MODEL_MISSING,
                        )
                    }
                }
        }
    }

    private suspend fun prepare(
        id: String,
        gen: Int,
        userPressedDownload: Boolean,
    ) {
        sessionCache[id]?.let { cached ->
            sentences = cached.sentences
            urduTexts = cached.urdu
            manualCaptions = cached.manual
            publishReady(currentText = null)
            return
        }
        // v4.33: disk before network. A hit was saved only
        // after the Urdu verdict passed and decode re-checks
        // verdict + caption hash, so Ready here is the same
        // verified text, just without the fetch/translate.
        // A corrupt/oversize/stale file is a clean miss.
        val stored = withContext(Dispatchers.IO) {
            urduStore.load(id)
        }
        if (!current(gen, id)) return
        if (stored != null) {
            sentences = stored.sentences
            urduTexts = stored.urdu
            manualCaptions = stored.manual
            sessionCache[id] = CachedUrdu(
                sentences, urduTexts, manualCaptions,
            )
            publishReady(currentText = null)
            return
        }
        val result = fetcher.fetch(id)
        if (!current(gen, id)) return
        when (result) {
            is CaptionFetchResult.NoCaptions -> {
                _state.value = PodcastUrduState.Fallback(
                    PodcastUrduPolicy.Fallback.NO_CAPTIONS,
                )
            }
            is CaptionFetchResult.Failed -> {
                _state.value = PodcastUrduState.Fallback(
                    PodcastUrduPolicy.Fallback.FAILED,
                )
            }
            is CaptionFetchResult.Found -> {
                sentences = result.sentences
                manualCaptions = result.manual
                if (result.alreadyUrdu) {
                    // Creator's own Urdu captions: no model
                    // needed — but only after the same verdict
                    // translated text must pass (v4.04). A
                    // mislabelled English/Roman/Arabic track
                    // falls through to honest translation.
                    val texts = result.sentences.map { it.text }
                    // v4.10: same verdict the fetcher used —
                    // a creator's manual Urdu track is not
                    // re-judged by the strict translated-text
                    // letter guard here.
                    if (PodcastUrduPolicy
                            .captionUsableForAttempt(
                                alreadyUrdu = true,
                                texts = texts,
                                manual = result.manual,
                            )
                    ) {
                        urduTexts = texts
                        sessionCache[id] = CachedUrdu(
                            sentences, urduTexts, manualCaptions,
                        )
                        // Verdict passed above: safe to persist.
                        persistUrdu(id, alreadyUrdu = true)
                        publishReady(currentText = null)
                        return
                    }
                }
                if (!translator.isModelDownloaded()) {
                    _state.value = if (userPressedDownload) {
                        PodcastUrduState.Fallback(
                            PodcastUrduPolicy.Fallback.MODEL_MISSING,
                        )
                    } else {
                        PodcastUrduState.ModelNeeded
                    }
                    return
                }
                translateAll(id, gen)
            }
        }
    }

    /**
     * Translate progressively (v4.33): the window around
     * the player's current position first, so Ready can
     * publish — and Urdu can speak — near where the user
     * actually is, while the rest of the episode finishes
     * in the background. Sentences not yet translated keep
     * their original text on screen and are never spoken
     * (the tick script-checks before speaking, exactly as
     * for a failed sentence). A seek re-prioritises what
     * is left around the new position.
     *
     * Verdicts are unchanged: Ready publishes early only
     * when the sentences done so far pass the same Urdu
     * verdict, and session/disk caching still waits for
     * the FULL set to pass — a window that passed while
     * the whole failed stays on screen for this play but
     * is never cached as poison. When no window passes,
     * behaviour is exactly the old one: Translating until
     * the end, then Ready or honest Fallback.
     */
    private suspend fun translateAll(id: String, gen: Int) {
        val total = sentences.size
        val center = PodcastUrduPolicy
            .sentenceIndexAt(sentences, lastPositionMs)
            .coerceAtLeast(0)
        var remaining = PodcastUrduWindowPolicy
            .translationOrder(total, center)
            .toMutableList()
        val translated = sentences.map { it.text }.toMutableList()
        val done = BooleanArray(total)
        var doneCount = 0
        var readyPublished = false
        var lastCenter = center
        _state.value = PodcastUrduState.Translating(0, total)
        while (remaining.isNotEmpty()) {
            if (!current(gen, id)) return
            val index = remaining.removeAt(0)
            // A sentence that fails keeps its original text on
            // screen; it is never spoken as fake Urdu (tick
            // checks the script before speaking).
            translated[index] =
                translator.translate(sentences[index].text)
                    .getOrDefault(sentences[index].text)
            done[index] = true
            doneCount++
            if (doneCount % 10 == 0 || remaining.isEmpty()) {
                if (!current(gen, id)) return
                if (!readyPublished &&
                    doneCount >=
                    PodcastUrduWindowPolicy.WINDOW_SIZE
                ) {
                    val doneTexts = translated.filterIndexed {
                        i, _ -> done[i]
                    }
                    if (PodcastUrduPolicy
                            .urduTranslationUsable(doneTexts)
                    ) {
                        urduTexts = translated.toList()
                        publishReady(currentText = null)
                        readyPublished = true
                    }
                }
                if (readyPublished) {
                    // Fill in behind the speaking window.
                    urduTexts = translated.toList()
                } else {
                    _state.value = PodcastUrduState.Translating(
                        doneCount, total,
                    )
                }
                // Seek during translation: what is left
                // re-orders around the new position.
                val newCenter = PodcastUrduPolicy
                    .sentenceIndexAt(sentences, lastPositionMs)
                if (newCenter >= 0 && newCenter != lastCenter &&
                    !done[newCenter]
                ) {
                    remaining = PodcastUrduWindowPolicy
                        .reorderRemaining(remaining, newCenter)
                        .toMutableList()
                    lastCenter = newCenter
                }
            }
        }
        if (!current(gen, id)) return
        // Verdict before cache (v3.99): mostly-English
        // output is a failure the user can retry, never
        // "Urdu" on screen and never cached poison.
        if (!PodcastUrduPolicy.urduTranslationUsable(translated)) {
            if (readyPublished) {
                // The window the user is hearing genuinely
                // passed; keep it for this play, cache
                // nothing, so a replay retranslates honestly.
                urduTexts = translated.toList()
            } else {
                urduTexts = emptyList()
                _state.value = PodcastUrduState.Fallback(
                    PodcastUrduPolicy.Fallback.FAILED,
                )
            }
            return
        }
        urduTexts = translated.toList()
        sessionCache[id] = CachedUrdu(sentences, urduTexts, manualCaptions)
        persistUrdu(id, alreadyUrdu = false)
        if (!readyPublished) publishReady(currentText = null)
    }

    /**
     * Persist the verified translation for [id] (v4.33).
     * Called ONLY after the Urdu verdict has passed; the
     * store re-checks verdict + caption hash before any
     * byte lands. Fire-and-forget on IO: a disk failure
     * only means the next play translates again.
     */
    private fun persistUrdu(id: String, alreadyUrdu: Boolean) {
        val entry = PodcastUrduStorePolicy.entry(
            videoId = id,
            manual = manualCaptions,
            alreadyUrdu = alreadyUrdu,
            sentences = sentences,
            urdu = urduTexts,
            savedAtMs = System.currentTimeMillis(),
        )
        scope.launch(Dispatchers.IO) { urduStore.save(entry) }
    }

    private fun publishReady(currentText: String?) {
        val voiceReady =
            speaker.refreshVoice() == PodcastUrduSpeaker.State.READY
        _state.value = PodcastUrduState.Ready(
            currentText = currentText,
            voiceReady = voiceReady,
            manualCaptions = manualCaptions,
            voiceState = speaker.state,
        )
        if (!voiceReady &&
            speaker.state == PodcastUrduSpeaker.State.VOICE_MISSING
        ) {
            // Text still shows; the screen adds the install path.
            // Original volume stays full — nothing is ducked for
            // a voice that cannot speak.
            restoreVolume()
        }
    }

    /**
     * Player clock tick from the screen. Drives the on-screen
     * Urdu sentence and the voice; pause/seek/speed all land
     * here, so Urdu follows the same transport as the original.
     */
    fun onTick(positionMs: Long, isPlaying: Boolean, speed: Float) {
        val ready = _state.value as? PodcastUrduState.Ready ?: run {
            lastPositionMs = positionMs
            lastTickRealMs = System.currentTimeMillis()
            return
        }
        val now = System.currentTimeMillis()
        val seeked = PodcastUrduPolicy.isSeekJump(
            lastPositionMs, positionMs, now - lastTickRealMs, speed,
        )
        val previousSpeed = lastSpeed
        lastSpeed = speed
        lastPositionMs = positionMs
        lastTickRealMs = now
        val index = PodcastUrduPolicy.currentSentenceIndexAt(
            sentences, positionMs,
        )
        val currentText = urduTexts.getOrNull(index)
        if (currentText != ready.currentText) {
            _state.value = ready.copy(currentText = currentText)
        }
        if (!isPlaying) {
            stopSpeech(restoreVolume = true)
            return
        }
        // The user may have just installed Urdu voice data and
        // come back: re-check (throttled) so text-only mode
        // turns into speech without restarting the podcast.
        if (ready.voiceReady &&
            now - lastVoiceCheckMs > 60_000L
        ) {
            lastVoiceCheckMs = now
            if (speaker.refreshVoice() !=
                PodcastUrduSpeaker.State.READY
            ) {
                _state.value = ready.copy(
                    voiceReady = false,
                    voiceState = speaker.state,
                )
                restoreVolume()
                return
            }
        }
        if (!ready.voiceReady && now - lastVoiceCheckMs > 5_000L) {
            lastVoiceCheckMs = now
            if (speaker.refreshVoice() ==
                PodcastUrduSpeaker.State.READY
            ) {
                _state.value = ready.copy(
                    voiceReady = true,
                    voiceState = PodcastUrduSpeaker.State.READY,
                )
                return
            }
        }
        if (seeked) speaker.stop()
        // v4.02: seek into a gap/untranslated sentence must
        // give the original voice back, never leave it ducked.
        if (!ready.voiceReady || index < 0) {
            if (seeked) restoreVolume()
            return
        }
        val text = urduTexts.getOrNull(index) ?: run {
            if (seeked) restoreVolume()
            return
        }
        // Never read an untranslated (Latin-script) sentence with
        // the Urdu voice and call it Urdu.
        if (!containsUrduScript(text)) {
            if (seeked) restoreVolume()
            return
        }
        // v4.38: speed changed while this sentence is
        // speaking — restart it at the new rate (TTS rate
        // does not reach a live utterance). A done
        // sentence never repeats for this; shouldSpeak
        // below stays the only start path otherwise.
        if (!seeked && PodcastUrduPolicy.shouldReRate(
                lastSpeed = previousSpeed,
                speed = speed,
                index = index,
                speakingIndex = speaker.speakingIndex,
                doneIndex = speaker.doneIndex,
                isPlaying = true,
            )
        ) {
            val rate = PodcastUrduPolicy.speechRate(
                sentences[index], text, speed,
            )
            if (speaker.speak(index, text, rate)) {
                ducked = true
                setOriginalVolume(volumeChoice.volume)
            }
            return
        }
        if (PodcastUrduPolicy.shouldSpeak(
                sentences, index, positionMs,
                isPlaying = true,
                speakingIndex = speaker.speakingIndex,
                doneIndex = speaker.doneIndex,
            )
        ) {
            val rate = PodcastUrduPolicy.speechRate(
                sentences[index], text, speed,
            )
            if (speaker.speak(index, text, rate)) {
                ducked = true
                setOriginalVolume(volumeChoice.volume)
            }
        }
    }

    /** Language switched back / podcast stopped / tab disposed. */
    fun stop() {
        generation++
        job?.cancel()
        stopSpeech(restoreVolume = true)
        videoId = null
        sentences = emptyList()
        urduTexts = emptyList()
        lastPositionMs = -1L
        lastSpeed = 1f
        _state.value = PodcastUrduState.Idle
    }

    fun shutdown() {
        stop()
        speaker.shutdown()
        translator.close()
        scope.cancel()
    }

    private fun stopSpeech(restoreVolume: Boolean) {
        speaker.stop()
        if (restoreVolume) restoreVolume()
    }

    private fun restoreVolume() {
        if (ducked) {
            ducked = false
            setOriginalVolume(1f)
        }
    }

    private fun isUnmetered(): Boolean {
        val manager = appContext.getSystemService(
            ConnectivityManager::class.java,
        ) ?: return false
        val network = manager.activeNetwork ?: return false
        val capabilities =
            manager.getNetworkCapabilities(network) ?: return false
        return capabilities.hasCapability(
            NetworkCapabilities.NET_CAPABILITY_NOT_METERED,
        )
    }

    companion object {
        /** Urdu/Arabic script block check for translated text. */
        fun containsUrduScript(text: String): Boolean =
            PodcastUrduPolicy.isMostlyUrduScript(text)
    }
}

package com.offerpk.musicdownloader.podcast

import android.content.Context
import android.content.Intent
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/**
 * Podcast Urdu (v3.67 Hissa 5): the phone's own Urdu voice
 * (Android TextToSpeech, ur-PK). This is machine translation
 * read aloud — never presented as dubbing. When the phone has
 * no Urdu voice data, [state] says so and the screen shows the
 * Urdu text plus the system install path instead of pretending.
 */
class PodcastUrduSpeaker(context: Context) {

    enum class State {
        /** Engine still starting. */
        STARTING,

        /** Urdu voice ready to speak. */
        READY,

        /** Engine works, but no Urdu voice data is installed. */
        VOICE_MISSING,

        /** No TTS engine on this phone at all. */
        UNAVAILABLE,
    }

    @Volatile
    var state: State = State.STARTING
        private set

    /** Sentence index currently being spoken, -1 when silent. */
    @Volatile
    var speakingIndex: Int = -1
        private set

    private var tts: TextToSpeech? = null
    private var readyCallback: ((State) -> Unit)? = null

    /** Called when the current sentence finishes/errors
     * (v3.94) so the controller restores original volume
     * instead of leaving it ducked between sentences. */
    var onUtteranceDone: (() -> Unit)? = null
    private var utteranceSeq = 0
    @Volatile private var failedIndex: Int = -1
    @Volatile private var consecutiveErrors: Int = 0

    /** Sentence that finished speaking (v4.07): the same
     *  window must not re-speak it. Cleared on stop/seek. */
    @Volatile
    var doneIndex: Int = -1
        private set
    @Volatile private var currentUtteranceId: String? = null

    init {
        tts = runCatching {
            TextToSpeech(context.applicationContext) { status ->
            state = if (status != TextToSpeech.SUCCESS) {
                State.UNAVAILABLE
            } else {
                applyUrduVoice()
            }
                readyCallback?.invoke(state)
            }
        }.getOrElse {
            state = State.UNAVAILABLE
            null
        }
        runCatching {
            tts?.setOnUtteranceProgressListener(
            object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit

                override fun onDone(utteranceId: String?) {
                    if (utteranceId == currentUtteranceId) {
                        consecutiveErrors = 0
                        doneIndex = speakingIndex
                        speakingIndex = -1
                        currentUtteranceId = null
                        onUtteranceDone?.invoke()
                    }
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    if (utteranceId == currentUtteranceId) {
                        // v4.06: do not retry same sentence
                        // every 250ms tick, volume flapping.
                        failedIndex = speakingIndex
                        consecutiveErrors++
                        if (PodcastUrduPolicy
                                .voiceMissingAfterErrors(
                                    consecutiveErrors,
                                )
                        ) {
                            state = State.VOICE_MISSING
                        }
                        speakingIndex = -1
                        currentUtteranceId = null
                        onUtteranceDone?.invoke()
                    }
                }
                },
            )
        }
    }

    private fun applyUrduVoice(): State {
        val engine = tts ?: return State.UNAVAILABLE
        // v4.00: only documented available results are READY.
        // An unexpected/error result is never false-ready, and
        // the system-default/Hindi voice is never selected.
        val result = runCatching {
            engine.setLanguage(Locale("ur", "PK"))
        }.getOrDefault(TextToSpeech.ERROR)
        if (!languageAvailable(result)) {
            val generic = runCatching {
                engine.setLanguage(Locale("ur"))
            }.getOrDefault(TextToSpeech.ERROR)
            if (!languageAvailable(generic)) return State.VOICE_MISSING
        }
        // Prefer ur-PK, then generic ur, then another
        // country's Urdu (v3.99); first-listed used to let
        // ur-IN beat the Pakistani voice. Hindi never.
        runCatching {
            val voices = engine.voices?.toList().orEmpty()
            val index = PodcastUrduPolicy.chooseUrduVoiceIndex(
                voices.map { it.locale.toLanguageTag() },
            )
            if (index >= 0) engine.voice = voices[index]
        }
        return State.READY
    }

    /** Re-check after the user returns from voice-data install. */
    fun refreshVoice(): State {
        if (tts != null && state != State.STARTING) {
            state = applyUrduVoice()
            if (state == State.READY) {
                consecutiveErrors = 0
            }
        }
        return state
    }

    fun onReady(callback: (State) -> Unit) {
        readyCallback = callback
        if (state != State.STARTING) callback(state)
    }

    /**
     * Speak one Urdu sentence now, replacing whatever was being
     * said (QUEUE_FLUSH): sync matters more than finishing a
     * stale sentence. Returns false when no Urdu voice exists.
     */
    fun speak(index: Int, text: String, rate: Float): Boolean {
        val engine = tts ?: return false
        if (state != State.READY || text.isBlank()) return false
        if (index == failedIndex) return false
        if (index != failedIndex) failedIndex = -1
        runCatching {
            engine.setSpeechRate(rate.coerceIn(0.5f, 2.5f))
        }
        speakingIndex = index
        val utteranceId = "urdu-${++utteranceSeq}-$index"
        currentUtteranceId = utteranceId
        val result = runCatching {
            engine.speak(
                text,
                TextToSpeech.QUEUE_FLUSH,
                null,
                utteranceId,
            )
        }.getOrDefault(TextToSpeech.ERROR)
        if (result != TextToSpeech.SUCCESS) {
            failedIndex = index
            consecutiveErrors++
            if (PodcastUrduPolicy.voiceMissingAfterErrors(
                    consecutiveErrors,
                )
            ) {
                state = State.VOICE_MISSING
            }
            speakingIndex = -1
            currentUtteranceId = null
            return false
        }
        return true
    }

    fun stop() {
        // Seek/stop re-arms sentences: seek-back may speak
        // the same sentence again, honestly.
        doneIndex = -1
        failedIndex = -1
        speakingIndex = -1
        currentUtteranceId = null
        runCatching { tts?.stop() }
    }

    fun shutdown() {
        stop()
        runCatching { tts?.shutdown() }
        tts = null
        state = State.UNAVAILABLE
    }

    companion object {
        /** Pure TTS language-result classification (v4.00). */
        fun languageAvailable(result: Int): Boolean =
            result == TextToSpeech.LANG_AVAILABLE ||
                result == TextToSpeech.LANG_COUNTRY_AVAILABLE ||
                result == TextToSpeech.LANG_COUNTRY_VAR_AVAILABLE

        /** System screen that installs missing TTS voice data. */
        fun installVoiceIntent(): Intent =
            Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA)
    }
}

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
    @Volatile private var currentUtteranceId: String? = null

    init {
        tts = TextToSpeech(context.applicationContext) { status ->
            state = if (status != TextToSpeech.SUCCESS) {
                State.UNAVAILABLE
            } else {
                applyUrduVoice()
            }
            readyCallback?.invoke(state)
        }
        tts?.setOnUtteranceProgressListener(
            object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit

                override fun onDone(utteranceId: String?) {
                    if (utteranceId == currentUtteranceId) {
                        speakingIndex = -1
                        currentUtteranceId = null
                        onUtteranceDone?.invoke()
                    }
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    if (utteranceId == currentUtteranceId) {
                        speakingIndex = -1
                        currentUtteranceId = null
                        onUtteranceDone?.invoke()
                    }
                }
            },
        )
    }

    private fun applyUrduVoice(): State {
        val engine = tts ?: return State.UNAVAILABLE
        val urduPk = Locale("ur", "PK")
        val result = engine.setLanguage(urduPk)
        if (result == TextToSpeech.LANG_MISSING_DATA ||
            result == TextToSpeech.LANG_NOT_SUPPORTED
        ) {
            // Some engines carry generic "ur" without the PK tag.
            val generic = engine.setLanguage(Locale("ur"))
            if (generic == TextToSpeech.LANG_MISSING_DATA ||
                generic == TextToSpeech.LANG_NOT_SUPPORTED
            ) {
                return State.VOICE_MISSING
            }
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
        if (state == State.VOICE_MISSING) {
            state = applyUrduVoice()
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
        engine.setSpeechRate(rate.coerceIn(0.5f, 2.5f))
        speakingIndex = index
        val utteranceId = "urdu-${++utteranceSeq}-$index"
        currentUtteranceId = utteranceId
        val result = engine.speak(
            text,
            TextToSpeech.QUEUE_FLUSH,
            null,
            utteranceId,
        )
        if (result != TextToSpeech.SUCCESS) {
            speakingIndex = -1
            currentUtteranceId = null
            return false
        }
        return true
    }

    fun stop() {
        speakingIndex = -1
        currentUtteranceId = null
        tts?.stop()
    }

    fun shutdown() {
        stop()
        tts?.shutdown()
        tts = null
        state = State.UNAVAILABLE
    }

    companion object {
        /** System screen that installs missing TTS voice data. */
        fun installVoiceIntent(): Intent =
            Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA)
    }
}

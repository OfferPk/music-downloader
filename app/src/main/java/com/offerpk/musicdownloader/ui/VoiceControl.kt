package com.offerpk.musicdownloader.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.data.EffectiveAppLanguage
import com.offerpk.musicdownloader.playback.VoiceCommandParser
import com.offerpk.musicdownloader.playback.VoiceParseResult

/** What the user is told after a voice command (toast + TalkBack). */
data class VoiceFeedback(
    @StringRes val messageRes: Int,
    val argument: String? = null,
    /** v4.05: localized argument (category label). */
    @StringRes val argumentRes: Int? = null,
    /** v4.52: second argument (named-play denial). */
    val secondArgument: String? = null,
    @StringRes val secondArgumentRes: Int? = null,
)

/**
 * Named-play denial feedback (v4.52 Core 7):
 * when a section scoped the search, the denial
 * names that section — "not found in the Naat
 * section" — in both languages, so the driver
 * knows where was searched and that Songs /
 * Naat / Qawwali were never mixed to find it.
 * Unscoped keeps the plain denial of before.
 */
internal fun namedPlayDenialFeedback(
    query: String,
    scope: com.offerpk.musicdownloader.data
        .ContentCategory?,
    ambiguous: Boolean,
): VoiceFeedback = if (scope != null) {
    VoiceFeedback(
        if (ambiguous) {
            R.string.v452c_voice_named_ambiguous_section
        } else {
            R.string.v452c_voice_named_not_found_section
        },
        argument = query,
        secondArgumentRes = scope.labelRes,
    )
} else {
    VoiceFeedback(
        if (ambiguous) {
            R.string.v451c_voice_named_ambiguous
        } else {
            R.string.v451c_voice_named_not_found
        },
        argument = query,
    )
}

/**
 * Exactly-once listening session (v4.44). [begin] succeeds
 * only from idle; [end] succeeds only once per begun
 * session. Every exit — result, error, start failure, or
 * the button leaving composition while listening (tab
 * switch, car exit) — goes through [end], so the caller's
 * ducked music is restored exactly once: never stranded
 * paused, never resumed twice by a stale callback that
 * arrives after dispose.
 */
internal class VoiceListeningSession {
    private var active = false

    fun begin(): Boolean {
        if (active) return false
        active = true
        return true
    }

    fun end(): Boolean {
        if (!active) return false
        active = false
        return true
    }

    val isActive: Boolean get() = active
}

/**
 * Voice control button (v2.86): one big microphone target for the
 * Library and Car Mode, so play / pause / next / section /
 * favourites can be done without reading or typing — driving
 * safe, and usable with low vision. Listening starts only from
 * this tap and only with the microphone permission, which is
 * asked for here and nowhere else; the app stores no audio and
 * no transcript. Recognition itself is the phone's speech
 * service (which may work online or offline depending on the
 * phone); only its text guesses reach the pure parser, and the
 * parser's closed, non-destructive command set decides what —
 * if anything — happens. Every outcome is confirmed with a
 * toast and a polite live-region line for TalkBack.
 *
 * [onListeningStart] / [onListeningEnd] let the caller duck the
 * music while listening and restore it afterwards; the result
 * is delivered to [onResult] before [onListeningEnd].
 */
@Composable
fun VoiceCommandButton(
    onResult: (VoiceParseResult) -> VoiceFeedback,
    onListeningStart: () -> Unit,
    onListeningEnd: (VoiceParseResult?) -> Unit,
    modifier: Modifier = Modifier,
    big: Boolean = false,
) {
    val context = LocalContext.current
    var listening by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<VoiceFeedback?>(null) }
    val latestResult by rememberUpdatedState(onResult)
    val latestStart by rememberUpdatedState(onListeningStart)
    val latestEnd by rememberUpdatedState(onListeningEnd)

    val recognizer = remember {
        // A speech service that cannot even be created
        // reads as unavailable, never as a crash.
        runCatching {
            if (SpeechRecognizer.isRecognitionAvailable(context)) {
                SpeechRecognizer.createSpeechRecognizer(context)
            } else {
                null
            }
        }.getOrNull()
    }
    val session = remember { VoiceListeningSession() }
    DisposableEffect(recognizer) {
        onDispose {
            // Leaving while listening (v4.44): end the
            // session exactly once so the ducked music
            // resumes instead of staying paused with no
            // button left to restore it.
            if (session.end()) latestEnd(null)
            recognizer?.destroy()
        }
    }

    fun showFeedback(feedback: VoiceFeedback) {
        status = feedback
        val argument = feedback.argument
            ?: feedback.argumentRes?.let { context.getString(it) }
        val second = feedback.secondArgument
            ?: feedback.secondArgumentRes?.let {
                context.getString(it)
            }
        val text = when {
            argument != null && second != null ->
                context.getString(
                    feedback.messageRes, argument, second,
                )
            argument != null -> context.getString(
                feedback.messageRes, argument,
            )
            else -> context.getString(feedback.messageRes)
        }
        Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
    }

    fun startListening() {
        val speech = recognizer
        if (speech == null) {
            showFeedback(VoiceFeedback(R.string.voice_unavailable))
            return
        }
        if (!session.begin()) return
        listening = true
        status = VoiceFeedback(R.string.voice_listening)
        latestStart()
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .apply {
                putExtra(
                    RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
                )
                // v4.39: the app language the user chose
                // decides what the service expects (Phone
                // still follows the phone); the parser
                // accepts English, Roman Urdu and Urdu
                // script either way.
                putExtra(
                    RecognizerIntent.EXTRA_LANGUAGE,
                    EffectiveAppLanguage.languageTag(),
                )
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            }
        // A start that throws (v4.44) ends the session
        // exactly once: feedback shown, ducked music
        // restored, button back to idle — the same exit
        // as a recognition error, never a stuck pause.
        runCatching { speech.startListening(intent) }
            .onFailure {
                if (session.end()) {
                    listening = false
                    showFeedback(
                        VoiceFeedback(R.string.voice_error_generic),
                    )
                    latestEnd(null)
                }
            }
    }

    fun stopListening() {
        val speech = recognizer ?: return
        runCatching { speech.stopListening() }
            .onFailure {
                if (session.end()) {
                    listening = false
                    showFeedback(
                        VoiceFeedback(R.string.voice_error_generic),
                    )
                    latestEnd(null)
                }
            }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            startListening()
        } else {
            showFeedback(
                VoiceFeedback(R.string.voice_permission_denied),
            )
        }
    }

    DisposableEffect(recognizer) {
        recognizer?.setRecognitionListener(
            object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onPartialResults(partial: Bundle?) {}
                override fun onEvent(
                    eventType: Int,
                    params: Bundle?,
                ) {
                }

                override fun onResults(results: Bundle?) {
                    // Stale callback after dispose/failure:
                    // the session already ended exactly
                    // once; never resume or report twice.
                    if (!session.end()) return
                    listening = false
                    val hypotheses = results
                        ?.getStringArrayList(
                            SpeechRecognizer.RESULTS_RECOGNITION,
                        )
                        .orEmpty()
                    val result =
                        VoiceCommandParser.parseAll(hypotheses)
                    showFeedback(latestResult(result))
                    latestEnd(result)
                }

                override fun onError(error: Int) {
                    if (!session.end()) return
                    listening = false
                    val messageRes = when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH,
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT,
                        -> R.string.voice_error_no_match
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                            R.string.voice_permission_denied
                        else -> R.string.voice_error_generic
                    }
                    showFeedback(VoiceFeedback(messageRes))
                    latestEnd(null)
                }
            },
        )
        onDispose { }
    }

    Column(modifier = modifier.fillMaxWidth()) {
        val label = stringResource(
            if (listening) {
                R.string.voice_listening
            } else {
                R.string.voice_button
            },
        )
        Button(
            onClick = {
                when {
                    listening -> stopListening()
                    ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.RECORD_AUDIO,
                    ) == PackageManager.PERMISSION_GRANTED ->
                        startListening()
                    else -> permissionLauncher.launch(
                        Manifest.permission.RECORD_AUDIO,
                    )
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .height(if (big) 88.dp else 72.dp)
                .semantics { contentDescription = label },
        ) {
            Icon(
                imageVector = Icons.Filled.Mic,
                contentDescription = null,
                modifier = Modifier.size(if (big) 40.dp else 32.dp),
            )
            Text(
                text = label,
                fontSize = if (big) 24.sp else 20.sp,
                modifier = Modifier.padding(start = 12.dp),
            )
        }
        Text(
            text = stringResource(R.string.voice_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp),
        )
        status?.let { feedback ->
            val argument = feedback.argument
                ?: feedback.argumentRes?.let {
                    stringResource(it)
                }
            val second = feedback.secondArgument
                ?: feedback.secondArgumentRes?.let {
                    stringResource(it)
                }
            Text(
                text = when {
                    argument != null && second != null ->
                        stringResource(
                            feedback.messageRes,
                            argument,
                            second,
                        )
                    argument != null -> stringResource(
                        feedback.messageRes,
                        argument,
                    )
                    else -> stringResource(
                        feedback.messageRes,
                    )
                },
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier
                    .padding(top = 4.dp)
                    .semantics {
                        liveRegion = LiveRegionMode.Polite
                    },
            )
        }
    }
}

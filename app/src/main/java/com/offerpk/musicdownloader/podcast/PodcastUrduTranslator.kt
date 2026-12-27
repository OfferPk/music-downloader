package com.offerpk.musicdownloader.podcast

import kotlinx.coroutines.CancellationException

import com.google.android.gms.tasks.Task
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Podcast Urdu (v3.67 Hissa 5): English -> Urdu translation ON
 * THE PHONE with ML Kit. No API key, no server, no per-use fee,
 * and the podcast text never leaves the device. The language
 * model (~30 MB for the pair) is downloaded only when the user
 * presses the download button on an unmetered (Wi-Fi)
 * connection — see [PodcastUrduPolicy.mayDownloadModel]; until
 * then the original voice plays and the screen says so plainly.
 *
 * APK cost was measured before choosing this (translate
 * 17.0.3 AAR, 2026-12-26): there is NO Play-services variant
 * of ML Kit Translate, so the native engine ships in the APK
 * — libtranslate_jni.so is 6.8 MB compressed for arm64-v8a
 * (6.0 MB armeabi-v7a) plus ~0.4 MB of classes, i.e. roughly
 * +7 MB on the arm64 split (39 MB at v3.66) and +13 MB on
 * the universal APK; the ~30 MB language model itself is
 * still the on-demand Wi-Fi download, not bundled. Lighter
 * alternatives were rejected with reason: YouTube's
 * auto-translated Urdu captions rate-limit (429) and were
 * ruled out by the workplan, and no other proven on-device
 * English->Urdu engine exists without a heavier runtime.
 * If the model download or Play services is unavailable,
 * every call here fails cleanly and the caller falls back to
 * the original voice — never a silent fake Urdu claim.
 */
class PodcastUrduTranslator {

    private val options = TranslatorOptions.Builder()
        .setSourceLanguage(TranslateLanguage.ENGLISH)
        .setTargetLanguage(TranslateLanguage.URDU)
        .build()

    private var translator: Translator? = null

    private fun client(): Translator =
        translator ?: Translation.getClient(options)
            .also { translator = it }

    /** True when both language models are already on the phone. */
    suspend fun isModelDownloaded(): Boolean {
        val manager = RemoteModelManager.getInstance()
        val english = TranslateRemoteModel.Builder(
            TranslateLanguage.ENGLISH,
        ).build()
        val urdu = TranslateRemoteModel.Builder(
            TranslateLanguage.URDU,
        ).build()
        return try {
            manager.isModelDownloaded(english).await() &&
                manager.isModelDownloaded(urdu).await()
        } catch (e: CancellationException) {
            throw e // v3.98: never swallow cancellation
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Download the model. The caller has already checked the
     * user's press + unmetered connection; requireWifi() is set
     * here too so a connection change mid-download cannot move
     * 30 MB onto mobile data.
     */
    suspend fun downloadModel(): Result<Unit> = try {
        val conditions = DownloadConditions.Builder()
            .requireWifi()
            .build()
        client().downloadModelIfNeeded(conditions).await()
        Result.success(Unit)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Result.failure(e)
    }

    /** Translate one sentence; failure keeps the original text.
     *  Cancellation is rethrown (v3.98) so a superseded episode
     *  can never publish over the new one. */
    suspend fun translate(text: String): Result<String> = try {
        Result.success(client().translate(text).await())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Result.failure(e)
    }

    fun close() {
        translator?.close()
        translator = null
    }

    private suspend fun <T> Task<T>.await(): T =
        suspendCancellableCoroutine { cont ->
            addOnSuccessListener { value ->
                if (cont.isActive) cont.resume(value)
            }
            addOnFailureListener { error ->
                if (cont.isActive) cont.resumeWithException(error)
            }
            addOnCanceledListener {
                if (cont.isActive) {
                    cont.resumeWithException(
                        IllegalStateException("cancelled"),
                    )
                }
            }
        }
}

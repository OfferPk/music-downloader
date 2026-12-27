package com.offerpk.musicdownloader.download

/**
 * YouTube player clients, tried in order whenever yt-dlp talks to
 * YouTube (downloads, search, preview streams).
 *
 * Why a list, not one client: YouTube sometimes answers a client
 * with formats that have no URL at all — its SABR-only streaming
 * experiment (yt-dlp issue 12482). The attempt then fails with
 * "Requested format is not available" even though the video is fine,
 * and retrying the same link later may work (the experiment varies
 * per session). When one client fails that way, the next client is
 * tried instead of failing the download.
 *
 * Order (v3.47, Chief's phone download kept failing while preview
 * played): the old chain was "android" + "tv_embedded" + default.
 * The android client now needs a PO token this app cannot supply,
 * so its formats are skipped or 403; tv_embedded was removed
 * upstream; and the default set leans on web clients that need a
 * JavaScript runtime the app does not bundle. The clients that
 * still return plain format URLs with neither a PO token nor a JS
 * runtime go first — visionos, web_embedded, android_vr, tv,
 * tv_samsung — then "android" (it can still answer search/preview
 * metadata), then no extractor args (null): yt-dlp's own default
 * tries its full client list and merges the formats, so a future
 * yt-dlp self-update can still rescue a link every named client
 * here fails. A client the bundled yt-dlp does not know yet fails
 * as "unsupported client", which is client-related, so the chain
 * simply moves on — an old extractor degrades, never dead-ends.
 *
 * "android_music" is deliberately NOT here. tv_embedded
 * stays out of the search/preview chain for the same
 * reason; the v3.54 download fallback below still tries
 * it once, in Chief's named order, and an unsupported-
 * client answer simply moves the chain on.
 */
object YoutubeClients {
    /** null = pass no --extractor-args; yt-dlp uses its own default. */
    val ORDERED: List<String?> = listOf(
        "visionos", "web_embedded", "android_vr", "tv",
        "tv_samsung", "android", null,
    )

    /**
     * Download chain after Chief's 2026-12-22 phone 403
     * (v3.54). The proven visionos client stays first so
     * the v3.50 success path does not regress; a 403 /
     * signature / nsig / PO-token refusal then walks the
     * exact fallback order Chief named: yt-dlp default,
     * android_vr, tv, tv_embedded, ios, then mweb.
     * tv_embedded may be unsupported by a given yt-dlp
     * build; that error is client-related, so the chain
     * moves on instead of dead-ending. Every entry is a
     * fresh extraction from the watch URL — a stream URL
     * from an earlier attempt is never reused.
     */
    val DOWNLOAD_ORDERED: List<String?> = listOf(
        "visionos", null, "android_vr", "tv",
        "tv_embedded", "ios", "mweb",
    )

    /** True for the refusal shapes that earn the fallback chain. */
    fun isForbiddenOrSignatureError(raw: String): Boolean {
        val lower = raw.lowercase()
        return listOf(
            "http error 403", "http 403", "403 forbidden",
            "status code 403", "status 403",
            "signature", "nsig", "po token",
            "proof of origin",
        ).any { it in lower }
    }

    /**
     * Certificate trouble is the only no-check-certificates
     * case (v4.04): exact failure phrases only. A bare "ssl"
     * or "tls" substring can occur in a title/token and must
     * never relax certificate checking.
     */
    fun isCertificateError(raw: String): Boolean {
        val lower = raw.lowercase()
        return listOf(
            "certificate_verify_failed",
            "certificate verify failed",
            "certificate verification failed",
            "ssl certificate problem",
            "ssl: certificate",
            "tls handshake failed",
            "self signed certificate",
            "self-signed certificate",
            "certificate has expired",
            "unable to get local issuer certificate",
            "cert_verify_failed",
        ).any { it in lower }
    }

    /**
     * Options for one download attempt (v3.54), pure for
     * tests. Only the final fallback attempt clears the
     * player cache (once) and forces the m4a-first
     * selector; certificate checking is relaxed only
     * when the previous failure actually named a
     * certificate/SSL problem.
     */
    data class AttemptOptions(
        val clearPlayerCache: Boolean,
        val forceM4aSelector: Boolean,
        val noCheckCertificates: Boolean,
    )

    fun attemptOptions(
        clientIndex: Int,
        previousRawError: String?,
        hasCookies: Boolean = false,
    ): AttemptOptions {
        val last = clientIndex ==
            DOWNLOAD_ORDERED.lastIndex
        return AttemptOptions(
            clearPlayerCache = last,
            forceM4aSelector = last,
            // v4.07: certificate checking is NEVER relaxed
            // automatically. A certificate failure is the
            // classic fake-Wi-Fi/MITM signal; relaxing then
            // would let that network feed forged audio and
            // metadata. The honest error is shown instead.
            noCheckCertificates = false,
        )
    }

    /** The --extractor-args value for [client], or null for the default. */
    fun extractorArgs(client: String?): String? =
        client?.let { "youtube:player_client=$it" }

    /**
     * True when the error text looks like a player-client / format
     * problem that another client may fix — worth retrying with the
     * next client. Anything else (private video, age-restricted,
     * rate-limit, no internet) fails immediately, never retried.
     */
    fun isClientRelatedError(raw: String): Boolean {
        val lower = raw.lowercase()
        return listOf(
            "unsupported client",
            "missing a url",
            "sabr",
            "requested format is not available",
            "format is not available",
            "no video formats found",
            "unable to extract",
            // The app's own message when getInfo returns no usable
            // audio URL (formats came back without URLs — the SABR
            // signature above, seen from the other side).
            "no audio stream found",
            // v3.47: a client that wants a PO token or a JS
            // runtime this app cannot supply is a client
            // problem, not a dead link — the next client in
            // the chain may need neither.
            "po token",
            "proof of origin",
            "signature",
            "nsig",
            "javascript runtime",
            "js runtime",
            "no supported javascript",
        ).any { it in lower }
    }
}

/**
 * Which stream a song download asks for, and which files on
 * disk count as its audio (v3.47). Pure so the exact strings
 * are unit-tested: the info fetch and the download must ask
 * for the SAME selector — the info fetch used to send none,
 * so yt-dlp's default video+audio selector failed on SABR
 * sessions while preview (which always sent bestaudio)
 * played fine.
 */
object DownloadFormatPolicy {

    /** Format selector for one attempt. */
    fun selector(native: Boolean, format: String): String =
        if (native || format.lowercase() == "m4a") {
            "bestaudio[ext=m4a]/bestaudio/best"
        } else {
            "bestaudio/best"
        }

    /**
     * Containers yt-dlp may leave for a song's audio file.
     * webm/mp4/flac/wav joined in v3.47: the native fallback
     * saves opus-in-webm when no m4a exists, exit code 0,
     * and the old set made that finished song invisible —
     * "file missing" with the song sitting on disk.
     */
    val AUDIO_EXTENSIONS: Set<String> = setOf(
        "mp3", "m4a", "aac", "opus", "ogg",
        "webm", "mp4", "flac", "wav",
    )

    fun isAudioExtension(extension: String): Boolean =
        extension.lowercase() in AUDIO_EXTENSIONS
}

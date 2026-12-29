package com.offerpk.musicdownloader.update

import java.io.File

/**
 * Install-claim token (v4.44): the Later/validation
 * race. installUpdate / settings-return hash the
 * whole APK off-thread; while that ran, "Later"
 * (dismiss) returned the dialog to Idle — but the
 * validation then still published Failed /
 * NeedsPermission over Idle (dialog popping back),
 * deleted the kept APK on a Bad verdict, or even
 * launched the installer after the user said Later.
 * The old guard checked a download generation that
 * dismiss never bumped, and only at the last step.
 *
 * Now every install attempt claims a token first:
 * generation + the exact state it started from +
 * the exact file + the exact release (version code,
 * SHA-256, URL). The claim is rechecked under the
 * claim lock before EVERY state publish, file
 * delete, permission publish and installer launch.
 * Dismiss invalidates the generation; a new claim
 * supersedes the old one. Signing validation itself
 * is unchanged — this only decides whether its
 * result may still act.
 */
object InstallClaimPolicy {

    data class Claim(
        val generation: Long,
        val state: UpdateState,
        val filePath: String,
        val releaseVersionCode: Long,
        val releaseSha256: String,
        val releaseUrl: String,
    )

    fun claim(
        generation: Long,
        state: UpdateState,
        file: File,
        release: LatestRelease?,
    ): Claim = Claim(
        generation = generation,
        state = state,
        filePath = file.absolutePath,
        releaseVersionCode = release?.versionCode ?: -1L,
        releaseSha256 = release?.apkSha256.orEmpty(),
        releaseUrl = release?.apkUrl.orEmpty(),
    )

    /**
     * True only while this exact claim is still the
     * live one: same generation (no dismiss, no newer
     * claim), the state is still exactly the claimed
     * state, and the release is still exactly the
     * claimed release.
     */
    fun isLive(
        claim: Claim,
        currentGeneration: Long,
        currentState: UpdateState,
        currentRelease: LatestRelease?,
    ): Boolean =
        claim.generation > 0L &&
            claim.generation == currentGeneration &&
            currentState == claim.state &&
            claim.releaseVersionCode ==
            (currentRelease?.versionCode ?: -1L) &&
            claim.releaseSha256 ==
            currentRelease?.apkSha256.orEmpty() &&
            claim.releaseUrl ==
            currentRelease?.apkUrl.orEmpty()

    /** The file this claim may act on, exactly. */
    fun fileMatches(claim: Claim, file: File): Boolean =
        claim.filePath == file.absolutePath
}

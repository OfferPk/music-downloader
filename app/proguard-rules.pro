# Release R8 rules. Most libraries here (Compose, Coil, Media3, Room,
# youtubedl-boom >= 1.0.24) ship consumer rules of their own; the keeps
# below cover the reflection / JSON / generated-code paths this app
# actually relies on, so a future library update dropping its rules
# cannot silently break a release build.

# Readable stack traces from release crashes.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# v3.23: shrink only, no renaming yet. Class/member names stay
# exactly as written, so anything that reaches code by name —
# WorkManager's stored worker class names, Room's generated
# _Impl lookup, yt-dlp JSON mapping — keeps working while we
# prove the minified build on a real phone. Obfuscation can be
# its own later version once shrink is phone-verified.
-dontobfuscate

# --- WorkManager -----------------------------------------------------
# Workers are instantiated reflectively by class name (the name is
# also stored in WorkManager's own database for already-scheduled
# auto-backup / podcast-check / download-schedule work), so the
# (Context, WorkerParameters) constructor must survive shrinking
# even though no app code calls it directly.
-keep class * extends androidx.work.ListenableWorker {
    <init>(android.content.Context, androidx.work.WorkerParameters);
}

# --- yt-dlp (youtubedl-boom-lite + commons) ---------------------------
# VideoInfo is filled from yt-dlp's JSON output reflectively, and the
# library extracts/runs bundled Python/aria2c payloads by name. The
# wrapper is small; keep it whole rather than guess which members the
# JSON parser or the native side touches.
-keep class com.farimarwat.** { *; }
-dontwarn com.farimarwat.**
# v3.35 proof found this the hard way: first-run yt-dlp init
# unzips its payload through commons-compress, but R8 had shrunk
# ExtraFieldUtils (and friends) out of the release APK, so a
# fresh init died with NoClassDefFoundError in CI run
# 50686630547. Keep the whole unzip chain the library uses.
-keep class org.apache.commons.compress.** { *; }
-dontwarn org.apache.commons.compress.**
-keep class org.tukaani.** { *; }
-dontwarn org.tukaani.**

# --- Room -------------------------------------------------------------
# Room instantiates the generated "<Database>_Impl" (and DAO impls) by
# reflection from the database class name, so those names must survive
# obfuscation. Entities/DAOs are few; keep them whole.
-keep class * extends androidx.room.RoomDatabase { <init>(); }
-keep class **_Impl { *; }
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao interface * { *; }
-dontwarn androidx.room.paging.**

# --- Media3 (ExoPlayer + MediaSession / Android Auto) -----------------
# Media3 ships consumer rules; these additionally pin the session and
# player entry points the manifest-declared PlaybackService and the
# car/controller binder traffic go through, plus Parcelable CREATORs
# (MediaItem/MediaMetadata cross process boundaries to controllers).
-keep class androidx.media3.session.** { *; }
-keep class androidx.media3.exoplayer.ExoPlayer { *; }
-keep class androidx.media3.exoplayer.ExoPlayer$Builder { *; }
-keepclassmembers class * implements android.os.Parcelable {
    public static final ** CREATOR;
}
-dontwarn androidx.media3.**

# --- Kotlin / coroutines ----------------------------------------------
-keepattributes Signature, InnerClasses, EnclosingMethod
-keepclassmembers class kotlin.Metadata { public <methods>; }
-dontwarn kotlinx.coroutines.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

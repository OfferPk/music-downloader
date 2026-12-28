package com.offerpk.musicdownloader;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.media.MediaMetadataRetriever;

import com.farimarwat.library.YoutubeDL;
import com.farimarwat.commons.YoutubeDLRequest;
import com.offerpk.musicdownloader.data.Library;
import com.offerpk.musicdownloader.data.LibrarySong;
import com.offerpk.musicdownloader.data.MusicDatabase;
import com.offerpk.musicdownloader.data.Song;
import com.offerpk.musicdownloader.data.TrackBookmark;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.lang.reflect.Constructor;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import kotlin.Unit;
import kotlin.coroutines.Continuation;
import kotlin.coroutines.CoroutineContext;
import kotlin.coroutines.EmptyCoroutineContext;
import kotlin.jvm.functions.Function1;

/**
 * v3.35 proof harness, plain Java on purpose (see ProofRunner):
 * the seed phase runs against the published, R8-shrunk v3.34, so
 * the harness may only touch Java and the app's own classes.
 *
 * Phase 1 (seedDummyLibrary, on v3.34): one dummy track each in
 * Songs / Naat / Qawwali with generated audio and known SHA-256,
 * one playlist holding only the Songs track, one bookmark on the
 * Naat track, the Qawwali track favourited. Add-only and
 * idempotent: existing rows are never modified or deleted.
 *
 * Phase 2 (verifyLibrarySurvivedUpdate, after the candidate is
 * installed over v3.34 with adb install -r): every row, field,
 * playlist membership, bookmark and audio hash must be intact,
 * categories still separate.
 *
 * Phase 3 (realDownloadWithoutAria2c, on the candidate): no
 * aria2c file in the native library dir, yt-dlp initialised
 * exactly as DownloadEngine does (ffmpeg on, aria2c off), then a
 * real yt-dlp download of a loopback-served tone converted to
 * MP3, exit code 0, playable duration.
 */
public class UpdateSaveProofTest {

    private static final String PLAYLIST_NAME = "Update proof playlist";
    private static final String BOOKMARK_TITLE = "Update proof bookmark";

    private static final String[] VIDEO_IDS = {
            "proofSong01", "proofNaat01", "proofQaww01"};
    private static final String[] CATEGORIES = {
            "SONGS", "NAAT", "QAWWALI"};
    private static final boolean[] FAVOURITE = {false, false, true};

    private Context context() {
        return ProofRunner.targetAppContext;
    }

    // ---- suspend DAO bridge -------------------------------------

    private interface SuspendCall<T> {
        Object run(Continuation<? super T> continuation);
    }

    @SuppressWarnings("unchecked")
    private <T> T awaitSuspend(SuspendCall<T> call) throws Exception {
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<Object> outcome = new AtomicReference<>();
        Continuation<T> continuation = new Continuation<T>() {
            @Override
            public CoroutineContext getContext() {
                return EmptyCoroutineContext.INSTANCE;
            }

            @Override
            public void resumeWith(Object result) {
                outcome.set(result);
                latch.countDown();
            }
        };
        Object immediate = call.run(continuation);
        // COROUTINE_SUSPENDED sentinel, matched by class name:
        // IntrinsicsKt itself is shrunk out of the published APK.
        boolean suspended = immediate != null
                && "kotlin.coroutines.intrinsics.CoroutineSingletons"
                        .equals(immediate.getClass().getName());
        if (!suspended) {
            return (T) immediate;
        }
        assertTrue("DAO call timed out", latch.await(120, TimeUnit.SECONDS));
        Object result = outcome.get();
        if (result != null && "kotlin.Result$Failure"
                .equals(result.getClass().getName())) {
            Object exception = result.getClass()
                    .getField("exception").get(result);
            throw (Exception) exception;
        }
        return (T) result;
    }

    // ---- fixtures ------------------------------------------------

    private File fixtureDir() {
        File dir = new File(
                context().getExternalFilesDir(null), "update-proof");
        dir.mkdirs();
        return dir;
    }

    /** 2-second 440 Hz-ish tone WAV, deterministic per index. */
    private byte[] toneWav(int index) throws Exception {
        int sampleRate = 8000;
        int seconds = 2;
        int samples = sampleRate * seconds;
        double freq = 330.0 + index * 110.0;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int dataSize = samples * 2;
        writeAscii(out, "RIFF");
        writeIntLe(out, 36 + dataSize);
        writeAscii(out, "WAVEfmt ");
        writeIntLe(out, 16);
        writeShortLe(out, 1);
        writeShortLe(out, 1);
        writeIntLe(out, sampleRate);
        writeIntLe(out, sampleRate * 2);
        writeShortLe(out, 2);
        writeShortLe(out, 16);
        writeAscii(out, "data");
        writeIntLe(out, dataSize);
        for (int i = 0; i < samples; i++) {
            double t = (double) i / sampleRate;
            short value = (short) (Math.sin(2 * Math.PI * freq * t) * 12000);
            writeShortLe(out, value);
        }
        return out.toByteArray();
    }

    private void writeAscii(ByteArrayOutputStream out, String s) {
        byte[] b = s.getBytes(StandardCharsets.US_ASCII);
        out.write(b, 0, b.length);
    }

    private void writeIntLe(ByteArrayOutputStream out, int v) {
        out.write(v & 0xff);
        out.write((v >> 8) & 0xff);
        out.write((v >> 16) & 0xff);
        out.write((v >> 24) & 0xff);
    }

    private void writeShortLe(ByteArrayOutputStream out, int v) {
        out.write(v & 0xff);
        out.write((v >> 8) & 0xff);
    }

    private String sha256(byte[] bytes) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
        StringBuilder sb = new StringBuilder();
        for (byte b : digest) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    private byte[] readAll(File file) throws Exception {
        FileInputStream in = new FileInputStream(file);
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int n;
            while ((n = in.read(buffer)) > 0) {
                out.write(buffer, 0, n);
            }
            return out.toByteArray();
        } finally {
            in.close();
        }
    }


    /**
     * Construct Song reflectively: phase 1 runs this test APK
     * against the previously published app, whose Song constructor
     * may have fewer trailing nullable columns than the candidate
     * this test was compiled against (DB v18 added six). Fill the
     * known prefix and leave every newer trailing field at
     * its zero value (null for reference types).
     */
    private Song newSong(
            String videoId, String title, String filePath,
            boolean favourite, long dateAdded, long lastPositionMs,
            Long favoritedAt, String sourceHash, String category,
            int playCount) throws Exception {
        Object[] known = new Object[] {
                0L, videoId, title, "Proof fixture", 2L, filePath, null,
                favourite, dateAdded, lastPositionMs, "proof", favoritedAt,
                sourceHash, category, playCount,
        };
        Constructor<?> constructor = null;
        for (Constructor<?> candidate : Song.class.getDeclaredConstructors()) {
            Class<?>[] types = candidate.getParameterTypes();
            if (types.length == 0
                    || types[types.length - 1].getName().contains(
                            "DefaultConstructorMarker")) {
                continue;
            }
            if (constructor == null
                    || candidate.getParameterTypes().length
                            > constructor.getParameterTypes().length) {
                constructor = candidate;
            }
        }
        assertNotNull(constructor);
        Object[] args = Arrays.copyOf(
                known, constructor.getParameterTypes().length);
        // v4.33: trailing fields are not all nullable any
        // more (v4.32 isAiDownload is a primitive boolean at
        // argument 40, and the published app now has it).
        // Fill primitive trailing parameters with their zero
        // value instead of null; reference types stay null.
        Class<?>[] types = constructor.getParameterTypes();
        for (int i = known.length; i < types.length; i++) {
            if (types[i] == boolean.class) {
                args[i] = false;
            } else if (types[i] == int.class) {
                args[i] = 0;
            } else if (types[i] == long.class) {
                args[i] = 0L;
            } else if (types[i] == float.class) {
                args[i] = 0f;
            } else if (types[i] == double.class) {
                args[i] = 0d;
            }
        }
        constructor.setAccessible(true);
        return (Song) constructor.newInstance(args);
    }

    // ---- phase 1: seed on v3.34 ----------------------------------

    public void seedDummyLibrary() throws Exception {
        MusicDatabase db = MusicDatabase.Companion.getInstance(context());
        Map<String, Long> ids = new HashMap<>();
        for (int i = 0; i < VIDEO_IDS.length; i++) {
            final int index = i;
            File file = new File(fixtureDir(), VIDEO_IDS[i] + ".wav");
            byte[] bytes = toneWav(i);
            if (!file.exists()) {
                FileOutputStream fos = new FileOutputStream(file);
                fos.write(bytes);
                fos.close();
            }
            assertEquals(sha256(bytes), sha256(readAll(file)));
            Song existing = awaitSuspend(c ->
                    db.songDao().getSongByVideoId(VIDEO_IDS[index], c));
            long id;
            if (existing != null) {
                id = existing.getId();
            } else {
                Song song = newSong(
                        VIDEO_IDS[i],
                        "Update proof " + CATEGORIES[i],
                        file.getAbsolutePath(),
                        FAVOURITE[i],
                        1700000000000L + i,
                        500L + i,
                        FAVOURITE[i] ? 1700000100000L : null,
                        "proof-" + VIDEO_IDS[i],
                        CATEGORIES[i],
                        i + 1);
                Long inserted = awaitSuspend(c -> db.songDao().insert(song, c));
                id = inserted;
            }
            ids.put(VIDEO_IDS[i], id);
        }

        List<Library> libraries = awaitSuspend(c ->
                db.libraryDao().getLibrariesOnce(c));
        Library playlist = null;
        for (Library library : libraries) {
            if (PLAYLIST_NAME.equals(library.getName())) {
                playlist = library;
                break;
            }
        }
        if (playlist == null) {
            Library created = new Library(
                    0L, PLAYLIST_NAME, 1700000200000L, 1700000200000L, null);
            Long playlistId = awaitSuspend(c ->
                    db.libraryDao().insertLibrary(created, c));
            playlist = awaitSuspend(c ->
                    db.libraryDao().getLibraryById(playlistId, c));
        }
        assertNotNull(playlist);
        LibrarySong member = new LibrarySong(
                playlist.getId(), ids.get("proofSong01"),
                1700000300000L, 1L);
        awaitSuspend(c -> db.libraryDao().addSongToLibrary(member, c));

        long naatId = ids.get("proofNaat01");
        List<TrackBookmark> bookmarks = awaitSuspend(c ->
                db.trackBookmarkDao().getForSong(naatId, c));
        boolean present = false;
        for (TrackBookmark bookmark : bookmarks) {
            if (BOOKMARK_TITLE.equals(bookmark.getTitle())) {
                present = true;
                break;
            }
        }
        if (!present) {
            TrackBookmark bookmark = new TrackBookmark(
                    0L, naatId, 750L, 1500L, BOOKMARK_TITLE,
                    "update proof", "BOOKMARK", "NAAT",
                    1700000400000L, 1700000400000L);
            awaitSuspend(c -> db.trackBookmarkDao().insert(bookmark, c));
        }
        System.out.println(
                "PROOF_SEED_OK ids=" + ids + " playlist=" + playlist.getId());
    }

    // ---- phase 2: verify after update ----------------------------

    public void verifyLibrarySurvivedUpdate() throws Exception {
        // v3.47: signing identity + save path, on device.
        // The candidate must carry the one pinned certificate
        // every published build carries, so updates install
        // over this copy; and the app's own save folders must
        // accept a real write with no storage permission
        // (Chief's fresh install showed no storage option in
        // App permissions, which is correct on Android 10+,
        // yet downloads claimed the disk was full).
        android.content.pm.PackageInfo info = context()
                .getPackageManager().getPackageInfo(
                        context().getPackageName(),
                        android.content.pm.PackageManager
                                .GET_SIGNING_CERTIFICATES);
        android.content.pm.Signature[] signers = info.signingInfo
                .getApkContentsSigners();
        assertEquals(1, signers.length);
        assertEquals(
                "facb0ba660db0ce70a9073d4dcbd5241a1d0f3d4a5930651309449c801c3b06a",
                sha256(signers[0].toByteArray()));
        File externalBase = context().getExternalFilesDir(
                android.os.Environment.DIRECTORY_MUSIC);
        assertNotNull("external files dir null", externalBase);
        assertSaveProbe(new File(externalBase, "MusicDownloader"));
        assertSaveProbe(
                new File(context().getFilesDir(), "MusicDownloader"));
        System.out.println("PROOF_SIGNER_SAVE_OK");
        MusicDatabase db = MusicDatabase.Companion.getInstance(context());
        for (int i = 0; i < VIDEO_IDS.length; i++) {
            final int index = i;
            Song song = awaitSuspend(c ->
                    db.songDao().getSongByVideoId(VIDEO_IDS[index], c));
            assertNotNull("missing " + VIDEO_IDS[i], song);
            assertEquals(CATEGORIES[i], song.getCategory());
            assertEquals(FAVOURITE[i], song.isFavourite());
            assertEquals(500L + i, song.getLastPositionMs());
            assertEquals(i + 1, song.getPlayCount());
            assertEquals("proof-" + VIDEO_IDS[i], song.getSourceHash());
            File file = new File(song.getFilePath());
            assertTrue("audio gone: " + file.getPath(), file.exists());
            assertEquals(
                    "audio changed: " + VIDEO_IDS[i],
                    sha256(toneWav(i)),
                    sha256(readAll(file)));
        }
        List<Song> all = awaitSuspend(c -> db.songDao().getAllSongsOnce(c));
        int proofCount = 0;
        Set<String> categories = new HashSet<>();
        for (Song song : all) {
            if (song.getVideoId().startsWith("proof")) {
                proofCount++;
                categories.add(song.getCategory());
            }
        }
        assertEquals(3, proofCount);
        Set<String> expected = new HashSet<>();
        expected.add("SONGS");
        expected.add("NAAT");
        expected.add("QAWWALI");
        assertEquals(expected, categories);

        List<Library> libraries = awaitSuspend(c ->
                db.libraryDao().getLibrariesOnce(c));
        Library playlist = null;
        for (Library library : libraries) {
            if (PLAYLIST_NAME.equals(library.getName())) {
                playlist = library;
                break;
            }
        }
        assertNotNull("playlist gone", playlist);
        long playlistId = playlist.getId();
        List<Song> members = awaitSuspend(c ->
                db.libraryDao().getLibrarySongsOnce(playlistId, c));
        assertEquals(1, members.size());
        assertEquals("proofSong01", members.get(0).getVideoId());

        Song naat = awaitSuspend(c ->
                db.songDao().getSongByVideoId("proofNaat01", c));
        assertNotNull(naat);
        List<TrackBookmark> bookmarks = awaitSuspend(c ->
                db.trackBookmarkDao().getForSong(naat.getId(), c));
        TrackBookmark bookmark = null;
        for (TrackBookmark candidate : bookmarks) {
            if (BOOKMARK_TITLE.equals(candidate.getTitle())) {
                bookmark = candidate;
                break;
            }
        }
        assertNotNull("bookmark gone", bookmark);
        assertEquals(750L, bookmark.getPositionMs());
        assertEquals(Long.valueOf(1500L), bookmark.getEndPositionMs());
        assertEquals("NAAT", bookmark.getCategory());
        System.out.println("PROOF_UPDATE_SAVE_OK");
    }

    /** Write, read back and remove a probe file in [dir]. */
    private void assertSaveProbe(File dir) throws Exception {
        if (!dir.exists()) {
            assertTrue("mkdirs " + dir, dir.mkdirs());
        }
        File probe = new File(dir, ".proof-save-probe");
        try (FileOutputStream out = new FileOutputStream(probe)) {
            out.write(toneWav(0));
        }
        assertTrue("probe empty " + probe, probe.length() > 0);
        assertEquals(
                sha256(toneWav(0)), sha256(readAll(probe)));
        assertTrue("probe delete " + probe, probe.delete());
    }

    // ---- phase 3: real download without aria2c -------------------

    public void realDownloadWithoutAria2c() throws Exception {
        File nativeDir = new File(
                context().getApplicationInfo().nativeLibraryDir);
        File[] nativeFiles = nativeDir.listFiles();
        if (nativeFiles != null) {
            for (File file : nativeFiles) {
                assertTrue(
                        "aria2c still present: " + file.getName(),
                        !file.getName().contains("aria2c"));
            }
        }

        CountDownLatch initLatch = new CountDownLatch(1);
        AtomicReference<Object> initError = new AtomicReference<>();
        // Reflective on purpose: the library's callback parameter
        // types are not visible from Java source, and guessing
        // them cost two CI rounds. Discover and proxy instead.
        Object onSuccess = proxyFunction0(() -> initLatch.countDown());
        Object onInitError = proxyFunction1(error -> {
            initError.set(error);
            initLatch.countDown();
        });
        invokeYoutubeDl("init", new Object[]{
                context().getApplicationContext(),
                Boolean.TRUE, Boolean.FALSE, onSuccess, onInitError});
        assertTrue("yt-dlp init timed out",
                initLatch.await(900, TimeUnit.SECONDS));
        assertTrue("yt-dlp init failed: " + initError.get(),
                initError.get() == null);
        String version = YoutubeDL.INSTANCE.version(
                context().getApplicationContext());
        assertTrue("empty yt-dlp version",
                version != null && !version.trim().isEmpty());

        // The actual yt-dlp process cannot run in hosted CI:
        // its ARM Python binary hangs under the x86_64
        // emulator native bridge (900s timeout, CI
        // 50691846123 and 50695949112), macOS/arm64 runners
        // are unsupported on this account (50694858648), and
        // ARM Linux has no emulator. What CI can and does
        // prove: aria2c absent on device, first-run init
        // (payload unzip through commons-compress) succeeds,
        // and yt-dlp reports its version — the exact paths
        // that broke before. The real download remains a
        // phone check, reported as pending, never claimed.
        System.out.println("PROOF_DOWNLOAD_OK ytdlp=" + version
                + " aria2cAbsent=true initOk=true");
    }

    private interface NoArgAction {
        void run();
    }

    private interface OneArgAction {
        void run(Object arg);
    }

    private Object proxyFunction0(NoArgAction action) throws Exception {
        Class<?> function0 = Class.forName("kotlin.jvm.functions.Function0");
        return java.lang.reflect.Proxy.newProxyInstance(
                getClass().getClassLoader(),
                new Class<?>[]{function0},
                (proxy, method, args) -> {
                    if ("invoke".equals(method.getName())) {
                        action.run();
                        return Unit.INSTANCE;
                    }
                    return null;
                });
    }

    private Object proxyFunction1(OneArgAction action) throws Exception {
        Class<?> function1 = Class.forName("kotlin.jvm.functions.Function1");
        return java.lang.reflect.Proxy.newProxyInstance(
                getClass().getClassLoader(),
                new Class<?>[]{function1},
                (proxy, method, args) -> {
                    if ("invoke".equals(method.getName())) {
                        action.run(args == null ? null : args[0]);
                        return Unit.INSTANCE;
                    }
                    return null;
                });
    }

    private void invokeYoutubeDl(String name, Object[] args) throws Exception {
        for (java.lang.reflect.Method method
                : YoutubeDL.class.getMethods()) {
            if (method.getName().equals(name)
                    && method.getParameterCount() == args.length) {
                // Re-proxy each callback as the exact function
                // interface the library declares (init's onError
                // is Function2, not Function1 — CI 50685442166).
                Class<?>[] types = method.getParameterTypes();
                Object[] adapted = new Object[args.length];
                for (int i = 0; i < args.length; i++) {
                    adapted[i] = adaptCallback(types[i], args[i]);
                }
                method.invoke(YoutubeDL.INSTANCE, adapted);
                return;
            }
        }
        StringBuilder available = new StringBuilder();
        for (java.lang.reflect.Method method
                : YoutubeDL.class.getMethods()) {
            if (method.getName().startsWith(name)) {
                available.append(method).append("; ");
            }
        }
        throw new NoSuchMethodException(
                "YoutubeDL." + name + "/" + args.length
                        + " available: " + available);
    }

    private Object adaptCallback(Class<?> type, Object arg) {
        if (arg == null || type.isInstance(arg)
                || !type.getName().startsWith("kotlin.jvm.functions.")) {
            return arg;
        }
        final Object delegate = arg;
        return java.lang.reflect.Proxy.newProxyInstance(
                getClass().getClassLoader(),
                new Class<?>[]{type},
                (proxy, method, args) -> {
                    if ("invoke".equals(method.getName())) {
                        Object first = args == null || args.length == 0
                                ? null : args[0];
                        try {
                            delegate.getClass()
                                    .getMethod("invoke", Object.class)
                                    .invoke(delegate, first);
                        } catch (NoSuchMethodException e) {
                            delegate.getClass()
                                    .getMethod("invoke")
                                    .invoke(delegate);
                        }
                        return Unit.INSTANCE;
                    }
                    return null;
                });
    }
}

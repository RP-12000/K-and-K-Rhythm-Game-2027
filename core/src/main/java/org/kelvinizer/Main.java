package org.kelvinizer;

import com.badlogic.gdx.Application;
import com.badlogic.gdx.Game;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.Input;
import com.badlogic.gdx.Screen;
import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.GL20;
import org.kelvinizer.audio.AudioService;
import org.kelvinizer.audio.HitOutput;
import org.kelvinizer.audio.MusicOutput;
import org.kelvinizer.elements.Chart;
import org.kelvinizer.fx.HitFx;
import org.kelvinizer.gameplay.GameplayScreen;
import org.kelvinizer.gameplay.IntroductionScreen;
import org.kelvinizer.library.ChapterMeta;
import org.kelvinizer.library.ChartPicker;
import org.kelvinizer.library.Difficulty;
import org.kelvinizer.library.SongImporter;
import org.kelvinizer.library.SongLibrary;
import org.kelvinizer.library.SongMeta;
import org.kelvinizer.map.MapScreen;
import org.kelvinizer.play.PlayResult;
import org.kelvinizer.play.RecordOutcome;
import org.kelvinizer.profile.Depth;
import org.kelvinizer.profile.DeviceSettings;
import org.kelvinizer.profile.Profile;
import org.kelvinizer.profile.ProfileStore;
import org.kelvinizer.profile.Settings;
import org.kelvinizer.screens.CalibrationScreen;
import org.kelvinizer.screens.HitPointScreen;
import org.kelvinizer.screens.FirstRunScreen;
import org.kelvinizer.screens.ProfileScreen;
import org.kelvinizer.screens.ResultScreen;
import org.kelvinizer.screens.SettingsScreen;
import org.kelvinizer.screens.VisualsScreen;
import org.kelvinizer.screens.WelcomeScreen;
import org.kelvinizer.transition.TransitionLayer;
import org.kelvinizer.ui.ArtCache;
import org.kelvinizer.ui.Avatar;
import org.kelvinizer.ui.Backdrop;
import org.kelvinizer.ui.ClickSound;
import org.kelvinizer.ui.DepthCrest;
import org.kelvinizer.ui.Draw;
import org.kelvinizer.ui.FastCores;
import org.kelvinizer.ui.Fonts;
import org.kelvinizer.ui.GlitchText;
import org.kelvinizer.ui.Haptics;
import org.kelvinizer.ui.KkServices;
import org.kelvinizer.ui.Lang;
import org.kelvinizer.ui.Theme;
import org.kelvinizer.ui.Toast;
import org.kelvinizer.ui.Ui;
import org.kelvinizer.ui.UiKit;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/**
 * 游戏的服务中心：创建并持有字体、绘图、背景、转场、曲库、存档、音频等共用服务，缓存所有画面，所有画面切换都经过这里。
 * 开始一局时，DIVE 转场盖住画面期间在后台线程解析谱面；一局结束后记录成绩，再以 ASCENT 转场进入结算画面。
 *
 * <p>The service hub (ARCHITECTURE §2 and §14): owns every shared service, the cached screens
 * and all screen switching.
 *
 * <ul>
 *   <li><b>Services</b> (created in {@link #create()}, disposed once in {@link #dispose()}):
 *       the visual kit ({@link UiKit}: fonts, draw, backdrop, transitions, glitch, toasts,
 *       avatars, exposed through {@link KkServices}), the song {@link #library()}, the
 *       {@link #profiles()} store, {@link #audio()} and the {@link #hitFx()} facade.</li>
 *   <li><b>Screens</b> are created lazily once and cached ({@link #welcome()}, {@link #map()},
 *       ...).</li>
 *   <li><b>Switching</b> only through {@link #transitionTo} / {@link #switchNow}; the actual
 *       {@code setScreen} always happens at the start of the next frame, never inside another
 *       screen's render. Switching to the screen that is already shown runs its {@code hide()}
 *       then {@code show()} again ({@link Game#setScreen} semantics).</li>
 *   <li><b>Covers</b> are never left dangling: a cover cancelled before it closed
 *       ({@link TransitionLayer#cancel()}, which only Main may call) is detected at the start of
 *       the next frame; a pending chart load is abandoned, a pending result is presented without
 *       animation and a pending {@link #transitionTo} switch is dropped.</li>
 *   <li><b>Flow</b> (§2): Welcome → (first run ? FirstRun → tutorial → map : map);
 *       {@link #startGameplay} / {@link #startTutorial} parse the chart on a worker thread while a
 *       DIVE covers the screen; {@link #showResult} records the run and ascends to the result.</li>
 * </ul>
 * All public methods are GL-thread only.
 */
public class Main extends Game implements KkServices {
    private static final String TAG = "Main";
    /** Where the player's imported songs are ({@link #importFolder}). */
    private static final String IMPORTS = "KandKGame/Charts";
    /** Gameplay depth fraction of the chapter's depth band per difficulty (DESIGN §2.6). */
    private static final float[] DIFFICULTY_DEPTH_F = {0.10f, 0.35f, 0.60f, 0.85f};
    /** How long a {@link #prefetchChart} parse stays usable by {@link #startGameplay}. */
    private static final long PREFETCH_TTL_NANOS = 5_000_000_000L;

    private UiKit ui;
    private SongLibrary library;
    private ProfileStore profiles;
    private AudioService audio;
    /** The platform's hit sound output (Android 8.0+), or null. */
    private final HitOutput hitOutput;
    /** The platform's 导入谱面 picker, or null. */
    private final ChartPicker chartPicker;
    private HitFx hitFx;

    private WelcomeScreen welcome;
    private MapScreen map;
    private GameplayScreen gameplay;
    private IntroductionScreen introduction;
    private ResultScreen result;
    private ProfileScreen profile;
    private SettingsScreen settings;
    private CalibrationScreen calibration;
    private HitPointScreen hitPoint;
    private VisualsScreen visuals;
    private FirstRunScreen firstRun;

    /** Screen to show at the start of the next frame (deferred switch). */
    private Screen pendingScreen;
    /** The chart load whose run is being got ready a piece a frame under the cover, or null. */
    private ChartLoad preparingLoad;
    /** Screen that already opened its font epoch while it was prepared (see {@link #prepareFonts}). */
    private Screen fontsPreparedFor;
    /** Trim font pages after the next frame (the first frame of a new screen). */
    private boolean trimFonts;
    /** Destination of the running {@link #transitionTo} cover. */
    private Screen coverTarget;
    private final Runnable switchToCoverTarget = new Runnable() {
        @Override
        public void run() {
            if (coverTarget != null) pendingScreen = coverTarget;
            coverTarget = null;
        }
    };
    /** Result handed to {@link #showResult}, presented while the ASCENT covers (null when idle). */
    private PlayResult pendingResult;
    private RecordOutcome pendingOutcome;
    private boolean resultPending;
    private final Runnable presentPendingResult = new Runnable() {
        @Override
        public void run() {
            preparingResult = presentPending();
        }
    };
    /** The result screen getting ready a piece a frame under the ASCENT ({@link #stepResult}), or null. */
    private ResultScreen preparingResult;
    /** The hold that keeps the ASCENT closed meanwhile. */
    private int resultToken;
    /**
     * HitFx's High → Low auto-drop (DESIGN §5.9), run once mid-song inside {@code hitFx.update}:
     * persists LOW for this device and matches the backdrop particles to it. It deliberately
     * neither calls {@link #applySettings()} (which re-lays out the screen) nor toasts: the drop is
     * silent, and since Kelvin 2026-10-19 02:24 the result screen no longer mentions it either.
     */
    private final Runnable particlesAutoDropped = new Runnable() {
        @Override
        public void run() {
            DeviceSettings d = profiles.device();
            d.particleQuality = DeviceSettings.PARTICLES_LOW;
            d.particlesAutoDropped = true;
            profiles.markDeviceDirty();
            ui.backdrop().setParticleScale(0.5f);
        }
    };
    /** The chart load in flight (null when idle). */
    private ChartLoad load;
    /** A parse started ahead of {@link #startGameplay} by {@link #prefetchChart} (null when none). */
    private Prefetch prefetch;
    /** Profile whose diver settings {@link #applySettings()} last pushed (detects profile switches). */
    private Profile appliedProfile;
    private ExecutorService loader;
    private boolean disposed;
    /** A pack is being copied into the imported songs. */
    private boolean importing;
    /** Set by a song the Charter sent while the game was in the background (any thread); read on resume. */
    private static volatile boolean songsSynced;
    /** Set while the library waits to be read again ({@link #reloadLibrary}): what to run after it. */
    private Runnable pendingReload;

    /** A game whose hit sounds go through libGDX {@code Sound} (desktop). */
    public Main() {
        this(null, null);
    }

    /**
     * @param hitOutput   the platform's own hit sound output (Android 8.0+), or null
     * @param chartPicker the platform's picker for {@link #importCharts()}, or null
     */
    public Main(HitOutput hitOutput, ChartPicker chartPicker) {
        this.chartPicker = chartPicker;
        this.hitOutput = hitOutput;
    }

    // ------------------------------------------------------------------ lifecycle
    @Override
    public void create() {
        // the drawing thread keeps to the fast cores of a phone with slow ones too (Kelvin 2026-12-06)
        FastCores.keepDrawing();
        Gdx.input.setCatchKey(Input.Keys.BACK, true);
        ui = new UiKit();
        ui.resize(Gdx.graphics.getWidth(), Gdx.graphics.getHeight());
        library = new SongLibrary();
        songsSynced = false;                                            // read here with everything else
        library.setImports(importFolder());
        library.load();
        noteVersion();
        profiles = new ProfileStore();
        profiles.load(library);
        audio = new AudioService(profiles);
        audio.setHitOutput(hitOutput);
        // the Android output plays the songs too, in the same stream (Kelvin 2026-10-26 20:43)
        if (hitOutput instanceof MusicOutput) audio.setMusicOutput((MusicOutput) hitOutput);
        // the hit sounds are read and primed here, once, not under the first song's loading cover (§8.105)
        audio.hitSound();
        ClickSound.setPlayer(new Runnable() {
            @Override
            public void run() {
                audio.playButton();
            }
        });
        hitFx = new HitFx(ui.draw());
        hitFx.setOnAutoDrop(particlesAutoDropped);
        restoreAutoDrops();
        ui.backdrop().setOnAutoLow(new Runnable() {
            @Override
            public void run() {
                DeviceSettings d = profiles.device();
                d.backgroundDetail = DeviceSettings.DETAIL_LOW;
                d.backdropAutoDropped = true;
                profiles.markDeviceDirty();
                ui.toasts().show(Lang.t("BACKGROUND DETAIL SET TO LOW", "背景细节已自动调低"), Theme.AUTO);
            }
        });
        applySettings();
        int imported = profiles.legacyImportedCount();
        if (imported > 0) {
            ui.toasts().show(Lang.zh() ? "导入了 " + imported + " 条以前的成绩"
                : "IMPORTED " + imported + (imported == 1 ? " EARLIER RECORD" : " EARLIER RECORDS"), Theme.GOLD);
        } else if (profiles.isFirstRun() && profiles.hasLegacyData()) {
            // said on the first run's step 1 until that step went (2026-10-21)
            ui.toasts().show(Lang.t("EARLIER RECORDS WERE FOUND BUT COULD NOT BE READ", "找到了以前的记录，但读不出来"),
                Theme.LOST);
        }
        // built now, before anything moves: made on first use, they were an 85 ms and a 40 ms frame under the first
        // loading cover and the first result cover of a launch (§8.105)
        gameplay();
        introduction();
        result();
        switchNow(welcome());
    }

    /**
     * Recovers a cancelled cover, applies a pending switch, re-applies settings after a profile
     * switch, updates audio and autosave, renders the screen, then overlays.
     */
    @Override
    public void render() {
        recoverCancelledCover();
        applyPendingSwitch();
        if (pendingReload != null) reloadWhenIdle();
        if (prefetch != null && prefetch.expired()) prefetch = null; // never claimed: drop the chart
        if (profiles.active() != appliedProfile) applySettings();
        float delta = Gdx.graphics.getDeltaTime();
        audio.update(delta);
        // no autosave serialisation or disk I/O during a song (explicit saves still happen)
        profiles.setAutosaveSuspended(screen != null && (screen == gameplay || screen == introduction));
        profiles.update(delta);
        // font pages the worker thread has finished become textures here (§8.105)
        ui.fonts().pump();
        // a piece of a run's loading; it may draw (a hidden rehearsal), so before the window is cleared
        if (preparingLoad != null && !disposed) preparingLoad.prepareStep();
        if (preparingResult != null && !disposed) stepResult();
        Gdx.gl.glClearColor(0f, 0f, 0f, 1f);
        Gdx.gl.glClear(GL20.GL_COLOR_BUFFER_BIT);
        super.render();
        if (audio != null) ui.setHitLatencyMs(audio.hitLatencyMs());
        ui.renderOverlays(delta);
        if (trimFonts) {
            // after the new screen's first frame: free own font pages it does not use (DESIGN §14)
            trimFonts = false;
            ui.fonts().trim();
        }
    }

    /** UI metrics, fonts and overlays first, then the current screen. */
    @Override
    public void resize(int width, int height) {
        if (width <= 0 || height <= 0) return; // minimised
        ui.resize(width, height);
        if (screen != null) screen.resize(width, height);
    }

    /** Saves profiles, pauses audio, then forwards to the screen (gameplay auto-pauses). */
    @Override
    public void pause() {
        profiles.saveNow();
        audio.pause();
        super.pause();
    }

    /** Resets draw state after a possible context loss and fades menu audio back in. */
    @Override
    public void resume() {
        ui.resume();
        audio.resume();
        super.resume();
        if (songsSynced) {
            songsSynced = false;
            reloadLibrary(new Runnable() {
                @Override
                public void run() {
                    ui.toasts().show(Lang.t("CHARTS SYNCED FROM THE CHARTER", "制谱器同步的谱面已放进来"), Theme.GOLD);
                }
            });
        }
    }

    /** Disposes every cached screen and service exactly once. */
    @Override
    public void dispose() {
        if (disposed) return;
        disposed = true;
        if (screen != null) screen.hide();
        screen = null;
        pendingScreen = null;
        preparingResult = null;
        preparingLoad = null;
        if (loader != null) loader.shutdownNow();
        prefetch = null;
        disposeScreen(welcome);
        disposeScreen(map);
        disposeScreen(gameplay);
        disposeScreen(introduction);
        disposeScreen(result);
        disposeScreen(profile);
        disposeScreen(settings);
        disposeScreen(calibration);
        disposeScreen(hitPoint);
        disposeScreen(visuals);
        disposeScreen(firstRun);
        if (profiles != null) profiles.dispose();
        if (audio != null) audio.dispose();
        if (library != null) library.dispose();
        if (hitFx != null) hitFx.dispose();
        if (ui != null) ui.dispose();
    }

    // ------------------------------------------------------------------ settings
    /**
     * An automatic drop (background detail, particle quality) lasts for the session it happened in: the next launch
     * starts at High again, as a hot phone or one slow screen must not keep the game on Low for good (Kelvin
     * 2026-12-18). A Low the player chose by hand is kept.
     */
    private void restoreAutoDrops() {
        DeviceSettings d = profiles.device();
        boolean changed = false;
        if (d.backdropAutoDropped) {
            d.backgroundDetail = DeviceSettings.DETAIL_HIGH;
            d.backdropAutoDropped = false;
            changed = true;
        }
        if (d.particlesAutoDropped) {
            d.particleQuality = DeviceSettings.PARTICLES_HIGH;
            d.particlesAutoDropped = false;
            changed = true;
        }
        if (changed) profiles.markDeviceDirty();
    }

    /**
     * Pushes the active diver's settings and the device settings into the static UI switches
     * and shared services: the interface language ({@link Lang}), GlitchText intensity / reduce
     * flashing, Ui edge padding and UI scale (then re-lays out fonts, overlays and the current
     * screen), Backdrop detail / particle scale / reduce motion, Haptics and the HitFx quality.
     * Music and hit volumes are read live by {@link AudioService#update(float)}. Called at startup
     * and automatically at the start of the frame after the active profile changed
     * ({@code profiles().switchTo}, deleting the active diver); SettingsScreen calls it after every
     * change.
     */
    public void applySettings() {
        DeviceSettings d = profiles.device();
        Profile p = profiles.active();
        appliedProfile = p;
        Settings s = p != null ? p.settings : null;
        Lang.set(s != null && s.zh());
        if (s != null) {
            GlitchText.setIntensity(s.glitchIntensity);
            GlitchText.setReduceFlashing(s.reduceFlashing);
            ui.backdrop().setReduceMotion(s.reduceMotion);
            Haptics.setEnabled(s.haptics != Settings.HAPTICS_OFF);
        }
        Backdrop.Detail detail = d.backgroundDetail == DeviceSettings.DETAIL_LOW ? Backdrop.Detail.LOW
            : Backdrop.Detail.HIGH;
        if (ui.backdrop().detail() != detail) ui.backdrop().setDetail(detail);
        ui.backdrop().setParticleScale(d.particleQuality == DeviceSettings.PARTICLES_HIGH ? 1f
            : (d.particleQuality == DeviceSettings.PARTICLES_LOW ? 0.5f : 0f));
        hitFx.setQuality(d.particleQuality);
        ui.setShowFps(d.showFps);
        Ui.setEdgePadding(d.edgePadding);
        Ui.setUiScaleSetting(d.uiScale);
        resize(Gdx.graphics.getWidth(), Gdx.graphics.getHeight());
    }

    // ------------------------------------------------------------------ switching
    /**
     * CURTAIN transition to {@code next}. See
     * {@link #transitionTo(Screen, TransitionLayer.Style, float, float, CharSequence)}.
     */
    public boolean transitionTo(Screen next) {
        return transitionTo(next, TransitionLayer.Style.CURTAIN, Ui.CX, Ui.CY, null);
    }

    /** Transition with {@code style}, centred. */
    public boolean transitionTo(Screen next, TransitionLayer.Style style) {
        return transitionTo(next, style, Ui.CX, Ui.CY, null);
    }

    /** Transition with {@code style} focused on world point (focusX, focusY) (IRIS origin). */
    public boolean transitionTo(Screen next, TransitionLayer.Style style, float focusX, float focusY) {
        return transitionTo(next, style, focusX, focusY, null);
    }

    /**
     * Covers the screen with {@code style}, switches to {@code next} at the start of the frame
     * after the cover closed, then opens.
     *
     * @param coveredLabel text shown while covered (CURTAIN destination name, DIVE status line);
     *                     null for none
     * @return false (and nothing happens) when {@code next} is null, a transition is running or a
     *         chart load is pending
     */
    public boolean transitionTo(Screen next, TransitionLayer.Style style, float focusX, float focusY,
                                CharSequence coveredLabel) {
        TransitionLayer t = ui.transitions();
        if (next == null || t.isBusy() || load != null) return false;
        t.setCoveredLabel(coveredLabel);
        coverTarget = next;
        if (!t.start(style, focusX, focusY, switchToCoverTarget)) {
            coverTarget = null;
            return false;
        }
        return true;
    }

    /**
     * Switches to {@code next} at the start of the next frame, without animation. Switching to the
     * current screen runs its {@code hide()} then {@code show()}.
     */
    public void switchNow(Screen next) {
        if (next != null) pendingScreen = next;
    }

    private void applyPendingSwitch() {
        Screen next = pendingScreen;
        if (next == null) return;
        pendingScreen = null;
        if (next != fontsPreparedFor) ui.fonts().beginScreen();
        fontsPreparedFor = null;
        setScreen(next);
        trimFonts = true;
    }

    /**
     * Opens the font epoch of {@code target} before it prepares itself while the current screen is
     * still shown (gameplay {@code begin}, result {@code present}), so the rasters it prewarms
     * belong to it and the switch does not open another epoch.
     */
    private void prepareFonts(Screen target) {
        ui.fonts().beginScreen();
        fontsPreparedFor = target;
    }

    /**
     * A cover cancelled before it closed never runs its onCovered callback. Once the layer is idle
     * again, finish or drop what that callback would have done, so a cancel can never leave
     * {@link #startGameplay} or {@link #showResult} stuck. Field checks only (runs every frame).
     */
    private void recoverCancelledCover() {
        if (ui.transitions().isBusy()) return;
        coverTarget = null;
        if (load != null && !load.covered) load.abandon();
        if (resultPending) {
            Gdx.app.error(TAG, "result cover cancelled; presenting without animation");
            presentResultNow();
        }
    }

    // ------------------------------------------------------------------ flow
    /** {@link #startGameplay(SongMeta, Difficulty, boolean, float, float)} focused on the centre. */
    public boolean startGameplay(SongMeta song, Difficulty diff, boolean autoplay) {
        return startGameplay(song, diff, autoplay, Ui.CX, Ui.CY);
    }

    /**
     * Dives into a chart: stops menu, preview and result music, closes a DIVE (focused on
     * (focusX, focusY)) that stays covered while the chart is parsed on a worker thread, then on
     * the GL thread calls {@code gameplay().begin(chart, song, diff, autoplay)}, switches and
     * opens. If the chart cannot be loaded the cover opens on a freshly shown map with a toast.
     *
     * <p>{@code begin} always runs while the target screen is hidden: when gameplay restarts
     * itself (pause-menu Retry calls this while the same screen is shown) Main first calls its
     * {@code hide()}, then {@code begin(...)}, then {@code show()} on the next switch.
     *
     * <p>The focus point is accepted for API symmetry; per DESIGN §3.12 the DIVE closes as two
     * panels meeting at y = 540 and does not use it (the button's sonar ping is the caller's).
     *
     * @return false when nothing started (missing chart, a load or transition already running)
     */
    public boolean startGameplay(SongMeta song, Difficulty diff, boolean autoplay, float focusX, float focusY) {
        if (song == null || diff == null || !song.has(diff)) {
            ui.toasts().show(Lang.t("THIS CHART IS NOT AVAILABLE", "这张谱面现在不能玩"), Theme.LOST);
            return false;
        }
        return beginLoad(song, diff, autoplay, false, focusX, focusY);
    }

    /**
     * Dives into the tutorial (the manifest's tutorial folder, its easiest chart) exactly like
     * {@link #startGameplay} but routed to {@link #introduction()}.
     *
     * @return false when nothing started
     */
    public boolean startTutorial() {
        SongMeta tutorial = library.tutorial();
        if (tutorial == null) {
            ui.toasts().show(Lang.t("TUTORIAL NOT FOUND", "找不到新手教程"), Theme.LOST);
            transitionTo(map());
            return false;
        }
        return beginLoad(tutorial, tutorial.easiest(), false, true, Ui.CX, Ui.CY);
    }

    /**
     * Records a finished run ({@link ProfileStore#recordPlay}, which skips autoplay and handles the
     * tutorial itself), then ascends to the result screen, handing it the result and the non-null
     * outcome while covered. If a transition is already running it presents and switches at once.
     */
    public void showResult(PlayResult r) {
        pendingResult = r;
        pendingOutcome = profiles.recordPlay(r);
        resultPending = true;
        TransitionLayer t = ui.transitions();
        t.setCoveredLabel(null);
        if (t.isBusy()) {
            presentResultNow();
            return;
        }
        // the cover stays closed until the result screen is ready ({@link #stepResult}); pre-armed, as for the DIVE
        resultToken = t.holdOpen();
        if (!t.start(TransitionLayer.Style.ASCENT, presentPendingResult)) {
            t.releaseOpen(resultToken);
            presentResultNow();
        }
    }

    /**
     * Hands the pending result to the result screen (once per showResult).
     *
     * @return the screen, getting ready ({@link ResultScreen#prepareStep}), or null when no result is pending
     */
    private ResultScreen presentPending() {
        if (!resultPending) return null;
        resultPending = false;
        PlayResult r = pendingResult;
        RecordOutcome o = pendingOutcome;
        pendingResult = null;
        pendingOutcome = null;
        ResultScreen target = result();
        prepareFonts(target);
        target.present(r, o);
        return target;
    }

    /** Without a cover to wait under: the result screen is made ready in this frame and shown in the next. */
    private void presentResultNow() {
        ResultScreen target = presentPending();
        if (target == null) return;
        preparingResult = null;
        target.prepareStep(false);
        pendingScreen = target;
    }

    /** One piece of {@link ResultScreen#prepareStep} a frame under the ASCENT; then the switch, and the cover opens. */
    private void stepResult() {
        ResultScreen target = preparingResult;
        if (!target.prepareStep(true)) return;
        preparingResult = null;
        pendingScreen = target;
        ui.transitions().releaseOpen(resultToken);
    }

    /**
     * Backdrop depth of a song's gameplay (DESIGN §2.6): the chapter's depth band at
     * SURFACE .10, SHALLOW .35, DEEP .60, ABYSS .85.
     */
    public float gameplayDepth(SongMeta song, Difficulty diff) {
        if (song == null || library.chapters().isEmpty()) return 0f;
        int ci = song.chapterIndex();
        if (ci < 0 || ci >= library.chapters().size()) return 0f;
        ChapterMeta ch = library.chapters().get(ci);
        float f = DIFFICULTY_DEPTH_F[diff == null ? 0 : diff.ordinal()];
        return ch.depthTop() + (ch.depthBottom() - ch.depthTop()) * f;
    }

    /** The diver's depth in whole metres (best-10 average, {@code profile.Depth}); 0 for new divers. */
    public float playerDepth() {
        return Depth.meters(profiles.depth());
    }

    /**
     * Starts parsing (song, diff) on the loader thread ahead of {@link #startGameplay} (MAP's
     * DESCEND at t = 0, DESIGN §3.12, while the DIVE has not started yet). A
     * {@code startGameplay} of the same chart within 5 s takes that parse instead of parsing again
     * (once; if the parse is still running, the load simply queues behind it on the same thread).
     * Anything else drops it. No-op while a chart load is pending, for an unknown chart, or when
     * the same chart is already prefetched.
     */
    public void prefetchChart(SongMeta song, Difficulty diff) {
        if (load != null || song == null || diff == null || !song.has(diff)) return;
        if (prefetch != null && prefetch.matches(song, diff) && !prefetch.expired()) return;
        prefetch = new Prefetch(song, diff);
        loaderThread().execute(prefetch);
    }

    /** Hands out the prefetched parse of (song, diff) once, or null; any other prefetch is dropped. */
    private Prefetch claimPrefetch(SongMeta song, Difficulty diff, boolean tutorial) {
        Prefetch p = prefetch;
        prefetch = null;
        return p != null && !tutorial && p.matches(song, diff) && !p.expired() ? p : null;
    }

    private boolean beginLoad(SongMeta song, Difficulty diff, boolean autoplay, boolean tutorial,
                              float focusX, float focusY) {
        TransitionLayer t = ui.transitions();
        if (load != null || t.isBusy()) return false;
        ChartLoad job = new ChartLoad(song, diff, autoplay, tutorial);
        job.token = t.holdOpen();                       // pre-armed: applies to the DIVE below
        t.setCoveredLabel(null);
        if (!t.start(TransitionLayer.Style.DIVE, focusX, focusY, job)) {
            t.releaseOpen(job.token);
            return false;
        }
        t.toTutorial(tutorial);
        load = job;
        job.source = claimPrefetch(song, diff, tutorial);
        audio.stopSlot(AudioService.Slot.MENU, 0.4f);
        audio.stopPreview(0.4f);
        audio.stopSlot(AudioService.Slot.RESULT, 0.3f);
        loaderThread().execute(job.parse);
        return true;
    }

    /**
     * Loader thread, after a parse: computes the song's 16×16 jacket wash (decode + downscale) so
     * gameplay and the result only upload it (DESIGN §2.7, §6.2).
     */
    private void prepareWash(SongMeta song, Chart chart) {
        FileHandle jacket = song != null && song.jacket() != null ? song.jacket() : chart.jacketFile();
        try {
            library.prepareWash(jacket);
        } catch (RuntimeException e) {
            Gdx.app.error(TAG, "jacket wash: " + e.getMessage()); // never fails the load; begin() retries
        }
    }

    private ExecutorService loaderThread() {
        if (loader == null) {
            loader = Executors.newSingleThreadExecutor(new ThreadFactory() {
                @Override
                public Thread newThread(Runnable r) {
                    Thread th = new Thread(r, "kk-chart-loader");
                    th.setDaemon(true);
                    return th;
                }
            });
        }
        return loader;
    }

    /**
     * A chart parsed ahead of time on the loader thread ({@link #prefetchChart}). It posts nothing
     * back: the load that claims it runs on the same single loader thread after it, so it simply
     * reads the result there.
     */
    private final class Prefetch implements Runnable {
        final SongMeta song;
        final Difficulty diff;
        final long startedNanos = System.nanoTime();
        volatile Chart chart;
        volatile Throwable error;

        Prefetch(SongMeta song, Difficulty diff) {
            this.song = song;
            this.diff = diff;
        }

        @Override
        public void run() {
            try {
                chart = library.loadChart(song, diff);
                prepareWash(song, chart);
            } catch (Throwable e) {
                error = e;
            }
        }

        boolean matches(SongMeta s, Difficulty d) {
            return s != null && d == diff && s.id().equals(song.id());
        }

        boolean expired() {
            return System.nanoTime() - startedNanos > PREFETCH_TTL_NANOS;
        }
    }

    /**
     * One chart load: parsed on the loader thread, finished on the GL thread once both the
     * parse has completed and the DIVE has covered the screen (in either order).
     */
    private final class ChartLoad implements Runnable {
        final SongMeta song;
        final Difficulty diff;
        final boolean autoplay, tutorial;
        int token;
        boolean covered, parsed, finished;
        /** The screen {@link #prepareStep} is getting ready, or null. */
        GameplayScreen preparing;
        /**
         * The claimed prefetch of this chart, or null. Set before {@link #parse} is queued; the
         * loader is one thread, so the prefetch has finished by the time {@link #parse} runs.
         */
        Prefetch source;
        volatile Chart chart;
        volatile Throwable error;

        /** Worker part: parse (or take the prefetched parse), then hop back to the GL thread. */
        final Runnable parse = new Runnable() {
            @Override
            public void run() {
                try {
                    Prefetch p = source;
                    if (p != null) {
                        chart = p.chart;
                        error = p.error;
                    } else {
                        chart = tutorial ? library.loadTutorialChart() : library.loadChart(song, diff);
                        prepareWash(song, chart);
                    }
                } catch (Throwable e) {
                    error = e;
                }
                Gdx.app.postRunnable(new Runnable() {
                    @Override
                    public void run() {
                        parsed = true;
                        tryFinish();
                    }
                });
            }
        };

        ChartLoad(SongMeta song, Difficulty diff, boolean autoplay, boolean tutorial) {
            this.song = song;
            this.diff = diff;
            this.autoplay = autoplay;
            this.tutorial = tutorial;
        }

        /** The DIVE's onCovered callback (GL thread). */
        @Override
        public void run() {
            covered = true;
            tryFinish();
        }

        /**
         * The DIVE was cancelled before it covered (GL thread): drops the parse result whenever it
         * arrives and re-shows the current screen, so it restarts the music {@link #beginLoad}
         * faded out. The cancelled transition already discarded the hold token.
         */
        void abandon() {
            if (finished) return;
            finished = true;
            if (load == this) load = null;
            Gdx.app.error(TAG, "DIVE cancelled before it covered; load of " + song.id() + " " + diff + " dropped");
            pendingScreen = screen != null ? screen : map();
        }

        private void tryFinish() {
            if (finished || !covered || !parsed || disposed) return;
            finished = true;
            if (load == this) load = null;
            Chart c = chart;
            if (c != null && error == null) {
                try {
                    GameplayScreen target = tutorial ? introduction() : gameplay();
                    if (screen == target) {
                        // Self-restart (pause-menu Retry): hide first so begin() never runs on a
                        // shown screen; the switch below shows it again. Covered, so no blank frame.
                        screen = null;
                        target.hide();
                    }
                    prepareFonts(target);
                    target.begin(c, song, diff, autoplay);
                    // the rest of the loading, a piece a frame under the cover (prepareStep), then the switch
                    preparing = target;
                    preparingLoad = this;
                    return;
                } catch (RuntimeException e) {
                    error = e;
                }
            }
            failOrOpen(c);
        }

        /** One piece of {@link GameplayScreen#prepareStep} (GL thread, once a frame); opens the cover when done. */
        void prepareStep() {
            GameplayScreen target = preparing;
            if (target == null) return;
            boolean done;
            try {
                done = target.prepareStep();
            } catch (RuntimeException e) {
                error = e;
                done = true;
            }
            if (!done) return;
            preparing = null;
            preparingLoad = null;
            if (error == null) pendingScreen = target;
            failOrOpen(chart);
        }

        /** Shows the map and says so when the load failed; then opens the cover either way. */
        private void failOrOpen(Chart c) {
            if (error != null || c == null) {
                if (error != null) Gdx.app.error(TAG, "cannot start " + song.id() + " " + diff, error);
                else Gdx.app.error(TAG, "cannot start " + song.id() + " " + diff + ": no chart");
                ui.toasts().show(Lang.t("COULDN'T LOAD THIS CHART", "这张谱面加载失败"), Theme.LOST);
                // Always (re)show the map, even when it is the current screen: its show() restarts
                // the menu music that beginLoad faded out.
                pendingScreen = map();
            }
            ui.transitions().releaseOpen(token);
        }
    }

    // ------------------------------------------------------------------ services
    /** The song catalogue (headers loaded at startup). */
    public SongLibrary library() {
        return library;
    }

    /** Local profiles, device settings and records. */
    public ProfileStore profiles() {
        return profiles;
    }

    /** Menu / preview / result music slots and the reserved hit sound. */
    public AudioService audio() {
        return audio;
    }

    /** Shared hit-effect facade (gameplay updates and draws it). */
    public HitFx hitFx() {
        return hitFx;
    }

    @Override
    public Fonts fonts() {
        return ui.fonts();
    }

    @Override
    public Draw draw() {
        return ui.draw();
    }

    @Override
    public Backdrop backdrop() {
        return ui.backdrop();
    }

    @Override
    public TransitionLayer transitions() {
        return ui.transitions();
    }

    @Override
    public GlitchText glitch() {
        return ui.glitch();
    }

    @Override
    public Toast toasts() {
        return ui.toasts();
    }

    @Override
    public Avatar avatars() {
        return ui.avatars();
    }

    @Override
    public DepthCrest crests() {
        return ui.crests();
    }

    @Override
    public ArtCache art() {
        return ui.art();
    }

    // ------------------------------------------------------------------ screens (lazy, cached)
    /** Title screen. */
    public WelcomeScreen welcome() {
        if (welcome == null) welcome = new WelcomeScreen(this);
        return welcome;
    }

    /** Song select. */
    public MapScreen map() {
        if (map == null) map = new MapScreen(this);
        return map;
    }

    /** Gameplay (call {@code begin} via {@link #startGameplay}). */
    public GameplayScreen gameplay() {
        if (gameplay == null) gameplay = new GameplayScreen(this);
        return gameplay;
    }

    /** Tutorial gameplay (via {@link #startTutorial}). */
    public IntroductionScreen introduction() {
        if (introduction == null) introduction = new IntroductionScreen(this);
        return introduction;
    }

    /** Result ("dive log"; via {@link #showResult}). */
    public ResultScreen result() {
        if (result == null) result = new ResultScreen(this);
        return result;
    }

    /** Profiles. */
    public ProfileScreen profile() {
        if (profile == null) profile = new ProfileScreen(this);
        return profile;
    }

    /** Settings. */
    public SettingsScreen settings() {
        if (settings == null) settings = new SettingsScreen(this);
        return settings;
    }

    /** Audio offset calibration. */
    public CalibrationScreen calibration() {
        if (calibration == null) calibration = new CalibrationScreen(this);
        return calibration;
    }

    /** VISUAL HIT POINT calibration 目押校准 (Settings → VISUAL → CALIBRATE…). */
    public HitPointScreen hitPoint() {
        if (hitPoint == null) hitPoint = new HitPointScreen(this);
        return hitPoint;
    }

    /** GAMEPLAY VISUALS (Settings → VISUAL → ADJUST…). */
    public VisualsScreen visuals() {
        if (visuals == null) visuals = new VisualsScreen(this);
        return visuals;
    }

    /** First-run onboarding. */
    public FirstRunScreen firstRun() {
        if (firstRun == null) firstRun = new FirstRunScreen(this);
        return firstRun;
    }

    // ------------------------------------------------------------------ imported songs (Kelvin 2026-12-18)
    /** Tells a running game that the Charter put songs into its import folder (同步到游戏, §8.109). */
    public static void songsArrived() {
        songsSynced = true;
    }

    /** Desktop: leaves the version where the Charter looks before 同步到游戏 (on Android it asks the system). */
    private static void noteVersion() {
        if (Gdx.app.getType() != Application.ApplicationType.Desktop) return;
        try {
            importFolder().sibling("version.txt").writeString(Params.VERSION + "\n", false, "UTF-8");
        } catch (RuntimeException e) {
            Gdx.app.error(TAG, "version.txt: " + e.getMessage());
        }
    }

    /**
     * The player's imported songs, one folder a song: {@code KandKGame/Charts} in the user's home, on Android in the
     * app's own folder on the shared storage (a computer can open it, and it needs no permission).
     */
    private static FileHandle importFolder() {
        return Gdx.files.isExternalStorageAvailable() ? Gdx.files.external(IMPORTS) : Gdx.files.local(IMPORTS);
    }

    /**
     * 导入谱面: lets the player pick a zip (on the desktop also a folder), copies its songs into the imported songs on
     * a worker thread, reads the library again and says what happened in a toast.
     */
    public void importCharts() {
        if (chartPicker == null) {
            noPicker();
            return;
        }
        if (importing) return;
        chartPicker.pick(new ChartPicker.Listener() {
            @Override
            public void picked(final ChartPicker.Pack pack) {
                Gdx.app.postRunnable(new Runnable() {
                    @Override
                    public void run() {
                        startImport(pack);
                    }
                });
            }

            @Override
            public void unavailable() {
                Gdx.app.postRunnable(new Runnable() {
                    @Override
                    public void run() {
                        noPicker();
                    }
                });
            }
        });
    }

    private void noPicker() {
        ui.toasts().show(Lang.t("NO FILE PICKER ON THIS DEVICE", "这台设备没有文件选择器"), Theme.LOST);
    }

    private void startImport(final ChartPicker.Pack pack) {
        if (disposed || importing) return;
        importing = true;
        ui.toasts().show(Lang.zh() ? "正在导入 " + pack.name() + " …" : "IMPORTING " + pack.name() + " …");
        final File charts = library.imports().file();
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                SongImporter.Result r = null;
                Throwable error = null;
                try {
                    r = pack.importTo(charts);
                } catch (Exception | OutOfMemoryError e) {
                    error = e;
                }
                final SongImporter.Result done = r;
                final Throwable failed = error;
                Gdx.app.postRunnable(new Runnable() {
                    @Override
                    public void run() {
                        imported(pack, done, failed);
                    }
                });
            }
        }, "kk-import");
        t.setDaemon(true);
        t.start();
    }

    private void imported(ChartPicker.Pack pack, final SongImporter.Result r, Throwable error) {
        importing = false;
        if (disposed) return;
        if (r == null) {
            Gdx.app.error(TAG, "import of " + pack.name() + " failed", error);
            ui.toasts().show(error instanceof SongImporter.NoChartsException
                ? Lang.t("NO CHARTS FOUND IN ", "里面没有谱面：") + pack.name()
                : Lang.t("IMPORT FAILED: ", "导入失败：") + error.getMessage(), Theme.LOST);
            return;
        }
        reloadLibrary(new Runnable() {
            @Override
            public void run() {
                sayImported(r);
            }
        });
    }

    /** The new songs (and those without music), then what became of copies of the game's own songs. */
    private void sayImported(SongImporter.Result r) {
        List<String> fresh = new ArrayList<>(), silent = new ArrayList<>();
        List<String> filled = new ArrayList<>(), unused = new ArrayList<>();
        for (String name : r.songs) {
            SongLibrary.Copy c = library.copyOf(name);
            if (c == null) {
                fresh.add(name);
                if (r.noMusic.contains(name)) silent.add(name);
            } else {
                (c.charts > 0 ? filled : unused).add(name);
            }
        }
        if (!fresh.isEmpty()) {
            String text = (Lang.zh() ? "导入了 " + fresh.size() + " 首：" : "IMPORTED " + fresh.size() + ": ")
                + names(fresh);
            if (!silent.isEmpty()) {
                text += Lang.zh() ? "（" + names(silent) + " 没有音乐）"
                    : " (NO MUSIC: " + names(silent) + ")";
            }
            ui.toasts().show(text, silent.isEmpty() ? Theme.GOLD : Theme.LOST);
        }
        if (!filled.isEmpty()) {
            ui.toasts().show(Lang.t("CHARTS ADDED TO THE GAME'S OWN: ", "游戏自带的歌，补上了导入的谱面：")
                + names(filled), Theme.GOLD);
        }
        if (!unused.isEmpty()) {
            ui.toasts().show(Lang.t("ALREADY IN THE GAME, NOTHING TO ADD: ", "游戏自带的歌，没有空的难度可补：")
                + names(unused), Theme.AUTO);
        }
    }

    /** The first few names for a toast. */
    private static String names(List<String> list) {
        int n = Math.min(list.size(), 4);
        return String.join(Lang.t(", ", "、"), list.subList(0, n)) + (n < list.size() ? " …" : "");
    }

    /** 重新读取: reads the library again, for songs put into (or taken out of) the import folder by hand. */
    public void rereadCharts() {
        if (importing) return;
        library.imports().mkdirs();
        reloadLibrary(new Runnable() {
            @Override
            public void run() {
                int n = 0;
                for (SongMeta s : library.songs()) if (s.external()) n++;
                ui.toasts().show(Lang.zh() ? "已重新读取，导入的歌有 " + n + " 首" : "READ AGAIN · IMPORTED SONGS: " + n);
            }
        });
    }

    /**
     * Reads the library again and lets go of what was built from the old one (the map, the profile's thumbnails, the
     * jackets), then runs {@code after}. It waits while a run, its result or a transition is on.
     */
    public void reloadLibrary(Runnable after) {
        pendingReload = after;
    }

    private void reloadWhenIdle() {
        if (load != null || resultPending || pendingScreen != null || ui.transitions().isBusy() || screen == null
            || screen == gameplay || screen == introduction || screen == result || screen == calibration) return;
        Runnable after = pendingReload;
        pendingReload = null;
        prefetch = null;
        boolean onMap = screen == map;
        MapScreen oldMap = map;
        map = null;
        library.dispose(); // its textures and decoder; it stays usable
        library.load();
        profiles.libraryChanged();
        if (screen != profile) {
            disposeScreen(profile);
            profile = null;
        }
        if (onMap) {
            ui.fonts().beginScreen();
            setScreen(map()); // hides the old map, which saves where it was
            trimFonts = true;
        }
        disposeScreen(oldMap);
        after.run();
    }

    private static void disposeScreen(Screen s) {
        if (s == null) return;
        try {
            s.dispose();
        } catch (RuntimeException e) {
            Gdx.app.error(TAG, "dispose failed: " + s.getClass().getSimpleName(), e);
        }
    }
}

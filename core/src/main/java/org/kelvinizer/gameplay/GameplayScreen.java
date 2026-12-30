package org.kelvinizer.gameplay;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.math.Rectangle;
import com.badlogic.gdx.scenes.scene2d.utils.ScissorStack;
import org.kelvinizer.Main;
import org.kelvinizer.Params;
import org.kelvinizer.audio.SongClock;
import org.kelvinizer.elements.Chart;
import org.kelvinizer.elements.LaneLayout;
import org.kelvinizer.elements.Line;
import org.kelvinizer.elements.Note;
import org.kelvinizer.elements.NoteType;
import org.kelvinizer.fx.HitFx;
import org.kelvinizer.library.Difficulty;
import org.kelvinizer.library.SongMeta;
import org.kelvinizer.play.Judgement;
import org.kelvinizer.play.PlayResult;
import org.kelvinizer.profile.DeviceSettings;
import org.kelvinizer.profile.Profile;
import org.kelvinizer.profile.Settings;
import org.kelvinizer.transition.TransitionLayer;
import org.kelvinizer.ui.Backdrop;
import org.kelvinizer.ui.ClickSound;
import org.kelvinizer.ui.Haptics;
import org.kelvinizer.ui.JacketBlur;
import org.kelvinizer.ui.KkScreen;
import org.kelvinizer.ui.Pressable;
import org.kelvinizer.ui.Theme;
import org.kelvinizer.ui.Ui;

import java.util.Arrays;
import java.util.Comparator;


/**
 * 游玩画面：每次触摸先交给 {@link GameEngine} 判定，再交给暂停控件；画出场地、潮水、残影、音符、打击特效和 HUD。
 * 也负责开场、倒计时、暂停菜单和结束后转到结算；新手教程 {@link IntroductionScreen} 继承它。
 *
 * <p>Gameplay screen (ARCHITECTURE §10, DESIGN §5): {@link #begin} is called by
 * {@code Main.startGameplay} while the DIVE covers the (hidden) screen; {@link #show()} follows.
 * The run is driven by a {@link GameEngine}; 1.5 s after both the last note and the music have
 * ended ({@link GameEngine#finishAtMs()}) the result goes to {@code game.showResult(result)}.
 *
 * <p><b>Drawing</b> follows the blend blocks of DESIGN §5.1 in one batch pass:
 * backdrop (shader, art, jacket wash) → normal block A (zone hint, full-height lane separators, tide wash,
 * meter frame, glint) → HUD-under text (combo, judgement word) → normal block B (line cores, lane ticks,
 * TIDE STREAM bands, afterimage copies, notes) → one additive block (line glows, approach glows,
 * flashes, note glows, lane columns, touch feedback, hit FX) → HUD-over (tutorial captions,
 * countdowns, end banner) → the top layer: pause scrim, the corner HUD (Kelvin 2026-10-12:
 * drawn last, so lane glows and held bodies never cover it), the pause menu's buttons, and all of
 * their text in one recorded pass. Playfield effects run on "run time", which stops while paused.
 *
 * <p><b>Input</b> (every touch acts on touchDown, ARCHITECTURE §0.8 exception): the engine sees
 * every touch first with its event timestamp, so a touch inside a judgement zone always judges,
 * also under the HUD corners. Then the {@link PauseControl} sees it: by default two touch-downs on
 * the top-right control within 300 ms pause (the first plays a hint); a touch that judged a note,
 * re-grabbed a hold or covers a running TIDE STREAM does not count and does not cancel a pending
 * first tap. The hit sound plays inside the input handler. BACK / Esc, the keyboard's Pause key and
 * the app going to the background pause instantly; BACK / Esc (or RESUME, or Enter) while paused
 * resume with a 3-2-1 countdown, a second a digit as at the start (Kelvin 2026-10-21 16:45), during which notes stay
 * frozen and nothing is judged. On Android the music runs through it unheard (Kelvin 2026-10-21 15:09): it plays
 * muted from the countdown's length before the pause and sounds at full volume as the count ends at the paused time,
 * already in step with the notes. The chart fades back in through the count, from a twentieth of its opacity as it
 * starts to its own as it ends (Kelvin 2026-10-21 15:40, 16:10).
 *
 * <p><b>Start</b> (DESIGN §5.11, Kelvin 2026-10-12 16:06): when the DIVE cover opens (run time
 * t = 0) a 3.3 s pre-roll runs on wall time while the song clock waits: the 3-2-1 countdown at
 * one second per digit, then 0.3 s with nothing but the stage. At t = 3.3 the engine starts its
 * clock at the start time {@link GameEngine#leadInMs()} (0, or just before the first note can be
 * drawn); the music starts when the clock crosses 0. Nothing is judged before that. A pause
 * during the pre-roll restarts it from the 3.
 *
 * <p><b>Box</b> (Kelvin 2026-12-06, replacing the stretch to fill of 2026-10-12): the playfield is the largest
 * 16 : 10 box centred on the screen; the backdrop fills the screen and the chart is clipped to the box. On a
 * screen taller than 16 : 10 the box is the whole screen: the field's coordinates stretch to its height
 * ({@link Field#fit}), shapes are not stretched.
 * {@link #begin} and every frame fit {@link Field} to the visible world; a change (a desktop resize, also
 * during the pre-roll or a pause) makes the engine re-evaluate its frame geometry, and the edge entries
 * follow on the next frame. The corner HUD stays pinned to the box's corners, unscaled.
 */
public class GameplayScreen extends KkScreen<Main> {
    /** Length of each resume countdown step (s): one second, as at the start (Kelvin 2026-10-21 16:45). */
    public static final float COUNT_STEP_SEC = 1f;
    /** On Android the music runs muted through the resume countdown from this long before the paused time (ms). */
    private static final float COUNT_IN_MS = 3f * COUNT_STEP_SEC * 1000f;
    /** Autoplay's hit sounds are handed to a timed output this far ahead, so each is heard on its note. */
    private static final double AUTO_HIT_AHEAD_MS = 150.0;
    /** Autoplay hands over at most this many hit sounds of one kind for one instant. */
    private static final int CHORD_SOUNDS = 4;
    /** The chart's opacity factor as the resume countdown starts; it rises evenly to 1 as the count ends. */
    public static final float COUNT_FADE_FROM = 0.05f;
    private static final float ABYSS_PULSE_SEC = 0.40f;
    private static final float JACKET_WASH_ALPHA = 0.12f;
    private static final float ART_ALPHA = 0.15f;

    /** The chart in play (set by {@link #begin}). */
    protected Chart chart;
    /** The song in play. */
    protected SongMeta song;
    /** The difficulty in play. */
    protected Difficulty difficulty;
    /** True for an autoplay run (never recorded). */
    protected boolean autoplay;
    /** Song times (ms, ascending) autoplay sounds a hit at, when the output can time them; else null. */
    private double[] autoHitMs;
    /** The kind of note sounding at each of {@link #autoHitMs}. */
    private NoteType[] autoHitType;
    /** The chart runs this far (ms) ahead of the heard music so hit sounds land on the beat (0: off). */
    private float hitAlignMs;
    /** Largest {@link #hitAlignMs} used (ms): a larger measurement is taken as wrong. */
    private static final float MAX_HIT_ALIGN_MS = 250f;
    /** The next of {@link #autoHitMs} to hand to the output. */
    private int autoHitNext;
    /** Per note: a DRAG caught early whose hit sound is already timed (so its HIT plays none). */
    private boolean[] dragSound = new boolean[0];
    /** Seconds since {@link #begin} (screen time, also while paused). */
    protected float time;
    /** Seconds the run has been unpaused since it started (playfield effects; frozen while paused). */
    protected float runTime;
    /** Run seconds since the DIVE cover opened (DESIGN §5.11 start sequence clock t; frozen while paused). */
    protected float introT;
    /** The gameplay model: clock, input, judging, scoring. */
    protected final GameEngine engine = new GameEngine();
    /** Active settings of the run (read at {@link #begin}). */
    protected Settings settings;

    private final GameEvent ev = new GameEvent();
    private final Settings defaults = new Settings();
    private final FieldRenderer field;
    private final NoteRenderer notes;
    private final VJudgeArrows vjArrows;
    private final TrailRenderer trails;
    private final FeedbackLayer feedback;
    /** The TIDE hit effect (DESIGN §19.2), block A. */
    private final TideWash tideWash;
    /** SHOW TOUCHES: a ring under every finger (Kelvin 2026-10-18 19:52); a veiled finger's glitch mark. */
    private final TouchMarks marks;
    /** The veils over the field and notes, and the glitch mark of a veiled finger (CHART_FORMAT_v4 §6.10). */
    private final VeilRenderer veilFx;
    /** The curtains (水帘): blur everything beneath the pause menu, never judged (CHART_FORMAT §6.1). */
    private final VeilRenderer curtainFx;
    private final GameplayHud hud;
    /** Records HUD-under text (and other text passes) so each font page is one draw call. */
    private final DeferredBatch text = new DeferredBatch();
    private final RunOverlay overlay;
    private final PauseMenu menu;
    /** The top-right pause control (owned by the HUD, which draws it). */
    private final PauseControl pauseControl;

    private boolean started;
    /**
     * Seconds into the start pre-roll (DESIGN §5.11), or −1 outside it (before the cover opens, and once the clock
     * runs).
     */
    private float preroll = -1f;
    private boolean resultSent;
    private int[] holdFx = new int[0];
    /** The base point of the STREAM last asked ({@link #holdBase}). */
    private final float[] basePt = new float[2];
    /** Scratch point of a key on a turned TIDE ({@link NoteRenderer#seaPoint}). */
    private final float[] seaPt = new float[2];
    /** Scratch of {@link #washUnder}: a turned TIDE's frame ({@link NoteRenderer#tideFrame}). */
    private final float[] tideFr = new float[4];
    private final Rectangle boxArea = new Rectangle();
    private final Rectangle boxScissor = new Rectangle();
    /** The faint dot where a touch hits no zone: the tutorial's (players' SHOW TOUCHES draws {@link #marks}). */
    private boolean strayDots;
    private boolean showTouches;
    private float lastBeatFloor = Float.NaN;
    /** Frame of the last mine sound: stacked mines touched together play it once. */
    private long mineSoundFrame = -1L;
    private float abyssT = -10f;

    // pause state (field names read by the screenshot tests)
    private boolean menuOpen;
    private float countdown = -1f;
    /** True while the music runs in through the countdown ({@link GameEngine#startCountIn}): it times the digits. */
    private boolean countIn;
    /** Fades the chart through the resume countdown. */
    private final FadeShader fade = new FadeShader();
    /** How the last pause opened: "tap" (pause control), "key" (BACK / Esc / Pause) or "app". */
    @SuppressWarnings("unused")
    private String pausedBy = "";
    @SuppressWarnings("unused")
    private final Pressable resume;

    // backdrop hooks: the wash is the library's (shared with the result), the song bg is ours
    private Texture wash;
    private Texture art;
    /** True when {@link #art} is the blurred jacket ({@link JacketBlur}), not the song's own background. */
    private boolean artIsJacket;
    private String constText = "";

    /** Creates the screen once (Main caches it). */
    public GameplayScreen(Main game) {
        super(game);
        settings = defaults;
        field = new FieldRenderer(game.draw());
        notes = new NoteRenderer(game.draw());
        vjArrows = new VJudgeArrows();
        trails = new TrailRenderer(notes);
        feedback = new FeedbackLayer(game.draw());
        tideWash = new TideWash(game.draw(), field);
        tideWash.follow(notes);
        marks = new TouchMarks(game.draw());
        veilFx = new VeilRenderer(game.draw());
        curtainFx = new VeilRenderer(game.draw(), true);
        // one scene buffer pair for both: the veils and the curtains draw into the same frame
        veilFx.shareScene(curtainFx);
        // the curtains are drawn after everything else that reads the frame: they show the scene on the window
        curtainFx.lastReader(true);
        hud = new GameplayHud(game.fonts(), game.draw(), game.glitch(), feedback);
        pauseControl = hud.pause();
        overlay = new RunOverlay(game.fonts(), game.draw(), game.glitch());
        menu = new PauseMenu(game, new Runnable() {
            @Override
            public void run() {
                startCountdown();
            }
        }, new Runnable() {
            @Override
            public void run() {
                retryRun();
            }
        }, new Runnable() {
            @Override
            public void run() {
                quitRun();
            }
        });
        resume = menu.resumeButton();
    }

    /**
     * Resets the screen for a new run without reallocating GL objects other than the per-song
     * jacket wash and art. Runs on the GL thread while the screen is covered and hidden (Main's
     * contract). It only resets and reads the settings: opening the music and working out the chart's tables go
     * to a worker thread ({@link #loadRun}, §8.105) and the rest is done a piece a frame by {@link #prepareStep},
     * which Main calls until the run is ready, so the loading cover keeps moving. The run starts when the cover
     * has opened.
     */
    public void begin(Chart chart, SongMeta song, Difficulty diff, boolean autoplay) {
        awaitWork();
        this.chart = chart;
        this.song = song;
        this.difficulty = diff;
        this.autoplay = autoplay;
        time = 0f;
        runTime = 0f;
        introT = 0f;
        started = false;
        preroll = -1f;
        resultSent = false;
        menuOpen = false;
        menu.close();
        countdown = -1f;
        countIn = false;
        pausedBy = "";
        lastBeatFloor = Float.NaN;
        abyssT = -10f;
        Profile p = game.profiles() != null ? game.profiles().active() : null;
        settings = p != null && p.settings != null ? p.settings : defaults;
        // SHOW TOUCHES is a plain switch since 2026-10-18 04:06 (the old AUTO reads as off) and a ring under every
        // finger since 19:52; the tutorial keeps its stray-touch dots
        showTouches = settings.strayTouches == Settings.STRAY_ON;
        strayDots = tutorial();
        marks.clear();
        if (holdFx.length < chart.noteCount()) holdFx = new int[chart.noteCount()];
        java.util.Arrays.fill(holdFx, 0, chart.noteCount(), -1);
        if (dragSound.length < chart.noteCount()) dragSound = new boolean[chart.noteCount()];
        Arrays.fill(dragSound, 0, chart.noteCount(), false);
        autoHitMs = null;
        autoHitNext = 0;

        // an earlier run's music, if a load failed after opening it (hide() lets go of it otherwise): here, as
        // closing a stream is the GL thread's
        engine.clock().dispose();
        engine.clock().setMusicOutput(game.audio() != null ? game.audio().musicOutput() : null);
        applyOffsets();
        // the playfield's 16:10 box (Kelvin 2026-12-06): fit it before the engine and the edge entries use it
        Field.fit(Ui.worldW(), Ui.worldH());
        constText = song != null ? song.constantText(diff) : chart.chartConstant();
        if (constText == null) constText = "";
        // the note size sets how far a turned body reaches, so which notes slide in (DESIGN §5.4)
        notes.setStyle(settings.noteSizeScale, game.hitFx().quality() == HitFx.QUALITY_HIGH);
        notes.setHitPoint(settings.hitPointPx);
        notes.setSyncHint(settings.syncHint);
        disposeSongArt();
        startArtDecode();

        final Chart c = chart;
        final boolean auto = autoplay;
        final FileHandle music = song != null && song.music() != null ? song.music() : chart.musicFile();
        final float dur = song != null ? song.durationMs() : 0f;
        final float volume = game.audio() != null ? game.audio().musicVolume() : 0.5f;
        work = worker().submit(new Runnable() {
            @Override
            public void run() {
                loadRun(c, auto, music, dur, volume);
            }
        });
        prep = 0;
        prepSub = 0;
        fontTries = 0;
        fontsClean = false;
        startGate = 0f;
        fastFrames = 0;
    }

    /**
     * The worker thread's part of {@link #begin}: opens the music (reading the file, and on Android waiting for the
     * decoder's first audio) and works out the engine's and the renderers' tables for the chart. Nothing here
     * touches OpenGL or plays a sound, and the screen is hidden, so the GL thread reads none of this until
     * {@link #prepareStep} has seen the work done.
     */
    private void loadRun(Chart chart, boolean autoplay, FileHandle music, float dur, float volume) {
        if (dur > 0f) engine.clock().open(music, dur);
        else engine.clock().open(music);
        engine.clock().setVolume(volume);
        engine.load(chart, autoplay);
        field.begin(chart);
        notes.begin(chart);
        startBeforeFirstNote();
        trails.begin(chart);
    }

    /** The GL thread's part after {@link #loadRun}: what plays a sound or belongs to shared services. */
    private void finishBegin() {
        engine.clock().prime();
        // decode and prime the optional hit / hold-end / mine sounds while covered (once per
        // session), so the first judgement never waits for a load
        if (game.audio() != null) game.audio().hitSound();
        autoHitMs = null;
        if (autoplay && game.audio() != null && game.audio().timesHits()) listHitTimes(chart);
        autoHitNext = 0;
        game.hitFx().clear();
        feedback.clear();
        tideWash.clear();
        // the end banner waits 1 s after the music and stays 2 s, then the result (Kelvin 2026-10-17)
        // the tutorial has no end banner, but its field still closes ({@link #showT})
        engine.setFinishDelayMs(tutorial() ? FieldRenderer.SHOW_SEC * 1000f : Params.BANNER_FINISH_DELAY_MS);
    }

    /**
     * The run's text: the HUD, the pause menu, the countdown and the end banner, and a subclass's own
     * ({@link #warmMore}). In a deferral the font pages it needs are made on the fonts' worker thread and what it
     * measured meanwhile may be off, so {@link #prepareStep} runs it again once they are in, until a run of it
     * found every page.
     *
     * @return true when every font page it looked up was there
     */
    private boolean warmText(boolean defer) {
        org.kelvinizer.ui.Fonts fonts = game.fonts();
        int depth = fonts.pixelScaleDepth();
        if (defer) fonts.beginDefer();
        boolean clean = false;
        try {
            String title = song != null ? song.title() : chart.title();
            hud.begin(title, difficulty, constText, autoplay, settings, true);
            menu.prewarm();
            overlay.begin(autoplay, !tutorial());
            warmMore();
            clean = true;
        } catch (RuntimeException e) {
            if (!defer) throw e;
            fonts.restorePixelScale(depth); // measured on a stand-in page: run again when the pages are in
        } finally {
            if (defer) clean &= fonts.endDefer();
        }
        return clean;
    }

    /** More text to get ready with the run's ({@link #warmText}); may run more than once. For subclasses. */
    protected void warmMore() {
    }

    /**
     * Text to get ready a little a frame while {@link #loadRun} works, before {@link #warmText}: glyphs that can only
     * be made on the GL thread (中文). For subclasses.
     *
     * @return true while there is more
     */
    protected boolean warmPiece() {
        return false;
    }

    /** One thread for {@link #loadRun}, made when first needed. */
    private static java.util.concurrent.ExecutorService runLoader;
    /** This run's {@link #loadRun}, or null. */
    private java.util.concurrent.Future<?> work;

    private static java.util.concurrent.ExecutorService worker() {
        if (runLoader == null) {
            runLoader = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "kk-run");
                t.setDaemon(true);
                return t;
            });
        }
        return runLoader;
    }

    /** Waits for {@link #loadRun} and passes on what it threw. */
    private void awaitWork() {
        java.util.concurrent.Future<?> w = work;
        work = null;
        if (w == null) return;
        boolean interrupted = false;
        try {
            while (true) {
                try {
                    w.get();
                    return;
                } catch (InterruptedException e) {
                    interrupted = true;
                } catch (java.util.concurrent.ExecutionException e) {
                    Throwable cause = e.getCause();
                    if (cause instanceof RuntimeException) throw (RuntimeException) cause;
                    throw new com.badlogic.gdx.utils.GdxRuntimeException(cause);
                }
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    /** The next step of {@link #prepareStep}; {@link #PREP_DONE} once all are done. */
    private int prep = PREP_DONE;
    private static final int PREP_DONE = 1 << 20;
    /** How often {@link #warmText} ran for this run, and whether its last run found every font page. */
    private int fontTries;
    private boolean fontsClean;
    /** After this many runs on stand-in pages the text is made ready in one frame, as before §8.105. */
    private static final int FONT_TRIES_MAX = 6;

    /**
     * The rest of loading a run after {@link #begin}, one piece a frame, so the loading cover keeps moving (Kelvin
     * 2026-12-06: the first time into a song the cover stood still for 1 to 4 s; 2026-12-21: it still hitched):
     * it waits for the worker thread's part ({@link #loadRun}), then the sounds, the run's text (its font pages
     * are made on the fonts' worker thread, {@link #warmText}), the curtain shaders and buffers, a hidden rehearsal
     * of the chart's curtains and veils ({@link #rehearse}), so the first frames that show them make nothing new and
     * wait for nothing in the driver, and the backdrop art. Main calls it once a frame, before the window is
     * cleared, after {@link #begin} and before it shows the screen, until it returns true.
     *
     * @return true when the run is ready to show
     */
    public boolean prepareStep() {
        if (prep >= PREP_DONE) return true;
        int step = prep++;
        switch (step) {
            case 0:
                boolean more = warmPiece();
                if (more || work != null && !work.isDone()) {
                    prep = 0;
                    return false;
                }
                awaitWork();
                finishBegin();
                return false;
            case 1:
                fontTries = 1;
                fontsClean = warmText(true);
                return false;
            case 2:
                // the curtain shaders, one a frame, then their buffers: only for a chart that has some, or veils, which
                // share the scene buffer; every song compiled them before (§8.136)
                if (prepSub == 0) veilFx.swaps(engine.veils().length > 0);
                if (engine.curtains().length + engine.veils().length > 0 && curtainFx.prewarmStep(prepSub++)) prep = 2;
                else prepSub = 0;
                return false;
            case 3:
                // the veils' too, only for a chart that has some (they are a spare since 2026-12-22)
                if (engine.veils().length > 0 && veilFx.prewarmStep(prepSub++)) prep = 3;
                else prepSub = 0;
                return false;
            case 4:
                // the curtain's passes on a few pixels, one a frame, then all of it once
                if (warmCurtain(prepSub++)) {
                    prep = 4;
                    return false;
                }
                prepSub = 0;
                rehearse(true, true, false);
                return false;
            case 5: if (engine.veils().length > 0) rehearse(false, true, true); return false;
            case 6: if (engine.veils().length > 0) rehearse(false, true, false); return false;
            case 7: if (engine.veils().length > 0) rehearse(true, false, false); return false;
            case 8:
                // the text again once its font pages are in, until it found them all
                if (game.fonts().warming()) {
                    prep = 8;
                } else if (!fontsClean) {
                    fontsClean = warmText(++fontTries <= FONT_TRIES_MAX);
                    prep = 8;
                }
                return false;
            case 9:
                // the backdrop art, decoded meanwhile on its own thread: waited for here at most a second more
                if (prepWaitFrom == 0L) prepWaitFrom = System.nanoTime();
                if (!artReady() && System.nanoTime() - prepWaitFrom < 1_000_000_000L) {
                    prep = step;
                    return false;
                }
                loadBackdropArt();
                return false;
            default:
                // on its own frame, and not in the first one the screen shows (§8.139)
                warmBackdrop();
                prep = PREP_DONE;
                return true;
        }
    }

    private long prepWaitFrom;
    private int prepSub;

    /** Decodes the backdrop art ({@link #loadBackdropArt}) off the GL thread; one thread, made when first needed. */
    private static java.util.concurrent.ExecutorService artDecoder;
    /** The decode under way or done for this run, or null when the setting is off. */
    private java.util.concurrent.Future<ArtPixmap> artJob;

    /** A decoded backdrop: the song's own background ({@code file}) or its blurred jacket ({@code file} null). */
    private static final class ArtPixmap {
        final com.badlogic.gdx.graphics.Pixmap pixmap;
        final FileHandle file;

        ArtPixmap(com.badlogic.gdx.graphics.Pixmap pixmap, FileHandle file) {
            this.pixmap = pixmap;
            this.file = file;
        }
    }

    /** Starts decoding this run's backdrop art on the decoder thread (the picture is the same as before). */
    private void startArtDecode() {
        dropArtJob();
        prepWaitFrom = 0L;
        if (!settings.backgroundArt) return;
        final FileHandle jacket = song != null && song.jacket() != null ? song.jacket() : chart.jacketFile();
        final FileHandle bg = song != null ? song.background() : null;
        final float[] box = song != null ? song.jacket16x9() : null;
        if (artDecoder == null) {
            artDecoder = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "kk-art");
                t.setDaemon(true);
                return t;
            });
        }
        artJob = artDecoder.submit(() -> {
            if (bg != null && bg.exists()) {
                try {
                    return new ArtPixmap(new com.badlogic.gdx.graphics.Pixmap(bg), bg);
                } catch (Exception e) {
                    // falls back to the jacket, as before
                }
            }
            return new ArtPixmap(JacketBlur.pixmap(jacket, box), null);
        });
    }

    private boolean artReady() {
        return artJob == null || artJob.isDone();
    }

    /** @return the decoded art (waits for it), or null; this run's job is taken either way. */
    private ArtPixmap takeArt() {
        java.util.concurrent.Future<ArtPixmap> job = artJob;
        artJob = null;
        if (job == null) return null;
        try {
            return job.get();
        } catch (Exception e) {
            return null;
        }
    }

    /** Drops an earlier run's art decode that was never used, freeing its pixmap. */
    private void dropArtJob() {
        ArtPixmap a = takeArt();
        if (a != null && a.pixmap != null) a.pixmap.dispose();
    }

    /**
     * Draws the chart's first showing curtains and veils once, in the order and the combination a real frame does,
     * straight onto the window, which Main clears afterwards (the loading cover is drawn over that frame anyway):
     * a GPU driver finishes a shader, a buffer or a blend state the first time it really draws with it, and on Mate 9
     * that took one frame up to 70 ms after the music had started.
     *
     * @param curtains draw the curtains
     * @param veils    draw the veils
     * @param mark     draw a veiled finger's glitch mark too
     */
    private void rehearse(boolean curtains, boolean veils, boolean mark) {
        if (Gdx.gl == null || chart == null) return;
        float cb = curtains ? firstShown(engine.curtains()) : Float.NaN;
        float vb = veils ? firstShown(engine.veils()) : Float.NaN;
        boolean curtained = !Float.isNaN(cb) && curtainFx.prepare(engine.curtains(), cb, 0f, 1f);
        boolean veiled = !Float.isNaN(vb) && veilFx.prepare(engine.veils(), vb, 0f, 1f);
        if (!curtained && !veiled) {
            curtainFx.prepare(null, 0f, 0f, 0f);
            veilFx.prepare(null, 0f, 0f, 0f);
            return;
        }
        boolean glitchMarks = mark && veiled;
        // a screen not shown yet has never been sized
        Ui.applyViewport(viewport, Gdx.graphics.getWidth(), Gdx.graphics.getHeight());
        viewport.apply();
        batch.setProjectionMatrix(camera.combined);
        batch.begin();
        LaneLayout lay = engine.layout();
        float ly = engine.lineY(Line.LOWER), lh = field.strokeHalf(Line.LOWER, 0f);
        float uy = engine.lineY(Line.UPPER), uh = field.strokeHalf(Line.UPPER, 0f);
        if (veiled) veilFx.prePasses(batch, ly, lh, uy, uh, lay.windowLeft(), lay.windowRight());
        curtainFx.sceneBegin(batch);
        veilFx.lastReader(!curtained && !glitchMarks);
        boolean boxed = clipToBox();
        if (veiled) {
            if (veilFx.clipBegin(batch, false)) veilFx.clipEnd(batch);
            veilFx.draw(batch, ly, lh, uy, uh, lay.windowLeft(), lay.windowRight());
            if (veilFx.clipBegin(batch, true)) veilFx.clipEnd(batch);
        }
        if (boxed) {
            batch.flush();
            ScissorStack.popScissors();
        }
        if (glitchMarks) {
            veilFx.drawTouch(batch, Ui.worldW() * 0.5f, Ui.worldH() * 0.5f, glitchMarkRadius(), 1f, 0f, 0);
        }
        if (curtained) {
            curtainFx.draw(batch);
            if (curtainFx.clipBegin(batch, true)) curtainFx.clipEnd(batch);
        }
        curtainFx.sceneEnd(batch);
        batch.end();
        curtainFx.prepare(null, 0f, 0f, 0f);
        veilFx.prepare(null, 0f, 0f, 0f);
    }

    /**
     * The run's backdrop, drawn once where its frames will draw it (the scene buffer for a chart with curtains or
     * veils): its shader is another one with the art than without.
     */
    private void warmBackdrop() {
        if (Gdx.gl == null) return;
        dressBackdrop();
        Ui.applyViewport(viewport, Gdx.graphics.getWidth(), Gdx.graphics.getHeight());
        viewport.apply();
        batch.setProjectionMatrix(camera.combined);
        batch.begin();
        boolean scene = engine.curtains().length + engine.veils().length > 0 && curtainFx.sceneBegin(batch);
        game.backdrop().render(batch, viewport, 0f);
        if (scene) curtainFx.sceneEnd(batch);
        batch.end();
    }

    /** Pass {@code i} of the chart's first curtain ({@link VeilRenderer#warmStep}). @return true while there are more */
    private boolean warmCurtain(int i) {
        if (Gdx.gl == null || chart == null) return false;
        float cb = firstShown(engine.curtains());
        if (Float.isNaN(cb) || !curtainFx.prepare(engine.curtains(), cb, 0f, 1f)) return false;
        Ui.applyViewport(viewport, Gdx.graphics.getWidth(), Gdx.graphics.getHeight());
        viewport.apply();
        batch.setProjectionMatrix(camera.combined);
        batch.begin();
        boolean more = curtainFx.warmStep(batch, i);
        batch.end();
        curtainFx.prepare(null, 0f, 0f, 0f);
        return more;
    }

    /** @return the first beat, on a quarter-beat grid, at which one of {@code veils} shows, or NaN for none. */
    private static float firstShown(org.kelvinizer.elements.Veil[] veils) {
        if (veils == null) return Float.NaN;
        float best = Float.NaN;
        for (org.kelvinizer.elements.Veil v : veils) {
            float from = v.shownFrom(), to = v.shownTo();
            if (!Float.isNaN(best) && from >= best) continue;
            for (int i = 0; i < 256; i++) {
                float beat = from + 0.25f * i;
                if (beat > to || (!Float.isNaN(best) && beat >= best)) break;
                if (v.opacityAt(beat) > 0.003f) {
                    best = beat;
                    break;
                }
            }
        }
        return best;
    }

    /** The song start gate (see draw): frames in a row under {@link #START_FAST_SEC}, and how long it waited. */
    private int fastFrames;
    private float startGate;
    private static final int START_FAST_FRAMES = 3;
    private static final float START_FAST_SEC = 0.025f;
    private static final float START_GATE_MAX_SEC = 2f;

    /**
     * The song clock starts before the first note can be drawn (DESIGN §5.11), so the first frame
     * of the game shows nothing of any note: the engine starts at 0 or just before the first
     * visibleFrom, and the screen moves that start before the earliest slide in from the screen
     * edge (DESIGN §5.4, {@link EdgeEntry}, trails included) and the frame's offsets. The engine
     * knows nothing of the screen, so the screen moves its start, never later.
     */
    private void startBeforeFirstNote() {
        float beat = notes.entry().firstDrawBeat();
        if (beat == Float.POSITIVE_INFINITY) return;
        // the first frame draws at visual time lead-in − audio offset + visual offset
        double ms = chart.beatToMs(beat) + Math.min(0f, engine.audioOffsetMs() - engine.visualOffsetMs());
        if (ms <= engine.leadInMs()) engine.setLeadInMs((float) Math.floor(ms) - GameEngine.START_EPS_MS);
    }

    /**
     * Jacket wash (16×16, linear) and the image hook (the song's bg, else its blurred jacket, {@link JacketBlur}),
     * DESIGN §2.7–§2.8. The wash comes from {@link org.kelvinizer.library.SongLibrary#wash(FileHandle)}:
     * Main's chart loader already computed it off the render thread, the result screen reuses it.
     */
    private void loadBackdropArt() {
        disposeSongArt();
        FileHandle jacket = song != null && song.jacket() != null ? song.jacket() : chart.jacketFile();
        wash = jacket != null && game.library() != null ? game.library().wash(jacket) : null;
        ArtPixmap decoded = takeArt();
        if (!settings.backgroundArt) {
            if (decoded != null && decoded.pixmap != null) decoded.pixmap.dispose();
            return;
        }
        if (decoded != null && decoded.file != null) {
            // the file stays the texture's source: it is read again after a lost GL context, as before
            try {
                art = new Texture(new com.badlogic.gdx.graphics.glutils.FileTextureData(decoded.file, decoded.pixmap,
                    null, false));
                art.setFilter(Texture.TextureFilter.Linear, Texture.TextureFilter.Linear);
            } catch (Exception e) {
                art = null;
            }
        } else if (decoded != null) {
            art = JacketBlur.texture(decoded.pixmap);
            artIsJacket = art != null;
        }
        if (decoded != null && (art != null || decoded.file == null)) return;
        // not decoded ahead (should not happen): as before, here
        FileHandle bg = song != null ? song.background() : null;
        if (bg != null && bg.exists()) {
            try {
                art = new Texture(bg);
                art.setFilter(Texture.TextureFilter.Linear, Texture.TextureFilter.Linear);
            } catch (Exception e) {
                art = null;
            }
        }
        if (art == null) { // no background of its own: the jacket, blurred (Kelvin 2026-12-03)
            art = JacketBlur.make(jacket, song != null ? song.jacket16x9() : null);
            artIsJacket = art != null;
        }
    }

    /**
     * The song's own background when it has one, else its blurred jacket (Kelvin 2026-12-03), when the setting
     * allows it. A song with neither plays on the plain play field (Kelvin 2026-11-27 12:01: no default picture and
     * no dim over it any more).
     */
    private Texture imageHook() {
        return settings.backgroundArt ? art : null;
    }

    private void disposeSongArt() {
        wash = null; // the library's
        if (art != null) art.dispose();
        art = null;
        artIsJacket = false;
    }

    /**
     * @return the field's opening / closing time ({@link FieldRenderer#show}, Kelvin 2026-12-11): the pre-roll's
     *         first 3 s open the field out of the centre; once the run is over (the music ended, or a note longer
     *         than it, {@link GameEngine#endMs()}) it closes back in 3 s, the end banner's wait and stay (the tutorial
     *         too, Kelvin 2026-12-11 「新手教程也要啊」).
     */
    private float showT() {
        if (!started) return 0f;
        if (preroll >= 0f) return preroll;
        double past = engine.judgeMs() - engine.endMs();
        return past > 0.0 ? FieldRenderer.SHOW_SEC - (float) (past / 1000.0) : FieldRenderer.SHOW_SEC;
    }

    /** True for the tutorial run ({@link IntroductionScreen}). */
    protected boolean tutorial() {
        return false;
    }

    /** @return the engine (tests, tutorial). */
    public GameEngine engine() {
        return engine;
    }

    /** Text recorder for HUD-over passes of subclasses (start / replay within one pass). */
    DeferredBatch textBatch() {
        return text;
    }

    /** @return the HUD (tutorial tour anchors). */
    GameplayHud hud() {
        return hud;
    }

    /** @return true while the pause menu is open. */
    public boolean isMenuOpen() {
        return menuOpen;
    }

    /** @return true until the song clock starts: under the opening cover and through the pre-roll. */
    protected final boolean waiting() {
        return !started || preroll >= 0f;
    }

    /** @return seconds into the start pre-roll (DESIGN §5.11), or −1 outside it. */
    public float preroll() {
        return preroll;
    }

    private void applyOffsets() {
        DeviceSettings d = game.profiles() != null ? game.profiles().device() : null;
        // hit sounds on the beat (Kelvin 2026-12-18): the chart runs the hit sound's latency ahead of the heard
        // music, so a press on the line sounds with its beat; 0 where it is not measured or switched off
        float lat = game.audio() != null ? game.audio().hitLatencyMs() : -1f;
        hitAlignMs = d != null && d.hitAlign && lat > 0f ? Math.min(lat, MAX_HIT_ALIGN_MS) : 0f;
        // no visual offset since 2026-10-18 (Kelvin: it overlapped the audio offset)
        engine.setOffsets((d != null ? d.audioOffsetMs() : 0f) - hitAlignMs, 0f);
        engine.clock().setStartLeadMs(d != null ? d.musicStartLatencyMs : 0f);
    }

    /**
     * Keeps the music start latency the clock measured (averaged with the stored one), so the next
     * song starts its music that much early and the first notes do not hitch.
     */
    private void recordStartLatency() {
        float m = engine.clock().measuredStartLatencyMs();
        DeviceSettings d = game.profiles() != null ? game.profiles().device() : null;
        if (d == null || Float.isNaN(m)) return;
        float v = d.musicStartLatencyMs > 0f ? 0.5f * (d.musicStartLatencyMs + m) : m;
        if (Math.abs(v - d.musicStartLatencyMs) < 0.5f) return;
        d.musicStartLatencyMs = v;
        game.profiles().markDirty();
    }

    @Override
    protected void onShow() {
        dressBackdrop();
    }

    private void dressBackdrop() {
        Backdrop b = game.backdrop();
        b.setMode(Backdrop.Mode.GAMEPLAY);
        b.clearFocus();
        b.setDepth(game.gameplayDepth(song, difficulty));
        b.setDim(settings.backgroundDim);
        b.setWash(wash, JACKET_WASH_ALPHA, song != null ? song.jacket16x9() : null);
        Texture img = imageHook();
        float artAlpha = artIsJacket ? MathUtils.clamp(settings.jacketOpacity, 0f, 1f) // JACKET BACKGROUND
            : ART_ALPHA * MathUtils.clamp(settings.artOpacity, 0f, 1f);
        b.setImage(img, img != null ? artAlpha : 0f);
        b.setComboLife(0);
    }

    @Override
    protected void onHide() {
        engine.pause();
        dropQueuedHits();
        recordStartLatency();
        engine.clock().dispose(); // release the music; begin() loads it again
        Backdrop b = game.backdrop();
        b.setMode(Backdrop.Mode.MENU);
        b.setWash(null, 0f);
        b.setImage(null, 0f);
        b.setComboLife(0);
        game.hitFx().clear();
        menuOpen = false;
        menu.close();
        countdown = -1f;
        countIn = false;
        pauseControl.reset();
    }

    @Override
    public void pause() {
        openPause("app"); // app to background: pause instantly (Main already paused the audio)
    }

    @Override
    public void dispose() {
        try {
            awaitWork(); // the worker thread is not opening the music any more
        } catch (RuntimeException e) {
            // a load that failed: nothing to release for it
        }
        engine.clock().dispose();
        fade.dispose();
        veilFx.dispose();
        curtainFx.dispose();
        dropArtJob();
        disposeSongArt();
    }

    // ================================================================== frame

    @Override
    protected void draw(float delta) {
        time += delta;
        // the raw frame time: the clamped delta would hide a long frame
        fastFrames = Gdx.graphics.getDeltaTime() < START_FAST_SEC ? fastFrames + 1 : 0;
        if (chart == null) return;
        // a resize fits the field anew; the engine re-evaluates its frame geometry even while it waits
        if (Field.fit(Ui.worldW(), Ui.worldH())) engine.refreshGeometry();
        if (!started && !inputLocked() && !menuOpen) {
            started = true; // t = 0: the pre-roll starts, the song clock waits (DESIGN §5.11)
            preroll = 0f;
        }
        if (pauseControl.update(delta, engine, settings.pauseMode) == PauseControl.PAUSE && pauseEnabled()) {
            openPause("tap");
        }
        if (countdown >= 0f) {
            if (!countIn) {
                countdown -= delta;
            } else {
                // the digits follow the music running in: the count ends as it reaches the paused time
                double left = engine.clock().countInLeftMs();
                countdown = left > 0.0 ? Math.min(countdown, (float) (left / 1000.0)) : -1f;
            }
            if (countdown < 0f) {
                countdown = -1f;
                countIn = false;
                engine.resume();
            }
        }
        if (preroll >= 0f && !menuOpen) {
            preroll += delta;
            // the float sum of frame steps can land a hair short of 3.3: count it as there
            // the music waits for three frames in a row under 25 ms, at most 2 s (a first frame of a new effect can
            // stall the GPU driver; the song clock must not run past notes meanwhile)
            if (preroll >= RunOverlay.PREROLL_SEC - 1e-4f && fastFrames < START_FAST_FRAMES
                && startGate < START_GATE_MAX_SEC) {
                startGate += delta;
                preroll = RunOverlay.PREROLL_SEC;
            } else if (preroll >= RunOverlay.PREROLL_SEC - 1e-4f) {
                preroll = -1f;
                engine.start();
            }
        }
        dropLostInput();
        engine.update();
        queueAutoHits();
        float runDelta = started && !menuOpen && !engine.isPaused() ? delta : 0f;
        runTime += runDelta;
        if (started) introT += runDelta;
        consumeEvents();
        marks.update(engine, time);
        HitFx fx = game.hitFx();
        moveHoldFx(); // the held streams' births this update start at their base as drawn now
        float vb = engine.visualBeat(); // held ripples every 1/4 beat at the tempo now (Kelvin 2026-10-31 15:03)
        fx.setBeatLength((float) chart.msBetween(vb, vb + 0.25) * 0.004f);
        fx.update(runDelta);
        tideWash.update(runDelta, engine, runTime);
        field.update(runDelta, engine);
        hud.update(runDelta, engine, runTime);
        updateBeat();
        if (engine.isFinished() && !resultSent) {
            resultSent = true;
            game.showResult(buildResult());
        }
        menu.update(delta);
        updateExtras(delta);

        int combo = engine.scores().combo();
        game.backdrop().setComboLife(combo);

        // the chart fades back in through the resume countdown (Kelvin 2026-10-21 15:40)
        float fadeA = countdown >= 0f ? countFade(countdown) : 1f;
        boolean curtained = curtainFx.prepare(engine.curtains(), engine.visualBeat(), runTime, fadeA);
        boolean veiled = veilFx.prepare(engine.veils(), engine.visualBeat(), runTime, fadeA);
        batch.begin();
        // under a curtain, a veil or a glitch mark the frame is drawn off screen, where they read it, and shown once at
        // the end (Kelvin 2026-12-06: copying the window made Mate 9 drop frames; any number of them copies nothing)
        boolean glitchMarks = marks.anyGlitch(time);
        // curtains and veils together, veils in 3 passes or more, or 12 curtains or more: the scene at 85 %, stretched
        // onto the window; the HUD after the curtains is drawn on the window itself (Kelvin 2026-12-12: Mate 9 fell
        // to 46 frames a second under 3 curtains and 2 veils, to 31 under 20 small veils)
        VeilRenderer.lowRes = curtained && veiled || veilFx.passes() >= 3 || curtainFx.showing() >= 12;
        if (veiled) {
            // the veils' pre-passes read nothing of the frame: done before it, so they do not break into it
            LaneLayout lay = engine.layout();
            if (VeilRenderer.lowRes) VeilRenderer.scaleViewport(true);
            veilFx.prePasses(batch, engine.lineY(Line.LOWER), field.strokeHalf(Line.LOWER, runTime),
                engine.lineY(Line.UPPER), field.strokeHalf(Line.UPPER, runTime), lay.windowLeft(), lay.windowRight());
            if (VeilRenderer.lowRes) VeilRenderer.scaleViewport(false);
        }
        // until the song starts, a chart with curtains or veils is drawn there anyway: the driver readies the rest of the
        // frame for the scene buffer now, not in the first frame of its curtain, mid-song (§8.135; the picture is the same)
        boolean ahead = waiting() && (engine.curtains().length > 0 || engine.veils().length > 0);
        if (curtained || veiled || glitchMarks || ahead) curtainFx.sceneBegin(batch);
        // with no curtain or glitch mark after them, the veils are the last to read the frame
        veilFx.lastReader(!curtained && !glitchMarks);
        game.backdrop().render(batch, viewport, runDelta);
        boolean boxed = clipToBox();
        // culling + approach state first: a TIDE approach brightens the zone hint of block A
        field.clearApproach();
        notes.setStyle(settings.noteSizeScale, fx.quality() == HitFx.QUALITY_HIGH);
        notes.setHitPoint(settings.hitPointPx);
        notes.setSyncHint(settings.syncHint);
        notes.prepare(engine, field, settings.approachGlow);
        trails.setQuality(fx.quality());
        tideWash.setStyle(settings.reduceFlashing, fx.quality());
        trails.prepare(engine, tideWash.quadsBound()); // block A may share block B's flush
        // ---- normal block A
        drawAbyssPressure();
        boolean faded = fadeA < 1f && fade.begin(batch, fadeA);
        field.show(showT());
        field.drawUnder(engine, zoneStrength(), MathUtils.clamp(introT / 0.35f, 0f, 1f));
        tideWash.draw(engine);  // above the lane field, beneath notes, judgement word and HUD
        if (faded) fade.end(batch);
        // the veils cover the field and the notes (block B); the HUD beneath the notes stays above the most
        // prominent one: drawn outside it here, inside it again after the veils (CHART_FORMAT_v4 §6.10)
        boolean clipped = veiled && veilFx.clipBegin(batch, false);
        hud.drawUnder(batch, introT, runTime, !menuOpen);
        // ---- HUD-under text (recorded, then one draw call per font page)
        text.start(batch);
        hud.setCentreCover(centreCover());
        hud.drawUnderText(text, engine, runTime, !menuOpen && countdown < 0f);
        feedback.drawText(text, game.fonts(), runTime);
        if (clipped) {
            text.replayKeep();
            veilFx.clipEnd(batch);
        } else {
            text.replay();
        }
        // ---- normal block B
        faded = fadeA < 1f && fade.begin(batch, fadeA);
        field.drawLines(engine, runTime, introT);
        notes.drawBands(engine, runTime); // TIDE STREAM bands beneath trails, lane notes and mines
        trails.draw(engine);   // afterimages beneath every live note (ARCHITECTURE §17)
        notes.draw(engine, runTime);
        if (faded) fade.end(batch);
        if (veiled) drawVeils(clipped);
        overlay.drawBannerScrim(engine.judgeMs(), engine.endMs());
        // ---- additive block (one blend switch)
        int src = batch.getBlendSrcFunc();
        int dst = batch.getBlendDstFunc();
        int srcA = batch.getBlendSrcFuncAlpha();
        int dstA = batch.getBlendDstFuncAlpha();
        batch.setBlendFunction(GL20.GL_SRC_ALPHA, GL20.GL_ONE);
        faded = fadeA < 1f && fade.begin(batch, fadeA);
        field.drawAdditive(engine, runTime, combo, beatPulse());
        notes.drawGlows();
        vjArrows.draw(game.draw(), engine); // 垂判 / 无垂判 warning arrows (2026-12-10)
        if (faded) fade.end(batch);
        feedback.drawAdditive(runTime);
        overlay.drawBurst(batch, engine.judgeMs(), engine.endMs());
        faded = fadeA < 1f && fade.begin(batch, fadeA); // the hit effects the pause froze fade with the chart
        fx.draw(batch);
        if (faded) fade.end(batch);
        batch.setBlendFunctionSeparate(src, dst, srcA, dstA);
        if (boxed) {
            batch.flush();
            ScissorStack.popScissors();
        }
        marks.draw(batch, veilFx, time, showTouches, glitchMarkRadius()); // over the notes and effects, under the HUD
        // ---- HUD-over
        drawExtras(delta);
        if (countdown >= 0f) overlay.drawResumeCountdown(batch, countdown, time);
        else if (!menuOpen) overlay.drawStartCountdown(batch, preroll, runTime);
        overlay.drawEndBanner(batch, engine.judgeMs(), engine.endMs(), engine.scores(), runTime,
            game.backdrop().sonar());
        // ---- top layer: pause scrim, corner HUD (drawn last), pause buttons; then all their text
        menu.drawScrim(batch);
        hud.drawCorners(batch, engine, introT, runTime, menuOpen, menuOpen ? 0f : pauseControl.holdProgress());
        if (curtained) { // the curtains blur everything under them but the pause menu (Kelvin 2026-10-31)
            text.start(batch);
            hud.drawCornerText(text, introT);
            text.replay();
            curtainFx.draw(batch);
            // the combo and the judgement word stay readable above the curtain (Kelvin 2026-12-06: under the
            // full-screen curtain at the start of My Soul Deep the combo could not be seen)
            if (curtainFx.clipBegin(batch, true)) {
                text.start(batch);
                hud.drawUnderText(text, engine, runTime, !menuOpen && countdown < 0f);
                text.replay();
                curtainFx.clipEnd(batch);
            }
        }
        menu.drawShapes(batch);
        text.start(batch);
        if (!curtained) hud.drawCornerText(text, introT);
        menu.drawText(text);
        text.replay();
        curtainFx.sceneEnd(batch);
        batch.end();
    }

    /**
     * Flushes the batch and clips what follows to the field's 16 : 10 box ({@link Field#boxLeft} etc.): the chart stays
     * in the box, the backdrop fills the screen (Kelvin 2026-12-06).
     *
     * @return true when a scissor was pushed (pop it after the chart)
     */
    private boolean clipToBox() {
        float l = Field.boxLeft(), b = Field.boxBottom();
        boxArea.set(l, b, Field.boxRight() - l, Field.boxTop() - b);
        viewport.calculateScissors(batch.getTransformMatrix(), boxArea, boxScissor);
        if (VeilRenderer.lowRes) {
            // the scene is smaller than the window (VeilRenderer.LOW_RES): so is the box on it
            float k = VeilRenderer.sceneScale;
            boxScissor.set(boxScissor.x * k, boxScissor.y * k, boxScissor.width * k, boxScissor.height * k);
        }
        batch.flush();
        return ScissorStack.pushScissors(boxScissor);
    }

    /**
     * Draws the veils over block B, leaving the judgement line strokes crisp, then the HUD beneath the notes
     * inside the veil it was kept out of ({@code clipped}).
     */
    private void drawVeils(boolean clipped) {
        LaneLayout lay = engine.layout();
        float ly = engine.lineY(Line.LOWER), lh = field.strokeHalf(Line.LOWER, runTime);
        float uy = engine.lineY(Line.UPPER), uh = field.strokeHalf(Line.UPPER, runTime);
        veilFx.draw(batch, ly, lh, uy, uh, lay.windowLeft(), lay.windowRight());
        if (!clipped || !veilFx.clipBegin(batch, true)) return;
        hud.drawUnder(batch, introT, runTime, !menuOpen);
        text.replay();
        veilFx.clipEnd(batch);
    }

    /** @return radius of a veiled finger's glitch mark: half a note's width in the average lane (Kelvin 16:55). */
    private float glitchMarkRadius() {
        LaneLayout lay = engine.layout();
        float sum = 0f;
        int n = 0;
        for (int i = 0; i < lay.count(); i++) {
            if (!lay.active(i)) continue;
            sum += lay.width(i);
            n++;
        }
        return n > 0 ? 0.5f * notes.headWidth(sum / n) : 64f;
    }

    /** Hook for subclasses: per-frame update before drawing (screen delta). */
    protected void updateExtras(float delta) {
    }

    /** Hook for subclasses to draw in the HUD-over pass (batch drawing, normal blend). */
    protected void drawExtras(float delta) {
    }

    /** Extra zone-hint pulse 0..1 (the tutorial pulses it to α .25, DESIGN §10.2). */
    protected float zoneHintPulse() {
        return 0f;
    }

    /**
     * How much of the centre something else owns, 0..1: the HUD combo there gives way to it. The end banner here;
     * the tutorial adds its closing title.
     */
    protected float centreCover() {
        return overlay.bannerCover(engine.judgeMs(), engine.endMs());
    }

    /** True when stray-touch dots are forced on (tutorial). */
    protected boolean forceStrayDots() {
        return false;
    }

    /** The zone hint's strength for {@link FieldRenderer#drawUnder}: 1 at ZONE HINT 50 %, up to α .25 in a pulse. */
    private float zoneStrength() {
        float base = FieldRenderer.ZONE_HINT_A;
        float a = base * settings.zoneHintStrength();
        float pulse = zoneHintPulse();
        if (pulse > 0f) a = Math.max(a, base + (0.25f - base) * pulse);
        return a / base;
    }

    /** Beat-phase feed for the backdrop (pulse each beat, ping each bar) and the Abyss corners. */
    private void updateBeat() {
        float beat = engine.visualBeat();
        if (!engine.isRunning() || beat < 0f || Float.isNaN(beat)) return;
        float fl = (float) Math.floor(beat);
        boolean bar = ((int) fl & 3) == 0;
        game.backdrop().setBeat(beat - fl, bar);
        if (fl != lastBeatFloor) {
            if (bar && difficulty == Difficulty.ABYSS && !Float.isNaN(lastBeatFloor)) abyssT = runTime;
            lastBeatFloor = fl;
        }
    }

    /** Line-glow beat pulse 1 → 0 over 180 ms after each beat. */
    private float beatPulse() {
        float beat = engine.visualBeat();
        if (beat < 0f || chart == null) return 0f;
        float ms = (float) chart.msBetween(Math.floor(beat), beat);
        return ms < 180f ? 1f - ms / 180f : 0f;
    }

    /** Abyss pressure (DESIGN §2.7, P1): the corners pulse {@code #FF2E88 @ .06} on bar downbeats. */
    private void drawAbyssPressure() {
        float t = runTime - abyssT;
        if (t < 0f || t > ABYSS_PULSE_SEC) return;
        float a = 0.06f * (1f - t / ABYSS_PULSE_SEC);
        float s = 1000f;
        float l = Field.boxLeft(), r = Field.boxRight(), lo = Field.boxBottom(), hi = Field.boxTop(); // the box's
        game.draw().glowDot(l, lo, s, Theme.GLITCH_M, a);
        game.draw().glowDot(r, lo, s, Theme.GLITCH_M, a);
        game.draw().glowDot(l, hi, s, Theme.GLITCH_M, a);
        game.draw().glowDot(r, hi, s, Theme.GLITCH_M, a);
    }

    // ================================================================== events

    private void consumeEvents() {
        HitFx fx = game.hitFx();
        boolean high = fx.quality() == HitFx.QUALITY_HIGH;
        while (engine.pollEvent(ev)) {
            Line line = ev.line;
            // where the note lands: its line, or its sea for a key written on one
            float ly = line == null ? ev.y : ev.note >= 0 ? engine.landY(chart.notes()[ev.note]) : engine.lineY(line);
            float ex = ev.x;
            if (line != null && ev.note >= 0) { // a key on a turned TIDE: where the TIDE turns it to
                seaPt[0] = ex;
                seaPt[1] = ly;
                if (notes.seaPoint(engine, chart.notes()[ev.note], engine.visualBeat(), seaPt)) {
                    ex = seaPt[0];
                    ly = seaPt[1];
                }
            }
            boolean sky = line == Line.UPPER; // explicit: lines may cross y = 540 (no guessing from y)
            boolean universal = ev.has(GameEvent.FLAG_UNIVERSAL);
            // a key's hit or LOST effect: where the key is drawn at its own beat, with its own movement, turn and
            // TIDE, not on its lane's line (Kelvin 2026-12-12); not drawn then (hidden, inactive lane): as before
            if (line != null && ev.note >= 0 && !universal && (ev.type == GameEvent.HIT || ev.type == GameEvent.LOST)) {
                Note n = chart.notes()[ev.note];
                if (notes.effectPoint(engine, n, n.judgement(), seaPt)) {
                    ex = seaPt[0];
                    ly = seaPt[1];
                }
            }
            boolean auto = ev.has(GameEvent.FLAG_AUTO);
            switch (ev.type) {
                case GameEvent.HIT: {
                    float x = universal ? ev.touchX : ex;
                    if (!universal) fx.tap(x, ly, ev.judgement, 1f, sky); // TIDE: no point effect (DESIGN §19.2)
                    hitFeedback(line, ly, x, universal, high);
                    if (universal) washHit(line, ev, runTime);
                    else contact(line, ly, true, auto); // TIDE: no contact ring at the finger either (§19.2)
                    hud.judgement(ev.judgement, ev.dtMs, ex, line, ly, runTime);
                    if (auto && autoHitMs == null) game.audio().playHit(ev.judgement, typeOf(ev));
                    // a DRAG sounds as it is judged, unless its sound was timed when it was caught early
                    else if (!auto && ev.has(GameEvent.FLAG_DRAG) && !dragSound[ev.note]) {
                        playAt(NoteType.DRAG, ev.timeMs);
                    }
                    break;
                }
                case GameEvent.CATCH:
                    // a DRAG caught early is a RESONANCE at its time: time its hit sound now, as autoplay's are
                    if (game.audio() != null && game.audio().timesHits()) {
                        playAt(NoteType.DRAG, ev.timeMs);
                        dragSound[ev.note] = true;
                    }
                    break;
                case GameEvent.HOLD_START: {
                    boolean based = ev.note >= 0 && holdBase(ev.note);
                    float bx = based ? basePt[0] : ex, by = based ? basePt[1] : ly;
                    if (ev.note >= 0) {
                        if (holdFx[ev.note] >= 0) fx.holdEnd(holdFx[ev.note], false);
                        holdFx[ev.note] = fx.holdStart(bx, by, ev.judgement, 1f, sky);
                    }
                    if (!ev.has(GameEvent.FLAG_REGRAB)) {
                        fx.head(bx, by, ev.judgement, 1f, sky); // the head's own splash (LOST heads: nothing)
                        hitFeedback(line, ly, ex, false, high);
                        hud.judgement(ev.judgement, ev.dtMs, ex, line, ly, runTime);
                    }
                    contact(line, ly, true, auto);
                    if (auto && autoHitMs == null) game.audio().playHit(ev.judgement, typeOf(ev));
                    else if (ev.has(GameEvent.FLAG_RESTED)) playAt(NoteType.HOLD, ev.timeMs); // no press to sound it
                    break;
                }
                case GameEvent.HOLD_END: {
                    boolean completed = ev.has(GameEvent.FLAG_COMPLETED);
                    int h = ev.note >= 0 ? holdFx[ev.note] : -1;
                    if (h >= 0) {
                        if (completed && holdEndBase(ev.note)) fx.holdMove(h, basePt[0], basePt[1]);
                        fx.holdEnd(h, completed); // a completed STREAM ends with its release splash at the base
                        holdFx[ev.note] = -1;
                    } else if (completed && !ev.has(GameEvent.FLAG_TIDE_STREAM)) {
                        boolean based = ev.note >= 0 && holdEndBase(ev.note);
                        // no held stream (effects were off at its head, or every slot was busy): the splash alone
                        fx.release(based ? basePt[0] : ex, based ? basePt[1] : ly, ev.judgement, 1f, sky);
                    }
                    if (completed) {
                        game.audio().playHoldEnd(); // optional Sounds/hold_end.* (DESIGN §5.14)
                        if (ev.has(GameEvent.FLAG_TIDE_STREAM)) {
                            tideWash.complete(line, ev.judgement == Judgement.RESONANCE, runTime, engine,
                                ev.note >= 0 ? chart.notes()[ev.note] : null);
                        }
                    } else {
                        fx.lost(ex, line == Line.UPPER ? ly - 120f : ly + 120f, 1f);
                        field.flash(line, ev.lane, false, runTime); // a TIDE STREAM (lane −1) flashes the window
                        hud.judgement(Judgement.LOST, 0f, ex, line, ly, runTime);
                        // a broken TIDE STREAM drains the tide level (unless another one keeps it up)
                        if (ev.has(GameEvent.FLAG_TIDE_STREAM) && !engine.tideRunning(line)) {
                            tideWash.drain(line, runTime);
                        }
                    }
                    break;
                }
                case GameEvent.LOST:
                    fx.lost(ex, line == Line.UPPER ? ly - 120f : ly + 120f, 1f);
                    if (universal) field.flashWindow(line, false, runTime);
                    else field.flash(line, ev.lane, false, runTime);
                    hud.judgement(Judgement.LOST, 0f, ex, line, ly, runTime);
                    break;
                case GameEvent.MINE:
                    if (Gdx.graphics.getFrameId() != mineSoundFrame) {
                        mineSoundFrame = Gdx.graphics.getFrameId();
                        game.audio().playMine(); // optional Sounds/mine.* (DESIGN §5.15), silent when absent
                    }
                    feedback.mineShock(ev.touchX, ly, runTime);
                    field.flash(line, ev.lane, true, runTime);
                    hud.mineBreak();
                    hud.mineWord(ex, line, ly, runTime); // red LOST word (Kelvin 2026-10-12 00:42)
                    break;
                case GameEvent.EMPTY:
                    if (line != null) {
                        contact(line, ly, false, false);
                    } else if ((strayDots || forceStrayDots()) && ev.pointer >= 0 && !controlAt(ev.touchX, ev.touchY)) {
                        feedback.stray(ev.touchX, ev.touchY, runTime);
                    }
                    break;
                default:
                    break;
            }
        }
    }

    /**
     * Hit ripple (High) or bead and EARLY/LATE chevron for a judged lane hit (TIDE: the tide wash, in consumeEvents).
     */
    /**
     * A TIDE hit's wash: under the TIDE's own length when it has one and lies flat (Kelvin 2026-12-11), else across
     * the window.
     */
    private void washHit(Line line, GameEvent ev, float now) {
        boolean res = ev.judgement == Judgement.RESONANCE;
        if (ev.note < 0) {
            tideWash.hit(line, res, now);
            return;
        }
        // the event names its group's first TIDE: every TIDE of the group washes under itself (Kelvin 2026-12-13)
        Note n = chart.notes()[ev.note];
        Note[] group = line != null ? chart.universals(line) : null;
        int from = n.groupStart(), to = from + n.groupSize();
        if (group == null || from < 0 || to > group.length) {
            washUnder(line, n, res, now);
            return;
        }
        for (int i = from; i < to; i++) washUnder(line, group[i], res, now);
    }

    /** One TIDE's part of the tide wash: under its length, or the whole window. */
    private void washUnder(Line line, Note n, boolean res, float now) {
        float x0 = Float.NaN, x1 = Float.NaN;
        float lb = engine.visualBeat();
        if (notes.tideFrame(engine, n, lb, tideFr)) { // a turned TIDE washes along itself (Kelvin 2026-12-17)
            tideWash.slant(line, res, now, tideFr[0], tideFr[1], tideFr[2], tideFr[3]);
            return;
        }
        if (n.spanned()) {
            LaneLayout lay = engine.layout();
            x0 = NoteRenderer.tideLeft(lay, n, lb);
            x1 = NoteRenderer.tideRight(lay, n, lb);
        }
        tideWash.hit(line, res, now, x0, x1);
    }

    private void hitFeedback(Line line, float ly, float x, boolean universal, boolean high) {
        if (line == null || universal) return; // TIDE: the tide wash swells the whole line instead (DESIGN §19.2)
        if (high) field.ripple(line, x, 4f, runTime);
        else field.bead(line, x, runTime);
        if (settings.showsEarlyLate(ev.judgement, ev.dtMs)) {
            feedback.chevron(x, line, ly, ev.dtMs > 0f, runTime);
        }
    }

    /** Contact ring and brackets of a touch (DESIGN §5.10); autoplay pulses the lane column instead. */
    private void contact(Line line, float ly, boolean judged, boolean auto) {
        if (line == null) return;
        if (auto) {
            field.pulseColumn(line, ev.lane);
            return;
        }
        float x = ev.pointer >= 0 ? ev.touchX : ev.x;
        feedback.contact(x, ly, judged, runTime);
        LaneLayout lay = engine.layout();
        if (ev.lane >= 0 && ev.lane < lay.count() && lay.active(ev.lane)) {
            feedback.brackets(lay.left(ev.lane), lay.right(ev.lane), ly, runTime);
        }
    }

    /** Height of the demo mine's red LOST word above the mine centre (judgement display "At lane"). */
    private static final float MINE_WORD_RISE = 56f;

    /**
     * Tutorial demo: paints a lane-note head with its leading edge centred on (x, y) (a sky head hangs
     * below it, a ground head stands on it) at the current note size, using the chart's own painters. Call
     * from {@link #drawExtras} (normal blend, atlas batch).
     */
    protected void drawNoteDemo(float x, float y, float laneWidth, boolean upper, float alpha) {
        float w = notes.headWidth(laneWidth);
        float h = notes.noteHeight();
        Color c = upper ? Theme.SKY_NOTE : Theme.GROUND_NOTE;
        Color deep = upper ? Theme.SKY_NOTE_DEEP : Theme.GROUND_NOTE_DEEP;
        notes.paintLaneNote(upper, x, y, w, h, upper ? 180f : 0f, c, deep, alpha, 1f, 0f, 0f, 0f, 0f, 0f, false);
        notes.batch().setColor(Color.WHITE);
    }

    /** Tutorial demo: paints an upright mine body centred on (cx, cy), as wide as in a lane {@code laneWidth} wide. */
    protected void drawMineDemo(float cx, float cy, float laneWidth, float alpha) {
        float mw = laneWidth * GameEngine.MINE_BOX;
        float mh = notes.mineHeight();
        notes.paintMine(cx, cy - mh * 0.5f, mw, mh, 0f, alpha); // (x, y) is the leading-edge centre
        notes.batch().setColor(Color.WHITE);
    }

    /**
     * Tutorial demo: what a touched mine at (x, y) shows (DESIGN §5.15 and Kelvin's red LOST): the
     * contact ring, the shock rings and the red LOST word. No sound, and the combo and score never change.
     */
    protected void demoMineTouch(float x, float y) {
        feedback.contact(x, y, false, runTime);
        feedback.mineShock(x, y, runTime);
        // the red LOST word MINE_WORD_RISE above the mine (an at-lane word sits ZONE + 24 above its ground
        // line) in every judgement mode but Off: Kelvin's chart plays real notes during this demo
        hud.demoMineWord(x, Line.LOWER, y + MINE_WORD_RISE - FieldRenderer.zone() - 24f, runTime);
    }

    /** True when (x, y) is on a HUD control (no stray dot there). Subclasses add their controls. */
    protected boolean controlAt(float x, float y) {
        return pauseControl.contains(x, y);
    }

    /** Moves the effects of every held STREAM to its base as drawn this frame (DESIGN §5.9). */
    private void moveHoldFx() {
        HitFx fx = game.hitFx();
        for (int k = 0; k < engine.activeHoldCount(); k++) {
            int i = engine.activeHold(k);
            if (holdFx[i] < 0) continue; // TIDE STREAMs have no stream FX slot (no HOLD_START)
            if (holdBase(i)) fx.holdMove(holdFx[i], basePt[0], basePt[1]);
        }
    }

    /**
     * Puts into {@link #basePt} the point the effects of STREAM {@code note} start from (Kelvin 2026-10-26 13:25:
     * always at the note's base): its key's hit point as drawn now ({@link NoteRenderer#effectPoint}), or before
     * its own beat (an early head) where the key lands on the line, as a DROP's splash does.
     *
     * @return false when the note is not drawn now (hidden, inactive lane)
     */
    private boolean holdBase(int note) {
        Note n = chart.note(note);
        return notes.effectPoint(engine, n, Math.max(engine.visualBeat(), n.judgement()), basePt);
    }

    /**
     * Like {@link #holdBase}, for the release splash of a completed STREAM: where its base is drawn when the STREAM
     * ends, never later (Kelvin 2026-10-31 15:03: the end comes after the note's movement events, which would put the
     * base back on the line in its lane).
     */
    private boolean holdEndBase(int note) {
        Note n = chart.note(note);
        float beat = Math.min(Math.max(engine.visualBeat(), n.judgement()), n.endBeat());
        return notes.effectPoint(engine, n, beat, basePt);
    }

    // ================================================================== input

    /** Event timestamp of the event being processed (nanoTime base), robust to backends without one. */
    private long eventNanos() {
        long now = engine.clock().nanoTime();
        long t = Gdx.input != null ? Gdx.input.getCurrentEventTime() : 0L;
        if (t <= 0L || t > now || now - t > 1_000_000_000L) return now;
        return t;
    }

    /** Plays the hit sound of the note the press at {@code ns} judged, by its kind, and of a TIDE judged with it. */
    private void playInputHit(long ns) {
        // a press that judged a DRAG alone (no grade of its own) leaves the sound to the DRAG's HIT
        if (engine.lastInputJudgement() == null) return;
        game.audio().playHit(engine.lastInputJudgement(), engine.lastInputType(), hitNanos(ns));
        if (engine.lastInputJointTide()) {
            game.audio().playHit(engine.lastInputJudgement(), NoteType.UNIVERSAL, hitNanos(ns));
        }
    }

    /** @return the kind of the note an event is about, or null */
    private NoteType typeOf(GameEvent e) {
        return e.note >= 0 ? chart.notes()[e.note].type() : null;
    }

    /**
     * When the hit sound of the press at {@code ns} that judged a note should be heard: at once, early or late, so
     * an early press sounds early (Kelvin 2026-12-18 「我如果提早打，打击音效并没有提早出现」; an early press waited
     * for its note's time from 8.92 until 8.94). With {@link #hitAlignMs} the chart runs ahead by the output's latency,
     * so "at once" is heard with the music where the press was.
     */
    private long hitNanos(long ns) {
        return ns;
    }

    /**
     * How much later than the chart's own time a hit sound is to be heard: the chart runs {@link #hitAlignMs} ahead
     * of the heard music, so a sound timed on chart time is pushed back by it to land with the music's beat.
     */
    private long alignNanos() {
        return (long) (hitAlignMs * 1e6);
    }

    @Override
    protected boolean onTouchDown(float x, float y, int pointer, int button) {
        long ns = eventNanos();
        if (menuOpen) {
            engine.touchDown(pointer, x, y, ns); // tracked only (paused)
            menu.touchDown(x, y, pointer);
            return true;
        }
        int r = engine.touchDown(pointer, x, y, ns);
        marks.down(pointer, x, y, r == GameEngine.INPUT_VEILED, time);
        if (r == GameEngine.INPUT_JUDGED) {
            playInputHit(ns);
            if (settings.haptics == Settings.HAPTICS_ALL) Haptics.light();
        } else if (r == GameEngine.INPUT_EMPTY && settings.hitSoundMode == Settings.HIT_ON_ANY_ZONE_TAP) {
            game.audio().playHit(null, null);
        }
        // a touch that did nothing in gameplay (outside both zones, an empty zone, inside a veil, or not running)
        // may belong to a subclass control first (the tutorial's SKIP pill); a touch the pause control would not
        // count (it judged, re-grabbed, touched a mine or covers a running TIDE STREAM) never reaches it
        if ((r == GameEngine.INPUT_STRAY || r == GameEngine.INPUT_IGNORED || r == GameEngine.INPUT_EMPTY
            || r == GameEngine.INPUT_VEILED) && !PauseControl.judges(engine, r, y)) {
            if (extraTouchDown(x, y, pointer)) return true;
        }
        // the touch already reached gameplay; now the pause control may count it
        int p = pauseControl.touchDown(engine, r, pointer, x, y, ns, settings.pauseMode, pauseEnabled());
        if (p == PauseControl.PAUSE) openPause("tap");
        else if (p == PauseControl.HINT) hud.pauseHint(runTime);
        return true;
    }

    @Override
    protected boolean onTouchDragged(float x, float y, int pointer) {
        engine.touchDragged(pointer, x, y, eventNanos());
        if (menuOpen) menu.touchDragged(x, y, pointer);
        extraTouchDragged(x, y, pointer);
        pauseControl.touchDragged(pointer, x, y);
        return true;
    }

    @Override
    protected boolean onTouchUp(float x, float y, int pointer, int button) {
        engine.touchUp(pointer, x, y, eventNanos());
        if (menuOpen) menu.touchUp(x, y, pointer);
        extraTouchUp(x, y, pointer);
        if (pauseControl.touchUp(pointer, x, y, settings.pauseMode) == PauseControl.PAUSE && pauseEnabled()) {
            openPause("tap");
        }
        return true;
    }

    @Override
    protected void onTouchCancel(int pointer) {
        engine.touchCancelled(pointer, eventNanos());
        menu.cancel();
        extraTouchCancel(pointer);
        pauseControl.touchCancelled(pointer);
    }

    /**
     * Hook: a touch that did nothing in gameplay ({@code INPUT_STRAY} outside both zones, {@code INPUT_EMPTY} in
     * a zone with nothing to judge, no mine touched and no running TIDE STREAM covered, {@code INPUT_VEILED}
     * inside a veil, {@code INPUT_IGNORED} while the run is not running), before the pause control sees it; return
     * true to consume it (the pause control then neither counts nor cancels it).
     */
    protected boolean extraTouchDown(float x, float y, int pointer) {
        return false;
    }

    /** Hook: every drag (after the engine). */
    protected void extraTouchDragged(float x, float y, int pointer) {
    }

    /** Hook: every release (after the engine). */
    protected void extraTouchUp(float x, float y, int pointer) {
    }

    /** Hook: a cancelled pointer. */
    protected void extraTouchCancel(int pointer) {
    }

    @Override
    protected boolean onKeyDown(int keycode) {
        if (keycode == com.badlogic.gdx.Input.Keys.PAUSE) {
            onBack(); // the keyboard's Pause key works like Esc: pause at once, or resume
            return true;
        }
        if (menuOpen && (keycode == com.badlogic.gdx.Input.Keys.ENTER
            || keycode == com.badlogic.gdx.Input.Keys.NUMPAD_ENTER)) {
            startCountdown();
            return true;
        }
        long ns = eventNanos();
        int r = engine.keyDown(keycode, ns);
        if (r == GameEngine.INPUT_JUDGED) {
            playInputHit(ns);
        } else if (r == GameEngine.INPUT_EMPTY && settings.hitSoundMode == Settings.HIT_ON_ANY_ZONE_TAP) {
            game.audio().playHit(null, null);
        }
        return GameKeys.slotOf(keycode) >= 0;
    }

    /**
     * Releases gameplay keys and mouse presses whose "up" event never arrived (the window lost
     * focus while they were down), so their lane does not stay lit. Desktop only: there the polled
     * state and the events come from the same poll; on a phone the event may still be queued.
     */
    private void dropLostInput() {
        if (Gdx.app.getType() != com.badlogic.gdx.Application.ApplicationType.Desktop) return;
        for (int s = 0; s < GameKeys.SLOTS; s++) {
            int key = GameKeys.keycode(s);
            if (engine.keyDown(s) && key >= 0 && !Gdx.input.isKeyPressed(key)) engine.keyUp(key, engine.clock().nanoTime());
        }
        for (int p = 0; p < GameEngine.MAX_POINTERS; p++) {
            if (engine.pointerDown(p) && !Gdx.input.isTouched(p)) engine.touchCancelled(p, engine.clock().nanoTime());
        }
    }

    @Override
    protected boolean onKeyUp(int keycode) {
        engine.keyUp(keycode, eventNanos());
        return GameKeys.slotOf(keycode) >= 0;
    }

    @Override
    protected void onBack() {
        if (resultSent) return;
        if (menuOpen) startCountdown();
        else openPause("key");
    }

    // ------------------------------------------------------------------ pause

    /** True while the pause control may pause: the run or its pre-roll is going, no menu, no countdown. */
    private boolean pauseEnabled() {
        return chart != null && !resultSent && !menuOpen && countdown < 0f && (engine.isRunning() || preroll >= 0f);
    }

    /** Opens the pause menu (freezes the run). No-op once the run is over (the music and the notes have ended). */
    protected void openPause() {
        openPause("key");
    }

    private void openPause(String by) {
        // nothing is left to play after the end, and quitting from the pause would lose the record (Kelvin 2026-10-17)
        if (chart == null || resultSent || engine.isFinished() || engine.judgeMs() >= engine.endMs()) return;
        engine.pause();
        dropQueuedHits();
        menuOpen = true;
        countdown = -1f;
        countIn = false;
        pausedBy = by;
        pauseControl.reset();
        hud.clearPauseHint();
        menu.open(settings != null && settings.zh());
        if ("tap".equals(by)) ClickSound.play(); // the pause control is a button too
    }

    private void startCountdown() {
        if (!menuOpen) return;
        menuOpen = false;
        menu.close();
        pauseControl.reset();
        applyOffsets();
        engine.clock().setVolume(game.audio().musicVolume());
        if (!started) return; // paused before the cover opened: the start logic runs the pre-roll
        if (preroll >= 0f) {
            preroll = 0f; // paused during the pre-roll: it starts again from the 3 (DESIGN §5.11)
            return;
        }
        countdown = 3f * COUNT_STEP_SEC;
        // on Android the music runs in through the count, unheard, and is in step as it ends (Kelvin 2026-10-21 15:09)
        countIn = engine.startCountIn(COUNT_IN_MS);
    }

    /**
     * Lists autoplay's hit sounds into {@link #autoHitMs} and {@link #autoHitType}: the song times (ms, ascending) of
     * every note but mines, each with its own sound (Kelvin 2026-12-25), but a line's TIDEs of one instant once, as one
     * press judges them, and at most {@link #CHORD_SOUNDS} of a kind at an instant (more are no louder).
     */
    private void listHitTimes(Chart chart) {
        int count = 0;
        Note[] notes = new Note[chart.notes().length];
        for (Note note : chart.notes()) if (note.type().judged() && !note.fake()) notes[count++] = note;
        Arrays.sort(notes, 0, count, new Comparator<Note>() {
            @Override
            public int compare(Note a, Note b) {
                return Double.compare(a.judgementMs(), b.judgementMs());
            }
        });
        double[] ms = new double[count];
        NoteType[] type = new NoteType[count];
        Line[] line = new Line[count];
        int u = 0;
        for (int i = 0; i < count; i++) {
            double t = notes[i].judgementMs();
            boolean tide = notes[i].type() == NoteType.UNIVERSAL;
            int same = 0;
            for (int k = u - 1; k >= 0 && t - ms[k] < 1.0; k--) {
                if (type[k] == notes[i].type() && (!tide || line[k] == notes[i].line())) same++;
            }
            if (same >= (tide ? 1 : CHORD_SOUNDS)) continue;
            ms[u] = t;
            line[u] = notes[i].line();
            type[u++] = notes[i].type();
        }
        autoHitMs = Arrays.copyOf(ms, u);
        autoHitType = Arrays.copyOf(type, u);
    }

    /**
     * Autoplay with a timed output: hands each hit sound over {@link #AUTO_HIT_AHEAD_MS} before its note, to be
     * heard as the music reaches it (the judging, a frame later, plays none). Only while the run's time runs.
     * Placed on chart time (the clock less the audio offset), the time the notes are judged and drawn on.
     */
    private void queueAutoHits() {
        if (autoHitMs == null || !engine.isRunning()) return;
        SongClock clock = engine.clock();
        long now = clock.nanoTime();
        double t = clock.timeAtNanos(now) - engine.audioOffsetMs();
        while (autoHitNext < autoHitMs.length && autoHitMs[autoHitNext] <= t + AUTO_HIT_AHEAD_MS) {
            game.audio().playHit(Judgement.RESONANCE, autoHitType[autoHitNext],
                now + alignNanos() + (long) ((autoHitMs[autoHitNext] - t) * 1e6));
            autoHitNext++;
        }
    }

    /**
     * Plays the hit sound of a DRAG, or of a STREAM head taken without a press, so it is heard at chart time
     * {@code ms} (the clock less the audio offset, as notes are judged on): at once when that has passed, else timed
     * by the output.
     */
    private void playAt(NoteType type, double ms) {
        if (game.audio() == null) return;
        SongClock clock = engine.clock();
        long now = clock.nanoTime();
        double t = clock.timeAtNanos(now) - engine.audioOffsetMs();
        game.audio().playHit(Judgement.RESONANCE, type,
            now + alignNanos() + (ms <= t ? 0L : (long) ((ms - t) * 1e6)));
    }

    /**
     * The run paused: hit sounds not yet heard are dropped; autoplay's are handed over again after the resume, and a
     * caught DRAG's sound when it is judged.
     */
    private void dropQueuedHits() {
        if (game.audio() != null) game.audio().cancelTimedHits();
        double t = engine.clock().nowMs() - engine.audioOffsetMs();
        Note[] all = chart != null ? chart.notes() : null;
        for (int i = 0; all != null && i < Math.min(all.length, dragSound.length); i++) {
            if (dragSound[i] && engine.noteState(i) == GameEngine.STATE_PENDING && all[i].judgementMs() > t) {
                dragSound[i] = false;
            }
        }
        if (autoHitMs == null) return;
        autoHitNext = 0;
        while (autoHitNext < autoHitMs.length && autoHitMs[autoHitNext] <= t) autoHitNext++;
    }

    /**
     * The chart's opacity factor at {@code left} seconds of the resume countdown: {@link #COUNT_FADE_FROM} as it
     * starts, rising evenly to 1 as it ends (Kelvin 2026-10-21 15:40).
     */
    static float countFade(float left) {
        float done = 1f - left / (3f * COUNT_STEP_SEC);
        return COUNT_FADE_FROM + (1f - COUNT_FADE_FROM) * MathUtils.clamp(done, 0f, 1f);
    }

    private void retryRun() {
        if (tutorial()) game.startTutorial();
        else game.startGameplay(song, difficulty, autoplay);
    }

    private void quitRun() {
        game.transitionTo(game.map(), TransitionLayer.Style.IRIS);
    }

    /** Ends the run now and shows its result (the tutorial's SKIP). */
    protected void finishNow() {
        if (resultSent || chart == null) return;
        resultSent = true;
        countdown = -1f; // a resume countdown in progress (tutorial SKIP) must not resume the run behind the result
        countIn = false;
        engine.pause();
        game.showResult(buildResult());
    }

    // ================================================================== result

    /** Builds the result of the finished run. */
    protected PlayResult buildResult() {
        PlayResult.Builder b = PlayResult.builder();
        if (song != null) {
            b.chart(song.id(), difficulty).info(song.title(), song.artist())
                .constant(song.constant(difficulty), song.constantText(difficulty));
        } else {
            b.chart(chart.title(), difficulty).info(chart.title(), chart.artist())
                .constant(chart.chartConstantValue(0f), chart.chartConstant());
        }
        engine.fillResult(b);
        return b.tutorial(tutorial()).timestamp(System.currentTimeMillis()).build();
    }
}

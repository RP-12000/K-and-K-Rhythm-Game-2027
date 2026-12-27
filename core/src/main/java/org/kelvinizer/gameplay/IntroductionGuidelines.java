package org.kelvinizer.gameplay;

import org.kelvinizer.gameplay.GuidingText.Anchor;
import org.kelvinizer.gameplay.GuidingText.Style;
import org.kelvinizer.play.Judgement;
import org.kelvinizer.profile.Settings;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 教学关卡的全部定时字幕，英文和中文各一套，按语言设置选用；拍点和位置按 Kelvin 手写的谱面（2026-10-17）手工排好。
 * 2026-12-26 起 137 拍以后按 Kelvin 重写的谱面和文案重排：水雷不明说，只在 200 拍的字幕里暗示；原来的安魂曲挪到结尾。
 * The tutorial's timed captions (DESIGN §10.2, §17.3) for {@code Introduction/Shallow.json} ({@code Surface.json}
 * in the old file names): 120 BPM,
 * {@code offsetMs} 27. The chart is hand-charted by Kelvin (2026-10-17, 102 notes); the old v3 generator
 * no longer owns it or this class. The captions are timed and placed by hand to the chart: a
 * centred caption is gone before notes appear, and a side or half-screen plate sits over lanes that stay free while it
 * shows. After changing the chart or a caption, check that no caption plate covers an unjudged
 * note at 16:9, 20:9 and 4:3, EN and 中文.
 *
 * <p>Since 2026-12-26 the music has 32 s (64 beats) more at beat 136, Kelvin rewrote the chart, and every caption from
 * beat 137 on is new or moved to fit it.
 *
 * <p>Verse 1 has no notes: the HUD tour (corner HUD; the pause label follows PAUSE INPUT), the judgements
 * with EARLY / LATE, the two lines and 垂直判定 (whole columns, on until 193.75). Then one lesson per mechanic: bottom
 * DROPs and TIDEs centred before their notes; surface DROPs, bottom and surface STREAMs and TIDE STREAMs on plates
 * beside them; RIPPLEs, lane lines that move, keys between two lanes, the 垂判 arrows, and a TIDE as a judgement line.
 * MINEs are never explained (Kelvin 2026-12-26: 「所有水雷相关的不要明说」): the caption over the flashing keys at 200 only hints that they are to be hit exactly, not avoided. The
 * requiem, which used to play there, closes the song in place of the empty dialogue lines. The closing title reads
 * {@code K & K} like the game's name (Kelvin 2026-10-21 04:57); the HUD combo under it gives way while it shows
 * ({@link IntroductionScreen}).
 *
 * <p>{@code zh} picks the Chinese text of every caption (Language = 中文); positions and beats are the
 * same. Judgement words and the EARLY / LATE tags stay English, as in the HUD. Beat windows used by
 * {@link IntroductionScreen} for its demos are exposed as constants.
 */
public final class IntroductionGuidelines {
    /** HUD tour (beats): the score label arrives on the verse-1 hit; one label per beat after it. */
    public static final float TOUR_START = 32f;
    /** Every tour label fully visible until here, gone a beat later (40.5). */
    public static final float TOUR_END = 39.5f;
    /** The pause label (top right), worded for the PAUSE INPUT mode: DOUBLE-TAP HERE TO PAUSE by default. */
    public static final float PAUSE_START = 33f;
    /** COMBO · CENTRE and the ghost combo. */
    public static final float COMBO_START = 34f;
    /** SONG &amp; DIFFICULTY · BOTTOM LEFT. */
    public static final float CHIP_START = 35f;
    /** TIME · BOTTOM RIGHT. */
    public static final float TIME_START = 36f;
    /** The pause control plays its double-tap hint every 1.6 s from here (never pausing; double-tap mode only) ... */
    public static final float PAUSE_DEMO_START = 34f;
    /** ... until the tour labels start to fade. */
    public static final float PAUSE_DEMO_END = 39.5f;
    /** Judgement lines (RESONANCE, ECHO, LOST, EARLY / LATE one beat apart) with demo hits beside them. */
    public static final float GRADES_START = 40.5f;
    /** End of the judgement lines (gone half a beat later, when the two lines are introduced). */
    public static final float GRADES_END = 52f;
    /** The EARLY / LATE line. */
    public static final float TIMING_START = 43.5f;
    /** The centre word shows ECHO with an EARLY or LATE tag every 1.5 s from here to GRADES_END. */
    public static final float EARLY_LATE_START = 44f;
    /** NOTES FALL TO THE LOWER LINE OR RISE TO THE UPPER LINE. */
    public static final float LINES_START = 52.5f;
    /** Ghost DROP heads fall to the ground line and rise to the sky line (2-beat loop) ... */
    public static final float FALL_RISE_START = 53f;
    /** ... until the line instruction fades. */
    public static final float FALL_RISE_END = 58f;
    /** VERTICAL JUDGEMENT; stray dots are forced on from here ... */
    public static final float ZONES_START = 58.5f;
    /** ... through the DROP, TIDE and STREAM lessons (the last sky STREAM ends at 123). */
    public static final float ZONES_END = 123f;

    /** The nine kinds of notes on show; the fake notes of the chart fade with them. */
    public static final float KINDS_START = 64f;
    /** Every kind fully visible until here, gone half a beat later. */
    public static final float KINDS_END = 69.5f;
    /** The notes of the chart flash blue and red from here, one beat each ... */
    public static final float FLASH_START = 200f;
    /** ... half a beat each from here ... */
    public static final float FLASH_FAST = 208f;
    /** ... until here. */
    public static final float FLASH_END = 212f;
    /** The closing curtain covers the centre from here and blurs every caption after it. */
    public static final float CURTAIN_START = 289f;

    /** The tour's pause label per PAUSE INPUT mode, in {@link Settings#pauseMode} order (hold, double tap, tap). */
    private static final String[] PAUSE_LABEL_EN = {
        "HOLD HERE TO PAUSE", "DOUBLE-TAP HERE TO PAUSE", "TAP HERE TO PAUSE"};
    private static final String[] PAUSE_LABEL_ZH = {"按住这里暂停", "双击这里暂停", "点击这里暂停"};

    private final List<GuidingText> guidelines = new ArrayList<>();
    private final List<GuidingText> view = Collections.unmodifiableList(guidelines);
    private final boolean zh;
    private final int pauseMode;

    /** Builds the English caption list once (double-tap pause). */
    public IntroductionGuidelines() {
        this(false);
    }

    /** Builds the caption list once, in Chinese when {@code zh} (Language = 中文), else in English; double tap. */
    public IntroductionGuidelines(boolean zh) {
        this(zh, Settings.PAUSE_DOUBLE_TAP);
    }

    /**
     * Builds the caption list once, in Chinese when {@code zh}, with the pause label worded for {@code pauseMode}
     * ({@link Settings#PAUSE_HOLD}, {@link Settings#PAUSE_DOUBLE_TAP} or {@link Settings#PAUSE_SINGLE_TAP}; others
     * read as the double tap).
     */
    public IntroductionGuidelines(boolean zh, int pauseMode) {
        this.zh = zh;
        this.pauseMode = pauseMode >= 0 && pauseMode < PAUSE_LABEL_EN.length ? pauseMode : Settings.PAUSE_DOUBLE_TAP;
        // 0-32: title and story (Kelvin's copy); from 0.5, as the song may start a little past beat 0
        add("WELCOME TO", "欢迎来到", 0.5f, 31f, 1f, 1f, 960f, 889f, 40f, Style.HEADING, Anchor.WORLD);
        add("Kelvinizer and Kathlina",
            "Kelvinizer and Kathlina", 0.5f, 31f, 1f, 1f, 960f, 787f, 72f, Style.STORY, Anchor.WORLD);
        add("Here lies the story of a boy and a girl, trapped in a dark world.",
            "这是一个男孩和一个女孩的故事，他们被困在一个黑暗的世界里。", 8f, 31f, 1f, 1f, 960f, 656f, 32f,
            Style.NARRATIVE, Anchor.WORLD);
        add("The only way out is to descend deeper into the unknown.",
            "唯一的出路，是向未知的更深处下潜。", 16f, 31f, 1f, 1f, 960f, 587f, 32f, Style.NARRATIVE, Anchor.WORLD);
        add("And to uncover their darkest secrets and the tragic truth.",
            "并揭开他们最深的秘密，和那个悲剧的真相。", 24f, 31f, 1f, 1f, 960f, 518f, 32f, Style.NARRATIVE,
            Anchor.WORLD);

        // 32-40.5: HUD tour, each label beside its corner (resolved by IntroductionScreen)
        add("SCORE · TOP LEFT", "分数 · 左上", TOUR_START, TOUR_END, 1f, 1f, 0f, 0f, 26f, Style.LABEL, Anchor.HUD_SCORE);
        add(PAUSE_LABEL_EN[this.pauseMode],
            PAUSE_LABEL_ZH[this.pauseMode], PAUSE_START, TOUR_END, 1f, 1f, 0f, 0f, 26f, Style.LABEL, Anchor.HUD_PAUSE);
        add("COMBO · CENTRE", "连击 · 中央", COMBO_START, TOUR_END, 1f, 1f, 960f, 733f, 26f, Style.LABEL, Anchor.WORLD);
        add("SONG & DIFFICULTY · BOTTOM LEFT",
            "曲目与难度 · 左下", CHIP_START, TOUR_END, 1f, 1f, 0f, 0f, 26f, Style.LABEL, Anchor.HUD_CHIP);
        add("TIME · BOTTOM RIGHT",
            "时间 · 右下", TIME_START, TOUR_END, 1f, 1f, 0f, 0f, 26f, Style.LABEL, Anchor.HUD_TIME);

        // 40.5-52.5: judgements and EARLY / LATE (demo hits beside the words, a demo ECHO with its tag at the centre)
        grade("— RIGHT ON THE BEAT (±66 ms)", "— 共鸣 · 正中节拍（±66 ms）", Judgement.RESONANCE, GRADES_START, 889f);
        grade("— CLOSE (±133 ms)", "— 回响 · 接近（±133 ms）", Judgement.ECHO, GRADES_START + 1f, 822f);
        grade("— MISSED", "— 迷失 · 未击中", Judgement.LOST, GRADES_START + 2f, 756f);
        timing("— TOO SOON / TOO LATE", "— 过早 / 过晚", TIMING_START, 689f);

        // 52.5-64: the two lines (ghost notes fall and rise; labels at the lines)
        add("NOTES FALL TO THE LOWER LINE OR RISE TO THE UPPER LINE",
            "音符会落向下判定线，或升向上判定线", LINES_START, 58f, 0.5f, 0.5f, 960f, 600f, 30f, Style.BODY,
            Anchor.WORLD);
        add("UPPER JUDGEMENT LINE", "上判定线", 53f, 63f, 1f, 1f, 960f, -58f, 26f, Style.LABEL, Anchor.SKY);
        add("LOWER JUDGEMENT LINE", "下判定线", 53f, 63f, 1f, 1f, 960f, 58f, 26f, Style.LABEL, Anchor.GROUND);

        // 58.5-64: 垂判, on from the start of the chart to 193.75: a note's column counts at any height
        add("VERTICAL JUDGEMENT",
            "垂直判定", ZONES_START, 63.5f, 0.5f, 0.5f, 960f, 711f, 40f, Style.HEADING, Anchor.WORLD);
        add("TAP ANYWHERE IN A NOTE'S LANE, AT ANY HEIGHT",
            "点音符所在的那条轨道就行，高低不限", 58.5f, 63.5f, 0.5f, 0.5f, 960f, 600f, 30f, Style.BODY,
            Anchor.WORLD);

        // 64-70: the nine kinds of notes, shown by fake notes of the chart one kind after another (x 350 / 655 / 960 /
        // 1265 / 1590; the surface row at 790, the bottom row at 410, the RIPPLE at 600)
        add("NINE KINDS OF NOTES", "九种按键", KINDS_START, KINDS_END, 0.5f, 0.5f, 960f, 985f, 40f, Style.HEADING,
            Anchor.WORLD);
        add("UPPER", "上", KINDS_START, KINDS_END, 0.5f, 0.5f, 112f, 790f, 26f, Style.LABEL, Anchor.WORLD);
        add("LOWER", "下", KINDS_START, KINDS_END, 0.5f, 0.5f, 112f, 410f, 26f, Style.LABEL, Anchor.WORLD);
        kind("DROP", "水滴", 0, 350f, 600f);
        kind("STREAM", "水流", 1, 655f, 600f);
        kind("TIDE", "浪花", 2, 960f, 600f);
        kind("TIDE STREAM", "潮汐", 3, 1265f, 600f);
        kind("RIPPLE", "涟漪", 4, 1590f, 520f);
        add("THE FIRST FOUR COME AS UPPER AND LOWER, PLUS THE RIPPLE",
            "前四种都分上下，再加上涟漪", KINDS_START, KINDS_END, 0.5f, 0.5f, 960f, 235f, 30f, Style.BODY,
            Anchor.WORLD);

        // The lessons: a plate over the right four lanes (centre 1440) under a sample, a fake note of the chart around
        // y 880. L1 Bottom DROPs: 70.5-74.5, notes 76-80 (first visible 74.5)
        lesson("DROPS", "水滴", "WHEN THEY REACH\nTHE LOWER LINE,\nTAP THEIR LANE", "落到下判定线时，\n点击它的轨道",
            70.5f, 74f, 1440f);
        // L2 Surface DROPs: 80.5-88, notes 84-88 rise in lanes 0.5, -0.5, -2.5
        lesson("DROPS", "水滴", "WHEN THEY REACH\nTHE UPPER LINE,\nTAP THEIR LANE", "升到上判定线时，\n点击它的轨道",
            80.5f, 87.5f, 1440f);
        // L5 TIDEs: 88.5-94, notes 96-104 (first visible 94.5)
        lesson("TIDES", "浪花", "WHEN THEY REACH\nTHEIR LINE, TAP\nANYWHERE ON IT", "抵达判定线时，\n点击判定线任意位置都行",
            88.5f, 93.5f, 1440f);
        // L3 Bottom STREAM: 104.5-110, over the right two lanes only: the note itself falls in lane 1.5 (108-112)
        lesson("STREAMS", "水流", "WHEN THEY REACH\nTHE LOWER LINE,\nHOLD TO THE END\nWITH ONE FINGER",
            "落到下判定线时按住，\n同一根手指按到底", 104.5f, 109.5f, 1665f);
        // L3b Surface STREAM: 112.5-119.5, note 116-120 in lane -1.5; over the right two lanes as well, for the reminder
        lesson("STREAMS", "水流", "WHEN THEY REACH\nTHE UPPER LINE,\nHOLD TO THE END\nWITH ONE FINGER",
            "升到上判定线时按住，\n同一根手指按到底", 112.5f, 119f, 1665f);
        // the reminder stays through both lessons and both notes
        add("DON'T SWAP\nFINGERS", "中途不能换手", 104.5f, 119.5f, 0.5f, 0.5f, 1665f, 400f, 40f, Style.HEADING,
            Anchor.WORLD);

        // the sync notes (gold pearls) play without a caption: how to hit them is left implied

        // L7 TIDE STREAMs: 120-126.5, notes 128-135 and the held pair from 136
        lesson("TIDE STREAMS", "潮汐", "WHEN THEY REACH\nTHEIR LINE, HOLD\nANYWHERE ON IT", "抵达判定线时，\n按住判定线任意位置",
            120f, 126f, 1440f);
        // the reminder stays until the last single note ends
        add("SWAPPING FINGERS\nIS FINE", "中途可以换手", 120f, 135f, 0.5f, 0.5f, 1440f, 400f, 40f, Style.HEADING,
            Anchor.WORLD);

        // RIPPLEs: caption 137-142.5, centred over the held TIDE STREAM pair, notes from 144 (first visible 142.5)
        add("RIPPLES", "涟漪", 137f, 142f, 0.5f, 0.5f, 960f, 711f, 40f, Style.HEADING, Anchor.WORLD);
        add("THEY USUALLY COME IN GREAT NUMBERS:\nJUST CATCH THEM AS THEY REACH THEIR LINE",
            "它们一般会大量出现：\n落到对应判定线时接住即可", 137f, 142f, 0.5f, 0.5f, 960f, 600f, 30f, Style.BODY,
            Anchor.WORLD);

        // lane lines that move (lanes rise one after another 168-186): plate over lanes 2.5 / 3.5, free
        // from 166.5 on
        add("JUDGEMENT\nLINES MAY\nRISE, FALL\nOR TURN", "判定线可能会\n上升、下降，\n或者旋转", 167f, 175.5f, 0.5f, 0.5f,
            1680f, 600f, 30f, Style.BODY, Anchor.WORLD);

        // keys between two lanes (ground -2..0 184-187.5, sky 0..2 188-191.5): centred on the right three lanes
        add("KEYS DON'T ALWAYS\nSTAY INSIDE\nTHE LANES", "按键并不一定\n要出现在\n轨道内哦", 180.5f, 186f, 0.5f, 0.5f,
            1560f, 600f, 30f, Style.BODY, Anchor.WORLD);

        // 垂判 off at 193.75: centred between the two arrows (255-340 from the centre, 191.75-194.75); no notes
        // until 200
        add("WATCH THE ARROWS:\nPOINTING IN, TAP ONLY AT THE JUDGEMENT LINE;\nPOINTING OUT, VERTICAL JUDGEMENT IS ON:\nTAP AT ANY HEIGHT",
            "注意观察垂判提示：\n向内的箭头表示只能点击判定线所在的位置，\n向外则表示垂判已开启，\n可点击垂直方向上任意一点", 191.75f, 199f, 0.5f, 0.5f,
            960f, 600f, 30f, Style.BODY, Anchor.WORLD);

        // 200-212: over the flashing keys, the hint at what the red ones want (MINEs are not explained anywhere);
        // the words between the marks are red and flash with the notes (redAt)
        add("THOSE WHO BETRAY YOU WILL FLASH\nWITH A *RED LIGHT*.\n"
            + "INSTEAD OF ESCAPING FROM THE TRUTH,\nWHY NOT TRY FACING IT?",
            "背叛你的人会闪烁*红色的光芒*。\n与其躲避，为何不尝试正面迎敌，击溃他们呢？", 200f, 211.5f, 0.5f, 0.5f, 960f, 600f, 34f,
            Style.RED_LIGHT, Anchor.WORLD);

        // 216-247: TIDEs, DROPs and STREAMs with MINEs: no caption

        // TIDE as the line: two upright TIDEs at the sides carry keys 248-262; a narrow plate above the keys' way
        add("SOMETIMES A TIDE CAN BE THE LINE", "有时候浪花也可以充当判定线", 247f, 254.5f, 0.5f, 0.5f, 960f, 870f,
            30f, Style.BODY, Anchor.WORLD);

        // 289-310.5: the closing lines, one passage above the combo and one below it, under the curtain that has come
        // down there by 289 and stays to the end: it blurs them and the title on purpose (Kelvin 2026-12-27)
        add("Cherish the ones who accompanied us today", "珍惜今天陪伴我们的人", CURTAIN_START, 309.5f, 1f, 1f, 960f, 880f, 40f,
            Style.STILL, Anchor.WORLD);
        add("Let go of the ones determined to stay away", "放下那些执意离开的人", CURTAIN_START + 1f, 309.5f, 1f, 1f, 960f, 790f,
            40f, Style.STILL, Anchor.WORLD);
        add("The land that you yearn to see", "你所向往的陆地", 299f, 309.5f, 1f, 1f, 960f, 410f, 40f, Style.STILL,
            Anchor.WORLD);
        add("Lies in the deepest abyss of the sea", "在海洋的最深处", 300f, 309.5f, 1f, 1f,
            960f, 320f, 40f, Style.STILL, Anchor.WORLD);

        // 312-315: finale, the game's name
        add("K & K", "K & K", 312f, 315f, 0.25f, 1f, 960f, 667f, 140f, Style.FINALE, Anchor.WORLD);
    }

    /** A lesson's heading and plate, both centred on {@code x}; its sample is a fake note of the chart above them. */
    private void lesson(String en, String zhText, String bodyEn, String bodyZh, float start, float end, float x) {
        add(en, zhText, start, end, 0.5f, 0.5f, x, 740f, 40f, Style.HEADING, Anchor.WORLD);
        add(bodyEn, bodyZh, start, end, 0.5f, 0.5f, x, 590f, 30f, Style.BODY, Anchor.WORLD);
    }

    /** The name of the {@code i}-th kind in the showcase, half a beat after the one before it. */
    private void kind(String en, String zhText, int i, float x, float y) {
        add(en, zhText, KINDS_START + 0.5f * i, KINDS_END, 0.5f, 0.5f, x, y, 26f, Style.LABEL, Anchor.WORLD);
    }

    /**
     * How the notes of the chart flash behind the caption at 200: blue on the first beat, red on the next until
     * {@link #FLASH_FAST}, then in half beats until {@link #FLASH_END}. @return true while they are red
     */
    static boolean redAt(float beat) {
        if (beat < FLASH_START || beat >= FLASH_END) return false;
        float in = beat < FLASH_FAST ? beat - FLASH_START : (beat - FLASH_FAST) * 2f;
        return ((int) in & 1) == 1;
    }

    private void add(String en, String zhText, float start, float end, float fadeIn, float fadeOut, float x,
                     float y, float cap, Style style, Anchor anchor) {
        guidelines.add(new GuidingText(zh ? zhText : en, start, end, fadeIn, fadeOut, x, y, cap, style, anchor,
            null));
    }

    /** A judgement line: the word in its HUD face (English in both languages), then the description. */
    private void grade(String en, String zhText, Judgement j, float start, float y) {
        guidelines.add(new GuidingText(zh ? zhText : en, start, GRADES_END, 1f, 0.5f, 960f, y, 28f, Style.GRADE,
            Anchor.WORLD, j));
    }

    /** The EARLY / LATE line: both tags in their colours (English in both languages), then the description. */
    private void timing(String en, String zhText, float start, float y) {
        guidelines.add(new GuidingText(zh ? zhText : en, start, GRADES_END, 1f, 0.5f, 960f, y, 28f, Style.TIMING,
            Anchor.WORLD, null));
    }

    /** @return true when the captions are the Chinese set. */
    public boolean zh() {
        return zh;
    }

    /** @return the PAUSE INPUT mode the pause label is worded for. */
    public int pauseMode() {
        return pauseMode;
    }

    /** The captions in start order (read only). */
    public List<GuidingText> getGuidelines() {
        return view;
    }
}

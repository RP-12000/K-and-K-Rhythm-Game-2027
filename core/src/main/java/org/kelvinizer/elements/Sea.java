package org.kelvinizer.elements;

/**
 * 海面：带着绑定按键的浪花（或潮汐）。绑定在它上面的键（{@link Note#onSea}）不属于任何轨道，按自己的横坐标落到这条浪花当时
 * 所在的高度，判定按键所在的那一列、任何高度都算（Kelvin 2026-11-27：「让浪花像无轨判定线一样behave，可以在浪花上写按键，
 * 按键落在浪花上是垂直判定」；2026-11-28：「浪花线就和浪花一起，所有的浪花都带一个“绑定按键”的参数，然后可以把按键绑定到
 * 浪花上」「落在浪花上的键就可以无轨排版了」）。浪花自己照常画、照常判定，这里只管绑定的键落在哪里。
 *
 * <p>A sea: a TIDE or TIDE STREAM that carries bound keys. A key bound to it ({@link Note#onSea}) belongs to no lane:
 * it lands at its own x on the height the tide is at then, and is judged by its column at any height. The tide itself
 * is drawn and judged as ever; a sea is only where its keys land. Immutable.
 */
public final class Sea {
    private final Note tide;
    private final JudgementLine lines;

    /**
     * @param tide  the TIDE the keys are bound to
     * @param lines the chart's judgement lines, which the tide moves by
     */
    public Sea(Note tide, JudgementLine lines) {
        if (tide == null || lines == null) throw new IllegalArgumentException("a sea needs its tide and the lines");
        this.tide = tide;
        this.lines = lines;
    }

    /** @return the TIDE the keys are bound to */
    public Note tide() { return tide; }

    /**
     * @return the height the tide is at, at {@code beat}, where a key bound to it lands: reference units from the
     *         bottom, as the judgement lines' (its line's height and its distance from it, as it is drawn). Before
     *         the tide's first event it is where the tide will appear; a TIDE STREAM past its head stays on its line
     */
    public float yAt(float beat) {
        float b = Math.max(beat, tide.visibleFrom());
        float p;
        if (tide.isSustained()) {
            p = tide.positionAt(b);
            if (b > tide.judgement()) p = Math.max(0f, p);
        } else {
            p = b > tide.judgement() ? tide.positionPastJudgement(b) : tide.positionAt(b);
        }
        if (Math.abs(p) >= Note.HIDDEN_POSITION - 1f) p = 0f;      // never on its way: on its line
        float line = lines.yAt(tide.line(), beat);
        return tide.isUpper() ? line - p : line + p;
    }
}

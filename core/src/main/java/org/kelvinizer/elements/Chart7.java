package org.kelvinizer.elements;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 谱面格式 v7（简单函数）：轨道和组、键、水幕水帘、镜头位置和视角，还有隐形全屏判定的区间（2.5）；其他（判定线、海面、显示出来的全屏判定……）都没有了。
 *
 * <p>A chart of format v7 (Kelvin 2026-11-09 18:44–18:45): lanes ({@link Lane7}) and their groups ({@link Group7},
 * chart version 2.1), keys ({@link Key7}), veils and curtains ({@link Volume7}), the camera position {@link #camera}
 * (P), its field of view {@link #fov} and the unseen full-screen judging time {@link #hiddenFullScreen} (chart
 * version 2.5). The camera always looks at the chart origin (0, 0, 0) with +y up. The song
 * values (BPM and its changes, offset) stay in {@code song.json}; {@link #editor} is the chart editor's own block, kept
 * as read.
 */
public final class Chart7 {
    /**
     * The default camera distance from the origin: the 1200-tall frame fills the 11° view at the columns' front
     * (600 / tan 5.5°), which lies half a column's depth (120) before the origin.
     */
    public static final float CAMERA_DIST = 6351.24f;

    /** The charter's name and the chart constant (as written in the file), or null. */
    public String charter, constant;
    public final List<Lane7> lanes = new ArrayList<>();
    /** The groups lanes are in (chart version 2.1, {@link Group7}); none by default. */
    public final List<Group7> groups = new ArrayList<>();
    public final List<Key7> keys = new ArrayList<>();
    public final List<Volume7> volumes = new ArrayList<>();
    /**
     * The unseen full-screen judging time (隐形全屏判定, chart version 2.5; Kelvin 2026-11-22 22:29 「这个参数只有在编辑器里
     * 能看到，游戏内没有提示…避免有些轨道点不到之类的，区间性设置」): beat ranges {ti, tf} in which a key takes a press
     * anywhere on the screen. The game shows nothing for them, only the chart editor does. None by default.
     */
    public final List<float[]> hiddenFullScreen = new ArrayList<>();
    /** The camera position P, default straight on at {@link #CAMERA_DIST}. */
    public final Fn3 camera = new Fn3(0f, 0f, -CAMERA_DIST);
    /** The default field of view, degrees. */
    public static final float FOV = 11f;
    /**
     * The camera's vertical field of view in degrees (Kelvin 2026-11-09 22:28 「加视角」), default {@link #FOV};
     * clamped to 1..150 where used. Drawing and the touch rays use it, the HUD does not.
     */
    public final Fn fov = new Fn(FOV);
    /** The chart editor's block: maps, lists, strings, numbers, booleans and nulls. */
    public Map<String, Object> editor = new LinkedHashMap<>();

    /** @return a new chart with the six default lanes (ids −3..−1, 1..3 left to right at x −700 … 700) */
    public static Chart7 empty() {
        Chart7 c = new Chart7();
        int[] ids = {-3, -2, -1, 1, 2, 3};
        for (int i = 0; i < ids.length; i++) c.lanes.add(new Lane7(ids[i], -700f + 280f * i));
        return c;
    }
}

package org.kelvinizer.ui;

import com.badlogic.gdx.Application;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.Mesh;
import com.badlogic.gdx.graphics.VertexAttribute;
import com.badlogic.gdx.graphics.VertexAttributes.Usage;
import com.badlogic.gdx.graphics.glutils.GLFrameBuffer;
import com.badlogic.gdx.graphics.glutils.IndexArray;
import com.badlogic.gdx.graphics.glutils.VertexBufferObject;
import com.badlogic.gdx.graphics.glutils.VertexBufferObjectWithVAO;
import com.badlogic.gdx.graphics.glutils.VertexData;
import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.Disposable;
import com.badlogic.gdx.utils.IntArray;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Map;

/**
 * 系统收走显卡资源（GL 上下文丢失，多见于游戏在后台放了很久）以后，补上 libGDX 1.14.1 重建时出错的三处，
 * 不然回到游戏会黑屏、报错退出或者卡死：
 * 一、OpenGL ES 3 下每张网格带一个顶点数组对象，libGDX 给它换了新的，却还记着「顶点属性已经绑好」，之后什么都画不出来；
 * 这里把每张网格记着的属性位置清掉，下一次绘制就会重新绑定。
 * 二、离屏画面（FrameBuffer）每重建一个就把自己再登记一遍，而 libGDX 正是照着这张名单逐个重建的，名单越走越长、永远走不完；
 * 这里把名单换成「同一个只登记一次」的。
 * 三、离屏画面重建时新建了贴图，接上去的却还是旧上下文里那张；这里先让它忘掉旧的那张。
 * 做法：放一张从不绘制的网格在 libGDX 的名单里，上下文重建时 libGDX 最先通知所有网格，它收到通知就做第一、第三件事。
 *
 * <p>Repairs what libGDX 1.14.1 gets wrong when the GL context is made again after the system took it (an app
 * long in the background; Kelvin 2026-11-22 「你把这个bug改完就好了」): without it the game comes back to a black
 * screen, stops with an error or never comes back.
 * <ul>
 *   <li><b>Meshes.</b> With OpenGL ES 3 a mesh keeps its vertices in a {@link VertexBufferObjectWithVAO}, whose
 *       {@code invalidate()} makes a new buffer and a new vertex array object but keeps the attribute locations it
 *       bound in the old one. {@code bind} then finds nothing to do, the new vertex array has no attributes and
 *       nothing is drawn. The remembered locations of every mesh are cleared here, so each binds its attributes
 *       again the next time it is drawn.</li>
 *   <li><b>The list of frame buffers.</b> {@code GLFrameBuffer.build()} ends by adding the frame buffer to
 *       libGDX's list of them, also when it is built again, and {@code invalidateAllFrameBuffers} builds again
 *       every frame buffer on that same list up to its end, which then never comes: frame buffers are made until
 *       the memory is full. The application's list is replaced here by one that takes each frame buffer once.</li>
 *   <li><b>Their textures.</b> {@code build()} also adds the new colour texture after the old one and attaches
 *       the first of the two: the texture of the context that is gone, whose name is by then nothing or some
 *       other texture's. Each frame buffer's textures and render buffer names are forgotten here before libGDX
 *       builds it again; nothing is deleted, the names are not theirs any more.</li>
 * </ul>
 * A mesh of one vertex that is never drawn sits in libGDX's list of managed meshes. The Android backend
 * invalidates the meshes first of all ({@code AndroidGraphics.onSurfaceCreated}: meshes, textures, shaders, frame
 * buffers), so its {@code invalidate()} runs before libGDX builds a frame buffer in the new context. The order
 * among the meshes does not matter: invalidating one leaves its remembered locations alone. What was drawn into
 * a frame buffer is gone with the context all the same, and whoever drew it draws it again ({@code Avatar} when
 * the game resumes, {@code RenderScale} every frame). libGDX's own fields are reached by reflection and found by
 * their types, so a renamed field is still found; should libGDX change beyond that (look here again when its
 * version does), an error is logged and nothing is repaired. The desktop never loses its context, so nothing
 * happens there.
 */
final class ContextRestore implements Disposable {
    private static final String TAG = "ContextRestore";

    /** {@code Mesh.meshes}, {@code Mesh.vertices} and {@code VertexBufferObjectWithVAO.cachedLocations}. */
    private Field meshes, vertices, locations;
    /** {@code GLFrameBuffer.buffers}, {@code textureAttachments} and {@code colorBufferHandles}. */
    private Field buffers, attachments, renderBuffers;
    /** The mesh that is never drawn (null: libGDX's fields were not found). */
    private Mesh watched;

    /** Puts the watching mesh and the list of frame buffers in libGDX's place. Must run on the GL thread. */
    ContextRestore() {
        try {
            meshes = only(Mesh.class, Map.class, true);
            vertices = only(Mesh.class, VertexData.class, false);
            locations = only(VertexBufferObjectWithVAO.class, IntArray.class, false);
            buffers = only(GLFrameBuffer.class, Map.class, true);
            attachments = only(GLFrameBuffer.class, Array.class, false);
            renderBuffers = only(GLFrameBuffer.class, IntArray.class, false);
            frameBuffers();
            watched = new Mesh(new Watch(), new IndexArray(0), false) {
            };
        } catch (ReflectiveOperationException | RuntimeException ex) {
            Gdx.app.error(TAG, "nothing will be repaired after a lost GL context", ex);
        }
    }

    /** The one field of {@code owner} that has this type and is static or not. */
    private static Field only(Class<?> owner, Class<?> type, boolean isStatic) throws NoSuchFieldException {
        Field found = null;
        for (Field f : owner.getDeclaredFields()) {
            if (f.getType() != type || Modifier.isStatic(f.getModifiers()) != isStatic) continue;
            if (found != null) throw new NoSuchFieldException(owner.getName() + ": two of " + type.getName());
            found = f;
        }
        if (found == null) throw new NoSuchFieldException(owner.getName() + ": none of " + type.getName());
        found.setAccessible(true);
        return found;
    }

    /** libGDX's list of this application's frame buffers, made one that takes each of them once. */
    @SuppressWarnings("unchecked")
    private Array<Object> frameBuffers() throws IllegalAccessException {
        Map<Application, Array<Object>> lists = (Map<Application, Array<Object>>) buffers.get(null);
        Array<Object> list = lists.get(Gdx.app);
        if (list instanceof Once) return list;
        Array<Object> once = new Once();
        if (list != null) once.addAll(list);
        lists.put(Gdx.app, once);
        return once;
    }

    /** Runs while libGDX invalidates its meshes, before it builds its frame buffers again. */
    @SuppressWarnings("unchecked")
    private void restore() {
        try {
            Array<Mesh> all = ((Map<Application, Array<Mesh>>) meshes.get(null)).get(Gdx.app);
            for (int i = 0; all != null && i < all.size; i++) {
                Object data = vertices.get(all.get(i));
                if (data instanceof VertexBufferObjectWithVAO) ((IntArray) locations.get(data)).clear();
            }
            Array<Object> made = frameBuffers();
            for (int i = 0; i < made.size; i++) {
                ((Array<Object>) attachments.get(made.get(i))).clear();
                ((IntArray) renderBuffers.get(made.get(i))).clear();
            }
        } catch (ReflectiveOperationException | RuntimeException ex) {
            Gdx.app.error(TAG, "not repaired after a lost GL context", ex);
        }
    }

    @Override
    public void dispose() {
        if (watched != null) watched.dispose();
        watched = null;
    }

    /** Vertex data that libGDX invalidates with every mesh's when the context was made again. */
    private final class Watch extends VertexBufferObject {
        Watch() {
            super(true, 1, new VertexAttribute(Usage.Generic, 1, "a_w"));
        }

        @Override
        public void invalidate() {
            super.invalidate();
            restore();
        }
    }

    /** A list that takes what it already holds no second time. */
    private static final class Once extends Array<Object> {
        @Override
        public void add(Object value) {
            if (!contains(value, true)) super.add(value);
        }
    }
}

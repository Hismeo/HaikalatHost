package com.haikalat.host.renderer.resource.mesh;

import com.haikalat.host.renderer.api.asset.Geometry;
import com.haikalat.host.renderer.api.asset.GlyphRun;
import com.haikalat.host.renderer.api.asset.Sprite;
import com.haikalat.host.renderer.api.event.Fog;
import com.haikalat.host.renderer.api.input.RenderOptions;
import com.haikalat.host.renderer.api.interop.Target.Slot;
import com.haikalat.host.renderer.diagnostics.Counters;
import com.haikalat.host.renderer.resource.material.Style;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3fc;

import java.util.ArrayList;
import java.util.Arrays;

/**
 * Two CPU pages of final draw data. Collection writes values once, including transforms, UVs and
 * light. A seal exposes ordered material ranges. Upload borrows the same bytes until submission.
 */
public final class GeometryBuffer implements AutoCloseable {
    public enum Storage { VERTEX, MODEL, PARTICLE, WEATHER, TEXT }

    public static final class Text {
        public final GlyphRun line = new GlyphRun();
        public final Matrix4f pose = new Matrix4f();
        public Style intensity, colored;
        public float x, y, alpha;
        public int light, background;
        public Fog fog;
    }

    public static final class Run {
        private Slot slot;
        private Style style;
        private int texture, overlay;
        private Fog fog;
        private float opacity;
        private Storage storage;
        private int first, length;
        private Text text;

        public Slot slot() { return slot; }
        public Style style() { return style; }
        public int texture() { return texture; }
        public Fog fog() { return fog; }
        public float opacity() { return opacity; }
        public int overlay() { return overlay; }
        public Storage storage() { return storage; }
        public int first() { return first; }
        public int length() { return length; }
        public Text text() { return text; }
    }

    private static final class Page implements AutoCloseable {
        final PackedData vertices = new PackedData(VertexFormat.BYTES, 2048);
        final PackedData models, particles, weather;
        final ArrayList<Run> runs = new ArrayList<>();
        int[] shapes;

        Page(RenderOptions options) {
            models = options.gpuModels() ? new PackedData(RigidGeometry.INSTANCE_BYTES, 256) : null;
            shapes = models == null ? null : new int[256];
            particles = options.gpuParticles() ? new PackedData(64, 256) : null;
            weather = options.gpuWeather() ? new PackedData(48, 256) : null;
        }

        void clear() {
            vertices.clear();
            if (models != null) models.clear();
            if (particles != null) particles.clear();
            if (weather != null) weather.clear();
        }

        @Override public void close() {
            vertices.close();
            if (models != null) models.close();
            if (particles != null) particles.close();
            if (weather != null) weather.close();
        }
    }

    private enum Phase { IDLE, WRITING, READING, SUBMITTING, CLOSED }

    private final Thread owner = Thread.currentThread();
    private final Page[] pages;
    private final Submission submission = new Submission();
    private final RigidShapes shapes = new RigidShapes();
    private final RigidGeometry writer = new RigidGeometry();
    private final Counters stats;
    private Page page;
    private Run current;
    private int count;
    private Phase phase = Phase.IDLE;

    public GeometryBuffer(RenderOptions options, Counters stats) {
        this.stats = stats;
        pages = new Page[]{new Page(options), new Page(options)};
    }

    public void begin(int index) {
        require(Phase.IDLE);
        page = pages[index];
        phase = Phase.WRITING;
    }

    private void checkThread() {
        if (Thread.currentThread() != owner) throw new IllegalStateException("Wrong geometry thread");
    }

    private void require(Phase expected) {
        checkThread();
        if (phase != expected) throw new IllegalStateException("Geometry is " + phase);
    }

    public void batch(Slot slot, Style style, int texture, Fog fog) {
        batch(slot, style, texture, fog, 1, 0);
    }

    public void batch(Slot slot, Style style, int texture, Fog fog, float opacity) {
        batch(slot, style, texture, fog, opacity, 0);
    }

    public void batch(Slot slot, Style style, int texture, Fog fog, float opacity, int overlay) {
        require(Phase.WRITING);
        if (current != null && current.slot == slot && current.style == style && current.texture == texture
                && current.fog == fog && !style.fan() && current.opacity == opacity && current.overlay == overlay) return;
        var run = next();
        run.slot = slot;
        run.style = style;
        run.texture = texture;
        run.fog = fog;
        run.opacity = opacity;
        run.overlay = overlay;
    }

    private Run next() {
        if (current != null && current.length == 0) return current;
        if (count == page.runs.size()) page.runs.add(new Run());
        current = page.runs.get(count++);
        current.length = 0;
        return current;
    }

    private void append(Storage storage, int first) {
        checkThread();
        var run = current;
        if (run == null) throw new IllegalStateException("Missing CPU material");
        if (run.length != 0 && run.storage != storage) {
            var old = run;
            run = next();
            run.slot = old.slot;
            run.style = old.style;
            run.texture = old.texture;
            run.fog = old.fog;
            run.opacity = old.opacity;
            run.overlay = old.overlay;
        }
        if (run.length++ == 0) {
            run.storage = storage;
            run.first = first;
        }
    }

    public void vertex(float x, float y, float z, int rgba, float u, float v, int light) {
        var data = page.vertices;
        append(Storage.VERTEX, data.size());
        data.vertex(x, y, z, rgba, u, v, light);
    }

    public boolean gpuParticles() { return page.particles != null; }
    public boolean gpuWeather() { return page.weather != null; }

    public void billboard(float x, float y, float z, float size, Vector3fc a, Vector3fc b, int tint, int light,
                          float u0, float v0, float u1, float v1) {
        var data = page.particles;
        append(Storage.PARTICLE, data.size());
        data.next().putFloat(x).putFloat(y).putFloat(z).putFloat(size)
                .putFloat(a.x()).putFloat(a.y()).putFloat(a.z()).putFloat(b.x()).putFloat(b.y()).putFloat(b.z())
                .putInt(tint).putInt(light).putFloat(u0).putFloat(v0).putFloat(u1).putFloat(v1);
    }

    public void column(float x0, float z0, float x1, float z1, float top, float bottom,
                       float u0, float v0, float u1, float v1, int tint, int light) {
        var data = page.weather;
        append(Storage.WEATHER, data.size());
        data.next().putFloat(x0).putFloat(z0).putFloat(x1).putFloat(z1)
                .putFloat(top).putFloat(bottom).putFloat(u0).putFloat(v0)
                .putFloat(u1).putFloat(v1).putInt(tint).putInt(light);
    }

    public boolean acceptsModel() {
        require(Phase.WRITING);
        if (page.models == null || current == null) return false;
        if (current.slot == Slot.OUTLINE) return current.style == Style.OUTLINE;
        return current.slot == Slot.MAIN && switch (current.style) {
            case ITEM, SOLID, MODEL, OFFSET_MODEL, EMISSIVE -> true;
            default -> false;
        };
    }

    public boolean model(Geometry geometry, Sprite atlas, Matrix4fc pose, Matrix4fc basis,
                         int tint, int light, boolean dark) {
        if (!acceptsModel()) return false;
        var shape = shapes.resolve(geometry, atlas, stats);
        if (shape == null) return false;
        int index = page.models.size();
        append(Storage.MODEL, index);
        if (index == page.shapes.length) page.shapes = Arrays.copyOf(page.shapes, Math.multiplyExact(index, 2));
        page.shapes[index] = shape.id();
        if (atlas != null) stats.atlasInstances++;
        if (!current.style.light) basis = null;
        if (basis == null) stats.unlitInstances++;
        writer.write(page.models.next(), pose, basis, tint, light, dark);
        stats.modelInstances++;
        stats.modelVertices += shape.vertices();
        return true;
    }

    public void text(Matrix4fc pose, GlyphRun line, float x, float y, int light, float alpha, Fog fog,
                     Style intensity, Style colored, int background) {
        require(Phase.WRITING);
        var run = next();
        run.storage = Storage.TEXT;
        run.length = 1;
        if (run.text == null) run.text = new Text();
        var text = run.text;
        text.line.set(line);
        text.pose.set(pose);
        text.x = x;
        text.y = y;
        text.light = light;
        text.alpha = alpha;
        text.fog = fog;
        text.intensity = intensity;
        text.colored = colored;
        text.background = background;
        current = null;
    }

    public boolean pending() { return count != 0; }

    public int seal() {
        require(Phase.WRITING);
        if (current != null && current.length == 0) count--;
        phase = Phase.READING;
        current = null;
        return count;
    }

    public Run run(int index) {
        require(Phase.READING);
        if (index < 0 || index >= count) throw new IllegalStateException("Unpublished geometry range");
        return page.runs.get(index);
    }

    /** Only descriptors are reusable. Previously emitted bytes remain live until submitted. */
    public void consumed() {
        require(Phase.READING);
        phase = Phase.WRITING;
        count = 0;
    }

    /** The submitter alone can release these bytes, including after an aborted command buffer. */
    public final class Submission implements AutoCloseable {
        private Submission() {}

        @Override public void close() {
            require(Phase.SUBMITTING);
            phase = Phase.WRITING;
            reset();
        }
    }

    public Submission lock() {
        require(Phase.WRITING);
        if (pending()) throw new IllegalStateException("Unconsumed geometry");
        phase = Phase.SUBMITTING;
        return submission;
    }

    public void reset() {
        require(Phase.WRITING);
        current = null;
        count = 0;
        page.clear();
    }

    public void end() {
        if (phase == Phase.READING) consumed();
        reset();
        page = null;
        phase = Phase.IDLE;
    }

    PackedData vertices() { return page.vertices; }
    PackedData models() { return page.models; }
    PackedData billboards() { return page.particles; }
    PackedData columns() { return page.weather; }
    int shape(int index) { return page.shapes[index]; }
    RigidShapes shapes() { return shapes; }

    @Override public void close() {
        checkThread();
        if (phase == Phase.CLOSED) return;
        if (page != null) end();
        phase = Phase.CLOSED;
        for (var p : pages) p.close();
    }
}

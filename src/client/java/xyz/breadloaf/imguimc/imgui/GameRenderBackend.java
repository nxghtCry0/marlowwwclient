package xyz.breadloaf.imguimc.imgui;

import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.opengl.GlTexture;
import com.mojang.blaze3d.pipeline.BlendFunction;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.platform.DepthTestFunction;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.shaders.ShaderType;
import com.mojang.blaze3d.shaders.UniformType;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.textures.TextureFormat;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import imgui.ImDrawData;
import imgui.ImVec4;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.Map;
import java.util.OptionalInt;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.CachedOrthoProjectionMatrixBuffer;
import net.minecraft.resources.Identifier;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.lwjgl.BufferUtils;

public final class GameRenderBackend {
    static final int GAME_VERTEX_SIZE = 24;
    static final int IMGUI_VERTEX_SIZE = 20;
    static final int IMGUI_INDEX_SIZE = 2;
    private static final int FIRST_ID = 0x40000000;

    private static final class Texture {
        final GpuTextureView view;
        boolean linear;

        Texture(GpuTextureView view, boolean linear) {
            this.view = view;
            this.linear = linear;
        }
    }

    private static final Map<Integer, Texture> TEXTURES = new HashMap<>();
    private static int nextId = FIRST_ID;
    private static RenderPipeline pipeline;
    private static CachedOrthoProjectionMatrixBuffer projection;
    private static GpuBuffer vertices;
    private static GpuBuffer indices;
    private static ByteBuffer vertexData;
    private static ByteBuffer indexData;
    private static GpuTexture fontTexture;
    private static GpuTextureView fontView;

    private GameRenderBackend() {
    }

    public static boolean needed() {
        Minecraft mc = Minecraft.getInstance();
        GpuTexture color = mc.getMainRenderTarget().getColorTexture();
        return color != null && !(color instanceof GlTexture);
    }

    public static int idOf(GpuTextureView view) {
        if (view == null || view.isClosed()) {
            return 0;
        }
        TEXTURES.values().removeIf(texture -> texture.view.isClosed());
        for (Map.Entry<Integer, Texture> entry : TEXTURES.entrySet()) {
            if (entry.getValue().view == view) {
                return entry.getKey();
            }
        }
        int id = nextId++;
        TEXTURES.put(id, new Texture(view, false));
        return id;
    }

    public static boolean setLinear(int id, boolean linear) {
        Texture texture = TEXTURES.get(id);
        if (texture == null) {
            return false;
        }
        texture.linear = linear;
        return true;
    }

    static int uploadFont(ByteBuffer pixels, int width, int height) {
        closeFont();
        GpuDevice device = RenderSystem.getDevice();
        int usage = GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING;
        fontTexture = device.createTexture("Marlow ImGui font", usage, TextureFormat.RGBA8, width, height, 1, 1);
        fontView = device.createTextureView(fontTexture);
        CommandEncoder encoder = device.createCommandEncoder();
        encoder.writeToTexture(fontTexture, pixels, NativeImage.Format.RGBA, 0, 0, 0, 0, width, height);
        int id = idOf(fontView);
        setLinear(id, true);
        return id;
    }

    static void render(ImDrawData data) {
        GpuTextureView target = Minecraft.getInstance().getMainRenderTarget().getColorTextureView();
        int width = target.getWidth(0);
        int height = target.getHeight(0);
        float displayWidth = data.getDisplaySizeX();
        float displayHeight = data.getDisplaySizeY();
        if (data.getTotalIdxCount() == 0 || displayWidth <= 0.0f || displayHeight <= 0.0f) {
            return;
        }

        collect(data);
        GpuDevice device = RenderSystem.getDevice();
        CommandEncoder encoder = device.createCommandEncoder();
        vertices = upload(encoder, vertices, vertexData, "Marlow ImGui vertices", GpuBuffer.USAGE_VERTEX);
        indices = upload(encoder, indices, indexData, "Marlow ImGui indices", GpuBuffer.USAGE_INDEX);
        if (projection == null) {
            projection = new CachedOrthoProjectionMatrixBuffer("Marlow ImGui", 1000.0f, 11000.0f, true);
        }
        Matrix4f place = new Matrix4f().translation(-data.getDisplayPosX(), -data.getDisplayPosY(), -11000.0f);
        GpuBufferSlice transform = RenderSystem.getDynamicUniforms()
                .writeTransform(place, new Vector4f(1.0f), new Vector3f(), new Matrix4f());

        RenderSystem.backupProjectionMatrix();
        try {
            RenderSystem.setProjectionMatrix(projection.getBuffer(displayWidth, displayHeight), ProjectionType.ORTHOGRAPHIC);
            try (RenderPass pass = encoder.createRenderPass(() -> "Marlow ImGui", target, OptionalInt.empty())) {
                pass.setPipeline(pipeline());
                RenderSystem.bindDefaultUniforms(pass);
                pass.setUniform("DynamicTransforms", transform);
                pass.setVertexBuffer(0, vertices);
                pass.setIndexBuffer(indices, VertexFormat.IndexType.SHORT);
                draw(data, pass, width, height);
            }
        } finally {
            RenderSystem.restoreProjectionMatrix();
        }
    }

    private static void draw(ImDrawData data, RenderPass pass, int width, int height) {
        float scaleX = width / data.getDisplaySizeX();
        float scaleY = height / data.getDisplaySizeY();
        ImVec4 clip = new ImVec4();
        int[] area = new int[4];
        int vertexStart = 0;
        int indexStart = 0;
        for (int list = 0; list < data.getCmdListsCount(); list++) {
            for (int command = 0; command < data.getCmdListCmdBufferSize(list); command++) {
                Texture texture = TEXTURES.get(data.getCmdListCmdBufferTextureId(list, command));
                int count = data.getCmdListCmdBufferElemCount(list, command);
                data.getCmdListCmdBufferClipRect(list, command, clip);
                float left = (clip.x - data.getDisplayPosX()) * scaleX;
                float top = (clip.y - data.getDisplayPosY()) * scaleY;
                float right = (clip.z - data.getDisplayPosX()) * scaleX;
                float bottom = (clip.w - data.getDisplayPosY()) * scaleY;
                if (count == 0 || texture == null || texture.view.isClosed()
                        || !scissor(left, top, right, bottom, width, height, area)) {
                    continue;
                }
                pass.enableScissor(area[0], area[1], area[2], area[3]);
                FilterMode filter = texture.linear ? FilterMode.LINEAR : FilterMode.NEAREST;
                pass.bindTexture("Sampler0", texture.view, RenderSystem.getSamplerCache().getClampToEdge(filter));
                pass.drawIndexed(vertexStart + data.getCmdListCmdBufferVtxOffset(list, command),
                        indexStart + data.getCmdListCmdBufferIdxOffset(list, command), count, 1);
            }
            vertexStart += data.getCmdListVtxBufferSize(list);
            indexStart += data.getCmdListIdxBufferSize(list);
        }
    }

    static boolean scissor(float left, float top, float right, float bottom, int width, int height, int[] area) {
        int x0 = Math.max(0, (int) Math.floor(left));
        int y0 = Math.max(0, (int) Math.floor(top));
        int x1 = Math.min(width, (int) Math.ceil(right));
        int y1 = Math.min(height, (int) Math.ceil(bottom));
        area[0] = x0;
        area[1] = height - y1;
        area[2] = x1 - x0;
        area[3] = y1 - y0;
        return area[2] > 0 && area[3] > 0;
    }

    private static void collect(ImDrawData data) {
        vertexData = room(vertexData, data.getTotalVtxCount() * GAME_VERTEX_SIZE);
        indexData = room(indexData, (data.getTotalIdxCount() * IMGUI_INDEX_SIZE + 3) & ~3);
        for (int list = 0; list < data.getCmdListsCount(); list++) {
            ByteBuffer from = data.getCmdListVtxBufferData(list).order(ByteOrder.nativeOrder());
            convert(from, data.getCmdListVtxBufferSize(list), vertexData);
            ByteBuffer order = data.getCmdListIdxBufferData(list);
            order.limit(order.position() + data.getCmdListIdxBufferSize(list) * IMGUI_INDEX_SIZE);
            indexData.put(order);
        }
        while ((indexData.position() & 3) != 0) {
            indexData.put((byte) 0);
        }
        vertexData.flip();
        indexData.flip();
    }

    static void convert(ByteBuffer from, int count, ByteBuffer to) {
        for (int i = 0; i < count; i++) {
            int at = from.position() + i * IMGUI_VERTEX_SIZE;
            to.putFloat(from.getFloat(at)).putFloat(from.getFloat(at + 4)).putFloat(0.0f);
            to.putFloat(from.getFloat(at + 8)).putFloat(from.getFloat(at + 12)).putInt(from.getInt(at + 16));
        }
    }

    private static ByteBuffer room(ByteBuffer buffer, int size) {
        if (buffer == null || buffer.capacity() < size) {
            return BufferUtils.createByteBuffer(Math.max(4096, size + size / 2));
        }
        return buffer.clear();
    }

    private static GpuBuffer upload(CommandEncoder encoder, GpuBuffer buffer, ByteBuffer data, String name, int usage) {
        if (buffer == null || buffer.size() < data.remaining()) {
            if (buffer != null) {
                buffer.close();
            }
            buffer = RenderSystem.getDevice().createBuffer(() -> name, usage | GpuBuffer.USAGE_COPY_DST, (long) data.capacity());
        }
        encoder.writeToBuffer(buffer.slice(0L, data.remaining()), data);
        return buffer;
    }

    private static RenderPipeline pipeline() {
        if (pipeline == null) {
            RenderPipeline.Builder builder = RenderPipeline.builder();
            builder.withLocation(Identifier.parse("imnotcheatingyouare:pipeline/imgui"));
            builder.withVertexShader("core/position_tex_color");
            builder.withFragmentShader("core/position_tex_color");
            builder.withSampler("Sampler0");
            builder.withUniform("DynamicTransforms", UniformType.UNIFORM_BUFFER);
            builder.withUniform("Projection", UniformType.UNIFORM_BUFFER);
            builder.withVertexFormat(DefaultVertexFormat.POSITION_TEX_COLOR, VertexFormat.Mode.TRIANGLES);
            builder.withBlend(BlendFunction.TRANSLUCENT);
            pipeline = flat(builder);
        }
        return pipeline;
    }

    public static boolean shaderLoaded(String name) {
        Identifier id = Identifier.parse("imnotcheatingyouare:core/" + name);
        return Minecraft.getInstance().getShaderManager().getShader(id, ShaderType.FRAGMENT) != null;
    }

    public static RenderPipeline screenPipeline(String name, String sampler, BlendFunction blend) {
        RenderPipeline.Builder builder = RenderPipeline.builder();
        builder.withLocation(Identifier.parse("imnotcheatingyouare:pipeline/" + name));
        builder.withVertexShader("core/screenquad");
        builder.withFragmentShader(Identifier.parse("imnotcheatingyouare:core/" + name));
        builder.withUniform("DynamicTransforms", UniformType.UNIFORM_BUFFER);
        builder.withVertexFormat(DefaultVertexFormat.EMPTY, VertexFormat.Mode.TRIANGLES);
        if (sampler != null) {
            builder.withSampler(sampler);
        }
        if (blend != null) {
            builder.withBlend(blend);
        }
        return flat(builder);
    }

    private static RenderPipeline flat(RenderPipeline.Builder builder) {
        builder.withDepthTestFunction(DepthTestFunction.NO_DEPTH_TEST);
        builder.withDepthWrite(false);
        builder.withCull(false);
        return builder.build();
    }

    public static void drawScreen(RenderPipeline pipeline, GpuTextureView target, GpuTextureView source,
                                  Vector4f color, Vector3f options, Vector3f extra) {
        Matrix4f values = new Matrix4f();
        values.m00(extra.x).m01(extra.y).m02(extra.z);
        GpuBufferSlice uniforms = RenderSystem.getDynamicUniforms().writeTransform(new Matrix4f(), color, options, values);
        CommandEncoder encoder = RenderSystem.getDevice().createCommandEncoder();
        try (RenderPass pass = encoder.createRenderPass(() -> "Marlow screen effect", target, OptionalInt.empty())) {
            pass.setPipeline(pipeline);
            pass.setUniform("DynamicTransforms", uniforms);
            if (source != null) {
                pass.bindTexture("Sampler0", source, RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));
            }
            pass.draw(0, 3);
        }
    }

    private static void closeFont() {
        if (fontView != null) {
            fontView.close();
            fontView = null;
        }
        if (fontTexture != null) {
            fontTexture.close();
            fontTexture = null;
        }
    }

    static void close() {
        closeFont();
        if (vertices != null) {
            vertices.close();
            vertices = null;
        }
        if (indices != null) {
            indices.close();
            indices = null;
        }
        if (projection != null) {
            projection.close();
            projection = null;
        }
        vertexData = null;
        indexData = null;
        TEXTURES.clear();
    }
}

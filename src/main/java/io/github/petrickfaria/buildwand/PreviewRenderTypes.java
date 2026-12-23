package io.github.petrickfaria.buildwand;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.vertex.BufferBuilder;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.DynamicUniforms;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.Level;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.joml.Vector4f;

import java.util.OptionalDouble;
import java.util.OptionalInt;

final class PreviewRenderTypes {
    static final RenderPipeline GHOSTS = RenderPipelines.TRANSLUCENT_MOVING_BLOCK;
    static final RenderPipeline DESTRUCTION = RenderPipelines.DEBUG_QUADS;
    static final RenderPipeline OUTLINES = RenderPipelines.LINES_TRANSLUCENT;
    private static final Vector4f WHITE = new Vector4f(1);
    private static final Vector3f NO_OFFSET = new Vector3f();
    private static final Matrix4f TEXTURE_TRANSFORM = new Matrix4f();

    private PreviewRenderTypes() {}

    static Buffer upload(BufferBuilder builder, Buffer previous) {
        try (var mesh = builder.build()) {
            if (previous != null) previous.close();
            if (mesh == null) return null;
            GpuBuffer vertices = RenderSystem.getDevice().createBuffer(() -> "Build Wand preview",
                GpuBuffer.USAGE_VERTEX, mesh.vertexBuffer());
            return new Buffer(vertices, mesh.drawState().indexCount());
        }
    }

    static DynamicUniforms.Transform transform(Matrix4fc modelView) {
        return new DynamicUniforms.Transform(modelView, WHITE, NO_OFFSET, TEXTURE_TRANSFORM);
    }

    static RenderPass begin(RenderTarget target, RenderPipeline pipeline, int count) {
        var indices = RenderSystem.getSequentialBuffer(pipeline.getVertexFormatMode());
        var indexBuffer = indices.getBuffer(count);
        var pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(() -> "Build Wand preview",
            target.getColorTextureView(), OptionalInt.empty(), target.getDepthTextureView(), OptionalDouble.empty());
        try {
            pass.setPipeline(pipeline);
            pass.setIndexBuffer(indexBuffer, indices.type());
            RenderSystem.bindDefaultUniforms(pass);
            if (pipeline == GHOSTS) {
                Minecraft game = Minecraft.getInstance();
                var atlas = game.getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS);
                pass.bindTexture("Sampler0", atlas.getTextureView(), atlas.getSampler());
                pass.bindTexture("Sampler2", game.gameRenderer.lightTexture().getTextureView(),
                    RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));
            }
            return pass;
        } catch (RuntimeException | Error error) {
            pass.close();
            throw error;
        }
    }

    static int light(Level level, BlockPos pos) {
        return level.getBrightness(LightLayer.BLOCK, pos) << 4
            | level.getBrightness(LightLayer.SKY, pos) << 20;
    }

    record Buffer(GpuBuffer vertices, int count) implements AutoCloseable {
        void draw(RenderPass pass, GpuBufferSlice transform) {
            pass.setUniform("DynamicTransforms", transform);
            pass.setVertexBuffer(0, vertices);
            pass.drawIndexed(0, 0, count, 1);
        }

        @Override public void close() {
            vertices.close();
        }
    }
}

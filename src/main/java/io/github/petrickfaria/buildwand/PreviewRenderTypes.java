package io.github.petrickfaria.buildwand;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.commands.RenderPass;
import net.minecraft.client.renderer.RenderPassLayouts;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.Level;
import org.joml.Matrix4f;

import java.util.Optional;
import java.util.OptionalDouble;

final class PreviewRenderTypes {
    static final RenderType GHOSTS = RenderTypes.translucentMovingBlock();
    static final RenderType DESTRUCTION = RenderTypes.debugQuads();
    static final RenderType OUTLINES = RenderTypes.linesTranslucentNoDepthWrite();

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

    static RenderPass begin(RenderTarget target, RenderType type, int count) {
        RenderSystem.getSequentialBuffer(type.primitiveTopology()).getBuffer(count);
        var color = target.getColorTextureView();
        var depth = target.getDepthTextureView();
        var layout = RenderPassLayouts.COLOR_DEPTH;
        var prepared = type.prepare();
        var pipeline = prepared.pipelineProvider().apply(null);
        var compiled = RenderSystem.getCompiledPipeline(pipeline, layout.subpass(0));
        var pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(
            () -> "Build Wand preview", layout, color, Optional.empty(), depth, OptionalDouble.empty());
        try {
            pass.setPipeline(compiled);
            RenderSystem.bindDefaultUniforms(pass);
            for (var texture : prepared.textures()) {
                pass.setUniform(texture.name(), texture.textureView(), texture.sampler());
            }
            return pass;
        } catch (RuntimeException | Error e) {
            pass.close();
            throw e;
        }
    }

    static int light(Level level, BlockPos pos) {
        return level.getBrightness(LightLayer.BLOCK, pos) << 4
            | level.getBrightness(LightLayer.SKY, pos) << 20;
    }

    record Buffer(GpuBuffer vertices, int count) implements AutoCloseable {
        void draw(RenderPass pass, RenderType type, Matrix4f transform) {
            var indices = RenderSystem.getSequentialBuffer(type.primitiveTopology());
            pass.setUniform("DynamicTransforms", RenderSystem.getDynamicUniforms().writeTransform(transform));
            pass.setVertexBuffer(0, vertices.slice());
            pass.setIndexBuffer(indices.getBuffer(), indices.type());
            pass.drawIndexed(count, 1, 0, 0, 0);
        }

        @Override public void close() {
            vertices.close();
        }
    }
}

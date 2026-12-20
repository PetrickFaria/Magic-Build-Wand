package io.github.petrickfaria.buildwand;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.RenderType;

import java.util.OptionalDouble;

abstract class PreviewRenderTypes extends RenderStateShard {
    static final RenderType DESTRUCTION = RenderType.create("buildwand_destruction", DefaultVertexFormat.POSITION_COLOR,
        VertexFormat.Mode.QUADS, 262_144, false, false, RenderType.CompositeState.builder()
            .setShaderState(POSITION_COLOR_SHADER)
            .setTransparencyState(TRANSLUCENT_TRANSPARENCY)
            .setWriteMaskState(COLOR_WRITE)
            .createCompositeState(false));

    static final RenderType MARKERS = RenderType.create("buildwand_markers", DefaultVertexFormat.POSITION_COLOR_NORMAL,
        VertexFormat.Mode.LINES, 4_096, false, false, RenderType.CompositeState.builder()
            .setShaderState(RENDERTYPE_LINES_SHADER)
            .setLineState(new LineStateShard(OptionalDouble.of(5)))
            .setLayeringState(VIEW_OFFSET_Z_LAYERING)
            .setCullState(NO_CULL)
            .createCompositeState(false));

    private PreviewRenderTypes() {
        super("buildwand_preview", () -> {}, () -> {});
    }
}

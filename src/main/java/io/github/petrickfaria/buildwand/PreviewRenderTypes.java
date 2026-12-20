package io.github.petrickfaria.buildwand;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.RenderType;

import java.util.OptionalDouble;

abstract class PreviewRenderTypes extends RenderStateShard {
    static final RenderType GHOSTS = RenderType.create("buildwand_ghosts", DefaultVertexFormat.BLOCK,
        VertexFormat.Mode.QUADS, 262_144, false, false, RenderType.CompositeState.builder()
            .setLightmapState(LIGHTMAP)
            .setShaderState(RENDERTYPE_TRANSLUCENT_MOVING_BLOCK_SHADER)
            .setTextureState(BLOCK_SHEET_MIPPED)
            .setTransparencyState(TRANSLUCENT_TRANSPARENCY)
            .setWriteMaskState(COLOR_WRITE)
            .createCompositeState(false));

    static final RenderType DESTRUCTION = RenderType.create("buildwand_destruction", DefaultVertexFormat.POSITION_COLOR,
        VertexFormat.Mode.QUADS, 262_144, false, false, RenderType.CompositeState.builder()
            .setShaderState(POSITION_COLOR_SHADER)
            .setTransparencyState(TRANSLUCENT_TRANSPARENCY)
            .setWriteMaskState(COLOR_WRITE)
            .createCompositeState(false));

    static final RenderType OUTLINES = lines("buildwand_outlines", DEFAULT_LINE);
    static final RenderType MARKERS = lines("buildwand_markers", new LineStateShard(OptionalDouble.of(5)));

    private static RenderType lines(String name, LineStateShard width) {
        return RenderType.create(name, DefaultVertexFormat.POSITION_COLOR_NORMAL, VertexFormat.Mode.LINES,
            4_096, false, false, RenderType.CompositeState.builder()
                .setShaderState(RENDERTYPE_LINES_SHADER)
                .setLineState(width)
                .setLayeringState(VIEW_OFFSET_Z_LAYERING)
                .setCullState(NO_CULL)
                .setWriteMaskState(COLOR_WRITE)
                .createCompositeState(false));
    }

    private PreviewRenderTypes() {
        super("buildwand_preview", () -> {}, () -> {});
    }
}

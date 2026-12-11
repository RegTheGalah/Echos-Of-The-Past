package com.reg_the_galah.ghostrecorder.client;

import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.RenderStateShard;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.resources.ResourceLocation;
import java.util.HashMap;
import java.util.Map;

/**
 * UNUSED in Option 1 - kept only so old branches / backups still compile if reverted.
 * Option 1 draws the ghost in AFTER_ENTITIES with plain RenderType.entityTranslucent,
 * so no no-depth RenderType is needed. Do NOT re-enable this without also moving
 * the ghost back to AFTER_TRANSLUCENT_BLOCKS + ray-march (the old selective-depth path).
 *
 * Old helper - fixes water/ice invisibility (pre-Option 1).
 * Why: GhostRenderer used RenderType.entityTranslucent (depth test LEQUAL). Water/ice DO
 * write depth in 1.21.1 (opaque test proved it), so ghost behind them failed depth test.
 * RenderSystem.disableDepthTest() in ClientHandler could NOT fix it: dispatcher.render()
 * only buffers, endBatch() re-applies the RenderType's own LEQUAL state and overwrites it.
 * Fix: a second RenderType with same shader/texture/transparency as entityTranslucent,
 * but DepthTestStateShard.NO_DEPTH_TEST + WriteMask COLOR_WRITE (no depth write).
 * Cached per texture, not created every frame.
 */
public class GhostRenderTypes {
    private static final Map<ResourceLocation, RenderType> NO_DEPTH_CACHE = new HashMap<>();

    public static RenderType entityTranslucent(ResourceLocation tex, boolean noDepth) {
        if (!noDepth) return RenderType.entityTranslucent(tex);
        return NO_DEPTH_CACHE.computeIfAbsent(tex, GhostRenderTypes::createNoDepth);
    }

    private static RenderType createNoDepth(ResourceLocation tex) {
        RenderType.CompositeState composite = RenderType.CompositeState.builder()
                .setShaderState(RenderStateShard.RENDERTYPE_ENTITY_TRANSLUCENT_SHADER)
                .setTextureState(new RenderStateShard.TextureStateShard(tex, false, false))
                .setTransparencyState(RenderStateShard.TRANSLUCENT_TRANSPARENCY)
                .setCullState(RenderStateShard.NO_CULL)
                .setLightmapState(RenderStateShard.LIGHTMAP)
                .setOverlayState(RenderStateShard.OVERLAY)
                .setDepthTestState(RenderStateShard.NO_DEPTH_TEST)
                .setWriteMaskState(RenderStateShard.COLOR_WRITE)
                .createCompositeState(true);
        return RenderType.create("ghost_entity_translucent_no_depth", DefaultVertexFormat.NEW_ENTITY, VertexFormat.Mode.QUADS, 256, true, true, composite);
    }
}

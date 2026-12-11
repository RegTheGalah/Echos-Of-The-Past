package com.reg_the_galah.ghostrecorder.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import com.reg_the_galah.ghostrecorder.GhostConfig;
import com.reg_the_galah.ghostrecorder.GhostEntity;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.RenderLayerParent;
import net.minecraft.client.renderer.entity.layers.RenderLayer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.PlayerSkin;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.PlayerModelPart;
import net.minecraft.world.item.Items;

/**
 * Ghost cape - vanilla CapeLayer 1:1, but for GhostEntity.
 * Vanilla CapeLayer is AbstractClientPlayer-only (getSkin(), xCloak, isModelPartShown).
 * GhostEntity is not a player, so vanilla can't run on it. This layer does the same math,
 * but:
 *  - Texture from FROZEN OWNER skin via GhostSkinManager (GhostClip -> GhostEntity owner).
 *    Legacy clips (no owner) fall back to watcher skin. If owner has no cape, ghost has no cape.
 *    Mojang cape only - OptiFine/mod capes don't go through PlayerSkin.capeTexture() and won't show, same as vanilla.
 *  - NO isModelPartShown(CAPE) gate: that gate is for YOUR own cape toggle. For other players
 *    vanilla shows their cape if THEY have one, regardless of YOUR toggle. Gating on the
 *    watcher's toggle would hide a friend's cape just because you hid yours.
 *  - Cloak lag from GhostEntity.xCloak/yCloak/zCloak (simulated in GhostEntity.applyFrame,
 *    vanilla AbstractClientPlayer.tick() math: cloak += (pos - cloak) * 0.25, snap if >10).
 *  - Hidden when wearing elytra, same as vanilla.
 *  - RenderType.entityTranslucent(capeTexture) + white + ghostOpacity()*fade, not
 *    entitySolid (opaque, ignores fade, would pop) - same fix as elytra/armour.
 *  - Only renderCloak(), not full model - cloak is a single ModelPart on PlayerModel.
 */
public class GhostCapeLayer extends RenderLayer<GhostEntity, PlayerModel<GhostEntity>> {
    public GhostCapeLayer(RenderLayerParent<GhostEntity, PlayerModel<GhostEntity>> parent) {
        super(parent);
    }

    private static float ghostOpacity() {
        try {
            int p = GhostConfig.GHOST_OPACITY_PERCENT.get();
            return Math.max(0.10F, Math.min(1.0F, p / 100.0F));
        } catch (Exception e) {
            return 0.60F;
        }
    }

    @Override
    public void render(PoseStack poseStack, MultiBufferSource buffer, int packedLight,
                       GhostEntity entity, float limbSwing, float limbSwingAmount, float partialTick,
                       float ageInTicks, float netHeadYaw, float headPitch) {
        // Fade - same as body / armour / elytra
        float fade = Math.max(0.0F, Math.min(1.0F, entity.fadeAlpha));
        if (fade <= 0.001F) return;
        if (entity.isInvisible()) return;

        // Texture from FROZEN OWNER - GhostSkinManager resolves owner skin (or watcher fallback for legacy).
        // No CAPE toggle gate - see javadoc above.
        PlayerSkin skin;
        try {
            skin = GhostSkinManager.resolve(entity);
        } catch (Exception e) {
            return;
        }
        if (skin == null || skin.capeTexture() == null) return;
        ResourceLocation capeTexture = skin.capeTexture();

        // Hidden when wearing elytra - vanilla CapeLayer gate
        if (entity.getItemBySlot(EquipmentSlot.CHEST).is(Items.ELYTRA)) return;

        // --- Vanilla CapeLayer physics, verbatim, but with GhostEntity cloak fields ---
        poseStack.pushPose();
        poseStack.translate(0.0F, 0.0F, 0.125F);
        double d0 = Mth.lerp(partialTick, entity.xCloakO, entity.xCloak) - Mth.lerp(partialTick, entity.xo, entity.getX());
        double d1 = Mth.lerp(partialTick, entity.yCloakO, entity.yCloak) - Mth.lerp(partialTick, entity.yo, entity.getY());
        double d2 = Mth.lerp(partialTick, entity.zCloakO, entity.zCloak) - Mth.lerp(partialTick, entity.zo, entity.getZ());
        float f = Mth.rotLerp(partialTick, entity.yBodyRotO, entity.yBodyRot);
        double d3 = Mth.sin(f * (Mth.PI / 180.0F));
        double d4 = -Mth.cos(f * (Mth.PI / 180.0F));
        float f1 = (float) d1 * 10.0F;
        f1 = Mth.clamp(f1, -6.0F, 32.0F);
        float f2 = (float) (d0 * d3 + d2 * d4) * 100.0F;
        f2 = Mth.clamp(f2, 0.0F, 150.0F);
        float f3 = (float) (d0 * d4 - d2 * d3) * 100.0F;
        f3 = Mth.clamp(f3, -20.0F, 20.0F);
        if (f2 < 0.0F) f2 = 0.0F;

        float f4 = Mth.lerp(partialTick, entity.oBob, entity.bob);
        f1 += Mth.sin(Mth.lerp(partialTick, entity.walkDistO, entity.walkDist) * 6.0F) * 32.0F * f4;
        if (entity.isCrouching()) f1 += 25.0F;

        poseStack.mulPose(Axis.XP.rotationDegrees(6.0F + f2 / 2.0F + f1));
        poseStack.mulPose(Axis.ZP.rotationDegrees(f3 / 2.0F));
        poseStack.mulPose(Axis.YP.rotationDegrees(180.0F - f3 / 2.0F));

        // Translucent, not entitySolid - entitySolid is opaque and would pop, same as elytra cutout.
        // PlayerModel.renderCloak() is 4-arg, no colour overload in vanilla, so it would render
        // opaque white (alpha 255) even with a translucent RenderType. To fade, get the private
        // cloak ModelPart via reflection and call cloak.render(..., colour) directly, like
        // GhostArmorLayer does renderToBuffer(..., colour). Colour = white + ghostOpacity()*fade.
        int alpha = (int) (ghostOpacity() * fade * 255);
        int color = (alpha << 24) | 0xFFFFFF;
        VertexConsumer vc = buffer.getBuffer(RenderType.entityTranslucent(capeTexture));
        try {
            var cloakField = PlayerModel.class.getDeclaredField("cloak");
            cloakField.setAccessible(true);
            net.minecraft.client.model.geom.ModelPart cloakPart =
                    (net.minecraft.client.model.geom.ModelPart) cloakField.get(getParentModel());
            cloakPart.render(poseStack, vc, packedLight, OverlayTexture.NO_OVERLAY, color);
        } catch (Exception e) {
            // Fallback: renderCloak without colour (opaque) - still shows cape, just won't fade.
            // This should not happen, cloak field exists in vanilla PlayerModel.
            ((PlayerModel<GhostEntity>) getParentModel()).renderCloak(poseStack, vc, packedLight, OverlayTexture.NO_OVERLAY);
        }
        poseStack.popPose();
    }
}


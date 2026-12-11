package com.reg_the_galah.ghostrecorder.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.reg_the_galah.ghostrecorder.GhostEntity;
import com.reg_the_galah.ghostrecorder.GhostConfig;
import net.minecraft.client.model.ElytraModel;
import net.minecraft.client.resources.PlayerSkin;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.RenderLayerParent;
import net.minecraft.client.renderer.entity.layers.RenderLayer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * Translucent elytra for ghosts - same fix as GhostArmorLayer.
 * Vanilla ElytraLayer uses RenderType.armorCutoutNoCull (opaque, alpha-test 0.5) + NO colour,
 * so any fade alpha is thrown away and it pops in/out. This layer does the same texture / pose
 * lookup as vanilla, but renders with RenderType.entityTranslucent(texture) + colour alpha
 * of ghostOpacity() * fade, so elytra fades exactly like body / armour.
 *
 * Vanilla 1:1 otherwise: translate 0,0,0.125, copyPropertiesTo, setupAnim, WINGS_LOCATION.
 * GhostEntity is not an AbstractClientPlayer, so vanilla's cape / elytra-skin branch never
 * triggers - we do it manually below. Foil/glint skipped like armour
 * (glint is opaque, would pop).
 *
 * CAPE PATTERN ON ELYTRA - vanilla: when wearing elytra, the cape itself hides
 * (GhostCapeLayer already does that) and the elytra takes the cape pattern.
 * Texture is skin.capeTexture() - same source as GhostCapeLayer. GhostEntity has
 * no skin, so texture comes from the FROZEN OWNER (GhostClip -> GhostEntity ->
 * GhostSkinManager), not the watcher. Legacy clips (no owner) fall back to
 * watcher skin. If owner has no cape, fall back to default elytra texture.
 * CORRECTION: half-size + on-legs was NOT a capeTexture() UV bug - capeTexture()
 * displays correctly on the elytra model. It was the REVERTED file missing
 * copyPropertiesTo() + setupAnim before push, so wings never got the parent
 * body pose and stayed folded / in the wrong place. This patched file keeps
 * copyPropertiesTo + correct order, so capeTexture() is safe here.
 * elytraTexture() is NOT used - for this cape it returns null, so it fell back
 * to default grey and showed no pattern at all.
 * NOTE: no isModelPartShown(CAPE) gate - vanilla ElytraLayer does not gate on the
 * cape toggle, hiding the cape hides the cape model but elytra still shows pattern.
 */
public class GhostElytraLayer extends RenderLayer<GhostEntity, PlayerModel<GhostEntity>> {
    private final ElytraModel<GhostEntity> elytraModel;
    private static final ResourceLocation ELYTRA_TEX = ResourceLocation.withDefaultNamespace("textures/entity/elytra.png");

    // Elytra texture: capeTexture() if the FROZEN OWNER has a cape, else default.
    // capeTexture() DOES display correctly on ElytraModel - the earlier half-size /
    // on-legs bug was missing copyPropertiesTo(), not the texture.
    // GhostSkinManager.resolve(entity) = owner skin, or watcher fallback for legacy clips.
    private static ResourceLocation getElytraTexture(GhostEntity entity) {
        try {
            PlayerSkin skin = GhostSkinManager.resolve(entity);
            if (skin != null && skin.capeTexture() != null) {
                return skin.capeTexture();
            }
        } catch (Exception ignored) {
            // Fall through to default elytra texture
        }
        return ELYTRA_TEX;
    }

    public GhostElytraLayer(RenderLayerParent<GhostEntity, PlayerModel<GhostEntity>> parent,
                            ElytraModel<GhostEntity> elytraModel) {
        super(parent);
        this.elytraModel = elytraModel;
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
        ItemStack chest = entity.getItemBySlot(EquipmentSlot.CHEST);
        if (chest.getItem() != Items.ELYTRA) return;

        // Fade alpha - same as body / armour: ghostOpacity() * fade, so elytra fades at same rate
        float fade = Math.max(0.0F, Math.min(1.0F, entity.fadeAlpha));
        if (fade <= 0.001F) return; // fully faded out, skip

        // Vanilla order: push -> translate -> copyPropertiesTo -> setupAnim -> render -> pop
        // Old code did setupAnim before push + skipped copyPropertiesTo, so wing pose was not
        // copied from parent body. Vanilla does copy first, then setupAnim sets wing spread.
        poseStack.pushPose();
        poseStack.translate(0.0F, 0.0F, 0.125F);
        getParentModel().copyPropertiesTo(elytraModel);
        elytraModel.setupAnim(entity, limbSwing, limbSwingAmount, ageInTicks, netHeadYaw, headPitch);

        // Translucent, not armorCutoutNoCull - cutout is opaque alpha-test and ignores fade alpha.
        // Same fix as GhostArmorLayer base pass. Texture is single file, not atlas, so
        // entityTranslucent(WINGS_LOCATION) works - no missing-texture magenta trap like trims.
        int alpha = (int) (ghostOpacity() * fade * 255);
        int color = (alpha << 24) | 0xFFFFFF;
        VertexConsumer vc = buffer.getBuffer(RenderType.entityTranslucent(getElytraTexture(entity)));
        elytraModel.renderToBuffer(poseStack, vc, packedLight, OverlayTexture.NO_OVERLAY, color);
        poseStack.popPose();
    }
}


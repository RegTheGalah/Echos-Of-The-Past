package com.reg_the_galah.ghostrecorder.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.reg_the_galah.ghostrecorder.GhostEntity;
import net.minecraft.client.model.HeadedModel;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.ItemInHandRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.RenderLayerParent;
import net.minecraft.client.renderer.entity.layers.CustomHeadLayer;
import net.minecraft.client.renderer.entity.layers.ItemInHandLayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.neoforge.common.ItemAbilities;

/**
 * Ghost version of PlayerItemInHandLayer - VANILLA 1:1.
 *
 * Vanilla split:
 *  - ItemInHandLayer (generic) has NO spyglass check - always hand + THIRD_PERSON = vertical.
 *  - PlayerItemInHandLayer (Player only) checks canPerformAction(SPYGLASS_SCOPE) && getUseItem()==itemStack && swingTime==0,
 *    then calls renderArmWithSpyglass which attaches to HEAD and renders with HEAD = horizontal.
 *  Both are binary: 1 tick snap from hand to head - 1:1 vanilla.
 *
 * GhostRenderer handles the ARM (ArmPose -> HumanoidModel case 7). This file handles the ITEM.
 * Both are needed: arm at face + item vertical = this file not wired in (vanilla ItemInHandLayer).
 * Arm at face + item horizontal = this file active.
 *
 * Identity: GhostEntity now points useItem at the SAME object as the hand slot (see GhostEntity.applyFrame),
 * so the vanilla == check passes. The getItem() fallback below is kept as safety for recorded copies.
 */
@OnlyIn(Dist.CLIENT)
public class GhostItemInHandLayer extends ItemInHandLayer<GhostEntity, PlayerModel<GhostEntity>> {
    private final ItemInHandRenderer itemInHandRenderer;
    private static final float X_ROT_MIN = (-(float) Math.PI / 6F);
    private static final float X_ROT_MAX = ((float) Math.PI / 2F);

    public GhostItemInHandLayer(RenderLayerParent<GhostEntity, PlayerModel<GhostEntity>> renderer, ItemInHandRenderer itemInHandRenderer) {
        super(renderer, itemInHandRenderer);
        this.itemInHandRenderer = itemInHandRenderer;
    }

    private static boolean isSpyglass(ItemStack stack) {
        return !stack.isEmpty() && stack.canPerformAction(ItemAbilities.SPYGLASS_SCOPE);
    }

    private static boolean isScopingSpyglass(LivingEntity livingEntity, ItemStack itemStack) {
        if (!isSpyglass(itemStack)) return false;
        if (livingEntity.swingTime != 0) return false;
        ItemStack useItem = livingEntity.getUseItem();
        if (useItem == itemStack) return true;
        return livingEntity.isUsingItem() && !useItem.isEmpty() && useItem.getItem() == itemStack.getItem();
    }

    @Override
    protected void renderArmWithItem(LivingEntity livingEntity, ItemStack itemStack, ItemDisplayContext displayContext, HumanoidArm arm, PoseStack poseStack, MultiBufferSource buffer, int packedLight) {
        if (isScopingSpyglass(livingEntity, itemStack)) {
            // SNAP to face - head-attached, horizontal, vanilla PlayerItemInHandLayer.renderArmWithSpyglass
            this.renderArmWithSpyglass(livingEntity, itemStack, arm, poseStack, buffer, packedLight);
        } else {
            // SNAP to side - hand-attached, vertical, vanilla ItemInHandLayer
            super.renderArmWithItem(livingEntity, itemStack, displayContext, arm, poseStack, buffer, packedLight);
        }
    }

    // Verbatim copy of PlayerItemInHandLayer.renderArmWithSpyglass
    private void renderArmWithSpyglass(LivingEntity entity, ItemStack stack, HumanoidArm arm, PoseStack poseStack, MultiBufferSource buffer, int combinedLight) {
        poseStack.pushPose();
        ModelPart modelpart = ((HeadedModel) this.getParentModel()).getHead();
        float f = modelpart.xRot;
        modelpart.xRot = Mth.clamp(modelpart.xRot, X_ROT_MIN, X_ROT_MAX);
        modelpart.translateAndRotate(poseStack);
        modelpart.xRot = f;
        CustomHeadLayer.translateToHead(poseStack, false);
        boolean flag = arm == HumanoidArm.LEFT;
        poseStack.translate((flag ? -2.5F : 2.5F) / 16.0F, -0.0625F, 0.0F);
        this.itemInHandRenderer.renderItem(entity, stack, ItemDisplayContext.HEAD, false, poseStack, buffer, combinedLight);
        poseStack.popPose();
    }
}


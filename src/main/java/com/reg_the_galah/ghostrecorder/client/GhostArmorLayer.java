package com.reg_the_galah.ghostrecorder.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.reg_the_galah.ghostrecorder.GhostEntity;
import com.reg_the_galah.ghostrecorder.GhostConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.RenderLayerParent;
import net.minecraft.client.renderer.entity.layers.RenderLayer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.component.DataComponents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.ArmorMaterial;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.armortrim.ArmorTrim;
import net.minecraft.world.item.component.DyedItemColor;
import net.minecraft.client.renderer.Sheets;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;

/**
 * Translucent armour for ghosts.
 * Vanilla HumanoidArmorLayer uses armor_cutout_no_cull (opaque, alpha-test 0.5) so it ignores fadeAlpha
 * and pops in/out. This layer does the same texture / dye / trim lookup, but renders with
 * RenderType.entityTranslucent(texture) and a colour alpha of ghostOpacity() * fade, so armour fades exactly like the body.
 *
 * Fallback: if anything in trim / dye lookup throws, we just render the base layer. Ghost never crashes on armour.
 */
public class GhostArmorLayer extends RenderLayer<GhostEntity, PlayerModel<GhostEntity>> {
    private final HumanoidModel<GhostEntity> innerModel;
    private final HumanoidModel<GhostEntity> outerModel;

    private static float ghostOpacity() {
        try {
            int p = GhostConfig.GHOST_OPACITY_PERCENT.get();
            return Math.max(0.10F, Math.min(1.0F, p / 100.0F));
        } catch (Exception e) {
            return 0.60F;
        }
    }

    public GhostArmorLayer(RenderLayerParent<GhostEntity, PlayerModel<GhostEntity>> parent,
                           HumanoidModel<GhostEntity> innerModel,
                           HumanoidModel<GhostEntity> outerModel) {
        super(parent);
        this.innerModel = innerModel;
        this.outerModel = outerModel;
    }

    @Override
    public void render(PoseStack poseStack, MultiBufferSource buffer, int packedLight,
                       GhostEntity entity, float limbSwing, float limbSwingAmount, float partialTick,
                       float ageInTicks, float netHeadYaw, float headPitch) {
        // Same order as vanilla: chest, legs, feet, head
        renderArmorPiece(poseStack, buffer, packedLight, entity, EquipmentSlot.CHEST);
        renderArmorPiece(poseStack, buffer, packedLight, entity, EquipmentSlot.LEGS);
        renderArmorPiece(poseStack, buffer, packedLight, entity, EquipmentSlot.FEET);
        renderArmorPiece(poseStack, buffer, packedLight, entity, EquipmentSlot.HEAD);
    }

    private void renderArmorPiece(PoseStack poseStack, MultiBufferSource buffer, int packedLight,
                                  GhostEntity entity, EquipmentSlot slot) {
        ItemStack stack = entity.getItemBySlot(slot);
        if (!(stack.getItem() instanceof ArmorItem armorItem)) return;
        if (armorItem.getEquipmentSlot() != slot) return;

        // Fade alpha - same as body: body uses ghostOpacity() * fade, so armour must match or it fades at a different rate
        float fade = Math.max(0.0F, Math.min(1.0F, entity.fadeAlpha));
        if (fade <= 0.001F) return; // fully faded out, skip

        HumanoidModel<GhostEntity> model = usesInnerModel(slot) ? innerModel : outerModel;
        // Copy pose from parent model, hide all parts then show only this slot's parts (vanilla behaviour)
        // CRITICAL: only ONE direction - parent -> armour. The old code also did armour -> parent,
        // which overwrote the parent (body) pose with the armour model's default unposed pose.
        // That corrupted the parent, so ItemInHandLayer then rendered items from the wiped arm pose
        // (at feet), and armour itself got the wiped pose back, so it was nowhere / at feet too.
        // Elytra is after armour, so it also saw the wiped parent.
        getParentModel().copyPropertiesTo(model);
        model.setAllVisible(false);
        switch (slot) {
            case HEAD -> { model.head.visible = true; model.hat.visible = true; }
            case CHEST -> { model.body.visible = true; model.rightArm.visible = true; model.leftArm.visible = true; }
            case LEGS -> { model.body.visible = true; model.rightLeg.visible = true; model.leftLeg.visible = true; }
            case FEET -> { model.rightLeg.visible = true; model.leftLeg.visible = true; }
            default -> {}
        }

        ArmorMaterial material;
        try {
            material = armorItem.getMaterial().value();
        } catch (Exception e) {
            return;
        }

        // Base layers - bypass Layer API entirely (its method names are obfuscated / version-dependent
        // and our reflection helper was throwing -> we skipped every piece -> no armour).
        // Use material registry key instead, which is deterministic for vanilla:
        //   minecraft:diamond -> textures/models/armor/diamond_layer_1.png / _layer_2.png
        // Leather gets a second overlay layer (leather_layer_1_overlay.png) with dye colour.
        String matPath = getMaterialPath(armorItem);
        boolean inner = usesInnerModel(slot);
        ResourceLocation baseTex = ResourceLocation.fromNamespaceAndPath("minecraft",
                "textures/models/armor/" + matPath + "_layer_" + (inner ? "2" : "1") + ".png");
        // For modded materials the namespace may not be minecraft - try to get it from the Holder key
        try {
            var keyOpt = armorItem.getMaterial().unwrapKey();
            if (keyOpt.isPresent()) {
                var loc = keyOpt.get().location();
                baseTex = ResourceLocation.fromNamespaceAndPath(loc.getNamespace(),
                        "textures/models/armor/" + loc.getPath() + "_layer_" + (inner ? "2" : "1") + ".png");
                matPath = loc.getPath();
            }
        } catch (Exception ignored) {}
        // Leather: base gets the DYE, overlay stays WHITE (stitching/details).
        // Before this was backwards - base white, overlay dyed - so leather looked white
        // with only a tiny dyed detail. Now base = dye, overlay = white.
        // Recorder DOES save dye: ClientHandler copies the ItemStack (with DYED_COLOR),
        // GhostClip.save() uses ItemStack.save() which preserves components, and GhostEntity
        // returns that same stack. So red leather recorded as red should render red.
        // If no DYED_COLOR (shouldn't happen, vanilla defaults to brown), fall back to #A06540.
        if (matPath.equals("leather")) {
            int dyeRgb = 0xA06540; // vanilla default leather brown
            try {
                var dyed = stack.get(DataComponents.DYED_COLOR);
                if (dyed != null) dyeRgb = dyed.rgb();
            } catch (Exception ignored) {}
            int baseColor = (int) (ghostOpacity() * fade * 255) << 24 | (dyeRgb & 0xFFFFFF);
            renderModel(poseStack, buffer, packedLight, entity, model, baseColor, baseTex);
            ResourceLocation overlayTex = ResourceLocation.fromNamespaceAndPath(baseTex.getNamespace(),
                    "textures/models/armor/leather_layer_" + (inner ? "2" : "1") + "_overlay.png");
            int overlayColor = (int) (ghostOpacity() * fade * 255) << 24 | 0xFFFFFF;
            renderModel(poseStack, buffer, packedLight, entity, model, overlayColor, overlayTex);
        } else {
            // Non-leather: single layer, white (texture already has its colour)
            int baseColor = (int) (ghostOpacity() * fade * 255) << 24 | 0xFFFFFF;
            renderModel(poseStack, buffer, packedLight, entity, model, baseColor, baseTex);
        }

        // Trim - vanilla 1:1 atlas path, with ghost fade.
        // BEFORE: built a standalone file textures/trims/entity/humanoid/sentry_gold.png and did
        // entityTranslucent(trimTex) on the FULL model. That file doesn't exist in 1.21.1 -
        // trims live in the armorTrimsSheet atlas, not as single files - so it returned
        // missing-texture MAGENTA and covered the whole piece. That's the pink in the screenshot.
        // VANILLA: sprite = armorTrimAtlas.getSprite(inner ? trim.innerTexture(material) : trim.outerTexture(material))
        //          vc = sprite.wrap(buffer.getBuffer(Sheets.armorTrimsSheet(pattern.decal())))
        //          model.renderToBuffer(..., white) - colour baked into sprite, NOT passed as tint.
        // GHOST: same sprite.wrap, but buffer is entityTranslucent(atlas texture) not cutout,
        // so fade alpha in colour actually applies. White + fade, no extra tint.
        try {
            ArmorTrim trim = stack.get(DataComponents.TRIM);
            if (trim != null) {
                boolean innerTex = inner;
                // innerTexture / outerTexture take Holder<ArmorMaterial>, not ArmorMaterial.value()
                net.minecraft.core.Holder<net.minecraft.world.item.ArmorMaterial> matHolder = armorItem.getMaterial();
                ResourceLocation spriteLoc = innerTex ? trim.innerTexture(matHolder) : trim.outerTexture(matHolder);
                // Atlas comes from Minecraft - same atlas vanilla HumanoidArmorLayer gets via Context
                net.minecraft.client.renderer.texture.TextureAtlas atlas =
                        Minecraft.getInstance().getModelManager().getAtlas(Sheets.ARMOR_TRIMS_SHEET);
                TextureAtlasSprite sprite = atlas.getSprite(spriteLoc);
                // Use entityTranslucent(atlas) so fade works. Sheets.armorTrimsSheet(decal) is cutout
                // (opaque, alpha-test) and would ignore fade, like base armour did before.
                VertexConsumer trimVc = sprite.wrap(buffer.getBuffer(RenderType.entityTranslucent(Sheets.ARMOR_TRIMS_SHEET)));
                int trimColor = getTrimColor(trim.material().value(), fade);
                model.renderToBuffer(poseStack, trimVc, packedLight, OverlayTexture.NO_OVERLAY, trimColor);
            }
        } catch (Exception ignored) {
            // Trim failure must not break base armour
        }
    }

    private void renderModel(PoseStack poseStack, MultiBufferSource buffer, int packedLight,
                             GhostEntity entity, HumanoidModel<GhostEntity> model, int color, ResourceLocation tex) {
        VertexConsumer vc = buffer.getBuffer(RenderType.entityTranslucent(tex));
        model.renderToBuffer(poseStack, vc, packedLight, OverlayTexture.NO_OVERLAY, color);
    }

    private String getMaterialPath(ArmorItem armorItem) {
        try {
            var keyOpt = armorItem.getMaterial().unwrapKey();
            if (keyOpt.isPresent()) return keyOpt.get().location().getPath();
        } catch (Exception ignored) {}
        // Fallback: derive from item id, e.g. diamond_chestplate -> diamond
        try {
            String id = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(armorItem).getPath();
            // id is like "diamond_chestplate", "leather_helmet", "netherite_leggings"
            for (String mat : new String[]{"netherite", "diamond", "golden", "iron", "chainmail", "leather", "turtle"}) {
                if (id.startsWith(mat)) return mat.equals("golden") ? "gold" : mat;
            }
            // Strip suffix _helmet / _chestplate / _leggings / _boots
            int idx = id.lastIndexOf('_');
            if (idx > 0) return id.substring(0, idx);
        } catch (Exception ignored) {}
        return "iron";
    }

    private int getArmorColor(ItemStack stack, ArmorMaterial.Layer layer, float fade) {
        int rgb = 0xFFFFFF;
        // Leather / dyeable: use DYED_COLOR component if present
        try {
            if (layer.dyeable()) {
                DyedItemColor dyed = stack.get(DataComponents.DYED_COLOR);
                if (dyed != null) rgb = dyed.rgb();
            }
        } catch (Exception ignored) {}
        int alpha = (int) (ghostOpacity() * fade * 255);
        return (alpha << 24) | (rgb & 0xFFFFFF);
    }

    private int getTrimColor(net.minecraft.world.item.armortrim.TrimMaterial trimMat, float fade) {
        // TrimMaterial has no color() in 1.21.1 - the material colour is baked into the ATLAS SPRITE
        // itself (e.g. amethyst sprite already looks purple). So just use white + fade alpha.
        // Do NOT tint with trim colour or ghost tint - that would turn the whole piece purple.
        int alpha = (int) (ghostOpacity() * fade * 255);
        return (alpha << 24) | 0xFFFFFF;
    }

    private boolean usesInnerModel(EquipmentSlot slot) {
        return slot == EquipmentSlot.LEGS;
    }
}


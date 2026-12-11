package com.reg_the_galah.ghostrecorder.client;

import com.reg_the_galah.ghostrecorder.GhostConfig;
import com.reg_the_galah.ghostrecorder.GhostEntity;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.layers.ItemInHandLayer;
import net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer;
// Armour: GhostArmorLayer (translucent, works - keep)
// Elytra: vanilla ElytraLayer (Old way - 1:1, keep) - see GhostElytraLayer revert note below
import net.minecraft.client.renderer.entity.layers.ElytraLayer;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.ElytraModel;
import net.minecraft.client.model.geom.builders.CubeDeformation;
import net.minecraft.client.model.geom.builders.LayerDefinition;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import java.lang.reflect.Field;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.UseAnim;
import net.minecraft.world.item.CrossbowItem;

public class GhostRenderer extends LivingEntityRenderer<GhostEntity, PlayerModel<GhostEntity>> {
    // BED / POT FIX TEST: set true for one run to confirm conversion, then back to false.
    // Logs: [Ghost-BedPot] entity_solid tex=... -> CONVERTED / KEPT
    public static final boolean LOG_BEDPOT = false;
    // OPACITY SLIDER FIX: GhostConfig.GHOST_OPACITY_PERCENT was defined but never read here.
    // Body + held items were hardcoded to 0.60, so 100% still looked like 60%.
    // Armour / cape already used this same helper - body now matches them.
    // Live-read via .get() so changing the config applies without restart.
    // Fallback 0.60 if config not loaded yet (same as armour/cape).
    private static float ghostOpacity() {
        try {
            int pct = GhostConfig.GHOST_OPACITY_PERCENT.get();
            return Math.max(0.10F, Math.min(1.0F, pct / 100.0F));
        } catch (Exception e) {
            return 0.60F;
        }
    }
    // Vanilla hand layer draws MAINHAND + OFFHAND from GhostEntity.getItemBySlot().
    // We override render() and skip super.render(), so layers would never run
    // unless we call this one ourselves after the body.
    // SPYGLASS: must be GhostItemInHandLayer, NOT vanilla ItemInHandLayer.
    // Vanilla ItemInHandLayer has NO spyglass check - always renders THIRD_PERSON = vertical in hand.
    // GhostItemInHandLayer (PlayerItemInHandLayer 1:1) checks canPerformAction(SPYGLASS_SCOPE)
    // && getUseItem() == itemStack && swingTime == 0, then renderArmWithSpyglass() =
    // head-attached, ItemDisplayContext.HEAD = horizontal at eye. Arm pose (GhostRenderer) +
    // item orientation (this layer) are two separate vanilla paths - both needed.
    private final GhostItemInHandLayer handLayer;
    // Armour + elytra - same pattern as hands, vanilla layers reading getItemBySlot().
    // Armour: inner/outer models from ModelLayers, modelSet from ctx.
    // Elytra: own ElytraModel from ModelLayers.ELYTRA via modelSet.
    // Both stay opaque like hands - readable, not washed out like body.
    private final GhostArmorLayer armorLayer;
    private final GhostElytraLayer elytraLayer;
    private final GhostCapeLayer capeLayer;

    // FADE for items/armour/elytra: vanilla layers use opaque cutout RenderTypes and ignore fadeAlpha.
    // We wrap the buffer: 1) convert cutout -> translucent with same texture (via reflection), 2) scale alpha in VertexConsumer.
    // Body already fades via color alpha, this makes hands/armour/elytra fade the same way.
    private static class FadeVertexConsumer implements VertexConsumer {
        private final VertexConsumer delegate;
        private final float fade;
        FadeVertexConsumer(VertexConsumer delegate, float fade) { this.delegate = delegate; this.fade = fade; }
        @Override public VertexConsumer addVertex(float x, float y, float z) { delegate.addVertex(x, y, z); return this; }
        @Override public VertexConsumer setColor(int r, int g, int b, int a) { delegate.setColor(r, g, b, (int)(a * fade)); return this; }
        // Block quads may use float / packed overloads - override them too or they bypass fade.
        @Override public VertexConsumer setColor(float r, float g, float b, float a) { delegate.setColor(r, g, b, a * fade); return this; }
        @Override public VertexConsumer setColor(int color) {
            int a = (color >> 24) & 0xFF;
            int r = (color >> 16) & 0xFF;
            int g = (color >> 8) & 0xFF;
            int b = color & 0xFF;
            delegate.setColor(r, g, b, (int)(a * fade)); return this;
        }
        @Override public VertexConsumer setUv(float u, float v) { delegate.setUv(u, v); return this; }
        @Override public VertexConsumer setUv1(int u, int v) { delegate.setUv1(u, v); return this; }
        @Override public VertexConsumer setUv2(int u, int v) { delegate.setUv2(u, v); return this; }
        @Override public VertexConsumer setNormal(float x, float y, float z) { delegate.setNormal(x, y, z); return this; }
        @Override public VertexConsumer setLight(int light) { delegate.setLight(light); return this; }
    }

    private static class FadeBufferSource implements MultiBufferSource {
        private final MultiBufferSource delegate;
        private final float fade;
        FadeBufferSource(MultiBufferSource delegate, float fade) { this.delegate = delegate; this.fade = fade; }
        @Override public VertexConsumer getBuffer(RenderType type) {
            if (fade >= 0.999F) return delegate.getBuffer(type);
            RenderType t = toTranslucent(type);
            VertexConsumer vc = delegate.getBuffer(t != null ? t : type);
            return new FadeVertexConsumer(vc, fade);
        }
        private RenderType toTranslucent(RenderType type) {
            String raw = type.toString();
            String name = raw.toLowerCase();
            // Was: only cutout. Now: cutout + solid + cutout_no_cull.
            // Beds / decorated pots / chests / shulkers are BEWLR items - they use entity_solid or entity_cutout_no_cull,
            // not entity_cutout, so the old check let them stay opaque. entity_translucent* already blends - keep it.
            // Note: entity_solid has "solid" in name, but so does "entity_solid" for other things - that's fine, we WANT to convert all solid hand items.
            boolean needsConvert = name.contains("cutout") || name.contains("solid");
            // Don't convert already-translucent types, or non-entity types (chunk solid/cutout for real blocks in world - not hand items)
            if (name.contains("translucent")) return null;
            if (!needsConvert) return null;
            // Only entity_* types go through hand layer. Chunk types (solid/cutout without entity_) are world geometry - don't touch.
            if (!name.contains("entity_")) return null;
            // FIX: old code used reflection to find ResourceLocation field on TextureStateShard.
            // In 1.21.1 that field is Optional<ResourceLocation> texture, NOT ResourceLocation,
            // so findResourceLocation() always returned null -> KEPT ORIGINAL (entity_cutout, no_transparency) -> opaque blocks.
            // Log proved it: "toTranslucent: no texture found for RenderType[entity_cutout ... blocks.png]".
            // Fix: parse the texture straight from type.toString(), which already contains:
            //   texture[Optional[minecraft:textures/atlas/blocks.png](blur=false, mipmap=false)]
            // No reflection, no Optional unwrapping, works for blocks.png, items.png, armour textures, etc.
            try {
                // Find "Optional[<location>]" - location is like "minecraft:textures/atlas/blocks.png"
                int opt = raw.indexOf("Optional[");
                if (opt >= 0) {
                    int start = opt + "Optional[".length();
                    int end = raw.indexOf(']', start);
                    if (end > start) {
                        String loc = raw.substring(start, end).trim();
                        // Strip possible "(blur=...)" suffix - loc is before '(' if present
                        int paren = loc.indexOf('(');
                        if (paren >= 0) loc = loc.substring(0, paren).trim();
                        if (!loc.isEmpty()) {
                            ResourceLocation tex = ResourceLocation.parse(loc);
                            if (LOG_BEDPOT) System.out.println("[Ghost-BedPot] " + raw.substring(0, Math.min(50, raw.length())) + " tex=" + tex + " -> CONVERTED to entityTranslucent");
                            return RenderType.entityTranslucent(tex);
                        }
                    }
                }
                // Fallback: if no Optional[...] found, blocks in hand are always blocks.png
                if (name.contains("blocks.png") || name.contains("entity_cutout")) {
                    return RenderType.entityTranslucent(ResourceLocation.parse("minecraft:textures/atlas/blocks.png"));
                }
            } catch (Exception e) {
                System.out.println("[Ghost] toTranslucent parse failed for " + type + " : " + e);
            }
            if (LOG_BEDPOT) System.out.println("[Ghost-BedPot] KEPT ORIGINAL: " + raw.substring(0, Math.min(80, raw.length())));
            return null;
        }
        private Object findFieldByType(Object obj, String expectedName) {
            // Search by name first, then by type name - robust to obfuscation
            Class<?> c = obj.getClass();
            while (c != null) {
                for (Field f : c.getDeclaredFields()) {
                    if (f.getName().equals(expectedName)) {
                        try { f.setAccessible(true); return f.get(obj); } catch (Exception ignored) {}
                    }
                }
                c = c.getSuperclass();
            }
            // By type name fallback: for 'state' look for CompositeState, for 'textureState' look for TextureStateShard
            String wantType = expectedName.equals("state") ? "CompositeState" : "TextureStateShard";
            c = obj.getClass();
            while (c != null) {
                for (Field f : c.getDeclaredFields()) {
                    if (f.getType().getSimpleName().equals(wantType)) {
                        try { f.setAccessible(true); return f.get(obj); } catch (Exception ignored) {}
                    }
                }
                c = c.getSuperclass();
            }
            return null;
        }
        private ResourceLocation findResourceLocation(Object obj) {
            if (obj == null) return null;
            Class<?> c = obj.getClass();
            while (c != null) {
                for (Field f : c.getDeclaredFields()) {
                    if (f.getType() == ResourceLocation.class) {
                        try { f.setAccessible(true); Object v = f.get(obj); if (v instanceof ResourceLocation rl) return rl; } catch (Exception ignored) {}
                    }
                }
                c = c.getSuperclass();
            }
            return null;
        }
    }

    // OPTION 1 - VANILLA ISOLATION: Ghost must NOT use ctx.bakeLayer(ModelLayers.PLAYER)
    // / PLAYER_INNER_ARMOR / PLAYER_OUTER_ARMOR / ELYTRA.
    // Those go through the ModelSet, which is exactly what EMF / Fresh Animations /
    // any resource pack replaces. That's why the ghost went static / arms inconsistent
    // with Fresh on: it was getting Fresh's custom model, but we drive it with vanilla
    // manual animation (limbSwing etc.), and Fresh's model expects its own timers.
    // Fix: build the models from vanilla code definitions, not from the ModelSet.
    // PlayerModel.createMesh() / HumanoidModel.createMesh() / ElytraModel.createLayer()
    // are pure code - no resource pack, no EMF, no Fresh can replace them.
    // Ghost stays vanilla-looking, but animates correctly with ANY pack installed.
    // Fallback to ctx.bakeLayer if vanilla bake ever fails (future MC version), so it never crashes.
    private static net.minecraft.client.model.geom.ModelPart vanillaPlayerRoot(EntityRendererProvider.Context ctx) {
        try {
            return LayerDefinition.create(PlayerModel.createMesh(CubeDeformation.NONE, false), 64, 64).bakeRoot();
        } catch (Exception e) {
            return ctx.bakeLayer(ModelLayers.PLAYER);
        }
    }

    private static net.minecraft.client.model.geom.ModelPart vanillaArmorRoot(EntityRendererProvider.Context ctx, float deformation) {
        try {
            var mesh = HumanoidModel.createMesh(new CubeDeformation(deformation), 0.0F);
            return LayerDefinition.create(mesh, 64, 32).bakeRoot();
        } catch (Exception e) {
            return ctx.bakeLayer(deformation < 0.75F ? ModelLayers.PLAYER_INNER_ARMOR : ModelLayers.PLAYER_OUTER_ARMOR);
        }
    }

    public GhostRenderer(EntityRendererProvider.Context ctx) {
        super(ctx, new PlayerModel<>(vanillaPlayerRoot(ctx), false), 0.0f);
        this.handLayer = new GhostItemInHandLayer(this, ctx.getItemInHandRenderer());
        // Translucent armour / elytra - custom layers that start translucent, not cutout.
        // No reflection needed: they do the same texture / dye / trim lookup as vanilla,
        // but render with RenderType.entityTranslucent + fade alpha.
        // If they ever throw, the try/catch in render() falls back to skipping that layer, not crashing.
        this.armorLayer = new GhostArmorLayer(this,
                new HumanoidModel<>(vanillaArmorRoot(ctx, 0.5F)),
                new HumanoidModel<>(vanillaArmorRoot(ctx, 1.0F)));
        // ELYTRA: GhostElytraLayer (translucent + fade, 1:1 vanilla otherwise).
        // Same vanilla-code model as armour: ElytraModel.createLayer().bakeRoot(), NOT ModelSet.
        // ModelSet ELYTRA is the one that comes out small here (EMF/Fresh/pack replaces it).
        // Old was vanilla ElytraLayer + FadeBufferSource reflection hack to convert cutout->translucent.
        // That was fragile - now the layer itself does entityTranslucent + fade, like GhostArmorLayer.
        this.elytraLayer = new GhostElytraLayer(this, new ElytraModel<>(ElytraModel.createLayer().bakeRoot()));
        this.capeLayer = new GhostCapeLayer(this);
    }

    @Override
    public ResourceLocation getTextureLocation(GhostEntity e) {
        var player = Minecraft.getInstance().player;
        if (player != null) {
            try {
                var skin = player.getSkin();
                if (skin != null && skin.texture() != null) return skin.texture();
            } catch (Exception ex) {}
        }
        return ResourceLocation.withDefaultNamespace("textures/entity/player/wide/steve.png");
    }

    @Override
    protected RenderType getRenderType(GhostEntity entity, boolean bodyVisible, boolean translucent, boolean glowing) {
        return RenderType.entityTranslucent(this.getTextureLocation(entity));
    }

    // --- VANILLA ARM POSE - 1:1 copy of PlayerRenderer.setModelProperties() + getArmPose() ---
    // HumanoidModel.setupAnim() does NOT decide the pose - it APPLIES pm.leftArmPose / rightArmPose.
    // Vanilla PlayerRenderer sets those BEFORE setupAnim() every frame. We never did, so they stayed
    // EMPTY (ordinal 0) -> arm stayed at hip, no matter what the item was.
    // This is the fix: set the poses from GhostEntity's recorded using data, then let setupAnim()
    // do the vanilla math (incl. SPYGLASS case 7: xRot = head.xRot - 1.9198622F, yRot = head.yRot -/+ 0.2617994F
    // - so NO extra head-follow needed after setupAnim, it would double-apply).
    // Fixes SPYGLASS + BOW + CROSSBOW_CHARGE/HOLD + SPEAR + BLOCK + TOOT_HORN + BRUSH in one go.
    private static HumanoidModel.ArmPose getGhostArmPose(GhostEntity ghost, InteractionHand hand) {
        ItemStack stack = ghost.getItemInHand(hand);
        if (stack.isEmpty()) {
            return HumanoidModel.ArmPose.EMPTY;
        } else {
            // Vanilla check: usedHand == hand && remaining > 0. NOT isUsingItem() - that flag is for setupAnim branching.
            // GhostEntity overrides getUsedItemHand() / getUseItemRemainingTicks() to return recorded frame data.
            if (ghost.getUsedItemHand() == hand && ghost.getUseItemRemainingTicks() > 0) {
                UseAnim useanim = stack.getUseAnimation();
                if (useanim == UseAnim.BLOCK) {
                    return HumanoidModel.ArmPose.BLOCK;
                }
                if (useanim == UseAnim.BOW) {
                    return HumanoidModel.ArmPose.BOW_AND_ARROW;
                }
                if (useanim == UseAnim.SPEAR) {
                    return HumanoidModel.ArmPose.THROW_SPEAR;
                }
                if (useanim == UseAnim.CROSSBOW && hand == ghost.getUsedItemHand()) {
                    return HumanoidModel.ArmPose.CROSSBOW_CHARGE;
                }
                if (useanim == UseAnim.SPYGLASS) {
                    return HumanoidModel.ArmPose.SPYGLASS;
                }
                if (useanim == UseAnim.TOOT_HORN) {
                    return HumanoidModel.ArmPose.TOOT_HORN;
                }
                if (useanim == UseAnim.BRUSH) {
                    return HumanoidModel.ArmPose.BRUSH;
                }
            } else if (!ghost.swinging && stack.getItem() instanceof CrossbowItem && CrossbowItem.isCharged(stack)) {
                return HumanoidModel.ArmPose.CROSSBOW_HOLD;
            }
            // Forge extension - modded items (same as vanilla PlayerRenderer)
            HumanoidModel.ArmPose forgeArmPose = net.neoforged.neoforge.client.extensions.common.IClientItemExtensions.of(stack).getArmPose(ghost, hand, stack);
            if (forgeArmPose != null) return forgeArmPose;
            return HumanoidModel.ArmPose.ITEM;
        }
    }

    private static void setGhostModelProperties(GhostEntity ghost, PlayerModel<GhostEntity> model) {
        HumanoidModel.ArmPose mainPose = getGhostArmPose(ghost, InteractionHand.MAIN_HAND);
        HumanoidModel.ArmPose offPose = getGhostArmPose(ghost, InteractionHand.OFF_HAND);
        // Two-handed poses (BOW / CROSSBOW_CHARGE / CROSSBOW_HOLD) force off-hand to ITEM/EMPTY
        // so both arms pose together instead of fighting. Same as vanilla PlayerRenderer.
        if (mainPose.isTwoHanded()) {
            offPose = ghost.getOffhandItem().isEmpty() ? HumanoidModel.ArmPose.EMPTY : HumanoidModel.ArmPose.ITEM;
        }
        if (ghost.getMainArm() == HumanoidArm.RIGHT) {
            model.rightArmPose = mainPose;
            model.leftArmPose = offPose;
        } else {
            model.rightArmPose = offPose;
            model.leftArmPose = mainPose;
        }
        // NOTE: crouching is set by the caller (it needs swimming/flying/riding flags) - do NOT set here.
    }

    @Override
    public void render(GhostEntity entity, float entityYaw, float partialTick, PoseStack poseStack, MultiBufferSource bufferSource, int packedLight) {
        // FULL BRIGHT: ignore caller light, ghosts are phantoms - visible at night, no flicker.
        packedLight = 0xF000F0;
        poseStack.pushPose();

        boolean flying = entity.isFallFlying();
        // Crawling reuses swimming pose / pivot / pitch. Keep one flag so
        // swim 1:1 stays 1:1 and crawl inherits it.
        boolean crawling = entity.isCrawling();
        boolean swimming = entity.isSwimming() || entity.isVisuallySwimming() || crawling;

        // --- SWIM: 1:1 - DO NOT CHANGE ---
        float velPitchDeg = 0.0F;
        {
            double vx = entity.animVelX;
            double vy = entity.animVelY;
            double vz = entity.animVelZ;
            double horiz = Math.sqrt(vx * vx + vz * vz);
            if (horiz > 1.0E-7 || Math.abs(vy) > 1.0E-7) {
                velPitchDeg = (float) Math.toDegrees(Math.atan2(vy, horiz));
            }
        }

        // --- FLY: body pitch from LOOK (fixed last round) ---
        float pitch = entity.animHeadPitch;
        float bodyPitchDeg = 0.0F;
        float f1 = 0.0F;
        if (flying) {
            float f = entity.animFallFlyingTicksF;
            f1 = Mth.clamp(f * f / 100.0F, 0.0F, 1.0F);
            bodyPitchDeg = f1 * (-90.0F - pitch);
        } else if (crawling) {
            // CRAWL FIX: flat -90, ignore velPitch.
            // Swim tilts with velocity because in water velocity follows look.
            // On land crawling velocity is horizontal even when you look up,
            // and a Y blip (slope / step) made velPitch -> +90, so -90+90 = 0
            // -> vertical body with crawl limbs. Body stays flat, head pitches.
            bodyPitchDeg = -90.0F;
        } else if (swimming) {
            bodyPitchDeg = -90.0F + velPitchDeg;
        }

        if (flying || swimming) {
            poseStack.translate(0.0F, -0.6F, 0.0F);
            poseStack.translate(0.0F, 0.9F, 0.0F);
            poseStack.mulPose(Axis.YP.rotationDegrees(180.0F - entityYaw));
            poseStack.mulPose(Axis.XP.rotationDegrees(bodyPitchDeg));
            if (flying) {
                // Banking 1:1 - keep, uses already-lerped yaw/pitch
                Vec3 view = Vec3.directionFromRotation(entity.getXRot(), entity.getYRot());
                Vec3 vel = entity.getDeltaMovement();
                double horizVelSq = vel.x * vel.x + vel.z * vel.z;
                double horizViewSq = view.x * view.x + view.z * view.z;
                if (horizVelSq > 1.0E-7 && horizViewSq > 1.0E-7) {
                    double dot = (vel.x * view.x + vel.z * view.z) / Math.sqrt(horizVelSq * horizViewSq);
                    double cross = vel.x * view.z - vel.z * view.x;
                    float bankDeg = (float) Math.toDegrees(Math.signum(cross) * Math.acos(Mth.clamp(dot, -1.0, 1.0)));
                    poseStack.mulPose(Axis.YP.rotationDegrees(bankDeg));
                }
            }
            poseStack.translate(0.0F, -0.9F, 0.0F);
        } else {
            poseStack.mulPose(Axis.YP.rotationDegrees(180.0F - entityYaw));
        }

        poseStack.scale(-1.0F, -1.0F, 1.0F);
        // VANILLA PLAYER SCALE: PlayerRenderer.scale() does poseStack.scale(0.9375, 0.9375, 0.9375).
        // GhostRenderer overrode scale() to empty and custom render() never called it,
        // so ghost rendered at 1.0 while a real player renders at 0.9375 -> ghost 1/0.9375 = 1.067x
        // taller, same proportions, just bigger. This puts it back to 1:1 with the player.
        // Must be after the -1 flip, before the -1.501 translate, same order as vanilla LivingEntityRenderer.
        poseStack.scale(0.9375F, 0.9375F, 0.9375F);
        poseStack.translate(0.0F, -1.501F, 0.0F);

        PlayerModel<GhostEntity> pm = (PlayerModel<GhostEntity>) this.model;
        pm.young = false;
        // Player-only riding: bend legs to sitting. Body stays upright
        // (bodyPitch = 0 for riding, not velPitch - falling in a cart
        // should stay sitting, not go horizontal like swim/fly).
        boolean riding = entity.isRiding() || entity.isPassenger();
        pm.riding = riding;
        pm.crouching = entity.isCrouching() && !swimming && !flying && !riding;

        // --- LIMBS: fly no longer zeroes limbSwing ---
        // Before: limbSwing=0 for fly -> static at ALL speeds.
        // Now: keep recorded walk cycle, blend it with fly spread by speed.
        // High speed = fly spread (static), low speed = walk swing.
        float limbSwing = entity.animLimbSwing;
        float limbSwingAmount = entity.animLimbSwingAmount;
        if (limbSwingAmount > 1.0F) limbSwingAmount = 1.0F;
        // FIREWORK FIX (1/2): Firework use is instant, not sustained - isUsingItem() is false,
        // it shows as a SWING. Old code zeroed attackTime when flying, so the hand stayed in fly-spread.
        // Now: only zero attackTime when flying AND not swinging, so setupAnim's setupAttackAnimation
        // can raise the boosting arm.
        float attackTime = (flying && !entity.swinging) ? 0.0F : entity.attackAnim;

        // Fly speed blend: 0.2 blocks/tick (~4 m/s, walk) = walk swing,
        // 0.8 blocks/tick (~16 m/s, fast glide) = fly spread.
        // Tune these two numbers if swing kicks in too early/late.
        float flyBlend = 1.0F;
        float flySpeed = 0.0F;
        if (flying) {
            Vec3 v = entity.getDeltaMovement();
            flySpeed = (float) v.length();
            flyBlend = Mth.clamp((flySpeed - 0.2F) / 0.6F, 0.0F, 1.0F);
        }

        pm.attackTime = attackTime;
        float netHeadYaw = entity.animNetHeadYaw;
        float headPitch = entity.animHeadPitch;

        // VANILLA ARM POSE: must run BEFORE setupAnim() - setupAnim reads pm.leftArmPose / rightArmPose.
        // Without this they stay EMPTY -> arm at hip. Do NOT set arm xRot/yRot after setupAnim -
        // HumanoidModel case 7 (SPYGLASS) already does head-follow.
        setGhostModelProperties(entity, pm);
        pm.prepareMobModel(entity, limbSwing, limbSwingAmount, partialTick);
        pm.swimAmount = swimming ? 1.0F : 0.0F;
        // For fly we pass limbSwing through (not 0) so setupAnim has a
        // walk-cycle base to blend from. setupAnim's fly branch will still
        // overwrite to spread - we blend back below using flyBlend.
        pm.setupAnim(entity, limbSwing, limbSwingAmount, entity.animAge, netHeadYaw, headPitch);

        // --- HEAD: pitch locked to body, yaw FREE ---
        // Vanilla fly: head.xRot locked (body does pitch), head.yRot = netHeadYaw.
        // Our old code set head.xRot from (1-f1) compensation - that was for
        // body-from-velocity. Now body is from look, so at f1=1 head relative
        // should be 0. During transition (f1<1) head compensates so total
        // head still looks where you look.
        // HEAD LIFT FIX: vanilla fly head sits lifted up from the body, like swim.
        // Old code locked head to body (headPitchRel = 0 at f1=1) -> head locked straight ahead.
        // Fix: f1-scaled lift, smooth transition. 30 = mid of 15-45, minus = up.
        // At takeoff f1=0 -> no lift, at full glide f1=1 -> head ~30deg up from body.
        // Tune 30 -> 20 / 40 if too much / too little - it's one number.
        if (flying) {
            float headYawRel = Mth.wrapDegrees(netHeadYaw);
            float headPitchRel = Mth.wrapDegrees((-90.0F - headPitch) - bodyPitchDeg);
            float lift = f1 * 30.0F;
            headPitchRel = Mth.wrapDegrees(headPitchRel - lift);
            pm.head.yRot = headYawRel * Mth.DEG_TO_RAD;
            pm.head.xRot = headPitchRel * Mth.DEG_TO_RAD;
        }
        // Swim/walk: do NOT override head - setupAnim already correct.

        // --- FLY LIMB BLEND: walk swing <-> fly spread by speed ---
        // setupAnim just set pm to FLY spread. If flyBlend < 1, blend back
        // toward WALK pose computed from recorded limbSwing.
        // Walk formulas are vanilla HumanoidModel walk:
        //   legX = cos(limbSwing*0.6662 + phase) * 1.4 * amount
        // At low speed limbSwingAmount from recorder is small (slow walk),
        // so we clamp it to >= 0.5 for the walk pose or low-speed swing
        // would be invisible. Speed itself still comes from recorded vel.
        if (flying && flyBlend < 1.0F) {
            float walkAmt = Mth.clamp(limbSwingAmount, 0.5F, 1.0F);
            float walkLeftLegX = Mth.cos(limbSwing * 0.6662F) * 1.4F * walkAmt;
            float walkRightLegX = Mth.cos(limbSwing * 0.6662F + Mth.PI) * 1.4F * walkAmt;
            float walkLeftArmX = Mth.cos(limbSwing * 0.6662F + Mth.PI) * 1.4F * walkAmt;
            float walkRightArmX = Mth.cos(limbSwing * 0.6662F) * 1.4F * walkAmt;
            // Walk arm Z is slight out, fly arm Z is spread. Blend both axes.
            float walkLeftArmZ = 0.1F;
            float walkRightArmZ = -0.1F;
            float walkLegZ = 0.0F;

            // pm currently holds FLY pose - lerp walk -> fly by flyBlend
            pm.leftLeg.xRot = Mth.lerp(flyBlend, walkLeftLegX, pm.leftLeg.xRot);
            pm.rightLeg.xRot = Mth.lerp(flyBlend, walkRightLegX, pm.rightLeg.xRot);
            pm.leftLeg.zRot = Mth.lerp(flyBlend, walkLegZ, pm.leftLeg.zRot);
            pm.rightLeg.zRot = Mth.lerp(flyBlend, walkLegZ, pm.rightLeg.zRot);

            // Using item (spyglass/bow/crossbow/etc): DON'T blend arms back to walk swing -
            // HumanoidModel already posed them from ArmPose above. Legs still blend.
            // Swinging (firework boost): DON'T blend the swinging arm either - setupAnim's
            // setupAttackAnimation already raised it (see attackTime fix above). The other arm still blends.
            // Off-hand firework = left arm, main-hand = right arm.
            boolean swingLeft = entity.swinging && entity.swingingArm == net.minecraft.world.InteractionHand.OFF_HAND;
            boolean swingRight = entity.swinging && !swingLeft;
            boolean skipArmsForUsing = entity.isUsingItem();
            if (!skipArmsForUsing && !swingLeft) {
                pm.leftArm.xRot = Mth.lerp(flyBlend, walkLeftArmX, pm.leftArm.xRot);
                pm.leftArm.zRot = Mth.lerp(flyBlend, walkLeftArmZ, pm.leftArm.zRot);
            }
            if (!skipArmsForUsing && !swingRight) {
                pm.rightArm.xRot = Mth.lerp(flyBlend, walkRightArmX, pm.rightArm.xRot);
                pm.rightArm.zRot = Mth.lerp(flyBlend, walkRightArmZ, pm.rightArm.zRot);
            }
        }

        // --- 4-ARMS FIX: re-sync overlays after ANY post-setupAnim override ---
        // PlayerModel renders arm + sleeve, leg + pants, body + jacket, head + hat
        // as separate meshes. setupAnim ends with sleeve.copyFrom(arm) etc.
        // We override arm/leg/head AFTER setupAnim, so sleeves/pants/hat/jacket
        // were still in the old fly pose -> skin arm swings walk, shirt sleeve
        // swings fly, looks like 4 arms, opposite phase, same velocity.
        // Must re-copy after every override, every frame.
        pm.leftSleeve.copyFrom(pm.leftArm);
        pm.rightSleeve.copyFrom(pm.rightArm);
        pm.leftPants.copyFrom(pm.leftLeg);
        pm.rightPants.copyFrom(pm.rightLeg);
        pm.jacket.copyFrom(pm.body);
        pm.hat.copyFrom(pm.head);

        RenderType rt = this.getRenderType(entity, false, false, false);
        VertexConsumer vc = bufferSource.getBuffer(rt);
        // Fade: body alpha * fadeAlpha. Hands/armour/elytra now fade via FadeBufferSource (same fade).
        float fade = Mth.clamp(entity.fadeAlpha, 0.0F, 1.0F);
        int alpha = (int)(ghostOpacity() * fade * 255) << 24;
        int tint = 0xAAD8FF;
        int color = alpha | tint;

        pm.renderToBuffer(poseStack, vc, packedLight, OverlayTexture.NO_OVERLAY, color);

        // --- OFF-HAND / MAIN-HAND: draw held items ---
        // ItemInHandLayer uses the already-posed arm ModelParts (so it follows
        // swim / fly / crawl / riding poses) and reads MAINHAND / OFFHAND
        // from GhostEntity.getItemBySlot(). Must be called with the SAME
        // PoseStack state as the body, before popPose().
        // Items stay opaque so you can actually read them (totem / shield / torch).
        // --- ARMOUR + ELYTRA: same PoseStack as body, before popPose() ---
        // Armour uses helmet/chest/legs/boots from getItemBySlot().
        // Elytra uses chest slot if it is an ElytraItem, spreads when isFallFlying().
        // Both use already-posed models so they follow swim / fly / crawl / riding.
        // Items/armour/elytra now fade with body via FadeBufferSource - same fade, not opaque pop-in.
        // Items must match body: body alpha = ghostOpacity() * fade, so items use same ghostOpacity() * fade, not 1.0 * fade.
        // Before, items were 1.66x more opaque at same fade, so they looked like they faded in faster.
        // Armour / cape handle fade themselves (ghostOpacity() * fade in colour) via GhostArmorLayer / GhostCapeLayer,
        // so they get the RAW buffer, not fadeBuffer. If they got fadeBuffer they'd be faded twice:
        // colour alpha ghostOpacity()*fade * FadeBufferSource ghostOpacity()*fade would double-fade -> way too transparent.
        // Hands still use fadeBuffer (ItemInHandLayer is vanilla, doesn't know about fade).
        MultiBufferSource fadeBuffer = new FadeBufferSource(bufferSource, fade * ghostOpacity());
        try {
            armorLayer.render(poseStack, bufferSource, packedLight, entity, limbSwing, limbSwingAmount, partialTick, entity.animAge, netHeadYaw, headPitch);
        } catch (Exception ex) {
            System.out.println("[Ghost] Armour layer failed: " + ex.getMessage());
        }
        try {
            elytraLayer.render(poseStack, bufferSource, packedLight, entity, limbSwing, limbSwingAmount, partialTick, entity.animAge, netHeadYaw, headPitch); // Raw buffer - GhostElytraLayer is intentionally opaque vanilla (see its javadoc / GhostConfig comment). Do NOT fade it.
            try {
                capeLayer.render(poseStack, bufferSource, packedLight, entity, limbSwing, limbSwingAmount, partialTick, entity.animAge, netHeadYaw, headPitch); // Raw buffer - GhostCapeLayer handles fade itself, like armour. Hidden when wearing elytra.
            } catch (Exception ex) {
                System.out.println("[Ghost] Cape layer failed: " + ex.getMessage());
            }
        } catch (Exception ex) {
            System.out.println("[Ghost] Elytra layer failed: " + ex.getMessage());
        }
        try {
            handLayer.render(poseStack, fadeBuffer, packedLight, entity, limbSwing, limbSwingAmount, partialTick, entity.animAge, netHeadYaw, headPitch);
        } catch (Exception ex) {
            System.out.println("[Ghost] Hand layer failed: " + ex.getMessage());
        }

        poseStack.popPose();
    }

    @Override
    protected void scale(GhostEntity entity, PoseStack poseStack, float partialTick) {
        // Kept in sync with the inline scale in render() above - vanilla PlayerRenderer scale.
        // render() does not call super.render(), so it does the scale inline. This is here
        // so anyone calling scale() directly gets the same 1:1 size.
        poseStack.scale(0.9375F, 0.9375F, 0.9375F);
    }

    @Override
    protected boolean isBodyVisible(GhostEntity entity) { return false; }
}


package com.reg_the_galah.ghostrecorder;

import net.minecraft.util.Mth;
import net.minecraft.world.entity.*;
import net.minecraft.world.item.ItemStack;
import java.util.UUID;
import net.neoforged.neoforge.common.ItemAbilities;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.level.Level;
import java.util.List;

public class GhostEntity extends LivingEntity {
    public GhostFrame currentFrame;
    public int animFallFlyingTicks;
    public float animFallFlyingTicksF;
    public double animVelX, animVelY, animVelZ;
    public float animLimbSwing;
    public float animLimbSwingAmount;
    public float animNetHeadYaw;
    public float animHeadPitch;
    public float animAge;
    public float fadeAlpha = 1.0F; // Dark Souls fade in/out, 0 = invisible, 1 = full
    // OPTION 1 - vanilla order: ghost draws in AFTER_ENTITIES, before translucent.
    // No per-ghost see-through flag, no ray-march, no no-depth RenderType.
    // Opaque occludes per-fragment, water/glass/ice tint over the ghost per-fragment.
    // (Old seeThroughTranslucent field removed.)
    // --- FROZEN OWNER IDENTITY (Trackmania-style) ---
    // Plain strings/UUID only - NEVER PlayerSkin here, GhostEntity is common code and
    // PlayerSkin is client-only. Client layers resolve these via GhostSkinManager.
    // Set by ClientHandler.trySpawnGhosts from GhostClip. null = legacy clip -> fallback to watcher skin.
    public UUID ownerUuid;
    public String ownerName = "";
    public String ownerSkinUrl = "";
    public String ownerCapeUrl = "";
    public String ownerModel = "classic";
    public void setOwner(UUID uuid, String name, String skinUrl, String capeUrl, String model) {
        this.ownerUuid = uuid;
        this.ownerName = name != null ? name : "";
        this.ownerSkinUrl = skinUrl != null ? skinUrl : "";
        this.ownerCapeUrl = capeUrl != null ? capeUrl : "";
        this.ownerModel = model != null ? model : "classic";
    }
    public void setOwner(com.reg_the_galah.ghostrecorder.GhostClip clip) {
        if (clip == null) return;
        setOwner(clip.ownerUuid(), clip.ownerName(), clip.skinUrl(), clip.capeUrl(), clip.model());
    }
    public boolean hasOwner() { return ownerUuid != null; }
    public boolean isSlimOwner() { return "slim".equalsIgnoreCase(ownerModel); }
    // CLOAK LAG - copy of AbstractClientPlayer xCloak / yCloak / zCloak + old values.
    // Vanilla CapeLayer reads lerp(xCloakO, xCloak) - lerp(xo, x) to get cloak swing.
    // GhostEntity has no PlayerSkin / cloak fields, so we simulate them here in applyFrame
    // (position is set in applyFrame, not tick, so tick can't do it).
    public double xCloak, yCloak, zCloak;
    public double xCloakO, yCloakO, zCloakO;
    // bob/oBob are on AbstractClientPlayer in 1.21.1, NOT on LivingEntity.
    // GhostEntity is LivingEntity, so it has no inherited bob/oBob - declare our own.
    public float bob, oBob;
    private boolean cloakInit = false;
    // Last curr frame the cloak was stepped for. applyFrame runs per RENDER frame,
    // same curr re-applied many times per tick - cloak must step only when this changes.
    // Identity check (==) is deliberate: ClientHandler reuses the same GhostFrame objects
    // from the clip list, so same object == same tick, even when standing still (same pos).
    private GhostFrame lastCloakFrame = null;
    // CAPE BOB (Option 2) - derived walkDist/bob, no GhostFrame change.
    // Vanilla CapeLayer uses Entity.walkDist (cumulative distance) and Player.bob (small smoothed value),
    // NOT walkAnimation.position()/speed(). walkAnimation was 4x too fast + ~10x too large, causing flapping.
    // We derive both from frame distance, once per tick (guarded by lastCapeFrame, same as cloak).
    private boolean capeWalkInit = false;
    private GhostFrame lastCapeFrame = null;
    public boolean animUsingItem;
    public InteractionHand animUsedHand;
    public int animUseTicks;
    public ItemStack animUseItem = ItemStack.EMPTY;
    // NOTE: No recorded arm rotations. Arm pose is recomputed in GhostRenderer via vanilla
    // PlayerRenderer.getArmPose() + setModelProperties() from using data below, then
    // HumanoidModel.setupAnim() applies it (SPYGLASS case 7 does head-follow). Recording
    // rotations was the workaround for never setting ArmPose - now deleted.

    public GhostEntity(EntityType<? extends LivingEntity> type, Level level) {
        super(type, level);
        this.noPhysics = true;
        this.setNoGravity(true);
        this.setInvulnerable(true);
        this.setHealth(this.getMaxHealth());
    }

    // Hitbox = player hitbox per pose. Standing 1.8 comes from ModEntities (0.6 x 1.8),
    // but without this override crouching / swimming kept the 1.8 hitbox too.
    // Visual model is still 2.0 tall (vanilla PlayerModel) - that is separate, do not scale it.
    // NOTE: getDimensions(Pose) is final in LivingEntity in 1.21.1 - Player overrides
    // getDefaultDimensions(Pose) instead, refreshDimensions() calls this.
    @Override
    protected EntityDimensions getDefaultDimensions(Pose pose) {
        return switch (pose) {
            case CROUCHING -> EntityDimensions.scalable(0.6F, 1.5F);
            case SWIMMING, FALL_FLYING -> EntityDimensions.scalable(0.6F, 0.6F);
            case SLEEPING -> EntityDimensions.scalable(0.2F, 0.2F);
            default -> EntityDimensions.scalable(0.6F, 1.8F);
        };
    }

    @Override
    public void tick() {
        this.noPhysics = true;
        this.setNoGravity(true);
        this.tickCount++;
    }

    public void applyFrame(GhostFrame prev, GhostFrame curr, float partial) {
        double x = Mth.lerp(partial, prev.x(), curr.x());
        double y = Mth.lerp(partial, prev.y(), curr.y());
        double z = Mth.lerp(partial, prev.z(), curr.z());
        setPos(x, y, z);

        // CLOAK LAG - vanilla AbstractClientPlayer.tick() 1:1, but driven by applyFrame.
        // Vanilla: once per TICK: cloakO = cloak, cloak += (tickPos - cloak) * 0.25, snap if >10 away.
        // BUG WAS: applyFrame runs per RENDER FRAME (ClientHandler.onRenderLevel), not per tick.
        // Same prev/curr pair is re-applied 3x/tick at 60fps, 7x at 144fps, so the cloak stepped
        // 3-7x per tick -> 1-(0.75)^3 = 0.58/tick at 60fps instead of 0.25 -> stiff, fps-dependent.
        // FIX (Option 1): step the cloak ONLY when curr changes (new playTick). xCloakO/xCloak are now
        // TICK snapshots, not frame snapshots. GhostCapeLayer lerps between them by partialTick,
        // exactly like vanilla (tick() steps, render lerps). Repeat applyFrame calls for the same
        // tick leave xCloakO/xCloak untouched.
        // Step toward the TICK position curr.x/y/z, NOT the interpolated x/y/z - vanilla steps toward
        // the tick position, and the interpolation happens in the cape layer.
        // First frame: snap cloak to player so it doesn't swing from (0,0,0).
        if (!cloakInit) {
            xCloak = curr.x(); yCloak = curr.y(); zCloak = curr.z();
            xCloakO = curr.x(); yCloakO = curr.y(); zCloakO = curr.z();
            cloakInit = true;
            lastCloakFrame = curr;
        } else if (curr != lastCloakFrame) {
            xCloakO = xCloak; yCloakO = yCloak; zCloakO = zCloak;
            double dx = curr.x() - xCloak;
            double dy = curr.y() - yCloak;
            double dz = curr.z() - zCloak;
            // Teleport clamp - vanilla uses 10.0
            if (dx > 10.0D) { xCloak = curr.x(); xCloakO = curr.x(); dx = 0; }
            if (dx < -10.0D) { xCloak = curr.x(); xCloakO = curr.x(); dx = 0; }
            if (dy > 10.0D) { yCloak = curr.y(); yCloakO = curr.y(); dy = 0; }
            if (dy < -10.0D) { yCloak = curr.y(); yCloakO = curr.y(); dy = 0; }
            if (dz > 10.0D) { zCloak = curr.z(); zCloakO = curr.z(); dz = 0; }
            if (dz < -10.0D) { zCloak = curr.z(); zCloakO = curr.z(); dz = 0; }
            xCloak += dx * 0.25D;
            yCloak += dy * 0.25D;
            zCloak += dz * 0.25D;
            lastCloakFrame = curr;
        }
        // else: same tick, new render frame - do NOT touch xCloak/xCloakO.
        // They stay as tick snapshots for GhostCapeLayer to lerp by partialTick.

        // Yaw MUST use rotLerp (wrap-aware). Mth.lerp from 179 -> -179 spins
        // 358 deg the long way through 0, killing head yaw tracking on wrap.
        float bodyYaw = Mth.rotLerp(partial, prev.yaw(), curr.yaw());
        float headYaw = Mth.rotLerp(partial, prev.headYaw(), curr.headYaw());
        float pitch = Mth.lerp(partial, prev.pitch(), curr.pitch());

        setYRot(bodyYaw);
        setXRot(pitch);
        yHeadRot = headYaw;
        // yBodyRot / yBodyRotO are ONLY read by GhostCapeLayer (rotLerp(partial, yBodyRotO, yBodyRot)).
        // They must be TICK snapshots (prev.yaw / curr.yaw), not the interpolated bodyYaw.
        // Before both were bodyYaw, so CapeLayer's rotLerp was a no-op. Now it does the vanilla
        // interpolation and gives the same result: rotLerp(partial, prev.yaw(), curr.yaw()) == bodyYaw.
        // yRot (via setYRot above) stays interpolated - ClientHandler/GhostRenderer use getYRot() for body rotation.
        yBodyRot = curr.yaw();

        // O == current (already lerped) so vanilla getViewVector(partial) is no-op.
        // Exception: yBodyRotO is a tick snapshot for the cape, see above.
        this.xRotO = pitch;
        this.yRotO = bodyYaw;
        this.yHeadRotO = headYaw;
        this.yBodyRotO = prev.yaw();
        this.xOld = x;
        this.yOld = y;
        this.zOld = z;
        this.xo = x;
        this.yo = y;
        this.zo = z;

        // Riding: pose stays STANDING, HumanoidModel.riding bends legs.
        // Don't let crouching leak into riding - you can't crouch in a cart.
        if (curr.fallFlying()) {
            setPose(Pose.FALL_FLYING);
        } else if (curr.swimming() || curr.crawling()) {
            setPose(Pose.SWIMMING);
        } else if (curr.crouching()) {
            setPose(Pose.CROUCHING);
        } else {
            setPose(Pose.STANDING);
        }
        setSprinting(curr.sprinting());
        setSwimming(curr.swimming());
        this.setSharedFlag(7, curr.fallFlying());

        this.animLimbSwing = Mth.lerp(partial, prev.limbSwing(), curr.limbSwing());
        this.animLimbSwingAmount = Mth.lerp(partial, prev.limbSwingAmount(), curr.limbSwingAmount());
        // CAPE BOB - Option 2: derive vanilla walkDist/bob from frame distance, no GhostFrame change.
        // Vanilla CapeLayer: f1 += sin(lerp(walkDistO, walkDist) * 6) * 32 * lerp(oBob, bob).
        // Vanilla walkDist = Entity.walkDist = cumulative distance moved (horizontal, per tick).
        // Vanilla bob = Player.bob = small smoothed value, capped at 0.1, 0 when airborne.
        // BUG WAS: we fed walkAnimation.position()/speed() instead:
        //   - position() advances by speed (~0.8/tick when walking), not distance (~0.2/tick) -> sin phase 4x too fast,
        //     4.8 rad/tick, almost a full cycle per tick -> flapping.
        //   - speed() is 0..1, so sin amplitude 32*0.8 = ~25 deg, vs vanilla ~32*0.1 = ~3.2 deg -> ~10x too large.
        //   Cloak fix (Option 1) didn't help because it only affects f2 (cloak lag), not this sin term.
        // FIX: walkDist += horizontal distance lastCapeFrame->curr, once per tick. bob smooths toward
        // min(0.1, dist) when onGround, else toward 0, with 0.5 lerp - same shape as vanilla Player.tick() bob update.
        // Works for old clips: only needs positions + onGround, both already in GhostFrame.
        // Same tick, new render frame: leave tick snapshots untouched, CapeLayer lerps them by partialTick.
        if (!capeWalkInit) {
            this.walkDistO = 0.0F;
            this.walkDist = 0.0F;
            this.oBob = 0.0F;
            this.bob = 0.0F;
            capeWalkInit = true;
            lastCapeFrame = curr;
        } else if (curr != lastCapeFrame) {
            this.walkDistO = this.walkDist;
            // Horizontal only, like LivingEntity.calculateEntityAnimation(false) for a player on foot.
            // Use lastCapeFrame->curr, not prev->curr, so a skipped / jumped playTick still accumulates
            // the full distance travelled since the last cape update instead of dropping a tick.
            float dist = (float) Mth.length(curr.x() - lastCapeFrame.x(), 0.0D, curr.z() - lastCapeFrame.z());
            this.walkDist += dist;
            this.oBob = this.bob;
            float target = 0.0F;
            if (curr.onGround()) {
                target = Math.min(0.1F, dist);
            }
            this.bob += (target - this.bob) * 0.5F;
            lastCapeFrame = curr;
        }
        // else: same tick, new render frame - do NOT touch walkDist/bob.
        // Head yaw RELATIVE to body. Non-zero when head leads body in a turn.
        // Wrap it so -179 -> 179 doesn't snap.
        // Riding: DO NOT clamp to 75deg. When riding untamed horse, head can be
        // 180deg from body (looking backwards while horse walks forwards).
        // Clamping here would re-introduce the snap.
        this.animNetHeadYaw = Mth.wrapDegrees(headYaw - bodyYaw);
        this.animHeadPitch = pitch;
        this.animAge = this.tickCount + partial;

        if (curr.swingingArm() != null) {
            swingingArm = curr.swingingArm();
            swingTime = curr.swingTime();
            swinging = true;
        } else {
            swinging = false;
            swingTime = 0;
        }
        float swingProgress = curr.swingTime() > 0 ? (float)curr.swingTime() / 6.0F : 0;
        this.oAttackAnim = this.attackAnim;
        this.attackAnim = swingProgress;

        // Using - lerp not needed, take curr (use is instant per-tick)
        // SYNC BASE FIELDS: vanilla reads useItem/useItemRemaining/usedItemHand fields directly in some paths,
        // not via getters. If we only set anim* fields, those paths see EMPTY/0 -> pose stays EMPTY -> arm at hip.
        // Set both so field-readers and getter-readers agree.
        // SPYGLASS IDENTITY FIX: vanilla ItemInHandLayer does `getUseItem() == itemStack` (reference ==, not .equals())
        // to decide to use renderArmWithSpyglass (head-attached, horizontal) vs normal hand path (vertical).
        // At record time we did .copy() for mainHand and .copy() for useItem separately, so they are different objects
        // even though both are the same spyglass -> == always false -> always vertical.
        // Fix: when using, point useItem at the SAME object as the hand slot, so == passes.
        // getItemBySlot() returns currentFrame.mainHand()/offHand(), so animUseItem must be that same object.
        ItemStack useItemForIdentity;
        if (curr.usingItem() && curr.usedHand() == net.minecraft.world.InteractionHand.OFF_HAND) {
            useItemForIdentity = curr.offHand();
        } else if (curr.usingItem()) {
            useItemForIdentity = curr.mainHand();
        } else {
            useItemForIdentity = curr.useItem() != null ? curr.useItem() : ItemStack.EMPTY;
        }
        this.useItem = useItemForIdentity;
        this.useItemRemaining = curr.useTicks();
        // NOTE: no usedItemHand field in 1.21.1 LivingEntity - getUsedItemHand() override returns animUsedHand, that's enough.
        // No recorded arm pose - GhostRenderer recomputes ArmPose from using data (see GhostRenderer.setGhostModelProperties).
        this.animUsingItem = curr.usingItem();
        this.animUsedHand = curr.usedHand();
        this.animUseTicks = curr.useTicks();
        // Must match useItem above - same object as hand slot, for == check in ItemInHandLayer
        this.animUseItem = useItemForIdentity;
        this.animFallFlyingTicksF = Mth.lerp(partial, (float)prev.fallFlyingTicks(), (float)curr.fallFlyingTicks());
        this.animFallFlyingTicks = Math.round(this.animFallFlyingTicksF);
        this.animVelX = Mth.lerp(partial, prev.velX(), curr.velX());
        this.animVelY = Mth.lerp(partial, prev.velY(), curr.velY());
        this.animVelZ = Mth.lerp(partial, prev.velZ(), curr.velZ());
        this.setDeltaMovement(this.animVelX, this.animVelY, this.animVelZ);
        this.currentFrame = curr;
    }

    @Override public boolean isSwimming() { return currentFrame != null && (currentFrame.swimming() || currentFrame.crawling()); }
    public boolean isRiding() { return currentFrame != null && currentFrame.riding(); }
    @Override public boolean isPassenger() { return currentFrame != null && currentFrame.riding(); }
    public boolean isCrawling() { return currentFrame != null && currentFrame.crawling(); }
    @Override public boolean isFallFlying() { return currentFrame != null && currentFrame.fallFlying(); }
    @Override public boolean isVisuallySwimming() { return currentFrame != null && (currentFrame.swimming() || currentFrame.crawling()); }
    @Override public boolean isCrouching() { return currentFrame != null && currentFrame.crouching() && !currentFrame.riding(); }
    @Override public boolean isSprinting() { return currentFrame != null && currentFrame.sprinting(); }
    @Override public int getFallFlyingTicks() { return animFallFlyingTicks; }
    // USING CONTRACT for GhostRenderer.getGhostArmPose() (vanilla PlayerRenderer.getArmPose 1:1):
    //   getUsedItemHand() == hand && getUseItemRemainingTicks() > 0  -> UseAnim decides pose (SPYGLASS/BOW/etc)
    //   These getters MUST return recorded frame data, NOT LivingEntity entity-data flags (never set on a ghost).
    @Override public boolean isUsingItem() { return animUsingItem; }
    @Override public InteractionHand getUsedItemHand() { return animUsedHand != null ? animUsedHand : InteractionHand.MAIN_HAND; }
    @Override public ItemStack getUseItem() { return animUseItem != null ? animUseItem : ItemStack.EMPTY; }
    @Override public int getUseItemRemainingTicks() { return animUseTicks; }
    @Override public int getTicksUsingItem() {
        // Vanilla HumanoidModel bow/crossbow draw uses this, NOT getUseItemRemainingTicks().
        // Base impl reads fields useItem/useItemRemaining (EMPTY/0 on ghost) -> always 0 -> arm never raises.
        // Compute from recorded frame: duration - remaining.
        if (!animUsingItem || animUseItem == null || animUseItem.isEmpty()) return 0;
        int duration = animUseItem.getUseDuration(this);
        if (duration <= 0) return 0;
        return Math.max(0, duration - animUseTicks);
    }
    @Override public boolean onGround() { return currentFrame != null && currentFrame.onGround(); }

    @Override public Iterable<ItemStack> getArmorSlots() { return List.of(); }
    @Override public ItemStack getItemBySlot(EquipmentSlot s) {
        if (currentFrame == null) return ItemStack.EMPTY;
        // Explicit: MAINHAND -> mainHand, OFFHAND -> offHand, armor -> EMPTY.
        // Before this returned offHand for every non-MAINHAND slot (including armor).
        if (s == EquipmentSlot.MAINHAND) return currentFrame.mainHand();
        if (s == EquipmentSlot.OFFHAND) return currentFrame.offHand();
        if (s == EquipmentSlot.HEAD) return currentFrame.helmet();
        if (s == EquipmentSlot.CHEST) return currentFrame.chestplate();
        if (s == EquipmentSlot.LEGS) return currentFrame.leggings();
        if (s == EquipmentSlot.FEET) return currentFrame.boots();
        return ItemStack.EMPTY;
    }
    @Override public void setItemSlot(EquipmentSlot s, ItemStack stack) {}
    @Override public HumanoidArm getMainArm() { return HumanoidArm.RIGHT; }
    @Override public boolean isPushable() { return false; }
}


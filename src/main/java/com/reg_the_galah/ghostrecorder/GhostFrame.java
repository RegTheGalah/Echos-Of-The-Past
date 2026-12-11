package com.reg_the_galah.ghostrecorder;

import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;

public record GhostFrame(
        double x,
        double y,
        double z,
        // yaw = BODY yaw, NOT look yaw (yRot).
        // On foot: yBodyRot (body lags head when turning, so headYaw - yaw != 0).
        // Riding: VEHICLE body yaw (horse/pig yBodyRot, boat/minecart getYRot).
        // Player's own yBodyRot is clamped to ~75-90deg of head when riding
        // untamed horse, so it snaps when horse turns past head. Vehicle yaw
        // is unclamped, follows horse, head = camera stays free to 180deg.
        float yaw,
        float pitch, // XRot, look pitch
        float headYaw, // yHeadRot
        boolean crouching,
        boolean sprinting,
        boolean swimming,
        // crawling = Pose.SWIMMING on land (1-block gap), NOT in water.
        // Vanilla has no Pose.CRAWLING in 1.21.1, it reuses SWIMMING.
        // swimming = Pose.SWIMMING (water + crawl), crawling = Pose.SWIMMING && !inWater
        // Renderer treats both the same (same -90 + velPitch, same centre pivot).
        boolean crawling,
        // riding = isPassenger() - sitting in minecart / boat / horse etc.
        // Player-only: no vehicle entity, just tells model to bend legs.
        // X/Y/Z already = seat pos, so ghost is already in right spot.
        boolean riding,
        boolean fallFlying,
        boolean onGround,
        InteractionHand swingingArm,
        int swingTime,
        float limbSwing,
        float limbSwingAmount,
        ItemStack mainHand,
        ItemStack offHand,
        // Armour - recorded every tick, same as hands. Chest can be elytra.
        ItemStack helmet,
        ItemStack chestplate,
        ItemStack leggings,
        ItemStack boots,
        int fallFlyingTicks,
        double velX,
        double velY,
        double velZ,
        // Using item - sustained use (bow, food, shield, spyglass). Fireworks are NOT here:
        // firework use is instant, it shows as swing (swingingArm), not as using.
        // Needed because vanilla guesses isUsingItem() from useItemRemainingTicks, ghost never ticks so it guesses false.
        boolean usingItem,
        InteractionHand usedHand, // null if not using
        int useTicks, // getUseItemRemainingTicks()
        ItemStack useItem, // getUseItem() - the item being used
        // RECORDED ARM POSE: result of vanilla PlayerModel.setupAnim for YOU that tick.
        // This is the 1:1 answer - bow draw, crossbow pull-back + hold, shield, eating, etc.
        // Recorder runs the SAME vanilla code the renderer uses, with the REAL player's ticking state
        // (isUsingItem, getTicksUsingItem, Quick Charge duration, etc), so no guessing in renderer.
        // Old clips have hasArmPose=false, renderer falls back to vanilla + direct bow pose.
        boolean hasArmPose,
        float armLX, float armLY, float armLZ,
        float armRX, float armRY, float armRZ
) {}

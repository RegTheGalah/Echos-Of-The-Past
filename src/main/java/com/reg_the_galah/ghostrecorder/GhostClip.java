package com.reg_the_galah.ghostrecorder;

import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import java.util.ArrayList;
import java.util.UUID;
import java.util.List;

// One snapshot in time: a clip recorded at one place, in one dimension.
// Original location - playback uses dimension + startX/Y/Z to decide if it is near the player.
//
// OWNER IDENTITY - freeze at record time, Trackmania-style.
// A clip is always one player, so identity lives here, NOT in GhostFrame (per-tick).
// ClientHandler captures recorder's UUID / name / skinUrl / capeUrl / model from their
// GameProfile at save time and stores it here. At playback GhostEntity carries it, and
// GhostRenderer / GhostCapeLayer / GhostElytraLayer render THAT skin, not the watcher's.
// Sharing = copying files: Player A records on their machine (identity frozen inside each
// file), Player B drops those files into their ghostrecorder/clips folder, and B sees
// A's ghosts even if A is offline or has changed skin since.
// Legacy clips (before owner) have ownerUuid == null -> fallback to watcher skin, old behaviour.
//
// SERVER / WORLD - display names only, NEVER IP.
// serverName = ServerData.name (the friendly name in the server list), or "Singleplayer".
// worldName = LevelData.getLevelName() (the save / level name).
// We NEVER read ServerData.ip, getRemoteAddress(), or any address/port, and NEVER write it to NBT.
// That is deliberate: clips are shared by copying files, an IP in a file would leak to anyone you share with.
public record GhostClip(
        String dimension,
        double startX, double startY, double startZ,
        long timestamp,
        List<GhostFrame> frames,
        UUID ownerUuid,
        String ownerName,
        String skinUrl,
        String capeUrl,
        String model,
        String serverName,
        String worldName,
        String customName
) {
    // Legacy constructor - old code: new GhostClip(dim, x, y, z, timestamp, frames)
    // Delegates with no owner -> legacy fallback (watcher skin).
    public GhostClip(String dimension, double startX, double startY, double startZ, long timestamp, List<GhostFrame> frames) {
        this(dimension, startX, startY, startZ, timestamp, frames, null, "", "", "", "classic", "", "", "");
    }

    // Old full constructor (before server/world) - delegates with empty server/world.
    // Kept so old call sites still compile. New code should use the 13-arg constructor below.
    public GhostClip(String dimension, double startX, double startY, double startZ, long timestamp, List<GhostFrame> frames,
                     UUID ownerUuid, String ownerName, String skinUrl, String capeUrl, String model) {
        this(dimension, startX, startY, startZ, timestamp, frames, ownerUuid, ownerName, skinUrl, capeUrl, model, "", "", "");
    }

    // Canonical constructor - normalise nulls so storage / renderer never NPEs on old files.
    public GhostClip(String dimension, double startX, double startY, double startZ, long timestamp, List<GhostFrame> frames,
                     UUID ownerUuid, String ownerName, String skinUrl, String capeUrl, String model,
                     String serverName, String worldName, String customName) {
        this.dimension = dimension;
        this.startX = startX;
        this.startY = startY;
        this.startZ = startZ;
        this.timestamp = timestamp;
        this.frames = frames;
        this.ownerUuid = ownerUuid;
        this.ownerName = ownerName != null ? ownerName : "";
        this.skinUrl = skinUrl != null ? skinUrl : "";
        this.capeUrl = capeUrl != null ? capeUrl : "";
        this.model = model != null ? model : "classic";
        this.serverName = serverName != null ? serverName : "";
        this.worldName = worldName != null ? worldName : "";
        this.customName = customName != null ? customName : "";
    }

    public boolean hasOwner() { return ownerUuid != null; }
    public boolean hasCustomName() { return customName != null && !customName.isBlank(); }
    public String displayName() { return hasCustomName() ? customName : ""; }
    public boolean hasFrozenSkin() { return ownerUuid != null && skinUrl != null && !skinUrl.isEmpty(); }
    public boolean isSlim() { return "slim".equalsIgnoreCase(model); }
    public static CompoundTag write(GhostClip clip, HolderLookup.Provider provider) {
        CompoundTag root = new CompoundTag();
        root.putString("dimension", clip.dimension());
        root.putDouble("startX", clip.startX());
        root.putDouble("startY", clip.startY());
        root.putDouble("startZ", clip.startZ());
        root.putLong("timestamp", clip.timestamp());
        // --- Frozen owner, written once per clip (not per frame) ---
        if (clip.ownerUuid() != null) root.putString("ownerUuid", clip.ownerUuid().toString());
        root.putString("ownerName", clip.ownerName() != null ? clip.ownerName() : "");
        root.putString("skinUrl", clip.skinUrl() != null ? clip.skinUrl() : "");
        root.putString("capeUrl", clip.capeUrl() != null ? clip.capeUrl() : "");
        root.putString("ownerModel", clip.model() != null ? clip.model() : "classic");
        // --- Server / world, display names only ---
        // NEVER store IP: no ServerData.ip, no port, no remote address. Only the friendly names.
        // Old clips have no keys -> read() falls back to "" (see below).
        root.putString("serverName", clip.serverName() != null ? clip.serverName() : "");
        root.putString("worldName", clip.worldName() != null ? clip.worldName() : "");
        root.putString("customName", clip.customName() != null ? clip.customName() : "");
        ListTag list = new ListTag();
        GhostFrame prev = null;
        for (GhostFrame f : clip.frames()) {
            list.add(writeFrame(f, prev, provider));
            prev = f;
        }
        root.put("frames", list);
        return root;
    }

    // Item optimisation: only write an item slot if it changed vs prev frame.
    // Most ticks items don't change, so this keeps files ~60-90KB per 30s clip
    // instead of ~200KB. Empty stacks are cheap anyway.
    private static CompoundTag writeFrame(GhostFrame f, GhostFrame prev, HolderLookup.Provider provider) {
        CompoundTag t = new CompoundTag();
        t.putDouble("x", f.x());
        t.putDouble("y", f.y());
        t.putDouble("z", f.z());
        t.putFloat("yaw", f.yaw());
        t.putFloat("pitch", f.pitch());
        t.putFloat("headYaw", f.headYaw());
        t.putBoolean("crouching", f.crouching());
        t.putBoolean("sprinting", f.sprinting());
        t.putBoolean("swimming", f.swimming());
        t.putBoolean("crawling", f.crawling());
        t.putBoolean("riding", f.riding());
        t.putBoolean("fallFlying", f.fallFlying());
        t.putBoolean("onGround", f.onGround());
        // swingingArm: -1 = null, 0 = MAIN_HAND, 1 = OFF_HAND
        t.putInt("swingingArm", f.swingingArm() == null ? -1 : f.swingingArm().ordinal());
        t.putInt("swingTime", f.swingTime());
        t.putFloat("limbSwing", f.limbSwing());
        t.putFloat("limbSwingAmount", f.limbSwingAmount());
        t.putInt("fallFlyingTicks", f.fallFlyingTicks());
        t.putBoolean("usingItem", f.usingItem());
        t.putBoolean("hasArmPose", f.hasArmPose());
        t.putFloat("armLX", f.armLX());
        t.putFloat("armLY", f.armLY());
        t.putFloat("armLZ", f.armLZ());
        t.putFloat("armRX", f.armRX());
        t.putFloat("armRY", f.armRY());
        t.putFloat("armRZ", f.armRZ());
        t.putInt("usedHand", f.usedHand() == null ? -1 : f.usedHand().ordinal());
        t.putInt("useTicks", f.useTicks());
        t.putDouble("velX", f.velX());
        t.putDouble("velY", f.velY());
        t.putDouble("velZ", f.velZ());
        // Items - only if changed
        // FIX: ItemStack.save() throws "Cannot encode empty ItemStack" on EMPTY.
        // Write an empty CompoundTag for empty stacks so the whole clip doesn't fail.
        // Read treats present-but-empty as EMPTY, missing key as unchanged - so we must write the key.
        if (prev == null || !ItemStack.matches(prev.mainHand(), f.mainHand())) {
            t.put("mainHand", saveItem(f.mainHand(), provider));
        }
        if (prev == null || !ItemStack.matches(prev.offHand(), f.offHand())) {
            t.put("offHand", saveItem(f.offHand(), provider));
        }
        if (prev == null || !ItemStack.matches(prev.helmet(), f.helmet())) {
            t.put("helmet", saveItem(f.helmet(), provider));
        }
        if (prev == null || !ItemStack.matches(prev.chestplate(), f.chestplate())) {
            t.put("chestplate", saveItem(f.chestplate(), provider));
        }
        if (prev == null || !ItemStack.matches(prev.leggings(), f.leggings())) {
            t.put("leggings", saveItem(f.leggings(), provider));
        }
        if (prev == null || !ItemStack.matches(prev.useItem(), f.useItem())) {
            t.put("useItem", saveItem(f.useItem(), provider));
        }
        if (prev == null || !ItemStack.matches(prev.boots(), f.boots())) {
            t.put("boots", saveItem(f.boots(), provider));
        }
        return t;
    }

    public static GhostClip read(CompoundTag root, HolderLookup.Provider provider) {
        String dim = root.getString("dimension");
        double sx = root.getDouble("startX");
        double sy = root.getDouble("startY");
        double sz = root.getDouble("startZ");
        long ts = root.getLong("timestamp");
        // --- Owner: missing keys = legacy clip (before owner), ownerUuid stays null -> watcher fallback ---
        UUID ownerUuid = null;
        if (root.contains("ownerUuid")) {
            try {
                String s = root.getString("ownerUuid");
                if (!s.isEmpty()) ownerUuid = UUID.fromString(s);
            } catch (Exception ignored) {}
        }
        String ownerName = root.contains("ownerName") ? root.getString("ownerName") : "";
        String skinUrl = root.contains("skinUrl") ? root.getString("skinUrl") : "";
        String capeUrl = root.contains("capeUrl") ? root.getString("capeUrl") : "";
        String ownerModel = root.contains("ownerModel") ? root.getString("ownerModel") : "classic";
        // --- Server / world: missing keys = old clip, before this feature -> "" ---
        String serverName = root.contains("serverName") ? root.getString("serverName") : "";
        String worldName = root.contains("worldName") ? root.getString("worldName") : "";
        String customName = root.contains("customName") ? root.getString("customName") : "";
        List<GhostFrame> frames = new ArrayList<>();
        ListTag list = root.getList("frames", Tag.TAG_COMPOUND);
        GhostFrame prev = null;
        for (int i = 0; i < list.size(); i++) {
            GhostFrame f = readFrame(list.getCompound(i), prev, provider);
            frames.add(f);
            prev = f;
        }
        return new GhostClip(dim, sx, sy, sz, ts, frames, ownerUuid, ownerName, skinUrl, capeUrl, ownerModel, serverName, worldName, customName);
    }

    private static GhostFrame readFrame(CompoundTag t, GhostFrame prev, HolderLookup.Provider provider) {
        InteractionHand hand = null;
        int handOrd = t.getInt("swingingArm");
        if (handOrd == 0) hand = InteractionHand.MAIN_HAND;
        else if (handOrd == 1) hand = InteractionHand.OFF_HAND;
        // Items: if tag missing, reuse prev (unchanged). If first frame missing, EMPTY.
        ItemStack mainHand = readItem(t, "mainHand", prev == null ? null : prev.mainHand(), provider);
        ItemStack offHand = readItem(t, "offHand", prev == null ? null : prev.offHand(), provider);
        ItemStack helmet = readItem(t, "helmet", prev == null ? null : prev.helmet(), provider);
        ItemStack chest = readItem(t, "chestplate", prev == null ? null : prev.chestplate(), provider);
        ItemStack legs = readItem(t, "leggings", prev == null ? null : prev.leggings(), provider);
        ItemStack boots = readItem(t, "boots", prev == null ? null : prev.boots(), provider);
        // Old clips have no using keys - default to not-using, so they still play
        boolean usingItem = t.contains("usingItem") ? t.getBoolean("usingItem") : false;
        InteractionHand usedHand = null;
        int usedOrd = t.contains("usedHand") ? t.getInt("usedHand") : -1;
        if (usedOrd == 0) usedHand = InteractionHand.MAIN_HAND;
        else if (usedOrd == 1) usedHand = InteractionHand.OFF_HAND;
        int useTicks = t.contains("useTicks") ? t.getInt("useTicks") : 0;
        ItemStack useItem = readItem(t, "useItem", prev == null ? null : prev.useItem(), provider);
        boolean hasArmPose = t.contains("hasArmPose") ? t.getBoolean("hasArmPose") : false;
        float armLX = t.contains("armLX") ? t.getFloat("armLX") : 0.0F;
        float armLY = t.contains("armLY") ? t.getFloat("armLY") : 0.0F;
        float armLZ = t.contains("armLZ") ? t.getFloat("armLZ") : 0.0F;
        float armRX = t.contains("armRX") ? t.getFloat("armRX") : 0.0F;
        float armRY = t.contains("armRY") ? t.getFloat("armRY") : 0.0F;
        float armRZ = t.contains("armRZ") ? t.getFloat("armRZ") : 0.0F;
        return new GhostFrame(
                t.getDouble("x"), t.getDouble("y"), t.getDouble("z"),
                t.getFloat("yaw"), t.getFloat("pitch"), t.getFloat("headYaw"),
                t.getBoolean("crouching"), t.getBoolean("sprinting"), t.getBoolean("swimming"),
                t.getBoolean("crawling"), t.getBoolean("riding"), t.getBoolean("fallFlying"), t.getBoolean("onGround"),
                hand, t.getInt("swingTime"),
                t.getFloat("limbSwing"), t.getFloat("limbSwingAmount"),
                mainHand, offHand, helmet, chest, legs, boots,
                t.getInt("fallFlyingTicks"),
                t.getDouble("velX"), t.getDouble("velY"), t.getDouble("velZ"),
                usingItem, usedHand, useTicks, useItem,
                hasArmPose, armLX, armLY, armLZ, armRX, armRY, armRZ
        );
    }

    private static CompoundTag saveItem(ItemStack stack, HolderLookup.Provider provider) {
        if (stack.isEmpty()) return new CompoundTag();
        return (CompoundTag) stack.save(provider);
    }

    private static ItemStack readItem(CompoundTag t, String key, ItemStack prev, HolderLookup.Provider provider) {
        if (!t.contains(key)) {
            return prev == null ? ItemStack.EMPTY : prev.copy();
        }
        CompoundTag tag = t.getCompound(key);
        if (tag.isEmpty()) return ItemStack.EMPTY; // empty tag = was EMPTY
        var opt = ItemStack.parse(provider, tag);
        return opt.orElse(ItemStack.EMPTY);
    }
}


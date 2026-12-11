package com.reg_the_galah.ghostrecorder.client;

import com.reg_the_galah.ghostrecorder.GhostClip;
import com.reg_the_galah.ghostrecorder.GhostClipStorage;
import com.reg_the_galah.ghostrecorder.GhostConfig;
import com.reg_the_galah.ghostrecorder.GhostEntity;
import com.reg_the_galah.ghostrecorder.GhostFrame;
import com.reg_the_galah.ghostrecorder.GhostRecorderMod;
import com.reg_the_galah.ghostrecorder.ModEntities;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.phys.Vec3;
import net.minecraft.core.particles.ParticleTypes;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import org.lwjgl.glfw.GLFW;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.model.geom.builders.CubeDeformation;
import net.minecraft.client.model.geom.builders.LayerDefinition;
import net.minecraft.util.Mth;
import java.util.ArrayList;
import java.util.List;

public class ClientHandler {
    public static final KeyMapping REC = new KeyMapping("key.ghostrecorder.record", GLFW.GLFW_KEY_R, "key.categories.ghost");
    public static final KeyMapping PLAY = new KeyMapping("key.ghostrecorder.play", GLFW.GLFW_KEY_G, "key.categories.ghost");
    public static final KeyMapping CONFIG = new KeyMapping("key.ghostrecorder.config", GLFW.GLFW_KEY_K, "key.categories.ghost"); // K = open GUI config
    public static final KeyMapping MANUAL_GUI = new KeyMapping("key.ghostrecorder.manual", GLFW.GLFW_KEY_M, "key.categories.ghost"); // M = manual clips GUI

    // MANUAL RECORDING - now a real feature, not debug.
    // R = start / stop, G = play last manual at original location, M = manual clips GUI.
    // Manual saves to ghostrecorder/manual_clips/ (separate from auto), never auto-pruned.
    // No duration cap - runs until R / death / logout / dimension change.
    // Owner + server captured at RECORD START (same exit-save fix as auto), not at save time.
    static List<GhostFrame> recording = new ArrayList<>();
    static List<GhostFrame> lastRecording = new ArrayList<>();
    static boolean isRecording = false;
    static String manualDim = null;
    static String manualServerName = "";
    static String manualWorldName = "";
    static GhostSkinManager.Owner manualOwner = null;
    static long manualStartTime = 0;
    static java.nio.file.Path lastManualFile = null; // last manual file saved to disk, for G quick-play
    static GhostClip lastManualClip = null; // in-memory copy of last manual, for G without disk reload

    // Dark Souls auto system
    static List<GhostFrame> autoBuffer = new ArrayList<>();
    static String autoDim = null;
    // Mode and countdown belong to the current automatic recording session.
    private static GhostConfig.CaptureMode autoCaptureMode = null;
    private static int randomWaitTicks = 0;
    // EXIT-SAVE FIX: server / world captured at RECORD START, not at SAVE time.
    // finalizeAutoClip() can run on logout, after mc.level / getCurrentServer() are already null.
    // If we captured there, exit-save clips got "" and lost their -LAN / -Singleplayer suffix.
    // So we capture once when the buffer starts (see onTick below) and reuse it in finalize.
    // Privacy: serverName is display name only (Singleplayer / LAN / world_1), NEVER IP.
    // worldName stays "" for now - user keeps singleplayer as "Singleplayer" for privacy.
    static String autoServerName = "";
    static String autoWorldName = "";
    static List<GhostClip> clipPool = new ArrayList<>(); // in-memory newest clips, disk keeps all if unlimited
    static boolean clipsLoaded = false;
    static long lastPoolRefreshTick = 0;
    static long tickCounter = 0;
    static List<GhostPlayback> activeGhosts = new ArrayList<>();
    // Record-time PlayerModel: runs the SAME vanilla setupAnim the renderer uses, but on the REAL player
    // (who ticks, so isUsingItem / getTicksUsingItem / Quick Charge are correct). We read its arm rotations
    // and store them, so the ghost replays the exact vanilla pose instead of guessing it.
    private static PlayerModel<LocalPlayer> recordModel = null;
    private static PlayerModel<LocalPlayer> getRecordModel() {
        if (recordModel == null) {
            try {
                var root = LayerDefinition.create(PlayerModel.createMesh(CubeDeformation.NONE, false), 64, 64).bakeRoot();
                recordModel = new PlayerModel<>(root, false);
            } catch (Exception ex) {
                System.out.println("[Ghost] Record model failed: " + ex.getMessage());
            }
        }
        return recordModel;
    }
    static int spawnTimer = 0;

    static class GhostPlayback {
        GhostEntity ghost;
        List<GhostFrame> frames;
        int playTick = 0;
        // Ash pre/post: ghost invisible, only ash. 40 ticks = 2s ash, model fade stays 100 ticks = 5s.
        int preTicks = 60; // 3s ash BEFORE fade in - ghost at frame 0, ash only, then clip starts. Was 0.
        int postTicks = 0;
        boolean inPost = false;
        GhostPlayback(GhostEntity g, List<GhostFrame> f) { ghost = g; frames = f; }
    }

    public static void registerKeys(RegisterKeyMappingsEvent e) {
        System.out.println("[Ghost Particle Debug] Diagnostic build loaded: " + ClientHandler.class.getResource("ClientHandler.class"));
        e.register(REC);
        e.register(PLAY);
        e.register(CONFIG);
        e.register(MANUAL_GUI);
    }

    public static void registerRenderers(EntityRenderersEvent.RegisterRenderers e) {
        e.registerEntityRenderer(ModEntities.GHOST.get(), GhostRenderer::new);
    }

    private static void msg(String s) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) {
            mc.player.displayClientMessage(Component.literal("[Ghost] " + s), false);
        }
        System.out.println("[Ghost] " + s);
    }

    // Single place to build a GhostFrame - used by manual + auto, so they stay 1:1
    private static GhostFrame createFrame(LocalPlayer p) {
        var vel = p.getDeltaMovement();
        boolean isSwimPose = p.getPose() == Pose.SWIMMING;
        boolean isCrawling = (isSwimPose && !p.isInWater())
                || (p.getPose() == Pose.CROUCHING && p.getBbHeight() < 1.0F && !p.isInWater());
        boolean isRiding = p.isPassenger() || p.getVehicle() != null;
        float bodyYaw = p.yBodyRot;
        var vehicle = p.getVehicle();
        if (isRiding && vehicle != null) {
            if (vehicle instanceof net.minecraft.world.entity.LivingEntity le) {
                bodyYaw = le.yBodyRot;
            } else {
                bodyYaw = vehicle.getYRot();
            }
        }
        // RECORDED ARM POSE: run vanilla PlayerModel on the REAL player this tick, read its arms.
        // This captures bow draw easing, crossbow pull-back -> hold, shield, eating, etc. exactly,
        // including Quick Charge duration (25-5*level) which renderer hard-coded as 25 before.
        boolean hasArmPose = false;
        float armLX = 0, armLY = 0, armLZ = 0, armRX = 0, armRY = 0, armRZ = 0;
        try {
            var rm = getRecordModel();
            if (rm != null) {
                float limbSwing = p.walkAnimation.position();
                float limbAmt = p.walkAnimation.speed();
                float netHeadYaw = Mth.wrapDegrees(p.yHeadRot - bodyYaw);
                rm.attackTime = p.attackAnim;
                rm.swimAmount = p.getSwimAmount(0.0F);
                rm.crouching = p.isCrouching();
                rm.riding = p.isPassenger();
                rm.young = false;
                rm.prepareMobModel(p, limbSwing, limbAmt, 0.0F);
                rm.setupAnim(p, limbSwing, limbAmt, (float)p.tickCount, netHeadYaw, p.getXRot());
                armLX = rm.leftArm.xRot; armLY = rm.leftArm.yRot; armLZ = rm.leftArm.zRot;
                armRX = rm.rightArm.xRot; armRY = rm.rightArm.yRot; armRZ = rm.rightArm.zRot;
                hasArmPose = true;
            }
        } catch (Exception ex) {
            // If record model fails, fall back to no arm pose - renderer uses vanilla + direct bow pose
            hasArmPose = false;
        }
        // Using: capture sustained use - vanilla guesses it from ticking, ghost never ticks
        boolean using = p.isUsingItem();
        net.minecraft.world.InteractionHand usedH = using ? p.getUsedItemHand() : null;
        int useT = using ? p.getUseItemRemainingTicks() : 0;
        net.minecraft.world.item.ItemStack useIt = using ? p.getUseItem().copy() : net.minecraft.world.item.ItemStack.EMPTY;
        return new GhostFrame(
                p.getX(), p.getY(), p.getZ(),
                bodyYaw, p.getXRot(), p.yHeadRot,
                p.isCrouching(), p.isSprinting(), isSwimPose, isCrawling, isRiding, p.isFallFlying(), p.onGround(),
                p.swinging ? p.swingingArm : null,
                p.swingTime,
                p.walkAnimation.position(), p.walkAnimation.speed(),
                p.getMainHandItem().copy(), p.getOffhandItem().copy(),
                p.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.HEAD).copy(),
                p.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.CHEST).copy(),
                p.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.LEGS).copy(),
                p.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.FEET).copy(),
                p.getFallFlyingTicks(),
                vel.x, vel.y, vel.z,
                using, usedH, useT, useIt,
                hasArmPose, armLX, armLY, armLZ, armRX, armRY, armRZ
        );
    }

    private static boolean isClipInteresting(List<GhostFrame> frames) {
        if (frames.size() < 20) return false; // <1s, ignore
        var first = frames.get(0);
        var last = frames.get(frames.size() - 1);
        double dx = last.x() - first.x();
        double dy = last.y() - first.y();
        double dz = last.z() - first.z();
        double dist = Math.sqrt(dx*dx + dy*dy + dz*dz);
        if (dist > 2.0) return true;
        for (var f : frames) {
            if (f.swingingArm() != null) return true;
            if (f.usingItem()) return true;
            if (f.riding() || f.fallFlying() || f.swimming() || f.crawling()) return true;
        }
        return false; // AFK standing, skip - don't fill pool with statues
    }

    // --- Server / World capture - display names only, NEVER IP ---
    // ServerData has TWO fields: .name (friendly name in server list) and .ip (address).
    // We ONLY read .name. We NEVER read .ip, never call getRemoteAddress(), never store port.
    // Why: clips are shared by copying files. An IP in a clip would leak to anyone you share with,
    // and Minecraft players will exploit it. A friendly name is enough to tell clips apart.
    private static String captureServerName(Minecraft mc) {
        try {
            var server = mc.getCurrentServer();
            if (server != null && server.name != null && !server.name.isBlank()) {
                return server.name;
            }
        } catch (Exception ignored) {}
        // Singleplayer: no ServerData, integrated server. Fallback to a friendly label.
        // NEVER fall back to an address - there is no address to fall back to here.
        try {
            if (mc.isSingleplayer()) return "Singleplayer";
        } catch (Exception ignored) {}
        return "";
    }

    private static String captureWorldName(Minecraft mc) {
        // ClientLevelData has NO getLevelName() in 1.21.1 - that was the build failure.
        // The client never receives the world's folder / level-name from a dedicated server.
        // For singleplayer, the save folder name IS the world name, from the integrated server.
        // For multiplayer / LAN, leave blank - serverName already tells you which server it was,
        // and dimension is stored separately. Never fall back to an address.
        try {
            if (mc.isSingleplayer() && mc.getSingleplayerServer() != null) {
                var path = mc.getSingleplayerServer().getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT);
                if (path != null && path.getFileName() != null) {
                    String n = path.getFileName().toString();
                    if (n != null && !n.isBlank()) return n;
                }
            }
        } catch (Exception ignored) {}
        return "";
    }

    private static void scheduleRandomCapture() {
        int a = GhostConfig.RANDOM_MIN_GAP_SECONDS.get();
        int b = GhostConfig.RANDOM_MAX_GAP_SECONDS.get();
        int min = Math.min(a, b);
        int max = Math.max(a, b);
        int seconds = java.util.concurrent.ThreadLocalRandom.current().nextInt(min, max + 1);
        randomWaitTicks = seconds * 20;
        System.out.println("[Ghost] Random capture: next recording in " + seconds + "s");
    }

    private static void resetAutoCapture() {
        autoBuffer.clear();
        autoDim = null;
        autoCaptureMode = null;
        randomWaitTicks = 0;
        autoServerName = "";
        autoWorldName = "";
    }

    private static void tickAutoCapture(Minecraft mc, LocalPlayer p) {
        if (!GhostConfig.AUTO_RECORD.get()) {
            if (autoCaptureMode != null || !autoBuffer.isEmpty()) resetAutoCapture();
            return;
        }

        var mode = GhostConfig.CAPTURE_MODE.get();
        String curDim = p.level().dimension().location().toString();
        if (autoCaptureMode != mode) {
            // Do not mix frames or filtering rules from two capture modes.
            resetAutoCapture();
            autoCaptureMode = mode;
            autoDim = curDim;
            if (mode == GhostConfig.CaptureMode.RANDOM) scheduleRandomCapture();
        } else if (!curDim.equals(autoDim)) {
            // Preserve Dynamic's existing dimension-change behaviour. Random saves a
            // partial recording only if at least five seconds were captured.
            finalizeAutoClip(mc, mode == GhostConfig.CaptureMode.RANDOM);
            autoDim = curDim;
            if (mode == GhostConfig.CaptureMode.RANDOM) scheduleRandomCapture();
        }

        if (mode == GhostConfig.CaptureMode.RANDOM && randomWaitTicks > 0) {
            randomWaitTicks--;
            return;
        }

        if (autoBuffer.isEmpty()) {
            // Capture context at the actual start, not when a random wait begins.
            autoServerName = captureServerName(mc);
            autoWorldName = captureWorldName(mc);
            if (mode == GhostConfig.CaptureMode.RANDOM) {
                System.out.println("[Ghost] Random capture: recording started");
            }
        }
        autoBuffer.add(createFrame(p));
        int target = GhostConfig.CLIP_DURATION_SECONDS.get() * 20;
        if (autoBuffer.size() >= target) {
            finalizeAutoClip(mc);
            if (mode == GhostConfig.CaptureMode.RANDOM) scheduleRandomCapture();
        }
    }

    private static void finalizeAutoClip(Minecraft mc) {
        finalizeAutoClip(mc, false);
    }

    private static void finalizeAutoClip(Minecraft mc, boolean forceSavePartial) {
        if (autoBuffer.isEmpty() || autoDim == null) {
            autoBuffer.clear();
            return;
        }
        List<GhostFrame> copy = new ArrayList<>(autoBuffer);
        autoBuffer.clear();
        // Dynamic filters idle clips; Random deliberately saves idle clips too.
        // Use the mode of the recording, not a setting that may have changed since it began.
        if (!forceSavePartial && autoCaptureMode != GhostConfig.CaptureMode.RANDOM
                && !isClipInteresting(copy)) return;
        if (forceSavePartial && copy.size() < 100) return; // <5s = not worth saving
        var first = copy.get(0);
        // FROZEN OWNER - capture recorder identity at save time (Trackmania-style).
        // mc.player is the recorder here (client-side recording). If null (logout edge), legacy clip with no owner.
        GhostSkinManager.Owner owner = null;
        try {
            if (mc.player != null) owner = GhostSkinManager.capture(mc.player);
        } catch (Exception ignored) {}
        // Server / World - use STORED values captured at record start.
        // Do NOT re-capture here: on logout mc.getCurrentServer() is already null,
        // so fresh capture would return "" and the exit-save clip would lose its suffix.
        // Fallback to fresh capture only if stored is empty (e.g. buffer started before this fix).
        String serverName = (autoServerName != null && !autoServerName.isEmpty()) ? autoServerName : captureServerName(mc);
        String worldName = (autoWorldName != null && !autoWorldName.isEmpty()) ? autoWorldName : captureWorldName(mc);
        GhostClip clip;
        if (owner != null && owner.uuid() != null) {
            clip = new GhostClip(autoDim, first.x(), first.y(), first.z(), System.currentTimeMillis(), copy,
                    owner.uuid(), owner.name(), owner.skinUrl(), owner.capeUrl(), owner.model(),
                    serverName, worldName, "");
        } else {
            clip = new GhostClip(autoDim, first.x(), first.y(), first.z(), System.currentTimeMillis(), copy,
                    null, "", "", "", "classic", serverName, worldName, "");
        }
        // Save to disk
        try {
            var provider = mc.level.registryAccess();
            GhostClipStorage.save(clip, provider);
            System.out.println("[Ghost] Saved clip: " + clip.timestamp() + " frames=" + copy.size() + " to " + GhostClipStorage.clipsDir().toAbsolutePath());
            GhostClipStorage.pruneIfNeeded(GhostConfig.MAX_SAVED_CLIPS.get() > 1000, GhostConfig.MAX_SAVED_CLIPS.get());
        } catch (Exception ex) {
            System.out.println("[Ghost] Auto save failed: " + ex.getMessage());
        }
        // Add to in-memory pool, cap to 200 to avoid OOM even if disk is unlimited.
        // Evict a RANDOM entry (not oldest) so the pool stays a random sample across all time,
        // otherwise after a year the pool would always be just the newest 200 and you'd never see a year-old clip.
        // Never evict a clip that is currently playing.
        clipPool.add(clip);
        if (clipPool.size() > 200) {
            var playingFrames = new java.util.HashSet<>();
            for (var g : activeGhosts) playingFrames.add(g.frames);
            var evictable = new ArrayList<Integer>();
            for (int i = 0; i < clipPool.size() - 1; i++) { // don't evict the just-added clip (last)
                if (!playingFrames.contains(clipPool.get(i).frames())) evictable.add(i);
            }
            if (!evictable.isEmpty()) {
                int idx = evictable.get((int)(Math.random() * evictable.size()));
                clipPool.remove(idx);
            } else {
                clipPool.remove(0);
            }
        }
    }


    // ---------- MANUAL RECORDING ----------

    private static void startManualRecording(Minecraft mc, LocalPlayer p) {
        if (isRecording) return;
        recording.clear();
        manualDim = p.level().dimension().location().toString();
        manualServerName = captureServerName(mc);
        manualWorldName = captureWorldName(mc);
        manualStartTime = System.currentTimeMillis();
        try { manualOwner = GhostSkinManager.capture(p); } catch (Exception ignored) { manualOwner = null; }
        isRecording = true;
        msg("Recording STARTED");
        System.out.println("[Ghost] Manual START dim=" + manualDim + " server=" + manualServerName);
    }

    private static void stopManualRecording(Minecraft mc, String reason) {
        if (!isRecording) return;
        isRecording = false;
        finalizeManualClip(mc, false, reason);
    }

    // forceSavePartial = logout / death path: save if >5s even if boring
    private static void finalizeManualClip(Minecraft mc, boolean forceSavePartial, String reason) {
        if (recording.isEmpty() || manualDim == null) {
            recording.clear();
            return;
        }
        List<GhostFrame> copy = new ArrayList<>(recording);
        recording.clear();
        String dimAtSave = manualDim;
        String serverAtSave = manualServerName;
        String worldAtSave = manualWorldName;
        GhostSkinManager.Owner ownerAtSave = manualOwner;
        // Clear manual context now so next R starts fresh, even if save fails
        manualDim = null;
        manualServerName = "";
        manualWorldName = "";
        manualOwner = null;
        // Manual clips are intentional - do NOT filter by isClipInteresting(). Even a short / still clip is saved if user pressed R.
        // Only filter is: too short to be useful. Normal stop: need >= 1s (20 frames). Logout/death: need >= 5s (100 frames).
        if (!forceSavePartial && copy.size() < 20) {
            msg("Clip too short - not saved (" + copy.size() + " frames)");
            return;
        }
        if (forceSavePartial && copy.size() < 100) {
            msg("Clip too short on " + reason + " - not saved");
            return;
        }
        var first = copy.get(0);
        // Owner: use frozen owner from RECORD START, not PLAY time. If null (edge), fall back to current player at save.
        if (ownerAtSave == null) {
            try { if (mc.player != null) ownerAtSave = GhostSkinManager.capture(mc.player); } catch (Exception ignored) {}
        }
        GhostClip clip;
        long ts = manualStartTime > 0 ? manualStartTime : System.currentTimeMillis();
        // Timestamp = start time, so filename sorts by when recording started, not when it ended
        if (ownerAtSave != null && ownerAtSave.uuid() != null) {
            clip = new GhostClip(dimAtSave, first.x(), first.y(), first.z(), ts, copy,
                    ownerAtSave.uuid(), ownerAtSave.name(), ownerAtSave.skinUrl(), ownerAtSave.capeUrl(), ownerAtSave.model(),
                    serverAtSave, worldAtSave, "");
        } else {
            clip = new GhostClip(dimAtSave, first.x(), first.y(), first.z(), ts, copy,
                    null, "", "", "", "classic", serverAtSave, worldAtSave, "");
        }
        manualStartTime = 0;
        lastRecording = new ArrayList<>(copy);
        lastManualClip = clip;
        // Save to manual folder - needs registryAccess, which is null on logout if level already gone.
        // On logout we call finalizeManual BEFORE level is cleared (see onLogout), so mc.level is still valid there.
        // If mc.level is null here (death edge is fine, logout edge handled), we cannot save - keep in memory for G.
        try {
            if (mc.level != null) {
                var provider = mc.level.registryAccess();
                GhostClipStorage.saveManual(clip, provider);
                // Find the file we just wrote - newest manual file with this timestamp
                var files = GhostClipStorage.listManualFiles();
                if (!files.isEmpty()) lastManualFile = files.get(0); // listManualFiles is newest-first
                double secs = copy.size() / 20.0;
// Hide "R pressed" - user just pressed R, they know. Keep real reasons like "logout" / "died" / "dimension changed".
                String reasonSuffix = (reason != null && !reason.isBlank() && !reason.equals("R pressed")) ? " - " + reason : "";
                msg("Recording SAVED - " + copy.size() + " frames (" + String.format("%.1f", secs) + "s)" + reasonSuffix + " - Press M for clips");
            } else {
                msg("Recording saved in memory only (level gone) - " + copy.size() + " frames");
            }
        } catch (Exception ex) {
            System.out.println("[Ghost] Manual save failed: " + ex.getMessage());
            msg("Recording save failed - press G to play");
        }
    }

    // Play at ORIGINAL LOCATION - user asked for this. No radius check, no cooldown, no dimension remap.
    // If you are in a different dimension, we still spawn at original location but only if dimensions match - otherwise warn.
    // If you are far away, ghost still spawns at original location (you may need to go there to see it).
    public static void playManualClipAtOriginalLocation(Minecraft mc, GhostClip clip) {
        if (mc.level == null || mc.player == null || clip == null || clip.frames().isEmpty()) return;
        String curDim = mc.player.level().dimension().location().toString();
        if (!clip.dimension().equals(curDim)) {
            msg("Recorded clip is in " + clip.dimension() + ", you are in " + curDim + " - go to that dimension to see it");
            return;
        }
        // Don't spawn same clip twice
        for (var g : activeGhosts) {
            if (g.frames == clip.frames()) { msg("That clip is already playing"); return; }
        }
        var ghost = new GhostEntity(ModEntities.GHOST.get(), mc.level);
        ghost.setOwner(clip);
        var first = clip.frames().get(0);
        ghost.setPos(first.x(), first.y(), first.z());
        activeGhosts.add(new GhostPlayback(ghost, new ArrayList<>(clip.frames())));
        msg("Playing clip at original location - " + clip.frames().size() + " frames");
    }

    // G quick-play: last manual clip (in-memory if available, else reload from disk file)
    private static void playLastManual(Minecraft mc) {
        if (lastManualClip != null && !lastManualClip.frames().isEmpty()) {
            playManualClipAtOriginalLocation(mc, lastManualClip);
            return;
        }
        if (lastRecording != null && !lastRecording.isEmpty()) {
            // Legacy in-memory fallback (before save)
            var ghost = new GhostEntity(ModEntities.GHOST.get(), mc.level);
            try {
                if (manualOwner != null && manualOwner.uuid() != null) ghost.setOwner(manualOwner.uuid(), manualOwner.name(), manualOwner.skinUrl(), manualOwner.capeUrl(), manualOwner.model());
                else if (mc.player != null) {
                    var o = GhostSkinManager.capture(mc.player);
                    if (o != null && o.uuid() != null) ghost.setOwner(o.uuid(), o.name(), o.skinUrl(), o.capeUrl(), o.model());
                }
            } catch (Exception ignored) {}
            var first = lastRecording.get(0);
            ghost.setPos(first.x(), first.y(), first.z());
            activeGhosts.add(new GhostPlayback(ghost, new ArrayList<>(lastRecording)));
            msg("Playing last recording (in memory)");
            return;
        }
        // Try disk: newest manual file
        try {
            var files = GhostClipStorage.listManualFiles();
            if (files.isEmpty()) { msg("No recordings yet - R to record"); return; }
            var provider = mc.level.registryAccess();
            var clip = GhostClipStorage.load(files.get(0), provider);
            if (clip == null) { msg("Failed to load clip"); return; }
            lastManualClip = clip;
            lastManualFile = files.get(0);
            playManualClipAtOriginalLocation(mc, clip);
        } catch (Exception ex) {
            msg("Failed to play recording: " + ex.getMessage());
        }
    }

    // Called by GUI: load a manual file from disk and play at original location
    public static void playManualFile(Minecraft mc, java.nio.file.Path file) {
        try {
            var provider = mc.level.registryAccess();
            var clip = GhostClipStorage.load(file, provider);
            if (clip == null) { msg("Failed to load clip"); return; }
            lastManualClip = clip;
            lastManualFile = file;
            playManualClipAtOriginalLocation(mc, clip);
        } catch (Exception ex) {
            msg("Play failed: " + ex.getMessage());
        }
    }

    public static boolean isManualRecording() { return isRecording; }

    private static void loadClipPool(Minecraft mc) {
        if (clipsLoaded) return;
        clipsLoaded = true;
        // DIAGNOSTIC: tell the player exactly where clips live in THIS launch.
        // IntelliJ runClient = <project>/run/ghostrecorder/clips
        // Production = <launcher instance>/minecraft/ghostrecorder/clips  (NOT always %appdata%/.minecraft)
        // If you check .minecraft but your launcher uses its own instance folder, you will see nothing there
        // even though saves are working - this message shows the real folder.
        try {
            var dir = GhostClipStorage.clipsDir().toAbsolutePath();
            System.out.println("[Ghost] Clips folder: " + dir);
        } catch (Exception ignored) {}
        try {
            var provider = mc.level.registryAccess();
            var files = GhostClipStorage.listFiles();
            // SHUFFLE ACROSS ALL TIME: don't just load newest 200, otherwise after a year
            // you'd never see a clip from a year ago - it would sit on disk forever.
            // Shuffle all files, then load 200 random ones. Each join you get a different
            // random sample across your whole history. Periodic refresh (below) keeps shuffling
            // during a long session too.
            java.util.Collections.shuffle(files);
            int toLoad = Math.min(files.size(), 200);
            for (int i = 0; i < toLoad; i++) {
                var c = GhostClipStorage.load(files.get(i), provider);
                if (c != null) clipPool.add(c);
            }
            // Pool stays shuffled - no oldest-first sort, otherwise we'd re-bias to new.
            if (!clipPool.isEmpty()) System.out.println("[Ghost] Loaded " + clipPool.size() + " ghost clips from disk");
        } catch (Exception ex) {
            System.out.println("[Ghost] Load pool failed: " + ex.getMessage());
        }
    }

    // Periodic reshuffle: every 10 min, swap ~50 random pool entries for ~50 random disk files
    // not already in pool. This is what lets a year-old clip appear mid-session without rejoining.
    // Only runs if there are more files on disk than in pool, and never evicts a currently playing clip.
    private static void refreshPool(Minecraft mc) {
        try {
            var provider = mc.level.registryAccess();
            var files = GhostClipStorage.listFiles();
            if (files.size() <= clipPool.size()) return;
            java.util.Collections.shuffle(files);
            // Build set of timestamps already in pool for quick check
            var inPool = new java.util.HashSet<Long>();
            for (var c : clipPool) inPool.add(c.timestamp());
            var playingFrames = new java.util.HashSet<>();
            for (var g : activeGhosts) playingFrames.add(g.frames);
            int swapped = 0;
            for (var f : files) {
                if (swapped >= 50) break;
                // Don't try to parse timestamp from filename to skip - filename is now
                // second-resolution (18:09:11) while NBT timestamp is millis (18:09:11.722),
                // so filename ts would never equal inPool ts. Load and check the real NBT timestamp below.
                var c = GhostClipStorage.load(f, provider);
                if (c == null) continue;
                if (inPool.contains(c.timestamp())) continue;
                // Evict a random non-playing entry to make room, then add the new old clip
                var evictable = new ArrayList<Integer>();
                for (int i = 0; i < clipPool.size(); i++) {
                    if (!playingFrames.contains(clipPool.get(i).frames())) evictable.add(i);
                }
                if (evictable.isEmpty()) continue;
                int evictIdx = evictable.get((int)(Math.random() * evictable.size()));
                clipPool.remove(evictIdx);
                clipPool.add(c);
                inPool.add(c.timestamp());
                swapped++;
            }
            if (swapped > 0) System.out.println("[Ghost] Pool reshuffled - swapped in " + swapped + " random old clips from disk (pool now " + clipPool.size() + ", disk " + files.size() + ")");
        } catch (Exception ex) {
            System.out.println("[Ghost] Pool refresh failed: " + ex.getMessage());
        }
    }

    // Configurable particles on fade in/out - Dark Souls phantom materialise / dissolve.
    // Preserve the original 1 -> max ramp; a quantity of 0 disables emission entirely.
    private static GhostConfig.FadeParticle particleDebugLastType = null;
    private static int particleDebugLastCount = -1;
    private static boolean particleDebugErrorLogged = false;

    private static void spawnFadeParticles(Minecraft mc, GhostFrame frame, boolean fadeIn, float progress) {
        if (mc.level == null || frame == null) return;

        int maxCount = GhostConfig.PARTICLE_COUNT.get();
        var selectedType = GhostConfig.FADE_PARTICLE.get();
        if (selectedType != particleDebugLastType || maxCount != particleDebugLastCount) {
            System.out.println("[Ghost Particle Debug] Fade method called: type=" + selectedType
                    + ", quantity=" + maxCount + ", position=" + frame.x() + "," + frame.y() + "," + frame.z());
            particleDebugLastType = selectedType;
            particleDebugLastCount = maxCount;
            particleDebugErrorLogged = false;
        }
        if (maxCount <= 0) return;

        var particle = switch (selectedType) {
            case WHITE_ASH -> ParticleTypes.WHITE_ASH;
            case ASH -> ParticleTypes.ASH;
            case SOUL -> ParticleTypes.SOUL;
            case SOUL_FIRE_FLAME -> ParticleTypes.SOUL_FIRE_FLAME;
            case PORTAL -> ParticleTypes.PORTAL;
            case ENCHANT -> ParticleTypes.ENCHANT;
            case END_ROD -> ParticleTypes.END_ROD;
            case SMOKE -> ParticleTypes.SMOKE;
            case LARGE_SMOKE -> ParticleTypes.LARGE_SMOKE;
            case CLOUD -> ParticleTypes.CLOUD;
            case SNOWFLAKE -> ParticleTypes.SNOWFLAKE;
            case FLAME -> ParticleTypes.FLAME;
        };

        var random = mc.level.random;
        float clampedProgress = Math.max(0.0F, Math.min(1.0F, progress));
        int count = 1 + Math.round((maxCount - 1) * clampedProgress);

        for (int i = 0; i < count; i++) {
            double px = frame.x() + (random.nextDouble() - 0.5) * 0.6;
            double py = frame.y() + random.nextDouble() * 1.8;
            double pz = frame.z() + (random.nextDouble() - 0.5) * 0.6;
            double vx = (random.nextDouble() - 0.5) * 0.03;
            double vy = fadeIn ? 0.06 + random.nextDouble() * 0.04 : 0.08 + random.nextDouble() * 0.05;
            double vz = (random.nextDouble() - 0.5) * 0.03;
            try {
                mc.level.addParticle(particle, px, py, pz, vx, vy, vz);
            } catch (Exception ex) {
                if (!particleDebugErrorLogged) {
                    particleDebugErrorLogged = true;
                    System.out.println("[Ghost Particle Debug] Particle spawn failed: " + ex);
                    ex.printStackTrace();
                }
            }
        }
    }

    private static void trySpawnGhosts(Minecraft mc, LocalPlayer p) {
        // Pool cap is 200 (see loadClipPool) - 200 now means "all loaded clips", not unlimited.
        // Old code: maxRaw > 50 ? MAX_VALUE (51 = Unlimited) - misleading, pool can never hold more than 200.
        int max = GhostConfig.MAX_GHOSTS.get();
        if (activeGhosts.size() >= max) return;
        if (clipPool.isEmpty()) return;
        String curDim = p.level().dimension().location().toString();
        double radius = GhostConfig.SPAWN_RADIUS.get();
        long now = System.currentTimeMillis();
        // Cooldown: don't play clips younger than 2 min - feel like past self, not immediate echo
        long minAge = 2L * 60 * 1000;
        List<GhostClip> candidates = new ArrayList<>();
        for (var c : clipPool) {
            if (!c.dimension().equals(curDim)) continue;
            if (now - c.timestamp() < minAge) continue;
            double dx = c.startX() - p.getX();
            double dy = c.startY() - p.getY();
            double dz = c.startZ() - p.getZ();
            double dist = Math.sqrt(dx*dx + dy*dy + dz*dz);
            if (dist > radius) continue;
            // Don't spawn same clip twice at once
            boolean alreadyPlaying = false;
            for (var g : activeGhosts) {
                if (g.frames == c.frames()) { alreadyPlaying = true; break; }
            }
            if (alreadyPlaying) continue;
            candidates.add(c);
        }
        if (candidates.isEmpty()) return;
        // Pick random candidates up to max
        java.util.Collections.shuffle(candidates);
        int toSpawn = Math.min(max - activeGhosts.size(), candidates.size());
        for (int i = 0; i < toSpawn; i++) {
            var c = candidates.get(i);
            var ghost = new GhostEntity(ModEntities.GHOST.get(), mc.level);
            // Carry frozen owner into entity - renderer / cape / elytra read from here, not watcher.
            ghost.setOwner(c);
            var first = c.frames().get(0);
            ghost.setPos(first.x(), first.y(), first.z());
            activeGhosts.add(new GhostPlayback(ghost, c.frames()));
        }
    }

    @EventBusSubscriber(modid = GhostRecorderMod.MODID, value = Dist.CLIENT)
    public static class GameEvents {
        @SubscribeEvent
        public static void onLogout(ClientPlayerNetworkEvent.LoggingOut e) {
            // Quit to main menu OR to desktop both fire LoggingOut.
            // Before this fix, the in-progress clip was lost on quit, and clipsLoaded stayed true
            // so re-joining never reloaded from disk - it looked like clips vanished.
            try {
                Minecraft mc = Minecraft.getInstance();
                if (mc.level != null) {
                    finalizeAutoClip(mc, true);
                    // Manual: if recording on logout, save partial if >5s (same rule as auto exit-save)
                    if (isRecording) {
                        isRecording = false;
                        finalizeManualClip(mc, true, "logout");
                    }
                } else if (isRecording) {
                    // Level already gone - cannot save to disk (no registryAccess), keep in memory
                    isRecording = false;
                    System.out.println("[Ghost] Manual recording lost on logout - level already gone");
                }
            } catch (Exception ex) {
                System.out.println("[Ghost] Save on logout failed: " + ex.getMessage());
            }
            // Clear in-memory state so next world reloads fresh from disk
            activeGhosts.clear();
            clipPool.clear();
            clipsLoaded = false;
            lastPoolRefreshTick = 0;
            tickCounter = 0;
            // Clear recording context and Random countdown for the next world.
            resetAutoCapture();
            recording.clear();
            manualDim = null;
            manualServerName = "";
            manualWorldName = "";
            manualOwner = null;
            manualStartTime = 0;
            // lastManualFile / lastManualClip kept so G still works after rejoin
            System.out.println("[Ghost] Logged out - clips saved to disk, pool cleared for next join");
        }
        @SubscribeEvent
        public static void onTick(ClientTickEvent.Post e) {
            Minecraft mc = Minecraft.getInstance();
            LocalPlayer p = mc.player;
            if (p == null || mc.level == null) return;

            // Pause menu (Esc) - freeze ghosts ONLY in true singleplayer.
            // Vanilla rule: Esc pauses the world only in singleplayer NOT open to LAN.
            // On any server (dedicated / LAN server / Realms) or singleplayer opened
            // to LAN, the world keeps running, so ghosts keep playing too.
            // Render still runs, so in singleplayer ghosts freeze in place instead of vanishing.
            // Inventory / config screens are NOT pause screens, so ghosts keep playing there.
            if (mc.isSingleplayer() && mc.getSingleplayerServer() != null && !mc.getSingleplayerServer().isPublished()
                    && mc.screen != null && mc.screen.isPauseScreen()) return;

            // Load pool once
            loadClipPool(mc);
            // Shuffle pool across all time: every 10 min (12000 ticks) swap in random old clips
            tickCounter++;
            if (tickCounter - lastPoolRefreshTick >= 12000) {
                lastPoolRefreshTick = tickCounter;
                refreshPool(mc);
            }

            // K = open GUI config menu (sliders)
            if (CONFIG.consumeClick()) {
                mc.setScreen(new GhostConfigScreen(null));
                return;
            }

            // M = manual clips GUI (list, Play at original location, Rename, Delete)
            if (MANUAL_GUI.consumeClick()) {
                mc.setScreen(new GhostManualScreen(null));
                return;
            }

            // MANUAL R/G - now a real feature, NOT debug. Always on.
            // R = start / stop. No duration cap. Stops on R / death / logout / dimension change.
            // G = play last manual at ORIGINAL location (not near player, no radius / cooldown like auto).
            if (REC.consumeClick()) {
                if (isRecording) {
                    isRecording = false;
                    finalizeManualClip(mc, false, "R pressed");
                } else {
                    startManualRecording(mc, p);
                }
            }
            if (PLAY.consumeClick()) {
                if (isRecording) {
                    msg("Still recording");
                } else {
                    playLastManual(mc);
                }
            }
            // Manual recording tick - death / dimension checks BEFORE adding frame
            if (isRecording) {
                // Death: stop and save partial (same >5s rule as logout)
                if (p.isDeadOrDying() || p.getHealth() <= 0) {
                    isRecording = false;
                    finalizeManualClip(mc, true, "died");
                } else {
                    String curDimManual = p.level().dimension().location().toString();
                    if (manualDim != null && !curDimManual.equals(manualDim)) {
                        // Dimension changed mid-manual - cannot keep one clip across dimensions (ghost would teleport).
                        // Save what we have, do NOT auto-start a new one.
                        isRecording = false;
                        finalizeManualClip(mc, false, "dimension changed");
                        msg("Recording stopped - dimension changed");
                    } else {
                        recording.add(createFrame(p));
                    }
                }
            }

            // Automatic recording: continuous Dynamic or scheduled Random.
            tickAutoCapture(mc, p);

            // Advance active ghosts + ash: 3s ash before fade in -> fade in (10s model) + 3s ash after -> play -> 3s ash before fade out -> fade out (10s model) -> 3s ash after
            int fadeTicks = GhostConfig.FADE_TICKS.get();
            for (int i = activeGhosts.size() - 1; i >= 0; i--) {
                var pb = activeGhosts.get(i);
                if (pb.frames.isEmpty()) { activeGhosts.remove(i); continue; }
                // PRE: 3s ash BEFORE fade in - ghost frozen at frame 0, ash only.
                // Frozen on purpose: if we advanced playTick here, first 3s of clip would be invisible.
                // Playback starts when fade in starts, and keeps playing THROUGH fade in/out.
                if (pb.preTicks > 0) {
                    pb.preTicks--;
                    float preProgress = 1.0F - (float) pb.preTicks / 60.0F; // 3s ash before fade in
                    spawnFadeParticles(mc, pb.frames.get(0), true, preProgress);
                    continue;
                }
                // POST: invisible, only ash at end pos
                if (pb.inPost) {
                    if (pb.postTicks > 0) {
                        pb.postTicks--;
                        float postProgress = (float) pb.postTicks / 60.0F; // 3s ash after fade out
                        spawnFadeParticles(mc, pb.frames.get(pb.frames.size() - 1), false, postProgress);
                    }
                    if (pb.postTicks <= 0) activeGhosts.remove(i);
                    continue;
                }
                if (pb.playTick >= pb.frames.size() - 1) {
                    pb.inPost = true;
                    pb.postTicks = 60; // ash post: 3s after fade out
                    continue;
                } else {
                    pb.playTick++;
                    // Ash 3s before + after BOTH fades: buffer = 60 ticks (3s)
                    // Fade in: playTick 0..fade, ash full during fade, + 3s after (ramp down 6->1)
                    // Fade out: 3s before (ramp up 1->6), full during fade
                    // Middle: no ash
                    {
                        int total = pb.frames.size() - 1;
                        int buf = 60; // 3s buffer
                        float ashProgress = -1.0F;
                        boolean isFadeInAsh = false;
                        if (pb.playTick < fadeTicks + buf) {
                            if (pb.playTick < fadeTicks) {
                                ashProgress = 1.0F;
                                isFadeInAsh = true;
                            } else {
                                ashProgress = 1.0F - (float) (pb.playTick - fadeTicks) / (float) buf;
                                isFadeInAsh = true;
                            }
                        } else if (pb.playTick > total - fadeTicks - buf) {
                            if (pb.playTick < total - fadeTicks) {
                                ashProgress = (float) (pb.playTick - (total - fadeTicks - buf)) / (float) buf;
                                isFadeInAsh = false;
                            } else {
                                ashProgress = 1.0F;
                                isFadeInAsh = false;
                            }
                        }
                        if (ashProgress >= 0.0F) {
                            int fIdx = Math.min(pb.playTick, pb.frames.size() - 1);
                            spawnFadeParticles(mc, pb.frames.get(fIdx), isFadeInAsh, ashProgress);
                        }
                    }
                }
            }

            // Spawn timer - try every interval
            spawnTimer++;
            int interval = GhostConfig.PLAYBACK_INTERVAL_SECONDS.get() * 20;
            if (spawnTimer >= interval) {
                spawnTimer = 0;
                trySpawnGhosts(mc, p);
            }
        }

        @SubscribeEvent
        public static void onRenderLevel(RenderLevelStageEvent event) {
            if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_ENTITIES) return;
            if (activeGhosts.isEmpty()) return;

            Minecraft mc = Minecraft.getInstance();
            if (mc.level == null || mc.player == null) return;

            float renderPartial = event.getPartialTick().getGameTimeDeltaPartialTick(false);
            Vec3 camPos = event.getCamera().getPosition();
            int fadeTicks = GhostConfig.FADE_TICKS.get();

            for (var pb : new ArrayList<>(activeGhosts)) {
                if (pb.preTicks > 0 || pb.inPost) continue; // post = ash only, no model. Pre is 0 now, so no wait before playback.
                var ghost = pb.ghost;
                var frames = pb.frames;
                if (frames.isEmpty()) continue;
                int prevIdx = Math.max(0, pb.playTick - 1);
                int currIdx = Math.min(pb.playTick, frames.size() - 1);
                if (prevIdx >= frames.size() || currIdx >= frames.size()) continue;
                GhostFrame prev = frames.get(prevIdx);
                GhostFrame curr = frames.get(currIdx);
                ghost.applyFrame(prev, curr, renderPartial);

                // Fade in/out - Dark Souls phantom fade
                float fade = 1.0F;
                if (fadeTicks > 0) {
                    if (pb.playTick < fadeTicks) {
                        fade = (float) pb.playTick / (float) fadeTicks;
                    } else if (pb.playTick > frames.size() - 1 - fadeTicks) {
                        fade = (float) (frames.size() - 1 - pb.playTick) / (float) fadeTicks;
                    }
                }
                ghost.fadeAlpha = Math.max(0.0F, Math.min(1.0F, fade));

                PoseStack poseStack = event.getPoseStack();
                poseStack.pushPose();
                poseStack.translate(ghost.getX() - camPos.x, ghost.getY() - camPos.y, ghost.getZ() - camPos.z);
                try {
                    EntityRenderDispatcher dispatcher = mc.getEntityRenderDispatcher();
                    MultiBufferSource.BufferSource buffer = mc.renderBuffers().bufferSource();
                    // FULL BRIGHT: never sample local light, it flickers at night as ghost moves between blocks.
                    // LightTexture.pack(15,15) = 0xF000F0 = sky 15 + block 15, always.
                    int light = 0xF000F0;
                    dispatcher.render(ghost, 0, 0, 0, ghost.getYRot(), renderPartial, poseStack, buffer, light);
                    buffer.endBatch();
                } catch (Exception ex) {
                    System.out.println("[Ghost] Render failed: " + ex.getMessage());
                }
                poseStack.popPose();
            }
        }
    }
}


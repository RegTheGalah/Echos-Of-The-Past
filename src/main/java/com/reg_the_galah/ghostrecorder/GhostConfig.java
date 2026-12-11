package com.reg_the_galah.ghostrecorder;

import net.neoforged.neoforge.common.ModConfigSpec;

// Dark Souls mode config - shows up in Mods list -> Config.
// All values are live-read via .get() so changing the file applies without restart
// for most settings (clip duration needs next clip to take effect).
public class GhostConfig {
    public static final ModConfigSpec SPEC;

    public static final ModConfigSpec.BooleanValue AUTO_RECORD;
    public static final ModConfigSpec.IntValue CLIP_DURATION_SECONDS;
    public static final ModConfigSpec.IntValue MAX_GHOSTS;
    public static final ModConfigSpec.IntValue SPAWN_RADIUS;
    public static final ModConfigSpec.IntValue PLAYBACK_INTERVAL_SECONDS;
    public static final ModConfigSpec.IntValue MAX_SAVED_CLIPS;
    public static final ModConfigSpec.IntValue FADE_TICKS;
    public static final ModConfigSpec.IntValue GHOST_OPACITY_PERCENT;
    public static final ModConfigSpec.BooleanValue ENABLE_MANUAL_RECORD;
    // Capture mode: DYNAMIC (default) vs RANDOM - see ClientHandler for behaviour.
    public enum CaptureMode { DYNAMIC, RANDOM }
    public static final ModConfigSpec.EnumValue<CaptureMode> CAPTURE_MODE;
    public static final ModConfigSpec.IntValue RANDOM_MIN_GAP_SECONDS;
    public static final ModConfigSpec.IntValue RANDOM_MAX_GAP_SECONDS;
    // Fade particles: type + amount. Default = old behaviour (White Ash, 6 max per tick).
    // Only SimpleParticleType values - they all work with addParticle(type, x,y,z, vx,vy,vz).
    // DUST / BLOCK / ITEM etc are excluded, they need extra data and would crash that call.
    public enum FadeParticle { WHITE_ASH, ASH, SOUL, SOUL_FIRE_FLAME, PORTAL, ENCHANT, END_ROD, SMOKE, LARGE_SMOKE, CLOUD, SNOWFLAKE, FLAME }
    public static final ModConfigSpec.EnumValue<FadeParticle> FADE_PARTICLE;
    public static final ModConfigSpec.IntValue PARTICLE_COUNT;

    static {
        ModConfigSpec.Builder b = new ModConfigSpec.Builder();
        b.push("ghostrecorder");

        AUTO_RECORD = b.comment("Auto-record snapshots in the background (Dark Souls mode).")
                .define("autoRecord", true);
        CLIP_DURATION_SECONDS = b.comment("Length of one snapshot clip in seconds. 30s = 600 frames, 300s = 5 min.")
                .defineInRange("clipDurationSeconds", 30, 5, 300);
        MAX_GHOSTS = b.comment("Max ghosts playing at once near you. 200 = all loaded clips (pool cap).")
                .defineInRange("maxGhosts", 1, 1, 200);
        SPAWN_RADIUS = b.comment("Only play clips whose start position is within this many blocks of you (same dimension). Original location, no following.")
                .defineInRange("spawnRadius", 64, 16, 256);
        PLAYBACK_INTERVAL_SECONDS = b.comment("How often to try spawning a new ghost. 3600s = 1 hour.")
                .defineInRange("playbackIntervalSeconds", 30, 5, 3600);
        // Single source of truth for saves: 10-1000 = keep that many, 1001 = Unlimited.
        // Old UNLIMITED_SAVES toggle removed - it was redundant with this slider.
        // Old config files with unlimitedSaves=true will still load, the key is just ignored.
        MAX_SAVED_CLIPS = b.comment("Max clips to keep. 1001 = Unlimited (keep every clip forever).")
                .defineInRange("maxSavedClips", 50, 10, 1001);
        FADE_TICKS = b.comment("Fade in/out time for ghosts in ticks (400 = 20s). Ash is 3s buffer, see ClientHandler.")
                .defineInRange("fadeTicks", 20, 0, 800); // 400 = 20s fade - user tested, perfect
        GHOST_OPACITY_PERCENT = b.comment("How see-through ghosts are at full fade-in. 60 = ghostly (old 0.60), 100 = fully opaque, 10 = barely visible. Applies to body / armour / held items. Elytra stays opaque (left alone).")
                .defineInRange("ghostOpacityPercent", 45, 10, 100);
        ENABLE_MANUAL_RECORD = b.comment("DEBUG: Enable manual R/G record + play. Off by default - normal players only get auto phantoms.")
                .define("enableManualRecord", true);
        CAPTURE_MODE = b.comment("How auto clips are captured. DYNAMIC (default) = record always, keep only interesting clips (moved >2 blocks / swung / used item / rode / flew / swam / crawled). RANDOM = wait a random gap, then record one clip and KEEP it even if AFK / idle. Clip length is shared (clipDurationSeconds) in both modes.")
                .defineEnum("captureMode", CaptureMode.DYNAMIC);
        RANDOM_MIN_GAP_SECONDS = b.comment("RANDOM mode only: minimum wait between auto clips in seconds. Next wait is random between min and max.")
                .defineInRange("randomMinGapSeconds", 30, 5, 3600);
        RANDOM_MAX_GAP_SECONDS = b.comment("RANDOM mode only: maximum wait between auto clips in seconds.")
                .defineInRange("randomMaxGapSeconds", 120, 5, 3600);
        FADE_PARTICLE = b.comment("Particle shown while ghosts fade in / out. WHITE_ASH = old default. Change it if you do not like the white ash.")
                .defineEnum("fadeParticle", FadeParticle.WHITE_ASH);
        PARTICLE_COUNT = b.comment("Max fade particles per ghost per tick at full fade. 6 = old default. 0 = no particles at all (ghost still fades via opacity). 20 = very dense.")
                .defineInRange("particleCount", 6, 0, 20);

        b.pop();
        SPEC = b.build();
    }
}


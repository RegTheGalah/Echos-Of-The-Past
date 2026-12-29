package com.reg_the_galah.ghostrecorder;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import net.minecraft.core.HolderLookup;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.neoforged.fml.loading.FMLPaths;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Collectors;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

// Disk: GAMEDIR/ghostrecorder/clips/clip-YYYY-MM-DD-HH-MM-SS-<dim>-<PlayerName>-<Server>-<World>.nbt
//   e.g. clip-2026-11-29-18-09-11-minecraft_overworld-Reg_The_Galah-MyServer-MyWorld.nbt
// Server / World are display names only, NEVER IP (see GhostClip). Sanitized like player name.
// Inside the file, Timestamp is still Unix millis. Outside is a human-readable view of that
// same timestamp in LOCAL time, so Explorer sorting (alphabetical) = chronological.
// YYYY-MM-DD first is deliberate - DD-MM-YYYY would sort out of order.
// Filename carries metadata so listing is cheap, full NBT only read when spawning.
// SINGLE SOURCE OF TRUTH: GhostClip.write / GhostClip.read do ALL NBT (lowercase keys,
// delta-compressed items, empty-stack safe). This class only does files, never duplicates
// frame logic. Duplicating it (capital keys, .dat, ItemStack.save on EMPTY) broke legacy
// clips, broke saves, and lost skin URLs - do not duplicate again.
public class GhostClipStorage {
    public static Path clipsDir() {
        return FMLPaths.GAMEDIR.get().resolve("ghostrecorder").resolve("clips");
    }

    // ---- MANUAL CLIPS: separate folder, never auto-pruned, never loaded into auto pool ----
    // ghostrecorder/manual_clips/manual-YYYY-MM-DD-HH-MM-SS-<dim>-<Player>-<Server>[-<CustomName>].nbt
    // CustomName is optional. Default = no custom name, just timestamp. Rename in GUI adds it.
    // Same NBT format as auto (GhostClip.write), so sharing = copying files, same as auto.
    public static Path manualClipsDir() {
        return FMLPaths.GAMEDIR.get().resolve("ghostrecorder").resolve("manual_clips");
    }

    public static List<Path> listManualFiles() {
        try {
            Path dir = manualClipsDir();
            if (!Files.exists(dir)) return List.of();
            try (var stream = Files.list(dir)) {
                return stream.filter(p -> {
                            String n = p.getFileName().toString();
                            return n.startsWith("manual-") && (n.endsWith(".nbt") || n.endsWith(".dat"));
                        })
                        .sorted(Comparator.comparingLong((Path p) -> {
                            try { return Files.getLastModifiedTime(p).toMillis(); } catch (IOException e) { return 0; }
                        }).reversed()) // newest first in GUI
                        .collect(Collectors.toList());
            }
        } catch (Exception ex) {
            System.out.println("[Ghost] List manual clips failed: " + ex.getMessage());
            return List.of();
        }
    }

    public static void saveManual(GhostClip clip, HolderLookup.Provider provider) {
        try {
            Path dir = manualClipsDir();
            Files.createDirectories(dir);
            String datePart = DateTimeFormatter.ofPattern("yyyy-MM-dd-HH-mm-ss")
                    .format(LocalDateTime.ofInstant(Instant.ofEpochMilli(clip.timestamp()), ZoneId.systemDefault()));
            String dimSafe = sanitizeForFilename(clip.dimension());
            String namePart = sanitizeForFilename(clip.ownerName());
            if (namePart.isEmpty()) namePart = "Unknown";
            String baseName = "manual-" + datePart + "-" + dimSafe + "-" + namePart;
            String serverPart = sanitizeForFilename(clip.serverName());
            if (!serverPart.isEmpty()) baseName += "-" + serverPart;
            // worldName intentionally NOT in manual filename for privacy - same rule as auto (Singleplayer stays Singleplayer)
            String customPart = sanitizeForFilename(clip.customName());
            if (!customPart.isEmpty()) baseName += "-" + customPart;
            Path file = dir.resolve(baseName + ".nbt");
            int suffix = 1;
            while (Files.exists(file)) {
                suffix++;
                file = dir.resolve(baseName + "-" + suffix + ".nbt");
            }
            CompoundTag tag = GhostClip.write(clip, provider);
            NbtIo.writeCompressed(tag, file);
            System.out.println("[Ghost] Saved manual clip: " + file.getFileName());
        } catch (Exception ex) {
            System.out.println("[Ghost] Save manual clip failed: " + ex.getMessage());
            ex.printStackTrace();
        }
    }

    // Lightweight header for GUI list - reads NBT header + Frames size only, does NOT parse frames.
    // Loading 50 manual clips with full frames would hitch on GUI open.
    public record ManualInfo(Path file, long timestamp, String dimension, String ownerName,
                             String serverName, String customName, int frameCount, String displayName) {}

    public static List<ManualInfo> listManualInfos() {
        var out = new ArrayList<ManualInfo>();
        for (Path f : listManualFiles()) {
            try {
                CompoundTag tag;
                String n = f.getFileName().toString();
                if (n.endsWith(".dat")) {
                    tag = NbtIo.read(f);
                    if (tag == null) continue;
                    long ts = tag.contains("Timestamp") ? tag.getLong("Timestamp") : Files.getLastModifiedTime(f).toMillis();
                    String dim = tag.contains("Dimension") ? tag.getString("Dimension") : "minecraft:overworld";
                    String owner = tag.contains("OwnerName") ? tag.getString("OwnerName") : "";
                    int frames = tag.contains("Frames") ? tag.getList("Frames", Tag.TAG_COMPOUND).size() : 0;
                    out.add(new ManualInfo(f, ts, dim, owner, "", "", frames, n));
                    continue;
                }
                tag = NbtIo.readCompressed(f, net.minecraft.nbt.NbtAccounter.unlimitedHeap());
                if (tag == null) continue;
                long ts = tag.contains("timestamp") ? tag.getLong("timestamp") : Files.getLastModifiedTime(f).toMillis();
                String dim = tag.contains("dimension") ? tag.getString("dimension") : "minecraft:overworld";
                String owner = tag.contains("ownerName") ? tag.getString("ownerName") : "";
                String server = tag.contains("serverName") ? tag.getString("serverName") : "";
                String custom = tag.contains("customName") ? tag.getString("customName") : "";
                int frames = tag.contains("frames") ? tag.getList("frames", Tag.TAG_COMPOUND).size() : 0;
                // Display: CustomName if set, else timestamp file name without extension
                String disp = !custom.isBlank() ? custom : f.getFileName().toString().replace(".nbt", "").replace(".dat", "");
                out.add(new ManualInfo(f, ts, dim, owner, server, custom, frames, disp));
            } catch (Exception ex) {
                System.out.println("[Ghost] Manual header failed " + f.getFileName() + ": " + ex.getMessage());
            }
        }
        return out;
    }

    // Rename = update customName inside NBT + rename file to match. Empty / blank = clear custom name (back to timestamp default).
    public static Path renameManual(Path oldFile, String newCustomName, HolderLookup.Provider provider) {
        try {
            String cleaned = sanitizeForFilename(newCustomName == null ? "" : newCustomName.trim());
            // sanitizeForFilename turns spaces into _, but for display we want to keep readable name in NBT.
            // NBT keeps the raw trimmed name (with spaces), filename uses sanitized version.
            String raw = newCustomName == null ? "" : newCustomName.trim();
            // Limit to 40 chars so filename stays under Windows limits
            if (raw.length() > 40) raw = raw.substring(0, 40).trim();
            if (cleaned.length() > 40) cleaned = cleaned.substring(0, 40);
            CompoundTag tag = NbtIo.readCompressed(oldFile, net.minecraft.nbt.NbtAccounter.unlimitedHeap());
            if (tag == null) return oldFile;
            tag.putString("customName", raw);
            // Build new filename from existing timestamp/dim/owner/server + new custom
            long ts = tag.contains("timestamp") ? tag.getLong("timestamp") : Files.getLastModifiedTime(oldFile).toMillis();
            String datePart = DateTimeFormatter.ofPattern("yyyy-MM-dd-HH-mm-ss")
                    .format(LocalDateTime.ofInstant(Instant.ofEpochMilli(ts), ZoneId.systemDefault()));
            String dimSafe = sanitizeForFilename(tag.contains("dimension") ? tag.getString("dimension") : "minecraft:overworld");
            String namePart = sanitizeForFilename(tag.contains("ownerName") ? tag.getString("ownerName") : "Unknown");
            if (namePart.isEmpty()) namePart = "Unknown";
            String baseName = "manual-" + datePart + "-" + dimSafe + "-" + namePart;
            String serverPart = sanitizeForFilename(tag.contains("serverName") ? tag.getString("serverName") : "");
            if (!serverPart.isEmpty()) baseName += "-" + serverPart;
            if (!cleaned.isEmpty()) baseName += "-" + cleaned;
            Path dir = oldFile.getParent();
            Path newFile = dir.resolve(baseName + ".nbt");
            int suffix = 1;
            while (Files.exists(newFile) && !newFile.equals(oldFile)) {
                suffix++;
                newFile = dir.resolve(baseName + "-" + suffix + ".nbt");
            }
            // Write updated NBT to new file, delete old if different
            NbtIo.writeCompressed(tag, newFile);
            if (!newFile.equals(oldFile)) Files.deleteIfExists(oldFile);
            return newFile;
        } catch (Exception ex) {
            System.out.println("[Ghost] Rename manual failed: " + ex.getMessage());
            return oldFile;
        }
    }

    public static boolean deleteManual(Path file) {
        try { return Files.deleteIfExists(file); } catch (Exception ex) { return false; }
    }

    public static String sanitizeCustomName(String s) {
        if (s == null) return "";
        return s.trim();
    }


    public static void save(GhostClip clip, HolderLookup.Provider provider) {
        try {
            Path dir = clipsDir();
            Files.createDirectories(dir);
            // Filename: human-readable date, NOT Unix millis.
            // Inside = Unix millis (GhostClip.write stores Timestamp, authoritative).
            // Outside = YYYY-MM-DD-HH-MM-SS in LOCAL time, so Explorer sorting = chronological.
            // e.g. clip-2026-11-29-18-09-11-minecraft_overworld-Reg_The_Galah.nbt
            // Dimension: minecraft:overworld -> minecraft_overworld (':' illegal on Windows)
            // OwnerName: sanitized, snapshot at record time. UUID stays inside only, never in filename.
            // ServerName / WorldName: sanitized display names, same rule - NEVER IP in filename or NBT.
            // Coords are NOT in filename anymore - they are inside the file (StartX/Y/Z).
            String datePart = DateTimeFormatter.ofPattern("yyyy-MM-dd-HH-mm-ss")
                    .format(LocalDateTime.ofInstant(Instant.ofEpochMilli(clip.timestamp()), ZoneId.systemDefault()));
            String dimSafe = sanitizeForFilename(clip.dimension());
            String namePart = sanitizeForFilename(clip.ownerName());
            if (namePart.isEmpty()) namePart = "Unknown";
            String baseName = "clip-" + datePart + "-" + dimSafe + "-" + namePart;
            // Server / World suffix - display names only, NEVER IP (GhostClip guarantees this).
            // Omitted if blank (old clips, or capture failed) so we don't get trailing dashes.
            // Example: ...-Reg_The_Galah-MyServer-MyWorld.nbt
            String serverPart = sanitizeForFilename(clip.serverName());
            String worldPart = sanitizeForFilename(clip.worldName());
            if (!serverPart.isEmpty()) baseName += "-" + serverPart;
            if (!worldPart.isEmpty()) baseName += "-" + worldPart;
            Path file = dir.resolve(baseName + ".nbt");
            // Collision: two clips in same second, same dimension, same player.
            // Old Unix-millis filename had ms resolution, new one has second resolution.
            // Append -2, -3... instead of overwriting.
            int suffix = 1;
            while (Files.exists(file)) {
                suffix++;
                file = dir.resolve(baseName + "-" + suffix + ".nbt");
            }
            CompoundTag tag = GhostClip.write(clip, provider);
            NbtIo.writeCompressed(tag, file);
            com.reg_the_galah.ghostrecorder.client.Playback.saved(file);
        } catch (Exception ex) {
            System.out.println("[Ghost] Save clip failed: " + ex.getMessage());
            ex.printStackTrace();
        }
    }

    private static String sanitizeForFilename(String s) {
        if (s == null) return "";
        // Keep letters, digits, underscore. ':' '/' etc -> '_'.
        // Minecraft names are already [A-Za-z0-9_], this is for safety with offline / weird names.
        return s.replace(':', '_').replace('/', '_').replace('\\', '_').replaceAll("[^A-Za-z0-9_]", "_");
    }

    public static List<Path> listFiles() {
        try {
            Path dir = clipsDir();
            if (!Files.exists(dir)) return List.of();
            try (var stream = Files.list(dir)) {
                return stream.filter(p -> {
                            String n = p.getFileName().toString();
                            return n.endsWith(".nbt") || n.endsWith(".dat"); // .dat = broken-build migration, see load()
                        })
                        .sorted(Comparator.comparingLong((Path p) -> {
                            try { return Files.getLastModifiedTime(p).toMillis(); } catch (IOException e) { return 0; }
                        }))
                        .collect(Collectors.toList());
            }
        } catch (Exception ex) {
            System.out.println("[Ghost] List clips failed: " + ex.getMessage());
            return List.of();
        }
    }

    public static GhostClip load(Path file, HolderLookup.Provider provider) {
        try {
            String name = file.getFileName().toString();
            if (name.endsWith(".dat")) {
                // MIGRATION: files written by the broken .dat / capital-key build.
                // Parse capital keys, convert to GhostClip, so those clips still play.
                // Next save of a new clip will be .nbt - .dat is read-only, never written.
                return loadDat(file, provider);
            }
            CompoundTag tag = NbtIo.readCompressed(file, net.minecraft.nbt.NbtAccounter.unlimitedHeap());
            return GhostClip.read(tag, provider);
        } catch (Exception ex) {
            System.out.println("[Ghost] Load clip failed " + file.getFileName() + ": " + ex.getMessage());
            return null;
        }
    }

    // --- .dat migration only ---
    private static GhostClip loadDat(Path file, HolderLookup.Provider provider) {
        try {
            CompoundTag root = NbtIo.read(file);
            if (root == null) return null;
            String dim = root.contains("Dimension") ? root.getString("Dimension") : "minecraft:overworld";
            double sx = root.contains("StartX") ? root.getDouble("StartX") : 0;
            double sy = root.contains("StartY") ? root.getDouble("StartY") : 0;
            double sz = root.contains("StartZ") ? root.getDouble("StartZ") : 0;
            long ts = root.contains("Timestamp") ? root.getLong("Timestamp") : System.currentTimeMillis();
            UUID ownerUuid = null;
            if (root.contains("OwnerUuid")) {
                try { String s = root.getString("OwnerUuid"); if (!s.isEmpty()) ownerUuid = UUID.fromString(s); } catch (Exception ignored) {}
            }
            String ownerName = root.contains("OwnerName") ? root.getString("OwnerName") : "";
            String skinUrl = root.contains("SkinUrl") ? root.getString("SkinUrl") : "";
            String capeUrl = root.contains("CapeUrl") ? root.getString("CapeUrl") : "";
            String model = root.contains("Model") ? root.getString("Model") : "classic";
            List<GhostFrame> frames = new ArrayList<>();
            if (root.contains("Frames")) {
                ListTag list = root.getList("Frames", Tag.TAG_COMPOUND);
                for (int i = 0; i < list.size(); i++) {
                    try { frames.add(readDatFrame(list.getCompound(i), provider)); } catch (Exception e) {
                        System.out.println("[Ghost] Skipped bad .dat frame " + i + " in " + file.getFileName());
                    }
                }
            }
            if (frames.isEmpty()) return null;
            return new GhostClip(dim, sx, sy, sz, ts, frames, ownerUuid, ownerName, skinUrl, capeUrl, model);
        } catch (Exception e) {
            System.out.println("[Ghost] Load .dat failed " + file.getFileName() + ": " + e.getMessage());
            return null;
        }
    }

    private static GhostFrame readDatFrame(CompoundTag t, HolderLookup.Provider provider) {
        double x = t.getDouble("x"); double y = t.getDouble("y"); double z = t.getDouble("z");
        float yaw = t.contains("yaw") ? t.getFloat("yaw") : 0;
        float pitch = t.contains("pitch") ? t.getFloat("pitch") : 0;
        float headYaw = t.contains("headYaw") ? t.getFloat("headYaw") : yaw;
        InteractionHand swingingArm = parseHand(t.getString("swingingArm"));
        InteractionHand usedHand = parseHand(t.contains("usedHand") ? t.getString("usedHand") : "NONE");
        return new GhostFrame(x, y, z, yaw, pitch, headYaw,
                t.getBoolean("crouching"), t.getBoolean("sprinting"), t.getBoolean("swimming"),
                t.contains("crawling") && t.getBoolean("crawling"), t.getBoolean("riding"), t.getBoolean("fallFlying"),
                t.contains("onGround") ? t.getBoolean("onGround") : true,
                swingingArm, t.contains("swingTime") ? t.getInt("swingTime") : 0,
                t.contains("limbSwing") ? t.getFloat("limbSwing") : 0, t.contains("limbSwingAmount") ? t.getFloat("limbSwingAmount") : 0,
                parseStack(t, "mainHand", provider), parseStack(t, "offHand", provider),
                parseStack(t, "helmet", provider), parseStack(t, "chestplate", provider),
                parseStack(t, "leggings", provider), parseStack(t, "boots", provider),
                t.contains("fallFlyingTicks") ? t.getInt("fallFlyingTicks") : 0,
                t.contains("velX") ? t.getDouble("velX") : 0, t.contains("velY") ? t.getDouble("velY") : 0, t.contains("velZ") ? t.getDouble("velZ") : 0,
                t.contains("usingItem") && t.getBoolean("usingItem"), usedHand,
                t.contains("useTicks") ? t.getInt("useTicks") : 0, parseStack(t, "useItem", provider),
                t.contains("hasArmPose") && t.getBoolean("hasArmPose"),
                t.contains("armLX") ? t.getFloat("armLX") : 0, t.contains("armLY") ? t.getFloat("armLY") : 0, t.contains("armLZ") ? t.getFloat("armLZ") : 0,
                t.contains("armRX") ? t.getFloat("armRX") : 0, t.contains("armRY") ? t.getFloat("armRY") : 0, t.contains("armRZ") ? t.getFloat("armRZ") : 0);
    }

    private static InteractionHand parseHand(String s) {
        if (s == null || s.isEmpty() || s.equals("NONE")) return null;
        try { return InteractionHand.valueOf(s); } catch (Exception e) { return null; }
    }

    private static ItemStack parseStack(CompoundTag parent, String key, HolderLookup.Provider provider) {
        try {
            if (!parent.contains(key)) return ItemStack.EMPTY;
            CompoundTag tag = parent.getCompound(key);
            if (tag.isEmpty()) return ItemStack.EMPTY;
            return ItemStack.parseOptional(provider, tag);
        } catch (Exception e) { return ItemStack.EMPTY; }
    }

    // Prune oldest when unlimitedSaves is false.
    public static void pruneIfNeeded(boolean unlimited, int maxKept) {
        if (unlimited) return;
        try {
            List<Path> files = listFiles();
            if (files.size() <= maxKept) return;
            int toDelete = files.size() - maxKept;
            for (int i = 0; i < toDelete; i++) {
                try { Files.deleteIfExists(files.get(i)); } catch (IOException ignored) {}
            }
            System.out.println("[Ghost] Pruned " + toDelete + " old clips, kept " + maxKept);
        } catch (Exception ex) {
            System.out.println("[Ghost] Prune failed: " + ex.getMessage());
        }
    }

    public static int count() {
        return listFiles().size();
    }
}


package com.reg_the_galah.ghostrecorder.client;

import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.Property;
import com.reg_the_galah.ghostrecorder.GhostClip;
import com.reg_the_galah.ghostrecorder.GhostEntity;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.resources.PlayerSkin;
import net.minecraft.client.resources.DefaultPlayerSkin;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Frozen skin handling for ghosts. Capture stores the recording owner's texture
 * URLs; playback uses a stable synthetic profile and vanilla's texture loader.
 * Known owners never fall back to another player's skin. Legacy clips without
 * an owner UUID retain the old local-player fallback.
 */
public final class GhostSkinManager {
    private GhostSkinManager() {}

    public record Owner(UUID uuid, String name, String skinUrl, String capeUrl, String model) {
        public boolean isSlim() { return "slim".equalsIgnoreCase(model); }
    }

    private static final Map<String, PlayerSkin> CACHE = new ConcurrentHashMap<>();
    // Keep the exact same packed textures property for each frozen appearance.
    // Vanilla's cache key includes that property, not just the profile UUID.
    private static final Map<String, GameProfile> PROFILES = new ConcurrentHashMap<>();
    private static final Set<String> LOGGED_KEYS = ConcurrentHashMap.newKeySet();

    // 1.21+ has NINE defaults, not two. Vanilla picks one by UUID hash when a player
    // has no custom skin (or while a custom skin is still downloading).
    // Old code only checked steve/alex, so Efe/Zuri/Ari/etc placeholders were
    // cached as if they were the custom skin - ghost stuck on Efe/Zuri forever.
    // Any of these in textures/entity/player/ == default, NOT custom.
    private static final Set<String> DEFAULT_SKIN_NAMES = Set.of(
            "steve", "alex", "ari", "efe", "kai", "makena", "noor", "sunny", "zuri");

    private static boolean isDefaultSkin(PlayerSkin skin) {
        if (skin == null || skin.texture() == null) return true;
        String path = skin.texture().toString().toLowerCase();
        // Custom skins live at skins/<hash> (downloaded) - never under textures/entity/player/
        // Defaults live at textures/entity/player/wide/<name>.png or slim/<name>.png
        if (!path.contains("textures/entity/player/")) return false;
        for (String n : DEFAULT_SKIN_NAMES) {
            if (path.contains("/" + n + ".png") || path.contains("/" + n + "_")) return true;
        }
        return false;
    }

    private static boolean isSameUuid(UUID a, UUID b) {
        return a != null && b != null && a.equals(b);
    }

    // ---------- Capture ----------

    public static Owner capture(LocalPlayer player) {
        if (player == null) return new Owner(null, "", "", "", "classic");
        UUID uuid = player.getUUID();
        String name = "";
        try { name = player.getName().getString(); } catch (Exception ignored) {}
        String skinUrl = "";
        String capeUrl = "";
        String model = "classic";
        try {
            // Source 1: LocalPlayer GameProfile - often EMPTY on the client in single-player.
            // The populated copy lives in the server's PlayerInfo (integrated server /
            // multiplayer player list), which DOES have the Mojang textures property.
            // Source 2: PlayerInfo - try this if Source 1 gave nothing.
            String[] jsons = new String[2];
            try {
                var profile = player.getGameProfile();
                var props = profile.getProperties().get("textures");
                if (props != null && !props.isEmpty()) {
                    var prop = props.iterator().next();
                    jsons[0] = new String(Base64.getDecoder().decode(prop.value()), StandardCharsets.UTF_8);
                }
            } catch (Exception ignored) {}
            if (jsons[0] == null || jsons[0].isEmpty()) {
                try {
                    var conn = Minecraft.getInstance().getConnection();
                    if (conn != null) {
                        var info = conn.getPlayerInfo(uuid);
                        if (info != null) {
                            var props2 = info.getProfile().getProperties().get("textures");
                            if (props2 != null && !props2.isEmpty()) {
                                var prop2 = props2.iterator().next();
                                jsons[1] = new String(Base64.getDecoder().decode(prop2.value()), StandardCharsets.UTF_8);
                            }
                        }
                    }
                } catch (Exception ignored) {}
            }
            String json = jsons[0] != null && !jsons[0].isEmpty() ? jsons[0] : jsons[1];
            if (json != null && !json.isEmpty()) {
                JsonObject root = JsonParser.parseString(json).getAsJsonObject();
                JsonObject textures = root.has("textures") ? root.getAsJsonObject("textures") : null;
                if (textures != null) {
                    if (textures.has("SKIN")) {
                        JsonObject skin = textures.getAsJsonObject("SKIN");
                        if (skin.has("url")) skinUrl = skin.get("url").getAsString();
                        if (skin.has("metadata")) {
                            JsonObject meta = skin.getAsJsonObject("metadata");
                            if (meta.has("model") && "slim".equalsIgnoreCase(meta.get("model").getAsString())) {
                                model = "slim";
                            }
                        }
                    }
                    if (textures.has("CAPE")) {
                        JsonObject cape = textures.getAsJsonObject("CAPE");
                        if (cape.has("url")) capeUrl = cape.get("url").getAsString();
                    }
                }
            }
            // If the profile property was missing, a loaded vanilla skin can
            // still provide its actual texture URL and model.
            if (skinUrl.isEmpty()) {
                try {
                    PlayerSkin ps = player.getSkin();
                    if (ps != null) {
                        if (ps.model() == PlayerSkin.Model.SLIM) model = "slim";
                        if (!isDefaultSkin(ps) && ps.textureUrl() != null) {
                            skinUrl = ps.textureUrl();
                        }
                    }
                } catch (Exception ignored) {}
            }
        } catch (Exception e) {
            System.out.println("[Ghost] Skin capture failed: " + e.getMessage());
        }
        // A missing URL means the exact historical texture could not be frozen.
        System.out.println("[Ghost] Skin capture: name=" + name + " uuid=" + uuid + " skinUrl=" + (skinUrl.isEmpty() ? "EMPTY" : skinUrl.substring(0, Math.min(60, skinUrl.length())) + "...") + " cape=" + (!capeUrl.isEmpty()) + " model=" + model);
        return new Owner(uuid, name, skinUrl, capeUrl, model);
    }

    // ---------- Resolve ----------

    public static PlayerSkin resolve(Owner owner) {
        if (owner == null || owner.uuid() == null) return currentPlayerSkin();
        return resolve(owner.uuid(), owner.name(), owner.skinUrl(), owner.capeUrl(), owner.model());
    }

    public static PlayerSkin resolve(GhostClip clip) {
        if (clip == null || !clip.hasOwner()) return currentPlayerSkin();
        return resolve(clip.ownerUuid(), clip.ownerName(), clip.skinUrl(), clip.capeUrl(), clip.model());
    }

    public static PlayerSkin resolve(GhostEntity entity) {
        if (entity == null) return currentPlayerSkin();
        // GhostEntity stores plain owner fields (common-safe), not PlayerSkin.
        if (entity.ownerUuid == null) return currentPlayerSkin();
        return resolve(entity.ownerUuid, entity.ownerName, entity.ownerSkinUrl, entity.ownerCapeUrl, entity.ownerModel);
    }

    public static PlayerSkin resolve(UUID uuid, String name, String skinUrl, String capeUrl, String model) {
        if (uuid == null) return currentPlayerSkin();

        if (skinUrl == null || skinUrl.isBlank()) {
            // No historical URL: use the known owner's live skin if available.
            // Never show a different logged-in player's skin for a known owner.
            try {
                var mc = Minecraft.getInstance();
                if (mc.player != null && isSameUuid(uuid, mc.player.getUUID())) {
                    PlayerSkin own = currentPlayerSkin();
                    if (own != null) return own;
                }
                var conn = mc.getConnection();
                if (conn != null) {
                    var info = conn.getPlayerInfo(uuid);
                    if (info != null) {
                        PlayerSkin live = mc.getSkinManager().getInsecureSkin(info.getProfile());
                        if (live != null) return live;
                    }
                }
            } catch (Exception ignored) {}
            return DefaultPlayerSkin.get(uuid);
        }

        String key = uuid + "|" + skinUrl + "|" + (capeUrl != null ? capeUrl : "")
                + "|" + (model != null ? model : "classic");
        PlayerSkin cached = CACHE.get(key);
        if (cached != null) return cached;

        try {
            // Build ONCE. Rebuilding with a new timestamp each render call
            // creates a different packed textures property (vanilla cache key)
            // and can leave playback stuck on a placeholder.
            GameProfile profile = PROFILES.computeIfAbsent(key,
                    k -> frozenProfile(uuid, name, skinUrl, capeUrl, model));
            PlayerSkin result = Minecraft.getInstance().getSkinManager().getInsecureSkin(profile);
            if (result != null && !isDefaultSkin(result)) {
                CACHE.put(key, result);
                System.out.println("[Ghost] Frozen skin resolved for " + name + ": " + result.texture());
                return result;
            }
            if (LOGGED_KEYS.add(key)) {
                System.out.println("[Ghost] Frozen skin pending or unavailable for " + name
                        + " - using owner's default while vanilla loads the texture");
            }
        } catch (Exception e) {
            if (LOGGED_KEYS.add(key + "|error")) {
                System.out.println("[Ghost] Frozen skin resolve failed for " + name + ": " + e);
            }
        }
        return DefaultPlayerSkin.get(uuid);
    }

    private static GameProfile frozenProfile(UUID uuid, String name, String skinUrl,
                                             String capeUrl, String model) {
        // Shared clips are untrusted input. Restrict frozen downloads to Mojang's
        // public texture CDN; do not let imported files request arbitrary URLs.
        if (!isMojangTexture(skinUrl)) {
            throw new IllegalArgumentException("Invalid frozen skin URL");
        }
        String profileName = name != null && !name.isEmpty() ? name : "Ghost";
        GameProfile profile = new GameProfile(uuid, profileName);
        JsonObject json = new JsonObject();
        json.addProperty("timestamp", System.currentTimeMillis());
        json.addProperty("profileId", uuid.toString().replace("-", ""));
        json.addProperty("profileName", profileName);
        json.addProperty("signatureRequired", false);
        JsonObject textures = new JsonObject();
        JsonObject skin = new JsonObject();
        skin.addProperty("url", skinUrl.replaceFirst("^http:", "https:"));
        if ("slim".equalsIgnoreCase(model)) {
            JsonObject metadata = new JsonObject();
            metadata.addProperty("model", "slim");
            skin.add("metadata", metadata);
        }
        textures.add("SKIN", skin);
        if (capeUrl != null && !capeUrl.isEmpty() && isMojangTexture(capeUrl)) {
            JsonObject cape = new JsonObject();
            cape.addProperty("url", capeUrl.replaceFirst("^http:", "https:"));
            textures.add("CAPE", cape);
        }
        json.add("textures", textures);
        String base64 = Base64.getEncoder().encodeToString(
                json.toString().getBytes(StandardCharsets.UTF_8));
        profile.getProperties().put("textures", new Property("textures", base64));
        return profile;
    }

    private static boolean isMojangTexture(String url) {
        return url != null && url.matches("https?://textures\\.minecraft\\.net/texture/[0-9a-fA-F]{1,64}");
    }

    public static PlayerSkin currentPlayerSkin() {
        try {
            var player = Minecraft.getInstance().player;
            if (player != null) {
                PlayerSkin s = player.getSkin();
                if (s != null && s.texture() != null) return s;
            }
        } catch (Exception ignored) {}
        // Last resort: Steve wide. Renderer also falls back to this path if skin is null.
        return null;
    }

    public static boolean isSlim(GhostEntity entity) {
        if (entity == null) return false;
        if (entity.ownerUuid != null) return "slim".equalsIgnoreCase(entity.ownerModel);
        // Legacy clip - use watcher's model
        try {
            var player = Minecraft.getInstance().player;
            if (player != null && player.getSkin() != null) {
                return player.getSkin().model() == PlayerSkin.Model.SLIM;
            }
        } catch (Exception ignored) {}
        return false;
    }

    public static boolean isSlim(GhostClip clip) {
        if (clip == null) return false;
        if (clip.hasOwner()) return clip.isSlim();
        try {
            var player = Minecraft.getInstance().player;
            if (player != null && player.getSkin() != null) {
                return player.getSkin().model() == PlayerSkin.Model.SLIM;
            }
        } catch (Exception ignored) {}
        return false;
    }
}


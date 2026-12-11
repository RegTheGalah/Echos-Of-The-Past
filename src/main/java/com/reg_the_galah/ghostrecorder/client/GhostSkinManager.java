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

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Frozen skin handling - Trackmania-style identity for ghosts.
 *
 * CAPTURE (record time, always the local player):
 *   GhostSkinManager.capture(player) decodes the GameProfile "textures" property
 *   (Base64 JSON from Mojang: SKIN url + metadata.model + CAPE url) and returns
 *   an Owner with uuid / name / skinUrl / capeUrl / model. That is frozen into
 *   GhostClip. If the player later changes skin, the clip still has the old URLs.
 *
 * RESOLVE (playback time, any owner):
 *   GhostSkinManager.resolve(owner) builds a FAKE GameProfile with the SAME
 *   "textures" property we stored (re-encoded Base64 JSON) and hands it to
 *   vanilla SkinManager.getInsecureSkin(). Vanilla does the download + caching,
 *   so we never implement HTTP ourselves. First frame may be Steve while the
 *   texture downloads, then it pops to the correct skin - same as vanilla
 *   when a new player joins. Cached per owner so 10 ghosts of the same player
 *   do not re-download 10 times.
 *
 *   NOTE: Do NOT replace this with a direct HttpTexture + new PlayerSkin(skins/<hash>).
 *   That path was tried and reverted - it gives purple limbs / purple capes.
 *   Why: cape HttpTexture with def=null shows MissingTexture (purple) while
 *   downloading, and a custom skins/<hash> HttpTexture doesn't show its def
 *   until after first bind, so limbs show MissingTexture (purple) too.
 *   This path uses vanilla's already-uploaded textures (watcher skin /
 *   UUID default) so it never shows MissingTexture - Kai for a frame, then
 *   watcher skin. No purple, ever.
 *
 *   If there is no frozen skin (legacy clip, offline profile with no textures
 *   property, download fails), we fall back to the current player's skin,
 *   then to that UUID's default (Efe/Zuri/...) to preserve identity. Never crash, never invisible.
 *
 *   This is client-only - GhostEntity (common) stores only plain strings/UUID,
 *   never PlayerSkin, so a dedicated server never sees client classes.
 */
public final class GhostSkinManager {
    private GhostSkinManager() {}

    public record Owner(UUID uuid, String name, String skinUrl, String capeUrl, String model) {
        public boolean isSlim() { return "slim".equalsIgnoreCase(model); }
    }

    private static final Map<String, PlayerSkin> CACHE = new ConcurrentHashMap<>();
    // Throttle the "got default" log - resolve() is called 3x per frame per ghost
    // (body + cape + elytra), so an unthrottled log is 3000 lines in a few seconds.
    // We still RETRY every frame (so a same-account ghost pops to the watcher skin),
    // we just only PRINT once per skin key.
    private static final java.util.Set<String> LOGGED_KEYS = ConcurrentHashMap.newKeySet();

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
            // Fallback for model if textures property was missing (offline / LAN)
            if (skinUrl.isEmpty()) {
                try {
                    PlayerSkin ps = player.getSkin();
                    if (ps != null && ps.model() == PlayerSkin.Model.SLIM) model = "slim";
                } catch (Exception ignored) {}
            }
        } catch (Exception e) {
            System.out.println("[Ghost] Skin capture failed: " + e.getMessage());
        }
        // Diagnostic: if this prints skinUrl=EMPTY, the GameProfile had no textures property
        // (offline / LAN / profile not yet fetched). Resolve() will then fall back to the
        // watcher's skin for same-player clips - which is correct - but shared clips from
        // another player will also fall back to watcher skin. If you see EMPTY here for a
        // real online account, the profile simply wasn't populated yet at save time.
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
        if (uuid == null) {
            return currentPlayerSkin();
        }
        if (skinUrl == null || skinUrl.isEmpty()) {
            // No frozen URL (legacy clip, or capture found no textures property).
            // OLD code returned watcher skin for EVERYONE, so all ghosts looked like
            // whoever was logged in - identity lost.
            // NEW: if it's the watcher themselves, watcher skin IS correct (custom if they have one).
            // If it's a DIFFERENT player, return THAT player's default (Efe/Zuri/...) via
            // SkinManager, so main vs second stay distinguishable. It won't be their custom
            // skin - we never froze a URL - but at least it won't pretend to be the watcher.
            // If that player is currently online, PlayerInfo may have their real textures -
            // try that first, it gives their actual custom skin.
            try {
                var watcher = Minecraft.getInstance().player;
                if (watcher != null && isSameUuid(uuid, watcher.getUUID())) {
                    return currentPlayerSkin();
                }
                // Different player, offline: try PlayerInfo (online in multiplayer)
                try {
                    var conn = Minecraft.getInstance().getConnection();
                    if (conn != null) {
                        var info = conn.getPlayerInfo(uuid);
                        if (info != null) {
                            var ps = Minecraft.getInstance().getSkinManager().getInsecureSkin(info.getProfile());
                            if (ps != null && !isDefaultSkin(ps)) return ps;
                            if (ps != null) return ps; // online player's real skin, even if default
                        }
                    }
                } catch (Exception ignored) {}
                // Offline + no URL: UUID default (Efe/Zuri/...) - preserves identity.
                var emptyProfile = new GameProfile(uuid, name != null && !name.isEmpty() ? name : "Ghost");
                var def = Minecraft.getInstance().getSkinManager().getInsecureSkin(emptyProfile);
                if (def != null) return def;
            } catch (Exception ignored) {}
            return currentPlayerSkin();
        }
        String key = uuid.toString() + "|" + skinUrl + "|" + (capeUrl != null ? capeUrl : "") + "|" + (model != null ? model : "classic");
        PlayerSkin cached = CACHE.get(key);
        if (cached != null) return cached;
        try {
            // Build a fake GameProfile with the frozen textures property, let vanilla SkinManager do the download.
            // FIXES vs old code:
            //  1. timestamp was 0 (epoch) - vanilla can treat that as expired / invalid and return Steve.
            //     Use now, like a real Mojang textures payload.
            //  2. signatureRequired was missing - set it false explicitly, so vanilla does NOT try to
            //     verify a signature we never had (fake profile has no signature).
            //  3. Do NOT cache a Steve/Alex default. getInsecureSkin() returns Steve when it fails to
            //     parse the fake profile. Old code cached that Steve forever, so the ghost stayed Steve
            //     even after the real texture would have downloaded. Now: if result is Steve/Alex,
            //     treat it as failure, do NOT cache, fall back to watcher skin this frame and retry next frame.
            // Use a fake UUID derived from the SKIN URL, not the real UUID.
            // SkinManager caches by UUID - if it already has a default (Efe/Zuri) cached
            // for the real UUID, it returns that cached default and ignores our fake
            // textures property. Deriving the UUID from the URL gives us a fresh
            // cache entry, so it actually parses our textures and downloads the frozen skin.
            UUID fakeUuid = UUID.nameUUIDFromBytes((skinUrl + "|" + (capeUrl != null ? capeUrl : "")).getBytes(StandardCharsets.UTF_8));
            GameProfile fake = new GameProfile(fakeUuid, name != null && !name.isEmpty() ? name : "Ghost");
            JsonObject json = new JsonObject();
            json.addProperty("timestamp", System.currentTimeMillis());
            json.addProperty("profileId", uuid.toString().replace("-", ""));
            json.addProperty("profileName", name != null && !name.isEmpty() ? name : "Ghost");
            json.addProperty("signatureRequired", false);
            JsonObject textures = new JsonObject();
            JsonObject skin = new JsonObject();
            skin.addProperty("url", skinUrl);
            if ("slim".equalsIgnoreCase(model)) {
                JsonObject meta = new JsonObject();
                meta.addProperty("model", "slim");
                skin.add("metadata", meta);
            }
            textures.add("SKIN", skin);
            if (capeUrl != null && !capeUrl.isEmpty()) {
                JsonObject cape = new JsonObject();
                cape.addProperty("url", capeUrl);
                textures.add("CAPE", cape);
            }
            json.add("textures", textures);
            String base64 = Base64.getEncoder().encodeToString(json.toString().getBytes(StandardCharsets.UTF_8));
            fake.getProperties().put("textures", new Property("textures", base64));
            PlayerSkin result = Minecraft.getInstance().getSkinManager().getInsecureSkin(fake);
            if (result != null) {
                // Is this actually the frozen skin, or a default placeholder?
                // Placeholder = any of the 9 defaults (Steve/Alex/Ari/Efe/Kai/Makena/Noor/Sunny/Zuri).
                // Old code only checked steve/alex, so Efe/Zuri placeholders were cached as
                // if they were custom - ghost stuck on Efe/Zuri forever.
                boolean isDefault = isDefaultSkin(result);
                if (!isDefault) {
                    CACHE.put(key, result);
                    return result;
                } else {
                    // Don't cache a default - retry next frame. For now fall back to
                    // watcher if same player, else to that UUID's default (preserves identity).
                    // Do NOT return the cached Efe/Zuri as if it were the custom skin.
                    // Log once per skin - see LOGGED_KEYS above. The retry still happens every frame.
                    if (LOGGED_KEYS.add(key)) {
                        System.out.println("[Ghost] Skin resolve got default " + (result.texture() != null ? result.texture() : "?") + " for " + name + " url=" + skinUrl.substring(0, Math.min(50, skinUrl.length())) + " - not caching, using watcher/default fallback this frame, will retry");
                    }
                    // Same-player: watcher skin is the real custom skin, use it this frame.
                    try {
                        var watcher = Minecraft.getInstance().player;
                        if (watcher != null && isSameUuid(uuid, watcher.getUUID())) return currentPlayerSkin();
                    } catch (Exception ignored) {}
                    // Different player: return the default for THAT uuid (not watcher) so
                    // identity stays distinguishable while we retry.
                    try {
                        var defProfile = new GameProfile(uuid, name != null && !name.isEmpty() ? name : "Ghost");
                        var def = Minecraft.getInstance().getSkinManager().getInsecureSkin(defProfile);
                        if (def != null) return def;
                    } catch (Exception ignored) {}
                    return currentPlayerSkin();
                }
            }
        } catch (Exception e) {
            System.out.println("[Ghost] Skin resolve failed for " + name + ": " + e.getMessage());
            e.printStackTrace();
        }
        return currentPlayerSkin();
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


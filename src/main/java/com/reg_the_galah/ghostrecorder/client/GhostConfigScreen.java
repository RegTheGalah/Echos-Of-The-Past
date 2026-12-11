package com.reg_the_galah.ghostrecorder.client;

import com.reg_the_galah.ghostrecorder.GhostConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/**
 * GUI config menu with sliders - opened via K key or Mods -> Config.
 * All values are live: drag slider, hit Done to save.
 *
 * Scrollbar: all rows scroll, including Done / Reset at the bottom of the list.
 * Fixed buttons overlapped the list when scrolling, so Done / Reset are now
 * just the last two rows of the scrollable list.
 */
public class GhostConfigScreen extends Screen {
    private final Screen parent;

    // Local copies - saved on Done
    private boolean autoRecord;
    private int clipDuration;
    private int maxGhosts;
    private int spawnRadius;
    private int playbackInterval;
    private int fadeSeconds; // fadeTicks / 20
    private int ghostOpacity; // 10-100 %, default 60 = old 0.60
    private int maxSavedClips;
    // Capture mode - Dynamic (default) / Random. Clip Duration is shared, no separate Random length.
    private GhostConfig.CaptureMode captureMode;
    private int randomMinGap;
    private int randomMaxGap;
    private Slider randomMinSlider;
    private Slider randomMaxSlider;
    // Fade particles - type button + amount slider. 0 = no particles.
    private GhostConfig.FadeParticle fadeParticle;
    private int particleCount;

    // Scrollbar state
    private int scrollOffset = 0;
    private boolean draggingScrollbar = false;
    private int dragGrabOffset = 0;
    private final List<AbstractWidget> scrollableWidgets = new ArrayList<>();
    private final List<Integer> scrollableBaseY = new ArrayList<>();
    private static final int CONTENT_TOP = 40;
    private static final int ROW_H = 24;
    private static final int GAP = 4;
    private static final int SCROLLBAR_WIDTH = 6;

    public GhostConfigScreen(Screen parent) {
        super(Component.literal("Ghost Recorder - Config"));
        this.parent = parent;
        this.autoRecord = GhostConfig.AUTO_RECORD.get();
        this.clipDuration = GhostConfig.CLIP_DURATION_SECONDS.get();
        this.maxGhosts = GhostConfig.MAX_GHOSTS.get();
        this.spawnRadius = GhostConfig.SPAWN_RADIUS.get();
        this.playbackInterval = GhostConfig.PLAYBACK_INTERVAL_SECONDS.get();
        this.fadeSeconds = GhostConfig.FADE_TICKS.get() / 20;
        this.ghostOpacity = GhostConfig.GHOST_OPACITY_PERCENT.get();
        // Clamp old values: old configs could have 10000, new max is 1001 = Unlimited
        int saved = GhostConfig.MAX_SAVED_CLIPS.get();
        this.maxSavedClips = Math.max(10, Math.min(1001, saved));
        try { this.captureMode = GhostConfig.CAPTURE_MODE.get(); } catch (Exception e) { this.captureMode = GhostConfig.CaptureMode.DYNAMIC; }
        if (this.captureMode == null) this.captureMode = GhostConfig.CaptureMode.DYNAMIC;
        try { this.randomMinGap = GhostConfig.RANDOM_MIN_GAP_SECONDS.get(); } catch (Exception e) { this.randomMinGap = 60; }
        try { this.randomMaxGap = GhostConfig.RANDOM_MAX_GAP_SECONDS.get(); } catch (Exception e) { this.randomMaxGap = 600; }
        try { this.fadeParticle = GhostConfig.FADE_PARTICLE.get(); } catch (Exception e) { this.fadeParticle = GhostConfig.FadeParticle.WHITE_ASH; }
        if (this.fadeParticle == null) this.fadeParticle = GhostConfig.FadeParticle.WHITE_ASH;
        try { this.particleCount = GhostConfig.PARTICLE_COUNT.get(); } catch (Exception e) { this.particleCount = 6; }
        this.particleCount = Math.max(0, Math.min(20, this.particleCount));
    }

    // 45s -> "45s", 90s -> "1m 30s", 300s -> "5m", 3600s -> "1h"
    private static String formatDuration(int seconds) {
        if (seconds < 60) return seconds + "s";
        if (seconds < 3600) {
            int m = seconds / 60;
            int s = seconds % 60;
            return s == 0 ? m + "m" : m + "m " + s + "s";
        }
        int h = seconds / 3600;
        int m = (seconds % 3600) / 60;
        int s = seconds % 60;
        String out = h + "h";
        if (m != 0) out += " " + m + "m";
        if (s != 0) out += " " + s + "s";
        return out;
    }

    private static class Slider extends AbstractSliderButton {
        private final int min;
        private final int max;
        private final String label;
        private final String suffix;
        private final IntConsumer onChange;
        private int valueInt;
        // If unlimitedAt == max (e.g. 1001), show "Unlimited" instead of the number
        private final int unlimitedAt;
        private final boolean formatAsDuration;

        Slider(int x, int y, int width, int height, String label, String suffix, int min, int max, int current, IntConsumer onChange) {
            this(x, y, width, height, label, suffix, min, max, current, onChange, -1, false);
        }

        // Duration sliders (Clip Duration, Spawn Every) - show "5m", "1h", etc.
        static Slider duration(int x, int y, int width, int height, String label, int min, int max, int current, IntConsumer onChange) {
            return new Slider(x, y, width, height, label, "", min, max, current, onChange, -1, true);
        }

        Slider(int x, int y, int width, int height, String label, String suffix, int min, int max, int current, IntConsumer onChange, int unlimitedAt) {
            this(x, y, width, height, label, suffix, min, max, current, onChange, unlimitedAt, false);
        }

        Slider(int x, int y, int width, int height, String label, String suffix, int min, int max, int current, IntConsumer onChange, int unlimitedAt, boolean formatAsDuration) {
            super(x, y, width, height, Component.empty(), (double) (current - min) / (double) (max - min));
            this.min = min;
            this.max = max;
            this.label = label;
            this.suffix = suffix;
            this.onChange = onChange;
            this.unlimitedAt = unlimitedAt;
            this.formatAsDuration = formatAsDuration;
            this.valueInt = current;
            this.updateMessage();
        }

        @Override
        protected void updateMessage() {
            if ((label.equals("Particle Quantity") || label.equals("Particle Amount")) && valueInt <= 0) {
                this.setMessage(Component.literal(label + ": Off (0)"));
            } else if (unlimitedAt != -1 && valueInt >= unlimitedAt) {
                this.setMessage(Component.literal(label + ": Unlimited"));
            } else if (formatAsDuration) {
                this.setMessage(Component.literal(label + ": " + formatDuration(valueInt)));
            } else {
                this.setMessage(Component.literal(label + ": " + valueInt + suffix));
            }
        }

        @Override
        protected void applyValue() {
            this.valueInt = min + (int) Math.round(this.value * (max - min));
            this.updateMessage();
            onChange.accept(valueInt);
        }
    }

    private static String fadeParticleName(GhostConfig.FadeParticle p) {
        if (p == null) return "White Ash";
        return switch (p) {
            case WHITE_ASH -> "White Ash";
            case ASH -> "Ash";
            case SOUL -> "Soul";
            case SOUL_FIRE_FLAME -> "Soul Fire Flame";
            case PORTAL -> "Portal";
            case ENCHANT -> "Enchant";
            case END_ROD -> "End Rod";
            case SMOKE -> "Smoke";
            case LARGE_SMOKE -> "Large Smoke";
            case CLOUD -> "Cloud";
            case SNOWFLAKE -> "Snowflake";
            case FLAME -> "Flame";
        };
    }

    private Button makeToggle(int x, int y, int w, int h, String label, boolean current, Consumer<Boolean> onToggle) {
        Button b = Button.builder(Component.literal(label + ": " + (current ? "ON" : "OFF")), btn -> {
            boolean isOn = btn.getMessage().getString().endsWith("ON");
            boolean newVal = !isOn;
            btn.setMessage(Component.literal(label + ": " + (newVal ? "ON" : "OFF")));
            onToggle.accept(newVal);
        }).bounds(x, y, w, h).build();
        return b;
    }

    private void addScrollable(AbstractWidget w, int baseY) {
        scrollableWidgets.add(w);
        scrollableBaseY.add(baseY);
        w.setY(baseY - scrollOffset);
        this.addRenderableWidget(w);
    }

    private int contentHeight() {
        if (scrollableBaseY.isEmpty()) return 0;
        int lastBase = scrollableBaseY.get(scrollableBaseY.size() - 1);
        return (lastBase - CONTENT_TOP) + ROW_H;
    }

    private int maxScroll() {
        // Visible area = from CONTENT_TOP to bottom of screen (Done/Reset are now in the list, not fixed)
        int visible = (this.height - 10) - CONTENT_TOP;
        return Math.max(0, contentHeight() - visible);
    }

    private void updateWidgetPositions() {
        for (int i = 0; i < scrollableWidgets.size(); i++) {
            var w = scrollableWidgets.get(i);
            int newY = scrollableBaseY.get(i) - scrollOffset;
            w.setY(newY);
            // Hide widgets scrolled above the title or below the screen so they can't overlap
            // or be clicked when they shouldn't be visible. Done/Reset are now in this list too.
            w.visible = newY >= CONTENT_TOP && newY <= this.height;
            // Random gap sliders are only active in Random mode (greyed in Dynamic).
            // This runs on every scroll, so it must respect that, not just set active = visible.
            if (w == randomMinSlider || w == randomMaxSlider) {
                w.active = w.visible && captureMode == GhostConfig.CaptureMode.RANDOM;
            } else {
                w.active = w.visible;
            }
        }
    }

    private void setScroll(int newScroll) {
        this.scrollOffset = Math.max(0, Math.min(maxScroll(), newScroll));
        updateWidgetPositions();
    }

    @Override
    protected void init() {
        scrollableWidgets.clear();
        scrollableBaseY.clear();
        int centerX = this.width / 2;
        int w = 300;
        int x = centerX - w / 2;
        int y = CONTENT_TOP;

        // Row 0: Auto Record toggle
        addScrollable(makeToggle(x, y, w, 20, "Auto Record", autoRecord, v -> autoRecord = v), y);
        y += ROW_H + GAP;
        // Row 1: Capture Mode toggle - Dynamic (default) / Random
        Button captureModeBtn = Button.builder(Component.literal("Capture Mode: " + (captureMode == GhostConfig.CaptureMode.RANDOM ? "Random" : "Dynamic")), btn -> {
            captureMode = captureMode == GhostConfig.CaptureMode.RANDOM ? GhostConfig.CaptureMode.DYNAMIC : GhostConfig.CaptureMode.RANDOM;
            btn.setMessage(Component.literal("Capture Mode: " + (captureMode == GhostConfig.CaptureMode.RANDOM ? "Random" : "Dynamic")));
            updateWidgetPositions();
        }).bounds(x, y, w, 20).build();
        addScrollable(captureModeBtn, y);
        y += ROW_H + GAP;
        // Row 2: Clip Duration slider 5-120s - shared between Dynamic and Random
        addScrollable(Slider.duration(x, y, w, 20, "Clip Duration", 5, 300, clipDuration, v -> clipDuration = v), y);
        y += ROW_H + GAP;
        // Row 3: Random Min Gap - Random only, greyed in Dynamic
        randomMinSlider = Slider.duration(x, y, w, 20, "Minimum Gap (Random)", 5, 3600, randomMinGap, v -> randomMinGap = v);
        addScrollable(randomMinSlider, y);
        y += ROW_H + GAP;
        // Row 4: Random Max Gap - Random only, greyed in Dynamic
        randomMaxSlider = Slider.duration(x, y, w, 20, "Maximum Gap (Random)", 5, 3600, randomMaxGap, v -> randomMaxGap = v);
        addScrollable(randomMaxSlider, y);
        y += ROW_H + GAP;
        // Row 5: Max Ghosts 1-5
        addScrollable(new Slider(x, y, w, 20, "Maximum Ghosts", "", 1, 200, maxGhosts, v -> maxGhosts = v, -1), y);
        y += ROW_H + GAP;
        // Row 6: Spawn Radius 16-256
        addScrollable(new Slider(x, y, w, 20, "Spawn Radius", " blocks", 16, 256, spawnRadius, v -> spawnRadius = v), y);
        y += ROW_H + GAP;
        // Row 7: Playback Interval 5-120s
        addScrollable(Slider.duration(x, y, w, 20, "Spawn Every", 5, 3600, playbackInterval, v -> playbackInterval = v), y);
        y += ROW_H + GAP;
        // Row 8: Fade Time 0-40s (maps to fadeTicks 0-800)
        addScrollable(new Slider(x, y, w, 20, "Fade Time", "s", 0, 40, fadeSeconds, v -> fadeSeconds = v), y);
        y += ROW_H + GAP;
        // Row 9: Ghost Opacity 10-100% - replaces hardcoded 0.60
        addScrollable(new Slider(x, y, w, 20, "Ghost Opacity", "%", 10, 100, ghostOpacity, v -> ghostOpacity = v), y);
        y += ROW_H + GAP;
        // Row 10: Fade Particle type - button cycles through the list, wraps around
        Button fadeParticleBtn = Button.builder(Component.literal("Fade Particle: " + fadeParticleName(fadeParticle)), btn -> {
            GhostConfig.FadeParticle[] all = GhostConfig.FadeParticle.values();
            int idx = 0;
            for (int i = 0; i < all.length; i++) if (all[i] == fadeParticle) idx = i;
            fadeParticle = all[(idx + 1) % all.length];
            btn.setMessage(Component.literal("Fade Particle: " + fadeParticleName(fadeParticle)));
        }).bounds(x, y, w, 20).build();
        addScrollable(fadeParticleBtn, y);
        y += ROW_H + GAP;
        // Row 11: Particle Amount 0-20, 0 = Off (ghost still fades via opacity)
        addScrollable(new Slider(x, y, w, 20, "Particle Quantity", "", 0, 20, particleCount, v -> particleCount = v, -1), y);
        y += ROW_H + GAP;
        // Row 12: Max Saved Clips 10-1001, 1001 = Unlimited - Unlimited Saves toggle removed
        addScrollable(new Slider(x, y, w, 20, "Maximum Saved Clips", "", 10, 1001, maxSavedClips, v -> maxSavedClips = v, 1001), y);
        y += ROW_H + GAP;

        // Gap before Done / Reset
        y += 8;

        // Row 13: Done - now part of the scrollable list, at the bottom of the settings
        // Previously it was fixed at height-50 and overlapped settings when scrolling
        Button doneBtn = Button.builder(Component.literal("Done"), btn -> {
            saveAndClose();
        }).bounds(centerX - 50, y, 100, 20).build();
        addScrollable(doneBtn, y);
        y += ROW_H + GAP;

        // Row 14: Reset to Defaults - also in the list, below Done
        Button resetBtn = Button.builder(Component.literal("Reset to Defaults"), btn -> {
            autoRecord = GhostConfig.AUTO_RECORD.getDefault();
            captureMode = GhostConfig.CAPTURE_MODE.getDefault();
            clipDuration = GhostConfig.CLIP_DURATION_SECONDS.getDefault();
            randomMinGap = GhostConfig.RANDOM_MIN_GAP_SECONDS.getDefault();
            randomMaxGap = GhostConfig.RANDOM_MAX_GAP_SECONDS.getDefault();
            maxGhosts = GhostConfig.MAX_GHOSTS.getDefault();
            spawnRadius = GhostConfig.SPAWN_RADIUS.getDefault();
            playbackInterval = GhostConfig.PLAYBACK_INTERVAL_SECONDS.getDefault();
            fadeSeconds = GhostConfig.FADE_TICKS.getDefault() / 20;
            ghostOpacity = GhostConfig.GHOST_OPACITY_PERCENT.getDefault();
            fadeParticle = GhostConfig.FADE_PARTICLE.getDefault();
            particleCount = GhostConfig.PARTICLE_COUNT.getDefault();
            maxSavedClips = GhostConfig.MAX_SAVED_CLIPS.getDefault();
            this.scrollOffset = 0;
            this.clearWidgets();
            this.init();
        }).bounds(centerX - 75, y, 150, 20).build();
        addScrollable(resetBtn, y);
        y += ROW_H + GAP;

        // Clamp scroll after rebuild (window resized)
        setScroll(scrollOffset);
    }

    private void saveAndClose() {
        GhostConfig.AUTO_RECORD.set(autoRecord);
        GhostConfig.CAPTURE_MODE.set(captureMode);
        GhostConfig.CLIP_DURATION_SECONDS.set(clipDuration);
        GhostConfig.RANDOM_MIN_GAP_SECONDS.set(randomMinGap);
        GhostConfig.RANDOM_MAX_GAP_SECONDS.set(randomMaxGap);
        GhostConfig.MAX_GHOSTS.set(maxGhosts);
        GhostConfig.SPAWN_RADIUS.set(spawnRadius);
        GhostConfig.PLAYBACK_INTERVAL_SECONDS.set(playbackInterval);
        GhostConfig.FADE_TICKS.set(fadeSeconds * 20);
        GhostConfig.GHOST_OPACITY_PERCENT.set(ghostOpacity);
        GhostConfig.FADE_PARTICLE.set(fadeParticle);
        GhostConfig.PARTICLE_COUNT.set(particleCount);
        GhostConfig.MAX_SAVED_CLIPS.set(maxSavedClips);
        try {
            GhostConfig.SPEC.save();
        } catch (Exception ignored) {}
// No chat message on save - settings still save, just silently.
        Minecraft mc = Minecraft.getInstance();
        mc.setScreen(parent);
    }

    @Override
    public void onClose() {
        saveAndClose();
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (maxScroll() > 0) {
            // scrollY > 0 = scroll up, < 0 = scroll down
            setScroll(scrollOffset - (int) (scrollY * 20));
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        // Click on scrollbar thumb = start dragging
        if (button == 0 && maxScroll() > 0) {
            int trackX = this.width - 14;
            int trackTop = CONTENT_TOP;
            int trackBottom = this.height - 10;
            int trackH = trackBottom - trackTop;
            if (mouseX >= trackX - 2 && mouseX <= trackX + SCROLLBAR_WIDTH + 2 && mouseY >= trackTop && mouseY <= trackBottom) {
                int thumbH = Math.max(20, (int) ((float) (trackH) * (float) (trackH) / (float) (trackH + maxScroll())));
                int thumbY = trackTop + (maxScroll() == 0 ? 0 : (int) ((float) scrollOffset / (float) maxScroll() * (float) (trackH - thumbH)));
                if (mouseY >= thumbY && mouseY <= thumbY + thumbH) {
                    draggingScrollbar = true;
                    dragGrabOffset = (int) mouseY - thumbY;
                    return true;
                } else {
                    // Click on track = page up/down
                    setScroll(mouseY < thumbY ? scrollOffset - 60 : scrollOffset + 60);
                    return true;
                }
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (draggingScrollbar && maxScroll() > 0) {
            int trackTop = CONTENT_TOP;
            int trackBottom = this.height - 10;
            int trackH = trackBottom - trackTop;
            int thumbH = Math.max(20, (int) ((float) (trackH) * (float) (trackH) / (float) (trackH + maxScroll())));
            int newThumbY = (int) mouseY - dragGrabOffset;
            int newScroll = (int) ((float) (newThumbY - trackTop) / (float) (trackH - thumbH) * (float) maxScroll());
            setScroll(newScroll);
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        draggingScrollbar = false;
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public void render(GuiGraphics gfx, int mouseX, int mouseY, float partialTick) {
        this.renderBackground(gfx, mouseX, mouseY, partialTick);
        gfx.drawCenteredString(this.font, this.title, this.width / 2, 12, 0xFFFFFF);
        super.render(gfx, mouseX, mouseY, partialTick);
        gfx.drawCenteredString(this.font, this.title, this.width / 2, 12, 0xFFFFFF);
        if (maxScroll() > 0) {
            int trackX = this.width - 14;
            int trackTop = CONTENT_TOP;
            int trackBottom = this.height - 10;
            int trackH = trackBottom - trackTop;
            // Track
            gfx.fill(trackX, trackTop, trackX + SCROLLBAR_WIDTH, trackBottom, 0xFF222222);
            gfx.fill(trackX, trackTop, trackX + SCROLLBAR_WIDTH, trackTop + 1, 0xFF555555);
            // Thumb
            int thumbH = Math.max(20, (int) ((float) trackH * (float) trackH / (float) (trackH + maxScroll())));
            int thumbY = trackTop + (int) ((float) scrollOffset / (float) maxScroll() * (float) (trackH - thumbH));
            int thumbColor = draggingScrollbar ? 0xFFAAAAAA : 0xFF888888;
            gfx.fill(trackX, thumbY, trackX + SCROLLBAR_WIDTH, thumbY + thumbH, thumbColor);
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}


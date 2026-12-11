package com.reg_the_galah.ghostrecorder.client;

import com.reg_the_galah.ghostrecorder.GhostClipStorage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;

// Manual clips GUI - M key.
// Lists ghostrecorder/manual_clips/ newest first.
// Play = spawn at ORIGINAL location (ClientHandler.playManualClipAtOriginalLocation).
// Rename = optional custom name. Default = timestamp filename (no custom name).
// Empty rename clears custom name back to timestamp default.
// Delete = delete file from disk, never auto-pruned otherwise.
public class GhostManualScreen extends Screen {
    private final Screen parent;
    private List<GhostClipStorage.ManualInfo> infos = List.of();
    private int selected = -1;
    private int scroll = 0;
    private static final int ROW_H = 24;
    private static final int LIST_TOP = 40;
    // LIST_BOTTOM was fixed 180 - on small windows it collided with the rename box / buttons.
    // Now dynamic: list always ends 110px above the bottom, so there is always a gap for the controls.

    private Button playBtn;
    private Button renameBtn;
    private Button deleteBtn;
    private Button doneBtn;
    private EditBox renameBox;
    private Button saveRenameBtn;
    private Button cancelRenameBtn;
    private boolean renaming = false;
    private boolean confirmingDelete = false;

    public GhostManualScreen(Screen parent) {
        super(Component.literal("Manual Recordings"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        super.init();
        refreshList();
        int cx = this.width / 2;
        int btnY = this.height - 40;
        playBtn = Button.builder(Component.literal("Play at Original Location"), b -> onPlay())
                .bounds(cx - 150, btnY - 30, 145, 20).build();
        renameBtn = Button.builder(Component.literal("Rename"), b -> onRenameStart())
                .bounds(cx + 5, btnY - 30, 145, 20).build();
        deleteBtn = Button.builder(Component.literal("Delete"), b -> onDelete())
                .bounds(cx - 150, btnY, 145, 20).build();
        doneBtn = Button.builder(Component.literal("Done"), b -> onClose())
                .bounds(cx + 5, btnY, 145, 20).build();
        this.addRenderableWidget(playBtn);
        this.addRenderableWidget(renameBtn);
        this.addRenderableWidget(deleteBtn);
        this.addRenderableWidget(doneBtn);

        // Rename controls reuse the SAME two rows as the main buttons (btnY-30 and btnY).
        // Before: renameBox at btnY-60, Save/Cancel at btnY-35, main at btnY-30 -> 15px overlap, exactly what the screenshot showed.
        // Now: they sit in the same slots, and syncRenameVisibility() hides the main buttons while renaming.
        renameBox = new EditBox(this.font, cx - 150, btnY - 30, 300, 20, Component.literal("New name"));
        renameBox.setMaxLength(40);
        renameBox.setVisible(false);
        this.addRenderableWidget(renameBox);

        saveRenameBtn = Button.builder(Component.literal("Save Name"), b -> onRenameSave())
                .bounds(cx - 150, btnY, 145, 20).build();
        saveRenameBtn.visible = false;
        this.addRenderableWidget(saveRenameBtn);

        cancelRenameBtn = Button.builder(Component.literal("Cancel"), b -> onRenameCancel())
                .bounds(cx + 5, btnY, 145, 20).build();
        cancelRenameBtn.visible = false;
        this.addRenderableWidget(cancelRenameBtn);

        syncRenameVisibility();
        updateButtons();
    }

    private void refreshList() {
        try {
            infos = GhostClipStorage.listManualInfos();
        } catch (Exception e) {
            infos = List.of();
        }
        if (infos.isEmpty()) selected = -1;
        else if (selected < 0 || selected >= infos.size()) selected = 0;
        if (selected >= 0 && selected < scroll) scroll = selected;
        if (selected >= scroll + visibleRows()) scroll = Math.max(0, selected - visibleRows() + 1);
    }

    private int listBottom() {
        return Math.max(LIST_TOP + ROW_H, this.height - 110);
    }

    private int visibleRows() {
        return Math.max(1, (listBottom() - LIST_TOP) / ROW_H);
    }

    // Single place that swaps main buttons <-> rename controls. Never show both at once.
    private void syncRenameVisibility() {
        boolean showRename = renaming;
        if (playBtn != null) playBtn.visible = !showRename;
        if (renameBtn != null) renameBtn.visible = !showRename;
        if (deleteBtn != null) deleteBtn.visible = !showRename;
        if (doneBtn != null) doneBtn.visible = !showRename;
        if (renameBox != null) renameBox.setVisible(showRename);
        if (saveRenameBtn != null) saveRenameBtn.visible = showRename;
        if (cancelRenameBtn != null) cancelRenameBtn.visible = showRename;
        if (showRename && renameBox != null) renameBox.setFocused(true);
    }

    private void updateButtons() {
        boolean has = selected >= 0 && selected < infos.size();
        syncRenameVisibility();
        playBtn.active = has && !renaming;
        renameBtn.active = has && !renaming;
        deleteBtn.active = has && !renaming;
        if (confirmingDelete) {
            deleteBtn.setMessage(Component.literal("Confirm Delete? Click again"));
        } else {
            deleteBtn.setMessage(Component.literal("Delete"));
        }
    }

    private void onPlay() {
        if (selected < 0 || selected >= infos.size()) return;
        var info = infos.get(selected);
        Minecraft mc = Minecraft.getInstance();
        // Close GUI first so ghost is visible, then play
        mc.setScreen(parent);
        ClientHandler.playManualFile(mc, info.file());
    }

    private void onRenameStart() {
        if (selected < 0 || selected >= infos.size()) return;
        renaming = true;
        confirmingDelete = false;
        var info = infos.get(selected);
        renameBox.setValue(info.customName() != null ? info.customName() : "");
        // setFocused(true) also selects the text in EditBox, so typing replaces it - matches vanilla rename behaviour
        renameBox.setFocused(true);
        updateButtons();
    }

    private void onRenameSave() {
        if (selected < 0 || selected >= infos.size()) return;
        var info = infos.get(selected);
        String newName = renameBox.getValue() == null ? "" : renameBox.getValue().trim();
        Minecraft mc = Minecraft.getInstance();
        try {
            var provider = mc.level != null ? mc.level.registryAccess() : null;
            // If in menu (no level), rename needs provider for NBT rewrite - use level if available, else just rename file via fallback
            // GhostClipStorage.renameManual needs provider only for NBT write, but it reads NBT directly.
            // We pass provider if we have it, else it still works because renameManual re-reads NBT without provider for header.
            // Actually renameManual reads NBT via NbtIo, not via provider, so provider is only for safety - pass null if no level.
            // Our storage renameManual signature takes provider, but it does not use it for frame parsing - it just rewrites header.
            // To keep it simple, if mc.level is null, we still call rename with null provider - storage handles it.
            GhostClipStorage.renameManual(info.file(), newName, provider);
        } catch (Exception ex) {
            System.out.println("[Ghost] Rename failed: " + ex.getMessage());
        }
        renaming = false;
        refreshList();
        updateButtons();
    }

    private void onRenameCancel() {
        renaming = false;
        confirmingDelete = false;
        updateButtons();
    }

    private void onDelete() {
        if (selected < 0 || selected >= infos.size()) return;
        if (!confirmingDelete) {
            confirmingDelete = true;
            updateButtons();
            return;
        }
        var info = infos.get(selected);
        GhostClipStorage.deleteManual(info.file());
        confirmingDelete = false;
        refreshList();
        // Keep selection in bounds
        if (selected >= infos.size()) selected = infos.size() - 1;
        updateButtons();
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.render(graphics, mouseX, mouseY, partialTick);
        int cx = this.width / 2;
        graphics.drawCenteredString(this.font, Component.literal("Manual Recordings - R to record, G to play last, M to open"), cx, 12, 0xFFFFFF);
        graphics.drawCenteredString(this.font, Component.literal("Play spawns at ORIGINAL location. Rename is optional - empty = timestamp default."), cx, 24, 0xAAAAAA);
        if (infos.isEmpty()) {
            graphics.drawCenteredString(this.font, Component.literal("No manual recordings yet. Press R to start one."), cx, 90, 0xFFFFFF);
            return;
        }
        int listX = cx - 180;
        int listW = 360;
        int rows = visibleRows();
        for (int i = 0; i < rows; i++) {
            int idx = scroll + i;
            if (idx >= infos.size()) break;
            var info = infos.get(idx);
            int y = LIST_TOP + i * ROW_H;
            // Highlight selected
            if (idx == selected) {
                graphics.fill(listX, y, listX + listW, y + ROW_H - 2, 0x8800AAFF);
            }
            String title = info.customName() != null && !info.customName().isBlank() ? info.customName() : formatTs(info.timestamp());
            double secs = info.frameCount() / 20.0;
            String line1 = title + "  (" + String.format("%.1f", secs) + "s, " + info.frameCount() + " frames)";
            String dim = info.dimension().replace("minecraft:", "");
            String line2 = dim + (info.serverName().isEmpty() ? "" : " - " + info.serverName()) + (info.ownerName().isEmpty() ? "" : " - " + info.ownerName());
            graphics.drawString(this.font, line1, listX + 6, y + 3, 0xFFFFFF, false);
            graphics.drawString(this.font, line2, listX + 6, y + 13, 0xAAAAAA, false);
        }
        // Scroll hint - sits just below the list, above the rename label / buttons (no overlap now that listBottom is dynamic)
        if (infos.size() > rows) {
            graphics.drawString(this.font, "Scroll: " + (scroll + 1) + "-" + Math.min(infos.size(), scroll + rows) + " of " + infos.size(), listX, listBottom() + 4, 0xAAAAAA, false);
        }
        if (renaming) {
            graphics.drawCenteredString(this.font, Component.literal("New name (empty = timestamp default, max 40 chars):"), cx, renameBox.getY() - 12, 0xFFFFFF);
        }
    }

    private String formatTs(long ts) {
        try {
            return DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").format(LocalDateTime.ofInstant(Instant.ofEpochMilli(ts), ZoneId.systemDefault()));
        } catch (Exception e) { return String.valueOf(ts); }
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        // While renaming, list clicks are ignored - otherwise clicking another clip mid-rename
        // would change `selected` and Save would rename the wrong file.
        if (renaming) {
            return super.mouseClicked(mouseX, mouseY, button);
        }
        // Click in list = select
        int cx = this.width / 2;
        int listX = cx - 180;
        int listW = 360;
        if (mouseX >= listX && mouseX <= listX + listW && mouseY >= LIST_TOP && mouseY < listBottom() && button == 0) {
            int idx = scroll + (int)((mouseY - LIST_TOP) / ROW_H);
            if (idx >= 0 && idx < infos.size()) {
                selected = idx;
                confirmingDelete = false;
                updateButtons();
                return true;
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (scrollY < 0 && scroll < Math.max(0, infos.size() - visibleRows())) scroll++;
        else if (scrollY > 0 && scroll > 0) scroll--;
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public void onClose() {
        Minecraft.getInstance().setScreen(parent);
    }

    @Override
    public boolean isPauseScreen() { return false; }
}


package dev.mcaicore.fabric;

import dev.mcaicore.ControlManager;
import dev.mcaicore.ControlOwner;
import dev.mcaicore.CoreEngine;
import dev.mcaicore.GuardPlan;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.client.gui.GuiGraphicsExtractor;

/**
 * Lightweight native HUD overlay for Minecraft AI Core.
 * Renders live autonomy, control ownership, mission progress, and Guard status
 * according to the persisted {@link AiCoreConfig} HUD settings.
 */
final class AiCoreHudOverlay {
    private static final int PADDING = 5;
    private static final int MARGIN = 6;
    private static final int LINE_HEIGHT = 10;

    private static final int COLOR_TITLE = 0xFF7CE8FF;
    private static final int COLOR_OK = 0xFF7CFC9A;
    private static final int COLOR_WARN = 0xFFFFD369;
    private static final int COLOR_DANGER = 0xFFFF6B6B;
    private static final int COLOR_TEXT = 0xFFE8EEF5;
    private static final int COLOR_MUTED = 0xFFB0BCC8;

    record HudLine(String text, int color) { }

    private final AiCoreGuiController controller;

    AiCoreHudOverlay(AiCoreGuiController controller) {
        this.controller = Objects.requireNonNull(controller, "controller");
    }

    void extractRenderState(GuiGraphicsExtractor graphics, DeltaTracker deltaTracker) {
        Minecraft client = Minecraft.getInstance();
        if (client == null || client.player == null || client.level == null) return;
        if (client.gui != null && client.gui.screen() instanceof AiCoreGuiScreen) return;

        AiCoreConfig config = controller.config();
        if (!config.hudEnabled()) return;

        AiCoreGuiController.LiveSnapshot snap = controller.snapshot();
        Font font = client.font;
        int screenW = graphics.guiWidth();
        int screenH = graphics.guiHeight();
        int contentWidth = screenW - 2 * (MARGIN + PADDING);
        int maxRows = (screenH - 2 * (MARGIN + PADDING) - 44) / LINE_HEIGHT;
        if (contentWidth < 1 || maxRows < 1) return;
        record Row(FormattedCharSequence text, int color) {}
        List<Row> rows = new ArrayList<>();
        int maxWidth = 0;
        for (HudLine line : buildLines(config, snap)) {
            var wrapped = font.split(Component.literal(line.text()), contentWidth);
            if (rows.size() + wrapped.size() > maxRows) {
                if (rows.size() < maxRows) {
                    var more = Component.literal(HudText.text("more")).getVisualOrderText();
                    if (font.width(more) <= contentWidth) {
                        rows.add(new Row(more, COLOR_MUTED));
                        maxWidth = Math.max(maxWidth, font.width(more));
                    }
                }
                break;
            }
            for (var row : wrapped) {
                rows.add(new Row(row, line.color()));
                maxWidth = Math.max(maxWidth, font.width(row));
            }
        }
        if (rows.isEmpty()) return;
        int boxWidth = maxWidth + PADDING * 2;
        int boxHeight = rows.size() * LINE_HEIGHT + PADDING * 2 - 2;

        int x = switch (config.hudPosition()) {
            case TOP_LEFT, BOTTOM_LEFT -> MARGIN;
            case TOP_RIGHT, BOTTOM_RIGHT -> Math.max(MARGIN, screenW - boxWidth - MARGIN);
        };
        int y = switch (config.hudPosition()) {
            case TOP_LEFT, TOP_RIGHT -> MARGIN;
            case BOTTOM_LEFT, BOTTOM_RIGHT -> Math.max(MARGIN, screenH - boxHeight - 44);
        };

        int alpha = Math.round(config.hudBackgroundOpacity() * 2.55f);
        if (alpha > 0) {
            int bgColor = (alpha << 24) | 0x0D131A;
            graphics.fill(x, y, x + boxWidth, y + boxHeight, bgColor);
            int borderColor = ((Math.min(255, alpha + 50)) << 24) | borderRgb(snap);
            graphics.outline(x, y, boxWidth, boxHeight, borderColor);
        }

        int lineY = y + PADDING;
        for (Row line : rows) {
            graphics.text(font, line.text(), x + PADDING, lineY, line.color());
            lineY += LINE_HEIGHT;
        }
    }

    static List<HudLine> buildLines(AiCoreConfig config, AiCoreGuiController.LiveSnapshot snap) {
        List<HudLine> lines = new ArrayList<>();
        String warning = NavFlightRecorder.warning();
        if (warning != null) lines.add(new HudLine(warning, COLOR_DANGER));
        int headerColor = snap.hold() == ControlManager.HumanHold.EMERGENCY_STOP
                ? COLOR_DANGER : !config.autonomyEnabled() ? COLOR_WARN : COLOR_TITLE;
        lines.add(new HudLine(HudText.text("header", HudText.toggle(config.autonomyEnabled()),
                HudText.state(snap.owner())), headerColor));

        if (snap.hold() != ControlManager.HumanHold.NONE) {
            lines.add(new HudLine(HudText.text("hold", HudText.state(snap.hold())), COLOR_DANGER));
        } else if (snap.engineStatus() == CoreEngine.Status.AWAITING_EXPLICIT_COMMAND
                || snap.engineStatus() == CoreEngine.Status.BLOCKED) {
            lines.add(new HudLine(HudText.text("status", HudText.state(snap.engineStatus())), COLOR_WARN));
        }

        int missionColor = snap.activeTaskId() != null || snap.c4SequenceActive() ? COLOR_OK : COLOR_TEXT;
        lines.add(new HudLine(HudText.text("mission", mission(snap)), missionColor));

        if (snap.guardMode() != CoreEngine.GuardMode.NONE || snap.guardAction() != GuardPlan.Action.NONE
                || snap.threatPresent() || !config.survivalGuardEnabled()) {
            String guardText = HudText.text("guard_details", HudText.state(snap.guardMode()),
                    HudText.state(snap.guardAction()), HudText.reasonSuffix(snap.guardReason()));
            if (!config.survivalGuardEnabled()) {
                guardText = snap.guardMode() == CoreEngine.GuardMode.NONE && snap.guardAction() == GuardPlan.Action.NONE
                        && !snap.threatPresent() ? HudText.text("critical")
                        : HudText.text("guard_critical", guardText);
            }
            int guardColor = snap.threatPresent() || snap.guardMode() != CoreEngine.GuardMode.NONE
                    ? COLOR_WARN : COLOR_MUTED;
            lines.add(new HudLine(HudText.text("guard", guardText), guardColor));
        }

        if (config.hudDetailed()) {
            lines.add(new HudLine(HudText.text("engine", snap.controlEpoch(), HudText.state(snap.engineStatus()),
                    HudText.text(snap.autonomousReady() ? "yes" : "no")), COLOR_MUTED));
            lines.add(new HudLine(HudText.text("navigation",
                    HudText.state(snap.baritonePathing() ? "PATHING" : snap.baritoneGoalActive() ? "GOAL" : "IDLE"),
                    HudText.toggle(snap.baritoneLiveAllowSprint()), HudText.state(snap.baritoneScopeOwner())), COLOR_MUTED));
            lines.add(new HudLine(HudText.text("settings", HudText.toggle(config.backgroundAutonomy()),
                    HudText.toggle(snap.bridgeEstopAvailable()), HudText.toggle(config.openScreenAutonomy()),
                    HudText.toggle(config.protectStructures())), COLOR_MUTED));
            String home = snap.homeCoords() == null ? HudText.text("home_unset")
                    : HudText.text("home_position", snap.homeCoords(), HudText.text(snap.atHome()
                            ? "home_here" : snap.homeVerified() ? "home_safe" : "home_unsafe"));
            lines.add(new HudLine(HudText.text("home", home), COLOR_MUTED));
        }
        return lines;
    }

    static String mission(AiCoreGuiController.LiveSnapshot snap) {
        if (snap.universalGoalSummary() != null && !snap.universalGoalSummary().isBlank()) {
            return snap.universalGoalSummary();
        }
        if (snap.c4SequenceActive()) {
            return HudText.text("sequence", snap.c4SequenceId() == null ? "" : snap.c4SequenceId(),
                    HudText.state(snap.c4Phase()), snap.progressConfirmed(),
                    Math.max(snap.progressTarget(), dev.mcaicore.C4OakMission.REQUIRED), snap.c4SequenceQueued());
        }
        var phase = snap.c4Phase();
        if (phase != dev.mcaicore.C4OakMission.Phase.IDLE && (snap.activeTaskId() != null
                || switch (phase) { case SUCCEEDED, FAILED, CANCELLED -> true; default -> false; })) {
            int target = snap.progressTarget() > 0 ? snap.progressTarget() : dev.mcaicore.C4OakMission.REQUIRED;
            return HudText.text("oak", HudText.state(phase), snap.progressConfirmed(), target,
                    HudText.reasonSuffix(snap.c4Reason()));
        }
        if (snap.activeTaskId() != null) {
            return HudText.text("mining", HudText.name("block", snap.targetBlockId()), snap.progressConfirmed(),
                    snap.progressTarget());
        }
        if (snap.lastTaskOutcome() != null && !snap.lastTaskOutcome().isBlank()) {
            return HudText.text("last", HudText.state(snap.lastTaskOutcome()), HudText.reasonSuffix(snap.lastTaskReason()));
        }
        return HudText.state("IDLE");
    }

    private static int borderRgb(AiCoreGuiController.LiveSnapshot snap) {
        if (snap.hold() == ControlManager.HumanHold.EMERGENCY_STOP) return 0xFF5555;
        if (snap.owner() == ControlOwner.GUARD || snap.threatPresent()) return 0xFFAA33;
        if (snap.owner() == ControlOwner.AGENT) return 0x55DD88;
        return 0x4E7A99;
    }
}

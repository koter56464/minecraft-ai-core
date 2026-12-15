package dev.mcaicore.fabric;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;

import static dev.mcaicore.fabric.ManualTestRunner.ui;

final class ManualTestReview extends AiCoreConfigScreen {
    private final ManualTestRunner runner;
    private int x, y, w;
    private Button next, repeat;

    ManualTestReview(ManualTestRunner runner) {
        super(ui("review.title"));
        this.runner = runner;
    }

    @Override protected void init() {
        w = Math.min(310, width - 16);
        x = (width - w) / 2;
        y = Math.max(6, (height - 127) / 2);
        int cell = (w - 4) / 2;
        button("PASS", x, y + 44, cell, () -> verdict(ManualTestEvidence.Manual.PASS));
        button("FAIL", x + cell + 4, y + 44, cell, () -> verdict(ManualTestEvidence.Manual.FAIL));
        repeat = button("repeat", x, y + 68, cell, runner::repeat);
        next = button("next", x + cell + 4, y + 68, cell, runner::next);
        button("SKIP", x, y + 92, cell, () -> verdict(ManualTestEvidence.Manual.SKIP));
        button("tests", x + cell + 4, y + 92, cell, runner::openCatalog);
        tick();
    }

    private void verdict(ManualTestEvidence.Manual result) {
        runner.reviewGrade(result);
        if (minecraft.gui.screen() == this) tick();
    }

    private Button button(String key, int left, int top, int width, Runnable action) {
        return addRenderableWidget(Button.builder(ui("button." + key), b -> action.run())
                .bounds(left, top, width, 20).build());
    }

    @Override public void tick() {
        if (!runner.allowed()) {
            onClose();
            return;
        }
        var attempt = runner.selectedAttempt();
        next.visible = runner.hasNext() && attempt != null && attempt.manual != null;
        next.active = next.visible && runner.canStart();
        repeat.active = runner.canStart();
    }

    @Override public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        graphics.fill(x - 5, y - 5, x + w + 5, y + 118, 0xee10161e);
        graphics.outline(x - 5, y - 5, w + 10, 123, 0xff3e637f);
    }

    @Override public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        super.extractRenderState(graphics, mouseX, mouseY, delta);
        line(graphics, runner.selected().title(), y, 0xff7ce8ff);
        var attempt = runner.selectedAttempt();
        if (attempt != null) {
            var verdict = attempt.manual == null ? ui("review.title") : ui("button." + attempt.manual);
            line(graphics, verdict, y + 12, 0xffe6edf5);
        }
        if (runner.sequencing()) {
            line(graphics, ui("review.progress", runner.positionInSequence(), runner.runnableScenarios().size()),
                    y + 24, 0xffaebecd);
        } else if (!runner.canStart()) {
            line(graphics, runner.feedback(), y + 24, 0xffaebecd);
        }
    }

    private void line(GuiGraphicsExtractor graphics, Component content, int top, int color) {
        graphics.text(font, font.plainSubstrByWidth(content.getString(), w), x, top, color);
    }
}

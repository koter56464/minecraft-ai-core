package dev.mcaicore.fabric;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

final class ManualTestScreen extends AiCoreConfigScreen {
    private static final int LIGHT = 0xffe6edf5;
    private static final int MUTED = 0xffaebecd;
    final ManualTestRunner runner;
    private CycleButton<ManualTestCatalog.Scenario> choice;
    private Button start, stop, repeat, next, pass, fail, skip, notes, previousPage, nextPage;
    private int x, y, w, textLines, page;
    private List<FormattedCharSequence> instructions = List.of();

    ManualTestScreen(ManualTestRunner runner) {
        super(Component.literal("Test Controller"));
        this.runner = runner;
    }

    @Override protected void init() {
        w = Math.min(436, width - 18);
        x = (width - w) / 2;
        y = Math.max(4, (height - 252) / 2);
        int right = x + w;
        choice = addRenderableWidget(CycleButton.builder(
                        (ManualTestCatalog.Scenario s) -> Component.literal(
                                s.automated() ? s.label() : s.id() + (s.id().startsWith("R5/") || s.id().startsWith("PLAY/") ? "  " + s.label() : "")),
                        runner.selected())
                .withValues(runner.scenarios())
                .displayOnlyValue()
                .create(x, y + 18, w - 68, 20, Component.literal("Scenario"), (button, s) -> select(s)));
        button("Close", right - 64, y + 18, 64, this::onClose);

        int cell = (w - 12) / 4;
        start = button("Start", x, y + 64, cell, runner::start);
        stop = button("Stop", x + cell + 4, y + 64, cell, () -> runner.stop("MANUAL_STOP"));
        repeat = button("Repeat", x + 2 * (cell + 4), y + 64, cell, runner::start);
        next = button("Next test", x + 3 * (cell + 4), y + 64, cell, this::nextTest);

        cell = (w - 8) / 3;
        pass = button("PASS", x, y + 88, cell, () -> runner.grade(ManualTestEvidence.Manual.PASS));
        fail = button("FAIL", x + cell + 4, y + 88, cell, () -> runner.grade(ManualTestEvidence.Manual.FAIL));
        skip = button("SKIP", x + 2 * (cell + 4), y + 88, cell, () -> runner.grade(ManualTestEvidence.Manual.SKIP));

        notes = button("Chat notes", x, y + 112, cell, runner::toggleNotes);
        button("Get controller", x + cell + 4, y + 112, cell, runner::giveController);
        button("Export ZIP", x + 2 * (cell + 4), y + 112, cell, runner::export);

        int bottom = Math.min(height - 25, y + 225);
        textLines = Math.max(1, (bottom - y - 151) / 10);
        previousPage = button("<", right - 48, bottom, 22, () -> page--);
        nextPage = button(">", right - 22, bottom, 22, () -> page++);
        layoutInstructions();
        updateButtons();
    }

    private Button button(String text, int x, int y, int width, Runnable clicked) {
        return addRenderableWidget(Button.builder(Component.literal(text), button -> clicked.run())
                .bounds(x, y, width, 20).build());
    }

    private void select(ManualTestCatalog.Scenario scenario) {
        runner.select(scenario);
        page = 0;
        layoutInstructions();
    }

    private void nextTest() {
        var list = runner.scenarios();
        int nextIndex = list.indexOf(runner.selected()) + 1;
        if (nextIndex == list.size()) return;
        var scenario = list.get(nextIndex);
        choice.setValue(scenario);
        select(scenario);
    }

    private void layoutInstructions() {
        var scenario = runner.selected();
        var lines = new ArrayList<FormattedCharSequence>();
        String description = scenario.automated() ? scenario.instructions() :
                "Manual steps on the disposable test pad. Source: " + scenario.source() + "\n\n" + scenario.instructions();
        for (String line : description.split("\n", -1)) {
            if (line.isEmpty()) lines.add(FormattedCharSequence.EMPTY);
            else lines.addAll(font.split(Component.literal(line), w));
        }
        instructions = List.copyOf(lines);
        page = Math.clamp(page, 0, pageCount() - 1);
    }

    private int pageCount() { return Math.max(1, (instructions.size() + textLines - 1) / textLines); }

    private void updateButtons() {
        var attempt = runner.selectedAttempt();
        choice.active = !runner.isRunning();
        start.active = runner.canStart();
        repeat.active = start.active && attempt != null;
        stop.active = runner.isRunning();
        next.active = choice.active && runner.scenarios().indexOf(runner.selected()) < runner.scenarios().size() - 1;
        pass.active = attempt != null && attempt.phase != ManualTestEvidence.Phase.PREPARING;
        fail.active = pass.active;
        skip.active = attempt == null || pass.active;
        previousPage.active = page > 0;
        nextPage.active = page + 1 < pageCount();
        notes.setMessage(Component.literal(runner.notesEnabled() ? "Chat notes: ON" : "Chat notes: OFF"));
    }

    @Override public void tick() {
        if (!runner.allowed()) {
            onClose();
            return;
        }
        updateButtons();
    }

    @Override public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        super.extractRenderState(graphics, mouseX, mouseY, delta);
        graphics.text(font, "Test Controller", x, y + 4, 0xff7ce8ff);
        var attempt = runner.selectedAttempt();
        String auto = attempt == null ? "—" : attempt.automatic.name();
        String manual = attempt == null || attempt.manual == null ? "—" : attempt.manual.name();
        String phase = attempt == null ? "READY" : attempt.phase.name();
        line(graphics, phase + "   Auto " + auto + "   Manual " + manual, y + 42, LIGHT, w);
        line(graphics, runner.feedback(), y + 53, MUTED, w);
        for (int i = 0; i < textLines && page * textLines + i < instructions.size(); i++) {
            graphics.text(font, instructions.get(page * textLines + i), x, y + 140 + i * 10, LIGHT);
        }
        int bottom = Math.min(height - 25, y + 225);
        line(graphics, "Instructions " + (page + 1) + "/" + pageCount(), bottom + 6, MUTED, w - 52);
    }

    private void line(GuiGraphicsExtractor graphics, String text, int top, int color, int maxWidth) {
        graphics.text(font, font.plainSubstrByWidth(text, maxWidth), x, top, color);
    }
}

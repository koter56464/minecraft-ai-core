package dev.mcaicore.fabric;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.ObjectSelectionList;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

import static dev.mcaicore.fabric.ManualTestCatalog.Category;
import static dev.mcaicore.fabric.ManualTestRunner.ui;

final class ManualTestScreen extends AiCoreConfigScreen {
    private static final int PANEL = 0xd810161e;
    private static final int BORDER = 0xff3e637f;
    private static final int ACCENT = 0xff7ce8ff;
    private static final int LIGHT = 0xffe6edf5;
    private static final int MUTED = 0xffaebecd;
    final ManualTestRunner runner;
    private ScenarioList list;
    private EditBox search;
    private Category category = Category.ALL;
    private String query = "";
    private Button start, stop, repeat, pass, fail, skip, notes;
    private int x, w, footer;

    ManualTestScreen(ManualTestRunner runner) {
        super(ui("title"));
        this.runner = runner;
    }

    @Override protected void init() {
        w = Math.min(530, width - 18);
        x = (width - w) / 2;
        footer = Math.max(85, height - 118);
        int right = x + w;
        int filterWidth = Math.min(122, w / 3);
        button("close", right - 70, 5, 70, this::onClose);
        search = addRenderableWidget(new EditBox(font, x, 29, w - filterWidth - 4, 20, ui("search")));
        search.setHint(ui("search"));
        search.setMaxLength(80);
        search.setValue(query);
        var categories = CycleButton.builder((Category value) -> ui("category." + value.name()), category)
                .withValues(Category.values()).displayOnlyValue()
                .create(right - filterWidth, 29, filterWidth, 20, ui("category"),
                        (button, value) -> {
                            category = value;
                            filter(false);
                        });
        addRenderableWidget(categories);
        list = addRenderableWidget(new ScenarioList(Math.max(28, footer - 57)));
        search.setResponder(value -> {
            query = value;
            filter(false);
        });
        filter(true);

        int cell = (w - 8) / 3;
        start = button("start", x, footer + 52, cell, runner::start);
        stop = button("stop", x + cell + 4, footer + 52, cell, () -> runner.stop("MANUAL_STOP"));
        repeat = button("repeat", x + 2 * (cell + 4), footer + 52, cell, runner::start);
        pass = button("PASS", x, footer + 73, cell, () -> runner.grade(ManualTestEvidence.Manual.PASS));
        fail = button("FAIL", x + cell + 4, footer + 73, cell, () -> runner.grade(ManualTestEvidence.Manual.FAIL));
        skip = button("SKIP", x + 2 * (cell + 4), footer + 73, cell, () -> runner.grade(ManualTestEvidence.Manual.SKIP));
        notes = button("notes_on", x, footer + 94, cell, runner::toggleNotes);
        button("controller", x + cell + 4, footer + 94, cell, runner::giveController);
        button("export", x + 2 * (cell + 4), footer + 94, cell, runner::export);
        updateButtons();
    }

    private Button button(String key, int left, int top, int width, Runnable clicked) {
        return addRenderableWidget(Button.builder(ui("button." + key), b -> clicked.run())
                .bounds(left, top, width, 20).build());
    }

    private void filter(boolean scrollToSelection) {
        String needle = normalized(query.strip());
        var rows = new ArrayList<Row>();
        Row selected = null;
        for (var scenario : runner.scenarios()) {
            if (!scenario.in(category) || !normalized(scenario.title().getString()).contains(needle)) continue;
            var row = new Row(scenario);
            rows.add(row);
            if (scenario.equals(runner.selected())) selected = row;
        }
        list.replaceEntries(rows);
        list.setSelected(selected);
        list.setScrollAmount(0);
        if (scrollToSelection && selected != null) list.reveal(selected);
    }

    private static String normalized(String text) {
        return text.toLowerCase(Locale.ROOT).replace('ё', 'е');
    }

    private void updateButtons() {
        var attempt = runner.selectedAttempt();
        boolean visible = list.getSelected() != null;
        boolean switching = runner.activeScenario() != null && !runner.selected().equals(runner.activeScenario());
        start.setMessage(ui(switching ? "button.switch" : "button.start"));
        start.active = visible && runner.canStart();
        repeat.active = start.active && !switching && attempt != null;
        stop.active = runner.canStop();
        stop.setMessage(ui(runner.activeScenario() == null ? "button.cancel_wait" : "button.stop"));
        pass.active = visible && !switching && attempt != null && attempt.phase != ManualTestEvidence.Phase.PREPARING
                && runner.selected().runnable();
        fail.active = pass.active;
        skip.active = visible && !switching && (attempt == null || attempt.phase != ManualTestEvidence.Phase.PREPARING);
        notes.setMessage(ui(runner.notesEnabled() ? "button.notes_on" : "button.notes_off"));
    }

    @Override public void tick() {
        if (!runner.allowed()) {
            onClose();
            return;
        }
        updateButtons();
    }

    @Override public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        super.extractBackground(graphics, mouseX, mouseY, delta);
        graphics.fill(x - 4, 2, x + w + 4, Math.min(height, footer + 116), PANEL);
        graphics.outline(x - 4, 2, w + 8, Math.min(height, footer + 116) - 2, BORDER);
    }

    @Override public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        super.extractRenderState(graphics, mouseX, mouseY, delta);
        line(graphics, getTitle(), x, 11, w - 76, ACCENT);
        if (list.children().isEmpty()) line(graphics, ui("search_empty"), x + 8, 63, w - 16, MUTED);
        var row = list.getSelected();
        if (row != null) {
            var a = runner.selectedAttempt();
            var state = runner.switching() ? ui("phase.QUEUED") : runner.restoring() ? ui("phase.RESTORING")
                    : ui("phase." + (a == null ? "READY" : a.phase.name()));
            if (!row.scenario.runnable()) state = ui("phase.ARCHIVED");
            line(graphics, ui("summary", state, a == null ? ui("verdict.NONE") : ui("automatic." + a.automatic.name())),
                    x, footer, w, ACCENT);
        }
        line(graphics, runner.feedback(), x, footer + 10, w, LIGHT);
        line(graphics, runner.ownerInfo(), x, footer + 20, w, MUTED);
        if (row != null) {
            var guide = font.split(row.scenario.guide(), w);
            for (int i = 0; i < Math.min(guide.size(), 2); i++) {
                graphics.text(font, guide.get(i), x, footer + 30 + 10 * i, LIGHT);
            }
        }
    }

    private void line(GuiGraphicsExtractor graphics, Component text, int left, int top, int room, int color) {
        graphics.text(font, font.plainSubstrByWidth(text.getString(), room), left, top, color);
    }

    private final class ScenarioList extends ObjectSelectionList<Row> {
        ScenarioList(int listHeight) {
            super(ManualTestScreen.this.minecraft, w, listHeight, 53, 19);
            updateSizeAndPosition(w, listHeight, x, 53);
            centerListVertically = false;
        }

        @Override public int getRowWidth() { return w - 18; }
        @Override protected int scrollBarX() { return x + w - 7; }

        void reveal(Row row) { centerScrollOn(row); }
    }

    private final class Row extends ObjectSelectionList.Entry<Row> {
        final ManualTestCatalog.Scenario scenario;
        Row(ManualTestCatalog.Scenario scenario) { this.scenario = scenario; }

        private ManualTestEvidence.Manual verdict() {
            var attempt = runner.latest(scenario);
            return attempt == null ? null : attempt.manual;
        }

        private Component status() {
            return ui(verdict() == null ? "verdict.NONE" : "button." + verdict().name());
        }

        @Override public Component getNarration() {
            return ui("row", scenario.title(), status());
        }

        @Override public void extractContent(GuiGraphicsExtractor graphics, int mouseX, int mouseY,
                                             boolean hovered, float delta) {
            var status = status();
            int statusWidth = font.width(status) + 4;
            int color = verdict() == null ? MUTED : switch (verdict()) {
                case PASS -> 0xff7cfc9a;
                case FAIL -> 0xffff6b6b;
                case SKIP -> 0xffffd369;
            };
            var title = scenario.equals(runner.activeScenario()) ? ui("row_running", scenario.title()) : scenario.title();
            line(graphics, title, getContentX(), getContentYMiddle() - 4,
                    getContentWidth() - statusWidth - 4, LIGHT);
            graphics.text(font, status, getContentRight() - statusWidth, getContentYMiddle() - 4, color);
        }

        @Override public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
            if (!super.mouseClicked(event, doubleClick)) return false;
            selectRow();
            return true;
        }

        @Override public boolean keyPressed(KeyEvent event) {
            if (!event.isSelection()) return false;
            selectRow();
            return true;
        }

        private void selectRow() {
            list.setSelected(this);
            runner.select(scenario);
            updateButtons();
        }
    }
}
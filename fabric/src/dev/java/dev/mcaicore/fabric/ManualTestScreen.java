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
    private enum Section { TESTS, ARCHIVE, DIAGNOSTICS }
    private Section section = Section.TESTS;
    private boolean reportPage;
    private Button start, stop, sequence, skip;
    private int x, w, footer;

    ManualTestScreen(ManualTestRunner runner) {
        super(ui("title"));
        this.runner = runner;
    }

    @Override protected void init() {
        w = Math.min(530, width - 18);
        x = (width - w) / 2;
        footer = Math.max(109, height - 84);
        int right = x + w;
        int tab = x;
        tab += tab("tests", tab, () -> section(Section.TESTS));
        tab += tab("archive", tab, () -> section(Section.ARCHIVE));
        tab += tab("diagnostics", tab, () -> section(Section.DIAGNOSTICS));
        var close = ui("button.close");
        boolean compact = right - tab < font.width(close) + 6;
        addRenderableWidget(Button.builder(compact ? Component.literal("\u00d7") : close, b -> onClose())
                .bounds(tab, 25, right - tab, 20)
                .tooltip(net.minecraft.client.gui.components.Tooltip.create(close)).build());
        if (section == Section.DIAGNOSTICS) {
            button(reportPage ? "diagnostics" : "reports", x, 51, w, () -> {
                reportPage = !reportPage;
                rebuildWidgets();
            });
            if (reportPage) {
                button("report_folder", x, 74, w, runner::openReports);
                button("copy_zip", x, 97, w, runner::copyZip);
                button("previous_note", x, 120, w, runner::previousRemark);
                button("export", x, 143, w, runner::export);
            } else {
                button("language", x, 74, w, () -> {
                    ManualTestLanguage.toggle();
                    rebuildWidgets();
                });
                int half = (w - 4) / 2;
                button(runner.notesEnabled() ? "notes_on" : "notes_off", x, 97, half, () -> {
                    runner.toggleNotes();
                    rebuildWidgets();
                });
                button("controller", x + half + 4, 97, half, runner::giveController);
            }
            return;
        }

        int filterWidth = Math.min(115, w / 3);
        search = addRenderableWidget(new EditBox(font, x, 51, w - filterWidth - 4, 20, ui("search")));
        search.setHint(ui("search"));
        search.setMaxLength(80);
        search.setValue(query);
        var categories = CycleButton.builder((Category value) -> ui("category." + value.name()), category)
                .withValues(Category.values()).displayOnlyValue()
                .create(right - filterWidth, 51, filterWidth, 20, ui("category"), (button, value) -> {
                    category = value;
                    filter(false);
                });
        addRenderableWidget(categories);
        list = addRenderableWidget(new ScenarioList(Math.max(34, footer - 74)));
        search.setResponder(value -> {
            query = value;
            filter(false);
            updateButtons();
        });
        filter(true);
        int part = (w - 8) / 3;
        start = button("start", x, footer + 42, part, runner::start);
        stop = button("stop", x + part + 4, footer + 42, part, () -> {
            boolean running = runner.activeScenario() != null;
            runner.stop("MANUAL_STOP");
            if (running) runner.open();
            else updateButtons();
        });
        sequence = button("sequence", right - part, footer + 42, part, runner::runSequence);
        skip = button("SKIP", x, footer + 42, part, () -> runner.grade(ManualTestEvidence.Manual.SKIP));
        updateButtons();
    }

    private void section(Section next) {
        section = next;
        reportPage = false;
        query = "";
        category = Category.ALL;
        rebuildWidgets();
    }

    private int tab(String key, int left, Runnable action) {
        int tabWidth = font.width(ui("button." + key)) + 8;
        button(key, left, 25, tabWidth, action);
        return tabWidth + 4;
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
            if (scenario.runnable() != (section == Section.TESTS)) continue;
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
        if (section == Section.DIAGNOSTICS) return;
        boolean selected = list.getSelected() != null;
        boolean running = runner.activeScenario() != null;
        boolean switching = running && !runner.selected().equals(runner.activeScenario());
        start.setMessage(ui(switching ? "button.switch" : "button.start"));
        start.visible = section == Section.TESTS && selected && (!running || switching) && !runner.switching();
        start.active = start.visible && runner.canStart();
        stop.visible = runner.canStop();
        stop.active = stop.visible;
        stop.setMessage(ui(running ? "button.stop" : "button.cancel_wait"));
        sequence.visible = section == Section.TESTS && runner.canRunSequence();
        sequence.active = sequence.visible;
        skip.visible = section == Section.ARCHIVE && selected && !running;
        skip.active = skip.visible;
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
        graphics.fill(x - 4, 2, x + w + 4, Math.min(height, footer + 68), PANEL);
        graphics.outline(x - 4, 2, w + 8, Math.min(height, footer + 68) - 2, BORDER);
    }

    @Override public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        super.extractRenderState(graphics, mouseX, mouseY, delta);
        line(graphics, ui("title"), x, 10, w, ACCENT);
        if (section == Section.DIAGNOSTICS) {
            if (reportPage) paragraphs(graphics, runner.feedback(), 166, MUTED, 1);
            else {
                paragraphs(graphics, runner.ownerInfo(), 120, MUTED, 2);
                paragraphs(graphics, runner.moduleInfo(), 142, LIGHT, 1);
                paragraphs(graphics, runner.outcomeInfo(), 153, LIGHT, 2);
            }
            return;
        }
        if (list.children().isEmpty()) line(graphics, ui("search_empty"), x + 8, 81, w - 16, MUTED);
        var row = list.getSelected();
        if (row != null) paragraphs(graphics, row.scenario.guide(), footer + 2, LIGHT, 2);
        if (runner.canStop() || !runner.canStart() && section == Section.TESTS) {
            paragraphs(graphics, runner.feedback(), footer + 23, MUTED, 2);
        }
    }

    private void paragraphs(GuiGraphicsExtractor graphics, Component text, int top, int color, int maxLines) {
        var lines = font.split(text, w);
        for (int i = 0; i < Math.min(lines.size(), maxLines); i++) {
            graphics.text(font, lines.get(i), x, top + 10 * i, color);
        }
    }

    private void line(GuiGraphicsExtractor graphics, Component text, int left, int top, int room, int color) {
        graphics.text(font, font.plainSubstrByWidth(text.getString(), room), left, top, color);
    }

    private final class ScenarioList extends ObjectSelectionList<Row> {
        ScenarioList(int listHeight) {
            super(ManualTestScreen.this.minecraft, w, listHeight, 74, 32);
            updateSizeAndPosition(w, listHeight, x, 74);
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
            int color = verdict() == null ? MUTED : switch (verdict()) {
                case PASS -> 0xff7cfc9a;
                case FAIL -> 0xffff6b6b;
                case SKIP -> 0xffffd369;
            };
            var title = scenario.equals(runner.activeScenario()) ? ui("row_running", scenario.title()) : scenario.title();
            var titleLines = font.split(title, getContentWidth());
            for (int i = 0; i < Math.min(titleLines.size(), 2); i++) {
                graphics.text(font, titleLines.get(i), getContentX(), getContentYMiddle() - 13 + 9 * i, LIGHT);
            }
            line(graphics, status(), getContentX(), getContentYMiddle() + 6, getContentWidth(), color);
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
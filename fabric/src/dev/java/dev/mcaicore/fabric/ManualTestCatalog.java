package dev.mcaicore.fabric;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import net.minecraft.network.chat.Component;

import static dev.mcaicore.fabric.ManualTestRunner.ui;

/** Adapts the repo's executable fixtures and published runbooks without copying their case text. */
final class ManualTestCatalog {
    private static final String STAGE_B = "STAGE_B_IN_GAME_CHECKLIST.md";
    private static final String ROUND_5 = "ROUND5_ARBITER_IN_GAME_ADDENDUM.md";
    private static final String J6 = "archive/C3_J6_RUNTIME_RUNBOOK.md";
    private static final String J7 = "archive/C3_J7_RUNTIME_RUNBOOK.md";
    private static final List<String> SOURCES = List.of(STAGE_B, ROUND_5, J6, J7);
    private static final Pattern CASE = Pattern.compile("^(?:\\d+\\. |- )\\*\\*(CASE_\\d+)(?: и CASE_\\d+)?[.]*\\*\\*\\s*(.+)$");

    enum Category { ALL, MINING, NAVIGATION, TOOLS, SURVIVAL, CONTROL, SHADOW }

    record Scenario(String id, String label, String source, String instructions, NavTestFixture.Scenario route) {
        boolean automated() { return route != null; }
        boolean runnable() { return automated() || source.equals("Playtest"); }
        private String key() { return "scenario." + id.toLowerCase(Locale.ROOT).replace('/', '.'); }
        Component title() { return ui(key() + ".title"); }
        Component guide() { return ui(key() + ".guide"); }

        boolean in(Category category) {
            if (category == Category.ALL) return true;
            if (category == Category.SHADOW) return automated() || id.equals("PLAY/PICKUP")
                    || (Playtest.of(this) != null && Playtest.of(this).combat());
            if (automated()) return category == Category.NAVIGATION;
            return category == switch (id) {
                case "PLAY/ORE", "PLAY/PICKUP", "B-08", "B-09", "CASE_13", "CASE_14",
                        "R5/authoritative-resource-source", "R5/chest-5-mined-1", "R5/partial-pickup",
                        "R5/two-block-merge", "R5/disconnected-server-thread" -> Category.MINING;
                case "PLAY/HAND", "B-05", "CASE_04" -> Category.TOOLS;
                case "B-06", "B-10a" -> Category.NAVIGATION;
                case "PLAY/SHIELD", "PLAY/KNOCKBACK", "PLAY/COLLATERAL", "PLAY/CROSS", "PLAY/COVER",
                        "PLAY/RUN", "PLAY/MIXED", "B-01", "B-02", "B-03", "B-04", "B-10", "CASE_22" -> Category.SURVIVAL;
                default -> Category.CONTROL;
            };
        }
    }

    private final Map<String,String> sources = new LinkedHashMap<>();
    private final List<Scenario> scenarios;

    ManualTestCatalog() throws IOException {
        for (String file : SOURCES) {
            try (InputStream input = ManualTestCatalog.class.getResourceAsStream("/manual-test-sources/" + file)) {
                if (input == null) throw new IOException("Missing manual test source " + file);
                sources.put(file, new String(input.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        var entries = new ArrayList<Scenario>();
        for (var route : NavTestFixture.scenarios()) {
            String label = route.id().name().toLowerCase(Locale.ROOT).replace('_', ' ');
            entries.add(new Scenario("NAV/" + route.id(), label, "NavTestFixture",
                    "Follow the existing navigation trial from " + route.start() + " to " + route.target()
                            + ". Check the route and movement, then record a manual verdict.",
                    route));
        }
        for (var trial : Playtest.values()) entries.add(new Scenario("PLAY/" + trial, trial.title,
                "Playtest", trial.instructions, null));
        for (String line : sources.get(STAGE_B).lines().toList()) {
            if (!line.startsWith("| B-")) continue;
            String[] columns = line.split("\\|");
            if (columns.length >= 5) entries.add(new Scenario(columns[1].strip(), columns[1].strip(), STAGE_B,
                    plain(columns[2]) + "\n\nExpected: " + plain(columns[3]), null));
        }
        var cases = new LinkedHashMap<String,Scenario>();
        readCases(cases, J6);
        readCases(cases, J7);
        entries.addAll(cases.values());
        for (String line : sources.get(ROUND_5).lines().toList()) {
            if (!line.startsWith("- [ ] **")) continue;
            int end = line.indexOf("**", 8);
            if (end < 0) continue;
            String label = line.substring(8, end).replaceAll(":$", "");
            // This overlaps the Stage B case and its numbered continuation remains in the source.
            if (label.startsWith("ARB-B10a")) continue;
            String id = "R5/" + label.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-");
            entries.add(new Scenario(id, label, ROUND_5, plain(line.substring(end + 2)), null));
        }
        scenarios = List.copyOf(entries);
    }

    private void readCases(Map<String,Scenario> cases, String file) {
        for (String line : sources.get(file).lines().toList()) {
            var match = CASE.matcher(line);
            if (!match.matches()) continue;
            String text = plain(match.group(2));
            var ids = Pattern.compile("CASE_\\d+").matcher(line.substring(0, match.start(2)));
            while (ids.find()) {
                String id = ids.group();
                Scenario old = cases.get(id);
                cases.put(id, new Scenario(id, id, old == null ? file : old.source() + " + " + file,
                        old == null ? text : old.instructions() + "\n\nJ7: " + text, null));
            }
        }
    }

    private static String plain(String line) {
        return line.strip().replace("**", "").replace("`", "");
    }

    List<Scenario> scenarios() { return scenarios; }
    Map<String,String> sources() { return Map.copyOf(sources); }
}

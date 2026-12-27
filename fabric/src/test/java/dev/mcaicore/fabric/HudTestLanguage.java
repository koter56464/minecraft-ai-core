package dev.mcaicore.fabric;

import java.io.IOException;
import java.util.HashMap;
import java.util.Objects;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.util.FormattedCharSequence;

final class HudTestLanguage {
    private HudTestLanguage() {}

    static void withEnglish(Runnable assertions) {
        withLanguage("en_us", assertions);
    }

    static void withLanguage(String locale, Runnable assertions) {
        var translations = new HashMap<String, String>();
        try (var stream = HudTestLanguage.class.getResourceAsStream("/assets/mcaicore/lang/" + locale + ".json")) {
            Language.loadFromJson(Objects.requireNonNull(stream), translations::put);
        } catch (IOException e) {
            throw new AssertionError(e);
        }
        Language previous = Language.getInstance();
        Language.inject(new Language() {
            @Override public String getOrDefault(String key, String fallback) {
                return translations.getOrDefault(key, previous.getOrDefault(key, fallback));
            }
            @Override public boolean has(String key) { return translations.containsKey(key) || previous.has(key); }
            @Override public boolean isDefaultRightToLeft() { return previous.isDefaultRightToLeft(); }
            @Override public FormattedCharSequence getVisualOrder(FormattedText text) {
                return previous.getVisualOrder(text);
            }
        });
        try {
            assertions.run();
        } finally {
            Language.inject(previous);
        }
    }
}

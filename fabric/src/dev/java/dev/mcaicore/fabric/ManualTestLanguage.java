package dev.mcaicore.fabric;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import net.minecraft.network.chat.Component;
import org.slf4j.LoggerFactory;

/** The controller uses Minecraft language resources with a profile-local language selection. */
final class ManualTestLanguage {
    private static final JsonObject ENGLISH = load("en_us");
    private static final JsonObject RUSSIAN = load("ru_ru");
    private static boolean english;
    private static Path preference;

    private ManualTestLanguage() {}

    static void initialize(Path config) {
        preference = config.resolve("mcaicore-controller-language.txt");
        try {
            english = Files.isRegularFile(preference) && Files.readString(preference).strip().equals("en_us");
        } catch (IOException failure) {
            LoggerFactory.getLogger(ManualTestLanguage.class).warn("Cannot read controller language", failure);
        }
    }

    static void toggle() {
        english = !english;
        try {
            Files.createDirectories(preference.getParent());
            Files.writeString(preference, english ? "en_us" : "ru_ru");
        } catch (IOException failure) {
            LoggerFactory.getLogger(ManualTestLanguage.class).warn("Cannot save controller language", failure);
        }
    }

    static Component text(String key, Object... args) {
        String id = "mcaicore.manual." + key;
        var translations = english ? ENGLISH : RUSSIAN;
        var entry = translations.has(id) ? translations.get(id) : ENGLISH.get(id);
        if (entry == null) return Component.translatable(id, args);
        var values = java.util.Arrays.stream(args).map(arg -> arg instanceof Component c ? c.getString() : arg).toArray();
        return Component.literal(String.format(Locale.ROOT, entry.getAsString(), values));
    }

    private static JsonObject load(String locale) {
        String resource = "/assets/mcaicore_test/lang/" + locale + ".json";
        try (var input = ManualTestLanguage.class.getResourceAsStream(resource)) {
            if (input == null) throw new IOException("Missing " + resource);
            return JsonParser.parseReader(new InputStreamReader(input, StandardCharsets.UTF_8)).getAsJsonObject();
        } catch (IOException | RuntimeException failure) {
            LoggerFactory.getLogger(ManualTestLanguage.class).error("Cannot load controller locale " + locale, failure);
            return new JsonObject();
        }
    }
}

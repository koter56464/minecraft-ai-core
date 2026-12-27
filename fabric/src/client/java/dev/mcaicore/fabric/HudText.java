package dev.mcaicore.fabric;

import java.util.Locale;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.resources.Identifier;
import net.minecraft.locale.Language;

final class HudText {
    private static final String PREFIX = "hud.mcaicore.";

    private HudText() {}

    static String text(String key, Object... args) {
        return I18n.get(PREFIX + key, args);
    }

    static String toggle(boolean enabled) {
        return text(enabled ? "on" : "off");
    }

    static String state(Object value) {
        return text("state." + value.toString().toLowerCase(Locale.ROOT));
    }

    static String name(String type, String id) {
        if (id == null) return text("target");
        var key = Identifier.tryParse(id);
        if (key == null) return id;
        String translation = type + "." + key.getNamespace() + "." + key.getPath().replace('/', '.');
        if (Language.getInstance().has(translation)) return I18n.get(translation);
        if ("item".equals(type)) {
            String block = "block." + key.getNamespace() + "." + key.getPath().replace('/', '.');
            if (Language.getInstance().has(block)) return I18n.get(block);
        }
        return id;
    }

    static String reasonSuffix(String reason) {
        if (reason == null || reason.isBlank() || "NONE".equals(reason)) return "";
        String code = reason.split(":", 2)[0].toLowerCase(Locale.ROOT);
        String key = "reason." + code;
        return text("reason_suffix", Language.getInstance().has(PREFIX + key) ? text(key) : text("reason.other", reason));
    }
}

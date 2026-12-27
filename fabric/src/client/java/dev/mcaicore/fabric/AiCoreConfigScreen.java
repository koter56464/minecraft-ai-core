package dev.mcaicore.fabric;

import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** Base for AI Core configuration screens that leave the integrated world ticking. */
public abstract class AiCoreConfigScreen extends Screen {
    protected AiCoreConfigScreen(Component title) {
        super(title);
    }

    @Override public final boolean isPauseScreen() {
        return false;
    }
}

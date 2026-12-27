package dev.mcaicore.fabric;

import java.nio.file.Path;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.CraftingScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import org.slf4j.Logger;

record C4ExecutionSettings(boolean backgroundAutonomy, boolean openScreenAutonomy) {
    static final String BACKGROUND_PROPERTY = "mcaicore.backgroundAutonomy";
    static final String OPEN_SCREEN_PROPERTY = "mcaicore.openScreenAutonomy";

    static C4ExecutionSettings load(Path configDirectory, Logger log) {
        return AiCoreConfig.load(configDirectory, log).config().executionSettings();
    }

    boolean allowsOpenScreen(Screen screen) {
        return openScreenAutonomy && screen != null && !screen.isPauseScreen()
                && (screen instanceof InventoryScreen || screen instanceof ChatScreen
                || screen instanceof CraftingScreen || screen instanceof AiCoreConfigScreen);
    }
}

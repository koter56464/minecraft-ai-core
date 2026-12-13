package dev.mcaicore.fabric;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.loader.api.LanguageAdapter;
import net.fabricmc.loader.api.LanguageAdapterException;
import net.fabricmc.loader.api.ModContainer;

/** Only selected by the isolated runner. Exceptions propagate to Fabric unchanged. */
public final class ReportingGameTestAdapter implements LanguageAdapter {
    @Override public <T> T create(ModContainer mod, String name, Class<T> type) throws LanguageAdapterException {
        var test = LanguageAdapter.getDefault().create(mod, name, FabricClientGameTest.class);
        FabricClientGameTest reporting = context -> {
            System.out.println("MCAICORE_TEST START " + name);
            test.runTest(context);
            System.out.println("MCAICORE_TEST DONE " + name);
        };
        return type.cast(reporting);
    }
}

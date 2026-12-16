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
            try {
                test.runTest(context);
            } catch (RuntimeException | Error failure) {
                // Fabric may terminate without CLIENT_STOPPING after an assertion,
                // death or waitFor timeout. Seal on the producer thread before rethrow.
                try {
                    context.runOnClient(client -> NavFlightRecorder.stopAll());
                } catch (RuntimeException | Error closing) {
                    failure.addSuppressed(closing);
                }
                throw failure;
            }
            System.out.println("MCAICORE_TEST DONE " + name);
        };
        return type.cast(reporting);
    }
}

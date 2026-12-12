package dev.mcaicore.fabric;

import java.nio.file.Files;
import java.nio.file.Path;

/** Standalone child process only. No Minecraft instance, Gradle worker or player data. */
public final class InterruptedWriter {
    public static void main(String[] args) throws Exception {
        if (args.length != 2 || !args[0].equals("--disposable-child")) throw new IllegalArgumentException();
        Path root = Files.createDirectory(Path.of(args[1]));
        var writer = new FlightJournal(root, FlightJournal.Limits.configured(), Runnable::run);
        writer.start();
        int i = 0;
        for (String kind : new String[] {"RunStarted","HumanOverride","Observed"}) {
            i++;
            var scope = new FlightJournal.Scope(1,1,1,0,0,0,i,"HUMAN",0);
            var row = new FlightJournal.Event(i,writer.time(),i,i,scope,0,0,0,0,0,
                    kind,"fixture",new Object[]{"count",i},1024);
            if (!writer.offer(row,true) || writer.failure != null) throw new AssertionError(writer.failure);
        }
        // Only this disposable child exits. No final drain or shutdown hooks.
        Runtime.getRuntime().halt(29);
    }
}

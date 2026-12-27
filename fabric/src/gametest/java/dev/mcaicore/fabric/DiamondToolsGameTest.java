package dev.mcaicore.fabric;

/** Early traversal regression only. Never awards a diamond or a home delivery. */
public final class DiamondToolsGameTest extends DiamondRaceGameTest {
    @Override String side() { return "tools"; }
    @Override boolean toolsOnly() { return true; }
}

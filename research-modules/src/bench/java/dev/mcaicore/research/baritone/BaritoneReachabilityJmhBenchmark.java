package dev.mcaicore.research.baritone;

import dev.mcaicore.research.baritone.BaritoneProfile.PlayerInventoryState;
import dev.mcaicore.research.baritone.BaritoneReachabilityContracts.*;
import dev.mcaicore.research.common.ComputeBudget;
import dev.mcaicore.research.common.SnapshotHeader;
import dev.mcaicore.research.common.VoxelPos;
import dev.mcaicore.research.reachability.LocalReachabilityCertifier;
import dev.mcaicore.research.reachability.ReachabilityContracts.*;
import dev.mcaicore.research.reachability.ReachabilityWorldView.ToolTier;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.*;
import org.openjdk.jmh.infra.Blackhole;
import org.openjdk.jmh.profile.GCProfiler;
import org.openjdk.jmh.runner.Runner;
import org.openjdk.jmh.runner.options.Options;
import org.openjdk.jmh.runner.options.OptionsBuilder;

/**
 * Reproducible JMH 1.37 microbenchmark for Phase 3 M2 {@link BaritoneCompatibleReachabilityCertifier}
 * vs Phase 2.1 {@link LocalReachabilityCertifier} across [SYNTHETIC] Baritone workloads.
 */
@BenchmarkMode(Mode.SampleTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@State(Scope.Benchmark)
@Warmup(iterations = 2, time = 500, timeUnit = TimeUnit.MILLISECONDS)
@Measurement(iterations = 3, time = 750, timeUnit = TimeUnit.MILLISECONDS)
@Fork(1)
public class BaritoneReachabilityJmhBenchmark {

    @Param({
            "C4_CLOSED_POCKET_COLD_SYNTH",
            "PARKOUR_SWIM_REACHABLE_SYNTH",
            "BREAK_PLACE_VAULT_COLD_SYNTH",
            "UNMODELED_DOOR_SYNTH",
            "NOVEL_GOALS_ROTATING_WARM_SYNTH"
    })
    public String scenario;

    private LocalReachabilityCertifier p21Certifier;
    private BaritoneCompatibleReachabilityCertifier p3Certifier;
    private ReachabilityRequest p21Req;
    private BaritoneReachabilityRequest p3Req;
    private ReachabilityRequest[] p21Rotating;
    private BaritoneReachabilityRequest[] p3Rotating;
    private int rotatingIdx;

    @Setup(Level.Trial)
    public void setup() {
        p21Certifier = new LocalReachabilityCertifier();
        p3Certifier = new BaritoneCompatibleReachabilityCertifier();

        ComputeBudget budget = new ComputeBudget(10_000_000L, 40_000, 512);
        SnapshotHeader hdr = new SnapshotHeader("jmh-p3-m2", 1L, 1L, 1000L, 0);
        AgentCapabilities p21Caps = new AgentCapabilities(ToolTier.WOOD, 3);

        switch (scenario) {
            case "C4_CLOSED_POCKET_COLD_SYNTH", "NOVEL_GOALS_ROTATING_WARM_SYNTH" -> {
                var b = new GridBaritoneWorld.Builder(-8, -2, -8, 17, 7, 17);
                b.fill(-8, -1, -8, 8, -1, 8, GridBaritoneWorld.BEDROCK);
                b.fill(-3, 0, -3, 3, 2, 2, GridBaritoneWorld.BEDROCK);
                b.fill(-2, 0, -2, 2, 1, 1, GridBaritoneWorld.AIR); // 20 interior cells
                var world = b.build();
                var inv = new PlayerInventoryState(ToolTier.WOOD, 0, false, 20);

                p21Req = new ReachabilityRequest(hdr, new VoxelPos(0, 0, 0),
                        new TargetSpec(new VoxelPos(6, 0, 0), 0, 0),
                        ActionModel.A0_REVERSIBLE, p21Caps, world, 8, budget, 4);
                p3Req = new BaritoneReachabilityRequest(hdr, new VoxelPos(0, 0, 0),
                        new TargetSpec(new VoxelPos(6, 0, 0), 0, 0),
                        BaritoneProfile.C4_SAFE_REVERSIBLE, inv, world, 8, 0, 0, budget, 4);

                p21Rotating = new ReachabilityRequest[512];
                p3Rotating = new BaritoneReachabilityRequest[512];
                for (int i = 0; i < 512; i++) {
                    TargetSpec tgt = new TargetSpec(new VoxelPos(10 + (i % 64), 0, 10 + (i / 64)), 0, 0);
                    p21Rotating[i] = new ReachabilityRequest(hdr, new VoxelPos(0, 0, 0),
                            tgt, ActionModel.A0_REVERSIBLE, p21Caps, world, 8, budget, 4);
                    p3Rotating[i] = new BaritoneReachabilityRequest(hdr, new VoxelPos(0, 0, 0),
                            tgt, BaritoneProfile.C4_SAFE_REVERSIBLE, inv, world, 8, 0, 0, budget, 4);
                }
                if ("NOVEL_GOALS_ROTATING_WARM_SYNTH".equals(scenario)) {
                    p21Certifier.analyze(p21Req);
                    p3Certifier.analyze(p3Req);
                }
            }
            case "PARKOUR_SWIM_REACHABLE_SYNTH" -> {
                // Sprint-parkour gap (dist=4) + water channel + shore exit.
                var b = new GridBaritoneWorld.Builder(-2, -3, -2, 13, 8, 5);
                b.fill(-2, -2, -2, 10, -2, 2, GridBaritoneWorld.LAVA_HAZARD);
                b.set(0, -1, 0, GridBaritoneWorld.STONE);
                b.set(4, -1, 0, GridBaritoneWorld.STONE);
                b.fill(5, -1, 0, 7, 0, 0, GridBaritoneWorld.WATER_LIQUID);
                b.set(8, -1, 0, GridBaritoneWorld.STONE);
                var world = b.build();
                var inv = new PlayerInventoryState(ToolTier.WOOD, 0, false, 20);
                p21Req = new ReachabilityRequest(hdr, new VoxelPos(0, 0, 0),
                        new TargetSpec(new VoxelPos(8, 0, 0), 0, 0),
                        ActionModel.A0_REVERSIBLE, p21Caps, world, 10, budget, 4);
                p3Req = new BaritoneReachabilityRequest(hdr, new VoxelPos(0, 0, 0),
                        new TargetSpec(new VoxelPos(8, 0, 0), 0, 0),
                        BaritoneProfile.BARITONE_PARKOUR_SWIM, inv, world, 10, 0, 0, budget, 4);
            }
            case "BREAK_PLACE_VAULT_COLD_SYNTH" -> {
                // Sealed bedrock 5x4 vault under FULL_SURVIVAL (allowBreak+allowPlace+parkour+swim).
                var b = new GridBaritoneWorld.Builder(-8, -2, -8, 17, 8, 17);
                b.fill(-8, -1, -8, 8, -1, 8, GridBaritoneWorld.BEDROCK);
                b.fill(-3, 0, -3, 3, 3, 2, GridBaritoneWorld.BEDROCK);
                b.fill(-2, 0, -2, 2, 1, 1, GridBaritoneWorld.AIR);
                var world = b.build();
                var inv = new PlayerInventoryState(ToolTier.WOOD, 3, false, 20);
                p21Req = new ReachabilityRequest(hdr, new VoxelPos(0, 0, 0),
                        new TargetSpec(new VoxelPos(6, 0, 0), 0, 0),
                        ActionModel.A0_REVERSIBLE, p21Caps, world, 8, budget, 4);
                p3Req = new BaritoneReachabilityRequest(hdr, new VoxelPos(0, 0, 0),
                        new TargetSpec(new VoxelPos(6, 0, 0), 0, 0),
                        BaritoneProfile.BARITONE_FULL_SURVIVAL, inv, world, 8, 3, 2, budget, 4);
            }
            case "UNMODELED_DOOR_SYNTH" -> {
                var b = new GridBaritoneWorld.Builder(-6, -2, -6, 13, 7, 13);
                b.fill(-6, -1, -6, 6, -1, 6, GridBaritoneWorld.BEDROCK);
                b.fill(-3, 0, -3, 3, 2, 2, GridBaritoneWorld.BEDROCK);
                b.fill(-2, 0, -2, 2, 1, 1, GridBaritoneWorld.AIR);
                b.set(3, 0, 0, GridBaritoneWorld.DOOR_INTERACTIVE);
                b.set(3, 1, 0, GridBaritoneWorld.AIR);
                var world = b.build();
                var inv = new PlayerInventoryState(ToolTier.WOOD, 0, false, 20);
                p21Req = new ReachabilityRequest(hdr, new VoxelPos(0, 0, 0),
                        new TargetSpec(new VoxelPos(5, 0, 0), 0, 0),
                        ActionModel.A0_REVERSIBLE, p21Caps, world, 8, budget, 4);
                p3Req = new BaritoneReachabilityRequest(hdr, new VoxelPos(0, 0, 0),
                        new TargetSpec(new VoxelPos(5, 0, 0), 0, 0),
                        BaritoneProfile.BARITONE_PARKOUR_SWIM, inv, world, 8, 0, 0, budget, 4);
            }
            default -> throw new IllegalArgumentException(scenario);
        }
    }

    @Benchmark
    public void phase21_certifier(Blackhole bh) {
        if ("NOVEL_GOALS_ROTATING_WARM_SYNTH".equals(scenario)) {
            bh.consume(p21Certifier.analyze(p21Rotating[rotatingIdx++ & 511]));
        } else {
            p21Certifier.clearCache();
            bh.consume(p21Certifier.analyze(p21Req));
        }
    }

    @Benchmark
    public void phase3_baritone_certifier(Blackhole bh) {
        if ("NOVEL_GOALS_ROTATING_WARM_SYNTH".equals(scenario)) {
            bh.consume(p3Certifier.analyze(p3Rotating[rotatingIdx++ & 511]));
        } else {
            p3Certifier.clearCache();
            bh.consume(p3Certifier.analyze(p3Req));
        }
    }

    public static void main(String[] args) throws Exception {
        Options opt = new OptionsBuilder()
                .include(BaritoneReachabilityJmhBenchmark.class.getSimpleName())
                .addProfiler(GCProfiler.class)
                .build();
        new Runner(opt).run();
    }
}

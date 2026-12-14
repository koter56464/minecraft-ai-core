package dev.mcaicore.research.reachability;

import dev.mcaicore.research.common.ComputeBudget;
import dev.mcaicore.research.common.SnapshotHeader;
import dev.mcaicore.research.common.VoxelPos;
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
 * Reproducible JMH 1.37 microbenchmark comparing M2 LocalReachabilityCertifier against
 * simple bounded-BFS + failed-attempt cache baselines on identical [SYNTHETIC] fixtures.
 * Measures SampleTime (p50/p95/p99 latency in microseconds) and GC allocations (B/op).
 */
@BenchmarkMode(Mode.SampleTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@State(Scope.Benchmark)
@Warmup(iterations = 2, time = 500, timeUnit = TimeUnit.MILLISECONDS)
@Measurement(iterations = 3, time = 750, timeUnit = TimeUnit.MILLISECONDS)
@Fork(1)
public class LocalReachabilityJmhBenchmark {

    @Param({
            "CLOSED_POCKET_COLD_SYNTH",
            "CLOSED_POCKET_NOVEL_GOALS_SYNTH",
            "CLOSED_POCKET_SAME_GOAL_SYNTH",
            "OPEN_TERRAIN_RADIUS_EXIT_SYNTH",
            "UNLOADED_SEAM_SYNTH"
    })
    public String scenario;

    private ReachabilityAnalyzer naiveBaseline;
    private ReachabilityAnalyzer strictBaseline;
    private ReachabilityAnalyzer certifier;
    private ReachabilityRequest[] rotatingRequests;
    private ReachabilityRequest singleRequest;
    private int rotatingIdx;

    @Setup(Level.Trial)
    public void setup() {
        naiveBaseline = new SimpleBoundedSearchBaseline(SimpleBoundedSearchBaseline.Mode.NAIVE_TTL_FAILURE_CACHE, 100);
        strictBaseline = new SimpleBoundedSearchBaseline(SimpleBoundedSearchBaseline.Mode.STRICT_REVISION_GOAL_CACHE);
        certifier = new LocalReachabilityCertifier();

        ComputeBudget budget = new ComputeBudget(10_000_000L, 40_000, 512);
        AgentCapabilities caps = new AgentCapabilities(ToolTier.WOOD, 2);
        SnapshotHeader hdr = new SnapshotHeader("jmh-m2", 1L, 1L, 1000L, 0);

        switch (scenario) {
            case "CLOSED_POCKET_COLD_SYNTH", "CLOSED_POCKET_NOVEL_GOALS_SYNTH", "CLOSED_POCKET_SAME_GOAL_SYNTH" -> {
                // [SYNTHETIC] 5x4 stone pocket (20 interior cells) surrounded by stone walls + open ground outside.
                var b = new GridReachabilityWorld.Builder(-8, -2, -8, 17, 7, 17);
                b.fill(-8, -1, -8, 8, -1, 8, GridReachabilityWorld.STONE);
                b.fill(-3, 0, -3, 3, 2, 2, GridReachabilityWorld.STONE);
                b.fill(-2, 0, -2, 2, 1, 1, GridReachabilityWorld.AIR); // 5x4 = 20 standable cells
                var world = b.build();

                singleRequest = new ReachabilityRequest(hdr, new VoxelPos(0, 0, 0),
                        new TargetSpec(new VoxelPos(6, 0, 0), 0, 0),
                        ActionModel.A0_REVERSIBLE, caps, world, 8, budget, 4);

                // 512 distinct distant goals (> 256 per-goal LRU cache capacity) to model genuinely novel exploration targets.
                rotatingRequests = new ReachabilityRequest[512];
                for (int i = 0; i < rotatingRequests.length; i++) {
                    int gx = 10 + (i % 64);
                    int gz = 10 + (i / 64);
                    rotatingRequests[i] = new ReachabilityRequest(hdr, new VoxelPos(0, 0, 0),
                            new TargetSpec(new VoxelPos(gx, 0, gz), 0, 0),
                            ActionModel.A0_REVERSIBLE, caps, world, 8, budget, 4);
                }
                // Pre-prime caches once for warm steady-state measurement.
                if ("CLOSED_POCKET_NOVEL_GOALS_SYNTH".equals(scenario)
                        || "CLOSED_POCKET_SAME_GOAL_SYNTH".equals(scenario)) {
                    naiveBaseline.analyze(singleRequest);
                    strictBaseline.analyze(singleRequest);
                    certifier.analyze(singleRequest);
                }
            }
            case "OPEN_TERRAIN_RADIUS_EXIT_SYNTH" -> {
                var b = new GridReachabilityWorld.Builder(-12, -2, -12, 25, 6, 25);
                b.fill(-12, -1, -12, 12, -1, 12, GridReachabilityWorld.STONE);
                b.fill(-3, 0, 2, 4, 2, 2, GridReachabilityWorld.STONE); // wall forcing detour past radius 6
                singleRequest = new ReachabilityRequest(hdr, new VoxelPos(0, 0, 0),
                        new TargetSpec(new VoxelPos(0, 0, 5), 0, 0),
                        ActionModel.A0_REVERSIBLE, caps, b.build(), 6, budget, 4);
            }
            default -> { // UNLOADED_SEAM_SYNTH
                var b = new GridReachabilityWorld.Builder(-6, -2, -6, 13, 6, 13).fillAll(GridReachabilityWorld.STONE);
                b.fill(-2, 0, -2, 2, 1, 2, GridReachabilityWorld.AIR);
                b.fill(3, -2, -3, 5, 3, 3, GridReachabilityWorld.UNLOADED);
                singleRequest = new ReachabilityRequest(hdr, new VoxelPos(0, 0, 0),
                        new TargetSpec(new VoxelPos(5, 0, 0), 0, 0),
                        ActionModel.A0_REVERSIBLE, caps, b.build(), 8, budget, 4);
            }
        }
    }

    private ReachabilityRequest nextRequest(ReachabilityAnalyzer analyzer) {
        if ("CLOSED_POCKET_NOVEL_GOALS_SYNTH".equals(scenario)) {
            rotatingIdx = (rotatingIdx + 1) & 511;
            return rotatingRequests[rotatingIdx];
        }
        if ("CLOSED_POCKET_SAME_GOAL_SYNTH".equals(scenario)) {
            return singleRequest; // keep cache warm for identical repeated goal!
        }
        analyzer.clearCache();
        return singleRequest;
    }

    @Benchmark
    public void m0_baselineNaiveTtlCache(Blackhole bh) {
        bh.consume(naiveBaseline.analyze(nextRequest(naiveBaseline)));
    }

    @Benchmark
    public void m1_baselineStrictGoalCache(Blackhole bh) {
        bh.consume(strictBaseline.analyze(nextRequest(strictBaseline)));
    }

    @Benchmark
    public void m2_localReachabilityCertifier(Blackhole bh) {
        bh.consume(certifier.analyze(nextRequest(certifier)));
    }

    public static void main(String[] args) throws Exception {
        Options opt = new OptionsBuilder()
                .include(LocalReachabilityJmhBenchmark.class.getSimpleName())
                .addProfiler(GCProfiler.class)
                .build();
        new Runner(opt).run();
    }
}

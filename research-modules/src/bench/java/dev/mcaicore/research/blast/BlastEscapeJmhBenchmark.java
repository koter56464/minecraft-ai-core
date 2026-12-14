package dev.mcaicore.research.blast;

import dev.mcaicore.research.blast.BlastEscapeContracts.*;
import dev.mcaicore.research.common.ComputeBudget;
import dev.mcaicore.research.common.SnapshotHeader;
import dev.mcaicore.research.common.VoxelPos;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.*;
import org.openjdk.jmh.infra.Blackhole;
import org.openjdk.jmh.profile.GCProfiler;
import org.openjdk.jmh.runner.Runner;
import org.openjdk.jmh.runner.options.Options;
import org.openjdk.jmh.runner.options.OptionsBuilder;

/**
 * Reproducible JMH 1.37 microbenchmark comparing M3 Blast Escape planners on identical [SYNTHETIC] fixtures.
 * Measures SampleTime (p50/p95/p99 latency in microseconds) and GC allocation rate (B/op).
 */
@BenchmarkMode(Mode.SampleTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@State(Scope.Benchmark)
@Warmup(iterations = 2, time = 500, timeUnit = TimeUnit.MILLISECONDS)
@Measurement(iterations = 3, time = 750, timeUnit = TimeUnit.MILLISECONDS)
@Fork(1)
public class BlastEscapeJmhBenchmark {

    @Param({"STAIRCASE_SYNTH", "NONCONVEX_COVER_SYNTH", "OPEN_CAVERN_SYNTH", "NEWLY_SEEN_CHASING_SYNTH"})
    public String scenario;

    private EscapeRequest request;
    private BlastEscapePlanner flat2d;
    private BlastEscapePlanner ray3d;
    private BlastEscapePlanner dcbf;
    private BlastEscapePlanner st3d;
    private BlastEscapePlanner st3dWeightedAStar;
    private BlastEscapePlanner viabilityDp;

    @Setup(Level.Trial)
    public void setup() {
        flat2d = new SimpleRayEscapeBaseline(SimpleRayEscapeBaseline.Mode.FLAT_2D);
        ray3d = new SimpleRayEscapeBaseline(SimpleRayEscapeBaseline.Mode.SIMPLE_3D_RAY);
        dcbf = new DiscreteCbfViabilityPlanner(DiscreteCbfViabilityPlanner.Mode.DCBF_GREEDY, 0.35);
        // Cold per-call planning (visibilityCache = null) so JMH measures honest single-tick cold planning!
        st3d = new Bounded3DSpatioTemporalPlanner(
                Bounded3DSpatioTemporalPlanner.SearchMode.EXACT_SPATIOTEMPORAL, 1.0, null);
        st3dWeightedAStar = new Bounded3DSpatioTemporalPlanner(
                Bounded3DSpatioTemporalPlanner.SearchMode.WEIGHTED_ASTAR_INADMISSIBLE, 1.5, null);
        viabilityDp = new DiscreteCbfViabilityPlanner(DiscreteCbfViabilityPlanner.Mode.BACKWARD_VIABILITY_DP);

        SnapshotHeader header = new SnapshotHeader("jmh-m3", 1L, 1L, 1000L, 0);
        ComputeBudget budget = new ComputeBudget(10_000_000L, 80_000, 512);

        switch (scenario) {
            case "STAIRCASE_SYNTH" -> {
                var b = new GridBlastWorld.Builder(-10, -5, -5, 16, 16, 11).fillAll(GridBlastWorld.SOLID);
                for (int i = 0; i <= 7; i++) {
                    b.set(-i, i, 0, GridBlastWorld.AIR);
                    b.set(-i, i + 1, 0, GridBlastWorld.AIR);
                    b.set(-i, i + 2, 0, GridBlastWorld.AIR);
                    b.set(-i, i + 3, 0, GridBlastWorld.AIR);
                }
                b.fill(1, -1, -1, 2, 2, 1, GridBlastWorld.AIR);
                b.set(0, -1, 0, GridBlastWorld.SOLID);
                b.fill(1, -2, -1, 2, -2, 1, GridBlastWorld.SOLID);
                var th = new BlastThreat(1, 1.2, -1.0, 0.5, 0, 0, 0, 3.0, 18, 22, 0.0, false);
                request = new EscapeRequest(header,
                        new PlayerKinematics(new VoxelPos(0, 0, 0), 0.5, 0.0, 0.5, 0, 0, 0, true, true, 3, false),
                        List.of(th), b.build(), budget, 2, 4, 0.5);
            }
            case "NONCONVEX_COVER_SYNTH" -> {
                var b = new GridBlastWorld.Builder(-4, -2, -4, 12, 8, 12);
                b.fill(-4, -1, -4, 7, -1, 7, GridBlastWorld.SOLID);
                b.fill(-4, 0, -1, 7, 3, -1, GridBlastWorld.SOLID);
                b.fill(-1, 0, -1, -1, 3, 7, GridBlastWorld.SOLID);
                b.fill(1, 0, 0, 1, 3, 0, GridBlastWorld.SOLID);
                b.fill(1, 0, 2, 3, 3, 2, GridBlastWorld.SOLID);
                b.fill(3, 0, 0, 3, 3, 2, GridBlastWorld.SOLID);
                var th = new BlastThreat(2, 0.5, 0.0, 3.5, 0, 0, 0, 3.0, 18, 22, 0.0, false);
                request = new EscapeRequest(header,
                        new PlayerKinematics(new VoxelPos(0, 0, 0), 0.5, 0.0, 0.5, 0, 0, 0, true, true, 3, false),
                        List.of(th), b.build(), budget, 2, 4, 0.5);
            }
            case "OPEN_CAVERN_SYNTH" -> { // realistic open 3D floor + pillars + moving creeper
                var b = new GridBlastWorld.Builder(-10, -2, -10, 21, 8, 21);
                b.fill(-10, -1, -10, 10, -1, 10, GridBlastWorld.SOLID);
                b.fill(-3, 0, -2, -3, 2, -2, GridBlastWorld.SOLID);
                b.fill(2, 0, 2, 2, 2, 3, GridBlastWorld.SOLID);
                b.fill(-1, 0, 3, 0, 0, 3, GridBlastWorld.BOTTOM_SLAB);
                var th = new BlastThreat(3, 1.5, 0.0, 1.5, 0, 0, 0, 3.0, 16, 22, 0.12, false);
                request = new EscapeRequest(header,
                        new PlayerKinematics(new VoxelPos(0, 0, 0), 0.5, 0.0, 0.5, 0, 0, 0, true, true, 3, false),
                        List.of(th), b.build(), budget, 2, 4, 0.5);
            }
            default -> { // NEWLY_SEEN_CHASING_SYNTH: worst-case effectiveMinFuse=0 + chasing creeper
                var b = new GridBlastWorld.Builder(-10, -2, -10, 21, 6, 21);
                b.fill(-10, -1, -10, 10, -1, 10, GridBlastWorld.SOLID);
                var th = new BlastThreat(4, 1.5, 0.0, 0.5, 0, 0, 0, 3.0, 20, 24, 0.12, true);
                request = new EscapeRequest(header,
                        new PlayerKinematics(new VoxelPos(0, 0, 0), 0.5, 0.0, 0.5, 0, 0, 0, true, true, 3, false),
                        List.of(th), b.build(), budget, 2, 4, 0.5);
            }
        }
    }

    @Benchmark public void m0_baselineFlat2d(Blackhole bh) { bh.consume(flat2d.plan(request)); }
    @Benchmark public void m1_baselineSimple3dRay(Blackhole bh) { bh.consume(ray3d.plan(request)); }
    @Benchmark public void m2_dcbfGreedy(Blackhole bh) { bh.consume(dcbf.plan(request)); }
    @Benchmark public void m3_bounded3dSpatioTemporal(Blackhole bh) { bh.consume(st3d.plan(request)); }
    @Benchmark public void m4_backwardViabilityDp(Blackhole bh) { bh.consume(viabilityDp.plan(request)); }
    @Benchmark public void m5_weightedAStarAblation(Blackhole bh) { bh.consume(st3dWeightedAStar.plan(request)); }

    public static void main(String[] args) throws Exception {
        Options opt = new OptionsBuilder()
                .include(BlastEscapeJmhBenchmark.class.getSimpleName())
                .addProfiler(GCProfiler.class)
                .build();
        new Runner(opt).run();
    }
}

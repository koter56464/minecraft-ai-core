package dev.mcaicore.research.tactical;

import dev.mcaicore.research.blast.BlastEscapeContracts.PlayerKinematics;
import dev.mcaicore.research.blast.GridBlastWorld;
import dev.mcaicore.research.common.ComputeBudget;
import dev.mcaicore.research.common.SnapshotHeader;
import dev.mcaicore.research.common.VoxelPos;
import dev.mcaicore.research.tactical.TacticalContracts.*;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.*;
import org.openjdk.jmh.infra.Blackhole;
import org.openjdk.jmh.profile.GCProfiler;
import org.openjdk.jmh.runner.Runner;
import org.openjdk.jmh.runner.options.Options;
import org.openjdk.jmh.runner.options.OptionsBuilder;

/**
 * Reproducible JMH 1.37 microbenchmark for Phase 3.1 M3 Universal Tactical Survival Planner.
 *
 * <p>Preserves all 4 original Phase 3 scenarios ({@code K1}, {@code K4}, {@code K12}, {@code K32})
 * and adds {@code K2}, {@code K8}, {@code K16}. Explicitly separates:
 * <ul>
 *   <li>{@code m2_tacticalColdCache}: clears {@link dev.mcaicore.research.blast.BlastVisibilityCache}
 *       before EVERY call (true worst-case cold latency under the 0.85 ms blastEscapeCore sub-budget).</li>
 *   <li>{@code m3_tacticalWarmCrossTick}: increments {@code snapshotRevision} across consecutive ticks
 *       WITHOUT clearing cache (real cross-tick boxGeometryHash-verified reuse).</li>
 * </ul>
 */
@BenchmarkMode(Mode.SampleTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@State(Scope.Benchmark)
@Warmup(iterations = 2, time = 500, timeUnit = TimeUnit.MILLISECONDS)
@Measurement(iterations = 3, time = 750, timeUnit = TimeUnit.MILLISECONDS)
@Fork(1)
public class TacticalSurvivalJmhBenchmark {

    @Param({
            "K1_CREEPER_COVER_SYNTH",
            "K2_OPPOSITE_BLASTS_SYNTH",
            "K4_MIXED_CROSSFIRE_SYNTH",
            "K8_MIXED_OBSTACLE_SYNTH",
            "K12_DENSE_HORDE_SYNTH",
            "K16_OVERFLOW_RUNTHROUGH_SYNTH",
            "K32_SWARM_CAP_SYNTH"
    })
    public String scenario;

    private TacticalPlanner singleGreedy;
    private TacticalPlanner blastOnly;
    private TacticalSurvivalPlanner tacticalCold;
    private TacticalSurvivalPlanner tacticalWarm;
    private TacticalRequest request;
    private TacticalRequest[] crossTickRequests;
    private int tickIdx;

    @Setup(Level.Trial)
    public void setup() {
        singleGreedy = new NaiveTacticalBaseline(NaiveTacticalBaseline.Mode.SINGLE_THREAT_GREEDY);
        blastOnly = new NaiveTacticalBaseline(NaiveTacticalBaseline.Mode.BLAST_ESCAPE_ONLY);
        tacticalCold = new TacticalSurvivalPlanner();
        tacticalWarm = new TacticalSurvivalPlanner();

        var wb = new GridBlastWorld.Builder(-12, -2, -12, 25, 6, 25)
                .fill(-12, -1, -12, 12, -1, 12, GridBlastWorld.SOLID);
        wb.fill(-3, 0, -2, -3, 2, -2, GridBlastWorld.SOLID);
        wb.fill(2, 0, 2, 2, 2, 3, GridBlastWorld.SOLID);
        var world = wb.build();

        var kin = new PlayerKinematics(new VoxelPos(0, 0, 0), 0.5, 0.0, 0.5, 0, 0, 0, true, true, 3, false);
        var player = new PlayerCombatState(kin, 20.0, 20.0, 0.20, true, 200, 0, 0, 0.0, 7.0, 12, 0, 3.8, 2, false);
        var hdr = new SnapshotHeader("jmh-p3-m3", 1L, 1L, 1000L, 0);
        // Generous outer budget so JMH measures TRUE natural latency (inner blastEscapeCore still capped at 0.85 ms!).
        var budget = new ComputeBudget(10_000_000L, 80_000, 512);

        List<HostileEntity> mobs = new ArrayList<>();
        switch (scenario) {
            case "K1_CREEPER_COVER_SYNTH" -> mobs.add(HostileEntity.creeper(1, 2.5, 0, 0.5, 20, true, false, 16, 22, 0.12));
            case "K2_OPPOSITE_BLASTS_SYNTH" -> {
                mobs.add(HostileEntity.creeper(1, 2.5, 0, 0.5, 20, true, false, 14, 18, 0.08));
                mobs.add(HostileEntity.creeper(2, -1.5, 0, 0.5, 20, true, false, 14, 18, 0.08));
            }
            case "K4_MIXED_CROSSFIRE_SYNTH" -> {
                mobs.add(HostileEntity.creeper(1, 2.5, 0, 0.5, 20, true, false, 16, 22, 0.12));
                mobs.add(HostileEntity.skeleton(2, -5.5, 0, 0.5, 20, 4, 0.08));
                mobs.add(HostileEntity.zombie(3, -2.0, 0, 1.5, 20, 4, 0.11));
                mobs.add(HostileEntity.zombie(4, 0.5, 0, -3.0, 20, 6, 0.11));
            }
            case "K8_MIXED_OBSTACLE_SYNTH" -> {
                for (int i = 0; i < 8; i++) {
                    double ang = (2.0 * Math.PI * i) / 8.0;
                    double d = 2.6 + (i % 3) * 1.4;
                    double mx = 0.5 + Math.cos(ang) * d, mz = 0.5 + Math.sin(ang) * d;
                    if (i == 0 || i == 4) mobs.add(HostileEntity.creeper(i + 1, mx, 0, mz, 20, true, false, 16, 22, 0.10));
                    else if (i % 3 == 0) mobs.add(HostileEntity.skeleton(i + 1, mx, 0, mz, 20, 5, 0.08));
                    else mobs.add(HostileEntity.zombie(i + 1, mx, 0, mz, 20, 5, 0.11));
                }
            }
            case "K12_DENSE_HORDE_SYNTH" -> {
                for (int i = 0; i < 12; i++) {
                    double ang = (2.0 * Math.PI * i) / 12.0;
                    double d = 2.5 + (i % 3) * 1.4;
                    double mx = 0.5 + Math.cos(ang) * d, mz = 0.5 + Math.sin(ang) * d;
                    if (i < 2) mobs.add(HostileEntity.creeper(i + 1, mx, 0, mz, 20, true, false, 16, 22, 0.10));
                    else if (i < 5) mobs.add(HostileEntity.skeleton(i + 1, mx, 0, mz, 20, 5, 0.08));
                    else mobs.add(HostileEntity.zombie(i + 1, mx, 0, mz, 20, 5, 0.11));
                }
            }
            case "K16_OVERFLOW_RUNTHROUGH_SYNTH" -> {
                for (int i = 0; i < 16; i++) {
                    double ang = (2.0 * Math.PI * i) / 16.0;
                    double d = 2.5 + (i % 4) * 1.3;
                    double mx = 0.5 + Math.cos(ang) * d, mz = 0.5 + Math.sin(ang) * d;
                    if (i == 0 || i == 5 || i == 10) mobs.add(HostileEntity.creeper(i + 1, mx, 0, mz, 20, true, false, 16, 22, 0.10));
                    else if (i % 3 == 0) mobs.add(HostileEntity.skeleton(i + 1, mx, 0, mz, 20, 5, 0.08));
                    else mobs.add(HostileEntity.zombie(i + 1, mx, 0, mz, 20, 5, 0.11));
                }
            }
            default -> { // K32_SWARM_CAP_SYNTH
                for (int i = 0; i < 32; i++) {
                    double ang = (2.0 * Math.PI * i) / 32.0;
                    double d = 2.5 + (i % 4) * 1.2;
                    double mx = 0.5 + Math.cos(ang) * d, mz = 0.5 + Math.sin(ang) * d;
                    if (i % 8 == 0) mobs.add(HostileEntity.creeper(i + 1, mx, 0, mz, 20, true, false, 16, 22, 0.10));
                    else if (i % 3 == 0) mobs.add(HostileEntity.skeleton(i + 1, mx, 0, mz, 20, 5, 0.08));
                    else mobs.add(HostileEntity.zombie(i + 1, mx, 0, mz, 20, 5, 0.11));
                }
            }
        }
        request = new TacticalRequest(hdr, player, mobs, List.of(), world, new VoxelPos(10, 0, 0), 22,
                HardConstraintPolicy.DEFAULT, UtilityWeights.DEFAULT, RewardWeights.DEFAULT, budget);

        // Pre-build 64 consecutive tick requests (incrementing snapshotRevision each tick!) for warm cross-tick benchmark.
        crossTickRequests = new TacticalRequest[64];
        for (int t = 0; t < 64; t++) {
            var thdr = new SnapshotHeader("jmh-p3-m3", 1L, 100L + t, 1100L + t, 0);
            crossTickRequests[t] = new TacticalRequest(thdr, player, mobs, List.of(), world, new VoxelPos(10, 0, 0), 22,
                    HardConstraintPolicy.DEFAULT, UtilityWeights.DEFAULT, RewardWeights.DEFAULT, budget);
        }
        tacticalWarm.plan(request); // prime cross-tick cache once
    }

    @Benchmark public void m0_baselineSingleThreatGreedy(Blackhole bh) { bh.consume(singleGreedy.plan(request)); }
    @Benchmark public void m1_baselineBlastEscapeOnly(Blackhole bh) { bh.consume(blastOnly.plan(request)); }

    @Benchmark
    public void m2_tacticalColdCache(Blackhole bh) {
        tacticalCold.clearCache();
        bh.consume(tacticalCold.plan(request));
    }

    @Benchmark
    public void m3_tacticalWarmCrossTick(Blackhole bh) {
        bh.consume(tacticalWarm.plan(crossTickRequests[tickIdx++ & 63]));
    }

    public static void main(String[] args) throws Exception {
        Options opt = new OptionsBuilder()
                .include(TacticalSurvivalJmhBenchmark.class.getSimpleName())
                .addProfiler(GCProfiler.class)
                .build();
        new Runner(opt).run();
    }
}

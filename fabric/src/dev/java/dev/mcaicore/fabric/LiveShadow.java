package dev.mcaicore.fabric;

import baritone.api.BaritoneAPI;
import dev.mcaicore.C4SegmentedRoute.Point;
import dev.mcaicore.ControlManager;
import dev.mcaicore.ControlOwner;
import dev.mcaicore.Flight;
import dev.mcaicore.StatusSnapshot;
import dev.mcaicore.research.baritone.*;
import dev.mcaicore.research.baritone.BaritoneReachabilityContracts.*;
import dev.mcaicore.research.blast.BlastEscapeContracts.PlayerKinematics;
import dev.mcaicore.research.common.*;
import dev.mcaicore.research.reachability.ReachabilityContracts.TargetSpec;
import dev.mcaicore.research.reachability.ReachabilityWorldView.ToolTier;
import dev.mcaicore.research.tactical.TacticalContracts.*;
import dev.mcaicore.research.tactical.TacticalSurvivalPlanner;
import java.util.*;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.item.*;
import net.minecraft.world.phys.Vec3;

/** Dev only. No inputs, task grants, settings writes, or asynchronous planning. */
final class LiveShadow {
    private final Minecraft mc;
    private final WorldKnowledgeStore knowledge;
    private final ClientWorldProtection policy;
    private final Supplier<BlockPos> home;
    // Dev-only phase measurements. The counters are sampled outside the decision timer.
    private static final boolean PROFILE = Boolean.getBoolean("mcaicore.shadow.profile");
    private static final class Sample {
        private static final java.lang.management.ClassLoadingMXBean CLASSES =
                java.lang.management.ManagementFactory.getClassLoadingMXBean();
        private static final com.sun.management.ThreadMXBean THREADS =
                java.lang.management.ManagementFactory.getPlatformMXBean(com.sun.management.ThreadMXBean.class);
        private final long classes = CLASSES.getTotalLoadedClassCount();
        private final long bytes = allocated();
        private static long allocated() {
            return THREADS != null && THREADS.isThreadAllocatedMemorySupported()
                    ? THREADS.getCurrentThreadAllocatedBytes() : -1;
        }
        void finish(int module, long time, long prep, long lookup) {
            long cost = allocated() - bytes;
            long loaded = CLASSES.getTotalLoadedClassCount() - classes;
            System.out.println("SHADOW_COST " + module + " " + time + " " + prep + " " + lookup + " " + cost + " " + loaded);
        }
    }

    private final boolean observeM2 = Boolean.parseBoolean(System.getProperty("mcaicore.shadow.m2","true"));
    private final boolean observeM3 = Boolean.parseBoolean(System.getProperty("mcaicore.shadow.m3","true"));
    private final BaritoneCompatibleReachabilityCertifier m2 = new BaritoneCompatibleReachabilityCertifier();
    private final TacticalSurvivalPlanner m3 = new TacticalSurvivalPlanner();
    private final Map<Integer,Boolean> firstLit = new HashMap<>();
    private long epoch = -1, serial, lastTime = -1, errors;
    private Object lastLevel, lastPlayer;
    private boolean yielding;
    private VoxelPos target;
    private long goalId, dispatched;
    private final Set<String> moves = new TreeSet<>();
    private Window window;
    private static final int HORIZON = 20;
    // Manual harness construction is confined to the client thread.
    private static boolean initialized;

    LiveShadow(Minecraft mc, WorldKnowledgeStore knowledge, Supplier<BlockPos> home) {
        this.mc=mc;
        this.knowledge=knowledge;
        this.policy=new ClientWorldProtection(mc,knowledge);
        this.home=home;
        if (!initialized && (observeM2 || observeM3)) {
            long start = System.nanoTime();
            try { initializeObservers(observeM2, observeM3); initialized = true; }
            catch (RuntimeException | LinkageError failure) { fault(failure); }
            if (PROFILE) System.out.println("SHADOW_INIT_NS " + (System.nanoTime()-start));
        }
    }

    // Resolve lazy contracts and solver paths at dev harness setup. Use disposable
    // planners and synthetic grids so no cache, prediction or game state crosses over.
    private static void initializeObservers(boolean route, boolean tactical) {
        ShadowTerrain.linkAdapter();
        var header = new SnapshotHeader("observer-init", 1, 1, 1, 0);
        var origin = new VoxelPos(0,0,0);
        var target = new VoxelPos(4,0,0);
        var budget = new ComputeBudget(10_000_000L, 16000, 192);
        if (route) {
            var grid = new GridBaritoneWorld.Builder(-8,-2,-8,17,7,17)
                    .fill(-8,-1,-8,8,-1,8,GridBaritoneWorld.BEDROCK).build();
            new BaritoneCompatibleReachabilityCertifier().analyze(new BaritoneReachabilityRequest(
                    header,origin,new TargetSpec(target,0,0),BaritoneProfile.C4_SAFE_REVERSIBLE,
                    new BaritoneProfile.PlayerInventoryState(ToolTier.NONE,0,false,20),grid,8,0,0,budget,0));
        }
        if (tactical) {
            var grid = new dev.mcaicore.research.blast.GridBlastWorld.Builder(-12,-2,-12,25,6,25)
                    .fill(-12,-1,-12,12,-1,12,dev.mcaicore.research.blast.GridBlastWorld.SOLID).build();
            var kin = new PlayerKinematics(origin,.5,0,.5,0,0,0,true,true,3,false);
            var player = new PlayerCombatState(kin,20,20,0,true,200,0,0,0,7,12,0,3.8,2,false);
            var hostile = HostileEntity.creeper(1,2.5,0,.5,20,true,false,16,22,.12);
            new TacticalSurvivalPlanner().plan(new TacticalRequest(header,player,List.of(hostile),List.of(),
                    grid,target,HORIZON,HardConstraintPolicy.DEFAULT,UtilityWeights.DEFAULT,RewardWeights.DEFAULT,budget));
        }
    }

    private static VoxelPos voxel(BlockPos p) { return new VoxelPos(p.getX(),p.getY(),p.getZ()); }
    private static boolean human(StatusSnapshot s) {
        return s.owner()==ControlOwner.HUMAN || s.hold()!=ControlManager.HumanHold.NONE || s.manualMovementActive();
    }
    private void fence(StatusSnapshot s) {
        if (epoch!=s.controlEpoch() || lastLevel!=mc.level || lastPlayer!=mc.player || human(s) && !yielding) {
            finishRoute("CANCELLED");
            if (window!=null && !human(s) && mc.level==lastLevel && mc.player==lastPlayer && mc.player!=null
                    && !mc.player.isAlive()) window.sample(mc.level.getGameTime());
            if (window!=null) window.close(false);
            firstLit.clear();
            m2.clearCache();
            m3.clearCache();
            epoch=s.controlEpoch();
            lastLevel=mc.level;
            lastPlayer=mc.player;
            lastTime=-1;
        }
        if (human(s) && !yielding)
            Flight.event("shadow.yield","shadow","reason","YIELD_TO_HUMAN","ops",0,"controlEpoch",epoch);
        yielding=human(s);
    }
    void fact(FlightJournal.Event event) {
        if (window == null || yielding) return;
        if ("shadow.explosion".equals(event.source())) {
            window.explosions++;
            window.blocks += (int) event.fields()[1];
        } else if ("shadow.damage".equals(event.source())) {
            String cause = (String) event.fields()[1];
            window.cause = window.cause == null || cause.equals(window.cause) ? cause : "AMBIGUOUS";
        }
    }

    private void fault(Throwable e) {
        Flight.event("shadow.error","shadow","type",e.getClass().getSimpleName(),"count",++errors);
        if (errors==1) org.slf4j.LoggerFactory.getLogger(getClass()).warn("Shadow observation skipped",e);
    }
    private SnapshotHeader header(StatusSnapshot s) {
        return new SnapshotHeader(s.sessionId(),epoch,++serial,mc.level.getGameTime(),0);
    }
    private ShadowTerrain terrain(long deadline) {
        return new ShadowTerrain(mc.level,policy,knowledge,home.get(),deadline);
    }

    void route(List<Point> points, String event, StatusSnapshot s) {
        if (!observeM2 || mc.level==null || mc.player==null || mc.getSingleplayerServer()==null) return;
        try {
            fence(s);
            if (yielding) return;
            if (!event.equals("SUBMITTED") && !event.equals("RETRY")) {
                finishRoute(event.startsWith("ARRIVED_")?"GOAL_REACHED":event.equals("CALC_FAILED")?"NO_PATH":
                        event.equals("STALLED")?"STUCK":"CANCELLED");
                return;
            }
            finishRoute("CANCELLED");
            if (points.isEmpty()) return; // Entity-follow has no fixed target.
            Sample sample=PROFILE ? new Sample() : null;
            long start=System.nanoTime();
            var h=header(s);
            var p=mc.player;
            Point point=points.getFirst();
            double best=Double.POSITIVE_INFINITY;
            for (var candidate:points) {
                double d=p.distanceToSqr(candidate.x()+0.5,candidate.y(),candidate.z()+0.5);
                if (d<best) {
                    point=candidate;
                    best=d;
                }
            }
            target=new VoxelPos(point.x(),point.y(),point.z());
            goalId=h.snapshotRevision();
            dispatched=h.worldTick();
            moves.clear();
            var profile=profile();
            var inv=inventory();
            var world=terrain(start+405_000);
            BaritoneReachabilityResult r=null;
            long prepared=PROFILE ? System.nanoTime()-start : 0;
            try {
                r=m2.analyze(new BaritoneReachabilityRequest(h,voxel(p.blockPosition()),new TargetSpec(target,0,0),
                        profile,inv,world.new RouteView(),12,2,2,new ComputeBudget(Math.max(1,start+375_000-System.nanoTime()),16000,192),0));
            } catch (ShadowTerrain.Timeout timeout) { /* abstain */ }
            long ns=System.nanoTime()-start;
            if (sample!=null) sample.finish(2,ns,prepared,world.lookupNs);
            boolean expired=r==null || ns>500_000 || r.budgetExhausted();
            // A witness for one member suffices for an OR goal. A negative proof does not.
            boolean composite=points.size()!=1 && r!=null && r.verdict()==
                    dev.mcaicore.research.reachability.ReachabilityContracts.ReachabilityVerdict.UNREACHABLE;
            Flight.event("shadow.m2.prediction","shadow","goalId",goalId,"sessionId",h.sessionId(),"controlEpoch",epoch,
                    "tick",dispatched,"profileId",profile.id(),"foodLevel",inv.foodLevel(),"bestToolTier",inv.bestToolTier(),
                    "scaffoldBlocks",inv.disposableScaffoldBlocks(),"hasWaterBucket",inv.hasWaterBucket(),
                    "verdict",expired || composite?"UNKNOWN":r.verdict().name(),
                    "incompletenessCause",expired?"COMPUTE_BUDGET_EXHAUSTED":composite?"COMPOSITE_TARGET":r.incompletenessCause().name(),
                    "goalCount",points.size(),"reason",r==null?"ADAPTER_DEADLINE":r.reason(),
                    "witnessPathLen",r==null?0:r.witnessPath().size(),"componentSize",r==null?0:r.componentSize(),
                    "witnessCount",r==null?0:r.boundaryWitnessCount(),"cacheHit",r!=null && r.cacheHit(),
                    "budgetExhausted",expired,"elapsedUs",ns/1000.0,"worldLookupUs",world.lookupNs/1000.0);
        } catch (RuntimeException | LinkageError failure) { fault(failure); }
    }

    private void finishRoute(String result) {
        if (target==null) return;
        Flight.event("shadow.m2.baritone_outcome","shadow","goalId",goalId,"controlEpoch",epoch,
                "baritoneStatus",result,"baritoneTicks",mc.level==null?-1:mc.level.getGameTime()-dispatched,
                "baritoneMovesUsed",String.join(",",moves),"goalReached",result.equals("GOAL_REACHED"));
        target=null;
    }

    private static BaritoneProfile profile() {
        var s=BaritoneAPI.getSettings();
        String id=s.allowBreak.value && s.allowPlace.value?"BARITONE_FULL_SURVIVAL":
                s.allowParkour.value || s.allowSwimming.value?"BARITONE_PARKOUR_SWIM":
                s.maxFallHeightNoWater.value<=1?"C4_SAFE_REVERSIBLE":"C4_SAFE_NONREVERSIBLE";
        return new BaritoneProfile(id,s.allowBreak.value,s.allowPlace.value,s.allowParkour.value,
                s.allowParkourAscend.value,s.allowParkourPlace.value,s.allowSprint.value,s.sprintAscends.value,
                s.allowSwimming.value,s.allowDownward.value,s.allowVines.value,s.allowWaterBucketFall.value,
                s.assumeWalkOnWater.value,s.assumeStep.value,s.strictLiquidCheck.value,
                s.maxFallHeightNoWater.value,s.maxFallHeightBucket.value);
    }

    private BaritoneProfile.PlayerInventoryState inventory() {
        ToolTier tier=ToolTier.NONE;
        boolean bucket=false;
        int blocks=0;
        for (int i=0;i<10;i++) {
            var st=i==9?mc.player.getOffhandItem():mc.player.getInventory().getItem(i);
            if (st.is(Items.WATER_BUCKET)) bucket=true;
            if (PickupDescentPolicy.isDisposableScaffold(st)) blocks+=st.getCount();
            if (!st.is(ItemTags.PICKAXES) || !UniversalGoalExecution.canKeepMining(st)) continue;
            var t=st.is(Items.NETHERITE_PICKAXE) || st.is(Items.DIAMOND_PICKAXE)?ToolTier.DIAMOND:
                    st.is(Items.IRON_PICKAXE)?ToolTier.IRON:st.is(Items.STONE_PICKAXE)?ToolTier.STONE:ToolTier.WOOD;
            if (t.rank()>tier.rank()) tier=t;
        }
        return new BaritoneProfile.PlayerInventoryState(tier,blocks,bucket,mc.player.getFoodData().getFoodLevel());
    }

    void tick(StatusSnapshot s) {
        try {
            fence(s);
            var p=mc.player;
            if (yielding || p==null || mc.level==null || mc.level.getGameTime()==lastTime) return;
            long now=lastTime=mc.level.getGameTime();
            if (target!=null) {
                if (p.isSwimming()) moves.add("SWIM");
                if (p.onClimbable()) moves.add("LADDER");
                if (p.isSprinting()) moves.add("SPRINT");
                var cur=BaritoneAPI.getProvider().getPrimaryBaritone().getPathingBehavior().getCurrent();
                if (cur!=null) {
                    var path=cur.getPath().positions();
                    int i=cur.getPosition();
                    if (i>=0 && i+1<path.size() && (Math.abs(path.get(i+1).getX()-path.get(i).getX())>1
                            || Math.abs(path.get(i+1).getZ()-path.get(i).getZ())>1) && !p.onGround()) moves.add("PARKOUR");
                }
            }
            if (!observeM3) return;
            if (window!=null) window.sample(now);
            if (!p.isAlive()) return;
            Sample sample=PROFILE ? new Sample() : null;
            long start=System.nanoTime();
            var mobs=mc.level.getEntitiesOfClass(LivingEntity.class,p.getBoundingBox().inflate(16),
                    e->e instanceof Enemy && e.isAlive() && e.distanceToSqr(p)<=256 && p.hasLineOfSight(e));
            var hostiles=new ArrayList<HostileEntity>();
            var seen=new HashSet<Integer>();
            int lit=0;
            for (var e:mobs) {
                seen.add(e.getId());
                var h=hostile(e);
                if (h.ignitedOrSwelling()) lit++;
                hostiles.add(h);
            }
            firstLit.keySet().retainAll(seen);
            if (!hostiles.isEmpty() && (lit>0 || now%2==0)) analyze(s,start,hostiles,lit,sample);
        } catch (RuntimeException | LinkageError failure) { fault(failure); }
    }

    private HostileEntity hostile(LivingEntity e) {
        var c=e instanceof Creeper creep?creep:null;
        boolean lit=c!=null && (c.isIgnited() || c.getSwellDir()>0);
        boolean early=firstLit.computeIfAbsent(e.getId(),ignored->lit);
        var kind=c!=null?HostileKind.CREEPER:e.getType()==EntityTypes.SKELETON?HostileKind.SKELETON:
                e.getType()==EntityTypes.ZOMBIE?HostileKind.ZOMBIE:e.getType()==EntityTypes.SPIDER?HostileKind.SPIDER:
                e.getType()==EntityTypes.VINDICATOR?HostileKind.VINDICATOR:HostileKind.OTHER;
        var v=e.getDeltaMovement();
        int remaining=lit?Math.max(0,Math.round(30-28*c.getSwelling(1))):30;
        boolean bow=kind==HostileKind.SKELETON, axe=kind==HostileKind.VINDICATOR;
        return new HostileEntity(e.getId(),kind,e.getX(),e.getY(),e.getZ(),v.x,v.y,v.z,e.getHealth(),
                .3,c!=null?0:axe?13:4,2,bow?4:0,bow?15:0,0,axe,lit,early,c==null?0:c.isPowered()?6:3,
                Math.max(0,remaining-2),remaining);
    }

    private int shield() {
        var st=mc.player.getOffhandItem().is(Items.SHIELD)?mc.player.getOffhandItem():mc.player.getMainHandItem();
        return st.is(Items.SHIELD)?st.getMaxDamage()-st.getDamageValue():0;
    }

    private void analyze(StatusSnapshot s,long start,List<HostileEntity> mobs,int lit, Sample sample) {
        var p=mc.player;
        var h=header(s);
        var inv=inventory();
        var v=p.getDeltaMovement();
        var kin=new PlayerKinematics(voxel(p.blockPosition()),p.getX(),p.getY(),p.getZ(),v.x,v.y,v.z,p.onGround(),
                inv.canPhysicallySprint(),3,false);
        var player=new PlayerCombatState(kin,p.getHealth(),p.getMaxHealth(),0,shield()>0,shield(),
                p.getUseItem().is(Items.SHIELD)?p.getTicksUsingItem():0,
                p.getCooldowns().isOnCooldown(Items.SHIELD.getDefaultInstance())?100:0,
                Math.toRadians(p.getYRot()+90),p.getAttributeValue(Attributes.ATTACK_DAMAGE),
                12,(int)Math.ceil((1-p.getAttackStrengthScale(0))*12),p.isSprinting()?3.8:2,
                inv.disposableScaffoldBlocks(),false);
        var zones=new ArrayList<ProtectedZone>();
        String dim=mc.level.dimension().identifier().toString();
        for (var zone:knowledge.observedZones()) if (zone.dimension().equals(dim))
            zones.add(new ProtectedZone("protected",voxel(zone.center()),zone.radius(),1));
        var world=terrain(start+1_250_000);
        TacticalPlanResult r=null;
        long prepared=PROFILE ? System.nanoTime()-start : 0;
        try {
            r=m3.plan(new TacticalRequest(h,player,mobs,zones,world,target,HORIZON,HardConstraintPolicy.DEFAULT,
                    UtilityWeights.DEFAULT,RewardWeights.DEFAULT,new ComputeBudget(
                    Math.max(1,start+1_100_000-System.nanoTime()),60_000,512)));
        } catch (ShadowTerrain.Timeout timeout) { /* no partial recommendation */ }
        long ns=System.nanoTime()-start;
        if (sample!=null) sample.finish(3,ns,prepared,world.lookupNs);
        boolean expired=r==null || ns>1_500_000 || r.budgetExhausted();
        var u=r==null?null:r.utility();
        boolean usable=!expired && r.constraints().feasible() && !r.snapshotStale();
        Flight.event("shadow.m3.prediction","shadow","sessionId",h.sessionId(),"controlEpoch",epoch,
                "tick",h.worldTick(),"predictionId",serial,"snapshotAgeTicks",0,"hp",player.health(),
                "totalHostiles",mobs.size(),"activeHostiles",r==null?null:r.activeHostilesEvaluated(),
                "overflowHostiles",Math.max(0,mobs.size()-12),"litCreepers",lit,
                "recommendedAction",expired?"ABSTAIN":r.actionType().name(),"feasible",usable,
                "predWorstDmg",expired?null:u.jointWorstCaseNetDamage(),"predExpDmg",expired?null:u.jointExpectedNetDamage(),
                "predBlastDmg",expired?null:u.blastDamageComponent(),"predMeleeDmg",expired?null:u.meleeDamageComponent(),
                "predRangedDmg",expired?null:u.rangedDamageComponent(),"predShieldDurUsed",expired?null:u.shieldDurabilityUsed(),
                "predShieldBroken",expired?null:u.shieldBroken(),"predProtectedRisk",expired?null:u.protectedZoneAtRisk(),
                "budgetExhausted",expired,"fallbackUsed",expired || r.fallbackUsed(),"elapsedUs",ns/1000.0,
                "blastCoreUs",r==null?null:m3.lastBlastCoreNanos()/1000.0,"blastCoreExhausted",m3.lastBlastCoreBudgetExhausted(),
                "cacheCrossTickHits",m3.visibilityCache().crossTickHits(),"cacheHashInvalidations",m3.visibilityCache().hashInvalidations(),
                "worldLookupUs",world.lookupNs/1000.0);
        if (window==null && usable) window=new Window(h,r.actionType());
    }

    // One non-overlapping observation per horizon. Movement alone cannot prove an evade or a kill.
    private final class Window {
        final SnapshotHeader h;
        final TacticalActionType predicted;
        final Vec3 origin=mc.player.position();
        final int durability=shield();
        float hp=mc.player.getHealth(), damage, blast, ranged, melee, other;
        int explosions, blocks, disabled;
        String cause;
        boolean moved,swung,raised,missed;
        long previous;
        Window(SnapshotHeader h,TacticalActionType predicted) {
            this.h=h;
            this.predicted=predicted;
            previous=h.worldTick();
        }
        void sample(long now) {
            var p=mc.player;
            missed|=now!=previous+1;
            previous=now;
            moved|=origin.distanceToSqr(p.position())>.09;
            swung|=p.isSwinging();
            raised|=p.getUseItem().is(Items.SHIELD);
            float loss=Math.max(0,hp-p.getHealth());
            damage+=loss;
            if (loss>0) {
                switch (cause==null?"UNKNOWN":cause) {
                    case "BLAST" -> blast+=loss;
                    case "RANGED" -> ranged+=loss;
                    case "MELEE" -> melee+=loss;
                    default -> other+=loss;
                }
                cause=null;
            }
            if (p.getCooldowns().isOnCooldown(Items.SHIELD.getDefaultInstance())) disabled++;
            hp=p.getHealth();
            if (!p.isAlive() || now-h.worldTick()>=HORIZON) close(true);
        }
        void close(boolean complete) {
            window=null;
            String action=swung?"SWING":moved?"MOVE":raised?"SHIELD_USE":"HOLD_SAFE";
            boolean match=complete && !missed && predicted==TacticalActionType.HOLD_SAFE && action.equals("HOLD_SAFE");
            Flight.event("shadow.m3.outcome","shadow","predictionId",h.snapshotRevision(),"controlEpoch",h.controlEpoch(),
                    "actualActionTaken",action,"actionMatchedShadow",match,"actualTotalDmg",damage,
                    "actualBlastDmg",blast,"actualRangedDmg",ranged,"actualMeleeDmg",melee,"unattributedDmg",other,
                    "actualExplosionPackets",explosions,"actualCraterBlockCount",blocks,"actualShieldDisabledTicks",disabled,
                    "actualShieldDurUsed",complete?Math.max(0,durability-shield()):null,"playerDied",complete && !mc.player.isAlive(),
                    "complete",complete && !missed,"ticks",previous-h.worldTick(),"damageSource","OBSERVED_HP_DELTAS");
        }
    }
}

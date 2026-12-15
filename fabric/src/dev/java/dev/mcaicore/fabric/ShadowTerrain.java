package dev.mcaicore.fabric;

import dev.mcaicore.research.baritone.BaritoneWorldView;
import dev.mcaicore.research.blast.BlastWorldView;
import dev.mcaicore.research.reachability.ReachabilityWorldView.ToolTier;
import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction.Axis;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;

/** Synchronous, tick-local lazy snapshot. Never loads a missing chunk or writes knowledge. */
final class ShadowTerrain implements BlastWorldView {
    // M2 and M3 use different conventions for air. For M2 zero would be a
    // walkable floor at the bottom of every empty voxel, even over a ravine.
    final class RouteView implements BaritoneWorldView {
        public boolean isLoaded(int x,int y,int z) { return ShadowTerrain.this.isLoaded(x,y,z); }
        public boolean isWithinTravelBounds(int x,int y,int z) { return ShadowTerrain.this.isWithinTravelBounds(x,y,z); }
        public boolean isProtected(int x,int y,int z) { return ShadowTerrain.this.isProtectedForTravel(x,y,z); }
        public boolean isUnmodeledInteractiveBlock(int x,int y,int z) {
            return ShadowTerrain.this.isUnmodeledInteractiveBlock(x,y,z);
        }
        public boolean isHazardFreeSpace(int x,int y,int z) {
            var c=cell(x,y,z);
            return c!=null && c.safe && (c.state.getFluidState().isEmpty() || c.state.is(Blocks.WATER));
        }
        public boolean isLiquid(int x,int y,int z) { return ShadowTerrain.this.isLiquid(x,y,z); }
        public double supportTopY(int x,int y,int z) {
            double yTop=ShadowTerrain.this.supportTopY(x,y,z);
            return yTop==0 ? Double.NaN : yTop;
        }
        public double ceilingBottomY(int x,int y,int z) { return ShadowTerrain.this.ceilingBottomY(x,y,z); }
        public boolean isSolidBlock(int x,int y,int z) { return ShadowTerrain.this.isSolidBlock(x,y,z); }
        public ToolTier requiredToolTierToMine(int x,int y,int z) { return ShadowTerrain.this.requiredToolTierToMine(x,y,z); }
        public int voxelStateCode(int x,int y,int z) { return ShadowTerrain.this.voxelStateCode(x,y,z); }
    }
    static final class Timeout extends RuntimeException {
        Timeout() { super(null, null, false, false); }
    }
    static void linkAdapter() {
        // Keep adapter linkage off the first route's live snapshot deadline.
        try {
            var lookup = java.lang.invoke.MethodHandles.lookup();
            lookup.ensureInitialized(RouteView.class);
            lookup.ensureInitialized(Cell.class);
        } catch (IllegalAccessException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static final Timeout TIMEOUT = new Timeout();
    private record Cell(BlockState state, VoxelShape shape, boolean safe, int type) {}
    private final Long2ObjectOpenHashMap<Cell> cells = new Long2ObjectOpenHashMap<>(128);
    private final Long2ByteOpenHashMap travelProtectCache = new Long2ByteOpenHashMap(128);
    private final Long2ByteOpenHashMap harvestProtectCache = new Long2ByteOpenHashMap(64);
    private final ClientLevel level;
    private final ClientWorldProtection policy;
    private final WorldKnowledgeStore knowledge;
    private final BlockPos home;
    private final String dimension;
    private final long deadline;
    long lookupNs;
    private int reads;

    ShadowTerrain(ClientLevel level, ClientWorldProtection policy, WorldKnowledgeStore knowledge,
                  BlockPos home, long deadline) {
        this.level = level;
        this.policy = policy;
        this.knowledge = knowledge;
        this.home = home;
        this.dimension = level.dimension().identifier().toString();
        this.deadline = deadline;
    }

    private Cell cell(int x,int y,int z) {
        if ((++reads & 31) == 0 && System.nanoTime() >= deadline) throw TIMEOUT;
        long key = BlockPos.asLong(x,y,z);
        var hit = cells.get(key);
        if (hit != null) return hit;
        long start = System.nanoTime();
        if (start >= deadline) throw TIMEOUT;
        var pos = new BlockPos(x,y,z);
        if (!level.isInsideBuildHeight(pos) || !level.hasChunkAt(pos)) return null;
        var s = level.getBlockState(pos);
        var shape = s.getCollisionShape(level,pos);
        boolean safe = !PickupTerrain.hazard(s) && !s.is(Blocks.LAVA) && !ClientWorldProtection.isPortalBlock(s);
        int type = OCCLUDER_NONE;
        if (safe && !shape.isEmpty()) {
            type = OCCLUDER_CUSTOM_BOX;
            if (shape.min(Axis.X)==0 && shape.max(Axis.X)==1 && shape.min(Axis.Z)==0 && shape.max(Axis.Z)==1
                    && shape.toAabbs().size()==1) {
                double lo=shape.min(Axis.Y), hi=shape.max(Axis.Y);
                if (lo==0 && hi==1) type=OCCLUDER_FULL;
                else if (lo==0 && hi==0.5) type=OCCLUDER_BOTTOM_SLAB;
                else if (lo==0.5 && hi==1) type=OCCLUDER_TOP_SLAB;
            }
        }
        hit = new Cell(s,shape,safe,type);
        cells.put(key,hit);
        lookupNs += System.nanoTime()-start;
        return hit;
    }
    public boolean isLoaded(int x,int y,int z) { return cell(x,y,z)!=null; }
    public boolean isWithinTravelBounds(int x,int y,int z) {
        var p=new BlockPos(x,y,z);
        return level.getWorldBorder().isWithinBounds(p) && ExecutionBounds.contains(home,p);
    }
    public boolean isWithinBounds(int x,int y,int z) { return isWithinTravelBounds(x,y,z); }
    public boolean isProtectedForTravel(int x,int y,int z) {
        if (!isLoaded(x,y,z)) return true;
        long key = BlockPos.asLong(x,y,z);
        byte cached = travelProtectCache.get(key);
        if (cached != 0) return cached == 2;
        var p = new BlockPos(x,y,z);
        boolean prot = (knowledge != null && knowledge.isInsideProtectedZone(dimension,p))
                || policy.isProtectedForTravel(p);
        travelProtectCache.put(key, (byte) (prot ? 2 : 1));
        return prot;
    }
    public boolean isProtected(int x,int y,int z) {
        if (!isLoaded(x,y,z)) return true;
        long key = BlockPos.asLong(x,y,z);
        byte cached = harvestProtectCache.get(key);
        if (cached != 0) return cached == 2;
        boolean prot = policy.previewHarvestTarget(new BlockPos(x,y,z),true).protectedCell();
        harvestProtectCache.put(key, (byte) (prot ? 2 : 1));
        return prot;
    }
    public boolean isBlastResistant(int x,int y,int z) {
        var c=cell(x,y,z);
        if (c == null) return false;
        if (c.type == OCCLUDER_NONE && c.state.getFluidState().isEmpty()) return false;
        if (c.state.getBlock().getExplosionResistance() >= 1200 || !c.state.getFluidState().isEmpty()) return true;
        return knowledge != null && knowledge.isInsideProtectedZone(dimension, new BlockPos(x,y,z));
    }
    public boolean isUnmodeledInteractiveBlock(int x,int y,int z) {
        var c=cell(x,y,z);
        if (c==null) return true;
        var s=c.state;
        return !(s.isAir() || s.is(Blocks.WATER) || (c.type==OCCLUDER_FULL && s.getFluidState().isEmpty()
                && s.getBlock().getClass()==Block.class));
    }
    public boolean isHazardFreeSpace(int x,int y,int z) {
        var c=cell(x,y,z);
        return c!=null && c.safe && c.state.getFluidState().isEmpty();
    }
    public boolean isLiquid(int x,int y,int z) {
        var c=cell(x,y,z);
        return c!=null && !c.state.getFluidState().isEmpty();
    }
    public double supportTopY(int x,int y,int z) {
        var c=cell(x,y,z);
        return c==null || !c.safe ? Double.NaN : c.shape.isEmpty()?0:c.shape.max(Axis.Y);
    }
    public double ceilingBottomY(int x,int y,int z) {
        var c=cell(x,y,z);
        return c==null || !c.safe ? Double.NaN : c.shape.isEmpty()?1:c.shape.min(Axis.Y);
    }
    public boolean isSolidBlock(int x,int y,int z) {
        var c=cell(x,y,z);
        return c==null || !c.shape.isEmpty();
    }
    public ToolTier requiredToolTierToMine(int x,int y,int z) {
        var c=cell(x,y,z);
        if (c==null || c.state.getDestroySpeed(level,new BlockPos(x,y,z))<0) return ToolTier.UNBREAKABLE;
        var s=c.state;
        return s.is(BlockTags.NEEDS_DIAMOND_TOOL)?ToolTier.DIAMOND:s.is(BlockTags.NEEDS_IRON_TOOL)?ToolTier.IRON:
                s.is(BlockTags.NEEDS_STONE_TOOL)?ToolTier.STONE:s.requiresCorrectToolForDrops()?ToolTier.WOOD:ToolTier.NONE;
    }
    public int voxelStateCode(int x,int y,int z) {
        var c=cell(x,y,z);
        return c==null?-1:Block.getId(c.state);
    }
    public int voxelGeometryToken(int x,int y,int z) {
        var c=cell(x,y,z);
        return c==null?-1:c.type==OCCLUDER_CUSTOM_BOX?31*Block.getId(c.state)+c.shape.toAabbs().hashCode():c.type;
    }
    public int blastOccluderType(int x,int y,int z) {
        var c=cell(x,y,z);
        return c==null?OCCLUDER_NONE:c.type;
    }
    public boolean occludesBlastRay(double x,double y,double z) {
        var p=BlockPos.containing(x,y,z);
        var c=cell(p.getX(),p.getY(),p.getZ());
        if (c!=null && c.type!=OCCLUDER_NONE)
            for (var b:c.shape.toAabbs()) if (b.contains(x-p.getX(),y-p.getY(),z-p.getZ())) return true;
        return false;
    }
    public boolean occludesRaySegmentInVoxel(int x,int y,int z,double a,double b,double d,
                                             double dx,double dy,double dz,double t0,double t1) {
        var c=cell(x,y,z);
        if (c==null || c.type==OCCLUDER_NONE) return false;
        var start=new Vec3(a-x+dx*t0,b-y+dy*t0,d-z+dz*t0);
        var end=new Vec3(a-x+dx*t1,b-y+dy*t1,d-z+dz*t1);
        for (var box:c.shape.toAabbs()) if (box.contains(start) || box.clip(start,end).isPresent()) return true;
        return false;
    }
}

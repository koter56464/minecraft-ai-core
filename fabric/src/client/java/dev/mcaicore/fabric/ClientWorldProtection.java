package dev.mcaicore.fabric;

import dev.mcaicore.autonomy.ProtectionPolicy;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Leashable;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.animal.golem.IronGolem;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.entity.decoration.painting.Painting;
import net.minecraft.world.entity.npc.villager.AbstractVillager;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.BannerBlockEntity;
import net.minecraft.world.level.block.entity.BarrelBlockEntity;
import net.minecraft.world.level.block.entity.BeaconBlockEntity;
import net.minecraft.world.level.block.entity.BellBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BrewingStandBlockEntity;
import net.minecraft.world.level.block.entity.CampfireBlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.entity.EnchantingTableBlockEntity;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.level.block.entity.JukeboxBlockEntity;
import net.minecraft.world.level.block.entity.LecternBlockEntity;
import net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SpawnerBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.AABB;

/**
 * Pure client-side, Paper-compatible village and player-built structure protection analyzer.
 *
 * <p>Uses fast loaded-chunk {@link LevelChunk#getBlockEntities()} scanning, client-visible
 * villager/golem/decor entity queries, and local man-made block cluster scoring — never calling
 * privileged server APIs or loading chunks.
 */
final class ClientWorldProtection {
    private static final int STORAGE_PROTECT_RADIUS_SQ = 6 * 6;
    private static final int UTILITY_PROTECT_RADIUS_SQ = 8 * 8;
    private static final int VILLAGE_ENTITY_RADIUS = 12;
    private static final int DECOR_ENTITY_RADIUS = 8;

    private final Minecraft client;
    private final WorldKnowledgeStore knowledge;
    private final java.util.Map<BlockPos, java.lang.ref.WeakReference<BlockEntity>> botPlacedStations = new java.util.LinkedHashMap<>();
    private final java.util.Map<BlockPos, ProtectionPolicy.Verdict> tickVerdictCache = new java.util.HashMap<>(64);
    private long tickCacheGameTime = Long.MIN_VALUE;
    private long tickCacheProtectionRev = Long.MIN_VALUE;
    private net.minecraft.world.level.Level tickCacheLevel;
    private BlockPos tickRegionCenter;
    private boolean tickRegionHasVillageEntities;
    private boolean tickRegionHasDecorEntities;
    private boolean tickRegionHasBlockEntities;
    private BlockPos cachedHarvestPos;
    private boolean cachedHarvestEnabled;
    private long cachedHarvestTick = Long.MIN_VALUE;
    private ProtectionPolicy.Verdict cachedHarvestVerdict = ProtectionPolicy.Verdict.SAFE;

    ClientWorldProtection(Minecraft client, WorldKnowledgeStore knowledge) {
        this.client = Objects.requireNonNull(client, "client");
        this.knowledge = knowledge;
    }

    long protectionRevision() {
        return knowledge == null ? 0L : knowledge.protectionRevision();
    }

    /** Records a temporary workstation placed by the bot so it does not trigger self-protection. */
    void rememberBotStation(BlockPos pos) {
        if (pos == null || client.level == null) return;
        var station = client.level.getBlockEntity(pos);
        if (!(station instanceof AbstractFurnaceBlockEntity)) return;
        botPlacedStations.put(pos.immutable(), new java.lang.ref.WeakReference<>(station));
        if (botPlacedStations.size() > 64) botPlacedStations.remove(botPlacedStations.keySet().iterator().next());
    }

    boolean ownsFurnace(BlockPos pos) {
        var ref = botPlacedStations.get(pos);
        BlockEntity known = ref == null ? null : ref.get();
        return known != null && !known.isRemoved() && client.level != null && client.level.hasChunkAt(pos)
                && client.level.getBlockEntity(pos) == known;
    }

    /** Cached harvest check for active per-tick breaking (re-evaluates every 10 ticks). */
    ProtectionPolicy.Verdict inspectHarvestTargetCached(BlockPos target, boolean structureProtectionEnabled, long tick) {
        if (target != null && client.level != null && knowledge != null &&
                knowledge.isInsideProtectedZone(client.level.dimension().identifier().toString(), target))
            return new ProtectionPolicy.Verdict(true, "USER_PROTECTED_ZONE", 100.0);
        if (target != null && target.equals(cachedHarvestPos)
                && cachedHarvestEnabled == structureProtectionEnabled
                && tick - cachedHarvestTick >= 0 && tick - cachedHarvestTick < 10) {
            return cachedHarvestVerdict;
        }
        ProtectionPolicy.Verdict verdict = inspectHarvestTarget(target, structureProtectionEnabled);
        cachedHarvestPos = target == null ? null : target.immutable();
        cachedHarvestEnabled = structureProtectionEnabled;
        cachedHarvestTick = tick;
        cachedHarvestVerdict = verdict;
        return verdict;
    }

    /**
     * Dedicated protection verdict for living entity targets (hunting/foraging).
     *
     * <p>Protects tamed pets, named/leashed animals, villagers/golems, explicit user zones,
     * and genuinely enclosed/penned farm animals — without falsely rejecting wild animals
     * grazing in open terrain near a lone camp furnace, torch, beehive, or wandering trader.
     */
    ProtectionPolicy.Verdict inspectEntityTarget(LivingEntity entity, boolean structureProtectionEnabled) {
        if (client.level == null || entity == null) return ProtectionPolicy.Verdict.SAFE;
        if (entity instanceof AbstractVillager || entity instanceof IronGolem) {
            return new ProtectionPolicy.Verdict(true, "VILLAGE_ENTITY", 100.0);
        }
        if (entity instanceof TamableAnimal pet && pet.isTame()) {
            return new ProtectionPolicy.Verdict(true, "TAMED_PET", 100.0);
        }
        if (entity.hasCustomName()) {
            return new ProtectionPolicy.Verdict(true, "NAMED_ENTITY", 100.0);
        }
        if (entity instanceof Leashable leashable && leashable.isLeashed()) {
            return new ProtectionPolicy.Verdict(true, "LEASHED_ENTITY", 100.0);
        }
        BlockPos pos = entity.blockPosition();
        String dim = client.level.dimension().identifier().toString();
        if (knowledge != null && knowledge.isInsideProtectedZone(dim, pos)) {
            return new ProtectionPolicy.Verdict(true, "USER_PROTECTED_ZONE", 100.0);
        }
        if (!structureProtectionEnabled) return ProtectionPolicy.Verdict.SAFE;
        if (isEnclosedInPen(pos)) {
            return new ProtectionPolicy.Verdict(true, "PROTECTED_PENNED", 80.0);
        }
        return ProtectionPolicy.Verdict.SAFE;
    }

    /**
     * Bounded horizontal BFS (radius 6, max 64 cells) to detect whether a passive mob
     * is enclosed inside a fenced/walled farm pen.
     */
    private boolean isEnclosedInPen(BlockPos origin) {
        if (client.level == null || !isChunkLoaded(origin)) return false;
        var visited = new HashSet<BlockPos>();
        var queue = new ArrayDeque<BlockPos>();
        BlockPos start = origin.immutable();
        visited.add(start);
        queue.add(start);
        int barrierHits = 0;
        int manMadeBarriers = 0;
        while (!queue.isEmpty() && visited.size() <= 64) {
            BlockPos cur = queue.poll();
            if (Math.abs(cur.getX() - start.getX()) >= 6 || Math.abs(cur.getZ() - start.getZ()) >= 6) {
                return false; // Escaped to open terrain
            }
            for (Direction dir : Direction.Plane.HORIZONTAL) {
                BlockPos next = cur.relative(dir);
                if (visited.contains(next) || !isChunkLoaded(next)) continue;
                BlockState feet = client.level.getBlockState(next);
                BlockState head = client.level.getBlockState(next.above());
                if (isPenBarrier(feet) || isPenBarrier(head)) {
                    barrierHits++;
                    manMadeBarriers++;
                    continue;
                }
                boolean passable = feet.getCollisionShape(client.level, next).isEmpty()
                        && head.getCollisionShape(client.level, next.above()).isEmpty();
                if (!passable) {
                    // Try 1-block step up (natural slope) if unobstructed
                    BlockPos up = next.above();
                    BlockState upFeet = client.level.getBlockState(up);
                    BlockState upHead = client.level.getBlockState(up.above());
                    if (isPenBarrier(upFeet) || isPenBarrier(upHead)) {
                        barrierHits++;
                        manMadeBarriers++;
                        continue;
                    }
                    if (upFeet.getCollisionShape(client.level, up).isEmpty()
                            && upHead.getCollisionShape(client.level, up.above()).isEmpty()) {
                        visited.add(up);
                        queue.add(up);
                    } else {
                        barrierHits++;
                    }
                    continue;
                }
                visited.add(next);
                queue.add(next);
            }
        }
        return queue.isEmpty() && manMadeBarriers >= 4;
    }

    private static boolean isPenBarrier(BlockState state) {
        return state.is(BlockTags.FENCES) || state.is(BlockTags.FENCE_GATES)
                || state.is(BlockTags.WALLS) || state.is(BlockTags.DOORS)
                || state.is(BlockTags.TRAPDOORS);
    }

    /** Travel-cell protection (always vetoes portals; never blocks walking through safe open ground). */
    boolean isProtectedForTravel(BlockPos feetPos) {
        if (client.level == null || feetPos == null) return false;
        return isPortalBlock(client.level.getBlockState(feetPos))
                || isPortalBlock(client.level.getBlockState(feetPos.above()));
    }

    /** Full protection verdict for harvesting/breaking or modifying blocks at {@code target}. */
    ProtectionPolicy.Verdict inspectHarvestTarget(BlockPos target, boolean structureProtectionEnabled) {
        return inspectHarvestTarget(target, structureProtectionEnabled, true);
    }

    /** Same protection rules, without updating persistent knowledge while evaluating alternatives. */
    ProtectionPolicy.Verdict previewHarvestTarget(BlockPos target, boolean structureProtectionEnabled) {
        return inspectHarvestTarget(target, structureProtectionEnabled, false);
    }

    private ProtectionPolicy.Verdict inspectHarvestTarget(BlockPos target, boolean structureProtectionEnabled,
                                                           boolean remember) {
        if (client.level == null || target == null) return ProtectionPolicy.Verdict.SAFE;
        boolean portal = isPortalBlock(client.level.getBlockState(target))
                || isPortalBlock(client.level.getBlockState(target.above()));
        if (portal) {
            return new ProtectionPolicy.Verdict(true, "PORTAL_CELL", 100.0);
        }

        String dim = client.level.dimension().identifier().toString();
        boolean inUserZone = knowledge != null && knowledge.isInsideProtectedZone(dim, target);
        if (inUserZone) return new ProtectionPolicy.Verdict(true, "USER_PROTECTED_ZONE", 100.0);
        if (!structureProtectionEnabled) return ProtectionPolicy.Verdict.SAFE;

        long now = client.level.getGameTime();
        long rev = protectionRevision();
        if (now != tickCacheGameTime || rev != tickCacheProtectionRev || client.level != tickCacheLevel) {
            tickVerdictCache.clear();
            tickCacheGameTime = now;
            tickCacheProtectionRev = rev;
            tickCacheLevel = client.level;
            tickRegionCenter = null;
        }
        if (!remember) {
            ProtectionPolicy.Verdict cached = tickVerdictCache.get(target);
            if (cached != null) return cached;
        } else {
            ProtectionPolicy.Verdict cached = tickVerdictCache.get(target);
            if (cached != null && !cached.protectedCell()) return cached;
        }

        // Per-tick regional pre-check: if zero villagers/golems/decor/block-entities exist within
        // 24 blocks of the player on this exact tick, skip redundant entity/BE scans for nearby targets.
        if (tickRegionCenter == null && client.player != null) {
            BlockPos pPos = client.player.blockPosition();
            tickRegionCenter = pPos.immutable();
            AABB wideVillage = new AABB(
                    pPos.getX() - 24, pPos.getY() - 12, pPos.getZ() - 24,
                    pPos.getX() + 25, pPos.getY() + 12, pPos.getZ() + 25);
            tickRegionHasVillageEntities = !client.level.getEntitiesOfClass(Entity.class, wideVillage,
                    e -> e.isAlive() && (e instanceof AbstractVillager || e instanceof IronGolem)).isEmpty();
            AABB wideDecor = new AABB(
                    pPos.getX() - 20, pPos.getY() - 10, pPos.getZ() - 20,
                    pPos.getX() + 21, pPos.getY() + 10, pPos.getZ() + 21);
            tickRegionHasDecorEntities = !client.level.getEntitiesOfClass(Entity.class, wideDecor,
                    e -> e.isAlive() && (e instanceof ArmorStand || e instanceof ItemFrame
                            || e instanceof Painting || (e instanceof TamableAnimal pet && pet.isTame()))).isEmpty();
            boolean anyBe = false;
            int pcx = SectionPos.blockToSectionCoord(pPos.getX());
            int pcz = SectionPos.blockToSectionCoord(pPos.getZ());
            for (int cx = pcx - 1; cx <= pcx + 1 && !anyBe; cx++) {
                for (int cz = pcz - 1; cz <= pcz + 1 && !anyBe; cz++) {
                    LevelChunk chunk = client.level.getChunkSource().getChunkNow(cx, cz);
                    if (chunk != null && !chunk.getBlockEntities().isEmpty()) anyBe = true;
                }
            }
            tickRegionHasBlockEntities = anyBe;
        }
        boolean insideFastRegion = tickRegionCenter != null
                && Math.abs(target.getX() - tickRegionCenter.getX()) <= 11
                && Math.abs(target.getY() - tickRegionCenter.getY()) <= 5
                && Math.abs(target.getZ() - tickRegionCenter.getZ()) <= 11;

        int storageBe = 0;
        int utilityBe = 0;
        if (!insideFastRegion || tickRegionHasBlockEntities) {
            int centerChunkX = SectionPos.blockToSectionCoord(target.getX());
            int centerChunkZ = SectionPos.blockToSectionCoord(target.getZ());
            for (int cx = centerChunkX - 1; cx <= centerChunkX + 1; cx++) {
                for (int cz = centerChunkZ - 1; cz <= centerChunkZ + 1; cz++) {
                    LevelChunk chunk = client.level.getChunkSource().getChunkNow(cx, cz);
                    if (chunk == null || chunk.getBlockEntities().isEmpty()) continue;
                    for (var entry : chunk.getBlockEntities().entrySet()) {
                        BlockPos bePos = entry.getKey();
                        if (ownsFurnace(bePos)) continue;
                        double distSq = bePos.distSqr(target);
                        if (distSq > UTILITY_PROTECT_RADIUS_SQ) continue;
                        BlockEntity be = entry.getValue();
                        if (isStorageBlockEntity(be)) {
                            if (distSq <= STORAGE_PROTECT_RADIUS_SQ) storageBe++;
                            if (remember && knowledge != null) knowledge.rememberStorage(dim, bePos);
                        } else if (isUtilityBlockEntity(be)) {
                            utilityBe++;
                            if (remember && knowledge != null && be instanceof AbstractFurnaceBlockEntity) {
                                knowledge.rememberFurnace(dim, bePos);
                            }
                        }
                    }
                }
            }
        }

        int villagersOrGolems = 0;
        if (!insideFastRegion || tickRegionHasVillageEntities) {
            AABB villageBox = new AABB(
                    target.getX() - VILLAGE_ENTITY_RADIUS, target.getY() - 6, target.getZ() - VILLAGE_ENTITY_RADIUS,
                    target.getX() + VILLAGE_ENTITY_RADIUS + 1, target.getY() + 6, target.getZ() + VILLAGE_ENTITY_RADIUS + 1);
            villagersOrGolems = client.level.getEntitiesOfClass(Entity.class, villageBox,
                    e -> e.isAlive() && (e instanceof AbstractVillager || e instanceof IronGolem)).size();
        }

        int decorEntities = 0;
        if (!insideFastRegion || tickRegionHasDecorEntities) {
            AABB decorBox = new AABB(
                    target.getX() - DECOR_ENTITY_RADIUS, target.getY() - 4, target.getZ() - DECOR_ENTITY_RADIUS,
                    target.getX() + DECOR_ENTITY_RADIUS + 1, target.getY() + 4, target.getZ() + DECOR_ENTITY_RADIUS + 1);
            decorEntities = client.level.getEntitiesOfClass(Entity.class, decorBox,
                    e -> e.isAlive() && (e instanceof ArmorStand || e instanceof ItemFrame
                            || e instanceof Painting || (e instanceof TamableAnimal pet && pet.isTame()))).size();
        }

        boolean beehiveAdjacent = false;
        int doorsOrGlass = 0;
        int craftedBlocks = 0;
        int lightFixtures = 0;

        int tx = target.getX(), ty = target.getY(), tz = target.getZ();
        BlockPos.MutableBlockPos probe = new BlockPos.MutableBlockPos();
        for (int dx = -3; dx <= 3; dx++) {
            int px = tx + dx;
            for (int dz = -3; dz <= 3; dz++) {
                int pz = tz + dz;
                if (!client.level.getChunkSource().hasChunk(SectionPos.blockToSectionCoord(px), SectionPos.blockToSectionCoord(pz))) {
                    continue;
                }
                for (int dy = -1; dy <= 2; dy++) {
                    probe.set(px, ty + dy, pz);
                    BlockState state = client.level.getBlockState(probe);
                    if (isNaturalNonStructureBlock(state)) continue;
                    if (state.is(BlockTags.BEEHIVES) && Math.abs(dx) <= 2 && Math.abs(dy) <= 2 && Math.abs(dz) <= 2) {
                        beehiveAdjacent = true;
                    }
                    if (state.is(BlockTags.BEDS)) {
                        utilityBe++;
                    }
                    if (state.is(Blocks.CRAFTING_TABLE)) {
                        if (remember && knowledge != null) knowledge.rememberCraftingTable(dim, probe.immutable());
                        // Don't treat a lone player-placed crafting table as a village, count as crafted feature.
                        craftedBlocks++;
                    } else if (isDoorOrGlass(state)) {
                        doorsOrGlass++;
                    } else if (isLightFixture(state)) {
                        lightFixtures++;
                    } else if (isCraftedStructuralBlock(state)) {
                        craftedBlocks++;
                    }
                }
            }
        }

        ProtectionPolicy.Verdict verdict = ProtectionPolicy.evaluate(new ProtectionPolicy.Observation(
                false,
                inUserZone,
                beehiveAdjacent,
                villagersOrGolems,
                storageBe,
                utilityBe,
                decorEntities,
                doorsOrGlass,
                craftedBlocks,
                lightFixtures));
        if (tickVerdictCache.size() < 256) {
            tickVerdictCache.put(target.immutable(), verdict);
        }
        return verdict;
    }

    private static boolean isNaturalNonStructureBlock(BlockState state) {
        return state.isAir()
                || state.is(Blocks.STONE) || state.is(Blocks.DEEPSLATE)
                || state.is(Blocks.DIRT) || state.is(Blocks.GRASS_BLOCK)
                || state.is(Blocks.ANDESITE) || state.is(Blocks.DIORITE) || state.is(Blocks.GRANITE)
                || state.is(Blocks.TUFF) || state.is(Blocks.GRAVEL) || state.is(Blocks.SAND)
                || state.is(Blocks.BEDROCK) || state.is(Blocks.WATER) || state.is(Blocks.LAVA);
    }

    private boolean isChunkLoaded(BlockPos pos) {
        return client.level != null && client.level.getChunkSource().hasChunk(
                SectionPos.blockToSectionCoord(pos.getX()), SectionPos.blockToSectionCoord(pos.getZ()));
    }

    static boolean isPortalBlock(BlockState state) {
        return state.is(Blocks.NETHER_PORTAL) || state.is(Blocks.END_PORTAL) || state.is(Blocks.END_GATEWAY);
    }

    private static boolean isStorageBlockEntity(BlockEntity be) {
        return be instanceof ChestBlockEntity || be instanceof BarrelBlockEntity
                || be instanceof ShulkerBoxBlockEntity || be instanceof HopperBlockEntity;
    }

    private static boolean isUtilityBlockEntity(BlockEntity be) {
        return be instanceof AbstractFurnaceBlockEntity
                || be instanceof BellBlockEntity
                || be instanceof LecternBlockEntity
                || be instanceof BrewingStandBlockEntity
                || be instanceof EnchantingTableBlockEntity
                || be instanceof BeaconBlockEntity
                || be instanceof SignBlockEntity
                || be instanceof BannerBlockEntity
                || be instanceof JukeboxBlockEntity
                || be instanceof CampfireBlockEntity
                || be instanceof SpawnerBlockEntity;
    }

    private static boolean isDoorOrGlass(BlockState state) {
        return state.is(BlockTags.DOORS) || state.is(BlockTags.TRAPDOORS)
                || state.is(Blocks.GLASS) || state.is(Blocks.GLASS_PANE)
                || BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath().endsWith("glass_pane");
    }

    private static boolean isLightFixture(BlockState state) {
        return state.is(Blocks.TORCH) || state.is(Blocks.WALL_TORCH)
                || state.is(Blocks.SOUL_TORCH) || state.is(Blocks.SOUL_WALL_TORCH)
                || state.is(Blocks.LANTERN) || state.is(Blocks.SOUL_LANTERN)
                || state.is(Blocks.GLOWSTONE) || state.is(Blocks.SEA_LANTERN)
                || state.is(Blocks.REDSTONE_LAMP);
    }

    private static boolean isCraftedStructuralBlock(BlockState state) {
        return state.is(BlockTags.PLANKS) || state.is(BlockTags.WOODEN_STAIRS)
                || state.is(BlockTags.WOODEN_SLABS) || state.is(BlockTags.FENCES)
                || state.is(BlockTags.FENCE_GATES) || state.is(BlockTags.WOOL_CARPETS)
                || state.is(Blocks.BRICKS) || state.is(Blocks.STONE_BRICKS)
                || state.is(Blocks.CHISELED_STONE_BRICKS) || state.is(Blocks.COBBLESTONE_WALL)
                || state.is(Blocks.BOOKSHELF) || state.is(Blocks.LADDER);
    }
}

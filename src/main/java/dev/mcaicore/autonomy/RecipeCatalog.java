package dev.mcaicore.autonomy;

import dev.mcaicore.autonomy.ItemRecipe.GatherSource;
import dev.mcaicore.autonomy.ItemRecipe.MobDropSource;
import dev.mcaicore.autonomy.ItemRecipe.ToolTier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Pure Java 21 survival recipe & world-gathering catalog.
 * Supports canonical minecraft:* IDs and short names (e.g. "stone_pickaxe").
 */
public final class RecipeCatalog {
    public static final String CRAFTING_TABLE = "minecraft:crafting_table";
    public static final String OAK_LOG = "minecraft:oak_log";
    public static final String OAK_PLANKS = "minecraft:oak_planks";
    public static final String STICK = "minecraft:stick";
    public static final String COBBLESTONE = "minecraft:cobblestone";
    public static final String COAL = "minecraft:coal";
    public static final String IRON_INGOT = "minecraft:iron_ingot";
    public static final String FURNACE = "minecraft:furnace";
    public static final String RAW_IRON = "minecraft:raw_iron";
    public static final String DIAMOND = "minecraft:diamond";
    public static final String DIAMOND_PICKAXE = "minecraft:diamond_pickaxe";
    public static final String DIAMOND_SWORD = "minecraft:diamond_sword";
    public static final String OBSIDIAN = "minecraft:obsidian";
    public static final String LAPIS_LAZULI = "minecraft:lapis_lazuli";
    public static final String LEATHER = "minecraft:leather";
    public static final String SUGAR_CANE = "minecraft:sugar_cane";
    public static final String PAPER = "minecraft:paper";
    public static final String BOOK = "minecraft:book";
    public static final String BOOKSHELF = "minecraft:bookshelf";
    public static final String ENCHANTING_TABLE = "minecraft:enchanting_table";

    private static final RecipeCatalog DEFAULT = createDefault();

    private final Map<String, List<ItemRecipe>> recipesByOutput;
    private final Map<String, GatherSource> gatherSources;
    private final Map<String, MobDropSource> mobDropSources;
    private final Map<String, ToolTier> pickaxeTiers;

    private RecipeCatalog(Map<String, List<ItemRecipe>> recipesByOutput,
                          Map<String, GatherSource> gatherSources,
                          Map<String, MobDropSource> mobDropSources,
                          Map<String, ToolTier> pickaxeTiers) {
        this.recipesByOutput = recipesByOutput;
        this.gatherSources = gatherSources;
        this.mobDropSources = mobDropSources;
        this.pickaxeTiers = pickaxeTiers;
    }

    public static RecipeCatalog standard() {
        return DEFAULT;
    }

    /** Vanilla furnace burn durations for the fuels offered by both autonomous executors. */
    private static int burnTicks(String fuel) {
        if (COAL.equals(fuel) || "minecraft:charcoal".equals(fuel)) return 1600;
        if (fuel != null && (fuel.endsWith("_planks") || fuel.endsWith("_log"))) return 300;
        throw new IllegalArgumentException("Unsupported furnace fuel " + fuel);
    }

    public static int fuelForBatch(String fuel, int items) {
        return Math.ceilDiv(Math.max(0, items) * 200, burnTicks(fuel));
    }

    public static int smeltCapacity(String fuel, int fuelCount) {
        return Math.max(0, fuelCount) * burnTicks(fuel) / 200;
    }

    public static String normalizeItemId(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String trimmed = raw.strip().toLowerCase(Locale.ROOT);
        return trimmed.contains(":") ? trimmed : "minecraft:" + trimmed;
    }

    public List<ItemRecipe> recipesFor(String itemId) {
        String id = normalizeItemId(itemId);
        if (id == null) return List.of();
        return recipesByOutput.getOrDefault(id, List.of());
    }

    public Optional<GatherSource> gatherSourceFor(String itemId) {
        String id = normalizeItemId(itemId);
        if (id == null) return Optional.empty();
        return Optional.ofNullable(gatherSources.get(id));
    }

    public Optional<MobDropSource> mobDropSourceFor(String itemId) {
        String id = normalizeItemId(itemId);
        if (id == null) return Optional.empty();
        return Optional.ofNullable(mobDropSources.get(id));
    }

    public ToolTier pickaxeTierOf(String itemId) {
        String id = normalizeItemId(itemId);
        if (id == null) return ToolTier.NONE;
        return pickaxeTiers.getOrDefault(id, ToolTier.NONE);
    }

    public ToolTier highestPickaxeTier(Map<String, Integer> inventory) {
        if (inventory == null || inventory.isEmpty()) return ToolTier.NONE;
        ToolTier best = ToolTier.NONE;
        for (var entry : inventory.entrySet()) {
            if (entry.getValue() != null && entry.getValue() > 0) {
                ToolTier tier = pickaxeTierOf(entry.getKey());
                if (tier.rank() > best.rank()) best = tier;
            }
        }
        return best;
    }

    public String pickaxeItemForTier(ToolTier tier) {
        if (tier == null) return null;
        return switch (tier) {
            case NONE -> null;
            case WOOD -> "minecraft:wooden_pickaxe";
            case STONE -> "minecraft:stone_pickaxe";
            case IRON -> "minecraft:iron_pickaxe";
            case DIAMOND -> "minecraft:diamond_pickaxe";
        };
    }

    public Set<String> knownItems() {
        var set = new java.util.TreeSet<String>();
        set.addAll(recipesByOutput.keySet());
        set.addAll(gatherSources.keySet());
        set.addAll(mobDropSources.keySet());
        return Collections.unmodifiableSet(set);
    }

    private static RecipeCatalog createDefault() {
        Map<String, List<ItemRecipe>> recipes = new LinkedHashMap<>();
        Map<String, GatherSource> gather = new LinkedHashMap<>();
        Map<String, MobDropSource> mobDrops = new LinkedHashMap<>();
        Map<String, ToolTier> pickaxes = new LinkedHashMap<>();

        pickaxes.put("minecraft:wooden_pickaxe", ToolTier.WOOD);
        pickaxes.put("minecraft:golden_pickaxe", ToolTier.WOOD);
        pickaxes.put("minecraft:stone_pickaxe", ToolTier.STONE);
        pickaxes.put("minecraft:iron_pickaxe", ToolTier.IRON);
        pickaxes.put("minecraft:diamond_pickaxe", ToolTier.DIAMOND);
        pickaxes.put("minecraft:netherite_pickaxe", ToolTier.DIAMOND);

        // Gatherable survival raw resources.
        String[] woodTypes = {"oak", "spruce", "birch", "jungle", "acacia", "dark_oak", "cherry", "mangrove"};
        for (String wood : woodTypes) {
            String log = "minecraft:" + wood + "_log";
            String planks = "minecraft:" + wood + "_planks";
            gather.put(log, new GatherSource(log, List.of(log), ToolTier.NONE, "AXE", true));
            addRecipe(recipes, ItemRecipe.grid2x2(planks, 4, log, null, null, null));
            addRecipe(recipes, ItemRecipe.grid2x2(CRAFTING_TABLE, 1, planks, planks, planks, planks));
            addRecipe(recipes, ItemRecipe.grid2x2(STICK, 4, planks, null, planks, null));
            addRecipe(recipes, ItemRecipe.smelting(IRON_INGOT, RAW_IRON, planks));
            addRecipe(recipes, ItemRecipe.grid3x3("minecraft:chest", 1,
                    planks, planks, planks,
                    planks, null, planks,
                    planks, planks, planks));
            addRecipe(recipes, ItemRecipe.grid3x3("minecraft:" + wood + "_door", 3,
                    planks, planks, null,
                    planks, planks, null,
                    planks, planks, null));
            addRecipe(recipes, ItemRecipe.grid3x3("minecraft:" + wood + "_slab", 6,
                    null, null, null,
                    null, null, null,
                    planks, planks, planks));
            addRecipe(recipes, ItemRecipe.grid3x3("minecraft:" + wood + "_stairs", 4,
                    planks, null, null,
                    planks, planks, null,
                    planks, planks, planks));
            addRecipe(recipes, ItemRecipe.grid3x3("minecraft:wooden_pickaxe", 1,
                    planks, planks, planks,
                    null, STICK, null,
                    null, STICK, null));
            addRecipe(recipes, ItemRecipe.grid3x3("minecraft:wooden_axe", 1,
                    planks, planks, null,
                    planks, STICK, null,
                    null, STICK, null));
            addRecipe(recipes, ItemRecipe.grid3x3("minecraft:wooden_shovel", 1,
                    null, planks, null,
                    null, STICK, null,
                    null, STICK, null));
            addRecipe(recipes, ItemRecipe.grid3x3("minecraft:wooden_sword", 1,
                    null, planks, null,
                    null, planks, null,
                    null, STICK, null));
            addRecipe(recipes, ItemRecipe.grid3x3("minecraft:wooden_hoe", 1,
                    planks, planks, null,
                    null, STICK, null,
                    null, STICK, null));
            addRecipe(recipes, ItemRecipe.grid3x3("minecraft:bowl", 4,
                    null, null, null,
                    planks, null, planks,
                    null, planks, null));
            addRecipe(recipes, ItemRecipe.grid3x3(BOOKSHELF, 1,
                    planks, planks, planks,
                    BOOK, BOOK, BOOK,
                    planks, planks, planks));
        }

        gather.put(COBBLESTONE, new GatherSource(COBBLESTONE,
                List.of("minecraft:stone", "minecraft:cobblestone"), ToolTier.WOOD, "PICKAXE", false));
        gather.put("minecraft:cobbled_deepslate", new GatherSource("minecraft:cobbled_deepslate",
                List.of("minecraft:deepslate", "minecraft:cobbled_deepslate"), ToolTier.WOOD, "PICKAXE", false));
        gather.put(COAL, new GatherSource(COAL,
                List.of("minecraft:coal_ore", "minecraft:deepslate_coal_ore"), ToolTier.WOOD, "PICKAXE", false));
        gather.put(RAW_IRON, new GatherSource(RAW_IRON,
                List.of("minecraft:iron_ore", "minecraft:deepslate_iron_ore"), ToolTier.STONE, "PICKAXE", false));
        gather.put(DIAMOND, new GatherSource(DIAMOND,
                List.of("minecraft:diamond_ore", "minecraft:deepslate_diamond_ore"), ToolTier.IRON, "PICKAXE", false));
        gather.put("minecraft:raw_copper", new GatherSource("minecraft:raw_copper",
                List.of("minecraft:copper_ore", "minecraft:deepslate_copper_ore"), ToolTier.STONE, "PICKAXE", false));
        gather.put("minecraft:dirt", new GatherSource("minecraft:dirt",
                List.of("minecraft:dirt", "minecraft:grass_block"), ToolTier.NONE, "SHOVEL", false));
        gather.put("minecraft:sand", new GatherSource("minecraft:sand",
                List.of("minecraft:sand"), ToolTier.NONE, "SHOVEL", false));
        gather.put("minecraft:gravel", new GatherSource("minecraft:gravel",
                List.of("minecraft:gravel"), ToolTier.NONE, "SHOVEL", false));
        gather.put("minecraft:clay_ball", new GatherSource("minecraft:clay_ball",
                List.of("minecraft:clay"), ToolTier.NONE, "SHOVEL", false));
        gather.put("minecraft:sugar_cane", new GatherSource("minecraft:sugar_cane",
                List.of("minecraft:sugar_cane"), ToolTier.NONE, "ANY", false));
        gather.put(LAPIS_LAZULI, new GatherSource(LAPIS_LAZULI,
                List.of("minecraft:lapis_ore", "minecraft:deepslate_lapis_ore"), ToolTier.STONE, "PICKAXE", false));
        gather.put(OBSIDIAN, new GatherSource(OBSIDIAN,
                List.of("minecraft:obsidian"), ToolTier.DIAMOND, "PICKAXE", false));

        mobDrops.put(LEATHER, new MobDropSource(LEATHER,
                List.of("minecraft:cow", "minecraft:mooshroom", "minecraft:horse", "minecraft:llama"), "SWORD"));

        addRecipe(recipes, ItemRecipe.smelting(IRON_INGOT, RAW_IRON, COAL));
        addRecipe(recipes, ItemRecipe.smelting(IRON_INGOT, RAW_IRON, "minecraft:charcoal"));
        addRecipe(recipes, ItemRecipe.grid3x3(DIAMOND_PICKAXE, 1,
                DIAMOND, DIAMOND, DIAMOND,
                null, STICK, null,
                null, STICK, null));
        addRecipe(recipes, ItemRecipe.grid3x3(DIAMOND_SWORD, 1,
                null, DIAMOND, null,
                null, DIAMOND, null,
                null, STICK, null));
        addRecipe(recipes, ItemRecipe.grid2x2(BOOK, 1,
                PAPER, PAPER,
                PAPER, LEATHER));
        addRecipe(recipes, ItemRecipe.grid3x3(ENCHANTING_TABLE, 1,
                null, BOOK, null,
                DIAMOND, OBSIDIAN, DIAMOND,
                OBSIDIAN, OBSIDIAN, OBSIDIAN));

        // Stone tier tools & furnace.
        addRecipe(recipes, ItemRecipe.grid3x3("minecraft:furnace", 1,
                COBBLESTONE, COBBLESTONE, COBBLESTONE,
                COBBLESTONE, null, COBBLESTONE,
                COBBLESTONE, COBBLESTONE, COBBLESTONE));
        addRecipe(recipes, ItemRecipe.grid3x3("minecraft:stone_pickaxe", 1,
                COBBLESTONE, COBBLESTONE, COBBLESTONE,
                null, STICK, null,
                null, STICK, null));
        addRecipe(recipes, ItemRecipe.grid3x3("minecraft:stone_axe", 1,
                COBBLESTONE, COBBLESTONE, null,
                COBBLESTONE, STICK, null,
                null, STICK, null));
        addRecipe(recipes, ItemRecipe.grid3x3("minecraft:stone_shovel", 1,
                null, COBBLESTONE, null,
                null, STICK, null,
                null, STICK, null));
        addRecipe(recipes, ItemRecipe.grid3x3("minecraft:stone_sword", 1,
                null, COBBLESTONE, null,
                null, COBBLESTONE, null,
                null, STICK, null));
        addRecipe(recipes, ItemRecipe.grid3x3("minecraft:stone_hoe", 1,
                COBBLESTONE, COBBLESTONE, null,
                null, STICK, null,
                null, STICK, null));

        // Lighting & ladders.
        addRecipe(recipes, ItemRecipe.grid2x2("minecraft:torch", 4, COAL, null, STICK, null));
        addRecipe(recipes, ItemRecipe.grid2x2("minecraft:torch", 4, "minecraft:charcoal", null, STICK, null));
        addRecipe(recipes, ItemRecipe.grid3x3("minecraft:ladder", 3,
                STICK, null, STICK,
                STICK, STICK, STICK,
                STICK, null, STICK));

        // Iron tier tools, armor & utility (craftable whenever iron_ingot is in inventory).
        addRecipe(recipes, ItemRecipe.grid3x3("minecraft:iron_pickaxe", 1,
                IRON_INGOT, IRON_INGOT, IRON_INGOT,
                null, STICK, null,
                null, STICK, null));
        addRecipe(recipes, ItemRecipe.grid3x3("minecraft:iron_axe", 1,
                IRON_INGOT, IRON_INGOT, null,
                IRON_INGOT, STICK, null,
                null, STICK, null));
        addRecipe(recipes, ItemRecipe.grid3x3("minecraft:iron_shovel", 1,
                null, IRON_INGOT, null,
                null, STICK, null,
                null, STICK, null));
        addRecipe(recipes, ItemRecipe.grid3x3("minecraft:iron_sword", 1,
                null, IRON_INGOT, null,
                null, IRON_INGOT, null,
                null, STICK, null));
        addRecipe(recipes, ItemRecipe.grid3x3("minecraft:bucket", 1,
                null, null, null,
                IRON_INGOT, null, IRON_INGOT,
                null, IRON_INGOT, null));
        addRecipe(recipes, ItemRecipe.grid2x2("minecraft:shears", 1,
                null, IRON_INGOT,
                IRON_INGOT, null));
        addRecipe(recipes, ItemRecipe.grid3x3("minecraft:shield", 1,
                OAK_PLANKS, IRON_INGOT, OAK_PLANKS,
                OAK_PLANKS, OAK_PLANKS, OAK_PLANKS,
                null, OAK_PLANKS, null));
        addRecipe(recipes, ItemRecipe.grid3x3("minecraft:iron_helmet", 1,
                IRON_INGOT, IRON_INGOT, IRON_INGOT,
                IRON_INGOT, null, IRON_INGOT,
                null, null, null));
        addRecipe(recipes, ItemRecipe.grid3x3("minecraft:iron_chestplate", 1,
                IRON_INGOT, null, IRON_INGOT,
                IRON_INGOT, IRON_INGOT, IRON_INGOT,
                IRON_INGOT, IRON_INGOT, IRON_INGOT));
        addRecipe(recipes, ItemRecipe.grid3x3("minecraft:iron_leggings", 1,
                IRON_INGOT, IRON_INGOT, IRON_INGOT,
                IRON_INGOT, null, IRON_INGOT,
                IRON_INGOT, null, IRON_INGOT));
        addRecipe(recipes, ItemRecipe.grid3x3("minecraft:iron_boots", 1,
                null, null, null,
                IRON_INGOT, null, IRON_INGOT,
                IRON_INGOT, null, IRON_INGOT));

        addRecipe(recipes, ItemRecipe.grid3x3("minecraft:diamond_helmet", 1,
                DIAMOND, DIAMOND, DIAMOND,
                DIAMOND, null, DIAMOND,
                null, null, null));
        addRecipe(recipes, ItemRecipe.grid3x3("minecraft:diamond_chestplate", 1,
                DIAMOND, null, DIAMOND,
                DIAMOND, DIAMOND, DIAMOND,
                DIAMOND, DIAMOND, DIAMOND));
        addRecipe(recipes, ItemRecipe.grid3x3("minecraft:diamond_leggings", 1,
                DIAMOND, DIAMOND, DIAMOND,
                DIAMOND, null, DIAMOND,
                DIAMOND, null, DIAMOND));
        addRecipe(recipes, ItemRecipe.grid3x3("minecraft:diamond_boots", 1,
                null, null, null,
                DIAMOND, null, DIAMOND,
                DIAMOND, null, DIAMOND));

        String powder = "minecraft:gunpowder";
        String sand = "minecraft:sand";
        addRecipe(recipes, ItemRecipe.grid3x3("minecraft:tnt", 1,
                powder, sand, powder,
                sand, powder, sand,
                powder, sand, powder));

        // Food & misc utility.
        addRecipe(recipes, ItemRecipe.grid2x2("minecraft:wheat", 9,
                "minecraft:hay_block", null,
                null, null));
        addRecipe(recipes, ItemRecipe.grid3x3("minecraft:bread", 1,
                null, null, null,
                "minecraft:wheat", "minecraft:wheat", "minecraft:wheat",
                null, null, null));
        addRecipe(recipes, ItemRecipe.grid3x3("minecraft:paper", 3,
                null, null, null,
                "minecraft:sugar_cane", "minecraft:sugar_cane", "minecraft:sugar_cane",
                null, null, null));
        addRecipe(recipes, ItemRecipe.grid3x3("minecraft:white_bed", 1,
                null, null, null,
                "minecraft:white_wool", "minecraft:white_wool", "minecraft:white_wool",
                OAK_PLANKS, OAK_PLANKS, OAK_PLANKS));

        Map<String, List<ItemRecipe>> frozenRecipes = new LinkedHashMap<>();
        for (var e : recipes.entrySet()) {
            frozenRecipes.put(e.getKey(), List.copyOf(e.getValue()));
        }
        return new RecipeCatalog(
                Collections.unmodifiableMap(frozenRecipes),
                Collections.unmodifiableMap(gather),
                Collections.unmodifiableMap(mobDrops),
                Collections.unmodifiableMap(pickaxes));
    }

    private static void addRecipe(Map<String, List<ItemRecipe>> map, ItemRecipe recipe) {
        map.computeIfAbsent(recipe.outputItem(), ignored -> new ArrayList<>()).add(recipe);
    }
}

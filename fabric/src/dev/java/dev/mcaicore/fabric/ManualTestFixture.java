package dev.mcaicore.fabric;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.AABB;

/** Only worlds reserved by the title-screen launcher may be used for fixture writes. */
final class ManualTestFixture {
    static final String WORLD = "mcaicore-manual-test-world";
    private static final String MARKER = "mcaicore-manual-world.id";
    private static final CompoundTag ITEM_MARKER = new CompoundTag();
    private static final BlockPos PAD = new BlockPos(55, 69, 0);
    private static final AABB MANUAL_AREA = new AABB(47, 66, -8, 64, 77, 9);
    private static final AABB[] TEST_AREAS = {
            new AABB(-2, 68, -3, 4, 74, 5), new AABB(14, 68, -3, 19, 74, 5),
            new AABB(30, 68, -3, 35, 74, 5), new AABB(38,65,-5,43,75,7), MANUAL_AREA
    };

    static { ITEM_MARKER.putBoolean("mcaicore_manual_test_controller", true); }

    record Identity(Path root, UUID id) { }

    private ManualTestFixture() { }

    static Path expected(Minecraft client) { return client.getLevelSource().getLevelPath(WORLD); }

    static Identity reserve(Minecraft client) throws IOException {
        Path expected = expected(client);
        Files.createDirectory(expected); // Fails for every pre-existing path, including a symlink.
        Files.writeString(expected.resolve(NavTestFixture.MARKER_FILE), NavTestFixture.markerJson());
        UUID token = UUID.randomUUID();
        Files.writeString(expected.resolve(MARKER), token.toString());
        return new Identity(expected.toRealPath(), token);
    }

    static Identity read(Minecraft client) throws IOException {
        Path expected = expected(client);
        if (!Files.isDirectory(expected, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Fixture directory required");
        Path real = expected.toRealPath();
        if (!real.equals(expected.getParent().toRealPath().resolve(WORLD))) {
            throw new IOException("Redirected fixture directory");
        }
        Path marker = real.resolve(MARKER);
        Path nav = real.resolve(NavTestFixture.MARKER_FILE);
        if (!Files.isRegularFile(marker, LinkOption.NOFOLLOW_LINKS) || Files.size(marker) != 36
                || !Files.isRegularFile(nav, LinkOption.NOFOLLOW_LINKS) || Files.size(nav) > 1024
                || !Files.readString(nav).equals(NavTestFixture.markerJson())) {
            throw new IOException("Fixture markers missing or invalid");
        }
        try {
            return new Identity(real, UUID.fromString(Files.readString(marker)));
        } catch (IllegalArgumentException invalid) {
            throw new IOException("Invalid fixture ID", invalid);
        }
    }

    static boolean matches(IntegratedServer server, Identity world) {
        if (server == null || server.isPublished() || world == null) return false;
        try {
            return server.getWorldPath(LevelResource.ROOT).toRealPath().equals(world.root());
        } catch (IOException unavailable) {
            return false;
        }
    }

    static ServerPlayer authorizedPlayer(IntegratedServer server, Identity world, UUID playerId) {
        if (!matches(server, world)) return null;
        try {
            Path marker = world.root().resolve(MARKER);
            if (!Files.isRegularFile(marker, LinkOption.NOFOLLOW_LINKS) || Files.size(marker) != 36
                    || !Files.readString(marker).equals(world.id().toString())) return null;
        } catch (IOException unavailable) {
            return null;
        }
        var players = server.getPlayerList().getPlayers();
        if (players.size() != 1) return null;
        ServerPlayer player = players.getFirst();
        return player.getUUID().equals(playerId) && player.level().dimension() == Level.OVERWORLD ? player : null;
    }

    static boolean isController(ItemStack stack) {
        var data = stack.get(DataComponents.CUSTOM_DATA);
        return stack.is(Items.COMPASS) && data != null && data.matchedBy(ITEM_MARKER);
    }

    static ItemStack controller() {
        var item = new ItemStack(Items.COMPASS);
        item.set(DataComponents.CUSTOM_NAME, ManualTestRunner.ui("title"));
        item.set(DataComponents.CUSTOM_DATA, CustomData.of(ITEM_MARKER.copy()));
        return item;
    }

    static boolean hasController(Player player) {
        for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
            if (isController(player.getInventory().getItem(i))) return true;
        }
        return false;
    }

    static boolean giveController(ServerPlayer player) {
        var inv = player.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            var stack = inv.getItem(i);
            if (isController(stack)) {
                stack.set(DataComponents.CUSTOM_NAME, ManualTestRunner.ui("title"));
                return true;
            }
        }
        return inv.add(controller());
    }

    static boolean restore(ServerLevel level, BooleanSupplier valid) {
        for (AABB area : TEST_AREAS) {
            if (!valid.getAsBoolean()) return false;
            for (var entity : level.getEntities((net.minecraft.world.entity.Entity) null, area, e -> !(e instanceof Player))) {
                entity.discard();
            }
        }
        if (!valid.getAsBoolean()) return false;
        NavTestFixture.buildAllLanes(level);
        for (BlockPos pos : BlockPos.betweenClosed(47, 66, -8, 63, 76, 8)) {
            if (!valid.getAsBoolean()) return false;
            var block = pos.getY() == 68 || (pos.getX() >= 59 && pos.getY() <= 71) ? Blocks.STONE : Blocks.AIR;
            var state = block.defaultBlockState();
            if (level.getBlockState(pos) != state) level.setBlockAndUpdate(pos, state);
        }
        return true;
    }

    static boolean prepare(IntegratedServer server, ServerPlayer player, ManualTestCatalog.Scenario scenario,
                           BooleanSupplier valid) {
        var level = server.getLevel(Level.OVERWORLD);
        if (level == null || !player.isAlive() || !valid.getAsBoolean()) return false;
        if (!restore(level, valid)) return false;
        if (!valid.getAsBoolean()) return false;
        player.stopUsingItem();
        player.removeAllEffects();
        player.setHealth(player.getMaxHealth());
        player.setRemainingFireTicks(0);
        player.setAirSupply(player.getMaxAirSupply());
        player.getFoodData().setFoodLevel(20);
        player.getFoodData().setSaturation(5f);
        player.setGameMode(GameType.SURVIVAL);
        player.getInventory().clearContent();
        player.getInventory().setItem(0, new ItemStack(Items.IRON_PICKAXE));
        player.getInventory().setItem(1, controller());
        player.getInventory().setItem(2, new ItemStack(Items.COOKED_BEEF, 8));
        player.getInventory().setSelectedSlot(0);
        if (!valid.getAsBoolean()) return false;
        if (scenario.automated()) return NavTestFixture.placePlayerAtStart(level, player, scenario.route());
        var trial = Playtest.of(scenario);
        if (trial != null) trial.prepare(server, level, player);
        player.setDeltaMovement(0, 0, 0);
        return player.teleportTo(level, PAD.getX() + 0.5, PAD.getY(), PAD.getZ() + 0.5,
                java.util.Set.of(), -90.0f, 0.0f, true);
    }
}

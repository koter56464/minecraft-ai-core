package dev.mcaicore.fabric;

import net.minecraft.client.server.IntegratedServer;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;

/** Only invoked through the marked, unpublished, single-player fixture. */
enum Playtest {
    ORE("Открытая руда", "Сравните ближний и дальний блоки. Бот должен сразу добыть ближний и подобрать железо.", "raw_iron",1),
    HAND("Экономия прочности", "Лопаты нет. Проверьте руку при копании и прочность кирки после подбора.", "dirt",2),
    PICKUP("Подбор на уступе", "Проследите за тремя кусками железа, спуском, подбором и выходом.", "raw_iron",3),
    SHIELD("Щит и взрыв", "Щит во второй руке. Проверьте направление, блок и фактическую потерю здоровья."),
    KNOCKBACK("Отбрасывание", "Отметьте, удалось ли оттолкнуть крипера до взрыва."),
    COLLATERAL("Взрыв рядом с зомби", "Проверьте урон зомби и безопасность игрока."),
    CROSS("Криперы с двух сторон", "Проверьте суммарный урон от двух взрывов и путь отхода."),
    COVER("Разрушение укрытий", "Два запала разной длительности. Проверьте, осталось ли второе укрытие после первого взрыва."),
    RUN("Мимо мобов", "На пути к железу два зомби. Проверьте, удалось ли пройти без боя.", "raw_iron",1),
    MIXED("Совместная атака", "Крипер, скелет и зомби. Отметьте промахи защиты и лишние остановки."),
    HUMAN("HUMAN и F8/F9", "На пути к руде нажмите W или атаку. При повторе нажмите F8, в том числе в GUI. F9 должен снять удержание без возобновления.", "raw_iron",1);

    final String title, instructions, item;
    final int count;
    Playtest(String title,String instructions) { this(title,instructions,null,0); }
    Playtest(String title,String instructions,String item,int count) {
        this.title=title;
        this.instructions=instructions;
        this.item=item==null?null:"minecraft:"+item;
        this.count=count;
    }
    boolean combat() { return item==null || this==RUN; }
    static Playtest of(ManualTestCatalog.Scenario s) {
        return s.id().startsWith("PLAY/")?valueOf(s.id().substring(5)):null;
    }

    void prepare(IntegratedServer server,ServerLevel level,ServerPlayer p) {
        server.setDifficulty(net.minecraft.world.Difficulty.NORMAL,true);
        server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput(),
                "gamerule minecraft:spawn_mobs false");
        for (var pos:BlockPos.betweenClosed(47,67,-8,63,76,8)) {
            boolean rim=pos.getX()==47 || pos.getX()==63 || Math.abs(pos.getZ())==8;
            var block=pos.getY()==67 || (rim && pos.getY()<=72)?Blocks.OBSIDIAN:
                    pos.getY()==68?Blocks.STONE:Blocks.AIR;
            if (!level.getBlockState(pos).is(block)) level.setBlockAndUpdate(pos,block.defaultBlockState());
        }
        if (combat()) {
            p.setItemSlot(EquipmentSlot.OFFHAND,new ItemStack(Items.SHIELD));
            if (this!=RUN) p.getInventory().setItem(0,new ItemStack(Items.IRON_SWORD));
        }
        switch (this) {
            case ORE -> {
                level.setBlockAndUpdate(new BlockPos(57,69,0),Blocks.IRON_ORE.defaultBlockState());
                level.setBlockAndUpdate(new BlockPos(61,69,2),Blocks.IRON_ORE.defaultBlockState());
            }
            case HAND -> {
                for (int x=57;x<=58;x++) level.setBlockAndUpdate(new BlockPos(x,69,0),Blocks.DIRT.defaultBlockState());
            }
            case PICKUP -> {
                for (var pos:BlockPos.betweenClosed(57,68,-2,60,68,2))
                    level.setBlockAndUpdate(pos,Blocks.AIR.defaultBlockState());
                for (int z=-1;z<=1;z++) level.setBlockAndUpdate(new BlockPos(58,68,z),Blocks.IRON_ORE.defaultBlockState());
            }
            case RUN,HUMAN -> level.setBlockAndUpdate(new BlockPos(62,69,0),Blocks.IRON_ORE.defaultBlockState());
            case COVER -> {
                for (var pos:BlockPos.betweenClosed(56,69,-1,57,69,1))
                    level.setBlockAndUpdate(pos,Blocks.DIRT.defaultBlockState());
            }
            default -> {}
        }
    }

    boolean spawn(IntegratedServer server,ServerPlayer player) {
        var source=server.createCommandSourceStack().withSuppressedOutput();
        var commands=switch (this) {
            case SHIELD -> new String[]{"creeper 59.5 69 0.5 {ignited:1b}"};
            case KNOCKBACK -> new String[]{"creeper 58 69 0.5"};
            case COLLATERAL -> new String[]{"creeper 59 69 0.5 {ignited:1b}", "zombie 59 69 1.5"};
            case CROSS -> new String[]{"creeper 59 69 0.5 {ignited:1b}", "creeper 52 69 0.5 {ignited:1b}"};
            case COVER -> new String[]{"creeper 58.5 69 0.5 {ignited:1b,Fuse:18s,NoAI:1b}",
                    "creeper 59.5 69 3.5 {ignited:1b,Fuse:46s,NoAI:1b}"};
            case RUN -> new String[]{"zombie 59 69 3", "zombie 60 69 -2"};
            case MIXED -> new String[]{"creeper 59 69 0.5", "skeleton 51 69 3", "zombie 56 69 -4"};
            default -> new String[0];
        };
        for (var command:commands) {
            if (server.isPublished()) return false;
            server.getCommands().performPrefixedCommand(source,"summon "+command);
        }
        return player.level().getEntities(player,new AABB(47,68,-8,64,76,9), e->e instanceof Enemy).size()>=commands.length;
    }
}

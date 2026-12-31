package com.example.villagewars;

import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.LadderBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.server.ServerLifecycleHooks;

/**
 * Wirtschaftsschwerpunkt (vom Anführer gewählt) und sichtbares Dorfwachstum (neue Häuser).
 * Alles wird in SettlementData.relations abgelegt: "F:id" = Schwerpunkt, "H:id" = gebaute Häuser.
 */
public class Growth {
    public static final int F_NONE = 0, F_FOOD = 1, F_WOOD = 2, F_IRON = 3, F_GOLD = 4;
    public static final String[] FOCUS_NAMES = {"Ausgewogen", "Nahrung", "Holz", "Eisen", "Gold"};

    static final int MAX_HOUSES = 12;
    static final int HOUSE_WOOD = 12;
    static final int SHOW_RANGE = 80;

    private final RandomSource rnd = RandomSource.create();

    public static int getFocus(SettlementData d, Settlement s) {
        return d.relations.getOrDefault("F:" + s.id, 0);
    }

    public static void setFocus(SettlementData d, Settlement s, int f) {
        d.relations.put("F:" + s.id, f);
        d.setDirty();
    }

    public static int getHouses(SettlementData d, Settlement s) {
        return d.relations.getOrDefault("H:" + s.id, 0);
    }

    @SubscribeEvent
    public void onServerTick(TickEvent.ServerTickEvent e) {
        if (e.phase != TickEvent.Phase.END) return;
        MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        if (server == null) return;
        int t = server.getTickCount();
        ServerLevel level = server.overworld();
        if (t % 1200 == 300) bonus(level);
        if (t % 200 == 100) grow(level);
        if (t % 400 == 50) feedRecruits(level);
    }

    /** Zusätzliche Produktion im gewählten Schwerpunkt (pro Minute). */
    private void bonus(ServerLevel level) {
        SettlementData d = SettlementData.get(level);
        for (Settlement s : d.settlements) {
            int f = getFocus(d, s);
            if (f == F_NONE) continue;
            double pop = s.population;
            switch (f) {
                case F_FOOD -> s.food += pop * 0.8;
                case F_WOOD -> s.wood += pop * 0.5;
                case F_IRON -> s.iron += pop * 0.25;
                case F_GOLD -> s.gold += pop * 0.12;
                default -> {
                }
            }
        }
        d.setDirty();
    }

    // ------------------------------------------------------------------ Dorfplan
    // Bauwerke werden als Versatz zum Dorfzentrum in relations abgelegt: "B<art>:<id>" (0 = nicht gebaut)
    static final int KEEP = 0, BARRACKS = 1, FARM = 2, TOWER0 = 3; // Türme: 3..6
    static final int WALL0 = 7; // Mauerabschnitte: 7..10

    private static String bkey(int kind, Settlement s) { return "B" + kind + ":" + s.id; }

    static boolean built(SettlementData d, Settlement s, int kind) {
        return d.relations.getOrDefault(bkey(kind, s), 0) != 0;
    }

    private static int encode(int dx, int dz) { return ((dx + 512) << 12) | (dz + 512); }

    private static BlockPos decode(Settlement s, int v) {
        return new BlockPos(s.center.getX() + (v >> 12) - 512, 0, s.center.getZ() + (v & 4095) - 512);
    }

    public static int towerCount(SettlementData d, Settlement s) {
        int n = 0;
        for (int i = 0; i < 4; i++) if (built(d, s, TOWER0 + i)) n++;
        return n;
    }

    /** Plattformen der gebauten Wachtürme (oben, wo die Bogenschützen stehen). */
    public static List<BlockPos> towerTops(ServerLevel level, SettlementData d, Settlement s) {
        List<BlockPos> list = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            int v = d.relations.getOrDefault(bkey(TOWER0 + i, s), 0);
            if (v == 0) continue;
            BlockPos o = decode(s, v);
            int cx = o.getX() + 2, cz = o.getZ() + 2;
            if (!level.hasChunkAt(new BlockPos(cx, 64, cz))) continue;
            int h = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, cx, cz);
            list.add(new BlockPos(cx, h, cz));
        }
        return list;
    }

    private static double baseAngle(Settlement s) {
        return Math.toRadians(Math.abs(s.id.hashCode()) % 360);
    }

    /** Rekruten des Anführers in der Nähe seiner Dörfer werden aus dem Dorfvorrat satt (Hunger wird aufgefüllt). */
    private void feedRecruits(ServerLevel level) {
        SettlementData d = SettlementData.get(level);
        for (Settlement s : d.settlements) {
            if (s.owner == null || !level.hasChunkAt(s.center)) continue;
            int reach = Math.min(200, Math.max(64, Simulation.radius(d, s)));
            for (Mob m : level.getEntitiesOfClass(Mob.class, new AABB(s.center).inflate(reach))) {
                if (!m.isAlive() || !s.owner.equals(War.ownerOf(m))) continue;
                try {
                    float hunger = ((Number) m.getClass().getMethod("getHunger").invoke(m)).floatValue();
                    if (hunger >= 70f || s.food < 1) continue;
                    m.getClass().getMethod("setHunger", float.class).invoke(m, 100f);
                    s.spend(0, 0.5);
                    d.setDirty();
                } catch (Throwable ignored) {
                    return; // Recruits-Version ohne Hunger-Methoden: nichts tun
                }
            }
        }
    }

    private void grow(ServerLevel level) {
        SettlementData d = SettlementData.get(level);
        for (Settlement s : d.settlements) {
            if (s.owner != null) continue;               // dein Dorf baust du selbst
            if (!playerNear(level, s.center)) continue;
            if (buildPlanned(level, d, s)) return;       // höchstens ein Bauwerk pro Durchlauf
            if (spawnKing(level, d, s)) continue;
            int houses = getHouses(d, s);
            if (s.neglect >= 10 || houses >= MAX_HOUSES || s.wood < HOUSE_WOOD || s.population < 6 + houses * 3) continue;
            double b = baseAngle(s);                      // Wohnviertel
            BlockPos site = findSite(level, s, 5, 6, b, b + Math.toRadians(140), 12 + Math.min(28, houses * 2), 20 + Math.min(28, houses * 2), 1);
            if (site == null) continue;
            buildHouse(level, site);
            s.spend(1, HOUSE_WOOD);
            d.relations.put("H:" + s.id, houses + 1);
            d.setDirty();
            Simulation.tell(level, s.center, 120, Component.literal("[Dorf] " + s.name
                    + " wächst: ein neues Haus ist entstanden.").withStyle(ChatFormatting.GREEN));
            return;
        }
    }

    /** Baut das nächste Bauwerk des Dorfplans, falls das Dorf es sich leisten kann. */
    private boolean buildPlanned(ServerLevel level, SettlementData d, Settlement s) {
        double b = baseAngle(s);
        // Farm im Farmgebiet
        if (!built(d, s, FARM) && s.population >= 4 && s.wood >= 10) {
            BlockPos o = findSite(level, s, 11, 11, b + Math.toRadians(220), b + Math.toRadians(350), 22, 34, 2);
            if (o == null) return false;
            buildFarm(level, o);
            return finish(level, d, s, FARM, o, 10, 0, 0, "ein Farmgebiet");
        }
        // Werkstatt mit Arbeitsplätzen, solange Dorfbewohner ohne Beruf da sind
        int ws = d.relations.getOrDefault("WS:" + s.id, 0);
        if (s.jobless > 0 && ws < 1 + s.population / 12 && s.population >= 5 && s.wood >= 15) {
            BlockPos o = findSite(level, s, 9, 5, 0, Math.PI * 2, 10, 30, 2);
            if (o == null) return false;
            buildWorkshop(level, o);
            d.relations.put("WS:" + s.id, ws + 1);
            s.spend(1, 15);
            d.setDirty();
            Simulation.tell(level, s.center, 160, Component.literal("[Dorf] " + s.name + " baut eine Werkstatt.").withStyle(ChatFormatting.GREEN));
            return true;
        }
        // Königshalle in der Dorfmitte
        if (!built(d, s, KEEP) && s.population >= 8 && s.wood >= 40 && s.iron >= 10) {
            BlockPos o = findSite(level, s, 11, 11, 0, Math.PI * 2, 8, 18, 2);
            if (o == null) return false;
            buildKeep(level, o, s);
            return finish(level, d, s, KEEP, o, 40, 10, 0, "eine Königshalle");
        }
        // Kaserne im Militärgebiet
        if (built(d, s, KEEP) && !built(d, s, BARRACKS) && s.population >= 10 && s.wood >= 30 && s.iron >= 15) {
            BlockPos o = findSite(level, s, 9, 7, b + Math.toRadians(150), b + Math.toRadians(210), 18, 30, 2);
            if (o == null) return false;
            buildBarracks(level, o);
            return finish(level, d, s, BARRACKS, o, 30, 15, 0, "eine Kaserne");
        }
        // Sehr reiche Dörfer: höchstens 2 Wachtürme und bis zu 4 Mauerabschnitte
        if (built(d, s, BARRACKS) && Equipment.tier(s) >= 3) {
            if (s.wood >= 20 && s.iron >= 25 && s.gold >= 3) {
                for (int i = 0; i < 2; i++) {
                    if (built(d, s, TOWER0 + i)) continue;
                    double a = b + Math.toRadians(25 + 90 * i);
                    BlockPos o = findSite(level, s, 5, 5, a - 0.25, a + 0.25, 34, 44, 3);
                    if (o == null) break;
                    buildTower(level, o);
                    return finish(level, d, s, TOWER0 + i, o, 20, 25, 3, "einen Wachturm");
                }
            }
            int seg = d.relations.getOrDefault("WN:" + s.id, 0);
            if (seg < WALL_SEGMENTS && towerCount(d, s) >= 1 && s.wood >= 10 && s.iron >= 20 && s.gold >= 2) {
                if (!buildWallSegment(level, s, seg)) return false;
                s.spend(1, 10);
                s.spend(2, 20);
                s.spend(3, 2);
                d.relations.put("WN:" + s.id, seg + 1);
                d.setDirty();
                if (seg + 1 == WALL_SEGMENTS) {
                    Simulation.tell(level, s.center, 160, Component.literal("[Dorf] " + s.name
                            + " hat die Stadtmauer fertiggestellt.").withStyle(ChatFormatting.GREEN));
                }
                return true;
            }
        }
        return false;
    }

    private boolean finish(ServerLevel level, SettlementData d, Settlement s, int kind, BlockPos o,
                           int wood, int iron, int gold, String what) {
        s.spend(1, wood);
        s.spend(2, iron);
        s.spend(3, gold);
        d.relations.put(bkey(kind, s), encode(o.getX() - s.center.getX(), o.getZ() - s.center.getZ()));
        d.setDirty();
        Simulation.tell(level, s.center, 160, Component.literal("[Dorf] " + s.name + " baut " + what + ".")
                .withStyle(ChatFormatting.GREEN));
        return true;
    }

    /** Stellt den König in die Halle, falls er fehlt. */
    private boolean spawnKing(ServerLevel level, SettlementData d, Settlement s) {
        int v = d.relations.getOrDefault(bkey(KEEP, s), 0);
        if (v == 0) return false;
        BlockPos o = decode(s, v);
        BlockPos at = new BlockPos(o.getX() + 5, 0, o.getZ() + 2);
        if (!level.hasChunkAt(at)) return false;
        for (Villager k : level.getEntitiesOfClass(Villager.class, new AABB(at).inflate(40))) {
            if (k.getPersistentData().getBoolean("vw_king")) return false;
        }
        int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, at.getX(), at.getZ());
        Villager king = EntityType.VILLAGER.create(level);
        if (king == null) return false;
        king.moveTo(at.getX() + 0.5, y, at.getZ() + 0.5, 0f, 0f);
        king.getPersistentData().putBoolean("vw_king", true);
        king.setCustomName(Component.literal("König von " + s.name).withStyle(ChatFormatting.GOLD));
        king.setCustomNameVisible(true);
        king.setPersistenceRequired();
        king.setInvulnerable(true);
        king.setNoAi(true);
        king.finalizeSpawn(level, level.getCurrentDifficultyAt(king.blockPosition()), MobSpawnType.EVENT, null, null);
        level.addFreshEntity(king);
        return true;
    }

    private static boolean playerNear(ServerLevel level, BlockPos c) {
        for (ServerPlayer p : level.players()) {
            if (Simulation.horizDistSq(p.blockPosition(), c) <= (double) SHOW_RANGE * SHOW_RANGE) return true;
        }
        return false;
    }

    private static boolean groundOk(ServerLevel level, BlockPos below) {
        BlockState st = level.getBlockState(below);
        return st.is(BlockTags.DIRT) || st.is(BlockTags.SAND) || st.is(BlockTags.BASE_STONE_OVERWORLD);
    }

    /**
     * Sucht eine freie Fläche w x d im Winkelbereich [a0,a1] (Bogenmaß) und Abstand [r0,r1] vom Zentrum.
     * tol = erlaubter Höhenunterschied. Gibt die Ecke (x0, höchste Bodenhöhe, z0) zurück.
     */
    private BlockPos findSite(ServerLevel level, Settlement s, int w, int dd, double a0, double a1, int r0, int r1, int tol) {
        for (int attempt = 0; attempt < 30; attempt++) {
            double ang = a0 + rnd.nextDouble() * (a1 - a0);
            int r = r0 + rnd.nextInt(Math.max(1, r1 - r0 + 1));
            int x0 = s.center.getX() + (int) Math.round(Math.cos(ang) * r);
            int z0 = s.center.getZ() + (int) Math.round(Math.sin(ang) * r);
            if (!level.hasChunkAt(new BlockPos(x0, 64, z0)) || !level.hasChunkAt(new BlockPos(x0 + w, 64, z0 + dd))) continue;
            int min = Integer.MAX_VALUE, max = Integer.MIN_VALUE;
            boolean ok = true;
            for (int dx = 0; dx < w && ok; dx++) {
                for (int dz = 0; dz < dd && ok; dz++) {
                    int hh = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x0 + dx, z0 + dz);
                    min = Math.min(min, hh);
                    max = Math.max(max, hh);
                    if (!groundOk(level, new BlockPos(x0 + dx, hh - 1, z0 + dz))) ok = false;
                }
            }
            if (ok && max - min <= tol) return new BlockPos(x0, max, z0);
        }
        return null;
    }

    /** Macht die Fläche eben: Luft darüber, Fundament darunter. height = benötigte Höhe über dem Boden. */
    private static void prepare(ServerLevel level, BlockPos o, int w, int d, int height) {
        for (int dx = 0; dx < w; dx++) {
            for (int dz = 0; dz < d; dz++) {
                for (int dy = 0; dy < height; dy++) {
                    BlockPos p = new BlockPos(o.getX() + dx, o.getY() + dy, o.getZ() + dz);
                    if (!level.getBlockState(p).isAir()) put(level, p, Blocks.AIR.defaultBlockState());
                }
                for (int dy = 1; dy <= 8; dy++) {
                    BlockPos p = new BlockPos(o.getX() + dx, o.getY() - dy, o.getZ() + dz);
                    if (level.getBlockState(p).canOcclude()) break;
                    put(level, p, Blocks.DIRT.defaultBlockState());
                }
            }
        }
    }

    private static void put(ServerLevel level, BlockPos pos, BlockState st) {
        level.setBlock(pos, st, Block.UPDATE_ALL);
    }

    /** Farbpaletten für Häuser: Wand, Pfosten, Dachtreppe, Dachplatte. */
    private static final Block[][] PALETTES = {
            {Blocks.OAK_PLANKS, Blocks.OAK_LOG, Blocks.SPRUCE_STAIRS, Blocks.SPRUCE_SLAB},
            {Blocks.SPRUCE_PLANKS, Blocks.SPRUCE_LOG, Blocks.DARK_OAK_STAIRS, Blocks.DARK_OAK_SLAB},
            {Blocks.BIRCH_PLANKS, Blocks.BIRCH_LOG, Blocks.OAK_STAIRS, Blocks.OAK_SLAB},
            {Blocks.COBBLESTONE, Blocks.OAK_LOG, Blocks.BRICK_STAIRS, Blocks.BRICK_SLAB},
            {Blocks.OAK_PLANKS, Blocks.DARK_OAK_LOG, Blocks.STONE_BRICK_STAIRS, Blocks.STONE_BRICK_SLAB},
    };
    private static final Block[] POTS = {Blocks.POTTED_POPPY, Blocks.POTTED_DANDELION, Blocks.POTTED_BLUE_ORCHID,
            Blocks.POTTED_CORNFLOWER, Blocks.POTTED_RED_TULIP, Blocks.POTTED_OXEYE_DAISY};
    private static final Block[] RUGS = {Blocks.RED_CARPET, Blocks.BLUE_CARPET, Blocks.GREEN_CARPET, Blocks.BROWN_CARPET, Blocks.YELLOW_CARPET};

    /** Haus 5x5 mit zufälliger Farbe, Dachrichtung, Kamin, Blumentöpfen, Laterne und Einrichtung. */
    private void buildHouse(ServerLevel level, BlockPos o) {
        int x0 = o.getX(), y = o.getY(), z0 = o.getZ();
        Block[] pal = PALETTES[rnd.nextInt(PALETTES.length)];
        boolean alongZ = rnd.nextBoolean();
        BlockState planks = pal[0].defaultBlockState();
        BlockState log = pal[1].defaultBlockState();
        BlockState stone = Blocks.COBBLESTONE.defaultBlockState();
        BlockState air = Blocks.AIR.defaultBlockState();
        prepare(level, o, 5, 5, 9);
        for (int dx = 0; dx < 5; dx++) {
            for (int dz = 0; dz < 5; dz++) {
                put(level, new BlockPos(x0 + dx, y - 1, z0 + dz), Blocks.SPRUCE_PLANKS.defaultBlockState());
                boolean edge = dx == 0 || dx == 4 || dz == 0 || dz == 4;
                boolean corner = (dx == 0 || dx == 4) && (dz == 0 || dz == 4);
                for (int dy = 0; dy < 3; dy++) {
                    BlockPos p = new BlockPos(x0 + dx, y + dy, z0 + dz);
                    if (!edge) put(level, p, air);
                    else if (corner) put(level, p, log);
                    else put(level, p, dy == 0 ? stone : planks);
                }
                put(level, new BlockPos(x0 + dx, y + 3, z0 + dz), planks);
            }
        }
        // Satteldach (Firstrichtung zufällig)
        for (int k = -1; k <= 5; k++) {
            for (int c = -1; c <= 5; c++) {
                int layer = c == -1 || c == 5 ? 3 : (c == 0 || c == 4 ? 4 : 5);
                Direction face = c < 2 ? (alongZ ? Direction.EAST : Direction.SOUTH) : (alongZ ? Direction.WEST : Direction.NORTH);
                BlockPos p = alongZ ? new BlockPos(x0 + c, y + layer, z0 + k) : new BlockPos(x0 + k, y + layer, z0 + c);
                if (c == 2) put(level, p, pal[3].defaultBlockState());
                else put(level, p, pal[2].defaultBlockState().setValue(StairBlock.FACING, face));
            }
        }
        for (int k : new int[]{0, 4}) { // Giebelfüllung
            for (int c = 1; c <= 3; c++) put(level, alongZ ? new BlockPos(x0 + c, y + 4, z0 + k) : new BlockPos(x0 + k, y + 4, z0 + c), planks);
            put(level, alongZ ? new BlockPos(x0 + 2, y + 5, z0 + k) : new BlockPos(x0 + k, y + 5, z0 + 2), planks);
        }
        // Kamin
        for (int dy = 0; dy <= 7; dy++) put(level, new BlockPos(x0 + 1, y + dy, z0 + 1), stone);
        put(level, new BlockPos(x0 + 1, y + 8, z0 + 1), Blocks.COBBLESTONE_WALL.defaultBlockState());
        put(level, new BlockPos(x0 + 2, y, z0 + 1), Blocks.CAMPFIRE.defaultBlockState().setValue(BlockStateProperties.LIT, false));
        // Fenster, Tür, Stufe
        BlockState pane = Blocks.GLASS_PANE.defaultBlockState();
        put(level, new BlockPos(x0, y + 1, z0 + 2), pane);
        put(level, new BlockPos(x0 + 4, y + 1, z0 + 2), pane);
        put(level, new BlockPos(x0 + 3, y + 1, z0), pane);
        if (rnd.nextInt(3) == 0) put(level, new BlockPos(x0 + 1, y + 1, z0 + 4), pane);
        door(level, new BlockPos(x0 + 2, y, z0 + 4), Direction.SOUTH);
        put(level, new BlockPos(x0 + 2, y, z0 + 5), Blocks.COBBLESTONE_SLAB.defaultBlockState());
        // Blumentöpfe vor den Fenstern, Laterne am Eingang
        put(level, new BlockPos(x0 - 1, y, z0 + 2), POTS[rnd.nextInt(POTS.length)].defaultBlockState());
        put(level, new BlockPos(x0 + 5, y, z0 + 2), POTS[rnd.nextInt(POTS.length)].defaultBlockState());
        put(level, new BlockPos(x0 + 1, y, z0 + 5), Blocks.OAK_FENCE.defaultBlockState());
        put(level, new BlockPos(x0 + 1, y + 1, z0 + 5), Blocks.LANTERN.defaultBlockState());
        if (rnd.nextBoolean()) put(level, new BlockPos(x0 + 4, y, z0 + 5), Blocks.BARREL.defaultBlockState());
        else put(level, new BlockPos(x0 + 4, y, z0 + 5), Blocks.HAY_BLOCK.defaultBlockState());
        // Einrichtung
        bed(level, new BlockPos(x0 + 3, y, z0 + 3));
        put(level, new BlockPos(x0 + 3, y, z0 + 1), Blocks.CRAFTING_TABLE.defaultBlockState());
        put(level, new BlockPos(x0 + 1, y, z0 + 3), rnd.nextBoolean() ? Blocks.BARREL.defaultBlockState() : Blocks.CHEST.defaultBlockState());
        put(level, new BlockPos(x0 + 2, y, z0 + 2), RUGS[rnd.nextInt(RUGS.length)].defaultBlockState());
        put(level, new BlockPos(x0 + 2, y + 2, z0 + 2), Blocks.LANTERN.defaultBlockState().setValue(BlockStateProperties.HANGING, true));
    }

    private static void fill(ServerLevel level, int x0, int y0, int z0, int x1, int y1, int z1, BlockState st) {
        for (int x = x0; x <= x1; x++)
            for (int y = y0; y <= y1; y++)
                for (int z = z0; z <= z1; z++) put(level, new BlockPos(x, y, z), st);
    }

    private static void door(ServerLevel level, BlockPos p, Direction facing) {
        BlockState door = Blocks.OAK_DOOR.defaultBlockState().setValue(DoorBlock.FACING, facing);
        put(level, p, door.setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER));
        put(level, p.above(), door.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER));
    }

    private static void bed(ServerLevel level, BlockPos foot) {
        BlockState bed = Blocks.RED_BED.defaultBlockState().setValue(BedBlock.FACING, Direction.NORTH);
        put(level, foot, bed.setValue(BedBlock.PART, BedPart.FOOT));
        put(level, foot.north(), bed.setValue(BedBlock.PART, BedPart.HEAD));
    }

    /** Königshalle 11x11 aus Steinziegeln: Zinnen, Thron aus Gold, roter Teppich. */
    private void buildKeep(ServerLevel level, BlockPos o, Settlement s) {
        int x0 = o.getX(), y = o.getY(), z0 = o.getZ();
        prepare(level, o, 11, 11, 10);
        BlockState brick = Blocks.STONE_BRICKS.defaultBlockState();
        fill(level, x0, y - 1, z0, x0 + 10, y - 1, z0 + 10, brick);
        for (int dx = 0; dx < 11; dx++) {
            for (int dz = 0; dz < 11; dz++) {
                boolean edge = dx == 0 || dx == 10 || dz == 0 || dz == 10;
                for (int dy = 0; dy < 5; dy++) put(level, new BlockPos(x0 + dx, y + dy, z0 + dz), edge ? brick : Blocks.AIR.defaultBlockState());
                put(level, new BlockPos(x0 + dx, y + 5, z0 + dz), brick);
                if (edge) {
                    boolean corner = (dx == 0 || dx == 10) && (dz == 0 || dz == 10);
                    if (corner) fill(level, x0 + dx, y + 6, z0 + dz, x0 + dx, y + 7, z0 + dz, brick);
                    else if ((dx + dz) % 2 == 0) put(level, new BlockPos(x0 + dx, y + 6, z0 + dz), Blocks.STONE_BRICK_WALL.defaultBlockState());
                }
            }
        }
        BlockState pane = Blocks.GLASS_PANE.defaultBlockState();
        for (int i : new int[]{3, 7}) {
            put(level, new BlockPos(x0, y + 2, z0 + i), pane);
            put(level, new BlockPos(x0 + 10, y + 2, z0 + i), pane);
            put(level, new BlockPos(x0 + i, y + 2, z0), pane);
        }
        door(level, new BlockPos(x0 + 5, y, z0 + 10), Direction.SOUTH);
        for (int dz = 2; dz <= 9; dz++) put(level, new BlockPos(x0 + 5, y, z0 + dz), Blocks.RED_CARPET.defaultBlockState());
        put(level, new BlockPos(x0 + 5, y, z0 + 1), Blocks.GOLD_BLOCK.defaultBlockState());
        put(level, new BlockPos(x0 + 5, y + 1, z0 + 1), Blocks.RED_BANNER.defaultBlockState());
        BlockState torch = Blocks.TORCH.defaultBlockState();
        for (int[] c : new int[][]{{1, 1}, {9, 1}, {1, 9}, {9, 9}, {1, 5}, {9, 5}}) put(level, new BlockPos(x0 + c[0], y, z0 + c[1]), torch);
    }

    /** Kaserne 9x7: Betten für die Soldaten. */
    private void buildBarracks(ServerLevel level, BlockPos o) {
        int x0 = o.getX(), y = o.getY(), z0 = o.getZ();
        prepare(level, o, 9, 7, 8);
        BlockState wall = Blocks.COBBLESTONE.defaultBlockState();
        BlockState log = Blocks.SPRUCE_LOG.defaultBlockState();
        BlockState roof = Blocks.SPRUCE_PLANKS.defaultBlockState();
        fill(level, x0, y - 1, z0, x0 + 8, y - 1, z0 + 6, Blocks.SPRUCE_PLANKS.defaultBlockState());
        for (int dx = 0; dx < 9; dx++) {
            for (int dz = 0; dz < 7; dz++) {
                boolean edge = dx == 0 || dx == 8 || dz == 0 || dz == 6;
                boolean corner = (dx == 0 || dx == 8) && (dz == 0 || dz == 6);
                for (int dy = 0; dy < 3; dy++) put(level, new BlockPos(x0 + dx, y + dy, z0 + dz), !edge ? Blocks.AIR.defaultBlockState() : (corner ? log : wall));
                put(level, new BlockPos(x0 + dx, y + 3, z0 + dz), roof);
            }
        }
        put(level, new BlockPos(x0, y + 1, z0 + 3), Blocks.GLASS_PANE.defaultBlockState());
        put(level, new BlockPos(x0 + 8, y + 1, z0 + 3), Blocks.GLASS_PANE.defaultBlockState());
        door(level, new BlockPos(x0 + 4, y, z0 + 6), Direction.SOUTH);
        for (int x : new int[]{1, 3, 5, 7}) bed(level, new BlockPos(x0 + x, y, z0 + 2));
        put(level, new BlockPos(x0 + 4, y, z0 + 4), Blocks.TORCH.defaultBlockState());
        put(level, new BlockPos(x0 + 4, y + 4, z0 + 3), Blocks.RED_BANNER.defaultBlockState());
    }

    /** Farm 11x11: Zaun, Wasserloch in der Mitte, Weizen und Karotten. */
    private void buildFarm(ServerLevel level, BlockPos o) {
        int x0 = o.getX(), y = o.getY(), z0 = o.getZ();
        prepare(level, o, 11, 11, 3);
        int composters = 1 + rnd.nextInt(4); // 1-4 Komposter in den Ecken
        for (int dx = 0; dx < 11; dx++) {
            for (int dz = 0; dz < 11; dz++) {
                BlockPos g = new BlockPos(x0 + dx, y - 1, z0 + dz);
                boolean edge = dx == 0 || dx == 10 || dz == 0 || dz == 10;
                if (edge) {
                    put(level, g, Blocks.DIRT.defaultBlockState());
                    put(level, g.above(), dx == 5 && dz == 10 ? Blocks.OAK_FENCE_GATE.defaultBlockState() : Blocks.OAK_FENCE.defaultBlockState());
                } else if (dx == 5 && dz == 5) {
                    put(level, g, Blocks.WATER.defaultBlockState());
                } else {
                    put(level, g, Blocks.FARMLAND.defaultBlockState());
                    boolean composter = (dx == 1 || dx == 9) && (dz == 1 || dz == 9) && composters-- > 0;
                    if (composter) {
                        put(level, g.above(), Blocks.COMPOSTER.defaultBlockState()); // Arbeitsplatz für Bauern
                    } else {
                        Block seed = dz % 3 == 0 ? Blocks.POTATOES : (dz % 2 == 0 ? Blocks.WHEAT : Blocks.CARROTS);
                        put(level, g.above(), seed.defaultBlockState().setValue(BlockStateProperties.AGE_7, 4 + rnd.nextInt(4)));
                    }
                }
            }
        }
    }

    /** Wachturm 5x5, 11 Blöcke hoch, mit Leiter und Zinnen; oben stehen später die Bogenschützen. */
    private void buildTower(ServerLevel level, BlockPos o) {
        int x0 = o.getX(), y = o.getY(), z0 = o.getZ();
        prepare(level, o, 5, 5, 14);
        BlockState brick = Blocks.STONE_BRICKS.defaultBlockState();
        fill(level, x0, y - 1, z0, x0 + 4, y - 1, z0 + 4, Blocks.COBBLESTONE.defaultBlockState());
        for (int dx = 0; dx < 5; dx++) {
            for (int dz = 0; dz < 5; dz++) {
                boolean edge = dx == 0 || dx == 4 || dz == 0 || dz == 4;
                boolean corner = (dx == 0 || dx == 4) && (dz == 0 || dz == 4);
                for (int dy = 0; dy < 9; dy++) put(level, new BlockPos(x0 + dx, y + dy, z0 + dz), edge ? brick : Blocks.AIR.defaultBlockState());
                if (dx != 1 || dz != 1) put(level, new BlockPos(x0 + dx, y + 9, z0 + dz), brick);
                if (edge) {
                    put(level, new BlockPos(x0 + dx, y + 10, z0 + dz), corner ? brick : Blocks.STONE_BRICK_WALL.defaultBlockState());
                    if (corner) put(level, new BlockPos(x0 + dx, y + 11, z0 + dz), Blocks.TORCH.defaultBlockState());
                }
            }
        }
        put(level, new BlockPos(x0 + 2, y, z0 + 4), Blocks.AIR.defaultBlockState());
        put(level, new BlockPos(x0 + 2, y + 1, z0 + 4), Blocks.AIR.defaultBlockState());
        BlockState ladder = Blocks.LADDER.defaultBlockState().setValue(LadderBlock.FACING, Direction.EAST);
        for (int dy = 0; dy <= 9; dy++) put(level, new BlockPos(x0 + 1, y + dy, z0 + 1), ladder);
        put(level, new BlockPos(x0 + 3, y, z0 + 3), Blocks.TORCH.defaultBlockState());
    }

    static final int WALL_SEGMENTS = 18;
    static final int WALL_RADIUS = 40;

    /** Ein Stück der Stadtmauer: folgt dem Gelände, 5 hoch, 2 dick; Segment 0 enthält ein Tor. */
    private boolean buildWallSegment(ServerLevel level, Settlement s, int idx) {
        double b = baseAngle(s);
        double a0 = b + Math.PI * 2 * idx / WALL_SEGMENTS, a1 = b + Math.PI * 2 * (idx + 1) / WALL_SEGMENTS;
        double x0 = s.center.getX() + Math.cos(a0) * WALL_RADIUS, z0 = s.center.getZ() + Math.sin(a0) * WALL_RADIUS;
        double x1 = s.center.getX() + Math.cos(a1) * WALL_RADIUS, z1 = s.center.getZ() + Math.sin(a1) * WALL_RADIUS;
        int steps = (int) Math.ceil(Math.max(Math.abs(x1 - x0), Math.abs(z1 - z0))) + 1;
        for (int i = 0; i <= steps; i++) {
            int x = (int) Math.round(x0 + (x1 - x0) * i / steps), z = (int) Math.round(z0 + (z1 - z0) * i / steps);
            if (!level.hasChunkAt(new BlockPos(x, 64, z)) || !level.hasChunkAt(new BlockPos(x + 1, 64, z + 1))) return false;
        }
        BlockState brick = Blocks.STONE_BRICKS.defaultBlockState();
        for (int i = 0; i <= steps; i++) {
            if (idx == 0 && i >= steps / 2 - 2 && i <= steps / 2 + 2) continue; // Tor
            int x = (int) Math.round(x0 + (x1 - x0) * i / steps), z = (int) Math.round(z0 + (z1 - z0) * i / steps);
            int[][] cells = {{x, z}, {x + 1, z}, {x, z + 1}};
            for (int[] c : cells) {
                int h = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, c[0], c[1]);
                if (!groundOk(level, new BlockPos(c[0], h - 1, c[1]))) continue;
                for (int dy = 0; dy < 5; dy++) put(level, new BlockPos(c[0], h + dy, c[1]), brick);
                if (c[0] == x && c[1] == z && i % 2 == 0) put(level, new BlockPos(c[0], h + 5, c[1]), Blocks.STONE_BRICK_WALL.defaultBlockState());
            }
        }
        return true;
    }

    /** Werkstatt 9x5 mit je einem Arbeitsplatz für Pfeilmacher, Rüstungsschmied, Waffenschmied und Kleriker. */
    private void buildWorkshop(ServerLevel level, BlockPos o) {
        int x0 = o.getX(), y = o.getY(), z0 = o.getZ();
        prepare(level, o, 9, 5, 6);
        BlockState wall = Blocks.SPRUCE_PLANKS.defaultBlockState();
        BlockState log = Blocks.SPRUCE_LOG.defaultBlockState();
        fill(level, x0, y - 1, z0, x0 + 8, y - 1, z0 + 4, Blocks.COBBLESTONE.defaultBlockState());
        for (int dx = 0; dx < 9; dx++) {
            for (int dz = 0; dz < 5; dz++) {
                boolean edge = dx == 0 || dx == 8 || dz == 0 || dz == 4;
                boolean corner = (dx == 0 || dx == 8) && (dz == 0 || dz == 4);
                for (int dy = 0; dy < 3; dy++) put(level, new BlockPos(x0 + dx, y + dy, z0 + dz), !edge ? Blocks.AIR.defaultBlockState() : (corner ? log : wall));
                put(level, new BlockPos(x0 + dx, y + 3, z0 + dz), Blocks.SPRUCE_SLAB.defaultBlockState());
            }
        }
        door(level, new BlockPos(x0 + 4, y, z0 + 4), Direction.SOUTH);
        for (int x : new int[]{2, 6}) put(level, new BlockPos(x0 + x, y + 1, z0 + 4), Blocks.GLASS_PANE.defaultBlockState());
        put(level, new BlockPos(x0 + 1, y, z0 + 1), Blocks.FLETCHING_TABLE.defaultBlockState());
        put(level, new BlockPos(x0 + 3, y, z0 + 1), Blocks.BLAST_FURNACE.defaultBlockState());
        put(level, new BlockPos(x0 + 5, y, z0 + 1), Blocks.GRINDSTONE.defaultBlockState());
        put(level, new BlockPos(x0 + 7, y, z0 + 1), Blocks.BREWING_STAND.defaultBlockState());
        put(level, new BlockPos(x0 + 4, y + 2, z0 + 2), Blocks.LANTERN.defaultBlockState().setValue(BlockStateProperties.HANGING, true));
    }
}

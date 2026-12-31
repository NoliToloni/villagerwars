package com.example.villagewars;

import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.server.ServerLifecycleHooks;

import java.util.*;

/**
 * Kriegszustand zwischen Dörfern. Der Spieler erklärt den Krieg und zieht selbst los:
 * Kommt er mit seinen Truppen in die Nähe des Feindes, wirft das Dorf echte Verteidiger aus.
 */
public class War {
    static final int TRIGGER = 70;        // Spieler so nah -> Verteidiger erscheinen
    static final int GUARD_RANGE = 64;    // Spieler so nah -> die Wachen des Dorfes werden sichtbar
    static final int ABANDON = 160;       // Spieler weiter weg -> Verteidiger ziehen sich zurück

    private static class Defense {
        final List<UUID> ids = new ArrayList<>();
        long lastNear;
    }

    private static final Map<UUID, Defense> defenses = new HashMap<>();
    private final Simulation sim = new Simulation();
    private final RandomSource rnd = RandomSource.create();

    // ------------------------------------------------------------------ Kriegszustand
    // wird in SettlementData.relations unter dem Schlüssel "W:idA|idB" gespeichert

    private static String key(UUID a, UUID b) {
        String x = a.toString(), y = b.toString();
        return "W:" + (x.compareTo(y) < 0 ? x + "|" + y : y + "|" + x);
    }

    public static boolean isWar(SettlementData d, Settlement a, Settlement b) {
        return d.relations.containsKey(key(a.id, b.id));
    }

    public static void setWar(SettlementData d, Settlement a, Settlement b, boolean on) {
        if (on) d.relations.put(key(a.id, b.id), 1);
        else d.relations.remove(key(a.id, b.id));
        d.setDirty();
    }

    public static boolean inWar(SettlementData d, Settlement s) {
        String id = s.id.toString();
        for (String k : d.relations.keySet()) {
            if (k.startsWith("W:") && k.contains(id)) return true;
        }
        return false;
    }

    public static void endWars(SettlementData d, Settlement s) {
        String id = s.id.toString();
        d.relations.keySet().removeIf(k -> k.startsWith("W:") && k.contains(id));
        d.setDirty();
    }

    /** Ein Dorf, das im Krieg aufgegeben hat. Es kann annektiert werden (bleibt gespeichert). */
    public static boolean isFallen(SettlementData d, Settlement s) {
        return d.relations.containsKey("S:" + s.id);
    }

    private static void surrender(ServerLevel level, SettlementData d, Settlement s) {
        d.relations.put("S:" + s.id, 1);
        d.setDirty();
        Simulation.tell(level, s.center, 300, Component.literal("[Dorfkrieg] " + s.name
                + " gibt auf und kann annektiert werden!").withStyle(ChatFormatting.DARK_RED));
    }

    /** Verteidiger eines Dorfes, die gerade im Kampf leben. */
    public static int field(ServerLevel level, UUID settlementId) {
        Defense def = defenses.get(settlementId);
        return def == null ? 0 : countAlive(level, def.ids);
    }

    /** Besitzer eines Recruits-Soldaten (Recruits-Besitzer oder das Zeichen deines Schwert-Addons), sonst null. */
    public static UUID ownerOf(Mob m) {
        if (m.getPersistentData().contains("vw_def")) return null;
        ResourceLocation id = ForgeRegistries.ENTITY_TYPES.getKey(m.getType());
        if (id == null || !id.getNamespace().equals("recruits")) return null;
        try {
            Object o = m.getClass().getMethod("getOwnerUUID").invoke(m);
            if (o instanceof UUID u) return u;
        } catch (Throwable ignored) {
        }
        if (m.getPersistentData().hasUUID("recruitOwner")) return m.getPersistentData().getUUID("recruitOwner");
        return null;
    }

    /** Wie viele Rekruten des Spielers stehen im Umkreis des Dorfes. */
    public static int ownTroops(ServerLevel level, BlockPos center, UUID owner, int radius) {
        int n = 0;
        for (Mob m : level.getEntitiesOfClass(Mob.class, new AABB(center).inflate(radius))) {
            if (m.isAlive() && owner.equals(ownerOf(m))) n++;
        }
        return n;
    }

    private static boolean playerNear(ServerLevel level, BlockPos c, int range) {
        for (ServerPlayer p : level.players()) {
            if (p.isSpectator()) continue;
            if (Simulation.horizDistSq(p.blockPosition(), c) <= (double) range * range) return true;
        }
        return false;
    }

    private static Settlement[] pair(SettlementData d, String k) {
        try {
            String[] ids = k.substring(2).split("\\|");
            Settlement a = d.byId(UUID.fromString(ids[0]));
            Settlement b = d.byId(UUID.fromString(ids[1]));
            return a == null || b == null ? null : new Settlement[]{a, b};
        } catch (Exception ex) {
            return null;
        }
    }

    // ------------------------------------------------------------------ Tick

    @SubscribeEvent
    public void onServerTick(TickEvent.ServerTickEvent e) {
        if (e.phase != TickEvent.Phase.END) return;
        MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        if (server == null) return;
        ServerLevel level = server.overworld();
        int t = server.getTickCount();
        if (t % 1200 == 600) keepHostile(level);
        if (t % 20 == 10) updateDefenses(server, level);
        if (t % 10 == 5) steer(level);
    }

    /** Soldaten fremder Dörfer sind nicht käuflich: sie lassen sich nicht anheuern, man muss das Dorf erobern. */
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void onInteract(PlayerInteractEvent.EntityInteract e) {
        if (!(e.getTarget() instanceof Mob m)) return;
        if (!m.getPersistentData().hasUUID("vw_home")) return;
        boolean owned = !m.getPersistentData().contains("vw_def") && ownerOf(m) != null;
        if (owned) return;
        e.setCanceled(true);
        e.setCancellationResult(net.minecraft.world.InteractionResult.FAIL);
        if (!e.getLevel().isClientSide()) {
            e.getEntity().displayClientMessage(Component.literal("Soldaten fremder Dörfer sind nicht käuflich – erobere das Dorf."), true);
        }
    }

    /** Übrig gebliebene Verteidiger (z.B. nach einem Neustart) werden entfernt. */
    @SubscribeEvent
    public void onJoin(EntityJoinLevelEvent e) {
        if (e.getLevel().isClientSide()) return;
        Entity ent = e.getEntity();
        if (!ent.getPersistentData().contains("vw_def")) return;
        for (Defense d : defenses.values()) {
            if (d.ids.contains(ent.getUUID())) return;
        }
        e.setCanceled(true);
        // übrig gebliebener Verteidiger (Neustart): den Soldaten dem Dorf zurückgeben
        MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        if (server == null || !ent.getPersistentData().hasUUID("vw_home")) return;
        SettlementData data = SettlementData.get(server.overworld());
        Settlement home = data.byId(ent.getPersistentData().getUUID("vw_home"));
        if (home != null && home.soldiers < Settlement.MAX_SOLDIERS) {
            home.soldiers++;
            data.setDirty();
        }
    }

    /** Im Krieg bleibt die Beziehung feindlich, damit die KI nicht von selbst Frieden macht. */
    private void keepHostile(ServerLevel level) {
        SettlementData d = SettlementData.get(level);
        for (String k : new ArrayList<>(d.relations.keySet())) {
            if (!k.startsWith("W:")) continue;
            Settlement[] pr = pair(d, k);
            if (pr == null) {
                d.relations.remove(k);
                d.setDirty();
                continue;
            }
            if (d.getRelation(pr[0], pr[1]) > -80) d.setRelation(pr[0], pr[1], -80);
        }
    }

    // ------------------------------------------------------------------ Verteidigung

    private void updateDefenses(MinecraftServer server, ServerLevel level) {
        SettlementData d = SettlementData.get(level);
        long now = level.getGameTime();

        for (String k : new ArrayList<>(d.relations.keySet())) {
            if (!k.startsWith("W:")) continue;
            Settlement[] pr = pair(d, k);
            if (pr == null) continue;
            trigger(server, level, d, pr[0], pr[1], now);
            trigger(server, level, d, pr[1], pr[0], now);
        }

        // Friedenszeit: Wachen sichtbar machen, solange ein Spieler im Dorf ist
        for (Settlement s : d.settlements) {
            if (s.owner != null || defenses.containsKey(s.id) || s.soldiers <= 0 || isFallen(d, s)) continue;
            if (!playerNear(level, s.center, GUARD_RANGE)) continue;
            int n = Math.min(10, s.soldiers);
            Defense g = new Defense();
            g.lastNear = now;
            defenses.put(s.id, g);
            spawnDefenders(level, s, g, n);
            if (g.ids.isEmpty()) {
                defenses.remove(s.id);
                continue;
            }
            s.soldiers -= g.ids.size();
            d.setDirty();
        }

        for (Map.Entry<UUID, Defense> en : new ArrayList<>(defenses.entrySet())) {
            Settlement y = d.byId(en.getKey());
            Defense def = en.getValue();
            if (y == null) {
                discard(level, def.ids);
                defenses.remove(en.getKey());
                continue;
            }
            if (!level.hasChunkAt(y.center)) continue; // Bereich nicht geladen: nichts zählen, nichts verlieren
            int alive = countAlive(level, def.ids);
            if (playerNear(level, y.center, ABANDON)) def.lastNear = now;
            if (alive == 0) {
                defenses.remove(y.id);
                if (y.soldiers <= 0 && inWar(d, y) && !isFallen(d, y)) surrender(level, d, y);
            } else if (now - def.lastNear > 600) {
                y.soldiers += alive;
                discard(level, def.ids);
                defenses.remove(y.id);
                d.setDirty();
            }
        }
    }

    private void trigger(MinecraftServer server, ServerLevel level, SettlementData d,
                         Settlement attacker, Settlement target, long now) {
        if (attacker.owner == null) return;
        ServerPlayer p = server.getPlayerList().getPlayer(attacker.owner);
        if (p == null) return;
        double dist = Math.sqrt(Simulation.horizDistSq(p.blockPosition(), target.center));

        Defense def = defenses.get(target.id);
        if (def != null) {
            if (dist <= ABANDON) def.lastNear = now;
            return;
        }
        if (dist > TRIGGER || isFallen(d, target)) return;
        if (target.soldiers <= 0) {
            surrender(level, d, target); // keine Krieger mehr: das Dorf gibt sofort auf
            return;
        }

        int n = Math.min(10, target.soldiers);
        target.soldiers -= n;
        def = new Defense();
        def.lastNear = now;
        defenses.put(target.id, def);
        spawnDefenders(level, target, def, n);
        if (def.ids.size() < n) target.soldiers += n - def.ids.size();
        if (def.ids.isEmpty()) {
            defenses.remove(target.id);
            return;
        }
        d.setDirty();
        Simulation.tell(level, target.center, 200, Component.literal("[Dorfkrieg] " + target.name
                + " verteidigt sich!").withStyle(ChatFormatting.DARK_RED));
    }

    private void spawnDefenders(ServerLevel level, Settlement y, Defense def, int n) {
        PlayerTeam team = sim.ensureTeam(level, y);
        Scoreboard sb = level.getScoreboard();
        BlockPos c = y.center;
        List<BlockPos> tops = Growth.towerTops(level, SettlementData.get(level), y);
        for (int i = 0; i < n; i++) {
            boolean onTower = i < tops.size();
            ResourceLocation rl = new ResourceLocation("recruits", onTower ? "bowman" : Simulation.UNIT_IDS[rnd.nextInt(Simulation.UNIT_IDS.length)]);
            if (!ForgeRegistries.ENTITY_TYPES.containsKey(rl)) {
                onTower = false;
                rl = new ResourceLocation("recruits", "recruit");
                if (!ForgeRegistries.ENTITY_TYPES.containsKey(rl)) continue;
            }
            Entity ent = ForgeRegistries.ENTITY_TYPES.getValue(rl).create(level);
            if (!(ent instanceof Mob mob)) continue;
            if (onTower) {
                BlockPos top = tops.get(i);
                mob.moveTo(top.getX() + 0.5, top.getY(), top.getZ() + 0.5, rnd.nextFloat() * 360f, 0f);
                try { // Position halten, damit der Bogenschütze auf dem Turm bleibt
                    mob.getClass().getMethod("setFollowState", int.class).invoke(mob, 2);
                } catch (Throwable ignored) {
                }
            } else {
                int x = c.getX() + rnd.nextInt(13) - 6, z = c.getZ() + rnd.nextInt(13) - 6;
                int h = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
                mob.moveTo(x + 0.5, h, z + 0.5, rnd.nextFloat() * 360f, 0f);
            }
            mob.getPersistentData().putBoolean("vw_def", true);
            mob.getPersistentData().putUUID("vw_home", y.id);
            mob.setPersistenceRequired();
            def.ids.add(mob.getUUID());
            mob.finalizeSpawn(level, level.getCurrentDifficultyAt(mob.blockPosition()), MobSpawnType.EVENT, null, null);
            Equipment.apply(mob, y, rnd, true, Equipment.eliteAllowed(y, i));
            if (!level.addFreshEntity(mob)) {
                def.ids.remove(mob.getUUID());
                continue;
            }
            sb.addPlayerToTeam(mob.getScoreboardName(), team);
        }
    }

    /** Verteidiger greifen den Spieler und dessen Rekruten an; die Rekruten des Spielers die Verteidiger. */
    private void steer(ServerLevel level) {
        if (defenses.isEmpty()) return;
        SettlementData d = SettlementData.get(level);
        for (Map.Entry<UUID, Defense> en : defenses.entrySet()) {
            Settlement y = d.byId(en.getKey());
            if (y == null || !inWar(d, y)) continue;
            List<Mob> defenders = aliveMobs(level, en.getValue().ids);
            if (defenders.isEmpty()) continue;
            Mob first = defenders.get(0);
            AABB box = first.getBoundingBox().inflate(48);

            List<LivingEntity> enemies = new ArrayList<>();
            for (ServerPlayer p : level.players()) {
                if (p.isCreative() || p.isSpectator()) continue;
                if (y.owner != null && y.owner.equals(p.getUUID())) continue;
                if (p.distanceToSqr(first) < 48.0 * 48.0) enemies.add(p);
            }
            List<Mob> playerTroops = new ArrayList<>();
            for (Mob m : level.getEntitiesOfClass(Mob.class, box)) {
                if (isPlayerRecruit(m)) {
                    enemies.add(m);
                    playerTroops.add(m);
                }
            }

            for (Mob df : defenders) {
                LivingEntity best = null;
                double bd = Double.MAX_VALUE;
                for (LivingEntity c : enemies) {
                    double dd = df.distanceToSqr(c);
                    if (dd < bd) {
                        bd = dd;
                        best = c;
                    }
                }
                if (best != null) df.setTarget(best);
            }

            for (Mob troop : playerTroops) {
                LivingEntity cur = troop.getTarget();
                if (cur != null && cur.isAlive()) continue;
                Mob near = null;
                double bd = 30.0 * 30.0;
                for (Mob df : defenders) {
                    double dd = troop.distanceToSqr(df);
                    if (dd < bd) {
                        bd = dd;
                        near = df;
                    }
                }
                if (near != null) troop.setTarget(near);
            }
        }
    }

    /** Ein Recruits-Soldat mit Besitzer (per Reflection abgefragt, weil wir nicht dagegen kompilieren). */
    private static boolean isPlayerRecruit(Mob m) {
        return ownerOf(m) != null;
    }

    private static List<Mob> aliveMobs(ServerLevel level, List<UUID> ids) {
        List<Mob> list = new ArrayList<>();
        for (UUID id : ids) {
            Entity e = level.getEntity(id);
            if (e instanceof Mob m && m.isAlive()) list.add(m);
        }
        return list;
    }

    private static int countAlive(ServerLevel level, List<UUID> ids) {
        return aliveMobs(level, ids).size();
    }

    private static void discard(ServerLevel level, List<UUID> ids) {
        for (UUID id : ids) {
            Entity e = level.getEntity(id);
            if (e != null) e.discard();
        }
        ids.clear();
    }
}

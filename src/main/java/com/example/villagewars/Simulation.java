   package com.example.villagewars;

   import net.minecraft.ChatFormatting;
   import net.minecraft.core.BlockPos;
   import net.minecraft.nbt.CompoundTag;
   import net.minecraft.network.chat.Component;
   import net.minecraft.resources.ResourceLocation;
   import net.minecraft.server.MinecraftServer;
   import net.minecraft.server.level.ServerLevel;
   import net.minecraft.server.level.ServerPlayer;
   import net.minecraft.util.RandomSource;
   import net.minecraft.world.entity.Entity;
   import net.minecraft.world.entity.LivingEntity;
   import net.minecraft.world.entity.EntityType;
   import net.minecraft.world.entity.Mob;
   import net.minecraft.world.entity.MobSpawnType;
   import net.minecraft.world.entity.ai.memory.MemoryModuleType;
   import net.minecraft.world.entity.animal.IronGolem;
   import net.minecraft.world.entity.npc.Villager;
   import net.minecraft.world.entity.npc.VillagerProfession;
   import net.minecraft.world.level.levelgen.Heightmap;
   import net.minecraft.world.phys.AABB;
   import net.minecraft.world.scores.PlayerTeam;
   import net.minecraft.world.scores.Scoreboard;
   import net.minecraftforge.event.TickEvent;
   import net.minecraftforge.event.entity.EntityJoinLevelEvent;
   import net.minecraftforge.eventbus.api.SubscribeEvent;
   import net.minecraftforge.registries.ForgeRegistries;
   import net.minecraftforge.server.ServerLifecycleHooks;

   import java.util.*;

   public class Simulation {
       // ---- Stellschrauben ----
       static final int DISCOVER_INTERVAL = 100;        // Ticks (5 s)
       static final int ECONOMY_INTERVAL = 1200;        // Ticks (1 min)
       static final int WAR_RANGE = 700;                // max. Entfernung für Diplomatie/Krieg
       static final int MERGE_DISTANCE = 96;            // Start-Radius eines neuen Dorfes
       static final int LINK_DISTANCE = 40;             // Dorfbewohner so nah beieinander gehören zum selben Dorf
       static final int MAX_RADIUS = 400;               // größter Radius eines zusammengewachsenen Dorfes
       static final int REAL_BATTLE_RADIUS = 100;       // Spieler so nah -> echte Truppen werden gespawnt
       static final int TICKS_PER_BLOCK = 8;            // Marschtempo
       static final int WAR_COOLDOWN = 48000;           // 40 min zwischen Kriegen eines Dorfes
       static final int WAR_THRESHOLD = -60;            // Beziehung, ab der ein Angriff möglich ist

       static final String[] PREFIX = {"Eichen", "Stein", "Raben", "Nebel", "Eisen", "Wolfs", "Birken", "Falken", "Rosen", "Dunkel"};
       static final String[] SUFFIX = {"dorf", "furt", "hafen", "heim", "bach", "stedt", "wacht", "tal"};
       static final ChatFormatting[] COLORS = {ChatFormatting.RED, ChatFormatting.BLUE, ChatFormatting.GREEN,
               ChatFormatting.YELLOW, ChatFormatting.AQUA, ChatFormatting.LIGHT_PURPLE, ChatFormatting.GOLD, ChatFormatting.DARK_GREEN};
       static final String[] UNIT_IDS = {"recruit", "recruit", "recruit_shieldman", "bowman", "crossbowman"};

       private final RandomSource rnd = RandomSource.create();

       @SubscribeEvent
       public void onServerTick(TickEvent.ServerTickEvent e) {
           if (e.phase != TickEvent.Phase.END) return;
           MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
           if (server == null) return;
           ServerLevel level = server.overworld();
           int t = server.getTickCount();

           if (t % DISCOVER_INTERVAL == 0) discover(level);
           if (t % ECONOMY_INTERVAL == 0) {
               economy(level);
               diplomacy(level);
           }
           if (t % 20 == 0) updateExpeditions(level);
           if (t % 10 == 0) steerTroops(level);
       }

       /** Echte Truppen, die zu keinem laufenden Gefecht mehr gehören (z.B. nach Neustart), werden entfernt. */
       @SubscribeEvent
       public void onJoin(EntityJoinLevelEvent e) {
           if (e.getLevel().isClientSide()) return;
           Entity ent = e.getEntity();
           if (!ent.getPersistentData().contains("vw_exp")) return;
           if (!(e.getLevel() instanceof ServerLevel level)) return;
           UUID expId = ent.getPersistentData().getUUID("vw_exp");
           for (Expedition ex : SettlementData.get(level).expeditions) {
               if (ex.id.equals(expId) && ex.real
                       && (ex.atkEntities.contains(ent.getUUID()) || ex.defEntities.contains(ent.getUUID()))) return;
           }
           e.setCanceled(true);
       }

       // ------------------------------------------------------------------ Entdeckung

       void discover(ServerLevel level) {
           SettlementData data = SettlementData.get(level);
           for (ServerPlayer p : level.players()) {
               AABB box = p.getBoundingBox().inflate(80);
               List<Villager> villagers = villagers(level, box);
               for (Villager v : villagers) {
                   BlockPos pos = v.blockPosition();
                   Settlement home = covering(data, pos);
                   // Liegt ein Dorfbewohner nahe bei einem Dorf, gehört er dazu (Dorf wächst mit). Berühren sich zwei Dörfer, verschmelzen sie.
                   for (Villager o : villagers(level, new AABB(pos).inflate(LINK_DISTANCE))) {
                       if (o == v) continue;
                       Settlement other = covering(data, o.blockPosition());
                       if (other == null) continue;
                       if (home == null) {
                           home = other;
                           grow(data, home, pos);
                       } else if (other != home) {
                           home = merge(level, data, home, other);
                       }
                   }
                   if (home == null) {
                       int pop = Math.max(3, villagers(level, new AABB(pos).inflate(48)).size());
                       String name = PREFIX[rnd.nextInt(PREFIX.length)] + SUFFIX[rnd.nextInt(SUFFIX.length)];
                       Settlement s = new Settlement(UUID.randomUUID(), name, pos, pop, data.settlements.size() % COLORS.length);
                       s.soldiers = Math.max(1, pop / 4);
                       data.settlements.add(s);
                       data.setDirty();
                       ensureTeam(level, s);
                       tell(level, s.center, 200, Component.literal("[Dorfkrieg] Siedlung entdeckt: ").withStyle(ChatFormatting.GRAY)
                               .append(Component.literal(s.name).withStyle(COLORS[s.colorIndex])));
                   }
               }
           }
           // Bevölkerung geladener Dörfer an die Realität angleichen
           for (Settlement s : new ArrayList<>(data.settlements)) {
               if (level.hasChunkAt(s.center)) {
                   int reach = Math.min(200, Math.max(64, radius(data, s)));
                   List<Villager> here = villagers(level, new AABB(s.center).inflate(reach));
                   int real = here.size();
                   if (real > 0 && real != s.population) {
                       s.population = real;
                       data.setDirty();
                   }
                   if (real > 0) {
                       int f = 0, fl = 0, ar = 0, gw = 0, jl = 0;
                       for (Villager v : here) {
                           VillagerProfession pr = v.getVillagerData().getProfession();
                           if (pr == VillagerProfession.FARMER) f++;
                           else if (pr == VillagerProfession.FLETCHER) fl++;
                           else if (pr == VillagerProfession.ARMORER) ar++;
                           else if (pr == VillagerProfession.WEAPONSMITH || pr == VillagerProfession.CLERIC) gw++;
                           else if (pr == VillagerProfession.NONE && !v.isBaby()) jl++;
                       }
                       if (f != s.farmers || fl != s.fletchers || ar != s.armorers || gw != s.goldWorkers || jl != s.jobless) {
                           s.farmers = f; s.fletchers = fl; s.armorers = ar; s.goldWorkers = gw; s.jobless = jl;
                           data.setDirty();
                       }
                   }
               }
           }
       }

       // ---- Dorfgröße: jedes Dorf hat einen Radius, der mit dem Dorf wächst ("R:id" in relations)

       static int radius(SettlementData data, Settlement s) {
           return data.relations.getOrDefault("R:" + s.id, MERGE_DISTANCE);
       }

       /** Das Dorf, dessen Gebiet diese Stelle abdeckt (das nächste, falls mehrere). */
       static Settlement covering(SettlementData data, BlockPos pos) {
           Settlement best = null;
           double bestD = Double.MAX_VALUE;
           for (Settlement s : data.settlements) {
               double d = horizDistSq(s.center, pos);
               double r = radius(data, s);
               if (d <= r * r && d < bestD) {
                   bestD = d;
                   best = s;
               }
           }
           return best;
       }

       private static void grow(SettlementData data, Settlement s, BlockPos pos) {
           int need = (int) Math.ceil(Math.sqrt(horizDistSq(s.center, pos))) + 8;
           if (need > radius(data, s)) {
               data.relations.put("R:" + s.id, Math.min(MAX_RADIUS, need));
               data.setDirty();
           }
       }

       /** Zwei sich berührende Dörfer werden eines. Gehören sie verschiedenen Spielern, bleiben sie getrennt. */
       private Settlement merge(ServerLevel level, SettlementData data, Settlement a, Settlement b) {
           if (a.owner != null && b.owner != null && !a.owner.equals(b.owner)) return a;
           Settlement keep = a.owner != null ? a : b.owner != null ? b : (a.population >= b.population ? a : b);
           Settlement gone = keep == a ? b : a;
           int houses = data.relations.getOrDefault("H:" + keep.id, 0) + data.relations.getOrDefault("H:" + gone.id, 0);
           int focus = data.relations.getOrDefault("F:" + keep.id, 0);
           int reach = (int) Math.ceil(Math.sqrt(horizDistSq(keep.center, gone.center))) + radius(data, gone);
           reach = Math.min(MAX_RADIUS, Math.max(radius(data, keep), reach));

           keep.food += gone.food;
           keep.wood += gone.wood;
           keep.iron += gone.iron;
           keep.gold += gone.gold;
           keep.soldiers += gone.soldiers;
           keep.population += gone.population;

           String gid = gone.id.toString();
           data.settlements.remove(gone);
           data.relations.keySet().removeIf(k -> k.contains(gid));
           data.reputation.keySet().removeIf(k -> k.contains(gid));
           data.expeditions.removeIf(e -> e.from.equals(gone.id) || e.to.equals(gone.id));
           data.relations.put("R:" + keep.id, reach);
           if (houses > 0) data.relations.put("H:" + keep.id, houses);
           if (focus > 0) data.relations.put("F:" + keep.id, focus);
           data.setDirty();
           tell(level, keep.center, 200, Component.literal("[Dorf] " + gone.name + " und " + keep.name
                   + " sind zusammengewachsen: " + keep.name).withStyle(ChatFormatting.GREEN));
           return keep;
       }

       static Settlement nearest(SettlementData data, BlockPos pos, int maxDist) {
           Settlement best = null;
           double bestD = (double) maxDist * maxDist;
           for (Settlement s : data.settlements) {
               double d = horizDistSq(s.center, pos);
               if (d <= bestD) {
                   bestD = d;
                   best = s;
               }
           }
           return best;
       }

       /** Dorfbewohner ohne den König (der zählt nicht zur Bevölkerung). */
       static List<Villager> villagers(ServerLevel level, AABB box) {
           List<Villager> list = new ArrayList<>();
           for (Villager v : level.getEntitiesOfClass(Villager.class, box)) {
               if (!v.getPersistentData().getBoolean("vw_king")) list.add(v);
           }
           return list;
       }

       static double horizDistSq(BlockPos a, BlockPos b) {
           double dx = a.getX() - b.getX(), dz = a.getZ() - b.getZ();
           return dx * dx + dz * dz;
       }

       // ------------------------------------------------------------------ Wirtschaft

       void economy(ServerLevel level) {
           SettlementData data = SettlementData.get(level);
           for (Settlement s : data.settlements) {
               // Produktion
               // Nahrung kommt von den Bauern (plus etwas Selbstversorgung), alles andere wächst langsam
               int farmers = s.farmers >= 0 ? s.farmers : Math.max(1, s.population / 4);
               // Alterskurve: langsamer Start, später immer schneller (nach ~100 Spielstunden voll)
               s.ageMin++;
               double t = Math.min(1.0, s.ageMin / 6000.0);
               double curve = 0.12 + 0.88 * t * t;
               int fletchers = s.fletchers >= 0 ? s.fletchers : 1, armorers = s.armorers >= 0 ? s.armorers : 1, goldWorkers = s.goldWorkers >= 0 ? s.goldWorkers : 1;
               // Rohstoffe gibt es nur mit Arbeitern: Pfeilmacher (Holz), Rüstungsschmied (Eisen), Waffenschmied/Kleriker (Gold)
               double yf = farmers * 7.0 + s.population * 0.8, yw = (fletchers * 2.5 + s.population * 0.05) * Math.max(curve, 0.3), yi = armorers * 1.0 * curve, yg = goldWorkers * 0.5 * curve;
               // Ab 20 Einwohnern fließen 30 % der Erträge in die Steuerkasse des Anführers
               boolean taxed = s.owner != null && s.population >= Actions.TAX_POP;
               double keep = taxed ? 1.0 - Actions.TAX_RATE : 1.0;
               s.food += yf * keep;
               s.wood += yw * keep;
               s.iron += yi * keep;
               s.gold += yg * keep;
               if (taxed) {
                   s.taxFood = Math.min(1500, s.taxFood + yf * Actions.TAX_RATE);
                   s.taxWood = Math.min(1500, s.taxWood + yw * Actions.TAX_RATE);
                   s.taxIron = Math.min(600, s.taxIron + yi * Actions.TAX_RATE);
                   s.taxGold = Math.min(300, s.taxGold + yg * Actions.TAX_RATE);
               }
               // Verbrauch
               double foodUse = s.population * 0.6 + s.soldiers * 0.9;
               double woodUse = Math.min(s.wood, s.population * 0.1);
               s.food -= foodUse;
               s.wood -= woodUse;
               // Lohn: Soldaten kosten Gold, ohne Sold desertieren sie (nur KI-Dörfer)
               s.trimGear(rnd);
               double wage = s.owner == null ? s.wageBill() : 0;
               if (s.gold >= wage) s.gold -= wage;
               else {
                   wage = s.gold;
                   s.gold = 0;
                   if (s.soldiers > 0 && rnd.nextInt(2) == 0) s.soldiers--;
               }
               // Verfall: ohne Holz für den Unterhalt wird das Dorf vernachlässigt
               if (s.wood <= 0.5) s.neglect++; else s.neglect = Math.max(0, s.neglect - 1);
               double[] upkeep = {foodUse, woodUse, 0, wage};
               double[] incNow = {yf * keep, yw * keep, yi * keep, yg * keep};

               if (s.food < 0) {
                   s.food = 0;
                   // Hunger: Soldaten desertieren zuerst, dann sinkt die Bevölkerung
                   if (s.soldiers > 0 && rnd.nextInt(2) == 0) s.soldiers--;
                   else if (s.population > 2 && rnd.nextInt(2) == 0) starve(level, s);
               } else if (s.food > s.population * 12.0 && s.population < 40 && s.neglect < 10 && rnd.nextDouble() < 0.1 + 0.9 * curve) {
                   s.population++;
                   s.spend(0, 12);
               }

               // Rekrutierung
               int cap = Math.min(30, (int) Math.ceil(s.population * 0.4 * (0.15 + 0.85 * curve)));
               if (s.owner == null && s.soldiers < cap && s.iron >= 8 && s.food >= s.population * 6.0 + 15 && s.gold >= 2) {
                   s.soldiers++;
                   s.spend(2, 8);
                   s.spend(0, 10);
                   s.spend(3, 2);
                   Equipment.buy(s, rnd);
               }
               for (int r = 0; r < 4; r++) {
                   s.flowInc[r] = 0.7 * s.flowInc[r] + 0.3 * incNow[r];
                   s.flowExp[r] = 0.7 * s.flowExp[r] + 0.3 * (upkeep[r] + s.spentAcc[r]);
                   s.spentAcc[r] = 0;
               }
               // Vorräte begrenzen (Lagergröße)
               s.food = Math.min(s.food, 1500);
               s.wood = Math.min(s.wood, 1500);
               s.iron = Math.min(s.iron, 600);
               s.gold = Math.min(s.gold, 300);
           }
           data.setDirty();
       }

       /** Hungersnot: ein echter Dorfbewohner stirbt (geladenes Dorf) oder die Bevölkerung sinkt. */
       void starve(ServerLevel level, Settlement s) {
           if (level.hasChunkAt(s.center)) {
               int reach = Math.min(200, Math.max(64, radius(SettlementData.get(level), s)));
               List<Villager> v = villagers(level, new AABB(s.center).inflate(reach));
               if (!v.isEmpty()) {
                   v.get(rnd.nextInt(v.size())).kill();
                   tell(level, s.center, 120, Component.literal("[Dorf] In " + s.name + " verhungert ein Dorfbewohner!")
                           .withStyle(ChatFormatting.RED));
                   return;
               }
           }
           s.population--;
       }

       // ------------------------------------------------------------------ Diplomatie

       void diplomacy(ServerLevel level) {
           SettlementData data = SettlementData.get(level);
           List<Settlement> list = data.settlements;
           long now = level.getGameTime();

           for (int i = 0; i < list.size(); i++) {
               for (int j = i + 1; j < list.size(); j++) {
                   Settlement a = list.get(i), b = list.get(j);
                   if (horizDistSq(a.center, b.center) > (double) WAR_RANGE * WAR_RANGE) continue;

                   int delta = rnd.nextInt(5) - 2;                          // Zufallsrauschen
                   int rel = data.getRelation(a, b);
                   delta += rel > 0 ? -1 : (rel < 0 ? 1 : 0);              // Drift Richtung neutral

                   boolean aHungry = a.food < a.population * 3, bHungry = b.food < b.population * 3;
                   boolean aRich = a.food > a.population * 10, bRich = b.food > b.population * 10;
                   if ((aHungry && bRich) || (bHungry && aRich)) delta -= 6; // Neid auf reiche Nachbarn
                   double ratio = Math.max(a.strength(), 1) / Math.max(b.strength(), 1);
                   if (ratio > 2.0 || ratio < 0.5) delta -= 2;               // Machtgefälle
                   if (!aHungry && !bHungry && Math.abs(ratio - 1) < 0.4) delta += 2; // Handel unter Gleichen

                   data.addRelation(a, b, delta);
               }
           }

           // Kriegserklärungen
           for (Settlement a : list) {
               if (a.owner != null || data.atWar(a) || now - a.lastWarTick < WAR_COOLDOWN || a.soldiers < 4) continue;
               Settlement target = null;
               int worst = WAR_THRESHOLD;
               for (Settlement b : list) {
                   if (b == a || horizDistSq(a.center, b.center) > (double) WAR_RANGE * WAR_RANGE) continue;
                   // Spielerdörfer nur angreifen, wenn der Besitzer online ist (er soll reagieren können)
                   if (b.owner != null && level.getServer().getPlayerList().getPlayer(b.owner) == null) continue;
                   int rel = data.getRelation(a, b);
                   double bStrength = b.owner != null
                           ? Math.max(1, War.ownTroops(level, b.center, b.owner, 100)) * 1.5
                           : b.strength();
                   // Nur angreifen, wenn die nötige Übermacht (1,7-fache Verteidigung) höchstens 75 % der eigenen Armee ist
                   if (rel <= worst && requiredForce(b, bStrength) <= (int) Math.floor(a.soldiers * 0.75)) {
                       worst = rel;
                       target = b;
                   }
               }
               if (target != null) launch(level, data, a, target);
           }
           data.setDirty();
       }

       /** Wie viele Soldaten nötig sind, um sicher zu gewinnen: Verteidiger plus Golems, mal 1,7. */
       static int requiredForce(Settlement to, double toStrength) {
           double defenders = Math.max(to.owner != null ? 0 : to.soldiers, toStrength * 0.6) + to.population / 10.0 * 2;
           return (int) Math.ceil(defenders * 1.7) + 2;
       }

       public void launch(ServerLevel level, SettlementData data, Settlement from, Settlement to) {
           // Das Dorf entscheidet nach Bedarf: je stärker der Gegner, desto mehr Soldaten, aber nie über 75 %
           double toStrength = to.owner != null ? Math.max(1, War.ownTroops(level, to.center, to.owner, 100)) * 1.5 : to.strength();
           int count = Math.min(20, Math.max(2, requiredForce(to, toStrength)));
           if (count > (int) Math.floor(from.soldiers * 0.75)) return;
           from.soldiers -= count;
           from.lastWarTick = level.getGameTime();
           double dist = Math.sqrt(horizDistSq(from.center, to.center));
           long travel = (long) (dist * TICKS_PER_BLOCK);
           Expedition ex = new Expedition(UUID.randomUUID(), from.id, to.id, count, level.getGameTime(), travel);
           ex.lastPlayerSeen = level.getGameTime();
           data.expeditions.add(ex);
           data.setDirty();

           Component msg = Component.literal("[Dorfkrieg] ").withStyle(ChatFormatting.DARK_RED)
                   .append(Component.literal(from.name).withStyle(COLORS[from.colorIndex]))
                   .append(Component.literal(" schickt " + count + " Soldaten gegen ").withStyle(ChatFormatting.GRAY))
                   .append(Component.literal(to.name).withStyle(COLORS[to.colorIndex]))
                   .append(Component.literal(" (Ankunft in ca. " + (travel / 1200) + " Min.)").withStyle(ChatFormatting.GRAY));
           tell(level, from.center, 500, msg);
           tell(level, to.center, 500, msg);
           if (to.owner != null) {
               ServerPlayer ow = level.getServer().getPlayerList().getPlayer(to.owner);
               if (ow != null) ow.sendSystemMessage(Component.literal("[Dorfkrieg] ACHTUNG: " + from.name
                       + " greift dein Dorf " + to.name + " an! Verteidige es mit deinen Soldaten.").withStyle(ChatFormatting.RED));
           }
       }

       // ------------------------------------------------------------------ Feldzüge

       void updateExpeditions(ServerLevel level) {
           SettlementData data = SettlementData.get(level);
           long now = level.getGameTime();
           Iterator<Expedition> it = data.expeditions.iterator();
           while (it.hasNext()) {
               Expedition ex = it.next();
               Settlement from = data.byId(ex.from), to = data.byId(ex.to);
               if (from == null || to == null) {
                   discardAll(level, ex);
                   it.remove();
                   data.setDirty();
                   continue;
               }
               boolean playerNear = playerWithin(level, to.center, REAL_BATTLE_RADIUS);
               if (playerNear) ex.lastPlayerSeen = now;

               if (!ex.real) {
                   if (now - ex.startTick >= ex.travelTicks) {
                       if (to.owner != null) {
                           ServerPlayer ow = level.getServer().getPlayerList().getPlayer(to.owner);
                           if (ow == null) { // Besitzer offline: Angreifer ziehen ab
                               from.soldiers += ex.attackers;
                               it.remove();
                               data.setDirty();
                               continue;
                           }
                           if (playerNear) startRealBattle(level, ex, from, to);
                           else {
                               if (!ex.warned) {
                                   ex.warned = true;
                                   ex.breachSince = now;
                                   ow.sendSystemMessage(Component.literal("[Dorfkrieg] Die Angreifer stehen vor " + to.name
                                           + "! In 5 Minuten fällt das Dorf, wenn du nicht kommst.").withStyle(ChatFormatting.RED));
                               } else if (now - ex.breachSince > 6000) {
                                   fall(level, data, ex, from, to, ex.attackers);
                                   it.remove();
                               }
                           }
                           continue;
                       }
                       if (playerNear) startRealBattle(level, ex, from, to);
                       else {
                           resolve(level, data, ex, from, to, ex.attackers, 0);
                           it.remove();
                           data.setDirty();
                       }
                   }
                   continue;
               }

               // --- echtes Gefecht ---
               if (to.owner != null) {
                   int atk = countAlive(level, ex.atkEntities);
                   boolean online = level.getServer().getPlayerList().getPlayer(to.owner) != null;
                   if (!online) { // Besitzer weg: Kampf abbrechen
                       discardAll(level, ex);
                       from.soldiers += atk;
                       it.remove();
                       data.setDirty();
                       continue;
                   }
                   if (atk == 0) {
                       outcome(level, data, ex, from, to, false, 0);
                       it.remove();
                       continue;
                   }
                   boolean held = War.ownTroops(level, to.center, to.owner, 60) > 0 || playerWithin(level, to.center, 30);
                   if (held || !attackersNear(level, ex, to.center, 30)) ex.breachSince = 0;
                   else if (ex.breachSince == 0) ex.breachSince = now;
                   boolean breached = ex.breachSince != 0 && now - ex.breachSince > 400;
                   if (breached || now - ex.lastPlayerSeen > 600) {
                       discardAll(level, ex);
                       fall(level, data, ex, from, to, atk);
                       it.remove();
                   }
                   continue;
               }
               int aliveAtk = countAlive(level, ex.atkEntities);
               int aliveDef = countAlive(level, ex.defEntities);

               // Verteidiger erst nachziehen, wenn die Angreifer nah genug sind
               if (ex.defendersDeployed == 0 && aliveAtk > 0 && attackersNear(level, ex, to.center, 70)) {
                   int n = Math.min(8, to.soldiers);
                   if (n > 0) {
                       to.soldiers -= n;
                       spawnTroops(level, ex, to, n, to.center, false);
                       ex.defendersDeployed = n;
                   }
                   else ex.defendersDeployed = -1; // keine Verteidiger vorhanden
               }
               aliveDef = countAlive(level, ex.defEntities);

               boolean noDefenders = ex.defendersDeployed != 0 && aliveDef == 0;
               boolean noAttackers = aliveAtk == 0;
               boolean timeout = now - ex.lastPlayerSeen > 600; // Spieler lange weg -> abstrakt beenden

               if (noAttackers || noDefenders || timeout) {
                   // Überlebende aufräumen und zurückbuchen
                   discardAll(level, ex);
                   int backDef = Math.max(0, aliveDef);
                   if (noAttackers && !timeout) {
                       to.soldiers += backDef;
                       outcome(level, data, ex, from, to, false, 0);
                   } else if (noDefenders && !timeout) {
                       outcome(level, data, ex, from, to, true, aliveAtk);
                   } else {
                       resolve(level, data, ex, from, to, aliveAtk, backDef);
                   }
                   it.remove();
                   data.setDirty();
               }
           }
       }

       /** Ein Spielerdorf wurde besiegt: es wird geplündert und ist wieder unabhängig. */
       void fall(ServerLevel level, SettlementData data, Expedition ex, Settlement from, Settlement to, int survivors) {
           String ownerName = to.ownerName;
           to.owner = null;
           to.ownerName = "";
           to.soldiers = 2;
           outcome(level, data, ex, from, to, true, Math.max(1, survivors));
           level.getServer().getPlayerList().broadcastSystemMessage(Component.literal("[Dorfkrieg] ")
                   .withStyle(ChatFormatting.DARK_RED).append(Component.literal(from.name + " hat " + to.name
                   + " erobert! " + ownerName + " hat das Dorf verloren.").withStyle(ChatFormatting.GRAY)), false);
           data.setDirty();
       }

       /** Abstrakter Kampf ohne Spieler in der Nähe. */
       void resolve(ServerLevel level, SettlementData data, Expedition ex, Settlement from, Settlement to,
                    int attackers, int deployedDefendersBack) {
           to.soldiers += deployedDefendersBack;
           double atk = attackers * (1.0 + Math.min(from.iron, 200) / 400.0) * (0.8 + rnd.nextDouble() * 0.4);
           double def = to.soldiers * 1.2 * (1.0 + Math.min(to.iron, 200) / 400.0) * (0.8 + rnd.nextDouble() * 0.4);
           boolean attackerWins = atk > def;
           int survivors = attackerWins ? Math.max(1, (int) Math.round(attackers * (1.0 - Math.min(0.9, def / (atk + 0.01))))) : 0;
           if (attackerWins) to.soldiers = (int) Math.round(to.soldiers * 0.3); else to.soldiers = Math.max(0, to.soldiers - (int) Math.round(atk / 1.5));
           outcome(level, data, ex, from, to, attackerWins, survivors);
       }

       void outcome(ServerLevel level, SettlementData data, Expedition ex, Settlement from, Settlement to,
                    boolean attackerWins, int survivors) {
           if (attackerWins) {
               double f = 0.15;
               from.food += to.food * f; to.food *= 1 - f;
               from.wood += to.wood * f; to.wood *= 1 - f;
               from.iron += to.iron * f; to.iron *= 1 - f;
               from.gold += to.gold * f; to.gold *= 1 - f;
               from.soldiers += survivors;
               to.population = Math.max(2, to.population - 2);
               data.setRelation(from, to, -40);
           } else {
               data.setRelation(from, to, -30);
           }
           Component msg = Component.literal("[Dorfkrieg] ").withStyle(ChatFormatting.DARK_RED)
                   .append(Component.literal(attackerWins ? from.name : to.name).withStyle(COLORS[(attackerWins ? from : to).colorIndex]))
                   .append(Component.literal(attackerWins
                           ? " plündert " + to.name + "!"
                           : " wehrt den Angriff von " + from.name + " ab!").withStyle(ChatFormatting.GRAY));
           tell(level, from.center, 500, msg);
           tell(level, to.center, 500, msg);
           data.setDirty();
       }

       // ------------------------------------------------------------------ Echte Truppen

       void startRealBattle(ServerLevel level, Expedition ex, Settlement from, Settlement to) {
           ex.real = true;
           ex.lastPlayerSeen = level.getGameTime();
           // Angreifer erscheinen ca. 60 Blöcke vom Zieldorf entfernt, auf der Seite des Heimatdorfes
           double dx = from.center.getX() - to.center.getX(), dz = from.center.getZ() - to.center.getZ();
           double len = Math.max(1, Math.sqrt(dx * dx + dz * dz));
           // Startpunkt: erreichbare Stelle auf ähnlicher Höhe wie das Zieldorf (wichtig bei Bergdörfern)
           int targetH = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, to.center.getX(), to.center.getZ());
           BlockPos spawn = null;
           int bestDiff = Integer.MAX_VALUE;
           double baseAng = Math.atan2(dz, dx);
           for (int k = 0; k < 24; k++) {
               double a = baseAng + (rnd.nextDouble() - 0.5) * Math.PI * 1.2;
               double r = 25 + rnd.nextInt(35);
               int cx = (int) (to.center.getX() + Math.cos(a) * r), cz = (int) (to.center.getZ() + Math.sin(a) * r);
               if (!level.hasChunkAt(new BlockPos(cx, 64, cz))) continue;
               int ch = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, cx, cz);
               if (!level.getBlockState(new BlockPos(cx, ch - 1, cz)).getFluidState().isEmpty()) continue;
               int diff = Math.abs(ch - targetH);
               if (diff < bestDiff) {
                   bestDiff = diff;
                   spawn = new BlockPos(cx, ch, cz);
               }
           }
           if (spawn == null) spawn = new BlockPos((int) (to.center.getX() + dx / len * 40), 64, (int) (to.center.getZ() + dz / len * 40));
           if (!level.hasChunkAt(spawn)) spawn = to.center;
           spawnTroops(level, ex, from, ex.attackers, spawn, true);
       }

       void spawnTroops(ServerLevel level, Expedition ex, Settlement owner, int count, BlockPos around, boolean attackers) {
           PlayerTeam team = ensureTeam(level, owner);
           Scoreboard sb = level.getScoreboard();
           for (int i = 0; i < count; i++) {
               ResourceLocation rl = new ResourceLocation("recruits", UNIT_IDS[rnd.nextInt(UNIT_IDS.length)]);
               if (!ForgeRegistries.ENTITY_TYPES.containsKey(rl)) continue; // Recruits nicht geladen?
               EntityType<?> type = ForgeRegistries.ENTITY_TYPES.getValue(rl);
               Entity ent = type.create(level);
               if (!(ent instanceof Mob mob)) continue;
               int x = around.getX() + rnd.nextInt(9) - 4, z = around.getZ() + rnd.nextInt(9) - 4;
               if (!level.hasChunkAt(new BlockPos(x, 64, z))) { x = around.getX(); z = around.getZ(); }
               int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
               mob.moveTo(x + 0.5, y, z + 0.5, rnd.nextFloat() * 360f, 0f);
               mob.getPersistentData().putUUID("vw_exp", ex.id);
               mob.getPersistentData().putUUID("vw_home", owner.id);
               mob.getPersistentData().putBoolean("vw_atk", attackers);
               mob.setPersistenceRequired();
               (attackers ? ex.atkEntities : ex.defEntities).add(mob.getUUID());
               mob.finalizeSpawn(level, level.getCurrentDifficultyAt(mob.blockPosition()), MobSpawnType.EVENT, null, null);
               Equipment.apply(mob, owner, rnd, true, Equipment.eliteAllowed(owner, i));
               level.addFreshEntity(mob);
               sb.addPlayerToTeam(mob.getScoreboardName(), team);
           }
       }

       /** Wie ein Raid: Dorfbewohner verstecken sich, Eisengolems greifen die Angreifer an. */
       void raidAlarm(ServerLevel level, Expedition ex, Settlement to) {
           long now = level.getGameTime();
           AABB box = new AABB(to.center).inflate(70);
           for (Villager v : villagers(level, box)) {
               try {
                   v.getBrain().setMemory(MemoryModuleType.HEARD_BELL_TIME, now);
               } catch (Throwable ignored) {
               }
           }
           for (IronGolem golem : level.getEntitiesOfClass(IronGolem.class, box)) {
               Mob best = null;
               double bd = 50 * 50;
               for (UUID id : ex.atkEntities) {
                   Entity en = level.getEntity(id);
                   if (en instanceof Mob m && m.isAlive()) {
                       double d = golem.distanceToSqr(m);
                       if (d < bd) {
                           bd = d;
                           best = m;
                       }
                   }
               }
               if (best != null) golem.setTarget(best);
           }
       }

       void steerTroops(ServerLevel level) {
           SettlementData data = SettlementData.get(level);
           for (Expedition ex : data.expeditions) {
               if (!ex.real) continue;
               Settlement to = data.byId(ex.to);
               if (to == null) continue;
               raidAlarm(level, ex, to);
               if (to.owner != null) {
                   steerAgainstOwner(level, ex, to);
                   continue;
               }
               for (UUID id : ex.atkEntities) steer(level, id, ex.defEntities, to.center, true);
               for (UUID id : ex.defEntities) steer(level, id, ex.atkEntities, to.center, false);
           }
       }

       /** Angreifer gehen auf den Besitzer und dessen Rekruten los, sonst marschieren sie ins Dorf. */
       void steerAgainstOwner(ServerLevel level, Expedition ex, Settlement to) {
           ServerPlayer ow = level.getServer().getPlayerList().getPlayer(to.owner);
           for (UUID id : ex.atkEntities) {
               Entity e = level.getEntity(id);
               if (!(e instanceof Mob mob) || !mob.isAlive()) continue;
               LivingEntity best = null;
               double bd = 40.0 * 40.0;
               if (ow != null && !ow.isCreative() && !ow.isSpectator() && mob.distanceToSqr(ow) < bd) {
                   best = ow;
                   bd = mob.distanceToSqr(ow);
               }
               for (Mob m : level.getEntitiesOfClass(Mob.class, mob.getBoundingBox().inflate(40))) {
                   if (!m.isAlive() || !to.owner.equals(War.ownerOf(m))) continue;
                   double dd = mob.distanceToSqr(m);
                   if (dd < bd) {
                       bd = dd;
                       best = m;
                   }
               }
               if (best != null) {
                   mob.setTarget(best);
                   continue;
               }
               steer(level, id, List.of(), to.center, true);
           }
       }

       /** Hängt ein Angreifer fest (z. B. unterhalb eines Berges), wird er nahe ans Ziel gesetzt. */
       boolean unstick(ServerLevel level, Mob mob, BlockPos objective) {
           CompoundTag tag = mob.getPersistentData();
           double lx = tag.getDouble("vw_lx"), ly = tag.getDouble("vw_ly"), lz = tag.getDouble("vw_lz");
           double moved = Math.sqrt((mob.getX() - lx) * (mob.getX() - lx) + (mob.getZ() - lz) * (mob.getZ() - lz));
           tag.putDouble("vw_lx", mob.getX());
           tag.putDouble("vw_ly", mob.getY());
           tag.putDouble("vw_lz", mob.getZ());
           int stuck = moved < 2.0 || mob.getNavigation().isDone() ? tag.getInt("vw_stuck") + 1 : 0;
           int ty = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, objective.getX(), objective.getZ());
           if (mob.getY() < ty - 8) stuck++; // deutlich unterhalb des Ziels: schneller eingreifen
           tag.putInt("vw_stuck", stuck);
           if (stuck < 4) return false;
           tag.putInt("vw_stuck", 0);
           double dx = mob.getX() - objective.getX(), dz = mob.getZ() - objective.getZ();
           double len = Math.max(1, Math.sqrt(dx * dx + dz * dz));
           int tx = (int) (objective.getX() + dx / len * 18), tz = (int) (objective.getZ() + dz / len * 18);
           if (!level.hasChunkAt(new BlockPos(tx, 64, tz))) return false;
           int h = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, tx, tz);
           mob.teleportTo(tx + 0.5, h, tz + 0.5);
           mob.getNavigation().stop();
           return true;
       }

       void steer(ServerLevel level, UUID id, List<UUID> enemies, BlockPos objective, boolean attacker) {
           Entity e = level.getEntity(id);
           if (!(e instanceof Mob mob) || !mob.isAlive()) return;

           Mob closest = null;
           double best = 40 * 40;
           for (UUID eid : enemies) {
               Entity en = level.getEntity(eid);
               if (en instanceof Mob m && m.isAlive()) {
                   double d = mob.distanceToSqr(m);
                   if (d < best) {
                       best = d;
                       closest = m;
                   }
               }
           }
           if (closest != null) {
               mob.setTarget(closest);
               return;
           }
           double dist = Math.sqrt(horizDistSq(mob.blockPosition(), objective));
           if (attacker && dist > 14 && unstick(level, mob, objective)) return;
           if (attacker) { // Dorfbewohner, die draußen auf dem Schlachtfeld stehen, werden angegriffen; versteckte nicht
               Villager prey = null;
               double pd = 24 * 24;
               for (Villager v : villagers(level, mob.getBoundingBox().inflate(24))) {
                   if (!v.isAlive() || !level.canSeeSky(v.blockPosition())) continue;
                   double d2 = mob.distanceToSqr(v);
                   if (d2 < pd) {
                       pd = d2;
                       prey = v;
                   }
               }
               if (prey != null) {
                   mob.setTarget(prey);
                   return;
               }
           }
           if (attacker || dist > 20) {
               double step = Math.min(dist, 24);
               double dx = (objective.getX() - mob.getX()) / Math.max(dist, 1), dz = (objective.getZ() - mob.getZ()) / Math.max(dist, 1);
               int tx = (int) (mob.getX() + dx * step), tz = (int) (mob.getZ() + dz * step);
               if (level.hasChunkAt(new BlockPos(tx, 64, tz))) {
                   int ty = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, tx, tz);
                   mob.getNavigation().moveTo(tx + 0.5, ty, tz + 0.5, 1.15);
               }
           }
       }

       // ------------------------------------------------------------------ Helfer

       PlayerTeam ensureTeam(ServerLevel level, Settlement s) {
           Scoreboard sb = level.getScoreboard();
           PlayerTeam team = sb.getPlayerTeam(s.teamName());
           if (team == null) {
               team = sb.addPlayerTeam(s.teamName());
               team.setDisplayName(Component.literal(s.name));
               team.setColor(COLORS[s.colorIndex % COLORS.length]);
               team.setAllowFriendlyFire(false);
           }
           return team;
       }

       int countAlive(ServerLevel level, List<UUID> ids) {
           int n = 0;
           for (UUID id : ids) {
               Entity e = level.getEntity(id);
               if (e != null && e.isAlive()) n++;
           }
           return n;
       }

       boolean attackersNear(ServerLevel level, Expedition ex, BlockPos pos, int radius) {
           for (UUID id : ex.atkEntities) {
               Entity e = level.getEntity(id);
               if (e != null && e.isAlive() && horizDistSq(e.blockPosition(), pos) <= (double) radius * radius) return true;
           }
           return false;
       }

       void discardAll(ServerLevel level, Expedition ex) {
           for (UUID id : ex.atkEntities) { Entity e = level.getEntity(id); if (e != null) e.discard(); }
           for (UUID id : ex.defEntities) { Entity e = level.getEntity(id); if (e != null) e.discard(); }
           ex.atkEntities.clear();
           ex.defEntities.clear();
       }

       static boolean playerWithin(ServerLevel level, BlockPos pos, int radius) {
           for (ServerPlayer p : level.players()) {
               if (horizDistSq(p.blockPosition(), pos) <= (double) radius * radius) return true;
           }
           return false;
       }

       static void tell(ServerLevel level, BlockPos pos, int radius, Component msg) {
           for (ServerPlayer p : level.players()) {
               if (horizDistSq(p.blockPosition(), pos) <= (double) radius * radius) p.sendSystemMessage(msg);
           }
       }
   }

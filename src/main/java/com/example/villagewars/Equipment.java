package com.example.villagewars;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraftforge.registries.ForgeRegistries;

/** Rüstet Soldaten je nach Reichtum ihres Dorfes aus. */
public class Equipment {
    public static final String[] TIER_NAMES = {"einfach", "Kette", "Eisen", "Diamant"};

    private static final EquipmentSlot[] SLOTS = {EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET};
    private static final Item[][] ARMOR = {
            {Items.LEATHER_HELMET, Items.LEATHER_CHESTPLATE, Items.LEATHER_LEGGINGS, Items.LEATHER_BOOTS},
            {Items.CHAINMAIL_HELMET, Items.CHAINMAIL_CHESTPLATE, Items.CHAINMAIL_LEGGINGS, Items.CHAINMAIL_BOOTS},
            {Items.IRON_HELMET, Items.IRON_CHESTPLATE, Items.IRON_LEGGINGS, Items.IRON_BOOTS},
            {Items.DIAMOND_HELMET, Items.DIAMOND_CHESTPLATE, Items.DIAMOND_LEGGINGS, Items.DIAMOND_BOOTS}
    };
    private static final Item[] SWORDS = {Items.WOODEN_SWORD, Items.STONE_SWORD, Items.IRON_SWORD, Items.DIAMOND_SWORD};
    /** Wahrscheinlichkeit, dass ein Rüstungsteil überhaupt getragen wird. */
    private static final float[] CHANCE = {0.25f, 0.4f, 0.55f, 0.7f};

    /** Eisenkosten eines kompletten Satzes (Rüstung + Schwert): Kette 18, Eisen 26 (Brustplatte 8), Diamant etwa 4,5-fach. */
    public static final int[] SET_COST = {0, 18, 26, 117};
    /** Gold-Lohn pro Soldat und Minute je Ausrüstungsstufe: Elite kostet das 25-Fache eines einfachen Soldaten. */
    public static final double[] WAGE = {0.04, 0.06, 0.10, 1.0};

    /** Beim Rekrutieren wird die Ausrüstung aus dem Eisenlager bezahlt; reicht es nicht, gibt es die nächstbilligere Stufe. */
    public static void buy(Settlement s, RandomSource rnd) {
        int want = Math.min(tier(s), 2);
        // Elite hat keine feste Obergrenze, aber ihr Lohn ist riesig: nur wer genug Gold im Lager hat, leistet sich weitere
        if (tier(s) >= 3 && s.gold >= 40 + WAGE[3] * 60 * (s.gear[3] + 1) && rnd.nextFloat() < 0.5f) want = 3;
        for (int t = want; t >= 1; t--) {
            if (s.iron >= SET_COST[t]) {
                s.spend(2, SET_COST[t]);
                s.gear[t]++;
                return;
            }
        }
        s.gear[0]++;
    }

    private static int sampleGear(Settlement s, RandomSource rnd) {
        int total = s.gear[0] + s.gear[1] + s.gear[2];
        if (total <= 0) return Math.min(tier(s), 2) == 0 ? 0 : pick(tier(s), rnd);
        int r = rnd.nextInt(total);
        if (r < s.gear[0]) return 0;
        return r < s.gear[0] + s.gear[1] ? 1 : 2;
    }

    /** 0 = ärmlich, 3 = sehr reich. Hängt von Vorräten, Bevölkerung und Armee ab. */
    public static int tier(Settlement s) {
        double wealth = s.iron + s.gold * 4 + s.population * 3 + s.soldiers * 2;
        if (wealth >= 1500) return 3;
        if (wealth >= 500) return 2;
        if (wealth >= 150) return 1;
        return 0;
    }

    /** Jedes Teil bekommt eine eigene Stufe, meist darunter. Ohne Elite-Status gibt es höchstens Eisen. */
    private static int pick(int tier, RandomSource rnd) {
        int top = Math.min(tier, 2); // Diamant nur für Elite-Krieger
        float r = rnd.nextFloat();
        int t = r < 0.25f ? top : (r < 0.65f ? top - 1 : top - 2);
        return Math.max(0, t);
    }

    public static void apply(Mob mob, Settlement s, RandomSource rnd, boolean noDrops) {
        apply(mob, s, rnd, noDrops, false);
    }

    /** Elite = komplette Diamantausrüstung. Nur sehr reiche Dörfer haben 1-2 davon. */
    public static boolean eliteAllowed(Settlement s, int index) {
        return index < s.gear[3];
    }

    public static void apply(Mob mob, Settlement s, RandomSource rnd, boolean noDrops, boolean elite) {
        int tier = tier(s);
        ResourceLocation id = ForgeRegistries.ENTITY_TYPES.getKey(mob.getType());
        String kind = id == null ? "" : id.getPath();
        boolean ranged = kind.equals("bowman") || kind.equals("crossbowman");

        if (elite) {
            for (int i = 0; i < SLOTS.length; i++) {
                mob.setItemSlot(SLOTS[i], new ItemStack(ARMOR[3][i]));
                if (noDrops) mob.setDropChance(SLOTS[i], 0f);
            }
            if (!ranged) {
                mob.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(SWORDS[3]));
                if (noDrops) mob.setDropChance(EquipmentSlot.MAINHAND, 0f);
            }
            mob.setCustomName(net.minecraft.network.chat.Component.literal("Elite-Krieger"));
            return;
        }

        int g = sampleGear(s, rnd);
        for (int i = 0; i < SLOTS.length; i++) {
            if (g > 0 && rnd.nextFloat() < 0.85f) {
                mob.setItemSlot(SLOTS[i], new ItemStack(ARMOR[g][i]));
                if (noDrops) mob.setDropChance(SLOTS[i], 0f);
            } else if (g == 0 && rnd.nextFloat() < CHANCE[0]) {
                mob.setItemSlot(SLOTS[i], new ItemStack(ARMOR[0][i]));
                if (noDrops) mob.setDropChance(SLOTS[i], 0f);
            }
        }

        if (!ranged) {
            mob.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(SWORDS[g]));
            if (noDrops) mob.setDropChance(EquipmentSlot.MAINHAND, 0f);
            if (kind.equals("recruit") && tier >= 1 && rnd.nextFloat() < 0.35f) {
                mob.setItemSlot(EquipmentSlot.OFFHAND, new ItemStack(Items.SHIELD));
                if (noDrops) mob.setDropChance(EquipmentSlot.OFFHAND, 0f);
            }
        }
    }
}

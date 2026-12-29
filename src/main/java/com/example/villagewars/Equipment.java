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
        return tier(s) >= 3 && index < 2;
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

        for (int i = 0; i < SLOTS.length; i++) {
            if (rnd.nextFloat() < CHANCE[tier]) {
                mob.setItemSlot(SLOTS[i], new ItemStack(ARMOR[pick(tier, rnd)][i]));
                if (noDrops) mob.setDropChance(SLOTS[i], 0f);
            }
        }

        if (!ranged) {
            mob.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(SWORDS[pick(tier, rnd)]));
            if (noDrops) mob.setDropChance(EquipmentSlot.MAINHAND, 0f);
            if (kind.equals("recruit") && tier >= 1 && rnd.nextFloat() < 0.35f) {
                mob.setItemSlot(EquipmentSlot.OFFHAND, new ItemStack(Items.SHIELD));
                if (noDrops) mob.setDropChance(EquipmentSlot.OFFHAND, 0f);
            }
        }
    }
}

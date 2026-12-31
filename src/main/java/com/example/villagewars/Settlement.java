package com.example.villagewars;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;

import java.util.UUID;

/** Ein abstrakt simuliertes Dorf mit Wirtschaft und Armee. */
public class Settlement {
    public static final int MAX_SOLDIERS = 40;

    public final UUID id;
    public String name;
    public BlockPos center;
    public int colorIndex;

    public double food = 60, wood = 20, iron = 10, gold = 3;
    /** Steuerkasse: 30 % der Tageserträge, solange das Dorf einem Spieler gehört und mind. 20 Einwohner hat. */
    public double taxFood, taxWood, taxIron, taxGold;
    /** Bauern (Dorfbewohner mit Beruf Bauer). -1 = unbekannt, dann wird geschätzt. */
    public int farmers = -1;
    /** Alter in Minuten (Wirtschaftsticks): steuert die Entwicklungskurve. */
    public int ageMin;
    /** Arbeiter je Rohstoff (Berufe): Pfeilmacher=Holz, Rüstungsschmied=Eisen, Waffenschmied/Kleriker=Gold. -1 = unbekannt. */
    public int fletchers = -1, armorers = -1, goldWorkers = -1, jobless;
    /** Soldaten je Ausrüstungsstufe (0 einfach, 1 Kette, 2 Eisen, 3 Elite/Diamant): wird beim Rekrutieren mit Eisen bezahlt. */
    public int[] gear = new int[4];
    public int neglect; // Minuten ohne Holz für den Unterhalt
    /** Bilanz pro Minute (gleitender Mittelwert): Einnahmen/Ausgaben für Nahrung, Holz, Eisen, Gold. */
    public double[] flowInc = new double[4], flowExp = new double[4], spentAcc = new double[4];
    public int population;

    /** Zieht einen Rohstoff ab (0 Nahrung, 1 Holz, 2 Eisen, 3 Gold) und merkt ihn für die Bilanz vor. */
    /** Gesamter Lohn pro Minute: jeder Soldat nach seiner Ausrüstungsstufe, nicht erfasste Soldaten als einfache. */
    public double wageBill() {
        int counted = gear[0] + gear[1] + gear[2] + gear[3];
        double w = Math.max(0, soldiers - counted) * Equipment.WAGE[0];
        for (int t = 0; t < 4; t++) w += gear[t] * Equipment.WAGE[t];
        return w;
    }

    /** Verluste verringern auch die gezählte Ausrüstung (zufällig, nach Anteil). */
    public void trimGear(net.minecraft.util.RandomSource rnd) {
        int total = gear[0] + gear[1] + gear[2] + gear[3];
        while (total > soldiers && total > 0) {
            int r = rnd.nextInt(total);
            for (int t = 0; t < 4; t++) {
                if (r < gear[t]) {
                    gear[t]--;
                    break;
                }
                r -= gear[t];
            }
            total--;
        }
    }

    public void spend(int res, double amt) {
        switch (res) {
            case 0 -> food -= amt;
            case 1 -> wood -= amt;
            case 2 -> iron -= amt;
            default -> gold -= amt;
        }
        spentAcc[res] += amt;
    }
    public int soldiers;
    public long lastWarTick = -100000;

    /** Besitzer (Spieler), null = unabhängig. */
    public UUID owner;
    public String ownerName = "";

    public Settlement(UUID id, String name, BlockPos center, int population, int colorIndex) {
        this.id = id;
        this.name = name;
        this.center = center;
        this.population = population;
        this.colorIndex = colorIndex;
    }

    public String teamName() {
        return "vw_" + id.toString().substring(0, 8);
    }

    /** Kampfkraft: Soldaten, leicht verstärkt durch Eisenvorrat (bessere Ausrüstung). */
    public double strength() {
        return soldiers * (1.0 + Math.min(iron, 200) / 200.0);
    }

    public CompoundTag save() {
        CompoundTag t = new CompoundTag();
        t.putUUID("id", id);
        t.putString("name", name);
        t.putLong("pos", center.asLong());
        t.putInt("color", colorIndex);
        t.putDouble("food", food);
        t.putDouble("wood", wood);
        t.putDouble("iron", iron);
        t.putDouble("gold", gold);
        t.putInt("pop", population);
        t.putIntArray("gear", gear);
        t.putInt("neglect", neglect);
        t.putInt("fletchers", fletchers);
        t.putInt("armorers", armorers);
        t.putInt("goldWorkers", goldWorkers);
        t.putInt("jobless", jobless);
        t.putInt("ageMin", ageMin);
        t.putInt("farmers", farmers);
        t.putDouble("taxFood", taxFood);
        t.putDouble("taxWood", taxWood);
        t.putDouble("taxIron", taxIron);
        t.putDouble("taxGold", taxGold);
        t.putInt("soldiers", soldiers);
        t.putLong("lastWar", lastWarTick);
        if (owner != null) {
            t.putUUID("owner", owner);
            t.putString("ownerName", ownerName);
        }
        return t;
    }

    public static Settlement load(CompoundTag t) {
        Settlement s = new Settlement(t.getUUID("id"), t.getString("name"),
                BlockPos.of(t.getLong("pos")), t.getInt("pop"), t.getInt("color"));
        s.food = t.getDouble("food");
        s.wood = t.getDouble("wood");
        s.iron = t.getDouble("iron");
        s.gold = t.getDouble("gold");
        s.soldiers = t.getInt("soldiers");
        int[] g = t.getIntArray("gear");
        if (g.length == 4) s.gear = g;
        s.neglect = t.getInt("neglect");
        s.fletchers = t.contains("fletchers") ? t.getInt("fletchers") : -1;
        s.armorers = t.contains("armorers") ? t.getInt("armorers") : -1;
        s.goldWorkers = t.contains("goldWorkers") ? t.getInt("goldWorkers") : -1;
        s.jobless = t.getInt("jobless");
        s.ageMin = t.getInt("ageMin");
        s.farmers = t.contains("farmers") ? t.getInt("farmers") : -1;
        s.taxFood = t.getDouble("taxFood");
        s.taxWood = t.getDouble("taxWood");
        s.taxIron = t.getDouble("taxIron");
        s.taxGold = t.getDouble("taxGold");
        s.lastWarTick = t.getLong("lastWar");
        if (t.hasUUID("owner")) {
            s.owner = t.getUUID("owner");
            s.ownerName = t.getString("ownerName");
        }
        return s;
    }
}

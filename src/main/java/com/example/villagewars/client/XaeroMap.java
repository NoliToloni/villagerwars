package com.example.villagewars.client;

import com.example.villagewars.Net;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import net.minecraftforge.fml.ModList;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.function.Supplier;

/**
 * Zeigt die Dörfer als Wegpunkte in Xaero's Minimap und World Map an.
 * Alles per Reflection, damit der Mod auch ohne Xaero läuft. Nutzt Xaeros Schnittstelle
 * für Wegpunkte anderer Mods ("ThirdPartyWaypoints"), wie es auch die Waystones-Unterstützung tut.
 */
public class XaeroMap {
    private static final ResourceLocation ORIGIN = new ResourceLocation("villagewars", "villages");
    private static boolean warned;

    public static void apply(Net.VillagesMsg m) {
        if (!ModList.get().isLoaded("xaerominimap")) return;
        try {
            Object module = Class.forName("xaero.hud.minimap.BuiltInHudModules").getField("MINIMAP").get(null);
            Object session = call(module, "getCurrentSession");
            if (session == null) return;
            Object world = call(session, "getWorldManager");
            Object root = call(world, "getAutoRootContainer");
            if (root == null) return;
            Object helper = call(session, "getDimensionHelper");
            String dim = (String) call(helper, "getDimensionDirectoryName", Level.OVERWORLD);
            Object path = call(call(root, "getPath"), "resolve", dim);
            Object container = call(root, "addSubContainer", path);
            Object manager = call(container, "getThirdPartyWaypointManager");
            Object points = call(manager, "get", ORIGIN);
            call(points, "clear");
            if (!(Boolean) call(points, "hasEnabledStateGetter")) {
                Supplier<Boolean> on = () -> true;
                call(points, "setEnabledStateGetter", on);
            }

            Class<?> colorCls = Class.forName("xaero.hud.minimap.waypoint.WaypointColor");
            Class<?> purposeCls = Class.forName("xaero.hud.minimap.waypoint.WaypointPurpose");
            Class<?> wpCls = Class.forName("xaero.common.minimap.waypoints.Waypoint");
            Constructor<?> ctor = null;
            for (Constructor<?> c : wpCls.getConstructors()) {
                Class<?>[] p = c.getParameterTypes();
                if (p.length == 7 && p[5] == colorCls && p[6] == purposeCls) ctor = c;
            }
            if (ctor == null) throw new IllegalStateException("Waypoint-Konstruktor nicht gefunden");
            @SuppressWarnings({"unchecked", "rawtypes"})
            Object purpose = Enum.valueOf((Class) purposeCls, "NORMAL");

            for (Net.VillageEntry e : m.list) {
                String colorName = switch (e.state) {
                    case 1 -> "GREEN";
                    case 2 -> "YELLOW";
                    case 3 -> "RED";
                    case 4 -> "GRAY";
                    default -> "AQUA";
                };
                @SuppressWarnings({"unchecked", "rawtypes"})
                Object color = Enum.valueOf((Class) colorCls, colorName);
                String label = e.name + switch (e.state) {
                    case 1 -> " (dein Dorf)";
                    case 3 -> " (Krieg)";
                    case 4 -> " (aufgegeben)";
                    default -> "";
                };
                String initials = e.name.isEmpty() ? "D" : e.name.substring(0, 1).toUpperCase();
                Object wp = ctor.newInstance(e.x, e.y, e.z, label, initials, color, purpose);
                call(points, "add", e.id, wp);
            }
        } catch (Throwable t) {
            if (!warned) {
                warned = true;
                System.err.println("[villagewars] Xaero-Karte nicht verfügbar: " + t);
            }
        }
    }

    /** Ruft eine öffentliche Methode per Name auf; passende Argumenttypen werden selbst gesucht. */
    private static Object call(Object target, String name, Object... args) throws Exception {
        if (target == null) throw new IllegalStateException("null bei " + name);
        for (Method me : target.getClass().getMethods()) {
            if (!me.getName().equals(name) || me.getParameterCount() != args.length) continue;
            Class<?>[] pt = me.getParameterTypes();
            boolean ok = true;
            for (int i = 0; i < pt.length; i++) {
                if (args[i] != null && !wrap(pt[i]).isInstance(args[i])) ok = false;
            }
            if (ok) {
                me.setAccessible(true);
                return me.invoke(target, args);
            }
        }
        throw new NoSuchMethodException(target.getClass().getName() + "." + name);
    }

    private static Class<?> wrap(Class<?> c) {
        if (!c.isPrimitive()) return c;
        if (c == int.class) return Integer.class;
        if (c == boolean.class) return Boolean.class;
        if (c == long.class) return Long.class;
        return c;
    }
}

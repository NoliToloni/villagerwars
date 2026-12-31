package com.example.villagewars;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.simple.SimpleChannel;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/** Netzwerk: Client schickt Aktionen, Server antwortet mit dem Dorfzustand. */
public class Net {
    private static final String PROTOCOL = "1";
    public static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
            new ResourceLocation(VillageWars.MODID, "main"), () -> PROTOCOL, PROTOCOL::equals, PROTOCOL::equals);

    public static void init() {
        CHANNEL.registerMessage(0, ActionMsg.class, ActionMsg::encode, ActionMsg::decode, ActionMsg::handle);
        CHANNEL.registerMessage(1, InfoMsg.class, InfoMsg::encode, InfoMsg::decode, InfoMsg::handle);
        CHANNEL.registerMessage(2, VillagesMsg.class, VillagesMsg::encode, VillagesMsg::decode, VillagesMsg::handle);
    }

    public static void sendVillages(ServerPlayer p) {
        CHANNEL.send(PacketDistributor.PLAYER.with(() -> p), VillagesMsg.build(p));
    }

    public static void sendInfo(ServerPlayer p, Actions.Result r) {
        CHANNEL.send(PacketDistributor.PLAYER.with(() -> p), InfoMsg.build(p, r));
    }

    // ------------------------------------------------------------------ Client -> Server

    /** action 0 = nur Menü öffnen / aktualisieren. arg = z.B. Anzahl oder Nachbardorf-Nummer. */
    public static class ActionMsg {
        public final int action;
        public final int arg;

        public ActionMsg(int action) {
            this(action, 0);
        }

        public ActionMsg(int action, int arg) {
            this.action = action;
            this.arg = arg;
        }

        public static void encode(ActionMsg m, FriendlyByteBuf b) {
            b.writeVarInt(m.action);
            b.writeVarInt(m.arg);
        }

        public static ActionMsg decode(FriendlyByteBuf b) {
            return new ActionMsg(b.readVarInt(), b.readVarInt());
        }

        public static void handle(ActionMsg m, Supplier<NetworkEvent.Context> ctx) {
            ctx.get().enqueueWork(() -> {
                ServerPlayer p = ctx.get().getSender();
                if (p == null) return;
                Actions.Result r = m.action == 0 ? null : Actions.run(p, m.action, m.arg);
                sendInfo(p, r);
            });
            ctx.get().setPacketHandled(true);
        }
    }

    // ------------------------------------------------------------------ Server -> Client

    public static class Neighbour {
        public String name = "";
        public int rel, dist;
        public boolean war;
    }

    public static class InfoMsg {
        public boolean found;
        public String name = "";
        public int color, population, soldiers, tier, field, troops, focus, houses, owned;
        public int food, wood, iron, gold;
        public int rep;
        public int[] flow = new int[8]; // Zehntel pro Minute: Einnahmen Nahrung/Holz/Eisen/Gold, dann Ausgaben
        public String owner = "";
        public boolean mine, war, hasOwn, fallen;
        public String feedback = "";
        public boolean ok;
        public final List<Neighbour> neighbours = new ArrayList<>();

        public static InfoMsg build(ServerPlayer p, Actions.Result r) {
            SettlementData d = SettlementData.get(p.getServer().overworld());
            Settlement s = Simulation.nearest(d, p.blockPosition(), Actions.RANGE);
            InfoMsg m = new InfoMsg();
            if (r != null) {
                m.feedback = r.msg();
                m.ok = r.ok();
            }
            if (s == null) return m;

            m.found = true;
            m.name = s.name;
            m.color = s.colorIndex;
            m.population = s.population;
            m.soldiers = s.soldiers;
            m.tier = Equipment.tier(s);
            m.food = (int) s.food;
            m.wood = (int) s.wood;
            m.iron = (int) s.iron;
            m.gold = (int) s.gold;
            m.rep = d.getRep(p.getUUID(), s);
            for (int i = 0; i < 4; i++) {
                m.flow[i] = (int) Math.round(s.flowInc[i] * 10);
                m.flow[4 + i] = (int) Math.round(s.flowExp[i] * 10);
            }
            m.owner = s.owner == null ? "" : s.ownerName;
            m.mine = s.owner != null && s.owner.equals(p.getUUID());
            m.war = d.atWar(s) || War.inWar(d, s);
            m.fallen = War.isFallen(d, s);
            m.owned = Actions.countOwned(d, p);
            m.hasOwn = Actions.countOwned(d, p) > 0;
            m.focus = Growth.getFocus(d, s);
            m.houses = Growth.getHouses(d, s);
            m.field = War.field(p.getServer().overworld(), s.id);
            m.soldiers = s.soldiers + m.field;
            m.troops = m.mine ? War.ownTroops(p.getServer().overworld(), s.center, p.getUUID(), 150) : 0;

            for (Settlement o : Actions.neighbours(d, s)) {
                Neighbour nb = new Neighbour();
                nb.name = o.name;
                nb.rel = d.getRelation(s, o);
                nb.dist = (int) Math.sqrt(Simulation.horizDistSq(s.center, o.center));
                for (Expedition e : d.expeditions) {
                    if ((e.from.equals(s.id) && e.to.equals(o.id)) || (e.from.equals(o.id) && e.to.equals(s.id))) nb.war = true;
                }
                if (War.isWar(d, s, o)) nb.war = true;
                m.neighbours.add(nb);
            }
            return m;
        }

        public static void encode(InfoMsg m, FriendlyByteBuf b) {
            b.writeBoolean(m.found);
            b.writeUtf(m.name);
            b.writeVarInt(m.color);
            b.writeVarInt(m.population);
            b.writeVarInt(m.soldiers);
            b.writeVarInt(m.tier);
            b.writeVarInt(m.food);
            b.writeVarInt(m.wood);
            b.writeVarInt(m.iron);
            b.writeVarInt(m.gold);
            b.writeInt(m.rep);
            for (int v : m.flow) b.writeVarInt(v);
            b.writeUtf(m.owner);
            b.writeBoolean(m.mine);
            b.writeBoolean(m.war);
            b.writeBoolean(m.hasOwn);
            b.writeBoolean(m.fallen);
            b.writeVarInt(m.field);
            b.writeVarInt(m.troops);
            b.writeVarInt(m.focus);
            b.writeVarInt(m.houses);
            b.writeVarInt(m.owned);
            b.writeUtf(m.feedback);
            b.writeBoolean(m.ok);
            b.writeVarInt(m.neighbours.size());
            for (Neighbour n : m.neighbours) {
                b.writeUtf(n.name);
                b.writeInt(n.rel);
                b.writeVarInt(n.dist);
                b.writeBoolean(n.war);
            }
        }

        public static InfoMsg decode(FriendlyByteBuf b) {
            InfoMsg m = new InfoMsg();
            m.found = b.readBoolean();
            m.name = b.readUtf();
            m.color = b.readVarInt();
            m.population = b.readVarInt();
            m.soldiers = b.readVarInt();
            m.tier = b.readVarInt();
            m.food = b.readVarInt();
            m.wood = b.readVarInt();
            m.iron = b.readVarInt();
            m.gold = b.readVarInt();
            m.rep = b.readInt();
            for (int i = 0; i < 8; i++) m.flow[i] = b.readVarInt();
            m.owner = b.readUtf();
            m.mine = b.readBoolean();
            m.war = b.readBoolean();
            m.hasOwn = b.readBoolean();
            m.fallen = b.readBoolean();
            m.field = b.readVarInt();
            m.troops = b.readVarInt();
            m.focus = b.readVarInt();
            m.houses = b.readVarInt();
            m.owned = b.readVarInt();
            m.feedback = b.readUtf();
            m.ok = b.readBoolean();
            int n = b.readVarInt();
            for (int i = 0; i < n; i++) {
                Neighbour nb = new Neighbour();
                nb.name = b.readUtf();
                nb.rel = b.readInt();
                nb.dist = b.readVarInt();
                nb.war = b.readBoolean();
                m.neighbours.add(nb);
            }
            return m;
        }

        public static void handle(InfoMsg m, Supplier<NetworkEvent.Context> ctx) {
            ctx.get().enqueueWork(() ->
                    DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> com.example.villagewars.client.ClientHooks.show(m)));
            ctx.get().setPacketHandled(true);
        }
    }
    // ------------------------------------------------------------------ Server -> Client: Dörfer für die Xaero-Karte

    /** state: 0 neutral, 1 dein Dorf, 2 gehört jemand anderem, 3 im Krieg, 4 aufgegeben. */
    public static class VillageEntry {
        public String id = "", name = "";
        public int x, y, z, state;
    }

    public static class VillagesMsg {
        public final List<VillageEntry> list = new ArrayList<>();

        public static VillagesMsg build(ServerPlayer p) {
            SettlementData d = SettlementData.get(p.getServer().overworld());
            VillagesMsg m = new VillagesMsg();
            for (Settlement s : d.settlements) {
                VillageEntry e = new VillageEntry();
                e.id = s.id.toString();
                e.name = s.name;
                e.x = s.center.getX();
                e.y = s.center.getY();
                e.z = s.center.getZ();
                if (s.owner != null && s.owner.equals(p.getUUID())) e.state = 1;
                else if (War.isFallen(d, s)) e.state = 4;
                else if (d.atWar(s) || War.inWar(d, s)) e.state = 3;
                else if (s.owner != null) e.state = 2;
                m.list.add(e);
            }
            return m;
        }

        public static void encode(VillagesMsg m, FriendlyByteBuf b) {
            b.writeVarInt(m.list.size());
            for (VillageEntry e : m.list) {
                b.writeUtf(e.id);
                b.writeUtf(e.name);
                b.writeInt(e.x);
                b.writeInt(e.y);
                b.writeInt(e.z);
                b.writeVarInt(e.state);
            }
        }

        public static VillagesMsg decode(FriendlyByteBuf b) {
            VillagesMsg m = new VillagesMsg();
            int n = b.readVarInt();
            for (int i = 0; i < n; i++) {
                VillageEntry e = new VillageEntry();
                e.id = b.readUtf();
                e.name = b.readUtf();
                e.x = b.readInt();
                e.y = b.readInt();
                e.z = b.readInt();
                e.state = b.readVarInt();
                m.list.add(e);
            }
            return m;
        }

        public static void handle(VillagesMsg m, Supplier<NetworkEvent.Context> ctx) {
            ctx.get().enqueueWork(() ->
                    DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> com.example.villagewars.client.XaeroMap.apply(m)));
            ctx.get().setPacketHandled(true);
        }
    }
}

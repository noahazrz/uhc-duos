package me.uhc;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.TextureProperty;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfoUpdate;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Hace que cada jugador vea la skin real de su companero, y solo de el.
 * Unico punto que toca PacketEvents: solo se crea si el plugin esta instalado.
 */
final class Mates extends PacketListenerAbstract {

    private record Mate(UUID id, TextureProperty skin) {
    }

    private final UhcPlugin plugin;
    /** Quien mira -> su companero. Se lee desde los hilos de red. */
    private final Map<UUID, Mate> mates = new ConcurrentHashMap<>();

    Mates(UhcPlugin plugin) {
        this.plugin = plugin;
        PacketEvents.getAPI().getEventManager().registerListener(this);
    }

    @Override
    public void onPacketSend(PacketSendEvent event) {
        if (event.getPacketType() != PacketType.Play.Server.PLAYER_INFO_UPDATE) {
            return;
        }
        UUID viewer = event.getUser().getUUID();
        Mate mate = viewer == null ? null : mates.get(viewer);
        if (mate == null) {
            return;
        }
        WrapperPlayServerPlayerInfoUpdate packet = new WrapperPlayServerPlayerInfoUpdate(event);
        if (!packet.getActions().contains(WrapperPlayServerPlayerInfoUpdate.Action.ADD_PLAYER)) {
            return;
        }
        for (WrapperPlayServerPlayerInfoUpdate.PlayerInfo info : packet.getEntries()) {
            if (mate.id().equals(info.getProfileId())) {
                info.getGameProfile().setTextureProperties(List.of(mate.skin()));
                event.markForReEncode(true);
            }
        }
    }

    boolean shows(Player viewer, Player other) {
        Mate mate = mates.get(viewer.getUniqueId());
        return mate != null && mate.id().equals(other.getUniqueId());
    }

    void show(Player viewer, Player other, String value, String signature) {
        mates.put(viewer.getUniqueId(), new Mate(other.getUniqueId(),
                new TextureProperty("textures", value, signature)));
        // Ocultar y volver a mostrar reenvia la skin
        viewer.hidePlayer(plugin, other);
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (viewer.isOnline() && other.isOnline()) {
                viewer.showPlayer(plugin, other);
            }
        }, 5L);
    }

    void forget(UUID id) {
        mates.remove(id);
        mates.values().removeIf(m -> m.id().equals(id));
    }

    void clear() {
        mates.clear();
    }
}

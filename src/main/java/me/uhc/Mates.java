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
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Reescribe las skins al enviarlas: el companero se ve real y el resto de ocultos
 * con la skin falsa, tambien en el instante en que alguien se reconecta.
 * Unico punto que toca PacketEvents: solo se crea si el plugin esta instalado.
 */
final class Mates extends PacketListenerAbstract {

    private final UhcPlugin plugin;
    /** Quien mira -> skins reales que ve (companero y descubiertos). Se lee desde los hilos de red. */
    private final Map<UUID, Map<UUID, TextureProperty>> real = new ConcurrentHashMap<>();

    /** Jugadores que llevan la skin oculta. */
    private final Set<UUID> disguised = ConcurrentHashMap.newKeySet();
    private volatile TextureProperty fake;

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
        if (viewer == null) {
            return;
        }
        Map<UUID, TextureProperty> seen = real.getOrDefault(viewer, Map.of());
        WrapperPlayServerPlayerInfoUpdate packet = new WrapperPlayServerPlayerInfoUpdate(event);
        if (!packet.getActions().contains(WrapperPlayServerPlayerInfoUpdate.Action.ADD_PLAYER)) {
            return;
        }
        for (WrapperPlayServerPlayerInfoUpdate.PlayerInfo info : packet.getEntries()) {
            TextureProperty skin = seen.get(info.getProfileId());
            if (skin == null && disguised.contains(info.getProfileId())) {
                skin = fake;
            }
            if (skin != null) {
                info.getGameProfile().setTextureProperties(List.of(skin));
                event.markForReEncode(true);
            }
        }
    }

    void disguise(UUID id, String value, String signature) {
        fake = new TextureProperty("textures", value, signature);
        disguised.add(id);
    }

    /** Cada uno se ve a si mismo con su skin real; los demas le siguen viendo oculto. */
    void self(UUID id, String value, String signature) {
        real.computeIfAbsent(id, k -> new ConcurrentHashMap<>())
                .put(id, new TextureProperty("textures", value, signature));
    }

    boolean shows(Player viewer, Player other) {
        return real.getOrDefault(viewer.getUniqueId(), Map.of()).containsKey(other.getUniqueId());
    }

    void show(Player viewer, Player other, String value, String signature) {
        real.computeIfAbsent(viewer.getUniqueId(), k -> new ConcurrentHashMap<>())
                .put(other.getUniqueId(), new TextureProperty("textures", value, signature));
        // Ocultar y volver a mostrar reenvia la skin
        viewer.hidePlayer(plugin, other);
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (viewer.isOnline() && other.isOnline()) {
                viewer.showPlayer(plugin, other);
            }
        }, 5L);
    }

    void forget(UUID id) {
        disguised.remove(id);
        real.remove(id);
        real.values().forEach(seen -> seen.remove(id));
    }

    void clear() {
        disguised.clear();
        real.clear();
    }
}

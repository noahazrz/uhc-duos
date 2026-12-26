package me.uhc;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerWaypoint;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Decide a quien ve cada jugador en el locator bar filtrando los paquetes.
 * Solo se crea si PacketEvents esta instalado.
 */
final class Locator extends PacketListenerAbstract {

    /** Quien mira -> a quienes puede ver. Si no esta, ve a todos. */
    private final Map<UUID, Set<UUID>> allowed = new ConcurrentHashMap<>();
    /** Quien mira -> puntos que su cliente ha recibido. */
    private final Map<UUID, Set<UUID>> shown = new ConcurrentHashMap<>();

    Locator() {
        PacketEvents.getAPI().getEventManager().registerListener(this);
    }

    /** Cambia a quien ve un jugador (null = a todos). Devuelve true si ha cambiado. */
    boolean filter(UUID viewer, Set<UUID> only) {
        Set<UUID> before = only == null ? allowed.remove(viewer) : allowed.put(viewer, only);
        return only == null ? before != null : !only.equals(before);
    }

    @Override
    public void onPacketSend(PacketSendEvent event) {
        if (event.getPacketType() != PacketType.Play.Server.WAYPOINT) {
            return;
        }
        UUID viewer = event.getUser().getUUID();
        if (viewer == null) {
            return;
        }
        WrapperPlayServerWaypoint packet = new WrapperPlayServerWaypoint(event);
        UUID source = packet.getWaypoint().getIdentifier().getLeft();
        if (source == null) {
            return;
        }
        Set<UUID> seen = shown.computeIfAbsent(viewer, k -> ConcurrentHashMap.newKeySet());
        switch (packet.getOperation()) {
            case TRACK -> {
                Set<UUID> only = allowed.get(viewer);
                if (only == null || only.contains(source)) {
                    seen.add(source);
                } else {
                    seen.remove(source);
                    event.setCancelled(true);
                }
            }
            // Actualizar un punto que el cliente no tiene le daria un error
            case UPDATE -> {
                if (!seen.contains(source)) {
                    event.setCancelled(true);
                }
            }
            case UNTRACK -> seen.remove(source);
        }
    }
}

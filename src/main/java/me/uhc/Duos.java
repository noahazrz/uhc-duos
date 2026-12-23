package me.uhc;

import com.destroystokyo.paper.profile.ProfileProperty;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.event.player.AsyncChatEvent;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickCallback;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.Team;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Duos que se forman dentro de la partida, con skins y nombres ocultos. */
final class Duos implements Listener {

    private static final String HIDDEN_TEAM = "duo_libres";
    private static final long RESERVATION_MILLIS = 60_000;
    private static final NamedTextColor[] COLORS = {NamedTextColor.RED, NamedTextColor.BLUE,
            NamedTextColor.GREEN, NamedTextColor.YELLOW, NamedTextColor.AQUA, NamedTextColor.LIGHT_PURPLE,
            NamedTextColor.GOLD, NamedTextColor.DARK_PURPLE};

    /** Ventana abierta: quien la tiene, con quien y hasta cuando. */
    private record Reservation(UUID chooser, UUID partner, long expires, long id) {
    }

    private final UhcPlugin plugin;
    private final UhcGame game;
    private final Random random = new Random();
    private final Map<UUID, Reservation> reservations = new HashMap<>();
    /** Skin que llevaba cada participante antes de ocultarla. */
    private final Map<UUID, ProfileProperty> originals = new HashMap<>();
    private final Set<UUID> disguised = new HashSet<>();
    private Skins skins;
    private Mates mates;
    private long nextReservation;

    Duos(UhcPlugin plugin, UhcGame game) {
        this.plugin = plugin;
        this.game = game;
    }

    // ------------------------------------------------------------------ partida

    /**
     * Borra lo anterior y cambia las skins ANTES del teleport, porque SkinsRestorer
     * recarga al jugador y despues parece un clear con tp. Termina cuando ya esta hecho.
     */
    CompletableFuture<Void> hideSkins() {
        reset();
        return loadSkins();
    }

    /** Carga la skin oculta y se la pone a los vivos. Tambien al recuperar una partida. */
    CompletableFuture<Void> loadSkins() {
        CompletableFuture<Void> done = new CompletableFuture<>();
        if (!plugin.getConfig().getBoolean("ocultar-skins", true)) {
            done.complete(null);
            return done;
        }
        if (!Bukkit.getPluginManager().isPluginEnabled("SkinsRestorer")) {
            Bukkit.broadcast(Component.text("[UHC] Falta SkinsRestorer: las skins no se ocultan.",
                    NamedTextColor.RED));
            done.complete(null);
            return done;
        }
        if (skins == null) {
            skins = new Skins(plugin);
        }
        if (mates == null) {
            if (Bukkit.getPluginManager().isPluginEnabled("packetevents")) {
                mates = new Mates(plugin);
            } else {
                Bukkit.broadcast(Component.text("[UHC] Falta PacketEvents: no veras la skin de tu companero.",
                        NamedTextColor.RED));
            }
        }
        skins.load(plugin.getConfig().getString("skin-oculta", "Mynxed"), ok -> {
            if (!ok) {
                Bukkit.broadcast(Component.text("[UHC] No se pudo cargar la skin oculta, mira la consola.",
                        NamedTextColor.RED));
                done.complete(null);
                return;
            }
            try {
                Bukkit.getOnlinePlayers().forEach(this::hideSkin);
            } finally {
                // Margen para que termine la recarga antes del teleport
                Bukkit.getScheduler().runTaskLater(plugin, () -> done.complete(null), 40L);
            }
        });
        return done;
    }

    /** Al empezar: se ocultan los nombres (las skins ya estan puestas). */
    void start() {
        for (UUID id : game.participantIds()) {
            Player player = Bukkit.getPlayer(id);
            if (player != null) {
                hideName(player);
            }
        }
    }

    private void hideSkin(Player player) {
        if (skins == null || game.phase() == UhcGame.Phase.PARADO || !game.alive(player.getUniqueId())
                || !plugin.getConfig().getBoolean("ocultar-skins", true)) {
            return;
        }
        remember(player);
        disguised.add(player.getUniqueId());
        if (mates != null && skins.hidden() != null) {
            mates.disguise(player.getUniqueId(), skins.hidden().getValue(), skins.hidden().getSignature());
        }
        skins.hide(player);
    }

    /** Borra equipos y devuelve skins y nombres. */
    void reset() {
        reservations.clear();
        if (mates != null) {
            mates.clear();
        }
        for (Player player : Bukkit.getOnlinePlayers()) {
            reveal(player);
            player.removePotionEffect(PotionEffectType.GLOWING);
        }
        originals.clear();
        disguised.clear();
        for (Team team : List.copyOf(board().getTeams())) {
            if (team.getName().startsWith("duo_")) {
                team.unregister();
            }
        }
    }

    /** Para quien entra a mitad de partida: oculta nombre y skin. */
    void conceal(Player player) {
        hideName(player);
        // Con PacketEvents la skin ya sale oculta desde el primer paquete
        if (mates != null && disguised.contains(player.getUniqueId())) {
            return;
        }
        // Si no, con retraso: SkinsRestorer pone la skin propia al entrar
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (player.isOnline()) {
                hideSkin(player);
            }
        }, 40L);
    }

    /** Oculta el nombre sobre la cabeza y en el tabulador. */
    private void hideName(Player player) {
        Team team = board().getEntryTeam(player.getName());
        if (team == null || !team.getName().startsWith("duo_")) {
            hiddenTeam().addEntry(player.getName());
        }
        player.playerListName(Component.text("??????", NamedTextColor.GRAY)
                .decorate(TextDecoration.OBFUSCATED));
    }

    /** Devuelve la skin y el nombre reales (al morir o al acabar). */
    void reveal(Player player) {
        if (mates != null) {
            mates.forget(player.getUniqueId());
        }
        if (disguised.remove(player.getUniqueId()) && skins != null) {
            ProfileProperty original = originals.get(player.getUniqueId());
            skins.restore(player, original == null ? null : original.getValue(),
                    original == null ? null : original.getSignature());
        }
        player.playerListName(null);
        Team team = board().getEntryTeam(player.getName());
        if (team != null && team.getName().equals(HIDDEN_TEAM)) {
            team.removeEntry(player.getName());
        }
    }

    private void remember(Player player) {
        if (originals.containsKey(player.getUniqueId())) {
            return;
        }
        ProfileProperty own = player.getPlayerProfile().getProperties().stream()
                .filter(p -> p.getName().equals("textures"))
                // La skin oculta no cuenta como propia
                .filter(p -> skins.hidden() == null || !p.getValue().equals(skins.hidden().getValue()))
                .findFirst()
                .orElseGet(skins::steve);
        if (own != null) {
            originals.put(player.getUniqueId(), own);
        }
    }

    // ------------------------------------------------------------------ cada segundo

    /** Muestra la distancia al jugador libre mas cercano y aplica el brillo. */
    void tick() {
        showMates();
        long now = System.currentTimeMillis();
        reservations.values().removeIf(r -> r.expires() < now);
        double detect = plugin.getConfig().getDouble("duo-distancia-aviso", 150);
        double glow = plugin.getConfig().getDouble("duo-distancia-brillo", 50);
        List<Player> free = Bukkit.getOnlinePlayers().stream()
                .filter(p -> game.free(p.getUniqueId()))
                .map(p -> (Player) p)
                .toList();
        for (Player player : free) {
            double nearest = Double.MAX_VALUE;
            for (Player other : free) {
                if (!other.equals(player) && other.getWorld().equals(player.getWorld())) {
                    nearest = Math.min(nearest, other.getLocation().distance(player.getLocation()));
                }
            }
            if (nearest <= detect) {
                player.sendActionBar(Component.text("Jugador sin equipo a " + Math.round(nearest)
                        + " bloques", NamedTextColor.AQUA));
            }
            if (nearest <= glow) {
                player.addPotionEffect(new PotionEffect(PotionEffectType.GLOWING, 40, 0, false, false));
            }
        }
    }

    /** Cada jugador con equipo ve la skin real de su companero. */
    private void showMates() {
        if (mates == null) {
            return;
        }
        for (Player viewer : Bukkit.getOnlinePlayers()) {
            String team = game.teamOf(viewer.getUniqueId());
            if (team == null || !team.startsWith("team:")) {
                continue;
            }
            for (Player other : Bukkit.getOnlinePlayers()) {
                ProfileProperty skin = originals.get(other.getUniqueId());
                if (!other.equals(viewer) && skin != null && disguised.contains(other.getUniqueId())
                        && team.equals(game.teamOf(other.getUniqueId())) && !mates.shows(viewer, other)) {
                    mates.show(viewer, other, skin.getValue(), skin.getSignature());
                }
            }
        }
    }

    private void announceMate(UUID id, UUID mate) {
        Player player = Bukkit.getPlayer(id);
        if (player == null) {
            return;
        }
        Component text = Component.text("Te ha tocado " + Bukkit.getOfflinePlayer(mate).getName()
                + " de companero", NamedTextColor.GREEN);
        player.sendMessage(Component.text("[UHC] ", NamedTextColor.GOLD).append(text));
        player.showTitle(Title.title(Component.text("Tu duo", NamedTextColor.GOLD), text));
        player.playSound(player, Sound.UI_TOAST_CHALLENGE_COMPLETE, 1f, 1f);
    }

    // ------------------------------------------------------------------ formar duo

    @EventHandler
    public void onClick(PlayerInteractEntityEvent event) {
        if (event.getHand() != EquipmentSlot.HAND || !(event.getRightClicked() instanceof Player other)) {
            return;
        }
        Player player = event.getPlayer();
        if (!game.free(player.getUniqueId()) || !game.free(other.getUniqueId())) {
            return;
        }
        event.setCancelled(true);
        // El primer clic manda: mientras tenga la ventana, el otro no puede abrir otra
        if (reserved(player.getUniqueId()) || reserved(other.getUniqueId())) {
            return;
        }
        Reservation reservation = new Reservation(player.getUniqueId(), other.getUniqueId(),
                System.currentTimeMillis() + RESERVATION_MILLIS, ++nextReservation);
        reservations.put(player.getUniqueId(), reservation);
        other.sendMessage(Component.text("[UHC] Te han encontrado. Tu duo esta eligiendo el nombre del equipo.",
                NamedTextColor.AQUA));
        player.showDialog(dialog(reservation));
    }

    private boolean reserved(UUID id) {
        long now = System.currentTimeMillis();
        return reservations.values().stream()
                .anyMatch(r -> r.expires() >= now && (r.chooser().equals(id) || r.partner().equals(id)));
    }

    private Dialog dialog(Reservation reservation) {
        ClickCallback.Options once = ClickCallback.Options.builder()
                .uses(1)
                .lifetime(Duration.ofMillis(RESERVATION_MILLIS))
                .build();
        ActionButton accept = ActionButton.create(Component.text("Crear equipo", NamedTextColor.GREEN), null, 150,
                DialogAction.customClick((response, audience) -> {
                    String name = response.getText("nombre");
                    Bukkit.getScheduler().runTask(plugin, () -> accept(reservation, name));
                }, once));
        ActionButton cancel = ActionButton.create(Component.text("Cancelar", NamedTextColor.RED), null, 150,
                DialogAction.customClick((response, audience) -> Bukkit.getScheduler().runTask(plugin,
                        () -> reservations.remove(reservation.chooser(), reservation)), once));
        return Dialog.create(builder -> builder.empty()
                .base(DialogBase.builder(Component.text("Has encontrado a tu duo"))
                        .canCloseWithEscape(false)
                        .inputs(List.of(DialogInput.text("nombre", Component.text("Nombre del equipo"))
                                .maxLength(24)
                                .build()))
                        .build())
                .type(DialogType.confirmation(accept, cancel)));
    }

    private void accept(Reservation reservation, String raw) {
        if (!reservations.remove(reservation.chooser(), reservation)) {
            return;
        }
        Player chooser = Bukkit.getPlayer(reservation.chooser());
        if (chooser == null || !game.free(reservation.chooser()) || !game.free(reservation.partner())) {
            return;
        }
        String name = raw == null ? "" : raw.replace("§", "").trim();
        if (name.isEmpty()) {
            chooser.sendMessage(Component.text("[UHC] El nombre no puede estar vacio. Vuelve a hacer clic.",
                    NamedTextColor.RED));
            return;
        }
        boolean taken = board().getTeams().stream().anyMatch(t -> t.getName().startsWith("duo_")
                && !t.getName().equals(HIDDEN_TEAM)
                && net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()
                .serialize(t.displayName()).equalsIgnoreCase(name));
        if (taken) {
            chooser.sendMessage(Component.text("[UHC] Ese nombre ya esta cogido. Vuelve a hacer clic.",
                    NamedTextColor.RED));
            return;
        }
        form(reservation.chooser(), reservation.partner(), name);
    }

    private void form(UUID first, UUID second, String name) {
        int number = 1;
        while (board().getTeam("duo_" + number) != null) {
            number++;
        }
        Team team = board().registerNewTeam("duo_" + number);
        team.displayName(Component.text(name));
        team.color(COLORS[(number - 1) % COLORS.length]);
        team.setAllowFriendlyFire(false);
        // Solo tu companero ve tu nombre sobre la cabeza (FOR_OTHER_TEAMS = oculto a los otros equipos)
        team.setOption(Team.Option.NAME_TAG_VISIBILITY, Team.OptionStatus.FOR_OTHER_TEAMS);
        for (UUID id : List.of(first, second)) {
            String playerName = Bukkit.getOfflinePlayer(id).getName();
            if (playerName != null) {
                team.addEntry(playerName);
            }
            game.assign(id, "team:" + team.getName());
            Player player = Bukkit.getPlayer(id);
            if (player != null) {
                player.removePotionEffect(PotionEffectType.GLOWING);
                player.sendMessage(Component.text("[UHC] Ya formas parte del equipo " + name + ".",
                        NamedTextColor.GREEN));
            }
        }
        announceMate(first, second);
        announceMate(second, first);
        Bukkit.broadcast(Component.text("[UHC] Se ha formado el equipo " + name + ".", NamedTextColor.GOLD));
        game.teamsChanged();
    }

    /** Empareja al azar a quien siga sin equipo. */
    void pairRemaining() {
        reservations.clear();
        List<UUID> free = new ArrayList<>(game.participantIds().stream().filter(game::free).toList());
        Collections.shuffle(free, random);
        for (int i = 0; i + 1 < free.size(); i += 2) {
            form(free.get(i), free.get(i + 1), "Duo " + (i / 2 + 1) + " al azar");
        }
        if (free.size() % 2 == 1) {
            Bukkit.broadcast(Component.text("[UHC] Somos impares: un jugador sigue solo.", NamedTextColor.YELLOW));
        }
    }

    // ------------------------------------------------------------------ chat

    @EventHandler
    public void onChat(AsyncChatEvent event) {
        if (!game.alive(event.getPlayer().getUniqueId()) || !game.running()) {
            return;
        }
        event.renderer((source, sourceName, message, viewer) -> Component.text("<")
                .append(Component.text("??????").decorate(TextDecoration.OBFUSCATED))
                .append(Component.text("> "))
                .append(message));
    }

    private static Scoreboard board() {
        return Bukkit.getScoreboardManager().getMainScoreboard();
    }

    private Team hiddenTeam() {
        Team team = board().getTeam(HIDDEN_TEAM);
        if (team == null) {
            team = board().registerNewTeam(HIDDEN_TEAM);
            team.setOption(Team.Option.NAME_TAG_VISIBILITY, Team.OptionStatus.NEVER);
        }
        return team;
    }
}

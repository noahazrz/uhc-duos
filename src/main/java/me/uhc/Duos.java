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
import net.kyori.adventure.text.ComponentLike;
import net.kyori.adventure.text.TranslatableComponent;
import net.kyori.adventure.text.event.ClickCallback;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.entity.Display;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerAdvancementDoneEvent;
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
import java.util.concurrent.ConcurrentHashMap;

/** Duos que se forman dentro de la partida, con skins y nombres ocultos. */
final class Duos implements Listener {

    static final String HIDDEN_TEAM = "duo_libres";
    private static final long RESERVATION_MILLIS = 60_000;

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
    /** Quien mira -> jugadores de otros equipos que ha descubierto. */
    private final Map<UUID, Set<UUID>> found = new ConcurrentHashMap<>();
    /** Nombre real (con el color de su equipo) para quien lo ha descubierto. */
    private final Map<UUID, Component> labels = new ConcurrentHashMap<>();
    /** Nombre flotante de cada descubierto; solo lo ven quienes lo descubrieron. */
    private final Map<UUID, TextDisplay> tags = new HashMap<>();

    Duos(UhcPlugin plugin, UhcGame game) {
        this.plugin = plugin;
        this.game = game;
        Bukkit.getScheduler().runTaskTimer(plugin, this::moveTags, 1L, 1L);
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
        if (mates == null) {
            if (Bukkit.getPluginManager().isPluginEnabled("packetevents")) {
                mates = new Mates(plugin, this::nameFor);
            } else {
                Bukkit.broadcast(Component.text("[UHC] Falta PacketEvents: no veras la skin de tu companero"
                        + " ni los nombres descubiertos en el tabulador.", NamedTextColor.RED));
            }
        }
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
            // Antes de hide(): el paquete con el que se recarga a si mismo ya lleva su skin
            ProfileProperty own = originals.get(player.getUniqueId());
            if (own != null) {
                mates.self(player.getUniqueId(), own.getValue(), own.getSignature());
            }
        }
        skins.hide(player);
    }

    /** Borra equipos y devuelve skins y nombres. */
    void reset() {
        reservations.clear();
        found.clear();
        labels.clear();
        tags.values().forEach(TextDisplay::remove);
        tags.clear();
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

    /** Nombre censurado en el tabulador, del color del equipo si ya tiene. */
    void tabName(Player player) {
        if (!game.running() || !game.alive(player.getUniqueId())) {
            return;
        }
        Team team = board().getEntryTeam(player.getName());
        boolean duo = team != null && !team.getName().equals(HIDDEN_TEAM);
        TextColor color = duo ? TeamCommand.colorOf(team) : NamedTextColor.GRAY;
        // Con equipo: "[Equipo]" en negrita y el nick sin ella, los dos del color del equipo
        labels.put(player.getUniqueId(), duo
                ? Component.empty()
                        .append(Component.text("[" + TeamCommand.nameOf(team) + "] ", color, TextDecoration.BOLD))
                        .append(Component.text(player.getName(), color))
                : Component.text(player.getName(), color));
        player.playerListName(Component.text("??????", color).decorate(TextDecoration.OBFUSCATED));
    }

    /** El nombre que ve viewer si target es el mismo, su companero o lo ha descubierto; si no, null. */
    private Component nameFor(UUID viewer, UUID target) {
        Set<UUID> known = found.get(viewer);
        return viewer.equals(target) || game.mates(viewer, target) || known != null && known.contains(target) ? labels.get(target) : null;
    }

    /** Oculta el nombre sobre la cabeza y en el tabulador. */
    private void hideName(Player player) {
        Team team = board().getEntryTeam(player.getName());
        if (team == null || !team.getName().startsWith("duo_")) {
            hiddenTeam().addEntry(player.getName());
        }
        tabName(player);
    }

    /** Devuelve la skin y el nombre reales (al morir o al acabar). */
    void reveal(Player player) {
        found.values().forEach(set -> set.remove(player.getUniqueId()));
        TextDisplay tag = tags.remove(player.getUniqueId());
        if (tag != null) {
            tag.remove();
        }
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
        showFoundSkins();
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

    // ------------------------------------------------------------------ descubrir

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onHit(EntityDamageByEntityEvent event) {
        if (!game.running() || !(event.getEntity() instanceof Player victim)) {
            return;
        }
        Player attacker = null;
        if (event.getDamager() instanceof Player p) {
            attacker = p;
        } else if (event.getDamager() instanceof Projectile projectile
                && projectile.getShooter() instanceof Player p) {
            attacker = p;
        }
        if (attacker == null || attacker.equals(victim)) {
            return;
        }
        String team = game.teamOf(attacker.getUniqueId());
        String other = game.teamOf(victim.getUniqueId());
        if (team == null || other == null || team.equals(other)) {
            return;
        }
        for (UUID id : game.participantIds()) {
            if (team.equals(game.teamOf(id))
                    && found.computeIfAbsent(id, k -> ConcurrentHashMap.newKeySet()).add(victim.getUniqueId())) {
                Player member = Bukkit.getPlayer(id);
                if (member != null) {
                    member.sendMessage(Component.text("[UHC] ¡Has descubierto a " + victim.getName() + "!",
                            NamedTextColor.GOLD));
                    member.playSound(member, Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 1f, 1f);
                    if (mates != null) {
                        mates.refresh(member, victim);
                    }
                }
            }
        }
        showFoundSkins();
    }

    private void showFoundSkins() {
        if (mates == null) {
            return;
        }
        found.forEach((viewerId, targets) -> {
            Player viewer = Bukkit.getPlayer(viewerId);
            if (viewer == null || !game.alive(viewerId)) {
                return;
            }
            for (UUID id : targets) {
                Player target = Bukkit.getPlayer(id);
                ProfileProperty skin = originals.get(id);
                if (target != null && skin != null && disguised.contains(id) && !mates.shows(viewer, target)) {
                    mates.show(viewer, target, skin.getValue(), skin.getSignature());
                }
            }
        });
    }

    /** Cada tick: el nombre sigue a su jugador. */
    private void moveTags() {
        found.forEach((viewerId, targets) -> {
            Player viewer = Bukkit.getPlayer(viewerId);
            for (UUID id : targets) {
                Player target = Bukkit.getPlayer(id);
                TextDisplay tag = tags.get(id);
                if (target == null || target.isDead()) {
                    if (tag != null) {
                        tag.remove();
                    }
                    continue;
                }
                Component label = labels.getOrDefault(id, Component.text(target.getName(), NamedTextColor.WHITE));
                Location above = target.getLocation().add(0, target.getHeight() + 0.3, 0);
                above.setYaw(0);
                above.setPitch(0);
                if (tag == null || !tag.isValid() || !tag.getWorld().equals(above.getWorld())) {
                    if (tag != null) {
                        tag.remove();
                    }
                    tag = above.getWorld().spawn(above, TextDisplay.class, display -> {
                        display.text(label);
                        display.setBillboard(Display.Billboard.CENTER);
                        display.setVisibleByDefault(false);
                        display.setPersistent(false);
                        display.setTeleportDuration(1);
                    });
                    tags.put(id, tag);
                } else {
                    tag.teleport(above);
                    if (!label.equals(tag.text())) {
                        tag.text(label);
                    }
                }
                // Agachado o invisible no se le delata
                tag.setViewRange(target.isSneaking() || target.isInvisible() ? 0f : 1f);
                if (viewer != null) {
                    viewer.showEntity(plugin, tag);
                }
            }
        });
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
        TeamCommand.paint(team, TeamCommand.randomFree(random));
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
                tabName(player);
                player.removePotionEffect(PotionEffectType.GLOWING);
                player.sendMessage(Component.text("[UHC] Ya formas parte del equipo " + name + ".",
                        NamedTextColor.GREEN));
                player.sendMessage(Component.text("[UHC] Podeis cambiar el nombre del equipo UNA vez con"
                        + " /team nombre <nombre>.", NamedTextColor.YELLOW));
                if (game.colors().canChange(team)) {
                    player.sendMessage(Component.text("[UHC] Puedes cambiar el color de tu equipo con"
                            + " /team color <nombre o #RRGGBB> (pulsa Tab para ver los nombres).",
                            NamedTextColor.YELLOW));
                }
            }
        }
        // Reenviar el tabulador ahora que los dos constan como equipo
        for (UUID id : List.of(first, second)) {
            Player player = Bukkit.getPlayer(id);
            if (player != null) {
                tabName(player);
            }
        }
        announceMate(first, second);
        announceMate(second, first);
        Bukkit.broadcast(Component.text("[UHC] ¡Se ha creado un equipo!", NamedTextColor.GOLD));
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
        event.renderer((source, sourceName, message, viewer) -> {
            Component name = viewer instanceof Player player
                    ? nameFor(player.getUniqueId(), source.getUniqueId()) : null;
            return Component.text("<")
                    .append(name != null ? name : Component.text("??????").decorate(TextDecoration.OBFUSCATED))
                    .append(Component.text("> "))
                    .append(message);
        });
    }

    // ------------------------------------------------------------------ logros

    /** El aviso de logro sale con el nombre censurado. */
    @EventHandler
    public void onAdvancement(PlayerAdvancementDoneEvent event) {
        if (!game.alive(event.getPlayer().getUniqueId()) || !game.running()) {
            return;
        }
        if (event.message() instanceof TranslatableComponent text && !text.arguments().isEmpty()) {
            // El primer argumento del mensaje es el nombre del jugador
            List<ComponentLike> args = new ArrayList<>(text.arguments());
            args.set(0, Component.text("??????").decorate(TextDecoration.OBFUSCATED));
            Component censored = text.arguments(args);
            UUID id = event.getPlayer().getUniqueId();
            event.message(null);
            Bukkit.getOnlinePlayers().forEach(p -> {
                Component name = nameFor(p.getUniqueId(), id);
                if (name == null) {
                    p.sendMessage(censored);
                    return;
                }
                List<ComponentLike> known = new ArrayList<>(text.arguments());
                known.set(0, name);
                p.sendMessage(text.arguments(known));
            });
            Bukkit.getConsoleSender().sendMessage(censored);
        }
    }

    // ------------------------------------------------------------------ muertes

    /** Aviso de muerte: solo quien le habia descubierto ve quien es. */
    void deathMessage(PlayerDeathEvent event) {
        UUID id = event.getEntity().getUniqueId();
        Component censored = Component.text("Ha muerto un jugador.", NamedTextColor.RED);
        event.deathMessage(null);
        Bukkit.getOnlinePlayers().forEach(p -> {
            Component name = nameFor(p.getUniqueId(), id);
            p.sendMessage(name == null ? censored : Component.text("Ha muerto ", NamedTextColor.RED)
                    .append(name)
                    .append(Component.text(".", NamedTextColor.RED)));
        });
        Bukkit.getConsoleSender().sendMessage(censored);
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

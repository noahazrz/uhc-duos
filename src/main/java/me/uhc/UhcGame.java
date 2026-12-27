package me.uhc;

import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Difficulty;
import org.bukkit.GameMode;
import org.bukkit.GameRules;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.WorldBorder;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.block.Block;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerPortalEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.potion.PotionEffect;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

final class UhcGame implements Listener {

    enum Phase { PARADO, PREPARANDO, JUGANDO, REDUCIENDO, FINAL, DEATHMATCH }

    private final UhcPlugin plugin;
    private final Random random = new Random();
    private final BossBar bar = BossBar.bossBar(Component.text("UHC"), 1f,
            BossBar.Color.GREEN, BossBar.Overlay.PROGRESS);

    /** Jugador -> clave de su equipo, fijada al empezar la partida. */
    private final Map<UUID, String> participants = new java.util.concurrent.ConcurrentHashMap<>();
    private final Set<UUID> dead = new HashSet<>();
    /** Teleports pendientes de quien se desconecto durante el reparto. */
    private final Map<UUID, Location> pending = new HashMap<>();

    private Phase phase = Phase.PARADO;
    private boolean paused;
    private long remaining;
    private long total;
    private long protectedUntil;
    /** Segundos que quedan con el PvP desactivado (solo corre si no hay pausa). */
    private long pvpRemaining;
    private int match;
    private int saveCounter;
    private boolean winnerAnnounced;
    /** Teleports de deathmatch para quien estaba desconectado. */
    private final Map<UUID, Location> pendingDm = new HashMap<>();
    private boolean preparingDm;
    /** Limites de altura actuales de la deathmatch. */
    private double low;
    private double high;
    /** Segundos jugados, sin contar pausas. */
    private long elapsed;
    private boolean pairedAtRandom;
    private final Duos duos;
    private final TeamCommand colors;
    /** Modificador que apaga el locator bar de un jugador. */
    private final NamespacedKey noLocator;
    /** Filtro de quien ve a quien; null sin PacketEvents. */
    private final Locator locator;
    /** Jugadores a los que se les esta recargando el locator bar. */
    private final Set<UUID> reloading = new HashSet<>();

    UhcGame(UhcPlugin plugin) {
        this.plugin = plugin;
        this.noLocator = new NamespacedKey(plugin, "sin_locator");
        this.locator = Bukkit.getPluginManager().isPluginEnabled("packetevents") ? new Locator() : null;
        this.duos = new Duos(plugin, this);
        this.colors = new TeamCommand(plugin, this);
    }

    // ------------------------------------------------------------------ duos

    Duos duos() {
        return duos;
    }

    TeamCommand colors() {
        return colors;
    }

    Set<UUID> participantIds() {
        return Set.copyOf(participants.keySet());
    }

    /** Participante vivo que todavia no tiene equipo. */
    boolean free(UUID id) {
        return running() && alive(id) && participants.get(id).startsWith("solo:");
    }

    /** Equipo de un participante vivo, o null. */
    String teamOf(UUID id) {
        return alive(id) ? participants.get(id) : null;
    }

    /** Dos jugadores distintos del mismo duo, aunque alguno haya muerto. */
    boolean mates(UUID first, UUID second) {
        String team = participants.get(first);
        return !first.equals(second) && team != null && team.startsWith("team:")
                && team.equals(participants.get(second));
    }

    void assign(UUID id, String team) {
        participants.put(id, team);
    }

    void teamsChanged() {
        updateLocator();
        checkWinner();
        save();
    }

    /** Cuenta el tiempo jugado y empareja al azar cuando toca. */
    private void advanceClock() {
        elapsed++;
        if (!pairedAtRandom && elapsed >= seconds("emparejar-al-azar", 6300)) {
            pairedAtRandom = true;
            broadcast("Se acabo el tiempo para encontrar duo.", NamedTextColor.GOLD);
            duos.pairRemaining();
        }
    }

    // ------------------------------------------------------------------ estado

    Phase phase() {
        return phase;
    }

    boolean paused() {
        return paused;
    }

    long remaining() {
        return remaining;
    }

    boolean running() {
        return phase == Phase.JUGANDO || phase == Phase.REDUCIENDO || phase == Phase.FINAL
                || phase == Phase.DEATHMATCH;
    }

    World world() {
        String name = plugin.getConfig().getString("mundo", "");
        World world = name == null || name.isEmpty() ? null : Bukkit.getWorld(name);
        return world != null ? world : Bukkit.getWorlds().get(0);
    }

    private long seconds(String key, long fallback) {
        long value = Times.parse(plugin.getConfig().getString(key));
        return value >= 0 ? value : fallback;
    }

    private double area() {
        return Math.max(50, plugin.getConfig().getDouble("area", 5000));
    }

    private double finalSize() {
        return Math.max(1, plugin.getConfig().getDouble("borde-final", 100));
    }

    // ------------------------------------------------------------------ inicio

    /** Devuelve un mensaje de error, o null si ha empezado. */
    String start() {
        if (phase != Phase.PARADO) {
            return "Ya hay una partida. Usa /uhc stop primero.";
        }
        // En duos todos empiezan solos; los equipos se forman dentro de la partida
        Map<String, List<Player>> teams = new LinkedHashMap<>();
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (player.getGameMode() != GameMode.SPECTATOR) {
                teams.put("solo:" + player.getUniqueId(), new ArrayList<>(List.of(player)));
            }
        }
        if (teams.isEmpty()) {
            return "No hay jugadores para empezar.";
        }

        phase = Phase.PREPARANDO;
        paused = false;
        winnerAnnounced = false;
        participants.clear();
        dead.clear();
        pending.clear();
        pendingDm.clear();
        preparingDm = false;
        teams.forEach((key, members) -> members.forEach(p -> participants.put(p.getUniqueId(), key)));

        World world = world();
        double area = area();
        double centerX = plugin.getConfig().getDouble("centro-x");
        double centerZ = plugin.getConfig().getDouble("centro-z");
        setupBorder(world, area);

        double half = Math.max(1, area / 2 - Math.max(0, plugin.getConfig().getDouble("margen", 100)));
        List<Spread.Point> points = Spread.generate(teams.size(), half, random);
        Collections.shuffle(points, random);
        if (points.size() > 1) {
            broadcast("Separacion minima entre jugadores: " + Math.round(Spread.minDistance(points)) + " bloques.",
                    NamedTextColor.GRAY);
        }
        broadcast("Buscando sitios seguros y generando terreno...", NamedTextColor.YELLOW);

        int thisMatch = ++match;
        List<List<Player>> groups = new ArrayList<>(teams.values());
        List<CompletableFuture<Location>> futures = new ArrayList<>();
        for (Spread.Point point : points) {
            int x = (int) Math.floor(centerX + point.x());
            int z = (int) Math.floor(centerZ + point.z());
            futures.add(findSafe(world, x, z, 8, centerX, centerZ, area / 2 - 2));
        }

        // Se limpia ya, no al teletransportar: asi se conserva lo que se de despues de /uhc start
        teams.values().forEach(members -> members.forEach(this::prepare));

        // El reparto espera tambien a que las skins esten cambiadas
        CompletableFuture<Void> skins = duos.hideSkins();
        CompletableFuture.allOf(skins, CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)))
                .whenComplete((ignored, error) ->
                Bukkit.getScheduler().runTask(plugin, () -> {
                    if (thisMatch != match || phase != Phase.PREPARANDO) {
                        return;
                    }
                    if (error != null) {
                        plugin.getLogger().severe("Fallo al preparar el reparto: " + error);
                        broadcast("Error al generar el terreno, mira la consola.", NamedTextColor.RED);
                        stop();
                        return;
                    }
                    begin(groups, futures.stream().map(CompletableFuture::join).toList());
                }));
        return null;
    }

    private void begin(List<List<Player>> groups, List<Location> locations) {
        applyRules();
        World world = world();
        world.setTime(0);
        world.setStorm(false);

        for (int i = 0; i < groups.size(); i++) {
            Location location = locations.get(i);
            for (Player player : groups.get(i)) {
                if (player.isOnline()) {
                    refresh(player);
                    player.teleportAsync(location);
                } else {
                    pending.put(player.getUniqueId(), location);
                }
            }
        }

        phase = Phase.JUGANDO;
        elapsed = 0;
        pairedAtRandom = false;
        duos.start();
        total = seconds("tiempo-antes-de-reducir", 7200);
        remaining = total;
        protectedUntil = System.currentTimeMillis() + seconds("proteccion-inicial", 30) * 1000;
        pvpRemaining = seconds("pvp-desactivado", 0);
        if (pvpRemaining > 0) {
            broadcast("El PvP estara desactivado durante " + Times.format(pvpRemaining) + ".", NamedTextColor.YELLOW);
        }
        Bukkit.getOnlinePlayers().forEach(p -> p.showBossBar(bar));
        Title title = Title.title(Component.text("UHC", NamedTextColor.GOLD),
                Component.text("Que empiece la partida", NamedTextColor.WHITE));
        Bukkit.getOnlinePlayers().forEach(p -> p.showTitle(title));
        updateLocator();
        updateBar();
        save();
    }

    private void prepare(Player player) {
        if (plugin.getConfig().getBoolean("limpiar-inventario", true)) {
            player.getInventory().clear();
            player.setItemOnCursor(null);
            player.setLevel(0);
            player.setExp(0f);
        }
        for (PotionEffect effect : player.getActivePotionEffects()) {
            player.removePotionEffect(effect.getType());
        }
        player.setGameMode(GameMode.SURVIVAL);
        refresh(player);
    }

    /** Vida y comida al maximo sin tocar inventario ni efectos. */
    private void refresh(Player player) {
        AttributeInstance maxHealth = player.getAttribute(Attribute.MAX_HEALTH);
        player.setHealth(maxHealth != null ? maxHealth.getValue() : 20.0);
        player.setFoodLevel(20);
        player.setSaturation(5f);
        player.setFireTicks(0);
        player.setFallDistance(0f);
    }

    /** Busca suelo firme cerca de (x, z) probando posiciones en espiral. */
    private CompletableFuture<Location> findSafe(World world, int x, int z, double step,
                                                 double centerX, double centerZ, double limit) {
        return findSafe(world, x, z, step, centerX, centerZ, Math.max(0, limit), 0);
    }

    private CompletableFuture<Location> findSafe(World world, int x, int z, double step,
                                                 double centerX, double centerZ, double limit, int attempt) {
        // Angulo aureo: puntos cada vez mas alejados del original
        double radius = attempt * step;
        double angle = attempt * 2.39996;
        int tx = (int) Math.floor(clamp(x + Math.cos(angle) * radius, centerX, limit));
        int tz = (int) Math.floor(clamp(z + Math.sin(angle) * radius, centerZ, limit));

        return world.getChunkAtAsync(tx >> 4, tz >> 4).thenCompose(chunk -> {
            Block ground = world.getHighestBlockAt(tx, tz, HeightMap.MOTION_BLOCKING_NO_LEAVES);
            Location above = new Location(world, tx + 0.5, ground.getY() + 1, tz + 0.5);
            Material type = ground.getType();
            boolean safe = type.isSolid() && type != Material.MAGMA_BLOCK && type != Material.CACTUS
                    && ground.getRelative(0, 1, 0).isPassable() && !ground.getRelative(0, 1, 0).isLiquid()
                    && ground.getRelative(0, 2, 0).isPassable();
            if (safe) {
                return CompletableFuture.completedFuture(above);
            }
            if (attempt < 40) {
                return findSafe(world, x, z, step, centerX, centerZ, limit, attempt + 1);
            }
            // Sin tierra cerca (oceano): plataforma de cristal
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    world.getBlockAt(tx + dx, ground.getY() + 1, tz + dz).setType(Material.GLASS);
                }
            }
            return CompletableFuture.completedFuture(above.add(0, 1, 0));
        });
    }

    private static double clamp(double value, double center, double half) {
        return Math.max(center - half, Math.min(center + half, value));
    }

    // ------------------------------------------------------------------ borde

    private void setupBorder(World world, double size) {
        WorldBorder border = world.getWorldBorder();
        border.setCenter(plugin.getConfig().getDouble("centro-x"), plugin.getConfig().getDouble("centro-z"));
        border.setSize(size);
        applyBorderSettings();
    }

    private void applyBorderSettings() {
        WorldBorder border = world().getWorldBorder();
        border.setDamageAmount(Math.max(0, plugin.getConfig().getDouble("dano-borde", 0.2)));
        border.setDamageBuffer(Math.max(0, plugin.getConfig().getDouble("colchon-borde", 5)));
        border.setWarningDistance(Math.max(0, plugin.getConfig().getInt("aviso-borde", 25)));
    }

    private void applyRules() {
        boolean regeneration = plugin.getConfig().getBoolean("curacion-natural", false);
        Difficulty difficulty;
        try {
            difficulty = Difficulty.valueOf(plugin.getConfig().getString("dificultad", "HARD").toUpperCase());
        } catch (IllegalArgumentException e) {
            difficulty = Difficulty.HARD;
        }
        for (World world : Bukkit.getWorlds()) {
            world.setGameRule(GameRules.NATURAL_HEALTH_REGENERATION, regeneration);
            world.setDifficulty(difficulty);
            world.setGameRule(GameRules.LOCATOR_BAR, true);
        }
    }

    /** Mueve el borde desde su tamano actual hasta el final en los segundos que quedan. */
    private void moveBorder() {
        double target = phase == Phase.DEATHMATCH ? dmFinalSize() : finalSize();
        if (remaining <= 0) {
            world().getWorldBorder().setSize(target);
        } else {
            world().getWorldBorder().changeSize(target, remaining * 20);
        }
    }

    private boolean borderMoving() {
        return phase == Phase.REDUCIENDO || (phase == Phase.DEATHMATCH && remaining > 0);
    }

    private double dmFinalSize() {
        return Math.max(1, plugin.getConfig().getDouble("dm-borde-final", 20));
    }

    // ------------------------------------------------------------------ deathmatch

    /** Devuelve un mensaje de error, o null si ha empezado. */
    String startDeathmatch() {
        if (!running()) {
            return "Primero tiene que haber una partida (/uhc start).";
        }
        if (phase == Phase.DEATHMATCH || preparingDm) {
            return "La deathmatch ya esta en marcha.";
        }
        Map<String, List<UUID>> teams = new LinkedHashMap<>();
        participants.forEach((id, team) -> {
            if (!dead.contains(id)) {
                teams.computeIfAbsent(team, k -> new ArrayList<>()).add(id);
            }
        });
        if (teams.isEmpty()) {
            return "No queda nadie vivo.";
        }

        World world = world();
        double centerX = plugin.getConfig().getDouble("dm-centro-x");
        double centerZ = plugin.getConfig().getDouble("dm-centro-z");
        double radius = Math.max(1, plugin.getConfig().getDouble("dm-radio", 40));
        double size = Math.max(dmFinalSize(),
                2 * (radius + Math.max(2, plugin.getConfig().getDouble("dm-margen", 15))));

        // Equipos en circulo, todos a la misma distancia de sus vecinos
        List<List<UUID>> groups = new ArrayList<>(teams.values());
        Collections.shuffle(groups, random);
        List<CompletableFuture<Location>> futures = new ArrayList<>();
        for (int i = 0; i < groups.size(); i++) {
            double angle = 2 * Math.PI * i / groups.size();
            int x = (int) Math.floor(centerX + Math.cos(angle) * radius);
            int z = (int) Math.floor(centerZ + Math.sin(angle) * radius);
            futures.add(findSafe(world, x, z, 1.0, centerX, centerZ, size / 2 - 2));
        }

        preparingDm = true;
        broadcast("Preparando la deathmatch...", NamedTextColor.YELLOW);
        int thisMatch = match;
        CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).whenComplete((ignored, error) ->
                Bukkit.getScheduler().runTask(plugin, () -> {
                    if (thisMatch != match || !running()) {
                        return;
                    }
                    preparingDm = false;
                    if (error != null) {
                        plugin.getLogger().severe("Fallo al preparar la deathmatch: " + error);
                        broadcast("Error al preparar la deathmatch, mira la consola.", NamedTextColor.RED);
                        return;
                    }
                    beginDeathmatch(groups, futures.stream().map(CompletableFuture::join).toList(),
                            centerX, centerZ, size);
                }));
        return null;
    }

    private void beginDeathmatch(List<List<UUID>> groups, List<Location> locations,
                                 double centerX, double centerZ, double size) {
        World world = world();
        if (phase == Phase.JUGANDO) {
            colors.lastChance();
        }
        phase = Phase.DEATHMATCH;
        paused = false;
        total = Math.max(1, seconds("dm-duracion", 300));
        remaining = total;
        // Los limites empiezan en los del mundo y se van cerrando
        low = world.getMinHeight();
        high = world.getMaxHeight();

        WorldBorder border = world.getWorldBorder();
        border.setCenter(centerX, centerZ);
        border.setSize(size);
        moveBorder();

        for (int i = 0; i < groups.size(); i++) {
            Location location = locations.get(i);
            for (UUID id : groups.get(i)) {
                if (dead.contains(id)) {
                    continue;
                }
                Player player = Bukkit.getPlayer(id);
                if (player != null) {
                    sendToDeathmatch(player, location);
                } else {
                    pendingDm.put(id, location);
                }
            }
        }
        // Los espectadores van al centro
        Location middle = new Location(world, centerX, plugin.getConfig().getInt("dm-high", 90), centerZ);
        Bukkit.getOnlinePlayers().stream()
                .filter(p -> p.getGameMode() == GameMode.SPECTATOR)
                .forEach(p -> p.teleportAsync(middle));

        protectedUntil = System.currentTimeMillis() + seconds("dm-proteccion", 10) * 1000;
        pvpRemaining = 0;
        updateLocator();
        Title title = Title.title(Component.text("DEATHMATCH", NamedTextColor.RED),
                Component.text("Altura final: " + plugin.getConfig().getInt("dm-low", 50) + " - "
                        + plugin.getConfig().getInt("dm-high", 90), NamedTextColor.WHITE));
        Bukkit.getOnlinePlayers().forEach(p -> p.showTitle(title));
        updateBar();
        save();
    }

    private void sendToDeathmatch(Player player, Location location) {
        player.leaveVehicle();
        player.setFallDistance(0f);
        player.teleportAsync(location);
    }

    /** Acerca los limites a su objetivo lo que toca en un segundo. */
    private void moveHeights() {
        double targetLow = plugin.getConfig().getInt("dm-low", 50);
        double targetHigh = plugin.getConfig().getInt("dm-high", 90);
        if (remaining <= 0) {
            low = targetLow;
            high = targetHigh;
        } else {
            low += (targetLow - low) / (remaining + 1);
            high += (targetHigh - high) / (remaining + 1);
        }
    }

    /** Dano, aviso en pantalla y particulas de los limites de altura. */
    private void applyHeights() {
        World world = world();
        double damage = Math.max(0, plugin.getConfig().getDouble("dm-dano-altura", 2));
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (!player.getWorld().equals(world)) {
                continue;
            }
            Location at = player.getLocation();
            double y = at.getY();
            boolean outside = y < Math.floor(low) || y > Math.ceil(high);
            player.sendActionBar(Component.text(
                    (outside ? "FUERA DE ALTURA! " : "") + "Y " + (int) Math.floor(y)
                            + " | permitido " + (int) Math.floor(low) + " a " + (int) Math.ceil(high),
                    outside ? NamedTextColor.RED : NamedTextColor.GREEN));
            if (y - low < 6) {
                player.spawnParticle(Particle.FLAME, at.getX(), Math.floor(low), at.getZ(), 60, 3, 0, 3, 0);
            }
            if (high - y < 6) {
                player.spawnParticle(Particle.FLAME, at.getX(), Math.ceil(high), at.getZ(), 60, 3, 0, 3, 0);
            }
            if (outside && damage > 0 && alive(player.getUniqueId())) {
                player.damage(damage, DamageSource.builder(DamageType.OUTSIDE_BORDER).build());
            }
        }
    }

    private void freezeBorder() {
        WorldBorder border = world().getWorldBorder();
        border.setSize(border.getSize());
    }

    void startShrinking() {
        if (preparingDm) {
            remaining = 1;
            return;
        }
        phase = Phase.REDUCIENDO;
        paused = false;
        total = Math.max(1, seconds("duracion-reduccion", 2700));
        remaining = total;
        moveBorder();
        broadcast("El borde empieza a cerrarse hasta " + Math.round(finalSize()) + " bloques en "
                + Times.format(total) + ".", NamedTextColor.RED);
        colors.lastChance();
        if (plugin.getConfig().getBoolean("cerrar-nether-al-reducir", true)) {
            Bukkit.getOnlinePlayers().forEach(this::bringBack);
        }
        updateLocator();
        updateBar();
        save();
    }

    /** Saca del Nether/End a un participante vivo. */
    private void bringBack(Player player) {
        World world = world();
        if (player.getWorld().equals(world) || !alive(player.getUniqueId())) {
            return;
        }
        Location from = player.getLocation();
        double scale = player.getWorld().getEnvironment() == World.Environment.NETHER ? 8 : 1;
        WorldBorder border = world.getWorldBorder();
        double limit = Math.max(0, border.getSize() / 2 - 10);
        int x = (int) clamp(from.getX() * scale, border.getCenter().getX(), limit);
        int z = (int) clamp(from.getZ() * scale, border.getCenter().getZ(), limit);
        findSafe(world, x, z, 8, border.getCenter().getX(), border.getCenter().getZ(), border.getSize() / 2 - 2)
                .thenAccept(location -> Bukkit.getScheduler().runTask(plugin, () -> {
            player.setFallDistance(0f);
            player.teleportAsync(location);
            player.sendMessage(Component.text("El Nether y el End estan cerrados.", NamedTextColor.RED));
        }));
    }

    // ------------------------------------------------------------------ reloj

    void tick() {
        if (!running()) {
            return;
        }
        if (!paused && pvpRemaining > 0) {
            pvpRemaining--;
            if (pvpRemaining == 0) {
                broadcast("El PvP esta activado. Buena suerte!", NamedTextColor.RED);
            }
        }
        if (!paused) {
            advanceClock();
        }
        if (phase == Phase.DEATHMATCH) {
            if (!paused && remaining > 0) {
                remaining--;
                moveHeights();
                if (remaining == 0) {
                    world().getWorldBorder().setSize(dmFinalSize());
                    broadcast("Los limites han llegado a su tamano final.", NamedTextColor.RED);
                    save();
                }
            }
            applyHeights();
        } else if (!paused && phase != Phase.FINAL) {
            if (remaining > 0) {
                remaining--;
            }
            if (remaining <= 0) {
                if (phase == Phase.JUGANDO) {
                    startShrinking();
                } else {
                    phase = Phase.FINAL;
                    world().getWorldBorder().setSize(finalSize());
                    broadcast("El borde ha llegado a su tamano final.", NamedTextColor.RED);
                    save();
                }
            } else if (phase == Phase.JUGANDO && (remaining == 1800 || remaining == 600
                    || remaining == 300 || remaining == 60 || remaining == 10)) {
                broadcast("El borde se cerrara en " + Times.format(remaining) + ".", NamedTextColor.GOLD);
            }
        }
        // En la deathmatch la barra de accion la usa el aviso de altura
        if (phase != Phase.DEATHMATCH) {
            duos.tick();
        }
        updateLocator();
        updateBar();
        if (++saveCounter >= 15) {
            saveCounter = 0;
            save();
        }
    }

    /**
     * Antes de reducir, quien no tiene equipo ve a los demas sin equipo y cada duo se ve
     * entre si. Desde que el borde empieza a cerrarse todos ven a todos.
     */
    private void updateLocator() {
        Bukkit.getOnlinePlayers().forEach(this::updateLocator);
    }

    private void updateLocator(Player player) {
        UUID id = player.getUniqueId();
        boolean limited = phase == Phase.JUGANDO && alive(id);
        boolean off = limited && free(id) && !plugin.getConfig().getBoolean("locator-bar-sin-equipo", true);
        if (locator == null) {
            // Sin PacketEvents no se puede filtrar: con equipo no hay locator bar
            off = off || (limited && !free(id));
        } else if (locator.filter(id, limited ? visibleTo(id) : null)) {
            reloadLocator(player);
        }
        // Transmitir = salir en el locator de otros; recibir = verlo
        setLocator(player, Attribute.WAYPOINT_TRANSMIT_RANGE, off);
        setLocator(player, Attribute.WAYPOINT_RECEIVE_RANGE, off || reloading.contains(id));
    }

    /** Sin equipo: los demas sin equipo. Con equipo: su companero. */
    private Set<UUID> visibleTo(UUID id) {
        boolean alone = free(id);
        return participants.keySet().stream()
                .filter(other -> !other.equals(id) && alive(other)
                        && (alone ? free(other) : participants.get(id).equals(participants.get(other))))
                .collect(Collectors.toSet());
    }

    /** Apaga y enciende la recepcion para que el servidor vuelva a enviar los puntos. */
    private void reloadLocator(Player player) {
        UUID id = player.getUniqueId();
        if (reloading.add(id)) {
            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                reloading.remove(id);
                Player online = Bukkit.getPlayer(id);
                if (online != null) {
                    updateLocator(online);
                }
            }, 5L);
        }
    }

    private void setLocator(Player player, Attribute attribute, boolean off) {
        AttributeInstance range = player.getAttribute(attribute);
        if (range == null || (range.getModifier(noLocator) != null) == off) {
            return;
        }
        if (off) {
            // Multiplica el alcance por 0; al ser temporal no se guarda con el jugador
            range.addTransientModifier(new AttributeModifier(noLocator, -1,
                    AttributeModifier.Operation.MULTIPLY_SCALAR_1));
        } else {
            range.removeModifier(noLocator);
        }
    }

    private void updateBar() {
        long size = Math.round(world().getWorldBorder().getSize());
        String text;
        BossBar.Color color;
        float progress = total > 0 ? (float) remaining / total : 0f;
        if (phase == Phase.JUGANDO) {
            text = "El borde se cierra en " + Times.format(remaining) + " | Borde: " + size;
            color = BossBar.Color.GREEN;
        } else if (phase == Phase.REDUCIENDO) {
            text = "Borde cerrandose: " + size + " | " + Times.format(remaining);
            color = BossBar.Color.RED;
        } else if (phase == Phase.DEATHMATCH) {
            text = "Deathmatch | Y " + (int) Math.floor(low) + " a " + (int) Math.ceil(high)
                    + " | Borde: " + size + (remaining > 0 ? " | " + Times.format(remaining) : "");
            color = BossBar.Color.RED;
            progress = remaining > 0 ? progress : 1f;
        } else {
            text = "Borde final: " + size;
            color = BossBar.Color.PURPLE;
            progress = 1f;
        }
        if (paused) {
            text = "[PAUSA] " + text;
            color = BossBar.Color.YELLOW;
        }
        bar.name(Component.text(text));
        bar.color(color);
        bar.progress(Math.max(0f, Math.min(1f, progress)));
    }

    // ------------------------------------------------------------------ control en vivo

    boolean setPaused(boolean value) {
        if (!running() || paused == value) {
            return false;
        }
        paused = value;
        if (borderMoving()) {
            if (paused) {
                freezeBorder();
            } else {
                moveBorder();
            }
        }
        updateBar();
        save();
        return true;
    }

    /** Cambia el tiempo restante de la fase actual. */
    boolean setRemaining(long value) {
        if (phase != Phase.JUGANDO && phase != Phase.REDUCIENDO && phase != Phase.DEATHMATCH) {
            return false;
        }
        remaining = Math.max(1, value);
        total = Math.max(total, remaining);
        if (borderMoving() && !paused) {
            moveBorder();
        }
        updateBar();
        save();
        return true;
    }

    /** Fija el borde a mano. Si ya se estaba reduciendo, continua desde el nuevo tamano. */
    void setBorder(double size, long duration) {
        WorldBorder border = world().getWorldBorder();
        if (duration > 0) {
            border.changeSize(size, duration * 20);
        } else {
            border.setSize(size);
        }
        if (phase == Phase.REDUCIENDO || phase == Phase.DEATHMATCH) {
            if (duration > 0) {
                // El movimiento manual manda: el reloj pasa a medir este
                plugin.getConfig().set(phase == Phase.DEATHMATCH ? "dm-borde-final" : "borde-final", size);
                plugin.saveConfig();
                total = duration;
                remaining = duration;
                paused = false;
            } else if (!paused && borderMoving()) {
                moveBorder();
            }
        }
    }

    /** Aplica en caliente una clave de config.yml que acaba de cambiar. */
    void applyChange(String key) {
        switch (key) {
            case "locator-bar-sin-equipo" -> {
                if (running()) {
                    updateLocator();
                }
            }
            case "area" -> {
                if (phase == Phase.JUGANDO) {
                    world().getWorldBorder().setSize(area());
                }
            }
            case "centro-x", "centro-z" -> {
                if (running() && phase != Phase.DEATHMATCH) {
                    world().getWorldBorder().setCenter(plugin.getConfig().getDouble("centro-x"),
                            plugin.getConfig().getDouble("centro-z"));
                }
            }
            case "borde-final" -> {
                if (phase == Phase.REDUCIENDO && !paused) {
                    moveBorder();
                } else if (phase == Phase.FINAL) {
                    world().getWorldBorder().setSize(finalSize());
                }
            }
            case "tiempo-antes-de-reducir" -> {
                if (phase == Phase.JUGANDO) {
                    total = seconds(key, 7200);
                    setRemaining(total);
                }
            }
            case "duracion-reduccion" -> {
                if (phase == Phase.REDUCIENDO) {
                    total = Math.max(1, seconds(key, 2700));
                    setRemaining(total);
                }
            }
            case "pvp-desactivado" -> {
                if (running() && phase != Phase.DEATHMATCH) {
                    pvpRemaining = seconds(key, 0);
                    broadcast(pvpRemaining > 0
                            ? "El PvP estara desactivado durante " + Times.format(pvpRemaining) + "."
                            : "El PvP esta activado.", NamedTextColor.YELLOW);
                }
            }
            case "dano-borde", "colchon-borde", "aviso-borde" -> {
                if (running()) {
                    applyBorderSettings();
                }
            }
            case "dm-centro-x", "dm-centro-z" -> {
                if (phase == Phase.DEATHMATCH) {
                    world().getWorldBorder().setCenter(plugin.getConfig().getDouble("dm-centro-x"),
                            plugin.getConfig().getDouble("dm-centro-z"));
                }
            }
            case "dm-borde-final" -> {
                if (phase == Phase.DEATHMATCH && (!paused || remaining <= 0)) {
                    moveBorder();
                }
            }
            case "dm-low", "dm-high" -> {
                if (phase == Phase.DEATHMATCH) {
                    if (remaining <= 0) {
                        moveHeights();
                    }
                    updateBar();
                }
            }
            case "dm-duracion" -> {
                if (phase == Phase.DEATHMATCH && remaining > 0) {
                    total = Math.max(1, seconds(key, 300));
                    setRemaining(total);
                }
            }
            case "curacion-natural", "dificultad" -> {
                if (running()) {
                    applyRules();
                }
            }
            default -> {
                // El resto se usa en la siguiente partida
            }
        }
    }

    void stop() {
        match++;
        if (phase != Phase.PARADO) {
            freezeBorder();
        }
        phase = Phase.PARADO;
        paused = false;
        duos.reset();
        colors.reset();
        participants.clear();
        dead.clear();
        pending.clear();
        pendingDm.clear();
        preparingDm = false;
        updateLocator();
        Bukkit.getOnlinePlayers().forEach(p -> p.hideBossBar(bar));
        Bukkit.getWorlds().forEach(w -> w.setGameRule(GameRules.NATURAL_HEALTH_REGENERATION, true));
        save();
    }

    // ------------------------------------------------------------------ guardado

    private File stateFile() {
        return new File(plugin.getDataFolder(), "estado.yml");
    }

    private void save() {
        YamlConfiguration state = new YamlConfiguration();
        state.set("fase", running() ? phase.name() : Phase.PARADO.name());
        state.set("restante", remaining);
        state.set("total", total);
        state.set("jugado", elapsed);
        state.set("azar-hecho", pairedAtRandom);
        state.set("pvp-restante", pvpRemaining);
        state.set("ganador-anunciado", winnerAnnounced);
        participants.forEach((id, team) -> state.set("jugadores." + id, team));
        state.set("muertos", dead.stream().map(UUID::toString).toList());
        pending.forEach((id, loc) -> state.set("pendientes." + id, loc));
        pendingDm.forEach((id, loc) -> state.set("pendientes-dm." + id, loc));
        state.set("low", low);
        state.set("high", high);
        try {
            state.save(stateFile());
        } catch (IOException e) {
            plugin.getLogger().warning("No se pudo guardar el estado: " + e.getMessage());
        }
    }

    /** Recupera una partida tras un reinicio. Queda en pausa. */
    void load() {
        if (!stateFile().exists()) {
            return;
        }
        YamlConfiguration state = YamlConfiguration.loadConfiguration(stateFile());
        Phase saved = Phase.valueOf(state.getString("fase", "PARADO"));
        if (saved == Phase.PARADO) {
            return;
        }
        phase = saved;
        paused = true;
        remaining = state.getLong("restante");
        total = state.getLong("total");
        elapsed = state.getLong("jugado");
        pairedAtRandom = state.getBoolean("azar-hecho");
        pvpRemaining = state.getLong("pvp-restante");
        winnerAnnounced = state.getBoolean("ganador-anunciado");
        var players = state.getConfigurationSection("jugadores");
        if (players != null) {
            for (String id : players.getKeys(false)) {
                participants.put(UUID.fromString(id), players.getString(id));
            }
        }
        state.getStringList("muertos").forEach(id -> dead.add(UUID.fromString(id)));
        var waiting = state.getConfigurationSection("pendientes");
        if (waiting != null) {
            for (String id : waiting.getKeys(false)) {
                Location location = waiting.getLocation(id);
                if (location != null) {
                    pending.put(UUID.fromString(id), location);
                }
            }
        }
        low = state.getDouble("low");
        high = state.getDouble("high");
        var waitingDm = state.getConfigurationSection("pendientes-dm");
        if (waitingDm != null) {
            for (String id : waitingDm.getKeys(false)) {
                Location location = waitingDm.getLocation(id);
                if (location != null) {
                    pendingDm.put(UUID.fromString(id), location);
                }
            }
        }
        if (borderMoving()) {
            freezeBorder();
        }
        duos.loadSkins();
        updateBar();
        plugin.getLogger().info("Partida recuperada en pausa. Usa /uhc reanudar.");
    }

    void shutdown() {
        if (running()) {
            if (borderMoving()) {
                freezeBorder();
            }
            save();
        }
        Bukkit.getOnlinePlayers().forEach(p -> p.hideBossBar(bar));
    }

    // ------------------------------------------------------------------ eventos

    boolean alive(UUID id) {
        return participants.containsKey(id) && !dead.contains(id);
    }

    private void checkWinner() {
        if (winnerAnnounced || participants.values().stream().distinct().count() < 2) {
            return;
        }
        List<String> left = participants.entrySet().stream()
                .filter(e -> !dead.contains(e.getKey()))
                .map(Map.Entry::getValue)
                .distinct()
                .toList();
        if (left.size() != 1) {
            return;
        }
        winnerAnnounced = true;
        String key = left.get(0);
        List<String> names = participants.entrySet().stream()
                .filter(e -> e.getValue().equals(key))
                .map(e -> Bukkit.getOfflinePlayer(e.getKey()).getName())
                .toList();
        String winners = String.join(" y ", names);
        Title title = Title.title(Component.text("Victoria", NamedTextColor.GOLD),
                Component.text(winners, NamedTextColor.WHITE));
        Bukkit.getOnlinePlayers().forEach(p -> p.showTitle(title));
        broadcast("Ganan: " + winners + ". Usa /uhc stop para terminar.", NamedTextColor.GOLD);
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent event) {
        Player player = event.getEntity();
        if (running() && alive(player.getUniqueId())) {
            dead.add(player.getUniqueId());
            // Sin nombres en el mensaje de muerte, salvo para quien le haya descubierto
            duos.deathMessage(event);
            duos.reveal(player);
            announceEliminated(participants.get(player.getUniqueId()));
            checkWinner();
            save();
        }
    }

    /** Si no queda nadie vivo del equipo, lo anuncia con sus jugadores. */
    private void announceEliminated(String key) {
        if (!key.startsWith("team:") || participants.entrySet().stream()
                .anyMatch(e -> e.getValue().equals(key) && !dead.contains(e.getKey()))) {
            return;
        }
        org.bukkit.scoreboard.Team team = Bukkit.getScoreboardManager().getMainScoreboard()
                .getTeam(key.substring("team:".length()));
        if (team == null) {
            return;
        }
        List<String> names = participants.entrySet().stream()
                .filter(e -> e.getValue().equals(key))
                .map(e -> Bukkit.getOfflinePlayer(e.getKey()).getName())
                .toList();
        Bukkit.broadcast(Component.text("[UHC] Ha sido eliminado el equipo ", NamedTextColor.GOLD)
                .append(team.displayName())
                .append(Component.text(" - " + String.join(" y ", names), NamedTextColor.GOLD)));
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent event) {
        Player player = event.getPlayer();
        if (running() && dead.contains(player.getUniqueId())) {
            Bukkit.getScheduler().runTask(plugin, () -> player.setGameMode(GameMode.SPECTATOR));
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        if (!running()) {
            return;
        }
        player.showBossBar(bar);
        updateLocator(player);
        if (!alive(player.getUniqueId())) {
            player.setGameMode(GameMode.SPECTATOR);
            return;
        }
        duos.conceal(player);
        Location location = pending.remove(player.getUniqueId());
        Location deathmatch = pendingDm.remove(player.getUniqueId());
        if (location != null) {
            refresh(player);
        }
        if (deathmatch != null) {
            sendToDeathmatch(player, deathmatch);
            save();
        } else if (location != null) {
            player.teleportAsync(location);
            save();
        } else if (phase != Phase.JUGANDO && plugin.getConfig().getBoolean("cerrar-nether-al-reducir", true)) {
            Bukkit.getScheduler().runTask(plugin, () -> bringBack(player));
        }
    }

    @EventHandler
    public void onDamage(EntityDamageEvent event) {
        if (running() && event.getEntity() instanceof Player player
                && participants.containsKey(player.getUniqueId())
                && System.currentTimeMillis() < protectedUntil) {
            event.setCancelled(true);
        }
    }

    /** Cancela el dano de jugador a jugador (cuerpo a cuerpo y proyectiles) mientras el PvP esta desactivado. */
    @EventHandler
    public void onPvp(EntityDamageByEntityEvent event) {
        if (!running() || pvpRemaining <= 0 || !(event.getEntity() instanceof Player victim)
                || !participants.containsKey(victim.getUniqueId())) {
            return;
        }
        Player attacker = null;
        if (event.getDamager() instanceof Player p) {
            attacker = p;
        } else if (event.getDamager() instanceof Projectile projectile
                && projectile.getShooter() instanceof Player p) {
            attacker = p;
        }
        if (attacker != null && !attacker.equals(victim)) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onPortal(PlayerPortalEvent event) {
        if ((phase == Phase.REDUCIENDO || phase == Phase.FINAL || phase == Phase.DEATHMATCH)
                && alive(event.getPlayer().getUniqueId())
                && plugin.getConfig().getBoolean("cerrar-nether-al-reducir", true)) {
            event.setCancelled(true);
        }
    }

    private void broadcast(String message, NamedTextColor color) {
        Bukkit.broadcast(Component.text("[UHC] " + message, color));
    }
}

package me.uhc;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.scoreboard.Team;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

/** /team color y el reparto de colores: nunca hay dos equipos con el mismo. */
final class TeamCommand implements TabExecutor {

    private static final Map<String, NamedTextColor> COLORS = new LinkedHashMap<>();

    static {
        COLORS.put("rojo", NamedTextColor.RED);
        COLORS.put("azul", NamedTextColor.BLUE);
        COLORS.put("amarillo", NamedTextColor.YELLOW);
        COLORS.put("verde", NamedTextColor.GREEN);
        COLORS.put("celeste", NamedTextColor.AQUA);
        COLORS.put("naranja", NamedTextColor.GOLD);
        COLORS.put("morado", NamedTextColor.DARK_PURPLE);
        COLORS.put("rosa", NamedTextColor.LIGHT_PURPLE);
        COLORS.put("blanco", NamedTextColor.WHITE);
        COLORS.put("gris", NamedTextColor.GRAY);
        COLORS.put("negro", NamedTextColor.BLACK);
        COLORS.put("granate", NamedTextColor.DARK_RED);
        COLORS.put("azul_oscuro", NamedTextColor.DARK_BLUE);
        COLORS.put("verde_oscuro", NamedTextColor.DARK_GREEN);
        COLORS.put("turquesa", NamedTextColor.DARK_AQUA);
        COLORS.put("gris_oscuro", NamedTextColor.DARK_GRAY);
    }

    private static final long LAST_CHANCE_SECONDS = 30;

    private final UhcPlugin plugin;
    private final UhcGame game;
    /** Fin del ultimo plazo para cambiar de color una vez cerrandose el borde. */
    private long until;
    /** Equipos que ya han gastado su ultimo cambio. */
    private final Set<String> used = new HashSet<>();
    /** Color que cada jugador ha pedido en el ultimo cambio y aun no ha confirmado. */
    private final Map<UUID, NamedTextColor> pending = new HashMap<>();

    TeamCommand(UhcPlugin plugin, UhcGame game) {
        this.plugin = plugin;
        this.game = game;
    }

    /** Antes de que se cierre el borde se puede cambiar siempre. */
    private boolean unlimited() {
        UhcGame.Phase phase = game.phase();
        return phase == UhcGame.Phase.PARADO || phase == UhcGame.Phase.PREPARANDO
                || phase == UhcGame.Phase.JUGANDO;
    }

    boolean canChange(Team team) {
        return unlimited() || System.currentTimeMillis() <= until && !used.contains(team.getName());
    }

    /** Se cierra el borde: un ultimo cambio por equipo durante unos segundos. */
    void lastChance() {
        long end = System.currentTimeMillis() + LAST_CHANCE_SECONDS * 1000;
        until = end;
        used.clear();
        pending.clear();
        Bukkit.broadcast(Component.text("[UHC] Se cierra el borde: solo podeis cambiar el color de vuestro equipo"
                + " UNA ultima vez. Teneis " + LAST_CHANCE_SECONDS + " segundos para poner /team color <color> DOS veces para confirmar.",
                NamedTextColor.YELLOW));
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (until == end) {
                Bukkit.broadcast(Component.text("[UHC] Los colores de equipo ya estan bloqueados.",
                        NamedTextColor.RED));
            }
        }, LAST_CHANCE_SECONDS * 20);
    }

    void reset() {
        until = 0;
        used.clear();
        pending.clear();
    }

    static String names() {
        return String.join("/", COLORS.keySet());
    }

    /** Un color al azar entre los libres, o null si estan todos cogidos. */
    static NamedTextColor randomFree(Random random) {
        List<NamedTextColor> free = COLORS.values().stream().filter(c -> !taken(c, null)).toList();
        return free.isEmpty() ? null : free.get(random.nextInt(free.size()));
    }

    private static boolean taken(NamedTextColor color, Team except) {
        return Bukkit.getScoreboardManager().getMainScoreboard().getTeams().stream()
                .anyMatch(t -> isDuo(t) && !t.equals(except) && t.hasColor() && color.equals(t.color()));
    }

    private static boolean isDuo(Team team) {
        return team.getName().startsWith("duo_") && !team.getName().equals(Duos.HIDDEN_TEAM);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            fail(sender, "Solo los jugadores pueden usar /team.");
            return true;
        }
        if (args.length != 2 || !args[0].equalsIgnoreCase("color")) {
            fail(sender, "Uso: /team color " + names());
            return true;
        }
        Team team = Bukkit.getScoreboardManager().getMainScoreboard().getEntryTeam(player.getName());
        if (team == null || !isDuo(team)) {
            fail(sender, "Todavia no tienes equipo.");
            return true;
        }
        if (!canChange(team)) {
            fail(sender, "El color de tu equipo ya no se puede cambiar.");
            return true;
        }
        String name = args[1].toLowerCase();
        NamedTextColor color = COLORS.get(name);
        if (color == null) {
            fail(sender, "Ese color no existe. Colores: " + names());
            return true;
        }
        if (taken(color, team)) {
            fail(sender, "El color " + name + " ya lo tiene otro equipo.");
            return true;
        }
        boolean last = !unlimited();
        // El ultimo cambio es definitivo: hay que repetir el comando con el mismo color
        if (last && pending.put(player.getUniqueId(), color) != color) {
            player.sendMessage(Component.text("[UHC] Vuelve a poner /team color " + name
                    + " para confirmar. Es el ultimo cambio.", NamedTextColor.YELLOW));
            return true;
        }
        team.color(color);
        if (last) {
            used.add(team.getName());
        }
        for (String entry : team.getEntries()) {
            Player member = Bukkit.getPlayerExact(entry);
            if (member != null) {
                game.duos().tabName(member);
                member.sendMessage(Component.text("[UHC] El color de tu equipo ahora es " + name + "."
                        + (last ? " Ya no se puede cambiar mas." : ""), color));
            }
        }
        return true;
    }

    private void fail(CommandSender sender, String message) {
        sender.sendMessage(Component.text(message, NamedTextColor.RED));
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        List<String> options = new ArrayList<>();
        if (args.length == 1) {
            options.add("color");
        } else if (args.length == 2 && args[0].equalsIgnoreCase("color")) {
            options.addAll(COLORS.keySet());
        }
        String typed = args[args.length - 1].toLowerCase();
        return options.stream().filter(o -> o.startsWith(typed)).toList();
    }
}

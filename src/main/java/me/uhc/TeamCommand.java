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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/** /team color y el reparto de colores: nunca hay dos equipos con el mismo. */
final class TeamCommand implements TabExecutor {

    private static final Map<String, NamedTextColor> COLORS = new LinkedHashMap<>();

    static {
        COLORS.put("red", NamedTextColor.RED);
        COLORS.put("blue", NamedTextColor.BLUE);
        COLORS.put("yellow", NamedTextColor.YELLOW);
        COLORS.put("green", NamedTextColor.GREEN);
        COLORS.put("aqua", NamedTextColor.AQUA);
        COLORS.put("gold", NamedTextColor.GOLD);
        COLORS.put("purple", NamedTextColor.DARK_PURPLE);
        COLORS.put("white", NamedTextColor.WHITE);
        COLORS.put("gray", NamedTextColor.GRAY);
        COLORS.put("black", NamedTextColor.BLACK);
        COLORS.put("dark_red", NamedTextColor.DARK_RED);
        COLORS.put("dark_blue", NamedTextColor.DARK_BLUE);
        COLORS.put("dark_green", NamedTextColor.DARK_GREEN);
        COLORS.put("dark_aqua", NamedTextColor.DARK_AQUA);
        COLORS.put("dark_gray", NamedTextColor.DARK_GRAY);
        COLORS.put("pink", NamedTextColor.LIGHT_PURPLE);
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
        team.color(color);
        for (String entry : team.getEntries()) {
            Player member = Bukkit.getPlayerExact(entry);
            if (member != null) {
                member.sendMessage(Component.text("[UHC] El color de tu equipo ahora es " + name + ".", color));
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

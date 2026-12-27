package me.uhc;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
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

/** /team color, /team nombre y el reparto de colores: nunca hay dos equipos con el mismo. */
final class TeamCommand implements TabExecutor {

    /** Nombre -> color. Ademas se acepta cualquier #RRGGBB. */
    private static final Map<String, TextColor> COLORS = new LinkedHashMap<>();

    static {
        COLORS.put("rojo", TextColor.color(0xE63946));
        COLORS.put("rojo_oscuro", TextColor.color(0x9B111E));
        COLORS.put("granate", TextColor.color(0x800020));
        COLORS.put("carmesi", TextColor.color(0xDC143C));
        COLORS.put("coral", TextColor.color(0xFF6F61));
        COLORS.put("salmon", TextColor.color(0xFA8072));
        COLORS.put("naranja", TextColor.color(0xFF8C1A));
        COLORS.put("mandarina", TextColor.color(0xF4631E));
        COLORS.put("ambar", TextColor.color(0xFFBF00));
        COLORS.put("dorado", TextColor.color(0xD4AF37));
        COLORS.put("amarillo", TextColor.color(0xFFE135));
        COLORS.put("limon", TextColor.color(0xDFFF4F));
        COLORS.put("crema", TextColor.color(0xFFF1C1));
        COLORS.put("lima", TextColor.color(0x9EF01A));
        COLORS.put("verde", TextColor.color(0x3DDC55));
        COLORS.put("verde_oscuro", TextColor.color(0x1B7F3B));
        COLORS.put("esmeralda", TextColor.color(0x00A86B));
        COLORS.put("oliva", TextColor.color(0x808000));
        COLORS.put("menta", TextColor.color(0x98FFC8));
        COLORS.put("turquesa", TextColor.color(0x1ABC9C));
        COLORS.put("aguamarina", TextColor.color(0x7FFFD4));
        COLORS.put("celeste", TextColor.color(0x6EC6FF));
        COLORS.put("cian", TextColor.color(0x00E5FF));
        COLORS.put("azul", TextColor.color(0x2F6BFF));
        COLORS.put("azul_oscuro", TextColor.color(0x1F3A93));
        COLORS.put("marino", TextColor.color(0x14285A));
        COLORS.put("indigo", TextColor.color(0x4B0082));
        COLORS.put("violeta", TextColor.color(0x8F5BFF));
        COLORS.put("morado", TextColor.color(0x7B2CBF));
        COLORS.put("lila", TextColor.color(0xC8A2C8));
        COLORS.put("lavanda", TextColor.color(0xB9A7F0));
        COLORS.put("magenta", TextColor.color(0xFF00A8));
        COLORS.put("fucsia", TextColor.color(0xFF2D95));
        COLORS.put("rosa", TextColor.color(0xFF8FC7));
        COLORS.put("chicle", TextColor.color(0xFFB3DE));
        COLORS.put("vino", TextColor.color(0x722F37));
        COLORS.put("marron", TextColor.color(0x8B4513));
        COLORS.put("chocolate", TextColor.color(0x5C3317));
        COLORS.put("cafe", TextColor.color(0x6F4E37));
        COLORS.put("caramelo", TextColor.color(0xC68E47));
        COLORS.put("beige", TextColor.color(0xE8D3A9));
        COLORS.put("bronce", TextColor.color(0xCD7F32));
        COLORS.put("cobre", TextColor.color(0xB87333));
        COLORS.put("blanco", TextColor.color(0xFFFFFF));
        COLORS.put("plata", TextColor.color(0xC0C0C0));
        COLORS.put("gris", TextColor.color(0x9A9A9A));
        COLORS.put("gris_oscuro", TextColor.color(0x555555));
        COLORS.put("negro", TextColor.color(0x1A1A1A));
    }

    private static final long LAST_CHANCE_SECONDS = 30;

    private final UhcPlugin plugin;
    private final UhcGame game;
    /** Fin del ultimo plazo para cambiar de color una vez cerrandose el borde. */
    private long until;
    /** Equipos que ya han gastado su ultimo cambio. */
    private final Set<String> used = new HashSet<>();
    /** Color que cada jugador ha pedido en el ultimo cambio y aun no ha confirmado. */
    private final Map<UUID, TextColor> pending = new HashMap<>();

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
                + " UNA ultima vez. Teneis " + LAST_CHANCE_SECONDS + " segundos para poner /team color <color o #RRGGBB> DOS veces para confirmar.",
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

    static String nameOf(Team team) {
        return PlainTextComponentSerializer.plainText().serialize(team.displayName());
    }

    /** El color real (hexadecimal) va en el prefijo, que el scoreboard guarda. */
    static TextColor colorOf(Team team) {
        TextColor color = team.prefix().color();
        if (color != null) {
            return color;
        }
        return team.hasColor() ? team.color() : NamedTextColor.GRAY;
    }

    static void paint(Team team, TextColor color) {
        if (color == null) {
            return;
        }
        // Vanilla solo admite sus 16 colores para el nick sobre la cabeza y el brillo
        team.color(NamedTextColor.nearestTo(color));
        team.prefix(Component.text("[" + nameOf(team) + "] ", color).decorate(TextDecoration.BOLD));
    }

    /** Un color de la lista al azar entre los libres, o null si estan todos cogidos. */
    static TextColor randomFree(Random random) {
        List<TextColor> free = COLORS.values().stream().filter(c -> !taken(c, null)).toList();
        return free.isEmpty() ? null : free.get(random.nextInt(free.size()));
    }

    private static boolean taken(TextColor color, Team except) {
        return Bukkit.getScoreboardManager().getMainScoreboard().getTeams().stream()
                .anyMatch(t -> isDuo(t) && !t.equals(except) && colorOf(t).value() == color.value());
    }

    /** Un nombre de la lista (con o sin tildes) o #RRGGBB; si no es ninguno, null. */
    private static TextColor parse(String text) {
        if (text.matches("#[0-9a-f]{6}")) {
            return TextColor.fromHexString(text);
        }
        return COLORS.get(java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFD)
                .replaceAll("\\p{M}", ""));
    }

    private static boolean isDuo(Team team) {
        return team.getName().startsWith("duo_") && !team.getName().equals(Duos.HIDDEN_TEAM);
    }

    /** Un solo cambio de nombre por equipo. La marca va en el displayName, que el scoreboard guarda. */
    private void rename(Player player, Team team, String raw) {
        if (team.displayName().insertion() != null) {
            fail(player, "Tu equipo ya ha cambiado de nombre una vez.");
            return;
        }
        String name = raw.replace("§", "").trim();
        if (name.isEmpty() || name.length() > 24 || name.equals(nameOf(team))) {
            fail(player, "Pon un nombre nuevo de 24 caracteres como maximo.");
            return;
        }
        if (Bukkit.getScoreboardManager().getMainScoreboard().getTeams().stream()
                .anyMatch(t -> isDuo(t) && !t.equals(team) && nameOf(t).equalsIgnoreCase(name))) {
            fail(player, "Ese nombre ya esta cogido.");
            return;
        }
        TextColor color = colorOf(team);
        team.displayName(Component.text(name).insertion("renombrado"));
        paint(team, color);
        for (String entry : team.getEntries()) {
            Player member = Bukkit.getPlayerExact(entry);
            if (member != null) {
                game.duos().tabName(member);
                member.sendMessage(Component.text("[UHC] Vuestro equipo ahora se llama " + name
                        + ". Ya no se puede cambiar mas.", color));
            }
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            fail(sender, "Solo los jugadores pueden usar /team.");
            return true;
        }
        boolean renaming = args.length >= 2 && args[0].equalsIgnoreCase("nombre");
        if (!renaming && (args.length != 2 || !args[0].equalsIgnoreCase("color"))) {
            fail(sender, "Uso: /team color <nombre o #RRGGBB> o /team nombre <nombre del equipo>");
            return true;
        }
        Team team = Bukkit.getScoreboardManager().getMainScoreboard().getEntryTeam(player.getName());
        if (team == null || !isDuo(team)) {
            fail(sender, "Todavia no tienes equipo.");
            return true;
        }
        if (renaming) {
            rename(player, team, String.join(" ", java.util.Arrays.copyOfRange(args, 1, args.length)));
            return true;
        }
        if (!canChange(team)) {
            fail(sender, "El color de tu equipo ya no se puede cambiar.");
            return true;
        }
        String name = args[1].toLowerCase();
        TextColor color = parse(name);
        if (color == null) {
            fail(sender, "Ese color no existe. Usa #RRGGBB o pulsa Tab para ver los nombres.");
            return true;
        }
        if (taken(color, team)) {
            fail(sender, "El color " + name + " ya lo tiene otro equipo.");
            return true;
        }
        boolean last = !unlimited();
        // El ultimo cambio es definitivo: hay que repetir el comando con el mismo color
        if (last && !color.equals(pending.put(player.getUniqueId(), color))) {
            player.sendMessage(Component.text("[UHC] Vuelve a poner /team color " + name
                    + " para confirmar. Es el ultimo cambio.", NamedTextColor.YELLOW));
            return true;
        }
        paint(team, color);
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
            options.add("nombre");
        } else if (args.length == 2 && args[0].equalsIgnoreCase("color")) {
            options.addAll(COLORS.keySet());
        }
        String typed = args[args.length - 1].toLowerCase();
        return options.stream().filter(o -> o.startsWith(typed)).toList();
    }
}

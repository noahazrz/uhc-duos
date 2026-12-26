package me.uhc;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;

final class UhcCommand implements TabExecutor {

    private static final List<String> SUBCOMMANDS = List.of("help", "start", "stop", "pausa", "reanudar",
            "estado", "tiempo", "reducir", "borde", "area", "final", "duracion", "config", "reload",
            "deathmatch", "areadeathmatch", "lowdm", "highdm", "tiempodm", "bordedm", "centrodm",
            "pvp", "proteccion", "locator");

    private final UhcPlugin plugin;
    private final UhcGame game;

    UhcCommand(UhcPlugin plugin, UhcGame game) {
        this.plugin = plugin;
        this.game = game;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String sub = args.length == 0 ? "help" : args[0].toLowerCase();
        switch (sub) {
            case "start" -> {
                String error = game.start();
                if (error != null) {
                    fail(sender, error);
                }
            }
            case "stop" -> {
                game.stop();
                ok(sender, "Partida detenida.");
            }
            case "pausa" -> {
                if (game.setPaused(true)) {
                    ok(sender, "Temporizador y borde en pausa.");
                } else {
                    fail(sender, "No hay partida en marcha o ya esta en pausa.");
                }
            }
            case "reanudar" -> {
                if (game.setPaused(false)) {
                    ok(sender, "Partida reanudada.");
                } else {
                    fail(sender, "No hay ninguna partida en pausa.");
                }
            }
            case "estado" -> ok(sender, "Fase: " + game.phase() + (game.paused() ? " (pausa)" : "")
                    + " | Restante: " + Times.format(game.remaining())
                    + " | Borde: " + Math.round(game.world().getWorldBorder().getSize()));
            case "tiempo" -> time(sender, args);
            case "reducir" -> {
                if (game.phase() != UhcGame.Phase.JUGANDO) {
                    fail(sender, "Solo se puede antes de que empiece la reduccion.");
                } else {
                    game.startShrinking();
                }
            }
            case "borde" -> border(sender, args);
            case "area" -> shortcut(sender, "area", args);
            case "final" -> shortcut(sender, "borde-final", args);
            case "duracion" -> shortcut(sender, "duracion-reduccion", args);
            case "config" -> config(sender, args);
            case "deathmatch", "dm" -> {
                String error = game.startDeathmatch();
                if (error != null) {
                    fail(sender, error);
                }
            }
            case "pvp" -> shortcut(sender, "pvp-desactivado", args);
            case "proteccion" -> shortcut(sender, "proteccion-inicial", args);
            case "locator" -> locator(sender, args);
            case "areadeathmatch" -> shortcut(sender, "dm-radio", args);
            case "lowdm" -> shortcut(sender, "dm-low", args);
            case "highdm" -> shortcut(sender, "dm-high", args);
            case "tiempodm" -> shortcut(sender, "dm-duracion", args);
            case "bordedm" -> shortcut(sender, "dm-borde-final", args);
            case "centrodm" -> dmCenter(sender, args);
            case "reload" -> {
                plugin.reloadConfig();
                plugin.getConfig().getKeys(false).stream()
                        // Los tiempos no se reaplican para no reiniciar el reloj
                        .filter(k -> !k.equals("tiempo-antes-de-reducir") && !k.equals("duracion-reduccion")
                                && !k.equals("dm-duracion") && !k.equals("pvp-desactivado"))
                        .forEach(game::applyChange);
                ok(sender, "config.yml recargada.");
            }
            default -> help(sender);
        }
        return true;
    }

    private void time(CommandSender sender, String[] args) {
        if (args.length < 3) {
            fail(sender, "Uso: /uhc tiempo <set|add|quitar> <tiempo>");
            return;
        }
        long value = Times.parse(args[2]);
        if (value < 0) {
            fail(sender, "Tiempo no valido. Ejemplos: 2h, 30m, 1h15m, 45s");
            return;
        }
        long result;
        switch (args[1].toLowerCase()) {
            case "set" -> result = value;
            case "add" -> result = game.remaining() + value;
            case "quitar" -> result = game.remaining() - value;
            default -> {
                fail(sender, "Usa set, add o quitar.");
                return;
            }
        }
        if (game.setRemaining(result)) {
            ok(sender, "Tiempo restante: " + Times.format(game.remaining()));
        } else {
            fail(sender, "No hay ningun temporizador activo.");
        }
    }

    private void locator(CommandSender sender, String[] args) {
        if (args.length < 2) {
            shortcut(sender, "locator-bar-sin-equipo", args);
            return;
        }
        switch (args[1].toLowerCase()) {
            case "on" -> set(sender, "locator-bar-sin-equipo", "true");
            case "off" -> set(sender, "locator-bar-sin-equipo", "false");
            default -> fail(sender, "Uso: /uhc locator [on|off]");
        }
    }

    private void border(CommandSender sender, String[] args) {
        if (args.length < 2) {
            fail(sender, "Uso: /uhc borde <tamano> [tiempo]");
            return;
        }
        Double size = number(args[1]);
        long duration = args.length > 2 ? Times.parse(args[2]) : 0;
        if (size == null || size < 1 || size > 59999968 || duration < 0) {
            fail(sender, "Tamano o tiempo no valido.");
            return;
        }
        game.setBorder(size, duration);
        ok(sender, "Borde a " + Math.round(size) + (duration > 0 ? " en " + Times.format(duration) : ""));
    }

    private void shortcut(CommandSender sender, String key, String[] args) {
        if (args.length < 2) {
            ok(sender, key + " = " + plugin.getConfig().get(key));
            return;
        }
        set(sender, key, args[1]);
    }

    private void config(CommandSender sender, String[] args) {
        if (args.length < 2) {
            plugin.getConfig().getKeys(false)
                    .forEach(k -> ok(sender, k + " = " + plugin.getConfig().get(k)));
            return;
        }
        String key = args[1].toLowerCase();
        if (!plugin.getConfig().getKeys(false).contains(key)) {
            fail(sender, "Esa opcion no existe. Usa /uhc config para verlas.");
            return;
        }
        if (args.length < 3) {
            ok(sender, key + " = " + plugin.getConfig().get(key));
        } else {
            set(sender, key, args[2]);
        }
    }

    /** Sin argumentos usa la posicion de quien escribe el comando. */
    private void dmCenter(CommandSender sender, String[] args) {
        if (args.length >= 3) {
            if (number(args[1]) == null || number(args[2]) == null) {
                fail(sender, "Uso: /uhc centrodm [x z]");
                return;
            }
            set(sender, "dm-centro-x", args[1]);
            set(sender, "dm-centro-z", args[2]);
        } else if (args.length == 1 && sender instanceof Player player) {
            set(sender, "dm-centro-x", String.valueOf(player.getLocation().getBlockX()));
            set(sender, "dm-centro-z", String.valueOf(player.getLocation().getBlockZ()));
        } else {
            fail(sender, "Uso: /uhc centrodm [x z]");
        }
    }

    /** Valida, guarda y aplica una opcion. */
    private void set(CommandSender sender, String key, String raw) {
        Object value;
        switch (key) {
            case "area", "borde-final", "dm-radio", "dm-borde-final" -> {
                Double n = number(raw);
                value = n != null && n >= 1 && n <= 59999968 ? n : null;
            }
            case "centro-x", "centro-z", "dm-centro-x", "dm-centro-z" -> value = number(raw);
            case "dm-low", "dm-high" -> {
                Double n = number(raw);
                boolean isLow = key.equals("dm-low");
                int other = plugin.getConfig().getInt(isLow ? "dm-high" : "dm-low");
                value = n != null && n >= -2032 && n <= 2031 && (isLow ? n < other : n > other)
                        ? n.intValue() : null;
                if (value == null) {
                    fail(sender, "lowdm tiene que ser menor que highdm (ahora el otro es " + other + ").");
                    return;
                }
            }
            case "duo-distancia-aviso", "duo-distancia-brillo", "margen", "dano-borde", "colchon-borde", "dm-margen", "dm-dano-altura" -> {
                Double n = number(raw);
                value = n != null && n >= 0 ? n : null;
            }
            case "aviso-borde" -> {
                Double n = number(raw);
                value = n != null && n >= 0 ? n.intValue() : null;
            }
            case "tiempo-antes-de-reducir", "duracion-reduccion", "proteccion-inicial",
                    "dm-duracion", "dm-proteccion", "pvp-desactivado", "emparejar-al-azar" ->
                    value = Times.parse(raw) >= 0 ? raw : null;
            case "curacion-natural", "limpiar-inventario", "cerrar-nether-al-reducir", "ocultar-skins",
                    "locator-bar-sin-equipo" ->
                    value = raw.equalsIgnoreCase("true") || raw.equalsIgnoreCase("false")
                            ? Boolean.valueOf(raw) : null;
            case "dificultad" -> value = List.of("PEACEFUL", "EASY", "NORMAL", "HARD")
                    .contains(raw.toUpperCase()) ? raw.toUpperCase() : null;
            default -> value = raw;
        }
        if (value == null) {
            fail(sender, "Valor no valido para " + key + ".");
            return;
        }
        plugin.getConfig().set(key, value);
        plugin.saveConfig();
        game.applyChange(key);
        ok(sender, key + " = " + value);
    }

    private static Double number(String text) {
        try {
            double value = Double.parseDouble(text);
            return Double.isFinite(value) ? value : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private void help(CommandSender sender) {
        List.of("/uhc start | stop | pausa | reanudar | estado",
                "/uhc tiempo <set|add|quitar> <tiempo>",
                "/uhc reducir  (empieza a cerrar el borde ya)",
                "/uhc borde <tamano> [tiempo]  (mover el borde a mano)",
                "/uhc area <tamano>  |  /uhc final <tamano>",
                "/uhc duracion <tiempo>  (duracion de la reduccion)",
                "/uhc config [opcion] [valor]  |  /uhc reload",
                "/uhc pvp <tiempo>  (PvP desactivado desde el inicio; 0 = activarlo ya)",
                "/uhc proteccion <tiempo>  (invulnerabilidad al empezar)",
                "/uhc locator [on|off]  (locator bar de los jugadores sin equipo)",
                "/uhc deathmatch  (empieza la deathmatch)",
                "/uhc areadeathmatch <radio>  |  /uhc centrodm [x z]",
                "/uhc lowdm <y>  |  /uhc highdm <y>",
                "/uhc tiempodm <tiempo>  |  /uhc bordedm <tamano>"
        ).forEach(line -> ok(sender, line));
    }

    private void ok(CommandSender sender, String message) {
        sender.sendMessage(Component.text(message, NamedTextColor.GREEN));
    }

    private void fail(CommandSender sender, String message) {
        sender.sendMessage(Component.text(message, NamedTextColor.RED));
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        List<String> options = new ArrayList<>();
        if (args.length == 1) {
            options.addAll(SUBCOMMANDS);
        } else if (args.length == 2 && args[0].equalsIgnoreCase("tiempo")) {
            options.addAll(List.of("set", "add", "quitar"));
        } else if (args.length == 2 && args[0].equalsIgnoreCase("locator")) {
            options.addAll(List.of("on", "off"));
        } else if (args.length == 2 && args[0].equalsIgnoreCase("config")) {
            options.addAll(plugin.getConfig().getKeys(false));
        }
        String typed = args[args.length - 1].toLowerCase();
        return options.stream().filter(o -> o.startsWith(typed)).toList();
    }
}

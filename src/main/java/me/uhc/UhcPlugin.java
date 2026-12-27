package me.uhc;

import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.java.JavaPlugin;

public final class UhcPlugin extends JavaPlugin {

    private UhcGame game;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        // Anade las opciones nuevas a un config.yml de una version anterior
        getConfig().addDefault("proteccion-inicial", "30s");
        getConfig().addDefault("dm-proteccion", "10s");
        getConfig().addDefault("pvp-desactivado", "0s");
        getConfig().addDefault("emparejar-al-azar", "1h45m");
        getConfig().addDefault("duo-distancia-aviso", 150);
        getConfig().addDefault("duo-distancia-brillo", 50);
        getConfig().addDefault("ocultar-skins", true);
        getConfig().addDefault("skin-oculta", "Mynxed");
        getConfig().addDefault("locator-bar-sin-equipo", true);
        getConfig().options().copyDefaults(true);
        saveConfig();
        game = new UhcGame(this);
        getServer().getPluginManager().registerEvents(game, this);
        getServer().getPluginManager().registerEvents(game.duos(), this);

        UhcCommand command = new UhcCommand(this, game);
        PluginCommand uhc = getCommand("uhc");
        if (uhc != null) {
            uhc.setExecutor(command);
            uhc.setTabCompleter(command);
        }

        TeamCommand teamCommand = new TeamCommand();
        PluginCommand team = getCommand("team");
        if (team != null) {
            team.setExecutor(teamCommand);
            team.setTabCompleter(teamCommand);
        }

        game.load();
        getServer().getScheduler().runTaskTimer(this, game::tick, 20L, 20L);
    }

    @Override
    public void onDisable() {
        if (game != null) {
            game.shutdown();
        }
    }
}

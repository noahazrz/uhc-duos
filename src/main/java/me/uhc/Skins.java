package me.uhc;

import net.skinsrestorer.api.SkinsRestorer;
import net.skinsrestorer.api.SkinsRestorerProvider;
import net.skinsrestorer.api.property.InputDataResult;
import net.skinsrestorer.api.property.SkinProperty;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.util.Optional;
import java.util.function.Consumer;

/** Unico punto que toca SkinsRestorer: solo se crea si el plugin esta instalado. */
final class Skins {

    private final UhcPlugin plugin;
    private final SkinsRestorer api = SkinsRestorerProvider.get();
    private SkinProperty hidden;
    private String loaded;

    Skins(UhcPlugin plugin) {
        this.plugin = plugin;
    }

    /** Descarga la skin oculta (fuera del hilo principal) y avisa cuando esta lista. */
    void load(String input, Consumer<Boolean> done) {
        if (hidden != null && input.equals(loaded)) {
            done.accept(true);
            return;
        }
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            SkinProperty found = null;
            try {
                Optional<InputDataResult> result = api.getSkinStorage().findOrCreateSkinData(input);
                if (result.isPresent()) {
                    found = result.get().getProperty();
                }
            } catch (Exception e) {
                plugin.getLogger().warning("No se pudo cargar la skin " + input + ": " + e.getMessage());
            }
            SkinProperty skin = found;
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (skin != null) {
                    hidden = skin;
                    loaded = input;
                }
                done.accept(skin != null);
            });
        });
    }

    SkinProperty hidden() {
        return hidden;
    }

    /** Pone la skin oculta sin guardarla como skin del jugador. */
    void hide(Player player) {
        if (hidden != null) {
            api.getSkinApplier(Player.class).applySkin(player, hidden);
        }
    }

    /** Devuelve la skin que llevaba antes; si no se sabe, la que tenga guardada. */
    void restore(Player player, String value, String signature) {
        try {
            if (value != null && signature != null) {
                api.getSkinApplier(Player.class).applySkin(player, SkinProperty.of(value, signature));
            } else {
                api.getSkinApplier(Player.class).applySkin(player);
            }
        } catch (Exception e) {
            plugin.getLogger().warning("No se pudo devolver la skin a " + player.getName() + ": " + e.getMessage());
        }
    }
}

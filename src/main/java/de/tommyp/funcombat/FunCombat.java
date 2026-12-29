package de.tommyp.funcombat;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.EnderPearl;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class FunCombat extends JavaPlugin implements Listener, CommandExecutor, TabCompleter {
    private static final MiniMessage MINI = MiniMessage.miniMessage();
    private final Map<UUID, Long> combatExpiry = new HashMap<>();
    private final Map<UUID, Long> pearlExpiry = new HashMap<>();
    private final Set<String> allowedCommands = new HashSet<>();
    private BukkitTask ticker;

    @Override
    public void onEnable() {
        if (!getDataFolder().exists() && !getDataFolder().mkdirs()) {
            getLogger().severe("Could not create plugin data folder.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        saveDefaultConfig();
        if (!getDataFolder().toPath().resolve("messages.yml").toFile().exists()) {
            saveResource("messages.yml", false);
        }
        loadAllowedCommands();
        getServer().getPluginManager().registerEvents(this, this);
        if (getCommand("combat") != null) {
            getCommand("combat").setExecutor(this);
            getCommand("combat").setTabCompleter(this);
        }
        ticker = Bukkit.getScheduler().runTaskTimer(this, this::tickCombat, 10L, 10L);
    }

    @Override
    public void onDisable() {
        if (ticker != null) ticker.cancel();
        for (Player player : Bukkit.getOnlinePlayers()) player.sendActionBar(Component.empty());
        combatExpiry.clear();
        pearlExpiry.clear();
        allowedCommands.clear();
    }

    private org.bukkit.configuration.file.YamlConfiguration messages() {
        return org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(
                getDataFolder().toPath().resolve("messages.yml").toFile());
    }

    private Component message(String key, Map<String, String> replacements) {
        String prefix = messages().getString("prefix",
                "<white>Fun</white><aqua>Combat</aqua> <dark_gray>»</dark_gray> ");
        String body = messages().getString(key, "<red>Missing message: " + key + "</red>");
        for (Map.Entry<String, String> entry : replacements.entrySet()) {
            body = body.replace("{" + entry.getKey() + "}", entry.getValue());
        }
        return MINI.deserialize(prefix + body);
    }

    private void send(CommandSender sender, String key) {
        sender.sendMessage(message(key, Map.of()));
    }

    private void loadAllowedCommands() {
        allowedCommands.clear();
        for (String entry : getConfig().getStringList("commands.allowed-during-combat")) {
            String normalized = normalizeCommand(entry);
            if (!normalized.isEmpty()) allowedCommands.add(normalized);
        }
    }

    private String normalizeCommand(String input) {
        String value = input == null ? "" : input.trim().toLowerCase(Locale.ROOT);
        while (value.startsWith("/")) value = value.substring(1).trim();
        int separator = 0;
        while (separator < value.length() && !Character.isWhitespace(value.charAt(separator))) separator++;
        return value.substring(0, separator);
    }

    private boolean isInCombat(UUID uuid) {
        Long expiry = combatExpiry.get(uuid);
        return expiry != null && expiry > System.currentTimeMillis();
    }

    private long remainingSeconds(UUID uuid) {
        Long expiry = combatExpiry.get(uuid);
        if (expiry == null) return 0;
        return Math.max(0, (expiry - System.currentTimeMillis() + 999) / 1000);
    }

    private void tag(Player player) {
        int duration = Math.max(1, getConfig().getInt("combat.duration-seconds", 15));
        combatExpiry.put(player.getUniqueId(), System.currentTimeMillis() + duration * 1000L);
        player.sendMessage(message("combat.tagged", Map.of("time", Integer.toString(duration))));
        if (getConfig().getBoolean("debug", false)) {
            getLogger().info("Combat tag refreshed for " + player.getName() + ".");
        }
    }

    private Player getPlayerDamager(Entity damager) {
        if (damager instanceof Player player) return player;
        if (damager instanceof Projectile projectile && projectile.getShooter() instanceof Player player) return player;
        return null;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerDamage(EntityDamageByEntityEvent event) {
        if (!(event.getEntity() instanceof Player victim)) return;
        Player attacker = getPlayerDamager(event.getDamager());
        if (attacker == null || attacker.getUniqueId().equals(victim.getUniqueId())) return;
        tag(attacker);
        tag(victim);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onCommand(PlayerCommandPreprocessEvent event) {
        Player player = event.getPlayer();
        if (!isInCombat(player.getUniqueId())) return;
        String command = normalizeCommand(event.getMessage());
        if (command.isEmpty() || allowedCommands.contains(command)) return;
        event.setCancelled(true);
        send(player, "commands.blocked");
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPearlUse(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND || event.getItem() == null
                || event.getItem().getType() != Material.ENDER_PEARL) return;
        Player player = event.getPlayer();
        UUID uuid = player.getUniqueId();
        if (!isInCombat(uuid)) return;
        long expiry = pearlExpiry.getOrDefault(uuid, 0L);
        long now = System.currentTimeMillis();
        if (expiry > now) {
            event.setCancelled(true);
            long seconds = Math.max(1, (expiry - now + 999) / 1000);
            player.sendMessage(message("ender-pearl.cooldown", Map.of("time", Long.toString(seconds))));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPearlLaunch(ProjectileLaunchEvent event) {
        if (!(event.getEntity() instanceof EnderPearl pearl)
                || !(pearl.getShooter() instanceof Player player)) return;
        UUID uuid = player.getUniqueId();
        if (!isInCombat(uuid)) return;
        int cooldown = Math.max(0, getConfig().getInt("ender-pearl.cooldown-seconds", 5));
        if (cooldown > 0) pearlExpiry.put(uuid, System.currentTimeMillis() + cooldown * 1000L);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        clearPlayer(event.getPlayer());
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent event) {
        clearPlayer(event.getEntity());
    }

    private void clearPlayer(Player player) {
        UUID uuid = player.getUniqueId();
        combatExpiry.remove(uuid);
        pearlExpiry.remove(uuid);
        player.sendActionBar(Component.empty());
    }

    private void tickCombat() {
        long now = System.currentTimeMillis();
        boolean actionbar = getConfig().getBoolean("actionbar.enabled", true);
        String format = getConfig().getString("actionbar.format", "<white>Combat: <aqua>{time}s</aqua></white>");
        for (Player player : Bukkit.getOnlinePlayers()) {
            UUID uuid = player.getUniqueId();
            Long expiry = combatExpiry.get(uuid);
            if (expiry == null) continue;
            if (expiry <= now) {
                combatExpiry.remove(uuid);
                player.sendActionBar(Component.empty());
                player.sendMessage(message("combat.expired", Map.of()));
                continue;
            }
            if (actionbar) {
                long seconds = Math.max(1, (expiry - now + 999) / 1000);
                player.sendActionBar(MINI.deserialize(format.replace("{time}", Long.toString(seconds))));
            } else {
                player.sendActionBar(Component.empty());
            }
        }
        pearlExpiry.entrySet().removeIf(entry -> entry.getValue() <= now);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length > 0 && args[0].equalsIgnoreCase("reload")) {
            if (!sender.hasPermission("funcombat.admin")) {
                send(sender, "general.no-permission");
                return true;
            }
            reloadConfig();
            loadAllowedCommands();
            send(sender, "general.reloaded");
            return true;
        }
        if (args.length != 0) {
            send(sender, "general.usage");
            return true;
        }
        if (!sender.hasPermission("funcombat.use")) {
            send(sender, "general.no-permission");
            return true;
        }
        if (!(sender instanceof Player player)) {
            send(sender, "general.player-only");
            return true;
        }
        UUID uuid = player.getUniqueId();
        if (isInCombat(uuid)) {
            player.sendMessage(message("combat.status-active",
                    Map.of("time", Long.toString(remainingSeconds(uuid)))));
        } else {
            send(player, "combat.status-safe");
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1 && sender.hasPermission("funcombat.admin")
                && "reload".startsWith(args[0].toLowerCase(Locale.ROOT))) return List.of("reload");
        return List.of();
    }
}
package ru.example.butcher;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.attribute.Attribute;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockDamageEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.Vector;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

public class ButcherPlugin extends JavaPlugin implements Listener {

    private final Random random = new Random();

    private File pendingFile;
    private File rolesFile;
    private File deadFile;
    private File adminFile;

    private YamlConfiguration pending;
    private YamlConfiguration roles;
    private YamlConfiguration dead;

    private final Map<UUID, Long> nextEpisode = new HashMap<>();
    private final Map<UUID, Long> frozenUntil = new HashMap<>();

    private static final String CHLIK = "228Chlik";
    private static final String THOR = "piska098tr";
    private static final String TOOL_NAME =
            ChatColor.DARK_RED + "Монтировка бутчера";

    @Override
    public void onEnable() {
        if (!getDataFolder().exists()) {
            getDataFolder().mkdirs();
        }

        pendingFile = new File(getDataFolder(), "pending.yml");
        rolesFile = new File(getDataFolder(), "butchers.yml");
        deadFile = new File(getDataFolder(), "permadead.yml");
        adminFile = new File(getDataFolder(), "admin.txt");

        pending = YamlConfiguration.loadConfiguration(pendingFile);
        roles = YamlConfiguration.loadConfiguration(rolesFile);
        dead = YamlConfiguration.loadConfiguration(deadFile);

        try {
            if (!adminFile.exists()) {
                adminFile.createNewFile();
            }
        } catch (IOException e) {
            getLogger().severe(
                    "Не удалось создать admin.txt: " + e.getMessage()
            );
        }

        getServer().getPluginManager().registerEvents(this, this);

        // Раз в секунду проверяем приступы и расстояние до Члика.
        new BukkitRunnable() {
            @Override
            public void run() {
                for (Player player : Bukkit.getOnlinePlayers()) {
                    if (!isButcher(player) || isPermanentlyDead(player)) {
                        continue;
                    }

                    long now = System.currentTimeMillis();
                    Long frozenEnd = frozenUntil.get(player.getUniqueId());

                    if (frozenEnd != null) {
                        if (now >= frozenEnd) {
                            frozenUntil.remove(player.getUniqueId());
                            player.setSneaking(false);
                            player.sendMessage(
                                    ChatColor.GRAY
                                            + "Вы снова можете двигаться."
                            );
                        } else {
                            player.setSneaking(true);
                            player.setVelocity(new Vector(0, 0, 0));
                        }
                    }

                    applyHaste(player);

                    Player chlik = Bukkit.getPlayerExact(CHLIK);
                    if (chlik != null
                            && chlik.isOnline()
                            && player.getWorld().equals(chlik.getWorld())
                            && player.getLocation()
                                    .distance(chlik.getLocation()) <= 50) {
                        // В 1.12.2 свечение может быть видно и другим игрокам.
                        chlik.addPotionEffect(
                                new PotionEffect(
                                        PotionEffectType.GLOWING,
                                        40,
                                        0,
                                        false,
                                        false
                                ),
                                true
                        );
                    }

                    Long next = nextEpisode.get(player.getUniqueId());

                    if (next == null) {
                        scheduleNextEpisode(player);
                    } else if (now >= next) {
                        startEpisode(player);
                    }
                }
            }
        }.runTaskTimer(this, 20L, 20L);

        for (Player player : Bukkit.getOnlinePlayers()) {
            applyRole(player);
        }
    }

    @Override
    public void onDisable() {
        save(pending, pendingFile);
        save(roles, rolesFile);
        save(dead, deadFile);
    }

    private void save(YamlConfiguration config, File file) {
        try {
            config.save(file);
        } catch (IOException e) {
            getLogger().severe(
                    "Не удалось сохранить "
                            + file.getName()
                            + ": "
                            + e.getMessage()
            );
        }
    }

    private boolean isButcher(Player player) {
        return roles.getBoolean(player.getUniqueId().toString(), false);
    }

    private boolean isPermanentlyDead(Player player) {
        return dead.getBoolean(player.getUniqueId().toString(), false);
    }

    private boolean isAllowedTargetForButcher(Player player) {
        return player.getName().equalsIgnoreCase(CHLIK)
                || player.getName().equalsIgnoreCase(THOR);
    }

    private void applyRole(Player player) {
        if (isPermanentlyDead(player)) {
            player.setGameMode(GameMode.SPECTATOR);
            return;
        }

        if (!isButcher(player)) {
            return;
        }

        // 28 единиц здоровья = 14 сердец.
        player.getAttribute(Attribute.GENERIC_MAX_HEALTH)
                .setBaseValue(28.0);

        if (player.getHealth() > 28.0) {
            player.setHealth(28.0);
        }

        applyHaste(player);
        giveToolIfMissing(player);
        scheduleNextEpisode(player);
    }

    private void applyHaste(Player player) {
        if (!player.hasPotionEffect(PotionEffectType.FAST_DIGGING)) {
            player.addPotionEffect(
                    new PotionEffect(
                            PotionEffectType.FAST_DIGGING,
                            20 * 60 * 60,
                            1,
                            false,
                            false
                    ),
                    true
            );
        }
    }

    private void giveToolIfMissing(Player player) {
        for (ItemStack item : player.getInventory().getContents()) {
            if (isButcherTool(item)) {
                return;
            }
        }

        ItemStack tool = new ItemStack(Material.IRON_HOE);
        ItemMeta meta = tool.getItemMeta();

        meta.setDisplayName(TOOL_NAME);
        meta.setLore(Arrays.asList(
                ChatColor.GRAY + "Нерушимая железная мотыга",
                ChatColor.GRAY
                        + "Эффективность IV, Острота VIII, Добыча III"
        ));
        meta.setUnbreakable(true);

        meta.addEnchant(Enchantment.DIG_SPEED, 4, true);
        meta.addEnchant(Enchantment.DAMAGE_ALL, 8, true);
        meta.addEnchant(Enchantment.LOOT_BONUS_BLOCKS, 3, true);

        tool.setItemMeta(meta);

        Map<Integer, ItemStack> leftover =
                player.getInventory().addItem(tool);

        for (ItemStack item : leftover.values()) {
            player.getWorld().dropItemNaturally(
                    player.getLocation(),
                    item
            );
        }
    }

    private boolean isButcherTool(ItemStack item) {
        if (item == null
                || item.getType() != Material.IRON_HOE
                || !item.hasItemMeta()) {
            return false;
        }

        ItemMeta meta = item.getItemMeta();

        return meta.hasDisplayName()
                && TOOL_NAME.equals(meta.getDisplayName());
    }

    private void scheduleNextEpisode(Player player) {
        // Интервал от 3 до 20 минут включительно.
        long delay = 3L * 60_000L
                + random.nextInt(17 * 60_000 + 1);

        nextEpisode.put(
                player.getUniqueId(),
                System.currentTimeMillis() + delay
        );
    }

    private void startEpisode(Player player) {
        nextEpisode.remove(player.getUniqueId());

        // Вероятность мега-приступа — 1% на каждый приступ.
        if (random.nextInt(100) == 0) {
            player.sendMessage(
                    ChatColor.DARK_RED + "МЕГА-ПРИСТУП!"
            );

            player.addPotionEffect(
                    new PotionEffect(
                            PotionEffectType.POISON,
                            20 * 60,
                            0,
                            false,
                            true
                    ),
                    true
            );

            player.addPotionEffect(
                    new PotionEffect(
                            PotionEffectType.BLINDNESS,
                            20 * 60,
                            1,
                            false,
                            true
                    ),
                    true
            );

            player.addPotionEffect(
                    new PotionEffect(
                            PotionEffectType.CONFUSION,
                            20 * 60,
                            1,
                            false,
                            true
                    ),
                    true
            );

            frozenUntil.put(
                    player.getUniqueId(),
                    System.currentTimeMillis() + 60_000L
            );

            player.setSneaking(true);
            player.sendMessage(
                    ChatColor.RED
                            + "Вы упали и не можете двигаться одну минуту."
            );
        } else {
            player.sendMessage(
                    ChatColor.YELLOW + "Сознание мутнеет..."
            );

            int duration = 100 + random.nextInt(301);
            int amplifier = random.nextInt(3);

            boolean nausea = random.nextBoolean();
            boolean blindness = random.nextBoolean();

            if (nausea) {
                player.addPotionEffect(
                        new PotionEffect(
                                PotionEffectType.CONFUSION,
                                duration,
                                amplifier,
                                false,
                                true
                        ),
                        true
                );
            }

            if (blindness) {
                player.addPotionEffect(
                        new PotionEffect(
                                PotionEffectType.BLINDNESS,
                                duration,
                                amplifier,
                                false,
                                true
                        ),
                        true
                );
            }

            // Если оба эффекта случайно не выбраны, накладываем тошноту.
            if (!nausea && !blindness) {
                player.addPotionEffect(
                        new PotionEffect(
                                PotionEffectType.CONFUSION,
                                duration,
                                amplifier,
                                false,
                                true
                        ),
                        true
                );
            }
        }

        scheduleNextEpisode(player);
    }

    @Override
    public boolean onCommand(
            CommandSender sender,
            Command command,
            String label,
            String[] args
    ) {
        if (!(sender instanceof Player)) {
            sender.sendMessage(
                    "Эта команда доступна только игроку."
            );
            return true;
        }

        Player player = (Player) sender;

        if (command.getName().equalsIgnoreCase("butcherid")) {
            String id = String.valueOf(
                    100000 + random.nextInt(900000)
            );

            pending.set(player.getUniqueId().toString(), id);
            save(pending, pendingFile);

            player.sendMessage(
                    ChatColor.GREEN
                            + "Ваш ID для заявки: "
                            + ChatColor.YELLOW
                            + id
            );
            player.sendMessage(
                    ChatColor.GRAY
                            + "Передайте этот ID администратору."
            );

            return true;
        }

        if (command.getName().equalsIgnoreCase("butchergive")) {
            String id = pending.getString(
                    player.getUniqueId().toString()
            );

            if (id == null) {
                player.sendMessage(
                        ChatColor.RED
                                + "Сначала получите ID командой /butcherid."
                );
                return true;
            }

            if (!isApproved(id)) {
                player.sendMessage(
                        ChatColor.RED
                                + "Ваш ID ещё не одобрен администратором."
                );
                return true;
            }

            roles.set(player.getUniqueId().toString(), true);
            pending.set(player.getUniqueId().toString(), null);

            save(roles, rolesFile);
            save(pending, pendingFile);

            applyRole(player);
            player.sendMessage(
                    ChatColor.GOLD + "Вы стали бутчером!"
            );

            return true;
        }

        if (command.getName().equalsIgnoreCase("chlikloc")) {
            if (!isButcher(player)) {
                player.sendMessage(
                        ChatColor.RED
                                + "Эта команда доступна только бутчеру."
                );
                return true;
            }

            Player chlik = Bukkit.getPlayerExact(CHLIK);

            if (chlik == null || !chlik.isOnline()) {
                player.sendMessage(
                        ChatColor.RED + "Члик сейчас не в сети."
                );
                return true;
            }

            Location loc = chlik.getLocation();

            player.sendMessage(
                    ChatColor.GOLD
                            + "Члик: "
                            + ChatColor.YELLOW
                            + loc.getWorld().getName()
                            + " "
                            + loc.getBlockX()
                            + ", "
                            + loc.getBlockY()
                            + ", "
                            + loc.getBlockZ()
            );

            return true;
        }

        return false;
    }

    private boolean isApproved(String id) {
        try {
            for (String line : Files.readAllLines(adminFile.toPath())) {
                if (line.trim().equals(id)) {
                    return true;
                }
            }
        } catch (IOException e) {
            getLogger().warning(
                    "Не удалось прочитать admin.txt: "
                            + e.getMessage()
            );
        }

        return false;
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        applyRole(event.getPlayer());
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent event) {
        final Player player = event.getPlayer();

        if (isPermanentlyDead(player)) {
            Bukkit.getScheduler().runTaskLater(
                    this,
                    new Runnable() {
                        @Override
                        public void run() {
                            player.setGameMode(GameMode.SPECTATOR);
                        }
                    },
                    1L
            );
            return;
        }

        if (isButcher(player)) {
            Bukkit.getScheduler().runTaskLater(
                    this,
                    new Runnable() {
                        @Override
                        public void run() {
                            applyRole(player);
                        }
                    },
                    1L
            );
        }
    }

    @EventHandler
    public void onMove(PlayerMoveEvent event) {
        Player player = event.getPlayer();
        Long frozenEnd = frozenUntil.get(player.getUniqueId());

        if (frozenEnd == null
                || System.currentTimeMillis() >= frozenEnd) {
            return;
        }

        Location from = event.getFrom();
        Location to = event.getTo();

        if (to != null
                && (from.getBlockX() != to.getBlockX()
                || from.getBlockY() != to.getBlockY()
                || from.getBlockZ() != to.getBlockZ())) {
            event.setTo(from);
        }
    }

    @EventHandler
    public void onBlockDamage(BlockDamageEvent event) {
        Player player = event.getPlayer();

        if (!isButcher(player)
                || !isButcherTool(player.getItemInHand())) {
            return;
        }

        Material type = event.getBlock().getType();

        boolean targetBlock =
                type == Material.STONE
                || type == Material.COBBLESTONE
                || type == Material.DIRT
                || type == Material.GRASS
                || type == Material.SAND
                || type == Material.GRAVEL
                || type == Material.CLAY;

        if (targetBlock) {
            // Приближённая замена скорости кирки/лопаты.
            event.setInstaBreak(true);
        }
    }

    @EventHandler
    public void onDamage(EntityDamageByEntityEvent event) {
        if (!(event.getEntity() instanceof Player)) {
            return;
        }

        Player victim = (Player) event.getEntity();
        Player attacker = getPlayerAttacker(event.getDamager());

        if (attacker == null) {
            return;
        }

        boolean attackerIsButcher = isButcher(attacker);
        boolean victimIsButcher = isButcher(victim);

        // Бутчера могут атаковать только Члик и Тор.
        if (victimIsButcher
                && !attacker.getName().equalsIgnoreCase(CHLIK)
                && !attacker.getName().equalsIgnoreCase(THOR)) {
            event.setCancelled(true);
            attacker.sendMessage(
                    ChatColor.RED
                            + "Драться с бутчером может только Тор или Члик."
            );
            return;
        }

        // Бутчер может атаковать Члика и Тора.
        if (attackerIsButcher && !isAllowedTargetForButcher(victim)) {
            event.setCancelled(true);
            return;
        }

        // Монтировка задаёт 10 единиц урона — 5 сердец
        // до снижения бронёй и защитными эффектами.
        if (attackerIsButcher
                && isButcherTool(attacker.getItemInHa

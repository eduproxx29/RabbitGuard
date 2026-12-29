package com.eduproxx.rabbitguard;

import net.md_5.bungee.api.ChatMessageType;
import net.md_5.bungee.api.chat.TextComponent;
import org.bukkit.*;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.*;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.Vector;

import java.util.*;

public class RabbitGuard extends JavaPlugin implements Listener {

    private static final double BASE_HEALTH = 24.0;      // 12 corazones
    private static final double ATTACK_DAMAGE = 2.5;     // Débil pero muy rápido
    private static final double LIFESTEAL_AMOUNT = 1.5;  // Robo de vida por golpe
    private static final int BERSERK_CARROTS = 32;
    private static final int BERSERK_GOLD = 16;
    private static final int BERSERK_EXTRA_RABBITS = 15;
    private static final long BERSERK_DURATION_TICKS = 20L * 60L; // 1 minuto

    private NamespacedKey ownerKey, isCloneKey, eggKey, variantKey;
    private final Map<UUID, Long> lastAttack = new HashMap<>();
    private final Map<UUID, List<UUID>> activeClones = new HashMap<>();

    @Override
    public void onEnable() {
        ownerKey = new NamespacedKey(this, "rabbit_owner");
        isCloneKey = new NamespacedKey(this, "rabbit_clone");
        eggKey = new NamespacedKey(this, "rabbit_egg");
        variantKey = new NamespacedKey(this, "rabbit_variant");

        getServer().getPluginManager().registerEvents(this, this);
        startCombatLoop();
        getLogger().info("RabbitGuard 1.0 activado correctamente.");
    }

    @Override
    public void onDisable() {
        // Limpiar clones activos si el servidor se apaga durante un Modo Berserker
        for (List<UUID> clones : activeClones.values()) {
            for (UUID id : clones) {
                Entity e = Bukkit.getEntity(id);
                if (e != null) e.remove();
            }
        }
        activeClones.clear();
    }

    // 1. Domesticar, activar Modo Berserker o guardar en huevo
    @EventHandler
    public void onInteractRabbit(PlayerInteractEntityEvent event) {
        if (!(event.getRightClicked() instanceof Rabbit rabbit)) return;

        Player player = event.getPlayer();
        ItemStack hand = player.getInventory().getItemInMainHand();
        PersistentDataContainer pdc = rabbit.getPersistentDataContainer();
        String ownerStr = pdc.get(ownerKey, PersistentDataType.STRING);

        // A) Conejo salvaje + Zanahoria -> Domesticar
        if (ownerStr == null) {
            if (hand.getType() == Material.CARROT) {
                event.setCancelled(true);
                if (player.getGameMode() != GameMode.CREATIVE) {
                    hand.setAmount(hand.getAmount() - 1);
                }
                setupGuardRabbit(rabbit, player.getUniqueId(), rabbit.getRabbitType(), false);
                rabbit.getWorld().spawnParticle(Particle.HEART, rabbit.getLocation().add(0, 0.6, 0), 8, 0.3, 0.3, 0.3, 0.05);
                player.playSound(rabbit.getLocation(), Sound.ENTITY_RABBIT_AMBIENT, 1.0f, 1.3f);
                player.sendMessage(ChatColor.GREEN + "[RabbitGuard] ¡Conejo domesticado! Shift + clic derecho para guardarlo en un huevo o activar Modo Berserker (32 zanahorias + 16 lingotes de oro).");
            }
            return;
        }

        // Verificar dueño
        if (!ownerStr.equals(player.getUniqueId().toString())) {
            event.setCancelled(true);
            player.spigot().sendMessage(ChatMessageType.ACTION_BAR,
                    new TextComponent(ChatColor.RED + "Este conejo pertenece a otro jugador."));
            return;
        }

        if (!player.isSneaking()) return;
        event.setCancelled(true);

        boolean isClone = pdc.getOrDefault(isCloneKey, PersistentDataType.BYTE, (byte) 0) == 1;

        // B) Shift + clic derecho con 32 zanahorias y 16 oro en inventario -> Modo Berserker
        if (!isClone && hasItem(player.getInventory(), Material.CARROT, BERSERK_CARROTS)
                && hasItem(player.getInventory(), Material.GOLD_INGOT, BERSERK_GOLD)
                && !activeClones.containsKey(rabbit.getUniqueId())) {
            if (player.getGameMode() != GameMode.CREATIVE) {
                removeItem(player.getInventory(), Material.CARROT, BERSERK_CARROTS);
                removeItem(player.getInventory(), Material.GOLD_INGOT, BERSERK_GOLD);
            }
            activateBerserker(player, rabbit);
            return;
        }

        // C) Si no es clon -> guardar en huevo
        if (isClone) {
            player.spigot().sendMessage(ChatMessageType.ACTION_BAR,
                    new TextComponent(ChatColor.YELLOW + "No puedes guardar un clon del Modo Berserker."));
            return;
        }

        ItemStack egg = createRabbitEgg(player.getUniqueId(), rabbit.getRabbitType());
        player.getInventory().addItem(egg).values()
                .forEach(left -> player.getWorld().dropItemNaturally(player.getLocation(), left));
        rabbit.remove();
        player.playSound(player.getLocation(), Sound.ENTITY_ITEM_PICKUP, 1.0f, 1.2f);
        player.spigot().sendMessage(ChatMessageType.ACTION_BAR,
                new TextComponent(ChatColor.GOLD + "¡Conejo guardado en un huevo!"));
    }

    // 2. Sacar el conejo del huevo
    @EventHandler
    public void onUseRabbitEgg(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        ItemStack hand = event.getItem();
        if (hand == null || !hand.hasItemMeta()) return;
        PersistentDataContainer metaPdc = hand.getItemMeta().getPersistentDataContainer();
        if (metaPdc.getOrDefault(eggKey, PersistentDataType.BYTE, (byte) 0) != 1) return;

        event.setCancelled(true);
        Player player = event.getPlayer();
        Location spawnLoc = event.getClickedBlock().getRelative(event.getBlockFace()).getLocation().add(0.5, 0.0, 0.5);

        String variantName = metaPdc.getOrDefault(variantKey, PersistentDataType.STRING, Rabbit.Type.BROWN.name());
        Rabbit.Type type;
        try {
            type = Rabbit.Type.valueOf(variantName);
        } catch (IllegalArgumentException e) {
            type = Rabbit.Type.BROWN;
        }

        Rabbit rabbit = (Rabbit) spawnLoc.getWorld().spawnEntity(spawnLoc, EntityType.RABBIT);
        setupGuardRabbit(rabbit, player.getUniqueId(), type, false);

        if (player.getGameMode() != GameMode.CREATIVE) {
            hand.setAmount(hand.getAmount() - 1);
        }
        player.playSound(spawnLoc, Sound.ENTITY_RABBIT_JUMP, 1.0f, 1.1f);
    }

    private void activateBerserker(Player player, Rabbit mainRabbit) {
        List<UUID> clones = new ArrayList<>();
        Location base = mainRabbit.getLocation();
        World world = mainRabbit.getWorld();

        for (int i = 0; i < BERSERK_EXTRA_RABBITS; i++) {
            double angle = (2 * Math.PI / BERSERK_EXTRA_RABBITS) * i;
            Location loc = base.clone().add(Math.cos(angle) * 1.4, 0.1, Math.sin(angle) * 1.4);
            Rabbit clone = (Rabbit) world.spawnEntity(loc, EntityType.RABBIT);
            setupGuardRabbit(clone, player.getUniqueId(), mainRabbit.getRabbitType(), true);
            clones.add(clone.getUniqueId());
        }

        activeClones.put(mainRabbit.getUniqueId(), clones);
        world.playSound(base, Sound.ENTITY_WOLF_HOWL, 1.0f, 1.8f);
        world.spawnParticle(Particle.ANGRY_VILLAGER, base.clone().add(0, 0.8, 0), 15, 1.0, 0.5, 1.0, 0.05);
        player.sendMessage(ChatColor.RED + "" + ChatColor.BOLD + "[RabbitGuard] ¡MODO BERSERKER ACTIVADO! 15 conejos extra por 1 minuto.");

        // Al terminar 1 minuto, los 15 conejos extra desaparecen y regresa a ser 1
        new BukkitRunnable() {
            @Override
            public void run() {
                List<UUID> spawned = activeClones.remove(mainRabbit.getUniqueId());
                if (spawned != null) {
                    for (UUID id : spawned) {
                        Entity e = Bukkit.getEntity(id);
                        if (e != null && !e.isDead()) {
                            e.getWorld().spawnParticle(Particle.POOF, e.getLocation().add(0, 0.3, 0), 6, 0.2, 0.2, 0.2, 0.02);
                            e.remove();
                        }
                    }
                }
                player.sendMessage(ChatColor.YELLOW + "[RabbitGuard] El Modo Berserker terminó. Tu conejo regresó a ser 1.");
            }
        }.runTaskLater(this, BERSERK_DURATION_TICKS);
    }

    // 3. Bucle de combate rápido con robo de vida y seguimiento al dueño
    private void startCombatLoop() {
        new BukkitRunnable() {
            @Override
            public void run() {
                long now = System.currentTimeMillis();
                for (World world : Bukkit.getWorlds()) {
                    for (Rabbit rabbit : world.getEntitiesByClass(Rabbit.class)) {
                        String ownerStr = rabbit.getPersistentDataContainer().get(ownerKey, PersistentDataType.STRING);
                        if (ownerStr == null) continue;

                        Player owner = Bukkit.getPlayer(UUID.fromString(ownerStr));
                        if (owner == null || !owner.getWorld().equals(world)) continue;

                        // Teletransportar si se queda muy lejos
                        if (rabbit.getLocation().distanceSquared(owner.getLocation()) > 400) { // > 20 bloques
                            rabbit.teleport(owner.getLocation().add(0.5, 0.1, 0.5));
                            continue;
                        }

                        // Buscar mob hostil más cercano en 10 bloques
                        Monster target = null;
                        double bestDist = 100.0;
                        for (Entity e : rabbit.getNearbyEntities(10, 5, 10)) {
                            if (e instanceof Monster m && !m.isDead()) {
                                double d = m.getLocation().distanceSquared(rabbit.getLocation());
                                if (d < bestDist) {
                                    bestDist = d;
                                    target = m;
                                }
                            }
                        }

                        if (target != null) {
                            Vector dir = target.getLocation().toVector().subtract(rabbit.getLocation().toVector());
                            if (dir.lengthSquared() > 2.2) {
                                rabbit.setVelocity(dir.normalize().multiply(0.45).setY(0.18));
                            } else {
                                long last = lastAttack.getOrDefault(rabbit.getUniqueId(), 0L);
                                if (now - last >= 350L) { // Ataque muy rápido (0.35s)
                                    lastAttack.put(rabbit.getUniqueId(), now);
                                    target.damage(ATTACK_DAMAGE, rabbit);

                                    // Robo de vida (lifesteal)
                                    AttributeInstance maxHp = rabbit.getAttribute(Attribute.MAX_HEALTH);
                                    if (maxHp != null) {
                                        rabbit.setHealth(Math.min(maxHp.getValue(), rabbit.getHealth() + LIFESTEAL_AMOUNT));
                                    }
                                    rabbit.getWorld().spawnParticle(Particle.HEART, rabbit.getLocation().add(0, 0.5, 0), 1, 0.1, 0.1, 0.1, 0.01);
                                }
                            }
                        }
                    }
                }
            }
        }.runTaskTimer(this, 10L, 5L);
    }

    private void setupGuardRabbit(Rabbit rabbit, UUID ownerId, Rabbit.Type type, boolean isClone) {
        rabbit.setRabbitType(type);
        rabbit.setAdult();
        rabbit.setRemoveWhenFarAway(false);
        AttributeInstance maxHp = rabbit.getAttribute(Attribute.MAX_HEALTH);
        if (maxHp != null) {
            maxHp.setBaseValue(BASE_HEALTH);
            rabbit.setHealth(BASE_HEALTH);
        }
        PersistentDataContainer pdc = rabbit.getPersistentDataContainer();
        pdc.set(ownerKey, PersistentDataType.STRING, ownerId.toString());
        pdc.set(isCloneKey, PersistentDataType.BYTE, (byte) (isClone ? 1 : 0));
        rabbit.setCustomName(isClone ? ChatColor.RED + "Conejo Berserker" : ChatColor.GOLD + "Conejo Guardián");
        rabbit.setCustomNameVisible(true);
    }

    private ItemStack createRabbitEgg(UUID ownerId, Rabbit.Type type) {
        ItemStack egg = new ItemStack(Material.RABBIT_SPAWN_EGG);
        ItemMeta meta = egg.getItemMeta();
        meta.setDisplayName(ChatColor.GOLD + "" + ChatColor.BOLD + "Conejo Guardián");
        meta.setLore(List.of(
                ChatColor.GRAY + "Clic derecho en el suelo para invocarlo.",
                ChatColor.RED + "Ataque rápido + Robo de vida."
        ));
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        pdc.set(eggKey, PersistentDataType.BYTE, (byte) 1);
        pdc.set(variantKey, PersistentDataType.STRING, type.name());
        pdc.set(ownerKey, PersistentDataType.STRING, ownerId.toString());
        egg.setItemMeta(meta);
        return egg;
    }

    private boolean hasItem(PlayerInventory inv, Material mat, int amount) {
        int total = 0;
        for (ItemStack item : inv.getContents()) {
            if (item != null && item.getType() == mat) total += item.getAmount();
        }
        return total >= amount;
    }

    private void removeItem(PlayerInventory inv, Material mat, int amount) {
        int remaining = amount;
        ItemStack[] contents = inv.getContents();
        for (int i = 0; i < contents.length && remaining > 0; i++) {
            ItemStack item = contents[i];
            if (item == null || item.getType() != mat) continue;
            int take = Math.min(remaining, item.getAmount());
            if (item.getAmount() - take <= 0) inv.setItem(i, null);
            else item.setAmount(item.getAmount() - take);
            remaining -= take;
        }
    }
}

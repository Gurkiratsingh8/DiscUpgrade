package com.example.discs;

import org.bukkit.Bukkit;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public class DiscUpgradePlugin extends JavaPlugin implements Listener {

    /** Tiers in order. minKills is the total kill count needed. */
    enum Tier {
        WOODEN(0, 2.0, 1),
        COPPER(1, 4.0, 2),
        IRON(2, 5.0, 3),
        DIAMOND(3, 6.0, 4),
        NETHERITE(5, 7.0, 5),
        GOD(8, 12.0, 6);

        final int minKills;
        final double damage;
        final int modelData; // must match the resource pack

        Tier(int minKills, double damage, int modelData) {
            this.minKills = minKills;
            this.damage = damage;
            this.modelData = modelData;
        }
    }

    // ---------- Settings ----------
    static final int GOD_KILLS = 8;
    static final double SPEED = 1.0;        // blocks per tick
    static final double MAX_RANGE = 16.0;   // blocks before the disc turns around
    static final int MAX_BOUNCES = 3;
    static final boolean RESET_KILLS_ON_DEATH = true;

    private NamespacedKey discKey;
    private final Map<UUID, Integer> kills = new HashMap<>();
    private final Map<UUID, Flight> flights = new HashMap<>();
    private UUID godHolder = null;

    /** One disc in the air. */
    private static class Flight {
        final Player thrower;
        final int slot;
        final World world;
        final Set<UUID> hit = new HashSet<>();
        Vector pos;
        Vector dir;
        double traveled = 0;
        int bounces = 0;
        boolean returning = false;
        BukkitRunnable task;

        Flight(Player thrower, int slot, Location start, Vector dir) {
            this.thrower = thrower;
            this.slot = slot;
            this.world = start.getWorld();
            this.pos = start.toVector();
            this.dir = dir;
        }
    }

    @Override
    public void onEnable() {
        discKey = new NamespacedKey(this, "disc");
        getServer().getPluginManager().registerEvents(this, this);
        getLogger().info("DiscUpgrade enabled");
    }

    @Override
    public void onDisable() {
        for (Flight f : new HashMap<>(flights).values()) {
            finishFlight(f, false);
        }
    }

    // ---------- Items ----------

    private ItemStack createDisc(Tier tier) {
        ItemStack item = new ItemStack(Material.IRON_NUGGET); // shown as a nugget without the resource pack
        ItemMeta meta = item.getItemMeta();
        meta.setDisplayName(tier.name().charAt(0) + tier.name().substring(1).toLowerCase() + " Throwing Disc");
        meta.setCustomModelData(tier.modelData);
        meta.getPersistentDataContainer().set(discKey, PersistentDataType.STRING, tier.name());
        item.setItemMeta(meta);
        return item;
    }

    private boolean isDisc(ItemStack item) {
        return item != null && item.hasItemMeta()
                && item.getItemMeta().getPersistentDataContainer().has(discKey, PersistentDataType.STRING);
    }

    private int findDiscSlot(Player p) {
        Inventory inv = p.getInventory();
        for (int i = 0; i < inv.getSize(); i++) {
            if (isDisc(inv.getItem(i))) return i;
        }
        return -1;
    }

    /** Gives the player their disc, or replaces the one they already have. */
    private void placeDisc(Player p) {
        Tier tier = computeTier(p.getUniqueId(), kills.getOrDefault(p.getUniqueId(), 0));
        int slot = findDiscSlot(p);
        if (slot >= 0) {
            p.getInventory().setItem(slot, createDisc(tier));
        } else {
            p.getInventory().addItem(createDisc(tier));
        }
    }

    /** Puts the disc back in its slot after a throw. */
    private void restoreDisc(Player p, int slot) {
        Tier tier = computeTier(p.getUniqueId(), kills.getOrDefault(p.getUniqueId(), 0));
        Inventory inv = p.getInventory();
        ItemStack current = inv.getItem(slot);
        if (current == null || current.getType() == Material.AIR) {
            inv.setItem(slot, createDisc(tier));
        } else {
            for (ItemStack leftover : inv.addItem(createDisc(tier)).values()) {
                p.getWorld().dropItemNaturally(p.getLocation(), leftover);
            }
        }
    }

    // ---------- Tiers ----------

    private Tier computeTier(UUID id, int k) {
        if (k >= GOD_KILLS && id.equals(godHolder)) return Tier.GOD;
        Tier result = Tier.WOODEN;
        for (Tier t : Tier.values()) {
            if (t != Tier.GOD && k >= t.minKills) result = t;
        }
        return result;
    }

    // ---------- Join, respawn, quit ----------

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        placeDisc(e.getPlayer());
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent e) {
        Player p = e.getPlayer();
        Bukkit.getScheduler().runTask(this, () -> placeDisc(p)); // wait for inventory to be ready
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        Flight f = flights.get(e.getPlayer().getUniqueId());
        if (f != null) finishFlight(f, false);
    }

    // ---------- Throwing ----------

    @EventHandler
    public void onThrow(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND) return;
        if (e.getAction() != Action.RIGHT_CLICK_AIR && e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        if (!isDisc(e.getItem())) return;

        e.setCancelled(true);
        Player p = e.getPlayer();
        if (flights.containsKey(p.getUniqueId())) return; // one disc in the air at a time

        int slot = p.getInventory().getHeldItemSlot();
        p.getInventory().setItem(slot, null); // the disc leaves the slot until it returns

        Location eye = p.getEyeLocation();
        Flight f = new Flight(p, slot, eye, eye.getDirection().normalize());
        flights.put(p.getUniqueId(), f);

        f.task = new BukkitRunnable() {
            @Override
            public void run() {
                step(f);
            }
        };
        f.task.runTaskTimer(this, 0L, 1L);
    }

    private void step(Flight f) {
        Player p = f.thrower;
        if (!p.isOnline() || p.isDead()) {
            finishFlight(f, false);
            return;
        }

        if (!f.returning) {
            if (f.traveled >= MAX_RANGE || f.bounces > MAX_BOUNCES) {
                f.returning = true;
                f.hit.clear(); // allow hitting again on the way back
            } else {
                RayTraceResult ray = f.world.rayTraceBlocks(
                        toLoc(f), f.dir, SPEED, FluidCollisionMode.NEVER, true);
                if (ray != null && ray.getHitBlock() != null && ray.getHitBlockFace() != null) {
                    // Bounce: reflect the direction across the face that was hit.
                    BlockFace face = ray.getHitBlockFace();
                    Vector n = new Vector(face.getModX(), face.getModY(), face.getModZ());
                    f.dir = f.dir.clone().subtract(n.clone().multiply(2 * f.dir.dot(n))).normalize();
                    f.bounces++;
                    f.pos = ray.getHitPosition().clone().add(f.dir.clone().multiply(0.1));
                } else {
                    f.pos.add(f.dir.clone().multiply(SPEED));
                    f.traveled += SPEED;
                }
            }
        }

        if (f.returning) {
            Vector toward = p.getEyeLocation().toVector().subtract(f.pos);
            if (toward.length() < 1.5) {
                finishFlight(f, true);
                return;
            }
            f.dir = toward.normalize();
            f.pos.add(f.dir.clone().multiply(SPEED));
        }

        Location at = toLoc(f);
        f.world.spawnParticle(Particle.CRIT, at, 2, 0.1, 0.1, 0.1, 0);

        for (Entity ent : f.world.getNearbyEntities(at, 0.9, 0.9, 0.9,
                en -> en instanceof LivingEntity && !en.equals(p))) {
            if (!f.hit.add(ent.getUniqueId())) continue;
            LivingEntity target = (LivingEntity) ent;
            Tier tier = computeTier(p.getUniqueId(), kills.getOrDefault(p.getUniqueId(), 0));
            // Passing the thrower as the source makes kills count for them.
            target.damage(tier.damage, p);
            target.setVelocity(f.dir.clone().multiply(0.5).setY(0.25));
            if (tier == Tier.GOD) applyGodAbility(p, target);
        }
    }

    private void finishFlight(Flight f, boolean returned) {
        flights.remove(f.thrower.getUniqueId());
        if (f.task != null) f.task.cancel();
        if (returned && f.thrower.isOnline() && !f.thrower.isDead()) {
            restoreDisc(f.thrower, f.slot);
        }
    }

    private Location toLoc(Flight f) {
        return new Location(f.world, f.pos.getX(), f.pos.getY(), f.pos.getZ());
    }

    /** Placeholder for the God disc's special ability. Fill in once the ability is decided. */
    private void applyGodAbility(Player thrower, LivingEntity victim) {
        // TODO
    }

    // ---------- Death, kills, upgrades ----------

    @EventHandler
    public void onDeath(PlayerDeathEvent e) {
        Player victim = e.getEntity();
        UUID vid = victim.getUniqueId();

        Flight f = flights.get(vid);
        if (f != null) finishFlight(f, false);

        e.getDrops().removeIf(this::isDisc); // discs never drop

        if (vid.equals(godHolder)) {
            godHolder = null;
            Bukkit.broadcastMessage("§dThe God Disc is available again!");
        }
        if (RESET_KILLS_ON_DEATH) kills.remove(vid);

        Player killer = victim.getKiller();
        if (killer == null || killer.equals(victim)) return;

        UUID kid = killer.getUniqueId();
        int before = kills.getOrDefault(kid, 0);
        int after = before + 1;
        kills.put(kid, after);

        Tier oldTier = computeTier(kid, before);

        if (after >= GOD_KILLS && godHolder == null) {
            godHolder = kid;
            Bukkit.broadcastMessage("§d" + killer.getName() + " has the God Disc!");
        }

        Tier newTier = computeTier(kid, after);
        if (newTier != oldTier) {
            int slot = findDiscSlot(killer);
            if (slot >= 0) {
                killer.getInventory().setItem(slot, createDisc(newTier));
            } // if the disc is in the air, it comes back at the new tier
            killer.sendMessage("§aYour disc upgraded to " + newTier.name() + "!");
        } else {
            killer.sendMessage("§7Kills: " + after);
        }
    }
}

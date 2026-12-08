package ru.vanilika.lock;

import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

import java.io.File;
import java.io.IOException;
import java.util.*;

/** Данные приватов, друзья, связь с плагином поселений */
public class LockManager {

    private final VanilikaLock plugin;
    private final Map<String, Lock> locks = new HashMap<>();
    private final Map<UUID, Set<UUID>> trusted = new HashMap<>();
    private final Map<UUID, Set<String>> settlementOf = new HashMap<>();
    private long lastLink = 0;

    public LockManager(VanilikaLock plugin) {
        this.plugin = plugin;
    }

    // ====================== типы блоков ======================

    /** Какие блоки можно защитить */
    public static boolean protectable(Material m) {
        return m == Material.CHEST || m == Material.TRAPPED_CHEST || m == Material.BARREL
                || m == Material.HOPPER || m == Material.DISPENSER || m == Material.DROPPER
                || m == Material.FURNACE || m == Material.BLAST_FURNACE || m == Material.SMOKER
                || m == Material.BREWING_STAND || m == Material.CRAFTER || m.name().endsWith("SHULKER_BOX");
    }

    /** Для каких блоков есть меню с кнопками прямо внутри хранилища */
    public static boolean proxySupported(Material m) {
        return m == Material.CHEST || m == Material.TRAPPED_CHEST || m == Material.BARREL || m.name().endsWith("SHULKER_BOX");
    }

    private static BlockFace cw(BlockFace f) {
        return switch (f) {
            case NORTH -> BlockFace.EAST;
            case EAST -> BlockFace.SOUTH;
            case SOUTH -> BlockFace.WEST;
            default -> BlockFace.NORTH;
        };
    }

    private static BlockFace ccw(BlockFace f) {
        return switch (f) {
            case NORTH -> BlockFace.WEST;
            case WEST -> BlockFace.SOUTH;
            case SOUTH -> BlockFace.EAST;
            default -> BlockFace.NORTH;
        };
    }

    /** Вторая половина двойного сундука или null */
    public static Block partner(Block b) {
        Material m = b.getType();
        if (m != Material.CHEST && m != Material.TRAPPED_CHEST) return null;
        if (!(b.getBlockData() instanceof org.bukkit.block.data.type.Chest cd)) return null;
        if (cd.getType() == org.bukkit.block.data.type.Chest.Type.SINGLE) return null;
        BlockFace dir = cd.getType() == org.bukkit.block.data.type.Chest.Type.LEFT ? cw(cd.getFacing()) : ccw(cd.getFacing());
        Block o = b.getRelative(dir);
        return o.getType() == m ? o : null;
    }

    public static String key(Block b) {
        return b.getWorld().getName() + ":" + b.getX() + ":" + b.getY() + ":" + b.getZ();
    }

    // ====================== доступ к защитам ======================

    public Lock lockAt(Block b) {
        Lock l = locks.get(key(b));
        if (l != null) return l;
        Block p = partner(b);
        return p == null ? null : locks.get(key(p));
    }

    public Collection<Lock> all() {
        return locks.values();
    }

    public long countOwned(UUID owner) {
        long n = 0;
        for (Lock l : locks.values()) if (l.owner.equals(owner)) n++;
        return n;
    }

    public Lock create(Player owner, Block b, Mode mode) {
        Lock l = new Lock(b.getWorld().getName(), b.getX(), b.getY(), b.getZ(), owner.getUniqueId(), owner.getName(), mode);
        locks.put(l.key(), l);
        save();
        return l;
    }

    public Lock createFor(UUID owner, String ownerName, Block b, Mode mode) {
        Lock l = new Lock(b.getWorld().getName(), b.getX(), b.getY(), b.getZ(), owner, ownerName, mode);
        locks.put(l.key(), l);
        save();
        return l;
    }

    /** Блок убирается: защита остаётся у второй половины двойного сундука, иначе удаляется */
    public void onBlockRemoved(Block b) {
        Lock l = locks.get(key(b));
        if (l == null) return;
        locks.remove(key(b));
        Block p = partner(b);
        if (p != null) {
            l.world = p.getWorld().getName();
            l.x = p.getX();
            l.y = p.getY();
            l.z = p.getZ();
            locks.put(l.key(), l);
        }
        save();
    }

    /** Убрать запись ровно на этом блоке (например, когда на старом месте поставили новый сундук) */
    public void removeExact(Block b) {
        if (locks.remove(key(b)) != null) save();
    }

    public void removeAt(Block b) {
        Lock l = lockAt(b);
        if (l == null) return;
        locks.remove(l.key());
        save();
    }

    // ====================== друзья ======================

    public Set<UUID> trusted(UUID owner) {
        return trusted.computeIfAbsent(owner, k -> new LinkedHashSet<>());
    }

    // ====================== кто может открыть ======================

    public boolean canOpen(Player p, Lock l) {
        if (p.hasPermission("vanilikalock.bypass")) return true;
        UUID id = p.getUniqueId();
        if (l.owner.equals(id)) return true;
        if (trusted.getOrDefault(l.owner, Set.of()).contains(id)) return true;
        return switch (l.mode) {
            case PUBLIC -> true;
            case SETTLEMENT -> sharesSettlement(l.owner, id);
            default -> false;
        };
    }

    public boolean sameOwnerOrTrusted(UUID a, UUID b) {
        return a.equals(b) || trusted.getOrDefault(a, Set.of()).contains(b) || trusted.getOrDefault(b, Set.of()).contains(a);
    }

    // ====================== связь с поселениями ======================

    public boolean sharesSettlement(UUID a, UUID b) {
        long now = System.currentTimeMillis();
        if (now - lastLink > 20_000) refreshLink();
        Set<String> sa = settlementOf.get(a);
        Set<String> sb = settlementOf.get(b);
        if (sa == null || sb == null) return false;
        for (String s : sa) if (sb.contains(s)) return true;
        return false;
    }

    public boolean inAnySettlement(UUID id) {
        long now = System.currentTimeMillis();
        if (now - lastLink > 20_000) refreshLink();
        Set<String> s = settlementOf.get(id);
        return s != null && !s.isEmpty();
    }

    public void refreshLink() {
        lastLink = System.currentTimeMillis();
        settlementOf.clear();
        String path = plugin.getConfig().getString("settlement-data-file", "SettlementPlugin/data.yml");
        File f = new File(plugin.getDataFolder().getParentFile(), path);
        if (!f.exists()) return;
        YamlConfiguration y = YamlConfiguration.loadConfiguration(f);
        ConfigurationSection root = y.getConfigurationSection("settlements");
        if (root == null) return;
        for (String key : root.getKeys(false)) {
            ConfigurationSection c = root.getConfigurationSection(key);
            if (c == null) continue;
            try {
                String owner = c.getString("owner");
                if (owner != null) settlementOf.computeIfAbsent(UUID.fromString(owner), k -> new HashSet<>()).add(key);
                ConfigurationSection mem = c.getConfigurationSection("members");
                if (mem != null) {
                    for (String id : mem.getKeys(false)) {
                        settlementOf.computeIfAbsent(UUID.fromString(id), k -> new HashSet<>()).add(key);
                    }
                }
            } catch (IllegalArgumentException ignored) {
            }
        }
    }

    // ====================== файл ======================

    public void load() {
        locks.clear();
        trusted.clear();
        File f = new File(plugin.getDataFolder(), "locks.yml");
        if (!f.exists()) return;
        YamlConfiguration y = YamlConfiguration.loadConfiguration(f);
        for (Map<?, ?> m : y.getMapList("locks")) {
            try {
                Lock l = new Lock(String.valueOf(m.get("world")),
                        ((Number) m.get("x")).intValue(), ((Number) m.get("y")).intValue(), ((Number) m.get("z")).intValue(),
                        UUID.fromString(String.valueOf(m.get("owner"))), String.valueOf(m.get("owner-name")),
                        Mode.from(String.valueOf(m.get("mode"))));
                locks.put(l.key(), l);
            } catch (Exception ignored) {
            }
        }
        ConfigurationSection t = y.getConfigurationSection("trusted");
        if (t != null) {
            for (String k : t.getKeys(false)) {
                try {
                    Set<UUID> set = new LinkedHashSet<>();
                    for (String s : t.getStringList(k)) set.add(UUID.fromString(s));
                    trusted.put(UUID.fromString(k), set);
                } catch (IllegalArgumentException ignored) {
                }
            }
        }
    }

    public void save() {
        YamlConfiguration y = new YamlConfiguration();
        List<Map<String, Object>> list = new ArrayList<>();
        for (Lock l : locks.values()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("world", l.world);
            m.put("x", l.x);
            m.put("y", l.y);
            m.put("z", l.z);
            m.put("owner", l.owner.toString());
            m.put("owner-name", l.ownerName);
            m.put("mode", l.mode.name());
            list.add(m);
        }
        y.set("locks", list);
        for (Map.Entry<UUID, Set<UUID>> e : trusted.entrySet()) {
            List<String> ids = new ArrayList<>();
            for (UUID u : e.getValue()) ids.add(u.toString());
            y.set("trusted." + e.getKey(), ids);
        }
        try {
            y.save(new File(plugin.getDataFolder(), "locks.yml"));
        } catch (IOException ex) {
            plugin.getLogger().severe("Не удалось сохранить locks.yml: " + ex.getMessage());
        }
    }
}

package ru.vanilika.lock;

import java.util.UUID;

public class Lock {

    public String world;
    public int x, y, z;
    public final UUID owner;
    public String ownerName;
    public Mode mode;

    public Lock(String world, int x, int y, int z, UUID owner, String ownerName, Mode mode) {
        this.world = world;
        this.x = x;
        this.y = y;
        this.z = z;
        this.owner = owner;
        this.ownerName = ownerName;
        this.mode = mode;
    }

    public String key() {
        return world + ":" + x + ":" + y + ":" + z;
    }
}

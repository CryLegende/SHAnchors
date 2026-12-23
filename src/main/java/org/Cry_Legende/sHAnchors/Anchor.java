package org.Cry_Legende.sHAnchors;

import org.bukkit.DyeColor;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;

import java.lang.ref.Reference;
import java.lang.ref.WeakReference;
import java.util.Locale;
import java.util.UUID;

/**
 * Une ancre posée : son bloc (fixe) et ses réglages (accès, orientation à l'arrivée, nom, couleur). Les réglages se changent
 * depuis le menu ; {@link AnchorStore#changed()} les fait ensuite enregistrer.
 */
final class Anchor {

    private final UUID id;
    // Comme Location : un monde déchargé n'est pas retenu en mémoire par ses ancres
    private final Reference<World> world;
    private final String worldKey;
    private final int x;
    private final int y;
    private final int z;
    private final ChunkKey chunk;
    private volatile boolean islandOnly;
    private volatile Orientation orientation;
    private volatile float yaw;
    private volatile String name;
    private volatile DyeColor color;

    Anchor(UUID id, World world, int x, int y, int z, boolean islandOnly, Orientation orientation, float yaw, String name, DyeColor color) {
        this.id = id;
        this.world = new WeakReference<>(world);
        this.worldKey = world.getKey().toString();
        this.x = x;
        this.y = y;
        this.z = z;
        this.chunk = new ChunkKey(world.getUID(), x >> 4, z >> 4);
        this.islandOnly = islandOnly;
        this.orientation = orientation == null ? Orientation.DEFAULT : orientation;
        this.yaw = yaw;
        this.name = name;
        this.color = color;
    }

    /** Ancre qu'un joueur vient de poser : ouverte à tous, orientation du joueur, sans nom ni couleur. */
    static Anchor placed(Block block) {
        return new Anchor(UUID.randomUUID(), block.getWorld(), block.getX(), block.getY(), block.getZ(), false,
            Orientation.DEFAULT, 0f, null, null);
    }

    UUID id() {
        return id;
    }

    /** Monde de l'ancre, null s'il a été déchargé depuis. */
    World world() {
        return world.get();
    }

    /** Clé du monde (minecraft:superiorworld), gardée pour l'enregistrement même si le monde est déchargé. */
    String worldKey() {
        return worldKey;
    }

    int x() {
        return x;
    }

    int y() {
        return y;
    }

    int z() {
        return z;
    }

    ChunkKey chunk() {
        return chunk;
    }

    /** Coin du bloc de l'ancre (copie neuve à chaque appel), monde null s'il a été déchargé. */
    Location location() {
        return new Location(world(), x, y, z);
    }

    /** Bloc de l'ancre, null si son monde a été déchargé. Ne lire son type qu'avec {@link #chunkLoaded()}. */
    Block block() {
        World w = world();
        return w == null ? null : w.getBlockAt(x, y, z);
    }

    boolean isAt(Block block) {
        return block.getX() == x && block.getY() == y && block.getZ() == z && block.getWorld().getUID().equals(chunk.world());
    }

    /** Le chunk de l'ancre est en mémoire : lire son bloc ne charge rien. */
    boolean chunkLoaded() {
        World w = world();
        return w != null && w.isChunkLoaded(x >> 4, z >> 4);
    }

    double distance(Anchor other) {
        double dx = other.x - x;
        double dy = other.y - y;
        double dz = other.z - z;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    boolean isIslandOnly() {
        return islandOnly;
    }

    void setIslandOnly(boolean islandOnly) {
        this.islandOnly = islandOnly;
    }

    Orientation orientation() {
        return orientation;
    }

    /** Angle (yaw) noté avec {@link Orientation#CUSTOM}. */
    float customYaw() {
        return yaw;
    }

    void setOrientation(Orientation orientation, float yaw) {
        this.orientation = orientation;
        this.yaw = yaw;
    }

    /** Nom donné par les joueurs, null sans nom. */
    String name() {
        return name;
    }

    void setName(String name) {
        this.name = name;
    }

    /** Couleur choisie pour la paire (la même sur l'ancre liée, voir {@link AnchorStore#setColor}), null sans choix. */
    DyeColor color() {
        return color;
    }

    void setColor(DyeColor color) {
        this.color = color;
    }

    static DyeColor parseColor(Object raw) {
        if (raw == null) return null;
        try {
            return DyeColor.valueOf(String.valueOf(raw).trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}

/** Un chunk d'un monde, clé de l'index des ancres par chunk. */
record ChunkKey(UUID world, int x, int z) {
}

/** Direction dans laquelle regarde le joueur qui arrive sur l'ancre. */
enum Orientation {
    /** Il garde la direction qu'il avait au départ. */
    DEFAULT(0f),
    NORTH(180f),
    EAST(-90f),
    SOUTH(0f),
    WEST(90f),
    /** Un angle choisi dans le menu (clic droit sur la boussole), noté avec l'ancre. */
    CUSTOM(0f);

    private final float yaw;

    Orientation(float yaw) {
        this.yaw = yaw;
    }

    float yaw() {
        return yaw;
    }

    /** Clic gauche dans le menu : direction du joueur, nord, est, sud, ouest, puis de nouveau direction du joueur. */
    Orientation next() {
        return switch (this) {
            case DEFAULT -> NORTH;
            case NORTH -> EAST;
            case EAST -> SOUTH;
            case SOUTH -> WEST;
            case WEST, CUSTOM -> DEFAULT;
        };
    }

    static Orientation parse(Object raw) {
        if (raw == null) return DEFAULT;
        try {
            return valueOf(String.valueOf(raw).trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return DEFAULT;
        }
    }
}

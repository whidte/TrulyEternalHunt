package com.whidte.trulyeternalhunt.compat;

import com.whidte.trulyeternalhunt.config.Config;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.OwnableEntity;
import net.minecraft.world.entity.player.Player;
import org.jetbrains.annotations.Nullable;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Numeric-only soft integration with Echo Warrior (1.21.1 / NeoForge).
 *
 * <p>Echo Warrior registers its summoned heroes in TBF as <em>display mirrors</em>: the file is
 * {@code <world>/trulybestfriends/<ownerUuid>/<entryId>.nbt}, where {@code entryId} is derived from
 * the summoner binding, not from the live entity UUID. Its own lifecycle (fuel, summoner generation,
 * dismissal, re-summon) stays authoritative, and it explicitly refuses TBF's snapshot restore and
 * TBF's healing for those entries. That is why {@link TbfPets#isTbfPetOf} can never match them.</p>
 *
 * <p>This class therefore recognises a hero the only way that does not depend on TBF internals: by
 * Echo Warrior's own public interface, whose {@code getOwnerUuid()} is the current controller. The
 * interface is version-specific (1.21.1 ships it in {@code compat.entity} with a version suffix), so
 * every known name is probed at class-load time. No compile-time dependency, no mixin, no reflection
 * into its save data — just one interface check and one cached method handle, so this mod still
 * builds and loads without Echo Warrior.</p>
 *
 * <p>Everything here is limited to numbers (damage / resistance / size). Pet bones, TBF's revive
 * lock and TBF's healing are deliberately excluded: they assume TBF owns the pet's lifecycle, which
 * is not true for these heroes.</p>
 */
public final class EchoWarriorCompat {
    public static final String MOD_ID = "echo_warrior";
    private static final String ECHO_ENTITY_SUFFIX = "_echo";

    /**
     * Known locations of Echo Warrior's hero interface, newest build layout first. At most one of
     * them exists in a given jar; the rest simply fail to load and are skipped.
     */
    private static final String[] ENTITY_INTERFACES = {
            "com.yuriscat.echowarrior.compat.entity.EchoWarriorEntity1211",
            "com.yuriscat.echowarrior.compat.entity.EchoWarriorEntity1201",
            "com.yuriscat.echowarrior.entity.EchoWarriorEntity"
    };

    private record Api(Class<?> type, @Nullable MethodHandle ownerUuid) {
    }

    private static final Api[] APIS = loadApis();
    private static volatile boolean installed;

    private EchoWarriorCompat() {
    }

    /** Called once from the mod constructor; never reads the config there (it may not be loaded yet). */
    public static void setInstalled(boolean value) {
        installed = value;
    }

    private static Api[] loadApis() {
        List<Api> apis = new ArrayList<>();
        ClassLoader loader = EchoWarriorCompat.class.getClassLoader();
        for (String name : ENTITY_INTERFACES) {
            try {
                Class<?> type = Class.forName(name, false, loader);
                apis.add(new Api(type, findOwnerUuid(type)));
            } catch (Throwable ignored) {
                // Not this build's layout.
            }
        }
        return apis.toArray(new Api[0]);
    }

    @Nullable
    private static MethodHandle findOwnerUuid(Class<?> type) {
        try {
            return MethodHandles.publicLookup()
                    .findVirtual(type, "getOwnerUuid", MethodType.methodType(UUID.class));
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** True for an Echo Warrior hero, whoever currently controls it. */
    public static boolean isEchoWarrior(Entity entity) {
        // Cheapest possible bail-out: without the mod there is nothing to recognise, and this runs
        // for every living entity on several tick paths.
        if (!installed || entity instanceof Player) {
            return false;
        }
        for (Api api : APIS) {
            if (api.type().isInstance(entity)) {
                return true;
            }
        }
        if (APIS.length > 0) {
            // Some interface loaded, but this entity implements none of them.
            return false;
        }
        // Fallback for a renamed package: echo_warrior:*_echo with an owner field.
        ResourceLocation id = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType());
        return id != null
                && MOD_ID.equals(id.getNamespace())
                && id.getPath().endsWith(ECHO_ENTITY_SUFFIX)
                && entity instanceof OwnableEntity ownable
                && ownable.getOwnerUUID() != null;
    }

    /** Current controller of a hero, or {@code null} for anything else (and when the feature is off). */
    @Nullable
    public static UUID ownerUuidOf(Entity entity) {
        // Type check first: it is one instanceof and lets every ordinary mob bail out before the
        // config lookups below (this runs from the per-tick owner resolution).
        if (!isEchoWarrior(entity) || !enabled()) {
            return null;
        }
        for (Api api : APIS) {
            if (!api.type().isInstance(entity)) {
                continue;
            }
            if (api.ownerUuid() != null) {
                try {
                    return (UUID) api.ownerUuid().invoke(entity);
                } catch (Throwable ignored) {
                    // fall back to the vanilla interface below
                }
            }
        }
        return entity instanceof OwnableEntity ownable ? ownable.getOwnerUUID() : null;
    }

    /** True when this hero belongs to the player and the numeric soft integration is enabled. */
    public static boolean isPetOf(ServerPlayer player, Entity entity) {
        UUID owner = ownerUuidOf(entity);
        return owner != null && owner.equals(player.getUUID());
    }

    private static boolean enabled() {
        return installed && Config.ENABLED.get() && Config.ENABLE_ECHO_WARRIOR.get();
    }
}

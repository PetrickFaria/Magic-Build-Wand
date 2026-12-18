package io.github.petrickfaria.buildwand;

import net.minecraft.world.entity.player.Player;

final class Experience {
    private Experience() {}

    static long atLevel(long level) {
        if (level <= 16) return level * (level + 6);
        if (level <= 31) return (5 * level * level - 81 * level + 720) / 2;
        return (9 * level * level - 325 * level + 4440) / 2;
    }

    static int available(Player player) {
        return (int) Math.min(Integer.MAX_VALUE, atLevel(player.experienceLevel)
            + Math.round(player.experienceProgress * player.getXpNeededForNextLevel()));
    }

    static void change(Player player, int points) {
        int total = (int) Math.max(0, Math.min(Integer.MAX_VALUE, (long) available(player) + points));
        int lo = 0, hi = 32_768;
        while (lo + 1 < hi) {
            int middle = (lo + hi) / 2;
            if (atLevel(middle) <= total) lo = middle;
            else hi = middle;
        }
        player.experienceLevel = lo;
        player.experienceProgress = (total - atLevel(lo)) / (float) player.getXpNeededForNextLevel();
        player.totalExperience = total;
        player.giveExperiencePoints(0);
    }

    static void repair(Player player) {
        var stack = player.getMainHandItem();
        if (!(stack.getItem() instanceof WandItem)) return;
        int wear = WandItem.wear(stack);
        int cost = Math.min(available(player), (wear + 9) / 10);
        if (cost > 0) {
            change(player, -cost);
            WandItem.wear(stack, wear - cost * 10);
        }
    }
}

package io.github.petrickfaria.buildwand;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.NbtOps;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.SplittableRandom;

record MaterialPalette(boolean enabled, List<MaterialPalette.Entry> entries) {
    static final int SIZE = 9;
    private static final String KEY = "MaterialPalette";
    private static final Codec<MaterialPalette> CODEC = RecordCodecBuilder.create(i -> i.group(
        Codec.BOOL.fieldOf("Enabled").forGetter(MaterialPalette::enabled),
        Entry.CODEC.listOf(0, SIZE).fieldOf("Entries").forGetter(MaterialPalette::entries)
    ).apply(i, MaterialPalette::new));
    static final Entry EMPTY_ENTRY = new Entry(ItemStack.EMPTY, 0);
    static final MaterialPalette EMPTY = new MaterialPalette(false, List.of());

    record Entry(ItemStack stack, int weight) {
        static final Codec<Entry> CODEC = RecordCodecBuilder.create(i -> i.group(
            ItemStack.OPTIONAL_CODEC.fieldOf("Item").forGetter(Entry::stack),
            Codec.intRange(0, 100).fieldOf("Weight").forGetter(Entry::weight)
        ).apply(i, Entry::new));
    }

    MaterialPalette {
        entries = List.copyOf(entries);
    }

    static MaterialPalette read(ItemStack wand, HolderLookup.Provider registries) {
        return WandItem.data(wand).read(KEY, CODEC, registries.createSerializationContext(NbtOps.INSTANCE)).orElse(EMPTY);
    }

    void write(ItemStack wand, HolderLookup.Provider registries) {
        WandItem.updateData(wand, tag -> tag.store(KEY, CODEC, registries.createSerializationContext(NbtOps.INSTANCE), this));
    }

    Entry entry(int i) {
        return i < entries.size() ? entries.get(i) : EMPTY_ENTRY;
    }

    int total() {
        return entries.stream().mapToInt(Entry::weight).sum();
    }

    static boolean accepts(ItemStack stack, Level level) {
        return stack.getItem() instanceof BlockItem block && Materials.validMaterial(stack)
            && block.getBlock().isEnabled(level.enabledFeatures());
    }

    boolean valid(Level level) {
        return total() == 100 && entries.stream().allMatch(entry -> entry.weight == 0 || accepts(entry.stack, level));
    }

    static MaterialPalette active(Player player, ItemStack wand, Operation operation) {
        if (operation == Operation.DESTROY) return EMPTY;
        var palette = read(wand, player.level().registryAccess());
        if (!palette.enabled || !palette.valid(player.level())) return EMPTY;
        // Repeated references share a single inventory budget and are shown once in the preview.
        var combined = new ArrayList<Entry>();
        for (var entry : palette.entries) {
            if (entry.weight == 0) continue;
            int index = 0;
            while (index < combined.size() && !Materials.matches(combined.get(index).stack, entry.stack)) index++;
            if (index == combined.size()) combined.add(entry);
            else combined.set(index, new Entry(entry.stack, combined.get(index).weight + entry.weight));
        }
        return new MaterialPalette(true, combined);
    }

    int[] available(Player player) {
        return entries.stream().mapToInt(entry -> Materials.available(player, entry.stack)).toArray();
    }

    int[] quotas(int total) {
        int[] result = new int[entries.size()], remainders = new int[entries.size()];
        int remaining = total;
        for (int i = 0; i < result.length; i++) {
            long product = (long) total * entries.get(i).weight;
            result[i] = (int) (product / 100);
            remainders[i] = (int) (product % 100);
            remaining -= result[i];
        }
        while (remaining-- > 0) {
            int best = 0;
            for (int i = 1; i < remainders.length; i++) if (remainders[i] > remainders[best]) best = i;
            result[best]++;
            remainders[best] = -1;
        }
        return result;
    }

    Assignment assign(int total, BlockPos origin, WandSettings settings) {
        // Seed only with stable selection inputs, never player facing or camera position.
        long shape = settings.mode().ordinal() | (long) settings.operation().ordinal() << 4
            | (long) settings.planes() << 6 | (long) settings.tips() << 9
            | (long) settings.extension().ordinal() << 13 | (settings.hollow() ? 1L << 15 : 0);
        return new Assignment(quotas(total), total, origin.asLong() ^ (shape * 0x9E3779B97F4A7C15L));
    }

    static final class Assignment {
        private final int[] left;
        private final SplittableRandom random;
        private int remaining;

        Assignment(int[] quotas, int total, long seed) {
            left = Arrays.copyOf(quotas, quotas.length);
            remaining = total;
            random = new SplittableRandom(seed);
        }

        int next() {
            int draw = random.nextInt(remaining--);
            int index = 0;
            while (draw >= left[index]) draw -= left[index++];
            left[index]--;
            return index;
        }
    }
}

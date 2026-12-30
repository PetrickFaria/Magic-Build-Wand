package io.github.petrickfaria.buildwand;

import com.mojang.logging.LogUtils;
import com.mojang.serialization.Dynamic;
import net.minecraft.SharedConstants;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.ItemTags;
import net.minecraft.util.ProblemReporter;
import net.minecraft.util.datafix.DataFixers;
import net.minecraft.util.datafix.fixes.References;
import net.minecraft.world.Container;
import net.minecraft.world.ContainerHelper;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

final class WandTools extends SimpleContainer {
    static final int COUNT = 3;
    private static final String LEGACY = "Tools", SLOTS = "ToolSlots", OVERFLOW = "Overflow";
    private static final String RETURN_PENDING = "ReturnTools";
    private static final int MANUAL = -1;
    private static final int MAIN_START = Inventory.getSelectionSize(), MAIN_END = Inventory.INVENTORY_SIZE;
    private final int[] origins = new int[COUNT];
    private final List<ItemStack> overflow = new ArrayList<>();
    private boolean legacy;

    static WandTools forPlayer(ServerPlayer player, ItemStack wand) {
        return player.containerMenu instanceof WandMenu menu && menu.wand() == wand
            ? menu.tools() : new WandTools(wand, player.level().registryAccess());
    }

    static boolean needsRecovery(ItemStack wand) {
        var data = wand.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY);
        return data.contains(LEGACY) || data.contains(OVERFLOW);
    }

    static boolean returnPending(ItemStack wand) {
        return wand.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).contains(RETURN_PENDING);
    }

    static void deferReturn(ItemStack wand) {
        WandItem.updateData(wand, tag -> tag.putBoolean(RETURN_PENDING, true));
    }

    static void clearPendingReturn(ItemStack wand) {
        if (returnPending(wand)) WandItem.updateData(wand, tag -> tag.remove(RETURN_PENDING));
    }

    static void settleReturn(ServerPlayer player, ItemStack wand, WandTools tools) {
        if (WandSettings.read(wand).operation() != Operation.DESTROY) tools.returnAutomatic(player.getInventory());
        clearPendingReturn(wand);
    }

    static CompoundTag snapshot(ItemStack wand) {
        var data = WandItem.data(wand);
        return data.getCompound(SLOTS).orElseGet(() -> data.getCompound(LEGACY).orElse(null));
    }

    WandTools() {
        super(COUNT);
        Arrays.fill(origins, MANUAL);
    }

    WandTools(ItemStack wand, HolderLookup.Provider registries) {
        this();
        var data = WandItem.data(wand);
        var saved = data.getCompound(SLOTS).orElse(null);
        legacy = saved == null && data.contains(LEGACY);
        try (var problems = new ProblemReporter.ScopedCollector(LogUtils.getLogger())) {
            var input = TagValueInput.create(problems, registries, data);
            overflow.addAll(input.read(OVERFLOW, ItemStack.CODEC.listOf()).orElse(List.of()));
            if (legacy) {
                loadLegacy(data.getCompoundOrEmpty(LEGACY), registries, problems);
            } else if (saved != null) {
                ContainerHelper.loadAllItems(TagValueInput.create(problems, registries, saved), getItems());
                for (int slot = 0; slot < COUNT; slot++) {
                    int source = saved.getIntOr("Origin" + slot, MANUAL);
                    if (source >= MAIN_START && source < MAIN_END && !getItem(slot).isEmpty()) origins[slot] = source;
                }
            }
        }
        addListener(container -> save(wand, registries));
    }

    private void loadLegacy(CompoundTag saved, HolderLookup.Provider registries, ProblemReporter problems) {
        for (var entry : saved.getListOrEmpty("Items")) {
            if (entry instanceof CompoundTag item && item.contains("Count")) {
                // Vanilla does not upgrade item stacks nested in a wand's custom data.
                var upgraded = DataFixers.getDataFixer().update(References.ITEM_STACK, new Dynamic<>(NbtOps.INSTANCE, item),
                    3120, SharedConstants.getCurrentVersion().dataVersion().version()).getValue();
                if (upgraded instanceof CompoundTag converted) {
                    byte slot = item.getByteOr("Slot", (byte) -1);
                    item.remove("Count");
                    item.remove("tag");
                    item.merge(converted);
                    item.putByte("Slot", slot);
                }
            }
        }
        var previous = new SimpleContainer(9);
        ContainerHelper.loadAllItems(TagValueInput.create(problems, registries, saved), previous.getItems());
        for (ItemStack stack : previous.getItems()) {
            if (stack.isEmpty()) continue;
            for (int slot = 0; slot < COUNT; slot++) {
                if (getItem(slot).isEmpty() && canPlaceItem(slot, stack)) {
                    getItems().set(slot, stack.split(1));
                    break;
                }
            }
            if (!stack.isEmpty()) overflow.add(stack);
        }
    }

    private void save(ItemStack wand, HolderLookup.Provider registries) {
        try (var problems = new ProblemReporter.ScopedCollector(LogUtils.getLogger())) {
            var output = TagValueOutput.createWithContext(problems, registries);
            var slots = output.child(SLOTS);
            ContainerHelper.saveAllItems(slots, getItems());
            for (int slot = 0; slot < COUNT; slot++) {
                if (getItem(slot).isEmpty()) origins[slot] = MANUAL;
                if (origins[slot] != MANUAL) slots.putInt("Origin" + slot, origins[slot]);
            }
            if (!overflow.isEmpty()) output.store(OVERFLOW, ItemStack.CODEC.listOf(), overflow);
            var saved = output.buildResult();
            WandItem.updateData(wand, tag -> {
                tag.remove(LEGACY);
                tag.remove(OVERFLOW);
                tag.remove(SLOTS);
                tag.merge(saved);
            });
            legacy = false;
        }
    }

    static boolean accepts(ItemStack stack) {
        return stack.is(ItemTags.PICKAXES) || stack.is(ItemTags.SHOVELS) || stack.is(ItemTags.AXES);
    }

    static boolean matches(int slot, ItemStack stack) {
        return switch (slot) {
            case 0 -> stack.is(ItemTags.PICKAXES);
            case 1 -> stack.is(ItemTags.SHOVELS);
            case 2 -> stack.is(ItemTags.AXES);
            default -> false;
        };
    }

    @Override public boolean canPlaceItem(int slot, ItemStack stack) { return matches(slot, stack); }
    @Override public int getMaxStackSize() { return 1; }

    void manual(int slot, ItemStack stack, ItemStack old) {
        if (stack != old) origins[slot] = MANUAL;
    }

    static int firstTool(Container inventory, int category) {
        for (int i = MAIN_START; i < MAIN_END; i++) {
            if (matches(category, inventory.getItem(i))) return i;
        }
        return -1;
    }

    void takeTools(Inventory inventory) {
        for (int slot = 0; slot < COUNT; slot++) fill(slot, inventory);
    }

    void fill(int slot, Inventory inventory) {
        if (!getItem(slot).isEmpty()) return;
        int source = firstTool(inventory, slot);
        if (source < 0) return;
        var tool = inventory.removeItem(source, 1);
        origins[slot] = source;
        setItem(slot, tool);
        inventory.setChanged();
    }

    private static int freeSlot(Inventory inventory) {
        for (int i = MAIN_START; i < MAIN_END; i++) {
            if (inventory.getItem(i).isEmpty()) return i;
        }
        return -1;
    }

    void returnAutomatic(Inventory inventory) {
        // Reserve each available origin before putting tools with blocked origins elsewhere.
        for (int slot = 0; slot < COUNT; slot++) {
            int source = origins[slot];
            if (source != MANUAL && inventory.getItem(source).isEmpty()) returnTo(inventory, slot, source);
        }
        for (int slot = 0; slot < COUNT; slot++) {
            if (origins[slot] == MANUAL) continue;
            int target = freeSlot(inventory);
            if (target < 0) break;
            returnTo(inventory, slot, target);
        }
    }

    private void returnTo(Inventory inventory, int slot, int target) {
        inventory.setItem(target, removeItem(slot, 1));
        inventory.setChanged();
    }

    void recover(Inventory inventory) {
        boolean changed = legacy;
        while (!overflow.isEmpty()) {
            int target = freeSlot(inventory);
            if (target < 0) break;
            inventory.setItem(target, overflow.removeFirst());
            inventory.setChanged();
            changed = true;
        }
        if (changed) setChanged();
    }

    // A preview uses independent copies of the reserve tools so simulated wear never mutates the player.
    static SimpleContainer reserve(Inventory inventory) {
        var copy = new SimpleContainer(MAIN_END);
        for (int i = MAIN_START; i < MAIN_END; i++) {
            ItemStack stack = inventory.getItem(i);
            if (accepts(stack)) copy.setItem(i, stack.copy());
        }
        return copy;
    }

    static boolean sameReserve(SimpleContainer snapshot, Inventory inventory) {
        for (int i = MAIN_START; i < MAIN_END; i++) {
            ItemStack stack = inventory.getItem(i);
            if (!accepts(stack)) stack = ItemStack.EMPTY;
            if (!ItemStack.matches(snapshot.getItem(i), stack)) return false;
        }
        return true;
    }
}

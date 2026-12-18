package io.github.petrickfaria.buildwand;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.DataSlot;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.items.SlotItemHandler;
import net.minecraftforge.items.ItemStackHandler;

final class WandMenu extends AbstractContainerMenu {
    static final int HOLLOW = 13, SOLID = 14, LESS = 15, MORE = 16, REPAIR = 17, UNDO = 18, CANCEL = 19;
    private static final int TOOL_COUNT = 9;
    private static final int HOTBAR_START = TOOL_COUNT;
    private final int[] progressFields = new int[5];
    private final ItemStackHandler tools;
    private final Inventory inventory;
    private final int held;
    private final ItemStack original;
    private final boolean server;

    static WandMenu client(int id, Inventory inventory, FriendlyByteBuf input) {
        return new WandMenu(id, inventory, input.readUnsignedByte(), false);
    }

    WandMenu(int id, Inventory inventory, int held, boolean server) {
        super(BuildWand.MENU.get(), id);
        this.inventory = inventory;
        this.held = held;
        this.server = server;
        original = inventory.getItem(held);
        tools = server ? WandItem.tools(original) : new ItemStackHandler(TOOL_COUNT);
        for (int i = 0; i < TOOL_COUNT; i++) {
            addSlot(new SlotItemHandler(tools, i, WandLayout.slotLeft(i) + 3, WandLayout.TOOL_Y + 3) {
                @Override public boolean mayPlace(ItemStack stack) {
                    return !busy() && WandItem.accepts(stack) && super.mayPlace(stack);
                }
                @Override public boolean mayPickup(Player player) { return !busy() && super.mayPickup(player); }
            });
        }
        for (int i = 0; i < Inventory.getSelectionSize(); i++) {
            int index = i;
            addSlot(new Slot(inventory, i, WandLayout.slotLeft(i) + 3, WandLayout.HOTBAR_Y + 3) {
                @Override public boolean mayPlace(ItemStack stack) { return index != held; }
                @Override public boolean mayPickup(Player player) { return index != held; }
            });
        }
        for (int i = 0; i < progressFields.length; i++) {
            int field = i;
            addDataSlot(new DataSlot() {
                @Override public int get() {
                    if (!(inventory.player instanceof ServerPlayer player)) return progressFields[field];
                    // The menu protocol carries signed shorts. Send each large count in two parts.
                    var status = WandServer.progress(player);
                    return switch (field) {
                        case 0 -> busy() ? (status.undo() ? 2 : 1) : 0;
                        case 1 -> (short) status.processed();
                        case 2 -> status.processed() >>> 16;
                        case 3 -> (short) status.target();
                        case 4 -> status.target() >>> 16;
                        default -> throw new IllegalStateException("Unknown progress field");
                    };
                }

                @Override public void set(int value) { progressFields[field] = value; }
            });
        }
    }

    ItemStackHandler tools() { return tools; }

    WandServer.Progress progress() {
        if (inventory.player instanceof ServerPlayer player) return WandServer.progress(player);
        return new WandServer.Progress(progressFields[0] == 2, (progressFields[1] & 0xFFFF) | (progressFields[2] << 16),
            (progressFields[3] & 0xFFFF) | (progressFields[4] << 16));
    }

    ItemStack wand() { return server ? original : inventory.getItem(held); }

    boolean busy() {
        return inventory.player instanceof ServerPlayer player ? WandServer.busy(player) : progressFields[0] != 0;
    }

    @Override public boolean stillValid(Player player) {
        ItemStack stack = inventory.getItem(held);
        return player.isAlive() && inventory.selected == held && stack.getItem() instanceof WandItem
            && (!server || stack == original);
    }

    @Override public void clicked(int slot, int button, ClickType click, Player player) {
        if (!stillValid(player) || slot == HOTBAR_START + held || (click == ClickType.SWAP && button == held)) return;
        if (busy() && (slot >= 0 && slot < TOOL_COUNT || click == ClickType.QUICK_MOVE || click == ClickType.PICKUP_ALL)) return;
        super.clicked(slot, button, click, player);
    }

    @Override public ItemStack quickMoveStack(Player player, int index) {
        if (index < 0 || index >= slots.size() || index == HOTBAR_START + held || busy()) return ItemStack.EMPTY;
        Slot slot = slots.get(index);
        if (!slot.hasItem() || !slot.mayPickup(player)) return ItemStack.EMPTY;
        ItemStack stack = slot.getItem();
        ItemStack copy = stack.copy();
        if (index < TOOL_COUNT ? !moveItemStackTo(stack, HOTBAR_START, slots.size(), true)
            : !moveItemStackTo(stack, 0, TOOL_COUNT, false)) return ItemStack.EMPTY;
        if (stack.isEmpty()) slot.set(ItemStack.EMPTY);
        else slot.setChanged();
        slot.onTake(player, stack);
        return copy;
    }

    @Override public boolean clickMenuButton(Player player, int id) {
        if (!stillValid(player) || !(player instanceof ServerPlayer serverPlayer) || id < 0 || id > CANCEL) return false;
        if (id == CANCEL) {
            if (!busy()) return false;
            WandServer.cancel(serverPlayer);
            return true;
        }
        if (busy()) return false;
        switch (id) {
            case REPAIR -> Experience.repair(player);
            case UNDO -> WandServer.undo(serverPlayer);
            default -> changeSetting(id);
        }
        return true;
    }

    private void changeSetting(int id) {
        WandSettings old = WandSettings.read(wand());
        Operation operation = old.operation();
        ShapeMode mode = old.mode();
        int planes = old.planes();
        boolean hollow = old.hollow();
        int length = old.length();
        if (id < 3) operation = Operation.values()[id];
        else if (id < 10) mode = ShapeMode.values()[id - 3];
        else if (id < 13 && mode.planar()) {
            int updated = planes ^ (1 << (id - 10));
            if (updated != 0) planes = updated;
        } else if ((id == HOLLOW || id == SOLID) && mode.geometric()) hollow = id == HOLLOW;
        else if ((id == LESS || id == MORE) && mode == ShapeMode.DIRECTION) {
            length = Math.min(25, Math.max(1, length + (id == LESS ? -1 : 1)));
        }
        new WandSettings(operation, mode, planes, hollow, length).write(wand());
    }
}

package io.github.petrickfaria.buildwand;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.items.SlotItemHandler;

final class WandMenu extends AbstractContainerMenu {
    static final int HOLLOW = 13, SOLID = 14, LESS = 15, MORE = 16, REPAIR = 17, UNDO = 18;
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
        var tools = server ? WandItem.tools(original) : new net.minecraftforge.items.ItemStackHandler(9);
        for (int i = 0; i < 9; i++) {
            addSlot(new SlotItemHandler(tools, i, 11 + i * 25, 23) {
                @Override public boolean mayPlace(ItemStack stack) {
                    return !busy() && WandItem.accepts(stack) && super.mayPlace(stack);
                }
                @Override public boolean mayPickup(Player player) { return !busy() && super.mayPickup(player); }
            });
        }
        // Menu layout includes the normal player inventory, with only the active wand slot locked.
        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 9; col++) addSlot(new Slot(inventory, 9 + row * 9 + col, 11 + col * 25, 161 + 18 * row));
        }
        for (int i = 0; i < 9; i++) {
            int index = i;
            addSlot(new Slot(inventory, i, 11 + i * 25, 219) {
                @Override public boolean mayPlace(ItemStack stack) { return index != held; }
                @Override public boolean mayPickup(Player player) { return index != held; }
            });
        }
    }

    ItemStack wand() { return server ? original : inventory.getItem(held); }

    private boolean busy() {
        return inventory.player instanceof ServerPlayer player && WandServer.busy(player);
    }

    @Override public boolean stillValid(Player player) {
        ItemStack stack = inventory.getItem(held);
        return player.isAlive() && inventory.selected == held && stack.getItem() instanceof WandItem
            && (!server || stack == original);
    }

    @Override public void clicked(int slot, int button, ClickType click, Player player) {
        if (!stillValid(player) || slot == 36 + held || (click == ClickType.SWAP && button == held)) return;
        if (busy() && (slot >= 0 && slot < 9 || click == ClickType.QUICK_MOVE || click == ClickType.PICKUP_ALL)) return;
        super.clicked(slot, button, click, player);
    }

    @Override public ItemStack quickMoveStack(Player player, int index) {
        if (index < 0 || index >= slots.size() || index == 36 + held || busy()) return ItemStack.EMPTY;
        Slot slot = slots.get(index);
        if (!slot.hasItem() || !slot.mayPickup(player)) return ItemStack.EMPTY;
        ItemStack stack = slot.getItem();
        ItemStack copy = stack.copy();
        if (index < 9 ? !moveItemStackTo(stack, 9, 45, true) : !moveItemStackTo(stack, 0, 9, false)) return ItemStack.EMPTY;
        if (stack.isEmpty()) slot.set(ItemStack.EMPTY);
        else slot.setChanged();
        slot.onTake(player, stack);
        return copy;
    }

    @Override public boolean clickMenuButton(Player player, int id) {
        if (!stillValid(player) || !(player instanceof ServerPlayer serverPlayer) || id < 0 || id > UNDO || busy()) return false;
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

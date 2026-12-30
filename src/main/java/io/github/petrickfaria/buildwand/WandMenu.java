package io.github.petrickfaria.buildwand;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundSetPlayerInventoryPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.DataSlot;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;

final class WandMenu extends AbstractContainerMenu {
    static final int HOLLOW = 13, SOLID = 14, LESS = 15, MORE = 16, REPAIR = 17, UNDO = 18, CANCEL = 19;
    static final int FULL = 20, UPPER = 21, LOWER = 22;
    static final int FIRST_NEW_FORMAT = 23, LAST_NEW_FORMAT = 25, TIPS = 26, PREVIEW_INFO = 27, CYCLE_EXTENT = 28;
    private static final int TOOL_COUNT = WandTools.COUNT;
    private static final int HOTBAR_START = TOOL_COUNT;
    private static final int BUSY = 1, UNDOING = 2, WAND_IN_USE = 4;
    private final int[] progressFields = new int[17];
    private final WandTools tools;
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
        tools = server ? new WandTools(original, inventory.player.level().registryAccess()) : new WandTools();
        if (server && inventory.player instanceof ServerPlayer player && !wandInUse()) {
            if (WandTools.returnPending(original)) WandTools.settleReturn(player, original, tools);
            tools.recover(inventory);
        }
        for (int i = 0; i < TOOL_COUNT; i++) {
            int category = i;
            addSlot(new Slot(tools, i, WandLayout.toolLeft(i) + WandLayout.SLOT_INSET, WandLayout.TOOL_Y + WandLayout.SLOT_INSET) {
                @Override public void setByPlayer(ItemStack stack, ItemStack old) {
                    tools.manual(category, stack, old);
                    super.setByPlayer(stack, old);
                }
                @Override public boolean isHighlightable() { return false; }
                @Override public int getMaxStackSize() { return 1; }
                @Override public boolean mayPlace(ItemStack stack) {
                    return !wandInUse() && tools.canPlaceItem(category, stack) && super.mayPlace(stack);
                }
                @Override public boolean mayPickup(Player player) { return !wandInUse() && super.mayPickup(player); }
            });
        }
        for (int i = 0; i < Inventory.getSelectionSize(); i++) {
            int index = i;
            addSlot(new Slot(inventory, i, WandLayout.slotLeft(i) + WandLayout.SLOT_INSET, WandLayout.HOTBAR_Y + WandLayout.SLOT_INSET) {
                @Override public boolean isHighlightable() { return false; }
                @Override public boolean mayPlace(ItemStack stack) { return index != held; }
                @Override public boolean mayPickup(Player player) { return index != held; }
            });
        }
        for (int i = 0; i < progressFields.length; i++) {
            int field = i;
            addDataSlot(new DataSlot() {
                @Override public int get() {
                    if (!(inventory.player instanceof ServerPlayer player)) return progressFields[field];
                    var status = WandServer.progress(player);
                    if (field == 0) {
                        return (busy() ? BUSY : 0) | (status.undo() ? UNDOING : 0) | (wandInUse() ? WAND_IN_USE : 0);
                    }
                    // Inventory data packets carry signed shorts. Split each count into two fields.
                    int value = switch ((field - 1) / 2) {
                        case 0 -> status.processed();
                        case 1 -> status.target();
                        case 2 -> status.scan().checked();
                        case 3 -> status.scan().occupied();
                        case 4 -> status.scan().invalid();
                        case 5 -> status.scan().empty();
                        case 6 -> status.scan().pending();
                        case 7 -> status.scan().failed();
                        default -> throw new IllegalStateException("Unknown progress field");
                    };
                    return (field & 1) == 1 ? (short) value : (short) (value >> 16);
                }

                @Override public void set(int value) { progressFields[field] = value; }
            });
        }
    }

    WandTools tools() { return tools; }

    WandServer.Progress progress() {
        if (inventory.player instanceof ServerPlayer player) return WandServer.progress(player);
        return new WandServer.Progress((progressFields[0] & UNDOING) != 0, progressCount(1), progressCount(3),
            new WandServer.Scan(progressCount(5), progressCount(7), progressCount(9), progressCount(11), progressCount(13), progressCount(15)));
    }

    private int progressCount(int field) {
        return (progressFields[field] & 0xFFFF) | (progressFields[field + 1] << 16);
    }

    ItemStack wand() { return server ? original : inventory.getItem(held); }

    boolean busy() {
        return inventory.player instanceof ServerPlayer player ? WandServer.busy(player) : (progressFields[0] & BUSY) != 0;
    }

    boolean wandInUse() {
        return inventory.player instanceof ServerPlayer player ? WandServer.inUse(player, original)
            : (progressFields[0] & WAND_IN_USE) != 0;
    }

    @Override public boolean stillValid(Player player) {
        ItemStack stack = inventory.getItem(held);
        return player.isAlive() && inventory.getSelectedSlot() == held && stack.getItem() instanceof WandItem
            && (!server || stack == original);
    }

    @Override public void clicked(int slot, int button, ClickType click, Player player) {
        if (!stillValid(player) || slot == HOTBAR_START + held || (click == ClickType.SWAP && button == held)) return;
        if (wandInUse() && (slot >= 0 && slot < TOOL_COUNT || click == ClickType.QUICK_MOVE || click == ClickType.PICKUP_ALL)) return;
        super.clicked(slot, button, click, player);
    }

    @Override public ItemStack quickMoveStack(Player player, int index) {
        if (index < 0 || index >= slots.size() || index == HOTBAR_START + held || wandInUse()) return ItemStack.EMPTY;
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
        if (!stillValid(player) || !(player instanceof ServerPlayer serverPlayer) || id < 0 || id > CYCLE_EXTENT) return false;
        ShapeMode mode = WandSettings.read(wand()).mode();
        if (id >= FULL && id <= LOWER && (!mode.extent() || mode == ShapeMode.PYRAMID && id == FULL)) return false;
        if (id == TIPS && !mode.star() || id == CYCLE_EXTENT && mode != ShapeMode.STAR_3D) return false;
        if (id == PREVIEW_INFO) {
            boolean enabled = !WandItem.previewInfo(wand());
            WandItem.updateData(wand(), tag -> tag.putBoolean("PreviewInfo", enabled));
            syncWand(serverPlayer);
            return true;
        }
        if (id == CANCEL) {
            if (!busy()) return false;
            WandServer.cancel(serverPlayer);
            return true;
        }
        switch (id) {
            case REPAIR -> {
                if (wandInUse()) return false;
                Experience.repair(player);
            }
            case UNDO -> {
                if (busy()) return false;
                WandServer.undo(serverPlayer);
            }
            default -> changeSetting(serverPlayer, id);
        }
        return true;
    }

    private void changeSetting(ServerPlayer player, int id) {
        WandSettings old = WandSettings.read(wand());
        Operation operation = old.operation();
        ShapeMode mode = old.mode();
        int planes = old.planes();
        boolean hollow = old.hollow();
        int length = old.length();
        int tips = old.tips();
        Extension extension = old.extension();
        if (id < 3) operation = Operation.values()[id];
        else if (id < 10 || id >= FIRST_NEW_FORMAT && id <= LAST_NEW_FORMAT) {
            int index = id < 10 ? id - 3 : ShapeMode.PYRAMID.ordinal() + id - FIRST_NEW_FORMAT;
            var target = WandSettings.forMode(wand(), ShapeMode.values()[index]);
            mode = target.mode();
            hollow = target.hollow();
            extension = target.extension();
            planes = target.planes();
            tips = target.tips();
        } else if (id < 13 && mode.oriented()) {
            int mask = 1 << (id - 10);
            int updated = mode == ShapeMode.STAR_3D ? mask : planes ^ mask;
            if (updated != 0) planes = updated;
        } else if ((id == HOLLOW || id == SOLID) && mode.geometric()) hollow = id == HOLLOW;
        else if ((id == LESS || id == MORE) && mode == ShapeMode.DIRECTION) {
            length = Math.min(25, Math.max(1, length + (id == LESS ? -1 : 1)));
        } else if (id >= FULL && id <= LOWER) extension = Extension.values()[id - FULL];
        else if (id == CYCLE_EXTENT) extension = Extension.values()[(extension.ordinal() + 1) % Extension.values().length];
        else if (id == TIPS) tips = switch (tips) { case 4 -> 5; case 5 -> 6; case 6 -> 8; default -> 4; };
        var updated = new WandSettings(operation, mode, planes, hollow, length, extension, tips);
        if (updated.equals(old)) return;
        updated.write(wand());
        if (old.operation() != operation) {
            if (operation == Operation.DESTROY) {
                WandTools.clearPendingReturn(wand());
                tools.takeTools(inventory);
            } else if (old.operation() == Operation.DESTROY) WandServer.returnTools(player, wand(), tools);
        }
        syncWand(player);
    }

    void savePalette(ServerPlayer player, boolean enabled, int[] references, int[] weights) {
        if (!stillValid(player)) return;
        var previous = MaterialPalette.read(wand(), player.level().registryAccess());
        var entries = new ArrayList<MaterialPalette.Entry>(MaterialPalette.SIZE);
        for (int i = 0; i < MaterialPalette.SIZE; i++) {
            int ref = references[i], weight = weights[i];
            if (ref < -1 || ref >= MaterialPalette.SIZE + Inventory.INVENTORY_SIZE || weight > 100
                || ref == -1 && weight != 0) return;
            ItemStack stack = ref == -1 ? ItemStack.EMPTY : ref < MaterialPalette.SIZE ? previous.entry(ref).stack()
                : inventory.getItem(ref - MaterialPalette.SIZE);
            if (ref >= 0 && !MaterialPalette.accepts(stack, player.level())) {
                player.displayClientMessage(BuildWand.tr("palette_inventory_changed"), true);
                return;
            }
            entries.add(new MaterialPalette.Entry(stack.isEmpty() ? ItemStack.EMPTY : Materials.one(stack), weight));
        }
        var palette = new MaterialPalette(enabled, entries);
        if (enabled && !palette.valid(player.level())) return;
        palette.write(wand(), player.level().registryAccess());
        syncWand(player);
    }

    private void syncWand(ServerPlayer player) {
        // This also updates the client if the wand menu is closing.
        player.connection.send(new ClientboundSetPlayerInventoryPacket(held, wand().copy()));
    }
}

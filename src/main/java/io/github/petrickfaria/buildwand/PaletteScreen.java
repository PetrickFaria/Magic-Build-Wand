package io.github.petrickfaria.buildwand;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;

final class PaletteScreen extends Screen {
    private static final int WIDTH = 212, HEIGHT = 225;
    private static final int[] INVENTORY_ROWS = {9, 18, 27, 0};
    private final WandScreen parent;
    private final WandMenu menu;
    private final Inventory inventory;
    private final ItemStack[] items = new ItemStack[MaterialPalette.SIZE];
    private final int[] references = new int[MaterialPalette.SIZE];
    private final int[] weights = new int[MaterialPalette.SIZE];
    private Button toggle;
    private int x, y;
    private int selected = -1;
    private boolean enabled;
    private boolean rejected, saving;

    PaletteScreen(WandScreen parent, WandMenu menu, Inventory inventory) {
        super(BuildWand.tr("palette"));
        this.parent = parent;
        this.menu = menu;
        this.inventory = inventory;
        var palette = MaterialPalette.read(menu.wand(), inventory.player.level().registryAccess());
        enabled = palette.enabled();
        for (int i = 0; i < items.length; i++) {
            var entry = palette.entry(i);
            items[i] = entry.stack();
            references[i] = entry.stack().isEmpty() ? -1 : i;
            weights[i] = entry.weight();
        }
    }

    @Override protected void init() {
        x = (width - WIDTH) / 2;
        y = (height - HEIGHT) / 2;
        for (int i = 0; i < items.length; i++) {
            int index = i;
            var field = new EditBox(font, entryX(i) + 21, entryY(i) + 1, 28, 16, BuildWand.tr("palette_weight", i + 1));
            field.setMaxLength(3);
            field.setFilter(value -> value.isEmpty() || value.chars().allMatch(c -> c >= '0' && c <= '9')
                && Integer.parseInt(value) <= 100);
            field.setValue(Integer.toString(weights[i]));
            field.setResponder(value -> weights[index] = value.isEmpty() ? 0 : Integer.parseInt(value));
            addRenderableWidget(field);
        }
        toggle = addRenderableWidget(Button.builder(BuildWand.tr("palette_disabled"), b -> {
            enabled = !enabled;
            rejected = false;
        }).bounds(x + 7, y + 182, 97, 19).build());
        addRenderableWidget(Button.builder(BuildWand.tr("palette_finish"), b -> {
            if (saving || enabled && total() != 100) return;
            int[] saved = weights.clone();
            for (int i = 0; i < saved.length; i++) if (references[i] < 0) saved[i] = 0;
            rejected = false;
            saving = true;
            WandNetwork.savePalette(menu.containerId, enabled, references, saved);
        }).bounds(x + 108, y + 182, 97, 19).build());
    }

    void rejected(int menuId) {
        if (menuId != menu.containerId) return;
        saving = false;
        rejected = true;
    }

    private int entryX(int i) { return x + 12 + i % 3 * 64; }
    private int entryY(int i) { return y + 38 + i / 3 * 22; }
    private int inventoryX(int col) { return x + 16 + col * 20; }
    private int inventoryY(int row) { return y + 103 + row * 19; }

    private int total() {
        int sum = 0;
        for (int i = 0; i < items.length; i++) if (!items[i].isEmpty()) sum += weights[i];
        return sum;
    }

    @Override public boolean isPauseScreen() { return false; }

    @Override public void tick() {
        if (inventory.player.containerMenu != menu || !menu.stillValid(inventory.player)) minecraft.setScreen(null);
    }

    @Override public void onClose() {
        minecraft.setScreen(inventory.player.containerMenu == menu ? parent : null);
    }

    @Override public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        double mx = event.x(), my = event.y();
        for (int i = 0; i < items.length; i++) {
            if (!inside(mx, my, entryX(i), entryY(i))) continue;
            if (event.button() == 1) {
                items[i] = ItemStack.EMPTY;
                references[i] = -1;
            }
            selected = i;
            return true;
        }
        if (event.button() == 0 && selected >= 0) {
            for (int row = 0; row < INVENTORY_ROWS.length; row++) {
                for (int col = 0; col < 9; col++) {
                    if (!inside(mx, my, inventoryX(col), inventoryY(row))) continue;
                    int index = INVENTORY_ROWS[row] + col;
                    ItemStack stack = inventory.getItem(index);
                    if (MaterialPalette.accepts(stack, inventory.player.level())) {
                        items[selected] = Materials.one(stack);
                        references[selected] = MaterialPalette.SIZE + index;
                    }
                    return true;
                }
            }
        }
        return super.mouseClicked(event, doubleClick);
    }

    private static boolean inside(double mx, double my, int x, int y) {
        return mx >= x && mx < x + 18 && my >= y && my < y + 18;
    }

    @Override public void render(GuiGraphics graphics, int mouseX, int mouseY, float tick) {
        int total = total();
        toggle.active = !saving;
        toggle.setMessage(BuildWand.tr(enabled ? "palette_enabled" : "palette_disabled"));
        super.render(graphics, mouseX, mouseY, tick);
        if (enabled) {
            int left = toggle.getX(), top = toggle.getY();
            graphics.renderOutline(left + 1, top + 1, toggle.getWidth() - 2, toggle.getHeight() - 2, 0xFFB9DAA5);
            graphics.renderOutline(left + 2, top + 2, toggle.getWidth() - 4, toggle.getHeight() - 4, 0x805DA345);
        }
        graphics.drawCenteredString(font, title, x + WIDTH / 2, y + 7, 0xFFFFFFFF);
        graphics.drawCenteredString(font, BuildWand.tr("palette_hint"), x + WIDTH / 2, y + 19, 0xFFFFFFFF);
        String status = rejected ? "palette_inventory_changed" : enabled && total != 100
            ? "palette_invalid_total" : "palette_total";
        graphics.drawCenteredString(font, BuildWand.tr(status, total), x + WIDTH / 2, y + 207,
            rejected || enabled && total != 100 ? 0xFFFF8585 : total == 100 ? 0xFFA5E395 : 0xFFFFFFFF);
        ItemStack tooltip = ItemStack.EMPTY;
        for (int i = 0; i < items.length; i++) {
            slot(graphics, entryX(i), entryY(i), items[i], selected == i);
            graphics.drawString(font, "%", entryX(i) + 51, entryY(i) + 5, 0xFFFFFFFF, false);
            if (inside(mouseX, mouseY, entryX(i), entryY(i))) tooltip = items[i];
        }
        for (int row = 0; row < INVENTORY_ROWS.length; row++) {
            for (int col = 0; col < 9; col++) {
                int sx = inventoryX(col), sy = inventoryY(row);
                ItemStack stack = inventory.getItem(INVENTORY_ROWS[row] + col);
                slot(graphics, sx, sy, stack, selected >= 0 && inside(mouseX, mouseY, sx, sy)
                    && MaterialPalette.accepts(stack, inventory.player.level()));
                if (inside(mouseX, mouseY, sx, sy)) tooltip = stack;
            }
        }
        if (!tooltip.isEmpty()) graphics.setTooltipForNextFrame(font, tooltip, mouseX, mouseY);
    }

    @Override public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float tick) {
        renderTransparentBackground(graphics);
        graphics.fill(x, y, x + WIDTH, y + HEIGHT, 0xFF262626);
        graphics.fill(x + 1, y + 1, x + WIDTH - 1, y + HEIGHT - 1, 0xFF565656);
    }

    private void slot(GuiGraphics graphics, int x, int y, ItemStack stack, boolean highlight) {
        graphics.fill(x, y, x + 18, y + 18, highlight ? 0xFFBBDD96 : 0xFF303030);
        graphics.fill(x + 1, y + 1, x + 17, y + 17, 0xFF838383);
        if (!stack.isEmpty()) graphics.renderItem(stack, x + 1, y + 1);
    }
}

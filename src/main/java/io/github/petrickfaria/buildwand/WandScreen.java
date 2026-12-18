package io.github.petrickfaria.buildwand;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;

import java.util.Locale;

final class WandScreen extends AbstractContainerScreen<WandMenu> {
    private final Button[] buttons = new Button[19];

    WandScreen(WandMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
        imageWidth = 238;
        imageHeight = 239;
        titleLabelX = 10;
        titleLabelY = 9;
        inventoryLabelX = 10;
        inventoryLabelY = 150;
    }

    @Override protected void init() {
        super.init();
        for (Operation op : Operation.values()) {
            add(op.ordinal(), 8, 44 + 18 * op.ordinal(), 65, label(op));
        }
        for (ShapeMode mode : ShapeMode.values()) {
            int i = mode.ordinal();
            add(3 + i, 76 + (i % 2) * 51, 44 + 18 * (i / 2), 50, label(mode));
        }
        add(10, 186, 44, 20, Component.literal("XZ"));
        add(11, 208, 44, 20, Component.literal("XY"));
        add(12, 186, 62, 20, Component.literal("YZ"));
        add(WandMenu.HOLLOW, 179, 80, 55, BuildWand.tr("hollow"));
        add(WandMenu.SOLID, 179, 98, 55, BuildWand.tr("solid"));
        add(WandMenu.LESS, 186, 44, 20, Component.literal("−"));
        add(WandMenu.MORE, 208, 44, 20, Component.literal("+"));
        add(WandMenu.REPAIR, 10, 129, 135, BuildWand.tr("repair", 0));
        add(WandMenu.UNDO, 153, 129, 75, BuildWand.tr("undo"));
    }

    private Component label(Enum<?> value) {
        return BuildWand.tr(value.name().toLowerCase(Locale.ROOT));
    }

    private void add(int id, int x, int y, int width, Component label) {
        Button.OnTooltip tooltip = id == WandMenu.REPAIR ? (button, pose, mx, my) ->
            renderTooltip(pose, BuildWand.tr("repair_tip"), mx, my) : Button.NO_TOOLTIP;
        buttons[id] = addRenderableWidget(new Button(leftPos + x, topPos + y, width, 17, label,
            button -> {
                if (minecraft.gameMode != null) minecraft.gameMode.handleInventoryButtonClick(menu.containerId, id);
            }, tooltip));
    }

    private void updateButtons(ItemStack stack, WandSettings settings) {
        for (Operation op : Operation.values()) {
            buttons[op.ordinal()].setMessage(selected(label(op), settings.operation() == op));
        }
        for (ShapeMode mode : ShapeMode.values()) {
            buttons[mode.ordinal() + 3].setMessage(selected(label(mode), settings.mode() == mode));
        }
        String[] planes = {"XZ", "XY", "YZ"};
        for (int i = 0; i < planes.length; i++) {
            buttons[10 + i].visible = settings.mode().planar();
            buttons[10 + i].setMessage(selected(Component.literal(planes[i]), (settings.planes() & (1 << i)) != 0));
        }
        buttons[WandMenu.HOLLOW].visible = settings.mode().geometric();
        buttons[WandMenu.HOLLOW].setMessage(selected(BuildWand.tr("hollow"), settings.hollow()));
        buttons[WandMenu.SOLID].visible = settings.mode().geometric();
        buttons[WandMenu.SOLID].setMessage(selected(BuildWand.tr("solid"), !settings.hollow()));
        buttons[WandMenu.LESS].visible = settings.mode() == ShapeMode.DIRECTION;
        buttons[WandMenu.MORE].visible = settings.mode() == ShapeMode.DIRECTION;
        buttons[WandMenu.LESS].active = settings.length() > 1;
        buttons[WandMenu.MORE].active = settings.length() < 25;
        int repairCost = stack.getItem() instanceof WandItem ? (WandItem.wear(stack) + 9) / 10 : 0;
        buttons[WandMenu.REPAIR].setMessage(BuildWand.tr("repair", repairCost));
        buttons[WandMenu.REPAIR].active = repairCost > 0;
    }

    private Component selected(Component label, boolean on) {
        return on ? label.copy().withStyle(net.minecraft.ChatFormatting.YELLOW) : label;
    }

    @Override public void render(PoseStack pose, int mouseX, int mouseY, float partialTick) {
        ItemStack stack = menu.wand();
        updateButtons(stack, WandSettings.read(stack));
        renderBackground(pose);
        super.render(pose, mouseX, mouseY, partialTick);
        renderTooltip(pose, mouseX, mouseY);
    }

    @Override protected void renderBg(PoseStack pose, float partialTick, int mouseX, int mouseY) {
        panel(pose, leftPos, topPos, imageWidth, imageHeight, 0xFFC6C6C6, 0xFFFFFFFF, 0xFF555555);
        for (var slot : menu.slots) {
            panel(pose, leftPos + slot.x - 1, topPos + slot.y - 1, 18, 18, 0xFF8B8B8B, 0xFF555555, 0xFFFFFFFF);
        }
        ItemStack stack = menu.wand();
        if (!(stack.getItem() instanceof WandItem tier)) return;
        int x = leftPos + 10, y = topPos + 125;
        fill(pose, x, y, x + 218, y + 3, 0xFF333333);
        int colored = 218 * WandItem.remaining(stack) / tier.durability;
        if (colored > 0) fill(pose, x, y, x + colored, y + 3, 0xFF000000 | tier.getBarColor(stack));
    }

    @Override protected void renderLabels(PoseStack pose, int mouseX, int mouseY) {
        super.renderLabels(pose, mouseX, mouseY);
        ItemStack stack = menu.wand();
        if (!(stack.getItem() instanceof WandItem tier)) return;
        font.draw(pose, BuildWand.tr("capacity", tier.capacity), 10, 116, 0x404040);
        Component durability = BuildWand.tr("durability", WandItem.remaining(stack), tier.durability);
        font.draw(pose, durability, 228 - font.width(durability), 116, 0x404040);
        WandSettings settings = WandSettings.read(stack);
        if (settings.mode() == ShapeMode.DIRECTION) {
            String length = Integer.toString(settings.length());
            font.draw(pose, length, 207 - font.width(length) / 2F, 67, 0x404040);
        }
    }

    private void panel(PoseStack pose, int x, int y, int w, int h, int base, int light, int shade) {
        fill(pose, x, y, x + w, y + h, base);
        fill(pose, x, y, x + w - 1, y + 1, light);
        fill(pose, x, y, x + 1, y + h - 1, light);
        fill(pose, x + 1, y + h - 1, x + w, y + h, shade);
        fill(pose, x + w - 1, y + 1, x + w, y + h, shade);
    }
}

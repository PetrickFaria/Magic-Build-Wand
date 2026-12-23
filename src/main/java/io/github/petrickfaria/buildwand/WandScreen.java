package io.github.petrickfaria.buildwand;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;

import java.text.NumberFormat;
import java.util.Locale;

import static io.github.petrickfaria.buildwand.WandLayout.*;

final class WandScreen extends AbstractContainerScreen<WandMenu> {
    private static final int PANEL = 0xFFC4C4C4, BORDER = 0xFF5E5E5E, DIVIDER = 0xFF999999;
    private static final int BUTTON = 0xFFA6A6A6, SELECTED = 0xFFABC69B, TEXT = 0xFF252525;
    private static final int BAR = 0xFF69A950;
    private static final int GEOMETRY_ROW = 66, GEOMETRY_HEIGHT = 10, EXTENSION_ROW = 126;
    private final OptionButton[] buttons = new OptionButton[WandMenu.LOWER + 1];
    private NumberFormat numbers;

    WandScreen(WandMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
        imageWidth = WIDTH;
        imageHeight = HEIGHT;
    }

    @Override protected void init() {
        super.init();
        String language = minecraft.getLanguageManager().getSelected();
        numbers = NumberFormat.getIntegerInstance(Locale.forLanguageTag(language.replace('_', '-')));
        for (Operation op : Operation.values()) {
            add(op.ordinal(), LEFT, row(op.ordinal()), COLUMN_WIDTH, label(op));
        }
        for (int i = 0; i < FORMAT_ORDER.size(); i++) {
            ShapeMode mode = FORMAT_ORDER.get(i);
            add(3 + mode.ordinal(), CENTER, row(i), COLUMN_WIDTH, label(mode));
        }
        geometry(10, GEOMETRY_ROW, Component.literal("XZ"));
        geometry(11, GEOMETRY_ROW + GEOMETRY_HEIGHT, Component.literal("XY"));
        geometry(12, GEOMETRY_ROW + GEOMETRY_HEIGHT * 2, Component.literal("YZ"));
        geometry(WandMenu.HOLLOW, 96, BuildWand.tr("hollow"));
        geometry(WandMenu.SOLID, 106, BuildWand.tr("solid"));
        for (Extension extension : Extension.values()) {
            geometry(WandMenu.FULL + extension.ordinal(), EXTENSION_ROW + extension.ordinal() * GEOMETRY_HEIGHT,
                BuildWand.tr("extent_" + extension.name().toLowerCase(Locale.ROOT)));
        }
        add(WandMenu.LESS, RIGHT, row(4) + 4, 16, Component.literal("-"));
        add(WandMenu.MORE, RIGHT + COLUMN_WIDTH - 16, row(4) + 4, 16, Component.literal("+"));
        add(WandMenu.REPAIR, LEFT, 182, 132, BuildWand.tr("repair", 0));
        add(WandMenu.UNDO, 139, 182, 69, BuildWand.tr("undo"));
        add(WandMenu.CANCEL, LEFT, row(6), COLUMN_WIDTH, BuildWand.tr("cancel_short"));
    }

    private int row(int index) { return TOP_ROW + ROW_STEP * index; }

    private Component label(Enum<?> value) {
        return BuildWand.tr(value.name().toLowerCase(Locale.ROOT));
    }

    private void add(int id, int x, int y, int width, Component label) {
        buttons[id] = addRenderableWidget(new OptionButton(id, leftPos + x, topPos + y, width, BUTTON_HEIGHT, label));
    }

    private void geometry(int id, int y, Component label) {
        buttons[id] = addRenderableWidget(new OptionButton(id, leftPos + RIGHT, topPos + y, COLUMN_WIDTH,
            GEOMETRY_HEIGHT, label));
    }

    private void updateButtons(ItemStack stack, WandSettings settings) {
        boolean busy = menu.busy();
        for (Operation op : Operation.values()) buttons[op.ordinal()].selected = settings.operation() == op;
        for (ShapeMode mode : FORMAT_ORDER) buttons[mode.ordinal() + 3].selected = settings.mode() == mode;
        for (int i = 0; i < 3; i++) {
            OptionButton plane = buttons[10 + i];
            plane.visible = settings.mode().planar();
            plane.selected = (settings.planes() & (1 << i)) != 0;
        }
        buttons[WandMenu.HOLLOW].visible = settings.mode().geometric();
        buttons[WandMenu.HOLLOW].selected = settings.hollow();
        buttons[WandMenu.SOLID].visible = settings.mode().geometric();
        buttons[WandMenu.SOLID].selected = !settings.hollow();
        buttons[WandMenu.HOLLOW].setY(topPos + (settings.mode().planar() ? 96 : GEOMETRY_ROW));
        buttons[WandMenu.SOLID].setY(buttons[WandMenu.HOLLOW].getY() + GEOMETRY_HEIGHT);
        for (Extension extension : Extension.values()) {
            OptionButton button = buttons[WandMenu.FULL + extension.ordinal()];
            button.visible = settings.mode().geometric();
            button.selected = settings.extension() == extension;
        }
        buttons[WandMenu.LESS].visible = settings.mode() == ShapeMode.DIRECTION;
        buttons[WandMenu.MORE].visible = settings.mode() == ShapeMode.DIRECTION;
        buttons[WandMenu.LESS].active = settings.length() > 1;
        buttons[WandMenu.MORE].active = settings.length() < 25;
        int repairCost = stack.getItem() instanceof WandItem ? (WandItem.wear(stack) + 9) / 10 : 0;
        buttons[WandMenu.REPAIR].setMessage(BuildWand.tr("repair", numbers.format(repairCost)));
        buttons[WandMenu.REPAIR].active = !menu.wandInUse() && repairCost > 0;
        buttons[WandMenu.UNDO].active = !busy;
        buttons[WandMenu.CANCEL].visible = busy;
    }

    @Override public boolean isPauseScreen() { return false; }

    @Override public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        ItemStack stack = menu.wand();
        updateButtons(stack, WandSettings.read(stack));
        super.render(graphics, mouseX, mouseY, partialTick);
        var status = menu.progress();
        if (menu.busy() && isHovering(LEFT, 108, COLUMN_WIDTH, 34, mouseX, mouseY)) {
            var scan = status.scan();
            var pending = scan.pending() < 0 ? BuildWand.tr("scan_pending_unknown")
                : BuildWand.tr(status.undo() ? "undo_pending" : "scan_pending", numbers.format(scan.pending()));
            var lines = new java.util.ArrayList<Component>();
            lines.add(BuildWand.tr("scan_checked", numbers.format(scan.checked())));
            lines.add(BuildWand.tr(status.undo() ? "undo_restored" : "scan_processed", numbers.format(status.processed())));
            if (!status.undo()) {
                lines.add(BuildWand.tr("scan_occupied", numbers.format(scan.occupied())));
                lines.add(BuildWand.tr("scan_empty", numbers.format(scan.empty())));
            }
            lines.add(BuildWand.tr("scan_invalid", numbers.format(scan.invalid())));
            lines.add(BuildWand.tr("scan_failed", numbers.format(scan.failed())));
            lines.add(pending);
            graphics.setTooltipForNextFrame(font, lines.stream().map(Component::getVisualOrderText).toList(), mouseX, mouseY);
        }
    }

    @Override public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        renderTransparentBackground(graphics);
        renderBg(graphics, partialTick, mouseX, mouseY);
    }

    @Override protected void renderBg(GuiGraphics graphics, float partialTick, int mouseX, int mouseY) {
        box(graphics, leftPos, topPos, WIDTH, HEIGHT, PANEL);
        for (int i = 0; i < 9; i++) {
            slot(graphics, i, TOOL_Y);
            slot(graphics, i, HOTBAR_Y);
        }
        divider(graphics, LEFT, WIDTH - LEFT, 51);
        divider(graphics, LEFT, WIDTH - LEFT, 158);
        divider(graphics, LEFT, WIDTH - LEFT, 199);
        ItemStack stack = menu.wand();
        if (!(stack.getItem() instanceof WandItem tier)) return;
        int x = leftPos + LEFT, y = topPos + 177;
        int width = WIDTH - 2 * LEFT;
        box(graphics, x, y, width, 4, 0xFF424242);
        int colored = (int) ((long) (width - 2) * WandItem.remaining(stack) / tier.durability);
        if (colored > 0) graphics.fill(x + 1, y + 1, x + 1 + colored, y + 3, BAR);
    }

    @Override protected void renderLabels(GuiGraphics graphics, int mouseX, int mouseY) {
        drawCentered(graphics, Component.literal(BuildWand.NAME + " · ").append(title), WIDTH / 2, 5, WIDTH - 12);
        drawCentered(graphics, BuildWand.tr("tools_label"), WIDTH / 2, 15, WIDTH - 12);
        drawCentered(graphics, BuildWand.tr("operation_label"), LEFT + COLUMN_WIDTH / 2, 58, COLUMN_WIDTH);
        drawCentered(graphics, BuildWand.tr("format_label"), CENTER + COLUMN_WIDTH / 2, 58, COLUMN_WIDTH);
        WandSettings settings = WandSettings.read(menu.wand());
        drawCentered(graphics, BuildWand.tr(settings.mode().geometric() && !settings.mode().planar()
            ? "geometry_label" : "planes_label"), RIGHT + COLUMN_WIDTH / 2, 58, COLUMN_WIDTH);
        if (settings.mode().geometric()) {
            drawCentered(graphics, BuildWand.tr("extent_label"), RIGHT + COLUMN_WIDTH / 2, 117, COLUMN_WIDTH);
        }
        drawCentered(graphics, BuildWand.tr("hotbar_label"), WIDTH / 2, 204, WIDTH - 12);

        ItemStack stack = menu.wand();
        if (!(stack.getItem() instanceof WandItem tier)) return;
        Component capacity = BuildWand.tr("capacity", numbers.format(tier.capacity));
        Component durability = BuildWand.tr("menu_durability", numbers.format(WandItem.remaining(stack)),
            numbers.format(tier.durability));
        if (font.width(capacity) + font.width(durability) + 6 <= WIDTH - 2 * LEFT) {
            graphics.drawString(font, capacity, LEFT, 164, TEXT, false);
            drawRight(graphics, durability, 164);
        } else {
            graphics.drawString(font, capacity, LEFT, 159, TEXT, false);
            drawRight(graphics, BuildWand.tr("durability_label"), 159);
            drawRight(graphics, Component.literal(numbers.format(WandItem.remaining(stack))
                + "/" + numbers.format(tier.durability)), 168);
        }

        if (settings.mode() == ShapeMode.DIRECTION) {
            drawCentered(graphics, BuildWand.tr("direction_count"), RIGHT + COLUMN_WIDTH / 2, row(3) + 4, COLUMN_WIDTH);
            drawCentered(graphics, Component.literal(Integer.toString(settings.length())),
                RIGHT + COLUMN_WIDTH / 2, row(4) + 6, COLUMN_WIDTH - 34);
        }
        if (menu.busy()) drawProgress(graphics);
    }

    private void drawProgress(GuiGraphics graphics) {
        WandServer.Progress status = menu.progress();
        int center = LEFT + COLUMN_WIDTH / 2;
        drawCentered(graphics, Component.literal(status.percentage() + "%"), center, 109, COLUMN_WIDTH);
        drawCentered(graphics, Component.literal(numbers.format(status.processed())), center, 121, COLUMN_WIDTH);
        drawCentered(graphics, Component.literal("/ " + numbers.format(status.target())), center, 132, COLUMN_WIDTH);
    }

    private void drawRight(GuiGraphics graphics, Component text, int y) {
        graphics.drawString(font, text, WIDTH - LEFT - font.width(text), y, TEXT, false);
    }

    private void drawCentered(GuiGraphics graphics, Component text, int center, int y, int maxWidth) {
        var line = font.substrByWidth(text, maxWidth);
        graphics.drawString(font, line.getString(), center - font.width(line) / 2, y, TEXT, false);
    }

    private void slot(GuiGraphics graphics, int index, int y) {
        int x = leftPos + slotLeft(index);
        y += topPos;
        box(graphics, x, y, SLOT_SIZE, SLOT_SIZE, 0xFF8B8B8B);
        graphics.fill(x + 1, y + SLOT_SIZE - 2, x + SLOT_SIZE - 1, y + SLOT_SIZE - 1, 0xFFA2A2A2);
        graphics.fill(x + SLOT_SIZE - 2, y + 1, x + SLOT_SIZE - 1, y + SLOT_SIZE - 2, 0xFFA2A2A2);
    }

    private void divider(GuiGraphics graphics, int start, int end, int y) {
        graphics.fill(leftPos + start, topPos + y, leftPos + end, topPos + y + 1, DIVIDER);
    }

    private void box(GuiGraphics graphics, int x, int y, int width, int height, int color) {
        graphics.fill(x, y, x + width, y + height, BORDER);
        graphics.fill(x + 1, y + 1, x + width - 1, y + height - 1, color);
    }

    private final class OptionButton extends Button {
        private final boolean plane;
        private boolean selected;

        OptionButton(int id, int x, int y, int width, int height, Component label) {
            super(x, y, width, height, label, button -> {
                if (minecraft.gameMode != null) minecraft.gameMode.handleInventoryButtonClick(menu.containerId, id);
            }, DEFAULT_NARRATION);
            String tooltipKey = switch (id) {
                case WandMenu.CANCEL -> "cancel_operation";
                case WandMenu.REPAIR -> "repair_tip";
                default -> null;
            };
            if (tooltipKey != null) setTooltip(Tooltip.create(BuildWand.tr(tooltipKey)));
            plane = id >= 10 && id <= 12;
        }

        @Override protected void renderContents(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
            int x = getX(), y = getY();
            boolean hover = active && (isHovered() || isFocused());
            int fillColor = selected ? (hover ? 0xFFBAD3AB : SELECTED) : (hover ? 0xFFB6B6B6 : BUTTON);
            box(graphics, x, y, width, height, fillColor);
            int extra = plane ? 9 : 0;
            int textWidth = font.width(getMessage());
            int start = x + (width - textWidth - extra) / 2;
            if (plane) {
                int squareY = y + (height - 6) / 2;
                box(graphics, start, squareY, 6, 6, selected ? 0xFF2885C7 : BUTTON);
                if (selected) {
                    graphics.fill(start + 1, squareY + 3, start + 3, squareY + 4, 0xFFFFFFFF);
                    graphics.fill(start + 3, squareY + 2, start + 5, squareY + 3, 0xFFFFFFFF);
                }
            }
            graphics.drawString(font, getMessage(), start + extra, y + (height - 8) / 2, active || selected ? TEXT : 0xFF555555, false);
        }
    }

}

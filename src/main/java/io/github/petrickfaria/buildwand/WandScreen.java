package io.github.petrickfaria.buildwand;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.inventory.Slot;

import java.text.NumberFormat;
import java.util.List;
import java.util.Locale;

import static io.github.petrickfaria.buildwand.WandLayout.*;

final class WandScreen extends AbstractContainerScreen<WandMenu> {
    private static final int PANEL = 0xFFC4C4C4, BORDER = 0xFF5E5E5E, DIVIDER = 0xFF999999;
    private static final int BUTTON = 0xFFA6A6A6, SELECTED = 0xFFABC69B, TEXT = 0xFF252525;
    private static final int BAR = 0xFF69A950;
    private static final int TITLE_Y = 44;
    private static final int PLAN_DIVIDER = 70, GEOMETRY_DIVIDER = 112;
    private static final int GEOMETRY_TITLE = 73, EXTENSION_TITLE = 115;
    private static final int GEOMETRY_ROW = 83, EXTENSION_ROW = 125, OPTION_STEP = 14, OPTION_HEIGHT = 13;
    private static final int DIRECTION_TITLE = 92, DIRECTION_ROW = 104;
    private static final int LABEL_INSET = 2;
    private static final int DIRECTION_FORMAT_ROW = FORMAT_ORDER.indexOf(ShapeMode.DIRECTION);
    private static final Identifier[] TOOL_HINTS = {
        Identifier.withDefaultNamespace("textures/item/stone_pickaxe.png"),
        Identifier.withDefaultNamespace("textures/item/stone_shovel.png"),
        Identifier.withDefaultNamespace("textures/item/stone_axe.png")
    };
    private static final int FORMAT_WIDTH = RIGHT - CENTER - 3;
    private static final int FORMAT_Y = 54, FORMAT_HEIGHT = 14, FORMAT_STEP = FORMAT_HEIGHT + 1;
    private static final int MORE_OPTIONS = 29, PALETTE = 30;
    private static final List<ShapeMode> ADVANCED_FORMATS = List.of(ShapeMode.PYRAMID, ShapeMode.STAR_2D, ShapeMode.STAR_3D);
    private final OptionButton[] buttons = new OptionButton[PALETTE + 1];
    private final Inventory inventory;
    private boolean moreOptions;
    private NumberFormat numbers;

    WandScreen(WandMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
        this.inventory = inventory;
        moreOptions = ADVANCED_FORMATS.contains(WandSettings.read(menu.wand()).mode());
        imageWidth = WIDTH;
        imageHeight = HEIGHT;
    }

    @Override protected void init() {
        super.init();
        String language = minecraft.getLanguageManager().getSelected();
        numbers = NumberFormat.getIntegerInstance(Locale.forLanguageTag(language.replace('_', '-')));
        for (Operation op : Operation.values()) {
            addChoice(op.ordinal(), LEFT, op.ordinal(), label(op));
        }
        for (int i = 0; i < FORMAT_ORDER.size(); i++) {
            ShapeMode mode = FORMAT_ORDER.get(i);
            addFormat(3 + mode.ordinal(), i, label(mode));
        }
        addFormat(MORE_OPTIONS, FORMAT_ORDER.size(), BuildWand.tr("more_options"));
        for (int i = 0; i < ADVANCED_FORMATS.size(); i++) {
            addFormat(WandMenu.FIRST_NEW_FORMAT + i, i, label(ADVANCED_FORMATS.get(i)));
        }
        add(PALETTE, CENTER, 99, FORMAT_WIDTH, 22, BuildWand.tr("palette_first"));
        buttons[PALETTE].secondLine = BuildWand.tr("palette_second");
        geometry(WandMenu.TIPS, 139, BuildWand.tr("tips", 5));
        geometry(WandMenu.CYCLE_EXTENT, 125, BuildWand.tr("extent_full"));
        plane(10, 0, "XZ");
        plane(11, 22, "XY");
        plane(12, 44, "YZ");
        geometry(WandMenu.HOLLOW, GEOMETRY_ROW, BuildWand.tr("hollow"));
        geometry(WandMenu.SOLID, GEOMETRY_ROW + OPTION_STEP, BuildWand.tr("solid"));
        for (Extension extension : Extension.values()) {
            geometry(WandMenu.FULL + extension.ordinal(), EXTENSION_ROW + extension.ordinal() * OPTION_STEP,
                BuildWand.tr("extent_" + extension.name().toLowerCase(Locale.ROOT)));
        }
        add(WandMenu.LESS, RIGHT, DIRECTION_ROW, 16, Component.literal("-"));
        add(WandMenu.MORE, RIGHT + COLUMN_WIDTH - 16, DIRECTION_ROW, 16, Component.literal("+"));
        add(WandMenu.REPAIR, LEFT, 196, 142, 13, BuildWand.tr("repair", 0));
        add(WandMenu.UNDO, WIDTH - LEFT - 69, 196, 69, 13, BuildWand.tr("undo"));
        add(WandMenu.CANCEL, LEFT, 144, COLUMN_WIDTH, BuildWand.tr("cancel_short"));
    }

    private void addFormat(int id, int row, Component label) {
        add(id, CENTER, FORMAT_Y + row * FORMAT_STEP, FORMAT_WIDTH, FORMAT_HEIGHT, label);
        buttons[id].fixedScale = true;
    }

    private void addChoice(int id, int x, int row, Component label) {
        // Leave room for the tallest accented label without making every row taller.
        int height = BUTTON_HEIGHT + (row == DIRECTION_FORMAT_ROW ? 1 : 0);
        int y = TOP_ROW + ROW_STEP * row + (row > DIRECTION_FORMAT_ROW ? 1 : 0);
        add(id, x, y, COLUMN_WIDTH, height, label);
    }

    private Component label(Enum<?> value) {
        return BuildWand.tr(value.name().toLowerCase(Locale.ROOT));
    }

    private void add(int id, int x, int y, int width, Component label) {
        add(id, x, y, width, BUTTON_HEIGHT, label);
    }

    private void add(int id, int x, int y, int width, int height, Component label) {
        buttons[id] = addRenderableWidget(new OptionButton(id, leftPos + x, topPos + y, width, height, label));
    }

    private void plane(int id, int offset, String label) {
        int width = offset == 44 ? 22 : 21;
        buttons[id] = addRenderableWidget(new OptionButton(id, leftPos + RIGHT + offset, topPos + TOP_ROW, width,
            OPTION_HEIGHT, Component.literal(label)));
    }

    private void geometry(int id, int y, Component label) {
        buttons[id] = addRenderableWidget(new OptionButton(id, leftPos + RIGHT, topPos + y, COLUMN_WIDTH,
            OPTION_HEIGHT, label));
    }

    private int geometryOffset(WandSettings settings) {
        return settings.mode().oriented() ? 0 : -15;
    }

    private void updateButtons(ItemStack stack, WandSettings settings) {
        boolean busy = menu.busy();
        for (Operation op : Operation.values()) buttons[op.ordinal()].selected = settings.operation() == op;
        for (ShapeMode mode : FORMAT_ORDER) {
            buttons[mode.ordinal() + 3].selected = settings.mode() == mode;
            buttons[mode.ordinal() + 3].visible = !moreOptions;
        }
        for (int i = 0; i < ADVANCED_FORMATS.size(); i++) {
            buttons[WandMenu.FIRST_NEW_FORMAT + i].selected = settings.mode() == ADVANCED_FORMATS.get(i);
            buttons[WandMenu.FIRST_NEW_FORMAT + i].visible = moreOptions;
        }
        buttons[MORE_OPTIONS].setMessage(BuildWand.tr(moreOptions ? "back" : "more_options"));
        buttons[PALETTE].visible = moreOptions;
        buttons[PALETTE].selected = stack.getOrDefault(net.minecraft.core.component.DataComponents.CUSTOM_DATA,
            net.minecraft.world.item.component.CustomData.EMPTY).copyTag().getCompoundOrEmpty("MaterialPalette").getBooleanOr("Enabled", false);
        buttons[WandMenu.TIPS].visible = settings.mode().star();
        buttons[WandMenu.TIPS].setMessage(BuildWand.tr("tips", settings.tips()));
        buttons[WandMenu.CYCLE_EXTENT].visible = settings.mode() == ShapeMode.STAR_3D;
        buttons[WandMenu.CYCLE_EXTENT].setMessage(BuildWand.tr("extent_" + settings.extension().name().toLowerCase(Locale.ROOT)));
        for (int i = 0; i < 3; i++) {
            OptionButton plane = buttons[10 + i];
            plane.visible = settings.mode().oriented();
            plane.selected = (settings.planes() & (1 << i)) != 0;
        }
        buttons[WandMenu.HOLLOW].visible = settings.mode().geometric();
        buttons[WandMenu.HOLLOW].selected = settings.hollow();
        buttons[WandMenu.SOLID].visible = settings.mode().geometric();
        buttons[WandMenu.SOLID].selected = !settings.hollow();
        int offset = geometryOffset(settings);
        buttons[WandMenu.HOLLOW].setY(topPos + GEOMETRY_ROW + offset);
        buttons[WandMenu.SOLID].setY(topPos + GEOMETRY_ROW + OPTION_STEP + offset);
        for (Extension extension : Extension.values()) {
            OptionButton button = buttons[WandMenu.FULL + extension.ordinal()];
            button.visible = settings.mode().extent() && settings.mode() != ShapeMode.STAR_3D
                && (settings.mode() != ShapeMode.PYRAMID || extension != Extension.FULL);
            button.selected = settings.extension() == extension;
            int row = settings.mode() == ShapeMode.PYRAMID ? extension.ordinal() - 1 : extension.ordinal();
            button.setY(topPos + EXTENSION_ROW + row * OPTION_STEP + offset);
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
        for (int i = 0; i < WandTools.COUNT; i++) slot(graphics, toolLeft(i), TOOL_Y);
        for (int i = 0; i < Inventory.getSelectionSize(); i++) slot(graphics, slotLeft(i), HOTBAR_Y);
        divider(graphics, LEFT, WIDTH - LEFT, 40);
        divider(graphics, LEFT, WIDTH - LEFT, 174);
        divider(graphics, LEFT, WIDTH - LEFT, 210);
        ItemStack stack = menu.wand();
        var settings = WandSettings.read(stack);
        if (settings.mode().geometric()) {
            if (settings.mode().oriented()) divider(graphics, RIGHT, RIGHT + COLUMN_WIDTH, PLAN_DIVIDER);
            divider(graphics, RIGHT, RIGHT + COLUMN_WIDTH, GEOMETRY_DIVIDER + geometryOffset(settings));
        }
        if (!(stack.getItem() instanceof WandItem tier)) return;
        int x = leftPos + LEFT, y = topPos + 192;
        int width = WIDTH - 2 * LEFT;
        box(graphics, x, y, width, 3, 0xFF424242);
        int colored = (int) ((long) (width - 2) * WandItem.remaining(stack) / tier.durability);
        if (colored > 0) graphics.fill(x + 1, y + 1, x + 1 + colored, y + 2, BAR);
    }

    @Override protected void renderLabels(GuiGraphics graphics, int mouseX, int mouseY) {
        drawCentered(graphics, Component.literal(BuildWand.NAME + " · ").append(title), WIDTH / 2, 2, WIDTH - 12);
        drawCentered(graphics, BuildWand.tr("tools_label"), WIDTH / 2, 11, WIDTH - 12);
        drawCentered(graphics, BuildWand.tr("operation_label"), LEFT + COLUMN_WIDTH / 2, TITLE_Y, COLUMN_WIDTH);
        drawCentered(graphics, BuildWand.tr("format_label"), CENTER + FORMAT_WIDTH / 2, TITLE_Y, FORMAT_WIDTH);
        WandSettings settings = WandSettings.read(menu.wand());
        int rightCenter = RIGHT + COLUMN_WIDTH / 2;
        if (settings.mode().oriented()) {
            drawCentered(graphics, BuildWand.tr("planes_label"), rightCenter, TITLE_Y, COLUMN_WIDTH);
        }
        if (settings.mode().geometric()) {
            int offset = geometryOffset(settings);
            drawCentered(graphics, BuildWand.tr("geometry_label"), rightCenter, GEOMETRY_TITLE + offset, COLUMN_WIDTH);
            if (settings.mode().extent()) {
                drawCentered(graphics, BuildWand.tr("extent_label"), rightCenter, EXTENSION_TITLE + offset, COLUMN_WIDTH);
            }
        }
        drawCentered(graphics, BuildWand.tr("hotbar_label"), WIDTH / 2, 212, WIDTH - 12);

        ItemStack stack = menu.wand();
        if (!(stack.getItem() instanceof WandItem tier)) return;
        Component capacity = BuildWand.tr("capacity", numbers.format(tier.capacity));
        Component durability = BuildWand.tr("menu_durability", numbers.format(WandItem.remaining(stack)),
            numbers.format(tier.durability));
        if (font.width(capacity) + font.width(durability) + 6 <= WIDTH - 2 * LEFT) {
            graphics.drawString(font, capacity, LEFT, 179, TEXT, false);
            drawRight(graphics, durability, 179);
        } else {
            Component amount = Component.literal(numbers.format(WandItem.remaining(stack))
                + "/" + numbers.format(tier.durability));
            int capacityY = font.width(capacity) + font.width(amount) + 2 <= WIDTH - 2 * LEFT ? 179 : 175;
            graphics.drawString(font, capacity, LEFT, capacityY, TEXT, false);
            drawRight(graphics, BuildWand.tr("durability_label"), 175);
            drawRight(graphics, amount, 183);
        }

        if (settings.mode() == ShapeMode.DIRECTION) {
            drawCentered(graphics, BuildWand.tr("direction_count"), RIGHT + COLUMN_WIDTH / 2, DIRECTION_TITLE, COLUMN_WIDTH);
            drawCentered(graphics, Component.literal(Integer.toString(settings.length())),
                RIGHT + COLUMN_WIDTH / 2, DIRECTION_ROW + 3, COLUMN_WIDTH - 34);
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

    private void slot(GuiGraphics graphics, int x, int y) {
        x += leftPos;
        y += topPos;
        graphics.fill(x, y, x + SLOT_SIZE, y + SLOT_SIZE, 0xFFFFFFFF);
        graphics.fill(x, y, x + SLOT_SIZE, y + SLOT_INSET, BORDER);
        graphics.fill(x, y, x + SLOT_INSET, y + SLOT_SIZE, BORDER);
        graphics.fill(x + SLOT_INSET, y + SLOT_INSET, x + SLOT_INSET + ITEM_SIZE, y + SLOT_INSET + ITEM_SIZE, 0xFF8B8B8B);
    }

    @Override protected void renderSlot(GuiGraphics graphics, Slot slot, int mouseX, int mouseY) {
        if (slot.index < TOOL_HINTS.length && slot.getItem().isEmpty()) {
            graphics.blit(RenderPipelines.GUI_TEXTURED, TOOL_HINTS[slot.index], slot.x, slot.y,
                0, 0, ITEM_SIZE, ITEM_SIZE, ITEM_SIZE, ITEM_SIZE, 0xB0808080);
        }
        if (slot == hoveredSlot) {
            // The container uses a one-pixel margin around the item for both hover and clicks.
            int x = slot.x - SLOT_INSET, y = slot.y - SLOT_INSET;
            graphics.fill(x, y, x + SLOT_SIZE, y + SLOT_SIZE, 0x50FFFFFF);
        }
        super.renderSlot(graphics, slot, mouseX, mouseY);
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
        private boolean fixedScale;
        private Component measuredLabel;
        private Component secondLine;
        private ScreenRectangle textBounds;
        private int textWidth;

        OptionButton(int id, int x, int y, int width, int height, Component label) {
            super(x, y, width, height, label, button -> {
                if (id == MORE_OPTIONS) moreOptions = !moreOptions;
                else if (id == PALETTE) minecraft.setScreen(new PaletteScreen(WandScreen.this, menu, inventory));
                else if (minecraft.gameMode != null) minecraft.gameMode.handleInventoryButtonClick(menu.containerId, id);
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
            Component label = getMessage();
            if (secondLine != null) {
                renderLine(graphics, label, x, y + 1, height / 2);
                renderLine(graphics, secondLine, x, y + height / 2, height / 2);
                return;
            }
            if (!label.equals(measuredLabel)) {
                measuredLabel = label;
                var text = label.getVisualOrderText();
                textBounds = font.prepareText(text, 0, 0, TEXT, false, false, 0).bounds();
                textWidth = font.width(text);
            }
            if (textBounds == null) return;

            int iconSize = 4;
            int iconSpace = plane ? iconSize + 1 : 0;
            int availableWidth = width - 2 * LABEL_INSET - iconSpace;
            int availableHeight = height - 2 * LABEL_INSET;
            float scale = fixedScale ? 1F : Math.min(1F, Math.min((float) availableWidth / textWidth,
                (float) availableHeight / textBounds.height()));
            int groupWidth = iconSpace + Math.round(textWidth * scale);
            int start = x + (width - groupWidth + 1) / 2;
            if (plane) {
                int squareY = y + (height - iconSize) / 2;
                box(graphics, start, squareY, iconSize, iconSize, selected ? 0xFF2885C7 : BUTTON);
                if (selected) graphics.fill(start + 1, squareY + 1, start + 3, squareY + 3, 0xFFFFFFFF);
            }

            int textY = y + Math.round((height - textBounds.height() * scale) / 2F - textBounds.top() * scale);
            int textX = start + iconSpace;
            int textColor = active || selected ? TEXT : 0xFF555555;
            if (scale == 1F) {
                graphics.drawString(font, label, textX, textY, textColor, false);
            } else {
                graphics.pose().pushMatrix();
                graphics.pose().translate(textX, textY);
                graphics.pose().scale(scale, scale);
                graphics.drawString(font, label, 0, 0, textColor, false);
                graphics.pose().popMatrix();
            }
        }

        private void renderLine(GuiGraphics graphics, Component line, int x, int y, int lineHeight) {
            var text = line.getVisualOrderText();
            var bounds = font.prepareText(text, 0, 0, TEXT, false, false, 0).bounds();
            if (bounds == null) return;
            int width = font.width(text);
            float scale = Math.min(1F, (float) (this.width - 2 * LABEL_INSET) / width);
            graphics.pose().pushMatrix();
            graphics.pose().translate(x + Math.round((this.width - width * scale) / 2F),
                y + Math.round((lineHeight - bounds.height() * scale) / 2F - bounds.top() * scale));
            graphics.pose().scale(scale, scale);
            graphics.drawString(font, text, 0, 0, TEXT, false);
            graphics.pose().popMatrix();
        }
    }

}

package io.github.petrickfaria.buildwand;

import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraftforge.common.ToolActions;
import net.minecraftforge.items.ItemStackHandler;

import java.util.List;
import java.util.UUID;

final class WandItem extends Item {
    final int capacity;
    final int durability;
    final int outlineColor;
    private final int legacyDurability;

    WandItem(int capacity, int legacyCapacity, int outlineColor) {
        super(new Properties().stacksTo(1).tab(CreativeModeTab.TAB_TOOLS));
        this.capacity = capacity;
        this.durability = capacity * 5;
        this.outlineColor = outlineColor;
        this.legacyDurability = legacyCapacity * 5;
    }

    static int wear(ItemStack stack) {
        CompoundTag tag = stack.getTag();
        if (tag == null) return 0;
        WandItem item = (WandItem) stack.getItem();
        int savedMax = tag.getInt("WearMax");
        // Old stacks stored raw wear without its durability scale. Read them without mutating their NBT.
        if (savedMax <= 0) savedMax = item.legacyDurability;
        int wear = Mth.clamp(tag.getInt("Wear"), 0, savedMax);
        if (savedMax == item.durability) return wear;
        return (int) (((long) wear * item.durability + savedMax / 2) / savedMax);
    }

    static void wear(ItemStack stack, int wear) {
        int max = ((WandItem) stack.getItem()).durability;
        CompoundTag tag = stack.getOrCreateTag();
        tag.putInt("Wear", Mth.clamp(wear, 0, max));
        if (tag.getInt("WearMax") != max) tag.putInt("WearMax", max);
    }

    static int remaining(ItemStack stack) {
        return ((WandItem) stack.getItem()).durability - wear(stack);
    }

    // An operation follows the same wand through vanilla inventory moves, including copies made by the menu.
    static UUID operationId(ItemStack stack) {
        CompoundTag tag = stack.getTag();
        return stack.getItem() instanceof WandItem && tag != null && tag.hasUUID("ActiveOperation")
            ? tag.getUUID("ActiveOperation") : null;
    }

    static void bindOperation(ItemStack stack, UUID id) {
        stack.getOrCreateTag().putUUID("ActiveOperation", id);
    }

    static void unbindOperation(ItemStack stack, UUID id) {
        if (id.equals(operationId(stack))) stack.getOrCreateTag().remove("ActiveOperation");
    }

    static boolean accepts(ItemStack stack) {
        return stack.canPerformAction(ToolActions.PICKAXE_DIG) || stack.canPerformAction(ToolActions.AXE_DIG)
            || stack.canPerformAction(ToolActions.SHOVEL_DIG);
    }

    static ItemStackHandler tools(ItemStack wand) {
        ItemStackHandler handler = new ItemStackHandler(9) {
            @Override public boolean isItemValid(int slot, ItemStack stack) { return accepts(stack); }
            @Override public int getSlotLimit(int slot) { return 1; }
            @Override protected void onContentsChanged(int slot) {
                wand.getOrCreateTag().put("Tools", serializeNBT());
            }
        };
        CompoundTag tag = wand.getTag();
        if (tag != null && tag.contains("Tools", Tag.TAG_COMPOUND)) {
            CompoundTag data = tag.getCompound("Tools").copy();
            data.putInt("Size", 9);
            handler.deserializeNBT(data);
        }
        return handler;
    }

    record Anchor(BlockPos pos, String dimension) {
        boolean valid(Level level) {
            return !level.isOutsideBuildHeight(pos) && level.getWorldBorder().isWithinBounds(pos)
                && (!level.hasChunkAt(pos) || !level.getBlockState(pos).isAir());
        }

        static Anchor get(ItemStack stack, Level level) {
            CompoundTag tag = stack.getTag();
            if (tag == null || !tag.contains("Anchor", Tag.TAG_COMPOUND)) return null;
            CompoundTag data = tag.getCompound("Anchor");
            String dimension = data.getString("Dimension");
            if (!dimension.equals(level.dimension().location().toString())) return null;
            return new Anchor(NbtUtils.readBlockPos(data.getCompound("Pos")), dimension);
        }

        static void set(ItemStack stack, Level level, BlockPos pos) {
            CompoundTag data = new CompoundTag();
            data.putString("Dimension", level.dimension().location().toString());
            data.put("Pos", NbtUtils.writeBlockPos(pos));
            stack.getOrCreateTag().put("Anchor", data);
        }

        static void clear(ItemStack stack) {
            if (stack.hasTag()) stack.getOrCreateTag().remove("Anchor");
        }
    }

    @Override public InteractionResult useOn(UseOnContext context) {
        if (context.getHand() != InteractionHand.MAIN_HAND || context.getPlayer() == null) return InteractionResult.PASS;
        if (context.getPlayer() instanceof ServerPlayer player) {
            WandServer.activate(player, new BlockHitResult(context.getClickLocation(), context.getClickedFace(),
                context.getClickedPos(), context.isInside()));
        }
        return InteractionResult.sidedSuccess(context.getLevel().isClientSide);
    }

    @Override public boolean isBarVisible(ItemStack stack) { return wear(stack) > 0; }
    @Override public int getBarWidth(ItemStack stack) { return Math.round(13F * remaining(stack) / durability); }
    @Override public int getBarColor(ItemStack stack) {
        return Mth.hsvToRgb((float) remaining(stack) / durability / 3F, 1F, 1F);
    }

    @Override public void appendHoverText(ItemStack stack, Level level, List<Component> tooltip, TooltipFlag flags) {
        tooltip.add(BuildWand.tr("capacity", capacity).withStyle(ChatFormatting.GRAY));
        tooltip.add(BuildWand.tr("durability", remaining(stack), durability).withStyle(ChatFormatting.GRAY));
        tooltip.add(BuildWand.tr("cancel").withStyle(ChatFormatting.DARK_GRAY));
    }
}

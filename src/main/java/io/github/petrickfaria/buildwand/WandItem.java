package io.github.petrickfaria.buildwand;

import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.ContainerHelper;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import com.mojang.logging.LogUtils;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.UUIDUtil;
import net.minecraft.core.component.DataComponents;
import net.minecraft.util.datafix.DataFixers;
import net.minecraft.util.datafix.fixes.References;
import net.minecraft.SharedConstants;
import com.mojang.serialization.Dynamic;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.TooltipDisplay;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.SimpleContainer;

import java.util.function.Consumer;
import java.util.UUID;

final class WandItem extends Item {
    final int capacity;
    final int durability;
    final int outlineColor;
    private final int legacyDurability;

    WandItem(Properties properties, int capacity, int legacyCapacity, int outlineColor) {
        super(properties.stacksTo(1));
        this.capacity = capacity;
        this.durability = capacity * 5;
        this.outlineColor = outlineColor;
        this.legacyDurability = legacyCapacity * 5;
    }

    static CompoundTag data(ItemStack stack) {
        return stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag();
    }

    static void updateData(ItemStack stack, Consumer<CompoundTag> update) {
        CustomData.update(DataComponents.CUSTOM_DATA, stack, update);
    }

    static int wear(ItemStack stack) {
        CompoundTag tag = data(stack);
        WandItem item = (WandItem) stack.getItem();
        int savedMax = tag.getIntOr("WearMax", 0);
        // Old stacks stored raw wear without its durability scale. Read them without mutating their NBT.
        if (savedMax <= 0) savedMax = item.legacyDurability;
        int wear = Math.clamp(tag.getIntOr("Wear", 0), 0, savedMax);
        if (savedMax == item.durability) return wear;
        return (int) (((long) wear * item.durability + savedMax / 2) / savedMax);
    }

    static void wear(ItemStack stack, int wear) {
        int max = ((WandItem) stack.getItem()).durability;
        updateData(stack, tag -> {
            tag.putInt("Wear", Math.clamp(wear, 0, max));
            tag.putInt("WearMax", max);
        });
    }

    static int remaining(ItemStack stack) {
        return ((WandItem) stack.getItem()).durability - wear(stack);
    }

    // An operation follows the same wand through vanilla inventory moves, including copies made by the menu.
    static UUID operationId(ItemStack stack) {
        return stack.getItem() instanceof WandItem
            ? data(stack).read("ActiveOperation", UUIDUtil.CODEC).orElse(null) : null;
    }

    static void bindOperation(ItemStack stack, UUID id) {
        updateData(stack, tag -> tag.store("ActiveOperation", UUIDUtil.CODEC, id));
    }

    static void unbindOperation(ItemStack stack, UUID id) {
        if (id.equals(operationId(stack))) updateData(stack, tag -> tag.remove("ActiveOperation"));
    }

    static boolean accepts(ItemStack stack) {
        return stack.is(ItemTags.PICKAXES) || stack.is(ItemTags.AXES)
            || stack.is(ItemTags.SHOVELS);
    }

    static SimpleContainer tools(ItemStack wand, HolderLookup.Provider registries) {
        var tools = new SimpleContainer(9) {
            @Override public boolean canPlaceItem(int slot, ItemStack stack) { return accepts(stack); }
            @Override public int getMaxStackSize() { return 1; }
        };
        data(wand).getCompound("Tools").ifPresent(saved -> {
            for (var entry : saved.getListOrEmpty("Items")) {
                if (entry instanceof CompoundTag item && item.contains("Count")) {
                    // Tools from 1.19.2 are nested inside the wand's custom data, so vanilla has not upgraded them.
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
            try (var problems = new ProblemReporter.ScopedCollector(LogUtils.getLogger())) {
                ContainerHelper.loadAllItems(TagValueInput.create(problems, registries, saved), tools.getItems());
            }
        });
        tools.addListener(container -> {
            try (var problems = new ProblemReporter.ScopedCollector(LogUtils.getLogger())) {
                var output = TagValueOutput.createWithContext(problems, registries);
                ContainerHelper.saveAllItems(output, tools.getItems());
                updateData(wand, tag -> tag.put("Tools", output.buildResult()));
            }
        });
        return tools;
    }

    record Anchor(BlockPos pos, String dimension) {
        boolean valid(Level level) {
            if (level.isOutsideBuildHeight(pos) || !level.getWorldBorder().isWithinBounds(pos)) return false;
            var chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
            // An absent client chunk is unknown, not proof that the marked block became air.
            return chunk == null || !chunk.getBlockState(pos).isAir();
        }

        static Anchor get(ItemStack stack, Level level) {
            var anchor = WandItem.data(stack).getCompound("Anchor").orElse(null);
            if (anchor == null) return null;
            String dimension = anchor.getStringOr("Dimension", "");
            if (!dimension.equals(level.dimension().identifier().toString())) return null;
            CompoundTag pos = anchor.getCompoundOrEmpty("Pos");
            return new Anchor(new BlockPos(pos.getIntOr("X", 0), pos.getIntOr("Y", 0), pos.getIntOr("Z", 0)), dimension);
        }

        static void set(ItemStack stack, Level level, BlockPos pos) {
            CompoundTag anchor = new CompoundTag();
            anchor.putString("Dimension", level.dimension().identifier().toString());
            CompoundTag coordinates = new CompoundTag();
            coordinates.putInt("X", pos.getX());
            coordinates.putInt("Y", pos.getY());
            coordinates.putInt("Z", pos.getZ());
            anchor.put("Pos", coordinates);
            updateData(stack, tag -> tag.put("Anchor", anchor));
        }

        static void clear(ItemStack stack) {
            if (data(stack).contains("Anchor")) updateData(stack, tag -> tag.remove("Anchor"));
        }
    }

    @Override public InteractionResult useOn(UseOnContext context) {
        if (context.getHand() != InteractionHand.MAIN_HAND || context.getPlayer() == null) return InteractionResult.PASS;
        if (context.getPlayer() instanceof ServerPlayer player) {
            WandServer.activate(player, new BlockHitResult(context.getClickLocation(), context.getClickedFace(),
                context.getClickedPos(), context.isInside()));
        }
        return context.getLevel().isClientSide() ? InteractionResult.SUCCESS : InteractionResult.SUCCESS_SERVER;
    }

    @Override public boolean isBarVisible(ItemStack stack) { return wear(stack) > 0; }
    @Override public int getBarWidth(ItemStack stack) { return Math.round(13F * remaining(stack) / durability); }
    @Override public int getBarColor(ItemStack stack) {
        return Mth.hsvToRgb((float) remaining(stack) / durability / 3F, 1F, 1F);
    }

    @Override public void appendHoverText(ItemStack stack, TooltipContext context, TooltipDisplay display,
                                          Consumer<Component> tooltip, TooltipFlag flags) {
        tooltip.accept(BuildWand.tr("capacity", capacity).withStyle(ChatFormatting.GRAY));
        tooltip.accept(BuildWand.tr("durability", remaining(stack), durability).withStyle(ChatFormatting.GRAY));
        tooltip.accept(BuildWand.tr("cancel").withStyle(ChatFormatting.DARK_GRAY));
    }
}

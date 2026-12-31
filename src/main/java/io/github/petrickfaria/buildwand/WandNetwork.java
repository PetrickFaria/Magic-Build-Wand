package io.github.petrickfaria.buildwand;

import net.minecraft.network.chat.Component;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.client.network.ClientPacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

final class WandNetwork {
    private record Open() implements CustomPacketPayload {
        private static final Open INSTANCE = new Open();
        private static final Type<Open> TYPE = new Type<>(BuildWand.id("open"));
        @Override public Type<Open> type() { return TYPE; }
    }

    private record CancelSelection() implements CustomPacketPayload {
        private static final CancelSelection INSTANCE = new CancelSelection();
        private static final Type<CancelSelection> TYPE = new Type<>(BuildWand.id("cancel_selection"));
        @Override public Type<CancelSelection> type() { return TYPE; }
    }

    private record PaletteEdit(int menuId, boolean enabled, int[] references, int[] weights) implements CustomPacketPayload {
        private static final Type<PaletteEdit> TYPE = new Type<>(BuildWand.id("palette_edit"));
        private static final StreamCodec<FriendlyByteBuf, PaletteEdit> CODEC = StreamCodec.of(
            (buffer, message) -> {
                buffer.writeVarInt(message.menuId).writeBoolean(message.enabled);
                for (int i = 0; i < MaterialPalette.SIZE; i++) {
                    buffer.writeByte(message.references[i]).writeByte(message.weights[i]);
                }
            },
            buffer -> {
                int id = buffer.readVarInt();
                boolean enabled = buffer.readBoolean();
                int[] references = new int[MaterialPalette.SIZE], weights = new int[MaterialPalette.SIZE];
                for (int i = 0; i < MaterialPalette.SIZE; i++) {
                    references[i] = buffer.readByte();
                    weights[i] = buffer.readUnsignedByte();
                }
                return new PaletteEdit(id, enabled, references, weights);
            });

        @Override public Type<PaletteEdit> type() { return TYPE; }
    }

    private record PaletteRejected(int menuId) implements CustomPacketPayload {
        private static final Type<PaletteRejected> TYPE = new Type<>(BuildWand.id("palette_rejected"));
        private static final StreamCodec<FriendlyByteBuf, PaletteRejected> CODEC = StreamCodec.of(
            (buffer, message) -> buffer.writeVarInt(message.menuId),
            buffer -> new PaletteRejected(buffer.readVarInt()));
        @Override public Type<PaletteRejected> type() { return TYPE; }
    }

    static void register(RegisterPayloadHandlersEvent event) {
        var registrar = event.registrar("8");
        registrar.playToServer(Open.TYPE, StreamCodec.unit(Open.INSTANCE), (message, context) -> {
            if (context.player() instanceof ServerPlayer player) open(player);
        });
        registrar.playToServer(PaletteEdit.TYPE, PaletteEdit.CODEC, (message, context) -> {
            if (context.player() instanceof ServerPlayer player && player.containerMenu instanceof WandMenu menu
                && menu.containerId == message.menuId) {
                if (menu.savePalette(player, message.enabled, message.references, message.weights)) player.closeContainer();
                else net.neoforged.neoforge.network.PacketDistributor.sendToPlayer(player,
                    new PaletteRejected(menu.containerId));
            }
        });
        registrar.playToClient(PaletteRejected.TYPE, PaletteRejected.CODEC, (message, context) ->
            WandClient.paletteRejected(message.menuId));
        registrar.playToServer(CancelSelection.TYPE, StreamCodec.unit(CancelSelection.INSTANCE), (message, context) -> {
            if (context.player() instanceof ServerPlayer player) WandServer.cancelSelection(player);
        });
    }

    static void requestMenu() { ClientPacketDistributor.sendToServer(Open.INSTANCE); }
    static void cancelSelection() { ClientPacketDistributor.sendToServer(CancelSelection.INSTANCE); }

    static void savePalette(int menuId, boolean enabled, int[] references, int[] weights) {
        ClientPacketDistributor.sendToServer(new PaletteEdit(menuId, enabled, references, weights));
    }

    private static void open(ServerPlayer player) {
        if (player.isSpectator() || !player.isAlive() || player.containerMenu instanceof WandMenu) return;
        ItemStack wand = player.getMainHandItem();
        if (!(wand.getItem() instanceof WandItem)) return;
        int held = player.getInventory().getSelectedSlot();
        Component title = wand.getHoverName();
        player.openMenu(new SimpleMenuProvider(
            (id, inventory, entity) -> new WandMenu(id, inventory, held, true), title), buffer -> buffer.writeByte(held));
    }
}

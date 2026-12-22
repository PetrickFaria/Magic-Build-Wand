package io.github.petrickfaria.buildwand;

import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.ChannelBuilder;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.SimpleChannel;

final class WandNetwork {
    private static final SimpleChannel CHANNEL = ChannelBuilder.named(BuildWand.id("main"))
        .networkProtocolVersion(6).simpleChannel();

    private record Open() {}
    private record CancelSelection() {}

    static void register() {
        CHANNEL.messageBuilder(Open.class, 0, NetworkDirection.PLAY_TO_SERVER)
            .encoder((message, buffer) -> {})
            .decoder(buffer -> new Open())
            .consumerMainThread((message, context) -> open(context.getSender()))
            .add();
        CHANNEL.messageBuilder(CancelSelection.class, 1, NetworkDirection.PLAY_TO_SERVER)
            .encoder((message, buffer) -> {})
            .decoder(buffer -> new CancelSelection())
            .consumerMainThread((message, context) -> {
                if (context.getSender() != null) WandServer.cancelSelection(context.getSender());
            })
            .add();
        CHANNEL.build();
    }

    static void requestMenu() { CHANNEL.send(new Open(), PacketDistributor.SERVER.noArg()); }
    static void cancelSelection() { CHANNEL.send(new CancelSelection(), PacketDistributor.SERVER.noArg()); }

    private static void open(ServerPlayer player) {
        if (player == null || player.isSpectator() || !player.isAlive() || player.containerMenu instanceof WandMenu) return;
        ItemStack wand = player.getMainHandItem();
        if (!(wand.getItem() instanceof WandItem)) return;
        int held = player.getInventory().getSelectedSlot();
        Component title = wand.getHoverName();
        player.openMenu(new SimpleMenuProvider(
            (id, inventory, entity) -> new WandMenu(id, inventory, held, true), title), buffer -> buffer.writeByte(held));
    }
}

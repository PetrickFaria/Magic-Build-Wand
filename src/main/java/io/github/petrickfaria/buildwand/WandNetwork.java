package io.github.petrickfaria.buildwand;

import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkHooks;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.simple.SimpleChannel;

import java.util.Optional;

final class WandNetwork {
    private static final String VERSION = "5";
    private static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
        BuildWand.id("main"), () -> VERSION, VERSION::equals, VERSION::equals);

    private record Open() {}
    private record CancelSelection() {}

    static void register() {
        CHANNEL.registerMessage(0, Open.class, (message, buffer) -> {}, buffer -> new Open(),
            (message, supplier) -> {
                var context = supplier.get();
                context.enqueueWork(() -> open(context.getSender()));
                context.setPacketHandled(true);
            }, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        CHANNEL.registerMessage(1, CancelSelection.class, (message, buffer) -> {}, buffer -> new CancelSelection(),
            (message, supplier) -> {
                var context = supplier.get();
                context.enqueueWork(() -> {
                    if (context.getSender() != null) WandServer.cancelSelection(context.getSender());
                });
                context.setPacketHandled(true);
            }, Optional.of(NetworkDirection.PLAY_TO_SERVER));
    }

    static void requestMenu() { CHANNEL.sendToServer(new Open()); }
    static void cancelSelection() { CHANNEL.sendToServer(new CancelSelection()); }

    private static void open(ServerPlayer player) {
        if (player == null || player.isSpectator() || !player.isAlive() || player.containerMenu instanceof WandMenu) return;
        ItemStack wand = player.getMainHandItem();
        if (!(wand.getItem() instanceof WandItem)) return;
        int held = player.getInventory().selected;
        Component title = wand.getHoverName();
        NetworkHooks.openScreen(player, new SimpleMenuProvider(
            (id, inventory, entity) -> new WandMenu(id, inventory, held, true), title), buffer -> buffer.writeByte(held));
    }
}

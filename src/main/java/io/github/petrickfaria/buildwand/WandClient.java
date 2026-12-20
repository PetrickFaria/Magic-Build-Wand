package io.github.petrickfaria.buildwand;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.MenuScreens;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.InputEvent;
import net.minecraftforge.client.event.RegisterGuiOverlaysEvent;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.client.event.RenderHighlightEvent;
import net.minecraftforge.client.event.RenderLevelLastEvent;
import net.minecraftforge.client.gui.overlay.VanillaGuiOverlay;
import net.minecraftforge.client.settings.IKeyConflictContext;
import net.minecraftforge.client.settings.KeyConflictContext;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.phys.HitResult;
import org.lwjgl.glfw.GLFW;

@Mod.EventBusSubscriber(modid = BuildWand.ID, bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
final class WandClient {
    private static final IKeyConflictContext HOLDING_WAND = new IKeyConflictContext() {
        @Override public boolean isActive() { return Events.holdingWand(); }

        @Override public boolean conflicts(IKeyConflictContext other) {
            return other == this || KeyConflictContext.IN_GAME.conflicts(other);
        }
    };
    private static final KeyMapping MENU_KEY = new KeyMapping("buildwand.open", HOLDING_WAND,
        InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_1, "buildwand.controls");

    @SubscribeEvent public static void keys(RegisterKeyMappingsEvent event) {
        event.register(MENU_KEY);
    }

    @SubscribeEvent public static void setup(FMLClientSetupEvent event) {
        event.enqueueWork(() -> MenuScreens.register(BuildWand.MENU.get(), WandScreen::new));
    }

    @SubscribeEvent public static void overlays(RegisterGuiOverlaysEvent event) {
        event.registerAbove(VanillaGuiOverlay.HOTBAR.id(), "selection",
            (gui, pose, delta, width, height) -> WandPreview.hud(pose, width, height));
    }

    @Mod.EventBusSubscriber(modid = BuildWand.ID, value = Dist.CLIENT)
    static final class Events {
        private static boolean holdingWand() {
            Minecraft game = Minecraft.getInstance();
            return game.screen == null && game.player != null && !game.player.isSpectator()
                && game.player.getMainHandItem().getItem() instanceof WandItem;
        }

        @SubscribeEvent public static void key(InputEvent.Key event) {
            if (event.getAction() == GLFW.GLFW_RELEASE || !holdingWand() ||
                !MENU_KEY.isActiveAndMatches(InputConstants.getKey(event.getKey(), event.getScanCode()))) return;
            suppressHotbar();
            if (event.getAction() == GLFW.GLFW_PRESS) WandNetwork.requestMenu();
        }

        @SubscribeEvent public static void mouse(InputEvent.MouseButton.Pre event) {
            if (event.getAction() == GLFW.GLFW_PRESS && holdingWand()
                && MENU_KEY.isActiveAndMatches(InputConstants.Type.MOUSE.getOrCreate(event.getButton()))) {
                Minecraft game = Minecraft.getInstance();
                if (game.options.keyUse.matchesMouse(event.getButton()) && awaitingSecondPointInAir(game)) return;
                event.setCanceled(true);
                WandNetwork.requestMenu();
            }
        }

        @SubscribeEvent public static void use(InputEvent.InteractionKeyMappingTriggered event) {
            if (!event.isUseItem() || event.getHand() != InteractionHand.MAIN_HAND || !holdingWand()) return;
            Minecraft game = Minecraft.getInstance();
            if (!awaitingSecondPointInAir(game)) return;
            event.setCanceled(true);
            event.setSwingHand(false);
            WandNetwork.cancelSelection();
            WandItem.Anchor.clear(game.player.getMainHandItem());
            WandPreview.reset();
        }

        private static boolean awaitingSecondPointInAir(Minecraft game) {
            if (game.hitResult == null || game.hitResult.getType() != HitResult.Type.MISS) return false;
            var held = game.player.getMainHandItem();
            return WandSettings.read(held).mode().twoPoints() && WandItem.Anchor.get(held, game.level) != null;
        }

        private static void suppressHotbar() {
            for (KeyMapping hotbar : Minecraft.getInstance().options.keyHotbarSlots) {
                if (hotbar.getKey().equals(MENU_KEY.getKey())) while (hotbar.consumeClick()) { }
            }
        }

        @SubscribeEvent public static void tick(TickEvent.ClientTickEvent event) {
            if (event.phase == TickEvent.Phase.END) {
                while (MENU_KEY.consumeClick()) { }
            }
        }

        @SubscribeEvent public static void logout(ClientPlayerNetworkEvent.LoggingOut event) {
            WandPreview.reset();
        }

        // Forge 43 has no stage after the cloud and weather passes have composited their targets.
        @SuppressWarnings("removal")
        @SubscribeEvent public static void draw(RenderLevelLastEvent event) {
            WandPreview.draw(event.getPoseStack(), event.getProjectionMatrix());
        }

        @SubscribeEvent public static void highlight(RenderHighlightEvent.Block event) {
            if (holdingWand() && WandPreview.validTarget(Minecraft.getInstance()) != null) event.setCanceled(true);
        }
    }
}

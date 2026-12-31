package io.github.petrickfaria.buildwand;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.HitResult;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.AddClientReloadListenersEvent;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.ExtractBlockOutlineRenderStateEvent;
import net.neoforged.neoforge.client.event.FrameGraphSetupEvent;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.event.RegisterMenuScreensEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.gui.VanillaGuiLayers;
import net.neoforged.neoforge.client.settings.IKeyConflictContext;
import net.neoforged.neoforge.client.settings.KeyConflictContext;

@EventBusSubscriber(modid = BuildWand.ID, value = Dist.CLIENT)
final class WandClient {
    private static Frustum previewFrustum;
    private static final IKeyConflictContext HOLDING_WAND = new IKeyConflictContext() {
        @Override public boolean isActive() { return Events.holdingWand(); }

        @Override public boolean conflicts(IKeyConflictContext other) {
            return other == this || KeyConflictContext.IN_GAME.conflicts(other);
        }
    };
    private static final KeyMapping MENU_KEY = new KeyMapping("buildwand.open", HOLDING_WAND,
        InputConstants.Type.KEYSYM, InputConstants.KEY_1, KeyMapping.Category.register(BuildWand.id("controls")));

    @SubscribeEvent public static void keys(RegisterKeyMappingsEvent event) {
        event.register(MENU_KEY);
    }

    @SubscribeEvent public static void registerScreens(RegisterMenuScreensEvent event) {
        event.register(BuildWand.MENU.get(), WandScreen::new);
    }

    @SubscribeEvent public static void reloadListeners(AddClientReloadListenersEvent event) {
        event.addListener(BuildWand.id("preview"), (ResourceManagerReloadListener) resources -> WandPreview.reset());
    }

    @SubscribeEvent public static void overlays(RegisterGuiLayersEvent event) {
        event.registerBelow(VanillaGuiLayers.OVERLAY_MESSAGE, BuildWand.id("selection"),
            (graphics, deltaTracker) -> WandPreview.hud(graphics));
    }

    static void paletteRejected(int menuId) {
        if (Minecraft.getInstance().screen instanceof PaletteScreen screen) screen.rejected(menuId);
    }

    @SubscribeEvent public static void frameSetup(FrameGraphSetupEvent event) {
        previewFrustum = event.getFrustum();
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void drawPreview(RenderLevelStageEvent.AfterLevel event) {
        WandPreview.draw(event.getLevelRenderState().cameraRenderState, Minecraft.getInstance().getMainRenderTarget(),
            event.getModelViewMatrix(), previewFrustum);
        previewFrustum = null;
    }

    @EventBusSubscriber(modid = BuildWand.ID, value = Dist.CLIENT)
    static final class Events {
        private static boolean holdingWand() {
            Minecraft game = Minecraft.getInstance();
            return game.screen == null && game.player != null && !game.player.isSpectator()
                && game.player.getMainHandItem().getItem() instanceof WandItem;
        }

        @SubscribeEvent public static void key(InputEvent.Key event) {
            if (event.getAction() == InputConstants.RELEASE || !holdingWand() ||
                !MENU_KEY.isActiveAndMatches(InputConstants.getKey(event.getKeyEvent()))) return;
            suppressHotbar();
            if (event.getAction() == InputConstants.PRESS) WandNetwork.requestMenu();
        }

        @SubscribeEvent public static void mouse(InputEvent.MouseButton.Pre event) {
            if (event.getAction() == InputConstants.PRESS && holdingWand()
                && MENU_KEY.isActiveAndMatches(InputConstants.Type.MOUSE.getOrCreate(event.getButton()))) {
                Minecraft game = Minecraft.getInstance();
                if (game.options.keyUse.getKey().equals(InputConstants.Type.MOUSE.getOrCreate(event.getButton()))
                    && hasPendingSelectionInAir(game)) return;
                WandNetwork.requestMenu();
                event.setCanceled(true);
            }
        }

        @SubscribeEvent public static void use(InputEvent.InteractionKeyMappingTriggered event) {
            if (!event.isUseItem() || event.getHand() != InteractionHand.MAIN_HAND || !holdingWand()) return;
            Minecraft game = Minecraft.getInstance();
            if (!hasPendingSelectionInAir(game)) return;
            event.setSwingHand(false);
            WandNetwork.cancelSelection();
            WandItem.Anchor.clear(game.player.getMainHandItem());
            WandPreview.reset();
            event.setCanceled(true);
        }

        private static boolean hasPendingSelectionInAir(Minecraft game) {
            if (game.hitResult == null || game.hitResult.getType() != HitResult.Type.MISS) return false;
            var held = game.player.getMainHandItem();
            return WandItem.Anchor.get(held, game.level) != null;
        }

        private static void suppressHotbar() {
            for (KeyMapping hotbar : Minecraft.getInstance().options.keyHotbarSlots) {
                if (hotbar.getKey().equals(MENU_KEY.getKey())) while (hotbar.consumeClick()) { }
            }
        }

        @SubscribeEvent public static void tick(ClientTickEvent.Post event) {
            while (MENU_KEY.consumeClick()) { }
        }

        @SubscribeEvent public static void logout(ClientPlayerNetworkEvent.LoggingOut event) {
            WandPreview.reset();
        }

        @SubscribeEvent public static void highlight(ExtractBlockOutlineRenderStateEvent event) {
            Minecraft game = Minecraft.getInstance();
            if (holdingWand() && game.gameMode != null && game.gameMode.getPlayerMode() != GameType.ADVENTURE
                && WandPreview.validTarget(game) != null) event.setCanceled(true);
        }
    }
}

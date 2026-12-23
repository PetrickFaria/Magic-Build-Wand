package io.github.petrickfaria.buildwand;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.MenuScreens;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.InputEvent;
import net.minecraftforge.client.event.AddGuiOverlayLayersEvent;
import net.minecraftforge.client.event.AddFramePassEvent;
import net.minecraftforge.client.FramePassManager;
import com.mojang.blaze3d.framegraph.FramePass;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.resource.ResourceHandle;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.LevelTargetBundle;
import net.minecraft.client.renderer.state.LevelRenderState;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.client.event.RegisterClientReloadListenersEvent;
import net.minecraftforge.client.event.RenderHighlightEvent;
import net.minecraftforge.client.gui.overlay.ForgeLayeredDraw;
import net.minecraftforge.client.settings.IKeyConflictContext;
import net.minecraftforge.client.settings.KeyConflictContext;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.listener.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.HitResult;

@Mod.EventBusSubscriber(modid = BuildWand.ID, value = Dist.CLIENT)
final class WandClient {
    private static final IKeyConflictContext HOLDING_WAND = new IKeyConflictContext() {
        @Override public boolean isActive() { return Events.holdingWand(); }

        @Override public boolean conflicts(IKeyConflictContext other) {
            return other == this || KeyConflictContext.IN_GAME.conflicts(other);
        }
    };
    private static final KeyMapping MENU_KEY = new KeyMapping("buildwand.open", HOLDING_WAND,
        InputConstants.Type.KEYSYM, InputConstants.KEY_1, KeyMapping.Category.register(BuildWand.id("controls")), 0);

    @SubscribeEvent public static void keys(RegisterKeyMappingsEvent event) {
        event.register(MENU_KEY);
    }

    @SubscribeEvent public static void registerScreens(FMLClientSetupEvent event) {
        event.enqueueWork(() -> MenuScreens.register(BuildWand.MENU.get(), WandScreen::new));
    }

    @SubscribeEvent public static void reloadListeners(RegisterClientReloadListenersEvent event) {
        event.registerReloadListener((ResourceManagerReloadListener) resources -> WandPreview.reset());
    }

    @SubscribeEvent public static void overlays(AddGuiOverlayLayersEvent event) {
        event.getLayeredDraw().addAbove(ForgeLayeredDraw.HOTBAR_AND_DECOS, BuildWand.id("selection"), ForgeLayeredDraw.ITEM_HOTBAR,
            (graphics, deltaTracker) -> WandPreview.hud(graphics));
    }

    @SubscribeEvent public static void framePass(AddFramePassEvent event) {
        event.addPass(BuildWand.id("preview"), new FramePassManager.PassDefinition() {
            private ResourceHandle<RenderTarget> main;

            @Override public void extracts(LevelTargetBundle targets, FramePass pass, DeltaTracker deltaTracker) {
                main = targets.main = pass.readsAndWrites(targets.main);
            }

            @Override public void executes(LevelRenderState state) {
                WandPreview.draw(state.cameraRenderState, main.get());
            }
        });
    }

    @Mod.EventBusSubscriber(modid = BuildWand.ID, value = Dist.CLIENT)
    static final class Events {
        private static boolean holdingWand() {
            Minecraft game = Minecraft.getInstance();
            return game.screen == null && game.player != null && !game.player.isSpectator()
                && game.player.getMainHandItem().getItem() instanceof WandItem;
        }

        @SubscribeEvent public static void key(InputEvent.Key event) {
            if (event.getAction() == InputConstants.RELEASE || !holdingWand() ||
                !MENU_KEY.isActiveAndMatches(InputConstants.getKey(event.getInfo()))) return;
            suppressHotbar();
            if (event.getAction() == InputConstants.PRESS) WandNetwork.requestMenu();
        }

        @SubscribeEvent public static boolean mouse(InputEvent.MouseButton.Pre event) {
            if (event.getAction() == InputConstants.PRESS && holdingWand()
                && MENU_KEY.isActiveAndMatches(InputConstants.Type.MOUSE.getOrCreate(event.getButton()))) {
                Minecraft game = Minecraft.getInstance();
                if (game.options.keyUse.getKey().equals(InputConstants.Type.MOUSE.getOrCreate(event.getButton()))
                    && awaitingSecondPointInAir(game)) return false;
                WandNetwork.requestMenu();
                return true;
            }
            return false;
        }

        @SubscribeEvent public static boolean use(InputEvent.InteractionKeyMappingTriggered event) {
            if (!event.isUseItem() || event.getHand() != InteractionHand.MAIN_HAND || !holdingWand()) return false;
            Minecraft game = Minecraft.getInstance();
            if (!awaitingSecondPointInAir(game)) return false;
            event.setSwingHand(false);
            WandNetwork.cancelSelection();
            WandItem.Anchor.clear(game.player.getMainHandItem());
            WandPreview.reset();
            return true;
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

        @SubscribeEvent public static void tick(TickEvent.ClientTickEvent.Post event) {
            while (MENU_KEY.consumeClick()) { }
        }

        @SubscribeEvent public static void logout(ClientPlayerNetworkEvent.LoggingOut event) {
            WandPreview.reset();
        }

        @SubscribeEvent public static boolean highlight(RenderHighlightEvent.Block event) {
            Minecraft game = Minecraft.getInstance();
            return holdingWand() && game.gameMode != null && game.gameMode.getPlayerMode() != GameType.ADVENTURE
                && WandPreview.validTarget(game) != null;
        }
    }
}

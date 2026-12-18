package io.github.petrickfaria.buildwand;

import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.Item;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.extensions.IForgeMenuType;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

import java.util.LinkedHashMap;
import java.util.Map;

@Mod(BuildWand.ID)
public final class BuildWand {
    public static final String ID = "buildwand";
    static final String NAME = "MagicBuildWand";
    private static final DeferredRegister<Item> ITEMS = DeferredRegister.create(ForgeRegistries.ITEMS, ID);
    private static final DeferredRegister<MenuType<?>> MENUS = DeferredRegister.create(ForgeRegistries.MENU_TYPES, ID);
    static final Map<String, RegistryObject<Item>> WANDS = new LinkedHashMap<>();
    static final RegistryObject<MenuType<WandMenu>> MENU = MENUS.register("wand", () -> IForgeMenuType.create(WandMenu::client));

    static {
        tier("wooden", 25);
        tier("stone", 50);
        tier("iron", 100);
        tier("gold", 250);
        tier("emerald", 500);
        tier("diamond", 1000);
        tier("netherite", 1_000_000);
    }

    private static void tier(String name, int capacity) {
        WANDS.put(name, ITEMS.register(name + "_build_wand", () -> new WandItem(capacity)));
    }

    public BuildWand() {
        IEventBus modBus = FMLJavaModLoadingContext.get().getModEventBus();
        ITEMS.register(modBus);
        MENUS.register(modBus);
        WandNetwork.register();
        MinecraftForge.EVENT_BUS.register(WandServer.class);
    }

    static ResourceLocation id(String path) {
        return new ResourceLocation(ID, path);
    }

    static net.minecraft.network.chat.MutableComponent tr(String key, Object... args) {
        return Component.translatable(ID + "." + key, args);
    }
}

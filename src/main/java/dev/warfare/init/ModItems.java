package dev.warfare.init;

import dev.warfare.Warfare;
import dev.warfare.item.GunItem;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

public final class ModItems {
    public static final DeferredRegister<Item> ITEMS =
            DeferredRegister.create(ForgeRegistries.ITEMS, Warfare.MODID);

    public static final RegistryObject<GunItem> AK74M = ITEMS.register("ak74m",
            () -> new GunItem(new Item.Properties().stacksTo(1)));

    public static final RegistryObject<Item> AMMO_545 = ITEMS.register("ammo_545",
            () -> new Item(new Item.Properties().stacksTo(64)));

    public static final DeferredRegister<CreativeModeTab> TABS =
            DeferredRegister.create(Registries.CREATIVE_MODE_TAB, Warfare.MODID);

    public static final RegistryObject<CreativeModeTab> COMBAT_TAB = TABS.register("combat", () ->
            CreativeModeTab.builder()
                    .title(Component.translatable("itemGroup.warfare.combat"))
                    .icon(() -> new ItemStack(AK74M.get()))
                    .displayItems((parameters, output) -> {
                        output.accept(AK74M.get());
                        output.accept(AMMO_545.get());
                    })
                    .build());

    private ModItems() {}
}

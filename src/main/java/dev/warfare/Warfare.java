package dev.warfare;

import dev.warfare.init.ModEntities;
import dev.warfare.init.ModItems;
import dev.warfare.sound.ModSounds;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;

@Mod(Warfare.MODID)
public class Warfare {
    public static final String MODID = "warfare";

    public Warfare() {
        IEventBus modBus = FMLJavaModLoadingContext.get().getModEventBus();

        ModItems.ITEMS.register(modBus);
        ModItems.TABS.register(modBus);
        ModEntities.ENTITIES.register(modBus);
        ModSounds.SOUNDS.register(modBus);

        dev.warfare.network.ModNetwork.init();
    }
}

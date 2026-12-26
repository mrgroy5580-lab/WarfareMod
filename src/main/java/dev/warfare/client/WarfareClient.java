package dev.warfare.client;

import dev.warfare.Warfare;
import dev.warfare.client.renderer.BulletRenderer;
import dev.warfare.init.ModEntities;
import net.minecraft.client.KeyMapping;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
import org.lwjgl.glfw.GLFW;

/** Client-only registrations: entity renderers + the reload key mapping (MOD bus). */
@Mod.EventBusSubscriber(modid = Warfare.MODID, bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
public final class WarfareClient {

    public static final KeyMapping RELOAD_KEY = new KeyMapping(
            "key.warfare.reload",
            net.minecraftforge.client.event.InputEvent.Type.KEYSYM,
            GLFW.GLFW_KEY_R,
            "key.categories.warfare");

    @SubscribeEvent
    public static void onRegisterKeys(RegisterKeyMappingsEvent event) {
        event.register(RELOAD_KEY);
    }

    @SubscribeEvent
    public static void onClientSetup(FMLClientSetupEvent event) {
        event.enqueueWork(() -> net.minecraft.client.renderer.entity.EntityRenderers.register(
                ModEntities.BULLET.get(), BulletRenderer::new));
    }

    private WarfareClient() {}
}

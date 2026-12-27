package dev.warfare.client;

import dev.warfare.Warfare;
import dev.warfare.client.renderer.Ak74mItemRenderer;
import dev.warfare.item.GunItem;
import dev.warfare.network.ModNetwork;
import dev.warfare.network.ReloadPacket;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ViewportEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * Client FORGE-bus handlers: forwards the reload key press to the server.
 * Uses {@link WarfareClient#RELOAD_KEY} so rebinding in Options works.
 */
@Mod.EventBusSubscriber(modid = Warfare.MODID, value = Dist.CLIENT)
public final class ClientForgeEvents {

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        while (WarfareClient.RELOAD_KEY.consumeClick()) {
            LocalPlayer player = Minecraft.getInstance().player;
            if (player != null && player.getMainHandItem().getItem() instanceof GunItem) {
                ModNetwork.CHANNEL.sendToServer(new ReloadPacket());
            }
        }
        // Spring-damper camera recoil (visual only; the real climb is server side).
        Ak74mItemRenderer.tickRecoil(0.05F);
    }

    /**
     * Applies the renderer's recoil spring as a temporary camera offset
     * (pitch up, small yaw/roll jitter) while the AK is held in first person.
     */
    @SubscribeEvent
    public static void onCameraAngles(ViewportEvent.ComputeCameraAngles event) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || !mc.options.getCameraType().isFirstPerson()) {
            return;
        }
        if (!(mc.player.getMainHandItem().getItem() instanceof GunItem)
                && !(mc.player.getOffhandItem().getItem() instanceof GunItem)) {
            return;
        }
        event.setPitch(event.getPitch() - Ak74mItemRenderer.camPitchKick);
        event.setYaw(event.getYaw() + Ak74mItemRenderer.camYawKick);
        event.setRoll(event.getRoll() + Ak74mItemRenderer.camRollKick);
    }

    private ClientForgeEvents() {}
}

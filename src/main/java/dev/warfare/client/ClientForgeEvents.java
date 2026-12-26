package dev.warfare.client;

import dev.warfare.Warfare;
import dev.warfare.item.GunItem;
import dev.warfare.network.ModNetwork;
import dev.warfare.network.ReloadPacket;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraftforge.api.distmarker.Dist;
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
    }

    private ClientForgeEvents() {}
}

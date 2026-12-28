package dev.warfare.network;

import dev.warfare.item.GunItem;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/** Client -> Server: "player pressed the reload key". No payload needed. */
public class ReloadPacket {

    public ReloadPacket() {
    }

    public ReloadPacket(FriendlyByteBuf buf) {
        // no fields
    }

    public static void encode(ReloadPacket packet, FriendlyByteBuf buf) {
        // no fields
    }

    public static void handle(ReloadPacket packet, Supplier<NetworkEvent.Context> ctxSupplier) {
        NetworkEvent.Context ctx = ctxSupplier.get();
        ServerPlayer sender = ctx.getSender();
        if (sender != null) {
            ItemStack stack = sender.getMainHandItem();
            if (stack.getItem() instanceof GunItem) {
                ((GunItem) stack.getItem()).startReload(sender.level(), sender, stack);
            }
        }
        ctx.setPacketHandled(true);
    }
}

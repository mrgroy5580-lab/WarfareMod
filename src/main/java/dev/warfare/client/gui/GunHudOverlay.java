package dev.warfare.client.gui;

import dev.warfare.item.GunItem;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.client.gui.overlay.ForgeGui;

/**
 * FPS-style weapon HUD (bottom-right, above the hotbar), shown only while a
 * {@link GunItem} is held: weapon icon + name, loaded ammo, reserve ammo,
 * and a reload progress bar while reloading.
 *
 * <p>All values come from the stack NBT, which the server syncs to the
 * client automatically, plus the (client-visible) inventory contents.</p>
 */
public final class GunHudOverlay {

    private static final int PANEL_W = 132;
    private static final int PANEL_H = 44;
    private static final int PANEL_BG = 0xAA101010;
    private static final int ACCENT = 0xFFFFB02E;
    private static final int TEXT_WHITE = 0xFFFFFF;
    private static final int TEXT_GRAY = 0xB0B0B0;
    private static final int TEXT_RED = 0xFF5555;
    private static final int TEXT_ORANGE = 0xFFAA00;
    private static final int TEXT_YELLOW = 0xFFFFC02E;

    private GunHudOverlay() {}

    /** IGuiOverlay entry point - signature must match IGuiOverlay.render(ForgeGui, ...). */
    public static void render(ForgeGui gui, GuiGraphics graphics, float partialTick, int screenWidth, int screenHeight) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        if (player == null || mc.options.hideGui || mc.screen != null) {
            return;
        }

        ItemStack stack = heldGun(player);
        if (stack.isEmpty()) {
            return;
        }

        Font font = mc.font;
        int ammo = GunItem.getAmmo(stack);
        boolean reloading = GunItem.isReloading(stack, player.level());
        boolean creative = player.getAbilities().instabuild;
        Component reserveText = creative
                ? Component.translatable("gui.warfare.reserve", "∞")
                : Component.translatable("gui.warfare.reserve", GunItem.countReserveAmmo(player));

        int x = screenWidth - PANEL_W - 8;
        int y = screenHeight - PANEL_H - 26;

        // Panel background + accent stripe.
        graphics.fill(x, y, x + PANEL_W, y + PANEL_H, PANEL_BG);
        graphics.fill(x, y, x + 3, y + PANEL_H, ACCENT);

        // Weapon icon on the left.
        graphics.renderItem(stack, x + 8, y + PANEL_H / 2 - 8);

        int textRight = x + PANEL_W - 8;

        // Weapon name (the currently selected weapon), right-aligned.
        Component weaponName = stack.getHoverName();
        graphics.drawString(font, weaponName,
                textRight - font.width(weaponName), y + 5, TEXT_WHITE);

        // Big ammo counter, right-aligned and scaled up.
        String ammoText = ammo + " / " + GunItem.MAX_AMMO;
        int ammoColor = ammoColor(ammo, reloading, player.level().getGameTime());
        drawRightAlignedScaled(graphics, font, ammoText, textRight, y + 15, 1.8F, ammoColor);

        // Reserve ammo, right-aligned.
        graphics.drawString(font, reserveText,
                textRight - font.width(reserveText), y + PANEL_H - 13, TEXT_GRAY);

        // Reload progress bar along the bottom edge of the panel.
        if (reloading) {
            int barX = x + 3;
            int barW = PANEL_W - 3;
            int barY = y + PANEL_H - 3;
            graphics.fill(barX, barY, barX + barW, barY + 3, 0xFF333333);
            int filled = (int) (barW * GunItem.getReloadProgress(stack, player.level()));
            if (filled > 0) {
                graphics.fill(barX, barY, barX + filled, barY + 3, TEXT_YELLOW);
            }
        }
    }

    private static ItemStack heldGun(LocalPlayer player) {
        ItemStack main = player.getMainHandItem();
        if (main.getItem() instanceof GunItem) {
            return main;
        }
        ItemStack off = player.getOffhandItem();
        return off.getItem() instanceof GunItem ? off : ItemStack.EMPTY;
    }

    private static int ammoColor(int ammo, boolean reloading, long gameTime) {
        if (reloading) {
            return TEXT_YELLOW;
        }
        if (ammo <= 0) {
            // Blink red on empty instead of a constant alarm colour.
            return (gameTime / 10) % 2 == 0 ? TEXT_RED : TEXT_WHITE;
        }
        if (ammo <= 5) {
            return TEXT_ORANGE;
        }
        return TEXT_WHITE;
    }

    private static void drawRightAlignedScaled(GuiGraphics graphics, Font font, String text,
                                               int rightX, int y, float scale, int color) {
        int textW = font.width(text);
        graphics.pose().pushPose();
        graphics.pose().translate(rightX - textW * scale, y, 0.0F);
        graphics.pose().scale(scale, scale, 1.0F);
        graphics.drawString(font, text, 0, 0, color);
        graphics.pose().popPose();
    }
}

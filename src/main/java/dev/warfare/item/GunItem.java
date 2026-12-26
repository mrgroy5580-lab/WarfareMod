package dev.warfare.item;

import dev.warfare.client.model.Ak74mGeoModel;
import dev.warfare.client.renderer.Ak74mItemRenderer;
import dev.warfare.entity.BulletEntity;
import dev.warfare.init.ModItems;
import dev.warfare.sound.ModSounds;
import net.minecraft.ChatFormatting;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.UseAnim;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.client.extensions.common.IClientItemExtensions;
import net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer;
import org.jetbrains.annotations.Nullable;
import software.bernie.geckolib.animatable.GeoItem;
import software.bernie.geckolib.animatable.SingletonGeoAnimatable;
import software.bernie.geckolib.core.animation.AnimationController;
import software.bernie.geckolib.core.animation.AnimatableManager;
import software.bernie.geckolib.core.animation.AnimationState;
import software.bernie.geckolib.core.animation.RawAnimation;
import software.bernie.geckolib.core.object.PlayState;
import software.bernie.geckolib.core.animatable.instance.AnimatableInstanceCache;
import software.bernie.geckolib.util.GeckoLibUtil;

import java.util.List;
import java.util.function.Consumer;

/**
 * AK-74M - a GeckoLib 4 {@link GeoItem} for Minecraft 1.20.1 (Forge).
 *
 * <p>Strict GeckoLib 4 pattern used here (verified against the shipped
 * geckolib-forge-1.20.1-4.8.6 jar):</p>
 * <ul>
 *   <li>{@code AnimatableInstanceCache} from {@link GeckoLibUtil#createInstanceCache}.</li>
 *   <li>{@link SingletonGeoAnimatable#registerSyncedAnimatable} in the constructor,
 *       so animations can be triggered from the server and synced to all clients
 *       that can see the player ({@link #triggerAnimServer}).</li>
 *   <li>Client renderer handed out from {@link #initializeClient} via
 *       {@link IClientItemExtensions} - NOT the GeckoLib 3 {@code createGeoRenderer}.</li>
 *   <li>One {@link AnimationController} ("gun_controller") running the looping
 *       "idle" animation, plus triggerable "shoot" / "reload" animations played
 *       through {@code RawAnimation.begin().thenPlay(...)}.</li>
 * </ul>
 *
 * <p>Gameplay: hold right mouse button to fire (full-auto, {@link #FIRE_INTERVAL_TICKS}
 * ticks between shots, server-side in {@link #onUseTick}). Loaded ammo and reload
 * state live in the stack NBT. Reload is started with the R key
 * (see {@code dev.warfare.network.ReloadPacket}) or automatically on an empty
 * trigger pull, consumes {@code ammo_545} items from the inventory when the
 * reload finishes.</p>
 */
public class GunItem extends Item implements GeoItem {

    public static final String CONTROLLER_NAME = "gun_controller";
    public static final String ANIM_IDLE = "idle";
    public static final String ANIM_SHOOT = "shoot";
    public static final String ANIM_RELOAD = "reload";

    public static final int MAX_AMMO = 30;
    /** Ticks between shots while holding fire: 2 ticks = 100 ms = 600 rpm (AK-like). */
    public static final int FIRE_INTERVAL_TICKS = 2;
    /** Must match "reload" animation_length (2.0 s) in ak74m.animation.json. */
    public static final int RELOAD_TICKS = 40;
    /** Blocks per tick (~80 m/s). */
    public static final float BULLET_SPEED = 4.0F;
    public static final float BULLET_DAMAGE = 6.0F;

    private static final String NBT_AMMO = "Ammo";
    private static final String NBT_LAST_SHOT = "LastShotTick";
    private static final String NBT_RELOAD_END = "ReloadEndTick";

    private final AnimatableInstanceCache cache =
            GeckoLibUtil.createInstanceCache(this);

    public GunItem(Properties properties) {
        super(properties);
        // Required for server-triggered, synced animations on a singleton (item) animatable.
        SingletonGeoAnimatable.registerSyncedAnimatable(this);
    }

    // ------------------------------------------------------------------ client

    @Override
    public void initializeClient(Consumer<IClientItemExtensions> consumer) {
        consumer.accept(new IClientItemExtensions() {
            private final Ak74mItemRenderer renderer = new Ak74mItemRenderer(new Ak74mGeoModel());

            @Override
            public BlockEntityWithoutLevelRenderer getCustomRenderer() {
                return renderer;
            }
        });
    }

    // --------------------------------------------------------------- animation

    @Override
    public void registerControllers(AnimatableManager.ControllerRegistrar controllers) {
        controllers.add(new AnimationController<>(this, CONTROLLER_NAME, 0, this::idlePredicate)
                .triggerableAnim(ANIM_SHOOT, RawAnimation.begin().thenPlay(ANIM_SHOOT))
                .triggerableAnim(ANIM_RELOAD, RawAnimation.begin().thenPlay(ANIM_RELOAD)));
    }

    private PlayState idlePredicate(AnimationState<GunItem> state) {
        state.getController().setAnimation(RawAnimation.begin().thenLoop(ANIM_IDLE));
        return PlayState.CONTINUE;
    }

    @Override
    public AnimatableInstanceCache getAnimatableInstanceCache() {
        return cache;
    }

    /**
     * Trigger a synced animation on every client that can see {@code player}
     * (including the shooter). Must be called server-side.
     */
    private void triggerAnimServer(Level level, Player player, ItemStack stack, String animName) {
        if (level instanceof ServerLevel) {
            long instanceId = GeoItem.getOrAssignId(stack, (ServerLevel) level);
            // triggerAnim is a default instance method on SingletonGeoAnimatable
            // (only registerSyncedAnimatable is static in GeckoLib 4.8.6), so it
            // must be called on this GunItem instance, not on the interface.
            triggerAnim(player, instanceId, CONTROLLER_NAME, animName);
        }
    }

    // ------------------------------------------------------------------ usage

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        // Enter "using" state; onUseTick then fires repeatedly while RMB is held.
        player.startUsingItem(hand);
        return InteractionResultHolder.consume(stack);
    }

    @Override
    public void onUseTick(Level level, LivingEntity entity, ItemStack stack, int remainingUseTicks) {
        if (!level.isClientSide() && entity instanceof Player) {
            tryShoot(level, (Player) entity, stack);
        }
    }

    @Override
    public int getUseDuration(ItemStack stack) {
        return 72000;
    }

    @Override
    public UseAnim getUseAnimation(ItemStack stack) {
        return UseAnim.NONE;
    }

    // ----------------------------------------------------------------- shooting

    public void tryShoot(Level level, Player player, ItemStack stack) {
        if (isReloading(stack, level)) {
            return;
        }
        CompoundTag tag = stack.getOrCreateTag();
        long now = level.getGameTime();
        if (now - tag.getLong(NBT_LAST_SHOT) < FIRE_INTERVAL_TICKS) {
            return;
        }

        int ammo = getAmmo(stack);
        if (ammo <= 0) {
            tag.putLong(NBT_LAST_SHOT, now);
            level.playSound(null, player.blockPosition(), ModSounds.DRY_FIRE.get(),
                    SoundSource.PLAYERS, 0.7F, 1.0F);
            // Auto-reload if there is reserve ammo (no-op + click if not).
            startReload(level, player, stack);
            return;
        }

        tag.putLong(NBT_LAST_SHOT, now);
        setAmmo(stack, ammo - 1);

        Vec3 eye = player.getEyePosition();
        Vec3 look = player.getLookAngle();
        Vec3 start = eye.add(look.scale(1.2)).add(0.0, -0.12, 0.0);
        Vec3 dir = look.add(
                (player.getRandom().nextDouble() - 0.5) * 0.012,
                (player.getRandom().nextDouble() - 0.5) * 0.012,
                (player.getRandom().nextDouble() - 0.5) * 0.012).normalize();

        BulletEntity bullet = new BulletEntity(level, player, start, dir.scale(BULLET_SPEED));
        level.addFreshEntity(bullet);

        level.playSound(null, player.blockPosition(), ModSounds.SHOT.get(),
                SoundSource.PLAYERS, 1.2F, 0.95F + player.getRandom().nextFloat() * 0.1F);

        // Small recoil kick (pitch up); there is no recovery spring yet - see README TODOs.
        player.setXRot(player.getXRot() - 0.45F);

        triggerAnimServer(level, player, stack, ANIM_SHOOT);
    }

    // ------------------------------------------------------------------ reload

    /**
     * Start a reload. Server-side only.
     *
     * @return true if a reload was started
     */
    public boolean startReload(Level level, Player player, ItemStack stack) {
        if (level.isClientSide() || isReloading(stack, level)) {
            return false;
        }
        if (getAmmo(stack) >= MAX_AMMO) {
            return false;
        }
        if (!player.getAbilities().instabuild && countReserveAmmo(player) <= 0) {
            level.playSound(null, player.blockPosition(), ModSounds.DRY_FIRE.get(),
                    SoundSource.PLAYERS, 0.7F, 1.0F);
            return false;
        }
        stack.getOrCreateTag().putLong(NBT_RELOAD_END, level.getGameTime() + RELOAD_TICKS);
        level.playSound(null, player.blockPosition(), ModSounds.RELOAD.get(),
                SoundSource.PLAYERS, 1.0F, 1.0F);
        triggerAnimServer(level, player, stack, ANIM_RELOAD);
        return true;
    }

    private void finishReload(Level level, Player player, ItemStack stack) {
        int need = MAX_AMMO - getAmmo(stack);
        int taken = consumeReserveAmmo(player, need);
        setAmmo(stack, getAmmo(stack) + taken);
        CompoundTag tag = stack.getTag();
        if (tag != null) {
            tag.remove(NBT_RELOAD_END);
        }
    }

    @Override
    public void inventoryTick(ItemStack stack, Level level, Entity entity, int slotId, boolean isSelected) {
        if (level.isClientSide()) {
            return;
        }
        if (level instanceof ServerLevel && entity instanceof Player) {
            CompoundTag tag = stack.getTag();
            if (tag == null || !tag.contains(GeoItem.ID_NBT_KEY)) {
                GeoItem.getOrAssignId(stack, (ServerLevel) level);
            }
        }
        if (entity instanceof Player
                && isReloading(stack, level)
                && level.getGameTime() >= stack.getOrCreateTag().getLong(NBT_RELOAD_END)) {
            finishReload(level, (Player) entity, stack);
        }
    }

    /** 0..1 reload progress for the HUD (reads the server-synced stack NBT on the client). */
    public static float getReloadProgress(ItemStack stack, Level level) {
        CompoundTag tag = stack.getTag();
        if (tag == null) {
            return 0.0F;
        }
        long remaining = tag.getLong(NBT_RELOAD_END) - level.getGameTime();
        if (remaining <= 0) {
            return 1.0F;
        }
        float progress = 1.0F - (float) remaining / (float) RELOAD_TICKS;
        return Math.max(0.0F, Math.min(1.0F, progress));
    }

    // --------------------------------------------------------------------- NBT

    public static boolean isReloading(ItemStack stack, Level level) {
        CompoundTag tag = stack.getTag();
        return tag != null && tag.getLong(NBT_RELOAD_END) > level.getGameTime();
    }

    /** Loaded rounds. A fresh gun (no NBT yet) spawns loaded. */
    public static int getAmmo(ItemStack stack) {
        CompoundTag tag = stack.getTag();
        if (tag == null || !tag.contains(NBT_AMMO)) {
            return MAX_AMMO;
        }
        return Math.max(0, Math.min(MAX_AMMO, tag.getInt(NBT_AMMO)));
    }

    public static void setAmmo(ItemStack stack, int ammo) {
        stack.getOrCreateTag().putInt(NBT_AMMO, Math.max(0, Math.min(MAX_AMMO, ammo)));
    }

    /** Actual number of spare rounds in the player's inventory. Used by the HUD too. */
    public static int countReserveAmmo(Player player) {
        int total = 0;
        for (ItemStack inv : player.getInventory().items) {
            if (inv.is(ModItems.AMMO_545.get())) {
                total += inv.getCount();
            }
        }
        return total;
    }

    private static int consumeReserveAmmo(Player player, int need) {
        if (player.getAbilities().instabuild) {
            return need;
        }
        int taken = 0;
        for (ItemStack inv : player.getInventory().items) {
            if (taken >= need) {
                break;
            }
            if (inv.is(ModItems.AMMO_545.get())) {
                int take = Math.min(need - taken, inv.getCount());
                inv.shrink(take);
                taken += take;
            }
        }
        return taken;
    }

    // ------------------------------------------------------------------ tooltip

    @Override
    public void appendHoverText(ItemStack stack, @Nullable Level level, List<Component> lines, TooltipFlag flag) {
        super.appendHoverText(stack, level, lines, flag);
        lines.add(Component.translatable("gui.warfare.ammo", getAmmo(stack), MAX_AMMO)
                .withStyle(ChatFormatting.GRAY));
        if (level != null && isReloading(stack, level)) {
            lines.add(Component.translatable("gui.warfare.reloading").withStyle(ChatFormatting.YELLOW));
        }
    }
}

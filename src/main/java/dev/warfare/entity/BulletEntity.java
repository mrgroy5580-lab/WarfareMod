package dev.warfare.entity;

import dev.warfare.item.GunItem;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.entity.projectile.Projectile;

/**
 * Fast, almost-flat projectile. Movement + swept hit detection come from
 * {@link Projectile}; only gravity, lifetime and damage are added here.
 */
public class BulletEntity extends Projectile {

    private static final int MAX_LIFE_TICKS = 100; // 5 s at 4 blocks/tick = 400 blocks range cap

    private int ticksAlive;

    public BulletEntity(EntityType<? extends BulletEntity> type, Level level) {
        super(type, level);
    }

    public BulletEntity(Level level, LivingEntity shooter, Vec3 startPos, Vec3 velocity) {
        super(dev.warfare.init.ModEntities.BULLET.get(), level);
        setOwner(shooter);
        setPos(startPos.x, startPos.y, startPos.z);
        setDeltaMovement(velocity);
        yRot = shooter.getYRot();
        xRot = shooter.getXRot();
    }

    @Override
    protected double getGravity() {
        // Slight drop only: 0.002/tick^2 gives ~0.5 block drop over 100 blocks at speed 4.
        return 0.002;
    }

    @Override
    public boolean canHitEntity(Entity entity) {
        // Projectile's default check does not exclude the shooter.
        return entity != getOwner() && super.canHitEntity(entity);
    }

    @Override
    protected void onHitEntity(EntityHitResult result) {
        super.onHitEntity(result);
        Entity hit = result.getEntity();
        if (hit instanceof LivingEntity) {
            ((LivingEntity) hit).hurt(damageSources().mobProjectile(this, getOwner()), GunItem.BULLET_DAMAGE);
        }
        discard();
    }

    @Override
    protected void onHitBlock(net.minecraft.world.phys.BlockHitResult result) {
        super.onHitBlock(result);
        discard();
    }

    @Override
    public void tick() {
        super.tick();
        if (++ticksAlive > MAX_LIFE_TICKS) {
            discard();
        }
    }

    @Override
    public boolean isPickable() {
        return false;
    }
}

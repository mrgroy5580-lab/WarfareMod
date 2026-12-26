package dev.warfare.sound;

import dev.warfare.Warfare;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

/**
 * Placeholder sounds synthesized in code (noise/thump bursts, encoded to ogg).
 * Drop real recordings over the files in {@code assets/warfare/sounds/}
 * to replace them - no code change needed.
 */
public final class ModSounds {
    public static final DeferredRegister<SoundEvent> SOUNDS =
            DeferredRegister.create(ForgeRegistries.SOUND_EVENTS, Warfare.MODID);

    public static final RegistryObject<SoundEvent> SHOT =
            SOUNDS.register("ak74m_shot", () -> SoundEvent.createVariableRangeLocation(
                    new ResourceLocation(Warfare.MODID, "ak74m_shot")));

    public static final RegistryObject<SoundEvent> RELOAD =
            SOUNDS.register("ak74m_reload", () -> SoundEvent.createVariableRangeLocation(
                    new ResourceLocation(Warfare.MODID, "ak74m_reload")));

    public static final RegistryObject<SoundEvent> DRY_FIRE =
            SOUNDS.register("ak74m_dry_fire", () -> SoundEvent.createVariableRangeLocation(
                    new ResourceLocation(Warfare.MODID, "ak74m_dry_fire")));

    private ModSounds() {}
}

package dev.warfare.client.model;

import dev.warfare.Warfare;
import dev.warfare.item.GunItem;
import net.minecraft.resources.ResourceLocation;
import software.bernie.geckolib.model.GeoModel;

/**
 * AK-74M geometry/texture/animation resources (see tools/glb_to_geckolib.py
 * for how the geo file was produced from ak-74m.glb).
 *
 * Paths follow the GeckoLib convention:
 *   assets/&lt;modid&gt;/geo/&lt;name&gt;.geo.json
 *   assets/&lt;modid&gt;/textures/item/&lt;name&gt;.png
 *   assets/&lt;modid&gt;/animations/&lt;name&gt;.animation.json
 */
public class Ak74mGeoModel extends GeoModel<GunItem> {

    @Override
    public ResourceLocation getModelResource(GunItem animatable) {
        return new ResourceLocation(Warfare.MODID, "geo/ak74m.geo.json");
    }

    @Override
    public ResourceLocation getTextureResource(GunItem animatable) {
        return new ResourceLocation(Warfare.MODID, "textures/item/ak74m.png");
    }

    @Override
    public ResourceLocation getAnimationResource(GunItem animatable) {
        return new ResourceLocation(Warfare.MODID, "animations/ak74m.animation.json");
    }
}

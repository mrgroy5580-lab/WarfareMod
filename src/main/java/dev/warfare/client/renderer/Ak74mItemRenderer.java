package dev.warfare.client.renderer;

import dev.warfare.item.GunItem;
import software.bernie.geckolib.model.GeoModel;
import software.bernie.geckolib.renderer.GeoItemRenderer;

/**
 * Item renderer for {@link GunItem}. Takes the {@link GeoModel} in the
 * constructor, exactly like every other GeckoLib 4 item renderer.
 *
 * <p>The held/gui/ground transforms come from
 * {@code assets/warfare/models/item/ak74m.json} ("builtin/entity" parent +
 * "display" block) - geo units in the model are already baked at final size
 * (30 units long, grip at the origin), so no extra scale is applied here.</p>
 */
public class Ak74mItemRenderer extends GeoItemRenderer<GunItem> {

    public Ak74mItemRenderer(GeoModel<GunItem> model) {
        super(model);
    }
}

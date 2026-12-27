package dev.warfare.client.renderer;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import dev.warfare.Warfare;
import dev.warfare.client.model.GeoBody;
import dev.warfare.item.GunItem;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import software.bernie.geckolib.cache.object.BakedGeoModel;
import software.bernie.geckolib.cache.object.GeoBone;
import software.bernie.geckolib.model.GeoModel;
import software.bernie.geckolib.renderer.GeoItemRenderer;

/**
 * First-person presentation renderer for the AK-74M.
 * <p>
 * GeckoLib 4.8.6 only renders cube bones, so the smooth GLB triangles live
 * in {@code ak74m.mesh} (see {@code tools/glb_to_mesh.py}) and are emitted
 * here per bone inside the pose matrix GeckoLib applied. The geo bones
 * carry pivots/animations only; their names match the mesh entries.
 * <p>
 * Rendering passes:
 * <ul>
 *   <li>Main pass (inherited render type/buffer): gun triangles only.</li>
 *   <li>Skin pass ({@link #postRender}): a GeckoLib {@code reRender} of the
 *       same baked model where {@link #renderCubesOfBone} emits only the
 *       skin-flagged arm bones into an {@code entityCutout} buffer bound to
 *       the local player's skin texture - so the visible hands wear the
 *       player's own skin, sleeves included. First person only.</li>
 *   <li>Effects (first person, in {@link #postRender}): muzzle flash cross
 *       quads riding the animated {@code muzzle_flash} bone, ejecting brass
 *       shells in item space, and world-space smoke puffs at the muzzle.</li>
 * </ul>
 * Camera recoil is a spring-damper kept in static fields; the renderer adds
 * impulses when it sees the magazine count drop (a shot was fired) and
 * {@code ClientForgeEvents} ticks the spring every client tick and applies
 * it through {@code ViewportEvent.ComputeCameraAngles}.
 */
public class Ak74mItemRenderer extends GeoItemRenderer<GunItem> {

    private static final ResourceLocation MESH_ID =
            new ResourceLocation(Warfare.MODID, "models/ak74m.mesh");
    private static final ResourceLocation FLASH_TEX =
            new ResourceLocation(Warfare.MODID, "textures/effect/muzzle_flash.png");
    private static final ResourceLocation BRASS_TEX =
            new ResourceLocation(Warfare.MODID, "textures/effect/brass.png");

    private static final String MUZZLE_FLASH_BONE = "muzzle_flash";

    // Ejection port in item (render) space: right side of the receiver,
    // just above the bolt bone. Render-space -X is the gun's right side.
    private static final Vector3f PORT_POS = new Vector3f(-0.061F, 0.235F, -0.353F);
    private static final float SHELL_LIFE = 0.55F;
    private static final int SHELL_POOL = 24;

    private GeoBody body;                 // lazily loaded on first render
    private boolean skinPass;             // true only during the skin reRender
    private Matrix4f muzzleMatrix;        // pose of the muzzle_flash bone this frame
    private float muzzleScale;            // its animation scale this frame

    private final Shell[] shells = new Shell[SHELL_POOL];
    private int shellCursor;
    private int lastAmmo = -1;
    private long lastFrameNanos;

    // ------------------------------------------------------------ camera recoil (static)

    /** Degrees; read by {@code ClientForgeEvents.onCameraAngles}. */
    public static float camPitchKick;
    public static float camYawKick;
    public static float camRollKick;

    private static float recPitch, recPitchVel;
    private static float recYaw, recYawVel;
    private static float recRoll, recRollVel;

    /** Called when a shot is detected. Adds a spring impulse. */
    public static void addRecoilImpulse() {
        recPitchVel = Math.min(recPitchVel + 8.0F, 22.0F);
        recYawVel += (float) (Math.random() - 0.5) * 4.4F;
        recRollVel += (float) (Math.random() - 0.5) * 6.0F;
    }

    /** Spring-damper step. Called once per client tick from ClientForgeEvents. */
    public static void tickRecoil(float dt) {
        recPitchVel += (-90.0F * recPitch - 13.0F * recPitchVel) * dt;
        recPitch += recPitchVel * dt;
        recYawVel += (-90.0F * recYaw - 13.0F * recYawVel) * dt;
        recYaw += recYawVel * dt;
        recRollVel += (-110.0F * recRoll - 15.0F * recRollVel) * dt;
        recRoll += recRollVel * dt;
        recPitch = clamp(recPitch, -0.4F, 3.0F);
        recYaw = clamp(recYaw, -1.5F, 1.5F);
        recRoll = clamp(recRoll, -2.0F, 2.0F);
        camPitchKick = recPitch;
        camYawKick = recYaw;
        camRollKick = recRoll;
    }

    private static float clamp(float v, float min, float max) {
        return Math.max(min, Math.min(max, v));
    }

    // ------------------------------------------------------------ construction

    public Ak74mItemRenderer(GeoModel<GunItem> model) {
        super(model);
        for (int i = 0; i < shells.length; i++) {
            shells[i] = new Shell();
        }
    }

    private GeoBody body() {
        if (body == null) {
            body = GeoBody.load(MESH_ID);
        }
        return body;
    }

    // ------------------------------------------------------------ triangle emission

    @Override
    public void renderCubesOfBone(PoseStack poseStack, GeoBone bone, VertexConsumer buffer,
                                  int packedLight, int packedOverlay,
                                  float red, float green, float blue, float alpha) {
        if (MUZZLE_FLASH_BONE.equals(bone.getName())) {
            muzzleMatrix = new Matrix4f(poseStack.last().pose());
            muzzleScale = bone.getScaleX();
        }
        GeoBody.BoneMesh mesh = body().get(bone.getName());
        if (mesh == null || mesh.tris().length == 0) {
            return;
        }
        // Main pass draws the gun; the skin pass draws only the arm bones.
        if (mesh.skin() != skinPass) {
            return;
        }
        for (GeoBody.Tri t : mesh.tris()) {
            emitTri(poseStack, buffer, t.a(), packedLight, packedOverlay, red, green, blue, alpha);
            emitTri(poseStack, buffer, t.b(), packedLight, packedOverlay, red, green, blue, alpha);
            emitTri(poseStack, buffer, t.c(), packedLight, packedOverlay, red, green, blue, alpha);
        }
    }

    private final Vector3f scratchNormal = new Vector3f();

    /**
     * Transform a direction by the current normal matrix into
     * {@link #scratchNormal}. Uses {@code Matrix3f.transform(Vector3f)} -
     * the same call GeckoLib's own cube renderer uses in this JOML version
     * (there is no transformDirection overload on Matrix3f here).
     */
    private void transformNormal(PoseStack poseStack, float nx, float ny, float nz) {
        poseStack.last().normal().transform(scratchNormal.set(nx, ny, nz));
    }

    private void emitTri(PoseStack poseStack, VertexConsumer buffer, float[] v,
                         int light, int overlay, float r, float g, float b, float a) {
        transformNormal(poseStack, v[5], v[6], v[7]);
        buffer.vertex(poseStack.last().pose(), v[0], v[1], v[2])
                .color(r, g, b, a)
                .uv(v[3], v[4])
                .overlayCoords(overlay)
                .uv2(light)
                .normal(scratchNormal.x, scratchNormal.y, scratchNormal.z)
                .endVertex();
    }

    // ------------------------------------------------------------ post-render effects

    @Override
    public void postRender(PoseStack poseStack, GunItem animatable, BakedGeoModel model,
                           MultiBufferSource bufferSource, VertexConsumer buffer, boolean isReRender,
                           float partialTick, int packedLight, int packedOverlay,
                           float red, float green, float blue, float alpha) {
        if (isReRender) {
            // Our own skin reRender lands here too; effects must run exactly once.
            return;
        }

        ItemDisplayContext perspective = this.renderPerspective;
        boolean firstPerson = perspective == ItemDisplayContext.FIRST_PERSON_LEFT_HAND
                || perspective == ItemDisplayContext.FIRST_PERSON_RIGHT_HAND;

        // Shot detection: magazine count dropped since last frame.
        int ammo = GunItem.getAmmo(this.currentItemStack);
        if (lastAmmo >= 0 && ammo < lastAmmo && firstPerson) {
            onShotFx();
        }
        lastAmmo = ammo;

        float dt = frameDt();

        if (!firstPerson) {
            return;
        }

        renderSkinPass(poseStack, animatable, model, bufferSource, partialTick,
                packedLight, packedOverlay, red, green, blue, alpha);
        renderMuzzleFlash(poseStack, bufferSource);
        updateAndRenderShells(poseStack, bufferSource, dt, packedLight, packedOverlay);
    }

    private float frameDt() {
        long now = System.nanoTime();
        float dt = lastFrameNanos == 0 ? 0.016F : (now - lastFrameNanos) / 1.0E9F;
        lastFrameNanos = now;
        return Math.min(dt, 0.05F);
    }

    private void onShotFx() {
        addRecoilImpulse();
        spawnShell();
        spawnSmokeParticles();
    }

    /**
     * Re-render only the arm bones with the local player's own skin texture.
     * <p>
     * Deliberately NOT GeckoLib's {@code reRender}: its {@code actuallyRender}
     * calls {@code AnimatableTexture.setAndUpdate}, which ends with
     * {@code RenderSystem.setShaderTexture(0, gunTexture)} - rebinding the gun
     * atlas right before our skin vertices are drawn, so the arms sampled the
     * gun texture (wood-orange shards / dark smudges instead of skin). Walk
     * the bones manually instead; they are already posed by the main pass.
     */
    private void renderSkinPass(PoseStack poseStack, GunItem animatable, BakedGeoModel model,
                                MultiBufferSource bufferSource, float partialTick,
                                int packedLight, int packedOverlay,
                                float red, float green, float blue, float alpha) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) {
            return;
        }
        ResourceLocation skin = mc.player.getSkinTextureLocation();
        RenderType skinType = skinRenderType(skin);
        VertexConsumer skinBuffer = bufferSource.getBuffer(skinType);
        skinPass = true;
        try {
            poseStack.pushPose();
            for (GeoBone bone : model.topLevelBones()) {
                renderRecursively(poseStack, animatable, bone, skinType, bufferSource, skinBuffer,
                        true, partialTick, packedLight, packedOverlay, red, green, blue, alpha);
            }
            poseStack.popPose();
        } finally {
            skinPass = false;
        }
    }

    private ResourceLocation cachedSkinLocation;
    private RenderType cachedSkinType;

    /** Cached per skin location (a fresh RenderType every frame would leak
     *  BufferSource builders and can confuse texture-state caching). */
    private RenderType skinRenderType(ResourceLocation skin) {
        if (!skin.equals(cachedSkinLocation)) {
            cachedSkinLocation = skin;
            cachedSkinType = RenderType.entityCutout(skin);
        }
        return cachedSkinType;
    }

    /** Belt and braces: if anything calls this during the skin pass, bind the
     *  player's skin instead of letting GeckoLib rebind the gun texture. */
    @Override
    public void updateAnimatedTextureFrame(GunItem animatable) {
        if (skinPass) {
            Minecraft mc = Minecraft.getInstance();
            if (mc.player != null) {
                com.mojang.blaze3d.systems.RenderSystem.setShaderTexture(
                        0, mc.player.getSkinTextureLocation());
            }
            return;
        }
        super.updateAnimatedTextureFrame(animatable);
    }

    /** Crossed star quads at the muzzle, scaled by the muzzle_flash bone animation. */
    private void renderMuzzleFlash(PoseStack poseStack, MultiBufferSource bufferSource) {
        if (muzzleMatrix == null || muzzleScale <= 0.03F) {
            return;
        }
        VertexConsumer fb = bufferSource.getBuffer(RenderType.entityTranslucent(FLASH_TEX));
        int light = 15728880; // full bright (lightmap 15,15)
        poseStack.pushPose();
        poseStack.mulPoseMatrix(muzzleMatrix);
        // Random roll each visible frame: the star strobes like real muzzle flash.
        poseStack.mulPose(Axis.ZP.rotation((float) (Math.random() * Math.PI)));
        // Plane facing the shooter (XY), star texture reads fully.
        quad(fb, poseStack,
                -0.42F, -0.42F, 0.0F, 0.0F, 0.0F,
                 0.42F, -0.42F, 0.0F, 1.0F, 0.0F,
                 0.42F,  0.42F, 0.0F, 1.0F, 1.0F,
                -0.42F,  0.42F, 0.0F, 0.0F, 1.0F,
                0.0F, 0.0F, -1.0F, light);
        // Plane along the barrel (XZ), forward spike included in the texture.
        quad(fb, poseStack,
                -0.40F, 0.0F,  0.08F, 0.0F, 0.0F,
                 0.40F, 0.0F,  0.08F, 1.0F, 0.0F,
                 0.40F, 0.0F, -0.78F, 1.0F, 1.0F,
                -0.40F, 0.0F, -0.78F, 0.0F, 1.0F,
                0.0F, 1.0F, 0.0F, light);
        poseStack.popPose();
    }

    private void quad(VertexConsumer buffer, PoseStack poseStack,
                             float x0, float y0, float z0, float u0, float v0,
                             float x1, float y1, float z1, float u1, float v1,
                             float x2, float y2, float z2, float u2, float v2,
                             float x3, float y3, float z3, float u3, float v3,
                             float nx, float ny, float nz, int light) {
        vert(buffer, poseStack, x0, y0, z0, u0, v0, nx, ny, nz, light);
        vert(buffer, poseStack, x1, y1, z1, u1, v1, nx, ny, nz, light);
        vert(buffer, poseStack, x2, y2, z2, u2, v2, nx, ny, nz, light);
        vert(buffer, poseStack, x0, y0, z0, u0, v0, nx, ny, nz, light);
        vert(buffer, poseStack, x2, y2, z2, u2, v2, nx, ny, nz, light);
        vert(buffer, poseStack, x3, y3, z3, u3, v3, nx, ny, nz, light);
    }

    private void vert(VertexConsumer buffer, PoseStack poseStack,
                      float x, float y, float z, float u, float v,
                      float nx, float ny, float nz, int light) {
        transformNormal(poseStack, nx, ny, nz);
        buffer.vertex(poseStack.last().pose(), x, y, z)
                .color(1.0F, 1.0F, 1.0F, 1.0F)
                .uv(u, v)
                .overlayCoords(0)
                .uv2(light)
                .normal(scratchNormal.x, scratchNormal.y, scratchNormal.z)
                .endVertex();
    }

    // ------------------------------------------------------------ shells

    private static final class Shell {
        final Vector3f pos = new Vector3f();
        final Vector3f vel = new Vector3f();
        float spin;
        float age = Float.MAX_VALUE;
    }

    private void spawnShell() {
        Shell s = shells[shellCursor];
        shellCursor = (shellCursor + 1) % shells.length;
        s.pos.set(PORT_POS);
        // Eject right (-> render -X), up and slightly back, in item space.
        s.vel.set(-(0.8F + (float) Math.random() * 0.7F),
                1.1F + (float) Math.random() * 0.8F,
                0.2F + (float) Math.random() * 0.5F);
        s.spin = (float) (Math.random() * Math.PI * 2.0);
        s.age = 0.0F;
    }

    private void updateAndRenderShells(PoseStack poseStack, MultiBufferSource bufferSource,
                                       float dt, int packedLight, int packedOverlay) {
        boolean anyActive = false;
        for (Shell s : shells) {
            if (s.age < SHELL_LIFE) {
                anyActive = true;
                break;
            }
        }
        if (!anyActive) {
            return;
        }
        VertexConsumer buf = bufferSource.getBuffer(RenderType.entityCutoutNoCull(BRASS_TEX));
        for (Shell s : shells) {
            if (s.age >= SHELL_LIFE) {
                continue;
            }
            s.age += dt;
            s.vel.y -= 4.2F * dt;
            s.pos.add(s.vel.x * dt, s.vel.y * dt, s.vel.z * dt);
            s.spin += 16.0F * dt;
            float fade = s.age >= SHELL_LIFE - 0.12F ? (SHELL_LIFE - s.age) / 0.12F : 1.0F;
            poseStack.pushPose();
            poseStack.translate(s.pos.x, s.pos.y, s.pos.z);
            poseStack.mulPose(Axis.XP.rotation(s.spin));
            poseStack.mulPose(Axis.ZP.rotation(s.spin * 0.63F));
            emitBrassBox(buf, poseStack, packedLight, packedOverlay, fade);
            poseStack.popPose();
        }
    }

    /** Small elongated box (casing): half extents x/y 0.011, z 0.030. */
    private void emitBrassBox(VertexConsumer buffer, PoseStack poseStack,
                                     int light, int overlay, float alpha) {
        float hx = 0.011F, hy = 0.011F, hz = 0.030F;
        // +Z cap
        boxFace(buffer, poseStack, light, overlay, alpha,
                -hx, -hy, hz, hx, -hy, hz, hx, hy, hz, -hx, hy, hz, 0, 0, 1);
        // -Z cap
        boxFace(buffer, poseStack, light, overlay, alpha,
                hx, -hy, -hz, -hx, -hy, -hz, -hx, hy, -hz, hx, hy, -hz, 0, 0, -1);
        // +X side
        boxFace(buffer, poseStack, light, overlay, alpha,
                hx, -hy, hz, hx, -hy, -hz, hx, hy, -hz, hx, hy, hz, 1, 0, 0);
        // -X side
        boxFace(buffer, poseStack, light, overlay, alpha,
                -hx, -hy, -hz, -hx, -hy, hz, -hx, hy, hz, -hx, hy, -hz, -1, 0, 0);
        // +Y side
        boxFace(buffer, poseStack, light, overlay, alpha,
                -hx, hy, hz, hx, hy, hz, hx, hy, -hz, -hx, hy, -hz, 0, 1, 0);
        // -Y side
        boxFace(buffer, poseStack, light, overlay, alpha,
                -hx, -hy, -hz, hx, -hy, -hz, hx, -hy, hz, -hx, -hy, hz, 0, -1, 0);
    }

    private void boxFace(VertexConsumer buffer, PoseStack poseStack, int light, int overlay,
                                float alpha,
                                float x0, float y0, float z0,
                                float x1, float y1, float z1,
                                float x2, float y2, float z2,
                                float x3, float y3, float z3,
                                float nx, float ny, float nz) {
        brassVert(buffer, poseStack, x0, y0, z0, 0, 1, nx, ny, nz, light, overlay, alpha);
        brassVert(buffer, poseStack, x1, y1, z1, 1, 1, nx, ny, nz, light, overlay, alpha);
        brassVert(buffer, poseStack, x2, y2, z2, 1, 0, nx, ny, nz, light, overlay, alpha);
        brassVert(buffer, poseStack, x0, y0, z0, 0, 1, nx, ny, nz, light, overlay, alpha);
        brassVert(buffer, poseStack, x2, y2, z2, 1, 0, nx, ny, nz, light, overlay, alpha);
        brassVert(buffer, poseStack, x3, y3, z3, 0, 0, nx, ny, nz, light, overlay, alpha);
    }

    private void brassVert(VertexConsumer buffer, PoseStack poseStack,
                           float x, float y, float z, float u, float v,
                           float nx, float ny, float nz, int light, int overlay, float alpha) {
        transformNormal(poseStack, nx, ny, nz);
        buffer.vertex(poseStack.last().pose(), x, y, z)
                .color(1.0F, 1.0F, 1.0F, alpha)
                .uv(u, v)
                .overlayCoords(overlay)
                .uv2(light)
                .normal(scratchNormal.x, scratchNormal.y, scratchNormal.z)
                .endVertex();
    }

    // ------------------------------------------------------------ smoke (world particles)

    private void spawnSmokeParticles() {
        Minecraft mc = Minecraft.getInstance();
        AbstractClientPlayer player = mc.player;
        if (player == null || mc.level == null) {
            return;
        }
        Vec3 eye = player.getEyePosition();
        Vec3 look = player.getLookAngle();
        Vec3 right = look.cross(new Vec3(0.0, 1.0, 0.0));
        right = right.lengthSqr() < 1.0E-4 ? new Vec3(1, 0, 0) : right.normalize();
        // Muzzle sits roughly ahead, slightly right and below the eye in FP view.
        Vec3 muzzle = eye.add(look.scale(1.35)).add(right.scale(0.14)).add(0.0, -0.17, 0.0);
        Vec3 port = eye.add(look.scale(0.55)).add(right.scale(0.24)).add(0.0, -0.04, 0.0);
        for (int i = 0; i < 2; i++) {
            double vx = look.x * 0.12 + (Math.random() - 0.5) * 0.03;
            double vy = 0.03 + Math.random() * 0.03;
            double vz = look.z * 0.12 + (Math.random() - 0.5) * 0.03;
            mc.level.addParticle(ParticleTypes.SMOKE,
                    muzzle.x, muzzle.y, muzzle.z, vx, vy, vz);
        }
        mc.level.addParticle(ParticleTypes.SMOKE,
                port.x, port.y, port.z,
                right.x * 0.03, 0.045, right.z * 0.03);
    }
}

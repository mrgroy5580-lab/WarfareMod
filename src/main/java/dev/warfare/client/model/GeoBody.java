package dev.warfare.client.model;

import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import org.slf4j.Logger;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

/**
 * Loads {@code assets/warfare/models/ak74m.mesh} - the smooth triangle mesh
 * converted from {@code ak-74m.glb} by {@code tools/glb_to_mesh.py}.
 * <p>
 * GeckoLib 4.8.6 parses Bedrock {@code poly_mesh} bones but its baked model
 * factory only builds cubes and {@code GeoRenderer} only draws cubes, so the
 * real triangles travel in this binary sidecar file instead. The bones in
 * {@code ak74m.geo.json} carry pivots/animations only; the renderer emits
 * these triangles per bone inside the pose matrix GeckoLib applied.
 * <p>
 * Format (big-endian): {@code 'WGMS'}, u8 version, u16 boneCount, then per
 * bone: u16 nameLen, name, u8 flags (bit 0 = skin/arm bone, rendered with
 * the local player's skin in first person), u32 triCount, and per-vertex
 * 8 floats (position, uv, normal) with vertices in render coordinates
 * (x mirrored and scaled to blocks, (x/16, y/16, z/16)). Winding of the
 * gun triangles already accounts for the X mirror, so they are stored
 * ready to emit in order.
 */
public final class GeoBody {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** One triangle: 3 vertices, each [x,y,z,u,v,nx,ny,nz] in render space. */
    public record Tri(float[] a, float[] b, float[] c) {}

    public record BoneMesh(String name, boolean skin, Tri[] tris) {}

    private static final int MAX_BONES = 4096;
    private static final int MAX_TRIS = 8_000_000;

    private final BoneMesh[] bones;

    public GeoBody(BoneMesh[] bones) {
        this.bones = bones;
    }

    public BoneMesh[] bones() {
        return bones;
    }

    public BoneMesh get(String name) {
        for (BoneMesh b : bones) {
            if (b.name().equals(name)) return b;
        }
        return null;
    }

    /** Parse the binary mesh resource. Never throws into the render loop. */
    public static GeoBody load(ResourceLocation id) {
        Optional<Resource> opt = Minecraft.getInstance().getResourceManager().getResource(id);
        if (opt.isEmpty()) {
            LOGGER.error("GeoBody: resource not found: {}", id);
            return new GeoBody(new BoneMesh[0]);
        }
        try (InputStream in = opt.get().open();
             DataInputStream dis = new DataInputStream(in)) {
            byte[] magic = new byte[4];
            dis.readFully(magic);
            if (magic[0] != 'W' || magic[1] != 'G' || magic[2] != 'M' || magic[3] != 'S') {
                LOGGER.error("GeoBody: bad magic in {}", id);
                return new GeoBody(new BoneMesh[0]);
            }
            int version = dis.readUnsignedByte();
            if (version != 1) {
                LOGGER.error("GeoBody: unsupported version {} in {}", version, id);
                return new GeoBody(new BoneMesh[0]);
            }
            int boneCount = dis.readUnsignedShort();
            if (boneCount > MAX_BONES) {
                LOGGER.error("GeoBody: absurd bone count {} in {}", boneCount, id);
                return new GeoBody(new BoneMesh[0]);
            }
            BoneMesh[] bones = new BoneMesh[boneCount];
            for (int i = 0; i < boneCount; i++) {
                int nameLen = dis.readUnsignedShort();
                byte[] nameBytes = new byte[nameLen];
                dis.readFully(nameBytes);
                String name = new String(nameBytes, StandardCharsets.US_ASCII);
                int flags = dis.readUnsignedByte();
                long triCount = dis.readInt() & 0xFFFFFFFFL;
                if (triCount > MAX_TRIS) {
                    LOGGER.error("GeoBody: absurd tri count {} for bone {}", triCount, name);
                    return new GeoBody(new BoneMesh[0]);
                }
                Tri[] tris = new Tri[(int) triCount];
                for (int t = 0; t < tris.length; t++) {
                    float[] a = readVert(dis);
                    float[] b = readVert(dis);
                    float[] c = readVert(dis);
                    tris[t] = new Tri(a, b, c);
                }
                bones[i] = new BoneMesh(name, (flags & 1) != 0, tris);
            }
            return new GeoBody(bones);
        } catch (IOException e) {
            LOGGER.error("GeoBody: failed to load {}", id, e);
            return new GeoBody(new BoneMesh[0]);
        }
    }

    private static float[] readVert(DataInputStream dis) throws IOException {
        float[] v = new float[8];
        for (int i = 0; i < 8; i++) {
            v[i] = dis.readFloat();
        }
        return v;
    }
}

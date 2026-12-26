#!/usr/bin/env python3
"""
GLB (Sketchfab AK-74M) -> GeckoLib 4 geo.json converter for Minecraft 1.20.1.

Why voxelization?
-----------------
GeckoLib 4.8.6's JSON loader *parses* Bedrock `poly_mesh` bones
(software.bernie.geckolib.loading.json.raw.PolyMesh exists in the jar),
but the baked-model factory that actually builds geometry
(BakedModelFactory$Builtin.constructBone) only ever reads `cubes` --
a `poly_mesh` bone is constructed with zero cubes and renders nothing.
So a faithful 16,860-triangle mesh cannot be fed to a stock GeoModel.
The faithful-enough, pattern-compliant route is voxelization into
axis-aligned cubes, one bone per named GLB part (so magazine / bolt /
trigger can still be animated independently), with per-face UVs
sampled from the original 1024x1024 diffuse atlas.

Pipeline:
  1. Parse GLB, bake full node world matrices (Sketchfab root rotations included).
  2. Map to model space: muzzle -> -Z, up -> +Y, right side -> +X
     (this GLB is already in that orientation after world baking;
     length lies along Z, magazine hangs along -Y -- verified from AABBs).
  3. Scale so total length == TARGET_LENGTH geo units (16 units = 1 block),
     translate so the grip bbox centre sits at the origin.
  4. Surface-sample every triangle (barycentric grid, step = voxel/2),
     mark voxels; a voxel shared by several parts goes to the part whose
     sample is closest to the voxel centre (avoids z-fighting duplicates).
  5. Emit one cube per voxel; per-face UV = 12x12px rect of the diffuse
     atlas sampled from the neighbouring voxel in that face's direction
     (fallback: the voxel's own sample).

Usage:
  python3 tools/glb_to_geckolib.py [--voxel-size 0.4] [--target-length 30]
                                   [--preview docs/ak74m-preview.png]
Stdlib only, except the optional preview (Pillow if available).
"""
import argparse, json, math, os, struct, sys

# ---------------------------------------------------------------- GLB loading
COMP = {5120: ('b', 1), 5121: ('B', 1), 5122: ('h', 2), 5123: ('H', 2),
        5125: ('I', 4), 5126: ('f', 4)}

def load_glb(path):
    data = open(path, 'rb').read()
    assert data[:4] == b'glTF', 'not a GLB file'
    off, chunks = 12, []
    while off < len(data):
        clen, ctype = struct.unpack('<II', data[off:off + 8])
        chunks.append(data[off + 8:off + 8 + clen]); off += 8 + clen
    return json.loads(chunks[0]), chunks[1]

def mat_mul(a, b):
    r = [0.0] * 16
    for c in range(4):
        for rw in range(4):
            r[c * 4 + rw] = sum(a[k * 4 + rw] * b[c * 4 + k] for k in range(4))
    return r

def mat_from_node(n):
    if 'matrix' in n:
        return list(n['matrix'])
    t = n.get('translation', [0, 0, 0]); x, y, z, w = n.get('rotation', [0, 0, 0, 1])
    s = n.get('scale', [1, 1, 1])
    r00, r10, r20 = 1 - 2*(y*y+z*z), 2*(x*y+z*w), 2*(x*z-y*w)
    r01, r11, r21 = 2*(x*y-z*w), 1 - 2*(x*x+z*z), 2*(y*z+x*w)
    r02, r12, r22 = 2*(x*z+y*w), 2*(y*z-x*w), 1 - 2*(x*x+y*y)
    return [r00*s[0], r10*s[0], r20*s[0], 0, r01*s[1], r11*s[1], r21*s[1], 0,
            r02*s[2], r12*s[2], r22*s[2], 0, t[0], t[1], t[2], 1]

def xf(m, p):
    x, y, z = p
    return (m[0]*x + m[4]*y + m[8]*z + m[12],
            m[1]*x + m[5]*y + m[9]*z + m[13],
            m[2]*x + m[6]*y + m[10]*z + m[14])

def read_accessor(gltf, bin_data, idx):
    acc = gltf['accessors'][idx]; bv = gltf['bufferViews'][acc['bufferView']]
    fmt, sz = COMP[acc['componentType']]
    ncomp = {'SCALAR': 1, 'VEC2': 2, 'VEC3': 3, 'VEC4': 4}[acc['type']]
    stride = bv.get('byteStride', sz * ncomp)
    base = bv.get('byteOffset', 0) + acc.get('byteOffset', 0)
    return [struct.unpack_from('<' + fmt * ncomp, bin_data, base + i * stride)
            for i in range(acc['count'])]

def world_parts(gltf, bin_data):
    """[(part_node_name, world_positions, uvs, indices)] -- one entry per mesh primitive."""
    nodes = gltf['nodes']; parent = [-1] * len(nodes)
    for i, n in enumerate(nodes):
        for c in n.get('children', []):
            parent[c] = i
    def world_mat(i):
        chain = []
        while i != -1:
            chain.append(i); i = parent[i]
        m = [1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1]
        for idx in reversed(chain):
            m = mat_mul(m, mat_from_node(nodes[idx]))
        return m
    out = []
    for i, n in enumerate(nodes):
        if 'mesh' not in n:
            continue
        m = world_mat(i)
        pname = nodes[parent[i]].get('name', 'part') if parent[i] >= 0 else 'part'
        for prim in gltf['meshes'][n['mesh']]['primitives']:
            pos = read_accessor(gltf, bin_data, prim['attributes']['POSITION'])
            uv = (read_accessor(gltf, bin_data, prim['attributes']['TEXCOORD_0'])
                  if 'TEXCOORD_0' in prim['attributes'] else [(0.0, 0.0)] * len(pos))
            idx = [v[0] for v in read_accessor(gltf, bin_data, prim['indices'])]
            out.append((pname, [xf(m, p) for p in pos], uv, idx))
    return out

def extract_diffuse(gltf, bin_data):
    """Raw PNG bytes of the material's baseColorTexture image."""
    mat = gltf['materials'][0]
    tex_idx = mat['pbrMetallicRoughness']['baseColorTexture']['index']
    img_idx = gltf['textures'][tex_idx]['source']
    bv = gltf['bufferViews'][gltf['images'][img_idx]['bufferView']]
    off = bv.get('byteOffset', 0)
    return bin_data[off:off + bv['byteLength']], gltf['images'][img_idx].get('mimeType')

def tex_size(png_bytes):
    assert png_bytes[:8] == b'\x89PNG\r\n\x1a\n'
    return struct.unpack('>II', png_bytes[16:24])

# ---------------------------------------------------------------- bone naming
RENAME = {
    'Stock_low': 'stock', 'Stock_plate_low': 'stock_plate',
    'Sling_mount_low': 'sling_mount', 'Receiver_low': 'receiver_lower',
    'Grip_low': 'grip', 'Rivets_low': 'rivets',
    'Magazine_Relese_low': 'magazine_release', 'Trigger_guard_low': 'trigger_guard',
    'Trigger_low': 'trigger', 'Bolt_low': 'bolt',
    'Rear_Sight_Block_low': 'rear_sight_block',
    'Rear_Sight_Block_Lever_low': 'rear_sight_lever',
    'Reciever_low': 'upper_receiver', 'Dust_cover_inside_low': 'dust_cover_inside',
    'Handguard_low': 'handguard', 'Handguard_up_low': 'handguard_upper',
    'Magazine_low': 'magazine', 'Barrel_low': 'barrel',
    'Gas_block_low': 'gas_block', 'Button_low': 'stock_button',
    'Cleaning_rod_low': 'cleaning_rod', 'Dust_cover_low': 'dust_cover',
    'Fire_Selector_low': 'fire_selector', 'Rear_Sight_Knobs_low': 'rear_sight_knobs',
    'Rear_Sight_Leaf_low': 'rear_sight_leaf', 'Dovetail_low': 'dovetail',
    'Button2_low': 'button_2',
}

def bone_name(part_node_name):
    base = part_node_name
    # strip trailing _<digits> (the "_low_16" style suffixes)
    head, _, tail = base.rpartition('_')
    if tail.isdigit():
        base = head
    if base in RENAME:
        return RENAME[base]
    return base.lower()

# Pivot strategy: most bones rotate about their bbox centre; parts that swing
# on a hinge (magazine in its well, trigger) pivot at their top face centre.
TOP_PIVOT_BONES = {'magazine', 'trigger', 'magazine_release'}

def dist(a, b):
    return math.sqrt(sum((a[i] - b[i]) ** 2 for i in range(3)))

def bbox(points):
    return ([min(p[k] for p in points) for k in range(3)],
            [max(p[k] for p in points) for k in range(3)])

# ---------------------------------------------------------------- voxelize
def voxelize(parts_geo, voxel):
    """parts_geo: [(bone_name, positions, uvs, indices)] in geo units.
    Returns dict voxel_key -> (dist_to_centre, bone_idx, uv, sample_pos)."""
    vox = {}
    step = voxel * 0.5
    for bi, (_name, pos, uv, idx) in enumerate(parts_geo):
        for t in range(0, len(idx), 3):
            ia, ib, ic = idx[t], idx[t + 1], idx[t + 2]
            a, b, c = pos[ia], pos[ib], pos[ic]
            ua, ub, uc = uv[ia], uv[ib], uv[ic]
            n = max(1, int(math.ceil(max(dist(a, b), dist(b, c), dist(c, a)) / step)))
            for i in range(n + 1):
                for j in range(n + 1 - i):
                    wa, wb, wc = 1 - (i + j) / n, i / n, j / n
                    p = (wa*a[0] + wb*b[0] + wc*c[0],
                         wa*a[1] + wb*b[1] + wc*c[1],
                         wa*a[2] + wb*b[2] + wc*c[2])
                    u = (wa*ua[0] + wb*ub[0] + wc*uc[0],
                         wa*ua[1] + wb*ub[1] + wc*uc[1])
                    key = (math.floor(p[0] / voxel), math.floor(p[1] / voxel),
                           math.floor(p[2] / voxel))
                    centre = ((key[0] + .5) * voxel, (key[1] + .5) * voxel,
                              (key[2] + .5) * voxel)
                    d = dist(p, centre)
                    cur = vox.get(key)
                    if cur is None or d < cur[0]:
                        vox[key] = (d, bi, u, p)
    return vox

FACE_DIRS = {  # geo.json face name -> voxel offset of the neighbouring voxel
    'north': (0, 0, -1), 'south': (0, 0, 1), 'west': (-1, 0, 0),
    'east': (1, 0, 0), 'up': (0, 1, 0), 'down': (0, -1, 0),
}

def build_geometry(parts_geo, vox, voxel, tex_w, tex_h, uv_px=12):
    by_bone = {}
    for key, (_d, bi, uv, _p) in vox.items():
        by_bone.setdefault(bi, []).append(key)
    bones = [{'name': 'gun_root', 'pivot': [0, 0, 0]}]
    pivots = {}
    for bi, (name, pos, _uv, _idx) in enumerate(parts_geo):
        mn, mx = bbox(pos)
        centre = [(mn[k] + mx[k]) / 2 for k in range(3)]
        if name in TOP_PIVOT_BONES:
            pivot = [centre[0], mx[1], centre[2]]
        else:
            pivot = centre
        pivots[name] = [round(v, 3) for v in pivot]
        cubes = []
        for key in sorted(by_bone.get(bi, [])):
            own_uv = vox[key][2]
            faces = {}
            for face, (dx, dy, dz) in FACE_DIRS.items():
                nkey = (key[0] + dx, key[1] + dy, key[2] + dz)
                fu, fv = vox[nkey][2] if nkey in vox else own_uv
                u0 = min(max(fu * tex_w - uv_px / 2, 0), tex_w - uv_px)
                v0 = min(max(fv * tex_h - uv_px / 2, 0), tex_h - uv_px)
                faces[face] = {'uv': [round(u0, 2), round(v0, 2)],
                               'uv_size': [uv_px, uv_px]}
            cubes.append({'origin': [round(key[0] * voxel, 3),
                                     round(key[1] * voxel, 3),
                                     round(key[2] * voxel, 3)],
                          'size': [voxel, voxel, voxel],
                          'uv': faces})
        bones.append({'name': name, 'parent': 'gun_root',
                      'pivot': pivots[name], 'cubes': cubes})
    geo = {
        'format_version': '1.12.0',
        'minecraft:geometry': [{
            'description': {
                'identifier': 'geometry.ak74m',
                'texture_width': tex_w, 'texture_height': tex_h,
                'visible_bounds_width': 4, 'visible_bounds_height': 2,
                'visible_bounds_offset': [0, 0, -0.4],
            },
            'bones': bones,
        }],
    }
    return geo, pivots

# ---------------------------------------------------------------- preview
def render_preview(path, vox, voxel, tex_png):
    try:
        from PIL import Image, ImageDraw
        import io
    except ImportError:
        print('[preview] Pillow not installed, skipping (--preview needs: pip install pillow)')
        return
    tex = Image.open(io.BytesIO(tex_png)).convert('RGB')
    tw, th = tex.size
    def colour(uv):
        # preview-only brightening: the diffuse atlas is mostly near-black polymer
        r, g, b = tex.getpixel((min(tw - 1, int(uv[0] * tw)), min(th - 1, int(uv[1] * th))))
        return tuple(min(255, int(255 * (c / 255.0) ** 0.45)) for c in (r, g, b))
    keys = list(vox.keys())
    def draw(items, sx_of, sy_of, cell):
        xs = [sx_of(k) for k in items]; ys = [sy_of(k) for k in items]
        w = (max(xs) - min(xs) + 1) * cell; h = (max(ys) - min(ys) + 1) * cell
        img = Image.new('RGB', (w, h), (210, 208, 204))
        px = img.load()
        for k in items:
            cx, cy = sx_of(k) - min(xs), (max(ys) - sy_of(k))
            col = colour(vox[k][2])
            for dx in range(cell):
                for dy in range(cell):
                    px[cx * cell + dx, cy * cell + dy] = col
        return img
    cell = 9
    side_img = draw(sorted(keys, key=lambda k: k[0]), lambda k: -k[2], lambda k: k[1], cell)
    top_img = draw(sorted(keys, key=lambda k: k[1]), lambda k: -k[2], lambda k: k[0], cell)
    W = max(side_img.width, top_img.width); H = side_img.height + top_img.height + 54
    out = Image.new('RGB', (W, H), (245, 244, 240))
    d = ImageDraw.Draw(out)
    out.paste(side_img, (0, 24)); d.text((8, 6), 'SIDE VIEW (right side, muzzle -> right)', fill=(20, 20, 20))
    y2 = side_img.height + 30
    out.paste(top_img, (0, y2)); d.text((8, y2 - 18), 'TOP VIEW (muzzle -> right)', fill=(20, 20, 20))
    out.save(path)
    print(f'[preview] wrote {path} ({W}x{H})')

# ---------------------------------------------------------------- main
def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument('--input', default='ak-74m.glb')
    ap.add_argument('--voxel-size', type=float, default=0.4,
                    help='cube edge in geo units (16 = 1 block); smaller = finer, more cubes')
    ap.add_argument('--target-length', type=float, default=30.0,
                    help='overall gun length in geo units')
    ap.add_argument('--geo-out', default='src/main/resources/assets/warfare/geo/ak74m.geo.json')
    ap.add_argument('--texture-out', default='src/main/resources/assets/warfare/textures/item/ak74m.png')
    ap.add_argument('--preview', default=None)
    args = ap.parse_args()

    gltf, bin_data = load_glb(args.input)
    raw = world_parts(gltf, bin_data)

    # merge primitives of the same part node, remember part order
    order, merged = [], {}
    for pname, pos, uv, idx in raw:
        bname = bone_name(pname)
        if bname not in merged:
            merged[bname] = ([], [], []); order.append(bname)
            if 'grip' in bname:
                pass
        mpos, muv, midx = merged[bname]
        base = len(mpos); mpos += pos; muv += uv
        midx += [i + base for i in idx]

    all_pts = [p for pos, _u, _i in merged.values() for p in pos]
    mn, mx = bbox(all_pts)
    length = max(mx[k] - mn[k] for k in range(3))
    scale = args.target_length / length
    grip_pts = merged[[b for b in order if 'grip' in b][0]][0]
    gmn, gmx = bbox(grip_pts)
    origin = [(gmn[k] + gmx[k]) / 2 for k in range(3)]  # grip bbox centre -> origin
    def to_geo(p):
        return tuple((p[k] - origin[k]) * scale for k in range(3))

    parts_geo = [(name, [to_geo(p) for p in merged[name][0]], merged[name][1],
                  merged[name][2]) for name in order]
    tris = sum(len(p[3]) // 3 for p in parts_geo)
    print(f'[convert] parts={len(parts_geo)} triangles={tris}')
    print(f'[convert] world length={length:.3f} (axis {"XYZ"[max(range(3), key=lambda k: mx[k]-mn[k])]}), '
          f'scale={scale:.3f} geo-units/unit, target length={args.target_length}')

    vox = voxelize(parts_geo, args.voxel_size)
    png, mime = extract_diffuse(gltf, bin_data)
    assert mime == 'image/png', mime
    tex_w, tex_h = tex_size(png)
    print(f'[convert] texture={tex_w}x{tex_h}, voxels/cubes={len(vox)} (voxel={args.voxel_size})')

    geo, pivots = build_geometry(parts_geo, vox, args.voxel_size, tex_w, tex_h)
    os.makedirs(os.path.dirname(args.geo_out), exist_ok=True)
    with open(args.geo_out, 'w') as f:
        json.dump(geo, f, separators=(',', ':'))
    print(f'[convert] wrote {args.geo_out} ({os.path.getsize(args.geo_out)/1024:.0f} KiB)')
    os.makedirs(os.path.dirname(args.texture_out), exist_ok=True)
    open(args.texture_out, 'wb').write(png)
    print(f'[convert] wrote {args.texture_out} ({len(png)/1024:.0f} KiB)')
    print('[convert] bone pivots (use these names in .animation.json):')
    print('  gun_root [0, 0, 0]')
    for n in order:
        ncubes = len(geo['minecraft:geometry'][0]['bones'][order.index(n) + 1]['cubes'])
        print(f'  {n:22s} pivot={pivots[n]} cubes={ncubes}')
    if args.preview:
        render_preview(args.preview, vox, args.voxel_size, png)

if __name__ == '__main__':
    main()

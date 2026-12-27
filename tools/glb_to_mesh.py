#!/usr/bin/env python3
"""
GLB (Sketchfab AK-74M) -> smooth triangle mesh for GeckoLib 4.8.6 items.

Why not Bedrock `poly_mesh` or cubes?
-------------------------------------
GeckoLib 4.8.6 *parses* `poly_mesh` bones, but BakedModelFactory.Builtin
(loading/object/BakedModelFactory.java) only ever builds `cubes`, and
GeoRenderer only renders cubes - a poly_mesh bone renders nothing.
The previous voxel-cube conversion was a workaround for that.

This converter therefore splits the job in two:
  1. `ak74m.geo.json` keeps the bone hierarchy + pivots (the exact same
     pivots the voxel version used, so existing animations still line up)
     but with NO cubes. GeckoLib uses it purely as the animation skeleton.
  2. `ak74m.mesh` (binary, see format below) carries the real GLB
     triangles per bone. `Ak74mItemRenderer.renderCubesOfBone` is
     overridden to emit these triangles through the pose matrix that
     GeckoLib's `prepMatrixForBone` already applied - so animations
     (bolt, magazine, hands) move the smooth parts exactly like cubes did.

Extra bones vs the voxel version:
  muzzle / muzzle_flash  - locator at the bore tip (muzzle flash quad)
  right_hand / right_arm - right hand on the grip + forearm sleeve
  left_hand / left_arm   - left hand under the handguard + forearm sleeve
Arm/hand triangles are procedural tapered boxes UV-mapped onto the
player skin arm regions (rendered with the local player's skin in
first person), so reload/shoot animations can move the hands.

Coordinate pipeline (identical to glb_to_geckolib.py):
  GLB world (baked node matrices) -> geo units (grip centre = origin,
  muzzle -Z, up +Y, gun right +X, overall length 30 units)
  -> render units fed to VertexConsumer: (-x/16, y/16, z/16), because
  BakedModelFactory mirrors X when building cube vertices. The X mirror
  flips winding, so triangles are emitted (a, c, b) and normals are
  transformed the same way.

Binary mesh format (big-endian, DataInputStream-friendly):
  char[4] 'WGMS', u8 version=1, u16 boneCount
  per bone: u16 nameLen, name bytes (ascii), u8 flags (1 = skin/arm bone),
            u32 triCount, triCount * 3 verts * 8 float32
            (pos xyz, uv, normal xyz)

Usage:
  python3 tools/glb_to_mesh.py [--input ak-74m.glb] [--target-length 30]
"""
import argparse, math, os, struct, sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import glb_to_geckolib as conv

# ------------------------------------------------------------ small vec utils
def sub(a, b):
    return (a[0] - b[0], a[1] - b[1], a[2] - b[2])

def add(a, b):
    return (a[0] + b[0], a[1] + b[1], a[2] + b[2])

def mul(a, s):
    return (a[0] * s, a[1] * s, a[2] * s)

def cross(a, b):
    return (a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])

def norm(a):
    l = math.sqrt(sum(v * v for v in a)) or 1.0
    return (a[0] / l, a[1] / l, a[2] / l)

def tri_normal(a, b, c):
    return norm(cross(sub(b, a), sub(c, a)))

# ------------------------------------------------------------ skin arm UVs (64x64)
# Box regions (x0, y0, x1, y1) in pixels, classic 64x64 skin layout.
RIGHT_ARM = {  # base at (40, 16)
    'top': (40, 16, 44, 20), 'bottom': (44, 16, 48, 20),
    'west': (40, 20, 44, 32), 'north': (44, 20, 48, 32),
    'east': (48, 20, 52, 32), 'south': (52, 20, 56, 32),
}
LEFT_ARM = {  # base at (32, 48)
    'top': (32, 48, 36, 52), 'bottom': (36, 48, 40, 52),
    'west': (32, 52, 36, 64), 'north': (36, 52, 40, 64),
    'east': (40, 52, 44, 64), 'south': (44, 52, 48, 64),
}
SIDES = ['west', 'north', 'east', 'south']

def px(rect):
    x0, y0, x1, y1 = rect
    return (x0 / 64.0, y0 / 64.0, x1 / 64.0, y1 / 64.0)

def hand_strip(rect):
    """Bottom 4px rows of a 12px-tall arm side region = the hand part."""
    x0, y0, x1, y1 = rect
    return (x0 / 64.0, (y1 - 4) / 64.0, x1 / 64.0, y1 / 64.0)

def finger_slice(rect, index, count=4):
    """One finger's slice of a hand strip (bottom 4px rows, like hand_strip).
    rect is in PIXELS."""
    x0, y0, x1, y1 = rect
    w = (x1 - x0) / count
    return ((x0 + index * w + 0.15) / 64.0, (y1 - 4) / 64.0,
            (x0 + (index + 1) * w - 0.15) / 64.0, y1 / 64.0)

def side_rects(arm_layout, hand=False):
    fn = hand_strip if hand else px
    return [fn(arm_layout[s]) for s in SIDES]

def finger_rects(arm_layout, index):
    # finger_slice expects PIXEL rects (it divides by 64 itself); passing
    # px() fractions here double-divided UVs to ~0.01 (skin's transparent
    # corner) and made the fingers invisible.
    return [finger_slice(arm_layout[s], index) for s in SIDES]

# ------------------------------------------------------------ procedural tapered boxes -> triangles
def tapered_box(S, E, w0, w1, h0, h1, rects, cap_rect=None):
    """Tapered box from centre S to centre E (geo units). Returns
    [(p1, p2, p3, uv1, uv2, uv3), ...] in geo space, outward-facing."""
    d = norm(sub(E, S))
    ref = (0, 1, 0) if abs(d[1]) < 0.9 else (1, 0, 0)
    side = norm(cross(ref, d))
    up = cross(d, side)
    def ring(C, w, h):
        return [add(C, add(mul(side, sx * w), mul(up, sy * h)))
                for (sx, sy) in ((1, 1), (1, -1), (-1, -1), (-1, 1))]
    r0, r1 = ring(S, w0, h0), ring(E, w1, h1)
    tris = []
    def push(a, b, c, ua, ub, uc, outward_from, outward_dir):
        n = cross(sub(b, a), sub(c, a))
        cen = ((a[0] + b[0] + c[0]) / 3, (a[1] + b[1] + c[1]) / 3, (a[2] + b[2] + c[2]) / 3)
        refv = outward_dir if outward_dir is not None else sub(cen, outward_from)
        if sum(n[k] * refv[k] for k in range(3)) < 0:
            b, c, ub, uc = c, b, uc, ub
            n = mul(n, -1.0)
        fn = norm(n)  # flat face normal for procedural arm parts
        tris.append((a, b, c, ua, ub, uc, fn, fn, fn))
    for i in range(4):
        j = (i + 1) % 4
        u0, v0, u1, v1 = rects[i]
        push(r0[i], r0[j], r1[j], (u0, v0), (u1, v0), (u1, v1), S, None)
        push(r0[i], r1[j], r1[i], (u0, v0), (u1, v1), (u0, v1), S, None)
    if cap_rect is not None:
        cu0, cv0, cu1, cv1 = cap_rect
        push(r1[0], r1[1], r1[2], (cu0, cv0), (cu1, cv0), (cu1, cv1), None, d)
        push(r1[0], r1[2], r1[3], (cu0, cv0), (cu1, cv1), (cu0, cv1), None, d)
    return tris

# ------------------------------------------------------------ arm geometry (geo units)
RH_PIVOT = (0.0, -0.5, 0.1)     # right hand grip point
LH_PIVOT = (-0.1, 1.15, -9.3)   # left hand under handguard
MUZZLE_PIVOT = (0.0, 3.27, -20.99)

def arm_bone_tris():
    """{bone_name: (flags, [(p,p,p,uv,uv,uv) geo-space tris])}"""
    out = {}
    # right forearm sleeve: wrist -> back/down/right, exits bottom of FP view
    out['right_arm'] = (1, tapered_box(
        (0.5, -1.7, 1.4), (3.4, -8.5, 11.5), 1.35, 1.95, 1.35, 1.95,
        side_rects(RIGHT_ARM), cap_rect=px(RIGHT_ARM['top'])))
    # right hand: palm wrapped on grip + 4 fingers across the front + thumb on the left
    tris = []
    tris += tapered_box((0.45, -1.75, 1.15), (-0.05, -0.25, -0.45), 0.95, 1.05, 0.8, 0.9,
                        side_rects(RIGHT_ARM, hand=True))
    for i, x in enumerate((-0.42, -0.14, 0.14, 0.42)):
        tris += tapered_box((x, -0.1, -1.0), (x * 0.9, -1.6, 0.2), 0.13, 0.11, 0.17, 0.14,
                            finger_rects(RIGHT_ARM, i),
                            cap_rect=finger_slice(RIGHT_ARM['north'], i))
    tris += tapered_box((-0.55, -0.9, 0.55), (-0.78, 0.75, -0.95), 0.3, 0.23, 0.3, 0.23,
                        side_rects(RIGHT_ARM, hand=True))
    out['right_hand'] = (1, tris)
    # left forearm sleeve: wrist -> back/down/left
    out['left_arm'] = (1, tapered_box(
        (-0.5, 0.5, -7.3), (-4.2, -5.5, 5.5), 1.3, 1.85, 1.3, 1.85,
        side_rects(LEFT_ARM), cap_rect=px(LEFT_ARM['top'])))
    # left hand: palm under handguard + fingers curling over the top + thumb on the right
    tris = []
    tris += tapered_box((-0.15, 0.95, -8.0), (-0.1, 1.35, -10.3), 0.95, 1.0, 0.55, 0.6,
                        side_rects(LEFT_ARM, hand=True))
    for i, z in enumerate((-8.7, -9.25, -9.8, -10.35)):
        tris += tapered_box((-0.98, 1.7, z), (0.15, 3.6, z), 0.15, 0.12, 0.15, 0.12,
                            finger_rects(LEFT_ARM, i),
                            cap_rect=finger_slice(LEFT_ARM['north'], i))
    tris += tapered_box((0.55, 1.15, -8.3), (0.75, 2.35, -9.9), 0.3, 0.24, 0.3, 0.24,
                        side_rects(LEFT_ARM, hand=True))
    out['left_hand'] = (1, tris)
    return out

# ------------------------------------------------------------ main conversion
def _mat3_inverse_transpose(m):
    """Inverse-transpose of the upper 3x3 of column-major 4x4 m, as rows."""
    a = [[m[c * 4 + r] for c in range(3)] for r in range(3)]
    det = (a[0][0] * (a[1][1] * a[2][2] - a[1][2] * a[2][1])
         - a[0][1] * (a[1][0] * a[2][2] - a[1][2] * a[2][0])
         + a[0][2] * (a[1][0] * a[2][1] - a[1][1] * a[2][0]))
    if abs(det) < 1e-20:
        return [[1, 0, 0], [0, 1, 0], [0, 0, 1]]
    inv = [[0] * 3 for _ in range(3)]
    inv[0][0] = (a[1][1] * a[2][2] - a[1][2] * a[2][1]) / det
    inv[0][1] = -(a[0][1] * a[2][2] - a[0][2] * a[2][1]) / det
    inv[0][2] = (a[0][1] * a[1][2] - a[0][2] * a[1][1]) / det
    inv[1][0] = -(a[1][0] * a[2][2] - a[1][2] * a[2][0]) / det
    inv[1][1] = (a[0][0] * a[2][2] - a[0][2] * a[2][0]) / det
    inv[1][2] = -(a[0][0] * a[1][2] - a[0][2] * a[1][0]) / det
    inv[2][0] = (a[1][0] * a[2][1] - a[1][1] * a[2][0]) / det
    inv[2][1] = -(a[0][0] * a[2][1] - a[0][1] * a[2][0]) / det
    inv[2][2] = (a[0][0] * a[1][1] - a[0][1] * a[1][0]) / det
    return [[inv[c][r] for c in range(3)] for r in range(3)]

def world_parts_n(gltf, bin_data):
    """Like conv.world_parts but also returns world-space smooth normals.
    [(part_node_name, world_positions, uvs, world_normals_or_None, indices)]"""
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
            m = conv.mat_mul(m, conv.mat_from_node(nodes[idx]))
        return m
    out = []
    for i, n in enumerate(nodes):
        if 'mesh' not in n:
            continue
        m = world_mat(i)
        nm = _mat3_inverse_transpose(m)
        pname = nodes[parent[i]].get('name', 'part') if parent[i] >= 0 else 'part'
        for prim in gltf['meshes'][n['mesh']]['primitives']:
            pos = conv.read_accessor(gltf, bin_data, prim['attributes']['POSITION'])
            uv = (conv.read_accessor(gltf, bin_data, prim['attributes']['TEXCOORD_0'])
                  if 'TEXCOORD_0' in prim['attributes'] else [(0.0, 0.0)] * len(pos))
            if 'NORMAL' in prim['attributes']:
                nrm = conv.read_accessor(gltf, bin_data, prim['attributes']['NORMAL'])
                wn = []
                for v in nrm:
                    nv = tuple(sum(nm[r][c] * v[c] for c in range(3)) for r in range(3))
                    wn.append(norm(nv))
            else:
                wn = [None] * len(pos)
            idx = [v[0] for v in conv.read_accessor(gltf, bin_data, prim['indices'])]
            out.append((pname, [conv.xf(m, p) for p in pos], uv, wn, idx))
    return out

def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument('--input', default='ak-74m.glb')
    ap.add_argument('--target-length', type=float, default=30.0)
    ap.add_argument('--geo-out', default='src/main/resources/assets/warfare/geo/ak74m.geo.json')
    ap.add_argument('--mesh-out', default='src/main/resources/assets/warfare/models/ak74m.mesh')
    ap.add_argument('--texture-out', default='src/main/resources/assets/warfare/textures/item/ak74m.png')
    args = ap.parse_args()

    gltf, bin_data = conv.load_glb(args.input)
    raw = world_parts_n(gltf, bin_data)
    order, merged = [], {}
    for pname, pos, uv, wn, idx in raw:
        bname = conv.bone_name(pname)
        if bname not in merged:
            merged[bname] = ([], [], [], []); order.append(bname)
        mpos, muv, mwn, midx = merged[bname]
        base = len(mpos); mpos += pos; muv += uv; mwn += wn
        midx += [i + base for i in idx]

    all_pts = [p for pos, _u, _n, _i in merged.values() for p in pos]
    mn, mx = conv.bbox(all_pts)
    length = max(mx[k] - mn[k] for k in range(3))
    scale = args.target_length / length
    grip_pts = merged[[b for b in order if 'grip' in b][0]][0]
    gmn, gmx = conv.bbox(grip_pts)
    origin = [(gmn[k] + gmx[k]) / 2 for k in range(3)]
    def to_geo(p):
        return tuple((p[k] - origin[k]) * scale for k in range(3))

    parts_geo = [(name, [to_geo(p) for p in merged[name][0]], merged[name][1],
                  merged[name][3], merged[name][2]) for name in order]

    # pivots: identical strategy to the voxel converter (animations depend on them)
    pivots = {}
    for name, pos, _uv, _idx, _wn in parts_geo:
        pmn, pmx = conv.bbox(pos)
        centre = [(pmn[k] + pmx[k]) / 2 for k in range(3)]
        if name in conv.TOP_PIVOT_BONES:
            centre[1] = pmx[1]
        pivots[name] = [round(v, 3) for v in centre]

    # ---- geo.json: skeleton only (GeckoLib animates these bones; geometry is in .mesh)
    bones = [{'name': 'gun_root', 'pivot': [0, 0, 0]}]
    for name in order:
        bones.append({'name': name, 'parent': 'gun_root', 'pivot': pivots[name]})
    bones.append({'name': 'muzzle', 'parent': 'gun_root',
                  'pivot': [round(v, 3) for v in MUZZLE_PIVOT]})
    bones.append({'name': 'muzzle_flash', 'parent': 'muzzle',
                  'pivot': [round(v, 3) for v in MUZZLE_PIVOT]})
    bones.append({'name': 'right_hand', 'parent': 'gun_root',
                  'pivot': [round(v, 3) for v in RH_PIVOT]})
    bones.append({'name': 'right_arm', 'parent': 'right_hand',
                  'pivot': [round(v, 3) for v in RH_PIVOT]})
    bones.append({'name': 'left_hand', 'parent': 'gun_root',
                  'pivot': [round(v, 3) for v in LH_PIVOT]})
    bones.append({'name': 'left_arm', 'parent': 'left_hand',
                  'pivot': [round(v, 3) for v in LH_PIVOT]})

    png, mime = conv.extract_diffuse(gltf, bin_data)
    assert mime == 'image/png', mime
    tex_w, tex_h = conv.tex_size(png)
    geo = {
        'format_version': '1.12.0',
        'minecraft:geometry': [{
            'description': {
                'identifier': 'geometry.ak74m',
                'texture_width': tex_w, 'texture_height': tex_h,
                'visible_bounds_width': 6, 'visible_bounds_height': 4,
                'visible_bounds_offset': [0, 0, -0.4],
            },
            'bones': bones,
        }],
    }
    os.makedirs(os.path.dirname(args.geo_out), exist_ok=True)
    with open(args.geo_out, 'w') as f:
        json_dump(geo, f)
    os.makedirs(os.path.dirname(args.texture_out), exist_ok=True)
    open(args.texture_out, 'wb').write(png)

    # ---- binary mesh: gun triangles (render coords) + procedural arm triangles
    def to_render(p):
        return (-p[0] / 16.0, p[1] / 16.0, p[2] / 16.0)

    bone_tris = {}   # name -> (flags, [(p1,p2,p3,uv1,uv2,uv3) geo-space, correct winding])
    for name, pos, uv, idx, wn in parts_geo:
        tris = []
        for t in range(0, len(idx), 3):
            ia, ib, ic = idx[t], idx[t + 1], idx[t + 2]
            a, b, c = pos[ia], pos[ib], pos[ic]
            fn = tri_normal(a, b, c)
            na = wn[ia] if wn[ia] is not None else fn
            nb = wn[ib] if wn[ib] is not None else fn
            nc = wn[ic] if wn[ic] is not None else fn
            tris.append((a, b, c, uv[ia], uv[ib], uv[ic], na, nb, nc))
        bone_tris[name] = (0, tris)
    bone_tris.update(arm_bone_tris())
    bone_tris['muzzle'] = (0, [])
    bone_tris['muzzle_flash'] = (0, [])

    names = [b['name'] for b in bones if b['name'] != 'gun_root']
    blob = [struct.pack('>4s', b'WGMS'), struct.pack('>B', 1), struct.pack('>H', len(names))]
    total_tris = 0
    for name in names:
        flags, tris = bone_tris.get(name, (0, []))
        nb = name.encode('ascii')
        blob.append(struct.pack('>H', len(nb)) + nb)
        blob.append(struct.pack('>B', flags))
        blob.append(struct.pack('>I', len(tris)))
        total_tris += len(tris)
        for (a, b, c, ua, ub, uc, na, nb, nc) in tris:
            # X mirror flips winding -> emit (a, c, b), each corner carrying
            # its own (mirrored) smooth normal; flags=1 arm tris were already
            # made outward-facing in geo space by tapered_box().
            for (p, u, nv) in ((a, ua, na), (c, uc, nc), (b, ub, nb)):
                rp = to_render(p)
                nr = (-nv[0], nv[1], nv[2])
                blob.append(struct.pack('>8f', rp[0], rp[1], rp[2], u[0], u[1],
                                        nr[0], nr[1], nr[2]))
    os.makedirs(os.path.dirname(args.mesh_out), exist_ok=True)
    with open(args.mesh_out, 'wb') as f:
        f.write(b''.join(blob))

    print(f'[mesh] wrote {args.geo_out} (bones={len(bones)}, no cubes)')
    print(f'[mesh] wrote {args.mesh_out} ({os.path.getsize(args.mesh_out)/1024:.0f} KiB, '
          f'bones={len(names)}, triangles={total_tris})')
    print(f'[mesh] wrote {args.texture_out} ({len(png)/1024:.0f} KiB, {tex_w}x{tex_h})')
    print(f'[mesh] muzzle pivot {MUZZLE_PIVOT}, right hand {RH_PIVOT}, left hand {LH_PIVOT}')

def json_dump(obj, f):
    import json
    json.dump(obj, f, indent=2)

if __name__ == '__main__':
    main()

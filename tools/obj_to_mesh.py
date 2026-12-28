#!/usr/bin/env python3
"""
OBJ (ak 47out.obj + AK-47_mat0_c.jpg) -> smooth triangle mesh for GeckoLib.

Same output contract as tools/glb_to_mesh.py (which see for the why):
  * <name>.geo.json - cube-less bone skeleton with pivots (animations only)
  * <name>.mesh     - binary per-bone triangles (gun + procedural arms)
  * item texture    - the OBJ's diffuse, converted JPG -> PNG

Differences vs the GLB source:
  * OBJ axes: +X toward the muzzle, +Y up, +Z = gun right side.
    Mapped to geo space as (z, y, -x) - a proper rotation (det +1),
    so winding is preserved before the render-space X mirror.
  * OBJ UVs have bottom-left origin -> v is flipped (1-v) for MC.
  * Named OBJ groups map to bones (magazine/bolt/trigger keep their
    animation bone names; other parts merge into static bones).
  * Origin = pistol-grip bbox centre; overall length scaled to 30.
    Hand pivots are recomputed from the new grip/handguard boxes and
    the GLB-era procedural arm geometry is translated onto them.

Usage:
  python3 tools/obj_to_mesh.py [--input "ak 47out.obj"]
                               [--texture AK-47_mat0_c.jpg]
"""
import argparse, os, struct, sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import glb_to_geckolib as conv
import glb_to_mesh as gm

GROUP_MAP = {
    'magazine_low_0': 'magazine',
    'magazine_catch_low_0': 'magazine_release',
    'bolt_carrier_low_0': 'bolt',
    'trigger_low_0': 'trigger',
    'triggerguard_low_0': 'trigger_guard',
    'triggerguard_screws_low_0': 'trigger_guard',
    'triggerguard_upper_low_0': 'trigger_guard',
    'pistolstock_low_0': 'grip',
    'stock_low_0': 'stock',
    'stock_element_low_0': 'stock',
    'stock_screws_low_0': 'stock',
    'swivel_low_0': 'sling_mount',
    'receiver_low_0': 'receiver_lower',
    'receiver_screws_low_0': 'receiver_lower',
    'upperreceiver_low_0': 'upper_receiver',
    'spring_low_0': 'upper_receiver',
    'handguard_low_0': 'handguard',
    'handguard_upper_low_0': 'handguard_upper',
    'handguardmetal_low_0': 'handguard_upper',
    'sylinder_low_0': 'handguard_upper',
    'polySurface228_0': 'handguard_upper',
    'polySurface229_0': 'handguard_upper',
    'barrel_low_0': 'barrel',
    'barrel_cylinder_low_0': 'barrel',
    'barrel_element_low_0': 'barrel',
    'muzzlebreak_low_0': 'barrel',
    'gas_block_low_0': 'gas_block',
    'gas_cylinder_low_0': 'gas_cylinder',
    'front_sight_low_0': 'front_sight',
    'front_sight_big_cylinder_low_0': 'front_sight',
    'front_sight_cylinder_low_0': 'front_sight',
    'front_sight_needle_low_0': 'front_sight',
    'safetyswitch_low_0': 'fire_selector',
    'safetyswitchscrew_low_0': 'fire_selector',
}

def bone_for(group):
    if group in GROUP_MAP:
        return GROUP_MAP[group]
    if group.startswith('rear_sight') or group.startswith('element_rear_sight'):
        return 'rear_sight'
    name = group.lower()
    for suf in ('_low_0', '_low', '_0'):
        if name.endswith(suf):
            name = name[: -len(suf)]
            break
    return name.replace('-', '_').replace(' ', '_')

def parse_obj(path):
    """(verts, uvs, norms, faces_by_group, group_order).
    Faces are fan-triangulated lists of (vi, ti, ni) corner tuples."""
    verts, uvs, norms = [], [], []
    faces, order = {}, []
    cur = 'default'
    def ensure(g):
        if g not in faces:
            faces[g] = []
            order.append(g)
    with open(path) as f:
        for line in f:
            if line.startswith('v '):
                p = line.split()
                verts.append((float(p[1]), float(p[2]), float(p[3])))
            elif line.startswith('vt '):
                p = line.split()
                uvs.append((float(p[1]), float(p[2])))
            elif line.startswith('vn '):
                p = line.split()
                norms.append((float(p[1]), float(p[2]), float(p[3])))
            elif line.startswith('g '):
                words = line.split()
                cur = words[1] if len(words) > 1 else 'default'
                ensure(cur)
            elif line.startswith('f '):
                toks = []
                for t in line.split()[1:]:
                    parts = t.split('/')
                    vi = int(parts[0]) - 1
                    ti = int(parts[1]) - 1 if len(parts) > 1 and parts[1] else None
                    ni = int(parts[2]) - 1 if len(parts) > 2 and parts[2] else None
                    toks.append((vi, ti, ni))
                ensure(cur)
                for k in range(1, len(toks) - 1):
                    faces[cur].append((toks[0], toks[k], toks[k + 1]))
    return verts, uvs, norms, faces, order

def translate_tris(tris, d):
    return [(gm.add(a, d), gm.add(b, d), gm.add(c, d), ua, ub, uc, na, nb, nc)
            for (a, b, c, ua, ub, uc, na, nb, nc) in tris]

def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument('--input', default='ak 47out.obj')
    ap.add_argument('--texture', default='AK-47_mat0_c.jpg')
    ap.add_argument('--target-length', type=float, default=30.0)
    ap.add_argument('--geo-out', default='src/main/resources/assets/warfare/geo/ak74m.geo.json')
    ap.add_argument('--mesh-out', default='src/main/resources/assets/warfare/models/ak74m.mesh')
    ap.add_argument('--texture-out', default='src/main/resources/assets/warfare/textures/item/ak74m.png')
    args = ap.parse_args()

    verts, uvs, norms, faces, order = parse_obj(args.input)

    # grip anchor (pistol stock group) in OBJ space
    grip_pts = [verts[vi] for g, fl in faces.items() if bone_for(g) == 'grip'
                for tri in fl for (vi, _t, _n) in tri]
    gmn, gmx = conv.bbox(grip_pts)
    grip_c = [(gmn[k] + gmx[k]) / 2 for k in range(3)]

    amn, amx = conv.bbox(verts)
    length = amx[0] - amn[0]           # OBJ X is the length axis
    scale = args.target_length / length

    def to_geo(p):
        # OBJ: +X to muzzle, +Y up, +Z gun right -> geo: -Z muzzle, +Y up, +X right
        return ((p[2]) * scale,
                (p[1] - grip_c[1]) * scale,
                -(p[0] - grip_c[0]) * scale)

    def to_geo_n(n):
        return gm.norm((n[2], n[1], -n[0]))

    # ---- per-bone triangles in geo space
    bone_tris = {}
    bone_order = []
    for g in order:
        bone = bone_for(g)
        tris = bone_tris.setdefault(bone, [])
        if bone not in bone_order:
            bone_order.append(bone)
        for tri in faces[g]:
            corners = []
            for (vi, ti, ni) in tri:
                p = to_geo(verts[vi])
                u = uvs[ti] if ti is not None else (0.0, 0.0)
                uv = (u[0], 1.0 - u[1])    # OBJ v origin is bottom-left
                nv = to_geo_n(norms[ni]) if ni is not None else None
                corners.append((p, uv, nv))
            fn = gm.tri_normal(corners[0][0], corners[1][0], corners[2][0])
            (pa, ua, na), (pb, ub, nb), (pc, uc, nc) = corners
            tris.append((pa, pb, pc, ua, ub, uc,
                         na if na else fn, nb if nb else fn, nc if nc else fn))

    # ---- pivots (same strategy as the GLB converter)
    pivots = {}
    for bone in bone_order:
        pts = [p for tri in bone_tris[bone] for p in tri[:3]]
        pmn, pmx = conv.bbox(pts)
        centre = [(pmn[k] + pmx[k]) / 2 for k in range(3)]
        if bone in conv.TOP_PIVOT_BONES:
            centre[1] = pmx[1]
        pivots[bone] = [round(v, 3) for v in centre]

    # muzzle pivot: front face (min geo Z) of the muzzlebreak group
    mb_pts = [to_geo(verts[vi]) for g, fl in faces.items()
              if g == 'muzzlebreak_low_0' for tri in fl for (vi, _t, _n) in tri]
    mmn, mmx = conv.bbox(mb_pts)
    muzzle_pivot = [0.0, round((mmn[1] + mmx[1]) / 2, 3), round(mmn[2], 3)]

    # hand pivots from the new grip/handguard boxes; translate GLB-era arms
    hg_pts = [p for tri in bone_tris['handguard'] for p in tri[:3]]
    hmn, hmx = conv.bbox(hg_pts)
    rh_pivot = (0.0, -0.5, 0.0)
    lh_pivot = (0.0, round(hmn[1] - 0.5, 3), round((hmn[2] + hmx[2]) / 2, 3))
    arms = gm.arm_bone_tris()
    d_rh = gm.sub(rh_pivot, gm.RH_PIVOT)
    d_lh = gm.sub(lh_pivot, gm.LH_PIVOT)
    arms['right_hand'] = (1, translate_tris(arms['right_hand'][1], d_rh))
    arms['right_arm'] = (1, translate_tris(arms['right_arm'][1], d_rh))
    arms['left_hand'] = (1, translate_tris(arms['left_hand'][1], d_lh))
    arms['left_arm'] = (1, translate_tris(arms['left_arm'][1], d_lh))
    bone_tris.update(arms)
    bone_tris['muzzle'] = (0, [])
    bone_tris['muzzle_flash'] = (0, [])

    # ---- geo.json skeleton
    bones = [{'name': 'gun_root', 'pivot': [0, 0, 0]}]
    for bone in bone_order:
        bones.append({'name': bone, 'parent': 'gun_root', 'pivot': pivots[bone]})
    bones.append({'name': 'muzzle', 'parent': 'gun_root', 'pivot': muzzle_pivot})
    bones.append({'name': 'muzzle_flash', 'parent': 'muzzle', 'pivot': muzzle_pivot})
    bones.append({'name': 'right_hand', 'parent': 'gun_root',
                  'pivot': [round(v, 3) for v in rh_pivot]})
    bones.append({'name': 'right_arm', 'parent': 'right_hand',
                  'pivot': [round(v, 3) for v in rh_pivot]})
    bones.append({'name': 'left_hand', 'parent': 'gun_root',
                  'pivot': [round(v, 3) for v in lh_pivot]})
    bones.append({'name': 'left_arm', 'parent': 'left_hand',
                  'pivot': [round(v, 3) for v in lh_pivot]})

    # ---- texture (JPG -> PNG)
    from PIL import Image
    img = Image.open(args.texture).convert('RGB')
    tex_w, tex_h = img.size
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
        gm.json_dump(geo, f)
    os.makedirs(os.path.dirname(args.texture_out), exist_ok=True)
    img.save(args.texture_out)

    # ---- binary mesh (same format/emission as glb_to_mesh.py)
    def to_render(p):
        return (-p[0] / 16.0, p[1] / 16.0, p[2] / 16.0)

    names = [b['name'] for b in bones if b['name'] != 'gun_root']
    blob = [struct.pack('>4s', b'WGMS'), struct.pack('>B', 1), struct.pack('>H', len(names))]
    total_tris = 0
    for name in names:
        entry = bone_tris.get(name, (0, []))
        flags, tris = entry if isinstance(entry, tuple) else (0, entry)
        nb = name.encode('ascii')
        blob.append(struct.pack('>H', len(nb)) + nb)
        blob.append(struct.pack('>B', flags))
        blob.append(struct.pack('>I', len(tris)))
        total_tris += len(tris)
        for (a, b, c, ua, ub, uc, na, nb2, nc) in tris:
            for (p, u, nv) in ((a, ua, na), (c, uc, nc), (b, ub, nb2)):
                rp = to_render(p)
                nr = (-nv[0], nv[1], nv[2])
                blob.append(struct.pack('>8f', rp[0], rp[1], rp[2], u[0], u[1],
                                        nr[0], nr[1], nr[2]))
    os.makedirs(os.path.dirname(args.mesh_out), exist_ok=True)
    with open(args.mesh_out, 'wb') as f:
        f.write(b''.join(blob))

    # ejection-port hint for the renderer's shell spawner (render space)
    bolt_pts = [p for tri in bone_tris['bolt'] for p in tri[:3]]
    bmn, bmx = conv.bbox(bolt_pts)
    port_geo = (bmx[0] - 0.15, (bmn[1] + bmx[1]) / 2 + 0.2, (bmn[2] + bmx[2]) / 2 + 0.8)
    port_render = (-port_geo[0] / 16.0, port_geo[1] / 16.0, port_geo[2] / 16.0)

    print(f'[obj] wrote {args.geo_out} (bones={len(bones)})')
    print(f'[obj] wrote {args.mesh_out} ({os.path.getsize(args.mesh_out)/1024:.0f} KiB, '
          f'bones={len(names)}, triangles={total_tris})')
    print(f'[obj] wrote {args.texture_out} ({tex_w}x{tex_h})')
    print(f'[obj] muzzle pivot {muzzle_pivot}, right hand {rh_pivot}, left hand {lh_pivot}')
    print(f'[obj] ejection port render pos = ({port_render[0]:.3f}, {port_render[1]:.3f}, {port_render[2]:.3f})')

if __name__ == '__main__':
    main()

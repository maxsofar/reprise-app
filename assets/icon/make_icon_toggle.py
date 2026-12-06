# Reprise icon: a soft 3D toggle with a play button, rendered in Blender (Cycles).
#   /Applications/Blender.app/Contents/MacOS/Blender -b -P make_icon.py -- out.png [transparent]
import bpy, bmesh, math, sys
from mathutils import Vector

argv = sys.argv[sys.argv.index("--") + 1:] if "--" in sys.argv else []
OUT = argv[0] if argv else "/tmp/reprise-icon.png"
TRANSPARENT = len(argv) > 1 and argv[1] == "transparent"

bpy.ops.wm.read_factory_settings(use_empty=True)
scene = bpy.context.scene

def superellipse(half, n=5.0, seg=256):
    pts = []
    for i in range(seg):
        t = 2 * math.pi * i / seg
        c, s = math.cos(t), math.sin(t)
        pts.append((half * math.copysign(abs(c) ** (2 / n), c), half * math.copysign(abs(s) ** (2 / n), s)))
    return pts

def stadium(half_len, half_h, seg=48):
    r = half_h; cx = half_len - r; pts = []
    for i in range(seg + 1):
        a = -math.pi / 2 + math.pi * i / seg
        pts.append((cx + r * math.cos(a), r * math.sin(a)))
    for i in range(seg + 1):
        a = math.pi / 2 + math.pi * i / seg
        pts.append((-cx + r * math.cos(a), r * math.sin(a)))
    return pts

def prism(name, pts, z0, z1, loc=(0, 0)):
    n = len(pts)
    verts = [(x, y, z0) for x, y in pts] + [(x, y, z1) for x, y in pts]
    faces = [list(range(n))[::-1], list(range(n, 2 * n))]
    faces += [[i, (i + 1) % n, n + (i + 1) % n, n + i] for i in range(n)]
    me = bpy.data.meshes.new(name); me.from_pydata(verts, [], faces); me.update()
    ob = bpy.data.objects.new(name, me); ob.location = (loc[0], loc[1], 0)
    scene.collection.objects.link(ob)
    return ob

def bevel(ob, width, seg=8, angle=25, profile=0.5):
    m = ob.modifiers.new("bevel", "BEVEL")
    m.width = width; m.segments = seg; m.limit_method = "ANGLE"
    m.angle_limit = math.radians(angle); m.profile = profile
    return m

def smooth(ob):
    for p in ob.data.polygons: p.use_smooth = True

def material(name, base, rough, bump=0.0, bump_scale=900, coat=0.0, sheen=0.0):
    m = bpy.data.materials.new(name); m.use_nodes = True
    nt = m.node_tree; bsdf = nt.nodes["Principled BSDF"]
    bsdf.inputs["Base Color"].default_value = (*base, 1)
    bsdf.inputs["Roughness"].default_value = rough
    if "Coat Weight" in bsdf.inputs: bsdf.inputs["Coat Weight"].default_value = coat
    if bump:
        tc = nt.nodes.new("ShaderNodeTexCoord")
        noise = nt.nodes.new("ShaderNodeTexNoise")
        noise.inputs["Scale"].default_value = bump_scale; noise.inputs["Detail"].default_value = 3
        noise.inputs["Roughness"].default_value = 0.7
        b = nt.nodes.new("ShaderNodeBump"); b.inputs["Strength"].default_value = bump; b.inputs["Distance"].default_value = 0.0004
        nt.links.new(tc.outputs["Object"], noise.inputs["Vector"])
        nt.links.new(noise.outputs["Fac"], b.inputs["Height"])
        nt.links.new(b.outputs["Normal"], bsdf.inputs["Normal"])
    return m

LAV = (0.80, 0.76, 0.97)
# Background and slab, both with a fine grain.
bg = bpy.data.objects.new("bg", bpy.data.meshes.new("bg"))
bm = bmesh.new(); bmesh.ops.create_grid(bm, x_segments=1, y_segments=1, size=8); bm.to_mesh(bg.data); bm.free()
scene.collection.objects.link(bg); bg.location = (0, 0, -0.02)
bg.data.materials.append(material("bg", (0.80, 0.77, 0.96), 0.9, bump=3.0, bump_scale=1200))

H = 1.0; TOP = 0.26
slab = prism("slab", superellipse(H, 5.0), 0, TOP)
bevel(slab, 0.14, 10, profile=0.6)
slab.data.materials.append(material("slab", (0.82, 0.80, 0.96), 0.75, bump=3.0, bump_scale=1200))

# Track cut into the slab, with a grid floor.
TL, TH = 0.80, 0.335
cutter = prism("cutter", stadium(TL, TH), TOP - 0.10, TOP + 1)
bm_ = slab.modifiers.new("cut", "BOOLEAN"); bm_.operation = "DIFFERENCE"; bm_.object = cutter; bm_.solver = "EXACT"
cutter.hide_render = True; cutter.hide_viewport = True
floor = prism("floor", stadium(TL * 0.998, TH * 0.998), TOP - 0.115, TOP - 0.094)
fm = material("floor", (0.76, 0.72, 0.98), 0.8)
nt = fm.node_tree; bsdf = nt.nodes["Principled BSDF"]
tc = nt.nodes.new("ShaderNodeTexCoord"); brick = nt.nodes.new("ShaderNodeTexBrick")
brick.offset = 0; brick.squash = 1; brick.inputs["Scale"].default_value = 26
brick.inputs["Mortar Size"].default_value = 0.035; brick.inputs["Brick Width"].default_value = 1; brick.inputs["Row Height"].default_value = 1
brick.inputs["Color1"].default_value = (0.74, 0.70, 0.97, 1); brick.inputs["Color2"].default_value = (0.74, 0.70, 0.97, 1)
brick.inputs["Mortar"].default_value = (0.90, 0.88, 1.0, 1)
nt.links.new(tc.outputs["Object"], brick.inputs["Vector"]); nt.links.new(brick.outputs["Color"], bsdf.inputs["Base Color"])
floor.data.materials.append(fm)

# Knob.
KL, KH, KZ = 0.55, 0.37, 0.50
KX = -0.29
knob = prism("knob", stadium(KL, KH), TOP - 0.10, TOP + 0.34, (KX, 0))
bevel(knob, 0.15, 12, profile=0.65)
knob.data.materials.append(material("knob", (0.44, 0.36, 0.82), 0.28, bump=0.1, bump_scale=900, coat=0.6))

# Rounded play triangle: a triangle with each corner rounded by an arc of radius R.
def rounded_triangle(tri, R, arc=10):
    n = len(tri); out = []
    cx = sum(p[0] for p in tri) / n; cy = sum(p[1] for p in tri) / n
    def normal(p, q):
        dx, dy = q[0] - p[0], q[1] - p[1]; l = math.hypot(dx, dy); nx, ny = dy / l, -dx / l
        return (nx, ny) if (nx * (p[0] - cx) + ny * (p[1] - cy)) > 0 else (-nx, -ny)
    norms = [normal(tri[i], tri[(i + 1) % n]) for i in range(n)]
    # inset each corner by R along the bisector so the arcs end tangent to the edges
    for i in range(n):
        n0, n1 = norms[i - 1], norms[i]
        bx, by = n0[0] + n1[0], n0[1] + n1[1]; bl = math.hypot(bx, by); bx, by = bx / bl, by / bl
        k = R / (bx * n0[0] + by * n0[1])
        c = (tri[i][0] - bx * k, tri[i][1] - by * k)
        a0 = math.atan2(n0[1], n0[0]); a1 = math.atan2(n1[1], n1[0])
        while a1 < a0: a1 += 2 * math.pi
        if a1 - a0 > math.pi: a0, a1 = a1, a0 + 2 * math.pi
        for j in range(arc + 1):
            a = a0 + (a1 - a0) * j / arc
            out.append((c[0] + R * math.cos(a), c[1] + R * math.sin(a)))
    return out
hull = rounded_triangle([(-0.17, -0.23), (0.27, 0.0), (-0.17, 0.23)], 0.07)
play = prism("play", hull, TOP + 0.34, TOP + 0.34 + 0.14, (KX + 0.30, 0))
bevel(play, 0.05, 8, profile=0.6)
play.data.materials.append(material("play", (0.97, 0.97, 0.98), 0.4, coat=0.2))

for ob in (slab, floor, knob, play): smooth(ob)

# Light and camera.
sun = bpy.data.lights.new("key", "AREA"); sun.energy = 250; sun.size = 6
so = bpy.data.objects.new("key", sun); so.location = (-3.5, 3.5, 6); scene.collection.objects.link(so)
so.rotation_euler = (Vector((0, 0, 0)) - so.location).to_track_quat("-Z", "Y").to_euler()
fill = bpy.data.lights.new("fill", "AREA"); fill.energy = 80; fill.size = 8
fo = bpy.data.objects.new("fill", fill); fo.location = (4, -3, 5); scene.collection.objects.link(fo)
fo.rotation_euler = (Vector((0, 0, 0)) - fo.location).to_track_quat("-Z", "Y").to_euler()
world = bpy.data.worlds.new("w"); world.use_nodes = True; scene.world = world
world.node_tree.nodes["Background"].inputs["Color"].default_value = (0.85, 0.82, 1.0, 1)
world.node_tree.nodes["Background"].inputs["Strength"].default_value = 0.7

cam = bpy.data.cameras.new("cam"); cam.type = "ORTHO"; cam.ortho_scale = 3.0
co = bpy.data.objects.new("cam", cam); co.location = (0, 0, 10); scene.collection.objects.link(co); scene.camera = co

scene.render.engine = "CYCLES"; scene.cycles.samples = 128; scene.cycles.use_denoising = True
scene.cycles.device = "CPU"
scene.render.resolution_x = scene.render.resolution_y = 1024
scene.view_settings.view_transform = "Standard"
scene.render.film_transparent = TRANSPARENT
if TRANSPARENT: bg.hide_render = True
scene.render.filepath = OUT; scene.render.image_settings.file_format = "PNG"
bpy.ops.render.render(write_still=True)
print("wrote", OUT)

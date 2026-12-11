const PRESETS = {
  hello: `def Point = record (x: int, y: int) (
    def norm2 = fn (): int -> (this.x * this.x + this.y * this.y)
)

def sumTail = fn (n: int, acc: int): int -> (
    if n == 0 then (acc) else (recurse(n - 1, acc + n))
)

def p = Point(3, 4)
def tag = match p
    case is Point(3, def y) then ("x=3, y=" + y)
    else ("other")

println("Point:", p, "norm2=", p.norm2(), "match=", tag)
println("sumTail(100) =", sumTail(100, 0))
p.norm2() + sumTail(10, 0)`,
  bitwise: `def makeAdder = fn (base: int): fn (int): int -> (
    fn (x: int): int -> (base + x)
)
def add10 = makeAdder(10)
def mask = ((240 & 60) | 5) ^ 1
println("add10(32) =", add10(32), "mask =", mask, "shifted =", mask << 2)
add10(mask)`,
  exceptions: `var log = list()
try (
    log.add("try")
    throw exception("handled in Wasm!")
) catch e: exception then (
    log.add("catch:" + e.getMessage())
) finally (
    log.add("finally")
)
println(log)
log.size()`,
};

// BEGIN GUEST_SOURCES
// Generated from guest/*.ba by BabbleBabbleWasmTestCase (-Dbabblebabble.updatePlayground=true): do not edit.
const GUEST_SOURCES = {
  'cornell_box.ba': `;; Cornell box: an area light the camera samples directly, and two rotated boxes.

def rt = import("raytracer.ba")
def Vec3 = rt.Vec3

def red = rt.CosineLambertian(Vec3(0.65, 0.05, 0.05))
def white = rt.CosineLambertian(Vec3(0.73, 0.73, 0.73))
def green = rt.CosineLambertian(Vec3(0.12, 0.45, 0.15))

def o = Vec3(0.0, 0.0, 0.0)
def x = Vec3(555.0, 0.0, 0.0)
def y = Vec3(0.0, 555.0, 0.0)
def z = Vec3(0.0, 0.0, 555.0)

def world = list of rt.Hittable ()
world.add(rt.Quad(x, y, z, green))
world.add(rt.Quad(o, y, z, red))
world.add(rt.Quad(o, x, z, white))
world.add(rt.Quad(Vec3(555.0, 555.0, 555.0), x * -1.0, z * -1.0, white))
world.add(rt.Quad(z, x, y, white))
world.add(
    rt.QuadLight(
        Vec3(343.0, 554.0, 332.0),
        Vec3(-130.0, 0.0, 0.0),
        Vec3(0.0, 0.0, -105.0),
        Vec3(15.0, 15.0, 15.0)
    )
)

def box = fn io (size: Vec3, angle: double, at: Vec3): rt.Hittable -> (
    rt.Translate(rt.RotateY(rt.Box(o, size, white), angle), at)
)
world.add(box(Vec3(165.0, 330.0, 165.0), 15.0, Vec3(265.0, 0.0, 295.0)))
world.add(box(Vec3(165.0, 165.0, 165.0), -18.0, Vec3(130.0, 0.0, 65.0)))

rt.render(
    world,
    rt.Camera(
        lookFrom: Vec3(278.0, 278.0, -800.0),
        lookAt: Vec3(278.0, 278.0, 0.0),
        vfov: 40.0,
        focusDist: 800.0
    ),
    background: rt.SolidBackground(o),
    width: 200,
    aspectRatio: 1.0,
    samples: 24
)
`,
  'raytracer.ba': `;;(
    Scene-description API of the playground's raytracer demo (BIP035-I5), served to
    \`import("raytracer")\`.

    babblebabble interprets this module, but the ray tracer itself is the pure-Babble core
    compiled separately to raytracer.wasm (\`examples/raytracer/raytracer_link.ba\`): every
    constructor below hands plain numbers to a \`wasm.raytracer.*\` export, which builds the
    material, shape or distance field and returns its handle, and \`render\` traces the world inside
    raytracer.wasm and streams its pixels to the playground's canvas.
;;)

axiom wasm.raytracer.clearWorld: fn io (): int
axiom wasm.raytracer.lambertian: fn io (r: double, g: double, b: double): int
axiom wasm.raytracer.cosineLambertian: fn io (r: double, g: double, b: double): int
axiom wasm.raytracer.metal: fn io (r: double, g: double, b: double, fuzz: double): int
axiom wasm.raytracer.dielectric: fn io (refractionIndex: double): int
axiom wasm.raytracer.emissive: fn io (r: double, g: double, b: double): int
axiom wasm.raytracer.toon: fn io (
    r: double,
    g: double,
    b: double,
    sr: double,
    sg: double,
    sb: double,
    lx: double,
    ly: double,
    lz: double
): int
axiom wasm.raytracer.sphere: fn io (x: double, y: double, z: double, radius: double, mat: int): int
axiom wasm.raytracer.quad: fn io (
    qx: double,
    qy: double,
    qz: double,
    ux: double,
    uy: double,
    uz: double,
    vx: double,
    vy: double,
    vz: double,
    mat: int
): int
axiom wasm.raytracer.quadLight: fn io (
    qx: double,
    qy: double,
    qz: double,
    ux: double,
    uy: double,
    uz: double,
    vx: double,
    vy: double,
    vz: double,
    r: double,
    g: double,
    b: double
): int
axiom wasm.raytracer.box: fn io (
    ax: double,
    ay: double,
    az: double,
    bx: double,
    by: double,
    bz: double,
    mat: int
): int
axiom wasm.raytracer.translate: fn io (shape: int, dx: double, dy: double, dz: double): int
axiom wasm.raytracer.rotateY: fn io (shape: int, angleDeg: double): int
axiom wasm.raytracer.raymarch: fn io (sdf: int, mat: int): int
axiom wasm.raytracer.sdfSphere: fn io (x: double, y: double, z: double, radius: double): int
axiom wasm.raytracer.sdfBox: fn io (hx: double, hy: double, hz: double): int
axiom wasm.raytracer.sdfRoundBox: fn io (hx: double, hy: double, hz: double, radius: double): int
axiom wasm.raytracer.sdfBoxFrame: fn io (hx: double, hy: double, hz: double, thickness: double): int
axiom wasm.raytracer.sdfTorus: fn io (majorRadius: double, minorRadius: double): int
axiom wasm.raytracer.sdfCapsule: fn io (
    ax: double,
    ay: double,
    az: double,
    bx: double,
    by: double,
    bz: double,
    radius: double
): int
axiom wasm.raytracer.sdfCylinder: fn io (radius: double, halfHeight: double): int
axiom wasm.raytracer.sdfOctahedron: fn io (size: double): int
axiom wasm.raytracer.sdfUnion: fn io (a: int, b: int): int
axiom wasm.raytracer.sdfIntersection: fn io (a: int, b: int): int
axiom wasm.raytracer.sdfSubtraction: fn io (base: int, cut: int): int
axiom wasm.raytracer.sdfSmoothUnion: fn io (a: int, b: int, k: double): int
axiom wasm.raytracer.sdfSmoothSubtraction: fn io (base: int, cut: int, k: double): int
axiom wasm.raytracer.sdfSmoothIntersection: fn io (a: int, b: int, k: double): int
axiom wasm.raytracer.sdfRound: fn io (inner: int, radius: double): int
axiom wasm.raytracer.sdfOnion: fn io (inner: int, thickness: double): int
axiom wasm.raytracer.sdfTranslate: fn io (inner: int, dx: double, dy: double, dz: double): int
axiom wasm.raytracer.sdfRotateX: fn io (inner: int, angleDeg: double): int
axiom wasm.raytracer.sdfRotateY: fn io (inner: int, angleDeg: double): int
axiom wasm.raytracer.sdfRotateZ: fn io (inner: int, angleDeg: double): int
axiom wasm.raytracer.sdfScale: fn io (inner: int, factor: double): int
axiom wasm.raytracer.sdfTwist: fn io (inner: int, rate: double): int
axiom wasm.raytracer.add: fn io (shape: int): int
axiom wasm.raytracer.skyBackground: fn io (
    br: double,
    bg: double,
    bb: double,
    tr: double,
    tg: double,
    tb: double
): int
axiom wasm.raytracer.solidBackground: fn io (r: double, g: double, b: double): int
axiom wasm.raytracer.camera: fn io (
    fromX: double,
    fromY: double,
    fromZ: double,
    atX: double,
    atY: double,
    atZ: double,
    fov: double,
    aperture: double,
    focus: double
): int
axiom wasm.raytracer.render: fn io (width: int, aspectRatio: double, samples: int, maxDepth: int, seed: int): int

export def Vec3 = record (x: double, y: double, z: double) (
    def plus = fn (v: Vec3): Vec3 -> (Vec3(this.x + v.x, this.y + v.y, this.z + v.z))
    def minus = fn (v: Vec3): Vec3 -> (Vec3(this.x - v.x, this.y - v.y, this.z - v.z))
    def times = fn (t: double): Vec3 -> (Vec3(this.x * t, this.y * t, this.z * t))
)

;; A material, shape or signed distance field held by raytracer.wasm.
export def Material = record (handle: int) ()
export def Hittable = record (handle: int) ()
export def Sdf = record (handle: int) ()

def checked = fn (what: string, handle: int): int -> (
    if handle < 0 then (
        throw exception("raytracer.wasm rejected " + what)
    )
    handle
)

def material = fn (handle: int): Material -> (Material(checked("a material", handle)))
def shape = fn (handle: int): Hittable -> (Hittable(checked("a shape", handle)))
def sdf = fn (handle: int): Sdf -> (Sdf(checked("a distance field", handle)))

;; --- Materials ---

export def Lambertian = fn io (albedo: Vec3): Material -> (
    material(wasm.raytracer.lambertian(albedo.x, albedo.y, albedo.z))
)

export def CosineLambertian = fn io (albedo: Vec3): Material -> (
    material(wasm.raytracer.cosineLambertian(albedo.x, albedo.y, albedo.z))
)

export def Metal = fn io (albedo: Vec3, fuzz: double = 0.0): Material -> (
    material(wasm.raytracer.metal(albedo.x, albedo.y, albedo.z, fuzz))
)

export def Dielectric = fn io (refractionIndex: double): Material -> (
    material(wasm.raytracer.dielectric(refractionIndex))
)

export def Emissive = fn io (color: Vec3): Material -> (
    material(wasm.raytracer.emissive(color.x, color.y, color.z))
)

export def Toon = fn io (baseColor: Vec3, shadowColor: Vec3, lightDir: Vec3): Material -> (
    def b = baseColor
    def s = shadowColor
    def l = lightDir
    material(wasm.raytracer.toon(b.x, b.y, b.z, s.x, s.y, s.z, l.x, l.y, l.z))
)

;; --- Shapes ---

export def Sphere = fn io (center: Vec3, radius: double, mat: Material): Hittable -> (
    shape(wasm.raytracer.sphere(center.x, center.y, center.z, radius, mat.handle))
)

export def Quad = fn io (q: Vec3, u: Vec3, v: Vec3, mat: Material): Hittable -> (
    shape(wasm.raytracer.quad(q.x, q.y, q.z, u.x, u.y, u.z, v.x, v.y, v.z, mat.handle))
)

;; A one-sided emissive quad that the camera also samples directly as an area light.
export def QuadLight = fn io (q: Vec3, u: Vec3, v: Vec3, emission: Vec3): Hittable -> (
    def e = emission
    shape(wasm.raytracer.quadLight(q.x, q.y, q.z, u.x, u.y, u.z, v.x, v.y, v.z, e.x, e.y, e.z))
)

export def Box = fn io (a: Vec3, b: Vec3, mat: Material): Hittable -> (
    shape(wasm.raytracer.box(a.x, a.y, a.z, b.x, b.y, b.z, mat.handle))
)

export def Translate = fn io (target: Hittable, offset: Vec3): Hittable -> (
    shape(wasm.raytracer.translate(target.handle, offset.x, offset.y, offset.z))
)

export def RotateY = fn io (target: Hittable, angleDeg: double): Hittable -> (
    shape(wasm.raytracer.rotateY(target.handle, angleDeg))
)

;; Renders a signed distance field by sphere tracing.
export def RaymarchedSdf = fn io (field: Sdf, mat: Material): Hittable -> (
    shape(wasm.raytracer.raymarch(field.handle, mat.handle))
)

;; --- Signed distance fields ---

export def SdfSphere = fn io (center: Vec3, radius: double): Sdf -> (
    sdf(wasm.raytracer.sdfSphere(center.x, center.y, center.z, radius))
)

export def SdfBox = fn io (halfExtents: Vec3): Sdf -> (
    sdf(wasm.raytracer.sdfBox(halfExtents.x, halfExtents.y, halfExtents.z))
)

export def SdfRoundBox = fn io (halfExtents: Vec3, radius: double): Sdf -> (
    def h = halfExtents
    sdf(wasm.raytracer.sdfRoundBox(h.x, h.y, h.z, radius))
)

export def SdfBoxFrame = fn io (halfExtents: Vec3, thickness: double): Sdf -> (
    def h = halfExtents
    sdf(wasm.raytracer.sdfBoxFrame(h.x, h.y, h.z, thickness))
)

export def SdfTorus = fn io (majorRadius: double, minorRadius: double): Sdf -> (
    sdf(wasm.raytracer.sdfTorus(majorRadius, minorRadius))
)

export def SdfCapsule = fn io (a: Vec3, b: Vec3, radius: double): Sdf -> (
    sdf(wasm.raytracer.sdfCapsule(a.x, a.y, a.z, b.x, b.y, b.z, radius))
)

export def SdfCylinder = fn io (radius: double, halfHeight: double): Sdf -> (
    sdf(wasm.raytracer.sdfCylinder(radius, halfHeight))
)

export def SdfOctahedron = fn io (size: double): Sdf -> (
    sdf(wasm.raytracer.sdfOctahedron(size))
)

export def SdfUnion = fn io (a: Sdf, b: Sdf): Sdf -> (
    sdf(wasm.raytracer.sdfUnion(a.handle, b.handle))
)

export def SdfIntersection = fn io (a: Sdf, b: Sdf): Sdf -> (
    sdf(wasm.raytracer.sdfIntersection(a.handle, b.handle))
)

export def SdfSubtraction = fn io (base: Sdf, cut: Sdf): Sdf -> (
    sdf(wasm.raytracer.sdfSubtraction(base.handle, cut.handle))
)

export def SdfSmoothUnion = fn io (a: Sdf, b: Sdf, k: double): Sdf -> (
    sdf(wasm.raytracer.sdfSmoothUnion(a.handle, b.handle, k))
)

export def SdfSmoothSubtraction = fn io (base: Sdf, cut: Sdf, k: double): Sdf -> (
    sdf(wasm.raytracer.sdfSmoothSubtraction(base.handle, cut.handle, k))
)

export def SdfSmoothIntersection = fn io (a: Sdf, b: Sdf, k: double): Sdf -> (
    sdf(wasm.raytracer.sdfSmoothIntersection(a.handle, b.handle, k))
)

export def SdfRound = fn io (inner: Sdf, radius: double): Sdf -> (
    sdf(wasm.raytracer.sdfRound(inner.handle, radius))
)

export def SdfOnion = fn io (inner: Sdf, thickness: double): Sdf -> (
    sdf(wasm.raytracer.sdfOnion(inner.handle, thickness))
)

export def SdfTranslate = fn io (inner: Sdf, offset: Vec3): Sdf -> (
    sdf(wasm.raytracer.sdfTranslate(inner.handle, offset.x, offset.y, offset.z))
)

export def SdfRotateX = fn io (inner: Sdf, angleDeg: double): Sdf -> (
    sdf(wasm.raytracer.sdfRotateX(inner.handle, angleDeg))
)

export def SdfRotateY = fn io (inner: Sdf, angleDeg: double): Sdf -> (
    sdf(wasm.raytracer.sdfRotateY(inner.handle, angleDeg))
)

export def SdfRotateZ = fn io (inner: Sdf, angleDeg: double): Sdf -> (
    sdf(wasm.raytracer.sdfRotateZ(inner.handle, angleDeg))
)

export def SdfScale = fn io (inner: Sdf, factor: double): Sdf -> (
    sdf(wasm.raytracer.sdfScale(inner.handle, factor))
)

export def SdfTwist = fn io (inner: Sdf, rate: double): Sdf -> (
    sdf(wasm.raytracer.sdfTwist(inner.handle, rate))
)

;; --- View and rendering ---

export def Camera = record (
    lookFrom: Vec3 = Vec3(13.0, 2.0, 3.0),
    lookAt: Vec3 = Vec3(0.0, 0.0, 0.0),
    vfov: double = 20.0,
    defocusAngle: double = 0.0,
    focusDist: double = 10.0
) ()

;; Vertical gradient sky, or a uniform backdrop.
export def SkyBackground = record (bottom: Vec3 = Vec3(1.0, 1.0, 1.0), top: Vec3 = Vec3(0.5, 0.7, 1.0)) ()
export def SolidBackground = record (color: Vec3) ()

;; Traces \`world\` in raytracer.wasm, drawing it on the playground's canvas, and returns its size.
export def render = fn io (
    world: list of Hittable,
    camera: Camera = Camera(),
    background: SkyBackground | SolidBackground = SkyBackground(),
    width: int = 320,
    aspectRatio: double = 16.0 / 9.0,
    samples: int = 8,
    maxDepth: int = 10,
    seed: int = 2026
): string -> (
    wasm.raytracer.clearWorld()
    for h in world then (
        checked("a shape", wasm.raytracer.add(h.handle))
    )
    if background is SolidBackground then (
        def c = background.color
        wasm.raytracer.solidBackground(c.x, c.y, c.z)
    ) else (
        def b = background.bottom
        def t = background.top
        wasm.raytracer.skyBackground(b.x, b.y, b.z, t.x, t.y, t.z)
    )
    def from = camera.lookFrom
    def at = camera.lookAt
    wasm.raytracer.camera(from.x, from.y, from.z, at.x, at.y, at.z, camera.vfov, camera.defocusAngle, camera.focusDist)
    def height = checked("the image size", wasm.raytracer.render(width, aspectRatio, samples, maxDepth, seed))
    "" + width + "x" + height
)
`,
  'sdf_sculpture.ba': `;; Signed distance fields: smooth CSG, a twist and a torus, sphere-traced in raytracer.wasm.

def rt = import("raytracer.ba")
def Vec3 = rt.Vec3

;; A rounded cube melting into a sphere, with a tunnel bored through it.
def blob = rt.SdfSmoothUnion(
    rt.SdfRoundBox(Vec3(0.5, 0.5, 0.5), 0.08),
    rt.SdfSphere(Vec3(0.0, 0.85, 0.0), 0.5),
    0.3
)
def tunnel = rt.SdfRotateX(rt.SdfCylinder(0.28, 2.0), 90.0)
def sculpture = rt.SdfSmoothSubtraction(blob, tunnel, 0.06)

def twisted = rt.SdfTwist(rt.SdfBox(Vec3(0.25, 0.9, 0.25)), 1.4)
def pillar = rt.SdfTranslate(twisted, Vec3(1.7, 0.0, -0.4))
def tilted = rt.SdfRotateX(rt.SdfTorus(0.45, 0.13), 70.0)
def ring = rt.SdfTranslate(tilted, Vec3(-1.6, -0.3, 0.3))

def world = list of rt.Hittable ()
world.add(rt.Sphere(Vec3(0.0, -1000.9, 0.0), 1000.0, rt.Lambertian(Vec3(0.3, 0.32, 0.36))))
world.add(rt.RaymarchedSdf(sculpture, rt.Metal(Vec3(0.9, 0.72, 0.4), 0.05)))
world.add(rt.RaymarchedSdf(pillar, rt.Lambertian(Vec3(0.75, 0.2, 0.2))))
world.add(rt.RaymarchedSdf(ring, rt.Dielectric(1.5)))
world.add(rt.Sphere(Vec3(-0.6, -0.6, 1.3), 0.3, rt.Metal(Vec3(0.7, 0.75, 0.8), 0.0)))

rt.render(
    world,
    rt.Camera(lookFrom: Vec3(0.5, 2.2, 6.0), lookAt: Vec3(0.0, 0.1, 0.0), vfov: 34.0),
    width: 320,
    samples: 16
)
`,
  'spheres.ba': `;; Ray Tracing in One Weekend's three spheres. babblebabble interprets this scene, and
;; \`import("raytracer.ba")\` hands every shape to the ray tracer compiled to raytracer.wasm.

def rt = import("raytracer.ba")
def Vec3 = rt.Vec3

def world = list of rt.Hittable ()
world.add(rt.Sphere(Vec3(0.0, -100.5, -1.0), 100.0, rt.Lambertian(Vec3(0.8, 0.8, 0.0))))
world.add(rt.Sphere(Vec3(0.0, 0.0, -1.2), 0.5, rt.Lambertian(Vec3(0.1, 0.2, 0.5))))
world.add(rt.Sphere(Vec3(-1.0, 0.0, -1.0), 0.5, rt.Dielectric(1.5)))
world.add(rt.Sphere(Vec3(-1.0, 0.0, -1.0), 0.4, rt.Dielectric(1.0 / 1.5)))
world.add(rt.Sphere(Vec3(1.0, 0.0, -1.0), 0.5, rt.Metal(Vec3(0.8, 0.6, 0.2), 0.3)))

;; Try another camera, more samples, or a few spheres of your own.
rt.render(
    world,
    rt.Camera(
        lookFrom: Vec3(-2.0, 2.0, 1.0),
        lookAt: Vec3(0.0, 0.0, -1.0),
        vfov: 30.0,
        focusDist: 3.4
    ),
    width: 320,
    samples: 16
)
`,
};
// END GUEST_SOURCES

// Raytracer presets: scene descriptions from guest/, embedded below so a flat copy of the
// playground files (without the guest/ folder) still has them.
const SCENES = {
  spheres: 'spheres.ba',
  sdf_sculpture: 'sdf_sculpture.ba',
  cornell_box: 'cornell_box.ba',
};

// Modules the guest can import (imports run synchronously inside Wasm).
const guestModules = {
  'raytracer.ba': GUEST_SOURCES['raytracer.ba'],
};

const editor = document.getElementById('editor');
const output = document.getElementById('output');
const status = document.getElementById('status');
const runBtn = document.getElementById('runBtn');
const stopBtn = document.getElementById('stopBtn');
const preset = document.getElementById('preset');
const canvas = document.getElementById('canvas');
const ctx = canvas.getContext('2d');

editor.value = PRESETS.hello;
preset.addEventListener('change', () => {
  const name = preset.value;
  resetOrbit();
  editor.value = PRESETS[name] !== undefined ? PRESETS[name] : GUEST_SOURCES[SCENES[name]];
});

let mjsUrl = null;
let wasmBytes = null;
let rtMjsUrl = null;
let rtWasmBytes = null;
let imageData = null;
let worker = null;

// Orbit angles (degrees) applied on top of the scene's camera; dragging the image changes them.
let orbitYaw = 0;
let orbitPitch = 0;
let canOrbit = false; // the last run rendered, so its world can be traced again
let drag = null; // { x, y, yaw, pitch } while dragging
let orbitBusy = false; // an orbit render is running in the worker
let orbitPending = false; // a full-quality render is owed once the previews stop
let sentAngles = ''; // the angles of the last orbit request

function resetOrbit() {
  orbitYaw = 0;
  orbitPitch = 0;
}
let runSeq = 0;
let activeRunId = 0;

function ensureWorker() {
  if (worker) return worker;
  worker = new Worker('./playground-worker.js', { type: 'module' });
  worker.addEventListener('message', (event) => {
    const { id, type } = event.data;
    if (id !== activeRunId) return;
    if (type === 'begin') {
      const { width, height } = event.data;
      if (canvas.width !== width || canvas.height !== height || !imageData) {
        canvas.width = width;
        canvas.height = height;
        canvas.style.width = Math.min(width * 2, 860) + 'px';
        imageData = ctx.createImageData(width, height);
      }
      canvas.hidden = false;
      if (!orbitBusy) {
        status.textContent = 'Rendering ' + width + 'x' + height + ' in raytracer.wasm...';
      }
      return;
    }
    if (type === 'rows') {
      const { y0, rows } = event.data;
      if (!imageData) return;
      imageData.data.set(rows, y0 * imageData.width * 4);
      const rowCount = rows.length / (imageData.width * 4);
      ctx.putImageData(imageData, 0, 0, 0, y0, imageData.width, rowCount);
      return;
    }
    const { stdout, result, error, ms } = event.data;
    activeRunId = 0;
    stopBtn.disabled = true;
    runBtn.disabled = false;
    if (orbitBusy) {
      orbitDone(error, ms);
      return;
    }
    canOrbit = !error && !canvas.hidden;

    if (stdout) {
      output.appendChild(document.createTextNode(stdout));
    }
    if (error) {
      const div = document.createElement('div');
      div.className = 'error-line';
      div.textContent = 'Error: ' + error;
      output.appendChild(div);
    } else {
      const div = document.createElement('div');
      div.className = 'result-line';
      div.textContent = '=> ' + result;
      output.appendChild(div);
    }
    status.textContent =
      'Ran in ' + ms + ' ms' + (canOrbit ? ' (drag the image to orbit, double-click to reset)' : '');
  });
  worker.addEventListener('error', (event) => {
    const msg = event && event.message ? event.message : 'Worker execution error';
    activeRunId = 0;
    orbitBusy = false;
    canOrbit = false;
    stopBtn.disabled = true;
    runBtn.disabled = false;
    const div = document.createElement('div');
    div.className = 'error-line';
    div.textContent = 'Error: ' + msg;
    output.appendChild(div);
    status.textContent = 'Worker failed';
    worker.terminate();
    worker = null;
  });
  return worker;
}

function stopRun(reason) {
  if (!activeRunId) return;
  activeRunId = 0;
  orbitBusy = false;
  orbitPending = false;
  canOrbit = false;
  if (worker) {
    worker.terminate();
    worker = null;
  }
  stopBtn.disabled = true;
  runBtn.disabled = false;
  if (reason) {
    const div = document.createElement('div');
    div.className = 'error-line';
    div.textContent = reason;
    output.appendChild(div);
    status.textContent = 'Stopped';
  }
}

// Loads one compiled module: the first candidate whose .wasm and .mjs both exist.
async function loadWasm(candidates) {
  let lastErr = null;
  for (const candidate of candidates) {
    try {
      const resp = await fetch(candidate.wasm);
      if (!resp.ok) {
        lastErr = new Error('HTTP ' + resp.status + ' fetching ' + candidate.wasm);
        continue;
      }
      const mjsResp = await fetch(candidate.mjs, { method: 'HEAD' });
      if (!mjsResp.ok) {
        lastErr = new Error('HTTP ' + mjsResp.status + ' fetching ' + candidate.mjs);
        continue;
      }
      return {
        mjsUrl: new URL(candidate.mjs, window.location.href).href,
        bytes: new Uint8Array(await resp.arrayBuffer()),
      };
    } catch (err) {
      lastErr = err;
    }
  }
  throw lastErr;
}

// raytracer.wasm is optional: without it only the raytracer demos fail.
async function loadRaytracer() {
  try {
    const rt = await loadWasm([
      { mjs: './raytracer.mjs', wasm: './raytracer.wasm' },
      { mjs: './target/raytracer.mjs', wasm: './target/raytracer.wasm' },
    ]);
    rtMjsUrl = rt.mjsUrl;
    rtWasmBytes = rt.bytes;
  } catch (err) {
    console.warn('raytracer.wasm not loaded:', err);
  }
}

async function init() {
  const candidates = [
    { mjs: './babblebabble.mjs', wasm: './babblebabble.wasm' },
    {
      mjs: './target/babblebabble-playground.mjs',
      wasm: './target/babblebabble-playground.wasm',
    },
  ];
  try {
    const bb = await loadWasm(candidates);
    await loadRaytracer();
    mjsUrl = bb.mjsUrl;
    wasmBytes = bb.bytes;
    status.textContent =
      'Ready (' +
      Math.round(wasmBytes.byteLength / 1024) +
      ' KB Wasm 3.0' +
      (rtWasmBytes ? ' + ' + Math.round(rtWasmBytes.byteLength / 1024) + ' KB raytracer.wasm' : '') +
      ')';
    runBtn.disabled = false;
  } catch (err) {
    status.textContent = 'Build the Wasm playground first (see footer / README.md)';
    output.textContent = String(err);
  }
}

function runCode() {
  if (!mjsUrl || !wasmBytes) return;
  if (activeRunId) {
    stopRun(null);
  }
  output.textContent = '';
  canvas.hidden = true;
  imageData = null;
  canOrbit = false;
  orbitPending = false;
  runBtn.disabled = true;
  stopBtn.disabled = false;
  status.textContent = 'Running...';

  const id = ++runSeq;
  activeRunId = id;
  ensureWorker().postMessage({
    id,
    mjsUrl,
    wasmBytes,
    rtMjsUrl,
    rtWasmBytes,
    modules: guestModules,
    source: editor.value,
    yaw: orbitYaw,
    pitch: orbitPitch,
  });
}

// Asks the worker to trace the last world again from the current orbit angles: one sample per
// pixel while dragging, the scene's own count once the drag ends.
function requestOrbit(preview) {
  if (!canOrbit || !worker) return;
  if (orbitBusy) {
    orbitPending = true;
    return;
  }
  orbitBusy = true;
  if (!preview) orbitPending = false;
  sentAngles = orbitYaw + ',' + orbitPitch;
  const id = ++runSeq;
  activeRunId = id;
  stopBtn.disabled = false;
  status.textContent = preview ? 'Orbiting (preview)...' : 'Rendering in raytracer.wasm...';
  worker.postMessage({ type: 'orbit', id, yaw: orbitYaw, pitch: orbitPitch, samples: preview ? 1 : 0 });
}

function orbitDone(error, ms) {
  orbitBusy = false;
  if (error) {
    canOrbit = false;
    const div = document.createElement('div');
    div.className = 'error-line';
    div.textContent = 'Error: ' + error;
    output.appendChild(div);
    status.textContent = 'Orbit failed';
    return;
  }
  if (drag) {
    // Still dragging: preview the newest angles if they moved; the full render waits for release.
    orbitPending = true;
    if (sentAngles !== orbitYaw + ',' + orbitPitch) requestOrbit(true);
    else status.textContent = 'Orbiting (preview)';
  } else if (orbitPending) {
    orbitPending = false;
    requestOrbit(false);
  } else {
    status.textContent =
      'Rendered in ' + ms + ' ms (yaw ' + Math.round(orbitYaw) + '°, pitch ' + Math.round(orbitPitch) + '°)';
  }
}

canvas.addEventListener('pointerdown', (e) => {
  if (!canOrbit) return;
  drag = { x: e.clientX, y: e.clientY, yaw: orbitYaw, pitch: orbitPitch };
  canvas.setPointerCapture(e.pointerId);
  canvas.classList.add('dragging');
});
canvas.addEventListener('pointermove', (e) => {
  if (!drag) return;
  orbitYaw = drag.yaw - (e.clientX - drag.x) * 0.5;
  orbitPitch = Math.max(-80, Math.min(80, drag.pitch + (e.clientY - drag.y) * 0.4));
  orbitPending = true;
  requestOrbit(true);
});
const endDrag = () => {
  if (!drag) return;
  drag = null;
  canvas.classList.remove('dragging');
  if (orbitPending) {
    requestOrbit(false);
  }
};
canvas.addEventListener('pointerup', endDrag);
canvas.addEventListener('pointercancel', endDrag);
canvas.addEventListener('dblclick', () => {
  if (!canOrbit || (orbitYaw === 0 && orbitPitch === 0)) return;
  resetOrbit();
  requestOrbit(false);
});

runBtn.addEventListener('click', runCode);
stopBtn.addEventListener('click', () => stopRun('Execution stopped by user.'));
editor.addEventListener('keydown', (e) => {
  if ((e.ctrlKey || e.metaKey) && e.key === 'Enter') {
    e.preventDefault();
    runCode();
  }
});

init();

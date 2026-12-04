// Render a real-car GLB (e.g. 2015 Hyundai Sonata) through the same studio as premium.js.
// Exposes the same window.* render API so render_glb.py can drive it headless.
// The GLB itself is never committed (licence); drop it in as model.glb (see .gitignore).
import * as THREE from 'three';
import { GLTFLoader } from 'three/addons/loaders/GLTFLoader.js';
import { DRACOLoader } from 'three/addons/loaders/DRACOLoader.js';
import { MeshoptDecoder } from 'three/addons/libs/meshopt_decoder.module.js';

window.ready = false;

const MODEL_URL = './model.glb';
const TARGET_L = 4.855;        // Sonata LF length in metres; the model is scaled to this

// ---------------------------------------------------------------- studio (same look as premium.js)
function canvasTex(w, h, draw) {
  const c = document.createElement('canvas'); c.width = w; c.height = h;
  const g = c.getContext('2d');
  g.fillStyle = '#000'; g.fillRect(0, 0, w, h);
  g.fillStyle = '#fff'; g.strokeStyle = '#fff'; g.lineJoin = 'round'; g.lineCap = 'round';
  draw(g, w, h);
  const t = new THREE.CanvasTexture(c); t.anisotropy = 8; return t;
}

function studioEnv(renderer) {
  const scene = new THREE.Scene();
  const geo = new THREE.SphereGeometry(40, 64, 32);
  const col = [], p = geo.attributes.position;
  const sky = new THREE.Color(0.32, 0.34, 0.38), hor = new THREE.Color(0.17, 0.18, 0.20), gnd = new THREE.Color(0.02, 0.022, 0.026);
  for (let i = 0; i < p.count; i++) {
    const y = p.getY(i) / 40;
    const c = y > 0 ? hor.clone().lerp(sky, Math.pow(y, 0.6)) : hor.clone().lerp(gnd, Math.min(1, -y * 6));
    col.push(c.r, c.g, c.b);
  }
  geo.setAttribute('color', new THREE.Float32BufferAttribute(col, 3));
  scene.add(new THREE.Mesh(geo, new THREE.MeshBasicMaterial({ vertexColors: true, side: THREE.BackSide })));
  const box = (w, h, pos, rot, k) => {
    const m = new THREE.Mesh(new THREE.PlaneGeometry(w, h), new THREE.MeshBasicMaterial({ color: new THREE.Color(k, k, k), side: THREE.DoubleSide }));
    m.position.set(...pos); m.rotation.set(...rot); scene.add(m);
  };
  box(14, 30, [2.5, 16, 0], [-Math.PI / 2, 0, 0], 3.2);
  box(70, 1.4, [0, 2.2, 18], [0, 0, 0], 6);
  box(70, 1.4, [0, 2.2, -18], [0, 0, 0], 6);
  box(70, 4, [0, 7.5, 17], [0, 0, 0], 1.6);
  box(70, 4, [0, 7.5, -17], [0, 0, 0], 1.6);
  box(1.4, 40, [22, 3, 0], [0, Math.PI / 2, 0], 4);
  box(1.4, 40, [-20, 3, 0], [0, Math.PI / 2, 0], 3);
  const pm = new THREE.PMREMGenerator(renderer);
  return pm.fromScene(scene, 0.02).texture;
}

const renderer = new THREE.WebGLRenderer({ antialias: true, alpha: true, preserveDrawingBuffer: true });
renderer.setPixelRatio(1);
renderer.toneMapping = THREE.ACESFilmicToneMapping;
renderer.toneMappingExposure = 1.05;
renderer.outputColorSpace = THREE.SRGBColorSpace;
renderer.setClearColor(0x000000, 0);
document.body.appendChild(renderer.domElement);
const env = studioEnv(renderer);

function scene() {
  const s = new THREE.Scene(); s.environment = env;
  const key = new THREE.DirectionalLight(0xffffff, 1.1); key.position.set(2, 8, 4); s.add(key);
  s.add(new THREE.AmbientLight(0xffffff, 0.12));
  return s;
}
function shot(s, cam, w, h) {
  s.traverse(o => { if (o.isMesh) [].concat(o.material).forEach(m => { if (m.isMeshStandardMaterial && !m.envMap) { m.envMap = env; m.needsUpdate = true; } }); });
  renderer.setSize(w, h, false); renderer.render(s, cam); return renderer.domElement.toDataURL('image/png');
}
function shadowPlane(L) {
  const tex = canvasTex(512, 256, (g, w, h) => {
    g.fillStyle = '#000'; g.fillRect(0, 0, w, h);
    g.filter = 'blur(18px)'; g.fillStyle = '#fff'; g.beginPath(); g.roundRect(w * 0.08, h * 0.2, w * 0.84, h * 0.6, h * 0.25); g.fill();
    g.filter = 'blur(6px)'; g.beginPath(); g.roundRect(w * 0.12, h * 0.3, w * 0.76, h * 0.4, h * 0.2); g.fill();
  });
  const m = new THREE.Mesh(new THREE.PlaneGeometry(L * 1.18, 2.3), new THREE.MeshBasicMaterial({ color: 0x000000, alphaMap: tex, transparent: true, opacity: 0.85, depthWrite: false }));
  m.rotation.x = -Math.PI / 2; m.position.set(L / 2, 0.002, 0);
  return m;
}

// ---------------------------------------------------------------- load + normalise
const draco = new DRACOLoader().setDecoderPath('./node_modules/three/examples/jsm/libs/draco/gltf/');
const loader = new GLTFLoader().setDRACOLoader(draco).setMeshoptDecoder(MeshoptDecoder);
const gltf = await loader.loadAsync(MODEL_URL);
const src = gltf.scene;
src.updateMatrixWorld(true);

// longest horizontal axis becomes +x (rear..front), ground sits on y=0, car centred on z=0
let b = new THREE.Box3().setFromObject(src);
let size = b.getSize(new THREE.Vector3());
if (size.z > size.x) src.rotateY(Math.PI / 2);   // z-long model -> x-long
src.updateMatrixWorld(true);
b = new THREE.Box3().setFromObject(src); size = b.getSize(new THREE.Vector3());
const s0 = TARGET_L / size.x;
src.scale.setScalar(s0);
const FLIP = false;   // model nose faces -x (check visually per model); true turns it to face +x
if (FLIP) src.rotateY(Math.PI);
src.updateMatrixWorld(true);
b = new THREE.Box3().setFromObject(src);
const c = b.getCenter(new THREE.Vector3());
src.position.x -= b.min.x; src.position.y -= b.min.y; src.position.z -= c.z;
src.updateMatrixWorld(true);

const L = TARGET_L, H = new THREE.Box3().setFromObject(src).getSize(new THREE.Vector3()).y;

// ---------------------------------------------------------------- wheels + paint
function wheelNodes() {
  const all = [];
  src.traverse(o => { if (/wheel/i.test(o.name) && !/steer/i.test(o.name)) all.push(o); });
  // keep only outermost candidates that carry geometry below them (drop nested duplicates like tyre children)
  const outer = all.filter(o => !all.some(p => p !== o && isDesc(o, p)))
                   .filter(o => { let m = false; o.traverse(k => { if (k.isMesh) m = true; }); return m; });
  // drop outliers by size (steering wheels, props): keep nodes within 15% of the median radius
  const rs = outer.map(w => { const s = new THREE.Box3().setFromObject(w).getSize(new THREE.Vector3()); return Math.max(s.x, s.y) / 2; }).sort((a, b) => a - b);
  const med = rs.length ? rs[Math.floor(rs.length / 2)] : 0;
  return outer.filter((w, i) => { const s = new THREE.Box3().setFromObject(w).getSize(new THREE.Vector3()); const r = Math.max(s.x, s.y) / 2; return med === 0 || Math.abs(r - med) / med < 0.15; });
}
function isDesc(o, p) { for (let q = o.parent; q; q = q.parent) if (q === p) return true; return false; }

// Some models (this Sonata) ship the wheel as separate top-level rim/tire/hubcap groups.
// Cluster those into synthetic assemblies so hide/show and the face-on render treat them as one wheel.
(function buildWheelAssemblies() {
  const partRe = /^(wheel|tire|tyre|hubcap)[_ ]/i;
  const parts = [];
  src.traverse(o => { if (partRe.test(o.name) && !/steer/i.test(o.name)) parts.push(o); });
  const tops = parts.filter(o => !parts.some(p => p !== o && isDesc(o, p)));
  if (tops.length < 3) return;   // already single groups, or nothing to merge
  const clusters = [];
  for (const t of tops) {
    const c = new THREE.Box3().setFromObject(t).getCenter(new THREE.Vector3());
    let cl = clusters.find(k => Math.abs(k.x - c.x) < 0.6 && Math.abs(k.z - c.z) < 0.6);
    if (!cl) { cl = { x: c.x, z: c.z, nodes: [] }; clusters.push(cl); }
    cl.nodes.push(t);
  }
  clusters.forEach((cl, i) => {
    const g = new THREE.Group(); g.name = 'wasm_' + i;
    src.add(g); src.updateMatrixWorld(true);
    cl.nodes.forEach(n => g.attach(n));
  });
  src.updateMatrixWorld(true);
})();

const wheels = (() => {
  const asm = [];
  src.traverse(o => { if (/^wasm_/.test(o.name)) asm.push(o); });
  return asm.length ? asm : wheelNodes();
})();
const wstats = wheels.map(w => {
  const wb = new THREE.Box3().setFromObject(w), wc = wb.getCenter(new THREE.Vector3()), ws = wb.getSize(new THREE.Vector3());
  return { node: w, x: wc.x, z: wc.z, r: Math.max(ws.x, ws.y) / 2, cy: wc.y };
});
const TIRE_R = wstats.length ? wstats.reduce((a, w) => a + w.r, 0) / wstats.length : 0.334;
const rear = wstats.filter(w => w.x < L / 2), front = wstats.filter(w => w.x >= L / 2);
const WR = rear.length ? rear.reduce((a, w) => a + w.x, 0) / rear.length : 0.9;
const WF = front.length ? front.reduce((a, w) => a + w.x, 0) / front.length : 3.7;
const WY = TIRE_R;
const ARCH_R = TIRE_R + 0.028, ARCH_Y = WY;

// dark wells so hidden wheels never expose the car's innards in the side view
function wheelWells() {
  const g = new THREE.Group();
  const halfZ = (() => { const m = bodyMeshes()[0]; const s = m ? new THREE.Box3().setFromObject(m).getSize(new THREE.Vector3()).z : new THREE.Box3().setFromObject(src).getSize(new THREE.Vector3()).z; return s / 2; })();
  const dark = new THREE.MeshStandardMaterial({ color: 0x030304, roughness: 1, side: THREE.DoubleSide });
  for (const cx of [WR, WF]) {
    const well = new THREE.Mesh(new THREE.CylinderGeometry(ARCH_R + 0.012, ARCH_R + 0.012, halfZ * 2, 64, 1, true, 0, Math.PI * 2),
      new THREE.MeshStandardMaterial({ color: 0x040405, roughness: 0.95, side: THREE.BackSide }));
    well.rotation.x = Math.PI / 2; well.position.set(cx, ARCH_Y, 0); g.add(well);
    // one backing disc per side, sized to the arch opening and parked between the chassis
    // hardware and the body skin: covers the opening, stays hidden behind the paint around it
    for (const s of [1, -1]) {
      const wall = new THREE.Mesh(new THREE.CircleGeometry(ARCH_R + 0.02, 64), dark);
      wall.position.set(cx, ARCH_Y, s * (halfZ - 0.06)); g.add(wall);
    }
  }
  return g;
}

function bodyMeshes() {
  // main painted shell: prefer meshes whose MATERIAL is the car paint (glTF mesh names are often generic),
  // then a node named body*/paint*, else the mesh with the most triangles
  const byMat = [];
  src.traverse(o => { if (o.isMesh && [].concat(o.material).some(m => /paint/i.test((m && m.name) || ''))) byMat.push(o); });
  if (byMat.length) return byMat;
  let named = null;
  src.traverse(o => { if (!named && o.isMesh && /body|paint/i.test(o.name)) named = o; });
  if (named) return [named];
  let best = null, bn = 0;
  src.traverse(o => { if (o.isMesh) { const n = o.geometry.index ? o.geometry.index.count : o.geometry.attributes.position.count; if (n > bn) { bn = n; best = o; } } });
  return best ? [best] : [];
}

function setWheelsVisible(v) { wheels.forEach(w => w.visible = v); }

function carGroup(paint, opts) {
  const grp = src.clone(true);
  const paintMat = new THREE.MeshPhysicalMaterial({
    color: new THREE.Color(paint.color), metalness: paint.metal, roughness: paint.rough,
    clearcoat: 1.0, clearcoatRoughness: 0.03, envMapIntensity: paint.env ?? 1.0,
  });
  bodyMeshes().forEach(m => { grp.traverse(o => { if (o.name === m.name && o.isMesh) o.material = paintMat; }); });
  // blank number plates: the app writes the owner's text on top (see plateQuads)
  grp.traverse(o => { if (o.isMesh && o.material && /licenseplate/i.test(o.material.name || '')) o.material = plateMat(); });
  grp.updateMatrixWorld(true);
  if (!opts.wheels) {
    grp.traverse(o => { if (wheels.some(w => w.name === o.name)) o.visible = false; });
    // chassis hardware that pokes past the arches or below the rocker: never part of the side silhouette
    const HIDE = /suspension|strut|brake|swaybar|lowerarm|upperarm|trailingarm|coilover|tierod|halfshaft|subframe|steering|_hub_|exhaust|engine|transmission|intake|radiator|engbay|underbody/i;
    grp.traverse(o => { if (HIDE.test(o.name)) o.visible = false; });
    // hide anything sitting wholly inside a wheel arch (suspension, brakes), whatever it is named
    const R2 = Math.pow(ARCH_R + 0.30, 2), tmp = new THREE.Box3();
    grp.traverse(o => {
      if (!o.isMesh || !o.visible) return;
      tmp.setFromObject(o);
      for (const cx of [WR, WF]) {
        const corners = [];
        for (const x of [tmp.min.x, tmp.max.x]) for (const y of [tmp.min.y, tmp.max.y]) for (const z of [tmp.min.z, tmp.max.z]) corners.push([x, y, z]);
        if (corners.every(([x, y]) => (x - cx) * (x - cx) + (y - ARCH_Y) * (y - ARCH_Y) < R2)) { o.visible = false; break; }
      }
    });
  }
  const out = new THREE.Group(); out.add(grp);
  if (!opts.wheels) out.add(wheelWells());
  return out;
}

let _plateMat = null;
function plateMat() {
  if (_plateMat) return _plateMat;
  const c = document.createElement('canvas'); c.width = 512; c.height = 128;
  const g = c.getContext('2d');
  g.fillStyle = '#f2f3f1'; g.fillRect(0, 0, 512, 128);
  g.strokeStyle = '#4a4d52'; g.lineWidth = 6; g.strokeRect(5, 5, 502, 118);
  const t = new THREE.CanvasTexture(c); t.colorSpace = THREE.SRGBColorSpace; t.anisotropy = 8;
  _plateMat = new THREE.MeshStandardMaterial({ map: t, roughness: 0.55, metalness: 0.0, side: THREE.DoubleSide });
  return _plateMat;
}
// where each plate lands in a picture: 4 corners (TL, TR, BR, BL) in pixels, from the rendered camera
function plateQuads(car, cam, w, h) {
  const out = {};
  car.updateMatrixWorld(true);
  for (const k of ['F', 'R']) {
    const box = new THREE.Box3(); let any = false;
    car.traverse(o => { if (o.isMesh && o.material === _plateMat) {
      let p = o, isK = false; while (p) { if (new RegExp('licenseplate_' + k, 'i').test(p.name || '')) { isK = true; break; } p = p.parent; }
      if (isK) { box.expandByObject(o); any = true; } } });
    if (!any) continue;
    const x = k === 'F' ? box.max.x : box.min.x;
    const pts = [[x, box.max.y, box.min.z], [x, box.max.y, box.max.z], [x, box.min.y, box.max.z], [x, box.min.y, box.min.z]]
      .map(p => { const v = new THREE.Vector3(...p).project(cam); return [(v.x + 1) / 2 * w, (1 - v.y) / 2 * h]; });
    const bytop = [...pts].sort((a, b) => a[1] - b[1]);
    const top = bytop.slice(0, 2).sort((a, b) => a[0] - b[0]), bot = bytop.slice(2).sort((a, b) => a[0] - b[0]);
    out[k] = [top[0], top[1], bot[1], bot[0]].map(p => p.map(v => +v.toFixed(1)));
  }
  return out;
}
window.lastPlates = {};
// ---------------------------------------------------------------- render API (same contract as premium.js)
export const FRAME = { X0: -0.05, X1: L + 0.05, Y0: -0.02, Y1: Math.max(1.50, H + 0.05) };
window.renderSide = (paint, opts = {}) => {
  const s = scene(); s.add(carGroup(paint, { ...opts, wheels: !!opts.wheels }));
  const cam = new THREE.OrthographicCamera(FRAME.X0, FRAME.X1, FRAME.Y1, FRAME.Y0, 0.1, 50);
  cam.position.set(0, 0, 20); cam.lookAt(0, 0, 0);
  const w = opts.width || 1400;
  return shot(s, cam, w, Math.round(w * (FRAME.Y1 - FRAME.Y0) / (FRAME.X1 - FRAME.X0)));
};
window.renderWheel = (size = 512) => {
  const s = scene();
  const fw = (front.find(w => w.z > 0) || front[0] || wstats[0]);
  src.updateMatrixWorld(true);
  const w = fw.node.clone(true);
  w.matrixAutoUpdate = false;
  w.matrix.copy(new THREE.Matrix4().makeTranslation(-fw.x, -fw.cy, -fw.z).multiply(fw.node.matrixWorld));
  if (fw.z < 0) w.matrix.premultiply(new THREE.Matrix4().makeRotationY(Math.PI));   // left side -> face the camera
  s.add(w);
  const r = fw.r + 0.004;
  const cam = new THREE.OrthographicCamera(-r, r, r, -r, 0.1, 50); cam.position.set(0, 0, 20); cam.lookAt(0, 0, 0);
  return shot(s, cam, size, size);
};
window.renderParked = (paint, opts = {}) => {
  const s = scene();
  const car = carGroup(paint, { ...opts, wheels: true });
  if (opts.mirror) car.scale.y = -1;
  else s.add(shadowPlane(L));
  s.add(car);
  const w = opts.width || 1400, h = opts.height || 640;
  const cam = new THREE.PerspectiveCamera(opts.fov || 21, w / h, 0.1, 100);
  const az = (opts.az ?? 38) * Math.PI / 180, el = (opts.el ?? 9) * Math.PI / 180, dist = opts.dist ?? 15.5;
  const tx = L / 2 + 0.15, ty = 0.62;
  cam.position.set(tx + dist * Math.cos(el) * Math.cos(az), ty + dist * Math.sin(el), dist * Math.cos(el) * Math.sin(az));
  cam.lookAt(tx, ty, 0);
  cam.updateMatrixWorld(true); cam.updateProjectionMatrix();
  window.lastPlates = opts.mirror ? {} : plateQuads(car, cam, w, h);
  return shot(s, cam, w, h);
};
window.meta = { L, H, WR, WF, WY, TIRE_R, FRAME, wheels: wstats.length, wheelX: wstats.map(w => [+w.x.toFixed(3), +w.z.toFixed(3), +w.r.toFixed(3)]) };
window.__src = src; window.__THREE = THREE;
window.ready = true;
console.log('glbcar meta', JSON.stringify(window.meta));

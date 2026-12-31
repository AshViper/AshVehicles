// Hit boxes (and, for a new machine, the chase camera) from the vehicle editor's raw pass.
// usage: node dev/tool/import/boxes.js id[:vehicle] ...   rewrites hitbox.boxes in the definition files
const fs = require("fs"), vm = require("vm"), path = require("path");
const root = path.resolve(__dirname, "../../..") + "/";
const res = root + "common/src/main/resources/";
const html = fs.readFileSync(root + "dev/tool/vehicle-editor.html", "utf8");
function proxy() {
  const f = function () {};
  return new Proxy(f, { get(t, k) { if (k === Symbol.iterator) return function* () {};
    if (k === Symbol.toPrimitive) return h => (h === "number" ? 0 : ""); if (typeof k === "symbol") return undefined; return proxy(); },
    set() { return true; }, apply() { return proxy(); }, construct() { return proxy(); } });
}
const byId = { out: { value: "", dataset: {} } };
const doc = new Proxy({}, { get(t, k) { if (k === "getElementById") return id => byId[id] || (byId[id] = proxy());
  if (typeof k === "symbol") return undefined; return proxy(); } });
const ctx = { document: doc, console, setTimeout: () => 0, clearTimeout() {}, requestAnimationFrame: () => 0,
  localStorage: { getItem: () => null, setItem() {} }, navigator: { language: "en" }, location: { search: "" },
  addEventListener() {}, devicePixelRatio: 1, matchMedia: () => ({ matches: false, addEventListener() {} }),
  Image: function () {}, FileReader: function () {}, URL: { createObjectURL: () => "" }, Blob: function () {},
  TextEncoder, TextDecoder, structuredClone, performance, getComputedStyle: () => ({ getPropertyValue: () => "" }) };
ctx.window = ctx; ctx.self = ctx; vm.createContext(ctx);
for (const m of html.matchAll(/<script>([\s\S]*?)<\/script>/g)) { try { vm.runInContext(m[1], ctx); } catch (e) {} }
vm.runInContext("refresh=()=>{};draw=()=>{};say=t=>{};frameAll=()=>{};renderBones=()=>{};", ctx);

for (const arg of process.argv.slice(2)) {
  const [id, kind = "aircraft"] = arg.split(":");
  const file = res + `data/ashvehicles/ashvehicles/${kind}/${id}.json`;
  const def = JSON.parse(fs.readFileSync(file, "utf8"));
  ctx.__def = def;
  ctx.__bb = JSON.parse(fs.readFileSync(res + `assets/ashvehicles/bbmodel/entity/${id}.bbmodel`, "utf8"));
  ctx.__name = id + ".json";
  ctx.__minCube = process.env.MIN_CUBE || 0.6;
  const r = vm.runInContext(`(()=>{
    forgetMachine(); state.scale = __def.model.scale; loadGeo(bbmodelToGeo(__bb).geo); takeJson(__def, __name);
    autoCameras(); const chase = point("chase") && point("chase").pos.slice();
    state.auto.raw = true; state.auto.skip = true; state.auto.minCube = +__minCube;
    const plan = planBoxes();
    const items = state.items.filter(i => i.kind !== "box");
    const made = plan.boxes.map(b => { const nb = newBox(b.name, b.offset.slice(), b.size.slice());
      Object.assign(nb, JSON.parse(JSON.stringify(b)), { id: nb.id, kind: "box" }); return nb; });
    state.items = items.concat(made);
    exportMachine();
    return { chase, covered: plan.covered, ratio: boxToModelRatio(ofKind("box")), text: out().value };
  })()`, ctx);
  const made = JSON.parse(r.text);
  def.hitbox.boxes = made.hitbox.boxes;
  if (r.chase && kind === "aircraft") def.camera.pos = r.chase.map(n => +n.toFixed(2));
  for (let t = 0; ; t++) {   // an IDE or indexer holds these files for a moment
    try { fs.writeFileSync(file, JSON.stringify(def, null, 2) + "\n"); break; }
    catch (e) { if (t > 20) throw e; Atomics.wait(new Int32Array(new SharedArrayBuffer(4)), 0, 0, 500); }
  }
  console.log(id, "boxes", def.hitbox.boxes.length, "ratio", JSON.stringify(r.ratio));
}

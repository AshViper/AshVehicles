// Finish the CH-53G in the vehicle editor: chase camera, raw hit boxes (the rotors and the legs skipped by their
// roles; the door guns are lent the unused door roles while the boxes are made, so they get none).
// usage: node build_def.js <draft.json> <ch_53g.bbmodel> <out.json>
const A = require("../av_8b/harness.js"); const { ctx, vm } = A; const fs = require("fs");
const [draft, model, outPath] = process.argv.slice(2);
ctx.__def = JSON.parse(fs.readFileSync(draft, "utf8"));
ctx.__bb = JSON.parse(fs.readFileSync(model, "utf8"));
ctx.__extra = { nose_gear_door: "gun_left", left_gear_door: "gun_right" };
const r = vm.runInContext(`(()=>{
  forgetMachine(); state.scale = __def.model.scale; loadGeo(bbmodelToGeo(__bb).geo); takeJson(__def, "ch_53g.json");
  Object.assign(state.roles, __extra);
  const eye = point("cockpit").pos.slice();
  autoCameras();
  point("cockpit").pos = eye;
  state.auto.raw = true; state.auto.skip = true; state.auto.minCube = 0.25;
  const plan = planBoxes();
  const items = state.items.filter(i => i.kind !== "box");
  const made = plan.boxes.map(b => { const nb = newBox(b.name, b.offset.slice(), b.size.slice());
    Object.assign(nb, JSON.parse(JSON.stringify(b)), { id: nb.id, kind: "box" }); return nb; });
  state.items = items.concat(made);
  for (const k of Object.keys(__extra)) delete state.roles[k];
  const ratio = boxToModelRatio(ofKind("box"));
  exportMachine();
  return { chase: point("chase").pos, n: plan.boxes.length, covered: plan.covered, ratio, text: out().value };
})()`, ctx);
console.log("chase", r.chase, "boxes", r.n, "covered", r.covered, "ratio", r.ratio);
fs.writeFileSync(outPath, r.text);

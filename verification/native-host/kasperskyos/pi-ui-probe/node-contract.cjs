const assert = require("node:assert/strict");
const fs = require("node:fs");
const vm = require("node:vm");
const context = vm.createContext({});
vm.runInContext(fs.readFileSync(process.argv[2], "utf8"), context);
const a = context.actronPiUiCreate();
const b = context.actronPiUiCreate();
assert.equal(a.phase(), 0);
assert.equal(a.finish(), 0); // invalid before Begin
assert.equal(a.begin(), 1);
assert.equal(a.begin(), 1); // duplicate
assert.equal(a.finish(), 2);
assert.equal(a.finish(), 2);
assert.equal(a.reset(), 0);
assert.equal(a.begin(), 1);
assert.equal(a.reset(), 0); // cancel before completion
assert.equal(a.finish(), 0); // late Finish cannot move Idle
assert.equal(b.phase(), 0); // separate instance
assert.equal(b.begin(), 1);
assert.equal(a.phase(), 0);
console.log("ACTRON KOS PI UI contract: transitions, reset, invalid input and independent sessions passed");

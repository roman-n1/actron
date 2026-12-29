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

// Use real Node timers and monotonic time as a positive control for the same
// Kotlin Store exported to the embedded host. The original decision test above
// remains independent.
const asyncContext = vm.createContext({ setTimeout, clearTimeout, performance });
vm.runInContext(fs.readFileSync(process.argv[2], "utf8"), asyncContext);
const sleep = ms => new Promise(resolve => setTimeout(resolve, ms));
async function until(predicate, timeout = 20000) {
    const deadline = performance.now() + timeout;
    while (!predicate()) {
        if (performance.now() > deadline) throw new Error("Store condition timed out");
        await sleep(5);
    }
}
async function asyncContract() {
    const a = asyncContext.actronPiAsyncCreate(2000);
    const b = asyncContext.actronPiAsyncCreate(15000);
    try {
        assert.equal(a.phase(), 0);
        assert.equal(a.finish(), 0);
        const start = performance.now();
        a.begin();
        assert.equal(b.phase(), 0);
        await until(() => a.phase() === 2 && a.eventCount() === 1 && a.activeEntries() === 0);
        assert(performance.now() - start >= 2000);
        assert.equal(a.startedEntries(), 1);
        b.begin();
        await until(() => b.phase() === 1 && b.activeEntries() === 1);
        b.begin();
        await until(() => b.phase() === 1 && b.activeEntries() === 1);
        assert.equal(b.startedEntries(), 1);
        b.reset();
        await until(() => b.phase() === 0 && b.activeEntries() === 0);
        await sleep(15100);
        assert.equal(b.phase(), 0);
        assert.equal(b.eventCount(), 0);
        b.begin();
        await until(() => b.phase() === 1 && b.activeEntries() === 1);
        assert.equal(b.startedEntries(), 2);
        await until(() => b.close() === 1);
        await sleep(15100);
        assert.equal(b.phase(), 1);
        assert.equal(b.eventCount(), 0);
        assert.equal(b.activeEntries(), 0);
        assert.throws(() => b.begin());
        assert.equal(a.phase(), 2);
        console.log("ACTRON KOS PI async Store: timer, event, reset, close and isolation passed");
    } finally {
        await until(() => a.close() === 1);
        await until(() => b.close() === 1);
    }
}
asyncContract().catch(error => { console.error(error); process.exitCode = 1; });

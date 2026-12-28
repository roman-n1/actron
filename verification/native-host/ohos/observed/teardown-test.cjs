'use strict';

const assert = require('node:assert/strict');
const { once } = require('node:events');
const { Worker } = require('node:worker_threads');
const addon = process.argv[2];
const bridge = require(addon);

(async () => {
    const timeout = setTimeout(() => {
        console.error('Closing the callback environment did not release admission');
        process.exit(1);
    }, 5000);
    try {
        const owner = new Worker(`
            const { parentPort, workerData } = require('node:worker_threads');
            const assert = require('node:assert/strict');
            const bridge = require(workerData);
            assert.equal(bridge.startObserved((value) => {
                if (value === 0) parentPort.postMessage(value);
            }), 0);
        `, { eval: true, workerData: addon });
        assert.deepEqual(await once(owner, 'message'), [0]);
        await owner.terminate();

        const result = [];
        let finish;
        const completion = new Promise((resolve) => { finish = resolve; });
        const callback = (value) => {
            result.push(value);
            if (value === 3 || value === 4) finish();
        };
        // A terminated owner cannot start a second native fixture prematurely.
        // Retry admission only after the previous bounded worker finishes.
        while (bridge.startObserved(callback) === 1) {
            await new Promise((resolve) => setTimeout(resolve, 10));
        }
        await completion;
        assert.deepEqual(result, [0, 1, 2, 3]);
        console.log('Node-API owner environment termination followed by a fresh native run');
    } finally {
        clearTimeout(timeout);
    }
})().catch((error) => { console.error(error); process.exitCode = 1; });

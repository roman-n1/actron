'use strict';

const assert = require('node:assert/strict');
const bridge = require(process.argv[2]);

async function run(expected) {
    const received = [];
    let finish;
    const completion = new Promise((resolve) => { finish = resolve; });
    const first = bridge.startObserved((value) => {
        received.push(value);
        if (value === 3 || value === 4) finish();
    });
    assert.equal(first, 0);
    assert.equal(bridge.startObserved(() => assert.fail('Duplicate callback')), 1);
    const timeout = setTimeout(() => {
        console.error('Observed worker never delivered terminal result', received);
        process.exit(1);
    }, 5000);
    try {
        await completion;
        assert.deepEqual(received, expected);
    } finally {
        clearTimeout(timeout);
    }
}

(async () => {
    assert.throws(() => bridge.startObserved());
    assert.throws(() => bridge.startObserved(42));
    await run([0, 1, 2, 3]);
    await run([0, 1, 2, 3]);
    if (process.argv[3] === 'real') {
        console.log('Node-API observed contract linked to real Kotlin/Native Actron: two verified runs');
    } else {
        await run([0, 4]);
        await run([0, 1, 2, 4]);
        await run([0, 1, 2, 3]);
        console.log('Node-API observed callback contract: order, duplicate start, failures and retry');
    }
})().catch((error) => { console.error(error); process.exitCode = 1; });

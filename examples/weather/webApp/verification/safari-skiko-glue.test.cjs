const assert = require('node:assert/strict');
const crypto = require('node:crypto');
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const vm = require('node:vm');

const source = path.join(__dirname, '../webpack.config.d/safari-skiko-glue.js');

function load(config) {
    const sandbox = vm.createContext({config, require});
    vm.runInContext(fs.readFileSync(source, 'utf8'), sandbox);
    return sandbox;
}

function contract(names) {
    return {count: names.length, fingerprint: crypto.createHash('sha256').update([...names].sort().join('\n')).digest('hex')};
}

function apply(sandbox, original, expected) {
    sandbox.original = original;
    sandbox.expected = expected;
    const edits = vm.runInContext('planSafariSkikoForwarderEdits(original, expected)', sandbox);
    let result = original;
    for (const edit of Array.from(edits).reverse()) {
        result = result.slice(0, edit.start) + edit.replacement + result.slice(edit.end);
    }
    return result;
}

const before = 'outside();a=(...x)=>(a=k._.skia_draw)(...x);b=(...y)=>(b=k._.skia_layout)(...y);outside();';
const expected = contract(['skia_draw', 'skia_layout']);

test('rewrite only exact export self-replacing forwarders and preserve surrounding bytes', () => {
    const sandbox = load({mode: 'production', experiments: {asyncWebAssembly: true}, plugins: []});
    assert.equal(apply(sandbox, before, expected), 'outside();a=(...x)=>{try{return k._.skia_draw(...x)}finally{}};b=(...y)=>{try{return k._.skia_layout(...y)}finally{}};outside();');
});

test('reject missing, added, duplicated, changed, or mixed-owner exports', () => {
    const sandbox = load({mode: 'production', experiments: {asyncWebAssembly: true}, plugins: []});
    for (const invalid of [before.replace('skia_draw', 'skia_other'), before.replace('k._.skia_layout', 'q._.skia_layout'), before.replace('skia_layout', 'skia_draw'), before.split(';').slice(0, 2).join(';'), before + 'c=(...z)=>(c=k._.skia_extra)(...z)']) {
        assert.throws(() => apply(sandbox, invalid, expected), /Skiko Safari workaround/);
    }
});

test('register the build-only transform for production Wasm, not JS or development', () => {
    for (const [mode, wasm, count] of [['production', true, 1], ['production', false, 0], ['development', true, 0]]) {
        const config = {mode, experiments: {asyncWebAssembly: wasm}, plugins: []};
        load(config);
        assert.equal(config.plugins.length, count);
    }
});

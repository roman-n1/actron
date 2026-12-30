// Temporary example-only workaround for Skiko 0.150.2 / Safari 27.2.
// Upstream: https://youtrack.jetbrains.com/issue/SKIKO-1230 and https://github.com/JetBrains/skiko/pull/1371.
// Keep the Wasm import forwarders stable under JavaScriptCore's optimizer. Do not fork Skiko or alter Actron.
function planSafariSkikoForwarderEdits(source, expected) {
    const crypto = require('node:crypto');
    const pattern = /(?<![\w$])([A-Za-z_$][\w$]{0,20})=\(\.\.\.([A-Za-z_$][\w$]{0,20})\)=>\(\1=([A-Za-z_$][\w$]{0,20})\._\.([A-Za-z_$][\w$]*)\)\(\.\.\.\2\)/g;
    const matches = Array.from(source.matchAll(pattern));
    const exports = matches.map(match => match[4]);
    const fingerprint = crypto.createHash('sha256').update([...exports].sort().join('\n')).digest('hex');
    // Reject a new or partially matching generator instead of silently rewriting unrelated code.
    if (matches.length !== expected.count || new Set(exports).size !== matches.length ||
        new Set(matches.map(match => match[3])).size !== 1 || fingerprint !== expected.fingerprint) {
        throw new Error('Skiko Safari workaround: generated forwarder contract changed; review SKIKO-1230 and remove or update the workaround.');
    }
    return matches.map(match => {
        const [, binding, args, moduleName, exportName] = match;
        return {
            start: match.index,
            end: match.index + match[0].length,
            replacement: `${binding}=(...${args})=>{try{return ${moduleName}._.${exportName}(...${args})}finally{}}`,
        };
    });
}

if (config.mode === 'production' && config.experiments?.asyncWebAssembly === true) {
    config.plugins.push({
        apply(compiler) {
            const {Compilation, sources} = compiler.webpack;
            const name = 'ActronWeatherSafariSkikoGlue';
            compiler.hooks.thisCompilation.tap(name, compilation => {
                // After Terser, before source-map generation. ReplaceSource preserves source mappings.
                compilation.hooks.processAssets.tap({name, stage: Compilation.PROCESS_ASSETS_STAGE_DEV_TOOLING - 1}, () => {
                    const asset = compilation.getAsset('weather.js');
                    if (!asset) throw new Error('Skiko Safari workaround: missing generated Wasm weather.js');
                    const original = asset.source.source().toString();
                    const edits = planSafariSkikoForwarderEdits(original, {
                        count: 996,
                        fingerprint: 'addccc87fb22b5aba6861f0e05fa9ab25e50d5ee8c4a701a290a974cd27a56fd',
                    });
                    const replacement = new sources.ReplaceSource(asset.source);
                    for (const edit of edits) {
                        replacement.replace(edit.start, edit.end - 1, edit.replacement);
                    }
                    compilation.updateAsset(asset.name, replacement);
                    console.log(`${name}: patched ${edits.length} pinned Skiko Wasm forwarders`);
                });
            });
        },
    });
}

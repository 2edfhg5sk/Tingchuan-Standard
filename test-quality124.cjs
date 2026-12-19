const fs=require('node:fs'),vm=require('node:vm'),assert=require('node:assert/strict');
const ctx=vm.createContext({window:{}});
vm.runInContext(fs.readFileSync('app/src/main/assets/fusion-adapter.js','utf8'),ctx);
const lx=`lx.on(lx.EVENT_NAMES.request,({info})=>'https://example.org/'+info.type);lx.send(lx.EVENT_NAMES.inited,{sources:{tx:{actions:['musicUrl'],qualitys:['128k','flac','other']}}})`;
const mf=`module.exports={supportedQualities:['standard','high'],getMediaSource:(t,q)=>({url:'https://example.org/'+q})}`;
async function run(code,quality,probe=false,source='tx') {await ctx.runSource(code,{source},code===lx?'洛雪':'MusicFree',quality,probe);return ctx.window.out}
(async()=>{
assert.deepEqual(Array.from((await run(lx,'',true)).qualities),['128k','flac']);
assert.equal((await run(lx,'flac')).url,'https://example.org/flac');
assert.equal((await run(lx,'320k')).reason,'unsupported_source');
assert.equal((await run(lx,'',true,'wy')).reason,'unsupported_source');
assert.equal((await run(mf,'high')).url,'https://example.org/high');
assert.equal((await run(mf,'super')).reason,'unsupported_source');
assert.deepEqual(Array.from((await run(mf,'',true)).qualities),['standard','high']);
assert.deepEqual(Array.from((await run(`module.exports={getMediaSource(){throw Error('should not run')}}`,'',true)).qualities),['standard']);
assert.equal((await run(`module.exports={qualities:['high'],getMediaSource:(t,q)=>'https://example.org/'+q}`,'' )).url,'https://example.org/high');
assert.equal((await run(`module.exports={qualities:[],getMediaSource:()=>null}`,'' )).reason,'unsupported_source');
const choose=`module.exports={search:()=>({data:[{title:'Song',artist:'Band',duration:180000,album:'A'},{title:'Song',artist:'Band',duration:180,album:'B'}]}),getMediaSource:t=>'https://example.org/'+t.album}`;
await ctx.runSource(choose,{title:'Song',artist:'Band',duration:180,album:'A'},'MusicFree','',false);assert.equal(ctx.window.out.url,'https://example.org/A');
await ctx.runSource(choose,{title:'Song',artist:'Band',duration:180},'MusicFree','',false);assert.equal(ctx.window.out.reason,'different recording');
console.log('PASS 12 adapter quality checks');})();

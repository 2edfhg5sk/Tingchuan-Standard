const fs=require('node:fs'),vm=require('node:vm'),assert=require('node:assert/strict');
const adapter=fs.readFileSync('app/src/main/assets/fusion-adapter.js','utf8');
const context=vm.createContext({window:{}}); vm.runInContext(adapter,context);
const track={title:'演示',artist:'乐团',duration:198,source:'qq'};
(async()=>{
const checks=[
['洛雪',`lx.on(lx.EVENT_NAMES.request, ({info})=>Promise.resolve('https://example.org/'+info.type));lx.send(lx.EVENT_NAMES.inited,{})`,'https://example.org/320k'],
['MusicFree',`module.exports={getMediaSource:(t,q)=>({url:'https://example.org/'+q})}`,'https://example.org/standard'],
['MusicFree',`module.exports={search:async()=>({data:[{title:'演示',artist:'乐团',duration:199}]}),getMediaSource:async()=>({url:'https://example.org/ok'})}`,'https://example.org/ok'],
['MusicFree',`module.exports={search:async()=>({data:[{title:'演示Live',artist:'乐团',duration:198}]}),getMediaSource:()=>({url:'https://example.org/live'})}`],
['MusicFree',`module.exports={getMediaSource:()=>({url:'https://example.org/x',isTrial:true})}`],
['MusicFree',`module.exports={getMediaSource:()=>({url:'https://example.org/x',headers:{x:'1'}})}`],
['MusicFree',`module.exports=require('xx')`]];
for(const [kind,src,want] of checks){await context.runSource(src,track,kind);assert.equal(context.window.out.url,want);if(!want)assert.equal(context.window.out.error,true)}console.log('PASS',checks.length,'JS adapter fixtures (not user script)');
})();

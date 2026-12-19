const fs=require('node:fs'),vm=require('node:vm'),assert=require('node:assert/strict');
const context=vm.createContext({window:{}});
vm.runInContext(fs.readFileSync('app/src/main/assets/fusion-adapter.js','utf8'),context);
async function run(source,script,kind='洛雪'){
 await context.runSource(script,{source,title:'Track',artist:'Singer',duration:178},kind,'','lyric');
 return context.window.out;
}
(async()=>{
 for(const id of ['wy','tx','kg','qs','bodian','kw']){
  const out=await run(id,'lx.on("request",r=>{if(r.action!=="lyric")throw Error("wrong");return {lyric:"[00:02]ok",tlyric:"[00:02]translation"}});lx.send("inited",{sources:{'+id+':{actions:["lyric"]}}});');
  assert.equal(out.lyric,'[00:02]ok');assert.equal(out.translation,'[00:02]translation');
 }
 assert.equal((await run('tx','lx.on("request",()=>{throw Error("wrong")});lx.send("inited",{sources:{tx:{actions:["musicUrl"]}}});')).reason,'unsupported_source');
 for(const bad of ['https://example.com/a','<html>','a'.repeat(65537),''])assert.equal((await run('tx','module.exports={getLyric(){return {rawLrc:'+JSON.stringify(bad)+'}}}','MusicFree')).error,true);
 assert.equal((await run('tx','module.exports={getLyric(){return {rawLrc:"[00:03]ok"}}}','MusicFree')).lyric,'[00:03]ok');
 assert.equal((await run('tx','module.exports={search(){return {data:[{title:"Track",artist:"Wrong",duration:178}]}},getLyric(){throw Error("wrong")}}','MusicFree')).reason,'different recording');
 console.log('PASS 13 lyrics cases');
})();

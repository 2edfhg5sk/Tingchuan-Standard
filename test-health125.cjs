const fs=require('node:fs'),vm=require('node:vm'),assert=require('node:assert/strict');
const ctx=vm.createContext({window:{}});
vm.runInContext(fs.readFileSync('app/src/main/assets/fusion-adapter.js','utf8'),ctx);
async function report(code,kind='洛雪') {
  await ctx.runSource(code,{source:'local'},kind,'','all');
  return JSON.parse(JSON.stringify(ctx.window.out.platforms));
}
(async()=>{
 const item=await report(`lx.on('request',()=>{throw Error('not allowed')});lx.send('inited',{sources:{tx:{qualitys:['128k','320k'],downloadQualities:['320k','flac']},wy:{actions:['lyric']},kg:{qualities:['flac24bit'],download:false},qs:{actions:['musicUrl'],qualities:['flac']},kw:{},other:{}}})`);
 assert.deepEqual(item.tx,{play:['128k','320k'],save:['320k']}); assert.equal(item.wy,undefined);
 assert.deepEqual(item.kg.save,[]);assert.equal(item.qs.save,null);assert.deepEqual(item.kw.play,[]);assert.equal(item.other,undefined);
 const plugin=await report(`module.exports={getMediaSource(){throw Error('not allowed')},supportedQualities:['standard','high'],downloadQualitys:['high']}`,'MusicFree');
 assert.deepEqual(plugin.mf,{play:['standard','high'],save:['high']});
 const empty=await report(`module.exports={getMediaSource(){}}`,'MusicFree');assert.deepEqual(empty.mf,{play:[],save:null});
 for(const v of ['download:0','canDownload:false','allowDownload:false','supportDownload:false','noDownload:true','disableDownload:true','downloadQualities:"invalid"']){
   const denied=await report("lx.on('request',()=>{});lx.send('inited',{sources:{wy:{qualitys:['128k'],"+v+"}}})");
   assert.deepEqual(denied.wy.save,[]);
 }
 console.log('PASS 15 health checks');})();

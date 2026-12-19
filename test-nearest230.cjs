const fs=require('node:fs'),vm=require('node:vm'),assert=require('node:assert/strict');
const ctx=vm.createContext({window:{},calls:[]});
vm.runInContext(fs.readFileSync('app/src/main/assets/fusion-adapter.js','utf8'),ctx);
async function run(mf,order,explicit='',reply='q',allowed=null){
  const opts=JSON.stringify(allowed||(mf?['low','super','standard','high']:['128k','320k','flac','flac24bit']));
  const get='calls.push(q);return '+reply;
  const js=mf?'exports.supportedQualities='+opts+';exports.getMediaSource=(s,q)=>{'+get+'}':
    'lx.on("request",({info:{type:q}})=>{'+get+'});lx.send("inited",{sources:{tx:{qualitys:'+opts+'}}})';
  ctx.calls=[];
  await ctx.runSource(js,{source:'tx',playOrder:order},mf?'MusicFree':'洛雪',explicit,false);
  return [ctx.window.out,ctx.calls];
}
(async()=>{
 for(const mf of [false,true]){
  const hi=mf?'super':'flac24bit', near=mf?'high':'flac', low=mf?'standard':'128k', order=[hi,near,low];
  assert.deepEqual((await run(mf,order))[1],[hi]);
  assert.deepEqual((await run(mf,order,'','q',[low,near]))[1],[near]);
  assert.deepEqual((await run(mf,order,'','calls.length===1?null:q'))[1],[hi,near]);
  assert.deepEqual((await run(mf,order,low,'null'))[1],[low]);
  assert.deepEqual((await run(mf,order,'','null'))[1],[hi,near]);
  assert.deepEqual((await run(mf,[low],'','q',[hi]))[1],[]);
  assert.deepEqual((await run(mf,order,'','Promise.reject(Error("denied"))'))[1],[hi]);
  const [preview,used]=await run(mf,order,'','({url:q,isTrial:true})');
  assert.equal(preview.reason,'preview');assert.deepEqual(used,[hi]);
 }
 console.log('PASS 18 auto tiers, empty response, preview, cap, explicit and error');
})().catch(e=>{console.error(e);process.exitCode=1});

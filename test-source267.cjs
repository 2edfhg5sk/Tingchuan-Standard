const fs=require("node:fs"),vm=require("node:vm"),assert=require("node:assert/strict");
const adapter=fs.readFileSync("app/src/main/assets/fusion-adapter.js","utf8");
const version={"User-Agent":"worker",ver:"2.0.0","source-ver":"1.0.0",tag:"0a1b"};
async function sample(headers,url,reason,allowed,kind="洛雪"){
 const ctx=vm.createContext({window:{}});
 vm.runInContext(adapter,ctx);
 const call='('+JSON.stringify(url)+',{headers:'+JSON.stringify(headers)+'})';
 const code=kind==="洛雪"?'lx.on("request",async()=> (await lx.request'+call+').body);lx.send("inited",{sources:{kw:{qualitys:["128k"]}}})':'exports.getMediaSource=async()=> (await require("axios").get'+call+').data';
 const task=ctx.runSource(code,{source:"kw"},kind);
 const batch=ctx.window.pump().batch;
 if(allowed){
  assert.equal(batch.length,1);
  assert.deepEqual(JSON.parse(JSON.stringify(batch[0].headers)),allowed);
  ctx.window.finish(batch[0].id,{status:200,body:'{"url":"https://media.example.org/track"}'});
 }else assert.equal(batch.length,0);
 await task;
 if(allowed)assert.equal(ctx.window.out.url,"https://media.example.org/track");
 else assert.equal(ctx.window.out.reason,reason);
}
(async()=>{
 const clear="http://test.example.org/item",tls="https://test.example.org/item";
 await sample(version,clear,"source_http");
 for(const name of ["X-Request-Key","X-Card-Key"]){
  await sample({[name]:"fixture"},clear,"source_http_auth");
  await sample({[name]:"fixture"},tls,"source_config");
 }
 await sample(version,tls,null,{"user-agent":"worker",ver:"2.0.0","source-ver":"1.0.0",tag:"0a1b"});
 await sample({"X-Client-Software":"lx"},tls,null,{"x-client-software":"lx"});
 for(const bad of [{tag:"aabb"},{...version,tag:"abc"},{...version,tag:"ab".repeat(257)},{...version,ver:"1.0\r\n"},{...version,ver:"1.1.1.1.1"},{"X-Client-Software":"other"},{"X-Other":"1"},{...version,Cookie:"test"},{Authorization:"fixture"},{"X-API-Key":"fixture"}])await sample(bad,tls,"requires_header");
 await sample(version,tls,"requires_header",null,"MusicFree");
 console.log("PASS 18 request contracts")
})().catch(e=>{console.error(e);process.exitCode=1});

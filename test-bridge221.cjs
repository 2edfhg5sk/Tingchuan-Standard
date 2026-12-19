const vm=require('node:vm'),fs=require('node:fs'),assert=require('node:assert/strict');
const adapter=fs.readFileSync('app/src/main/assets/fusion-adapter.js','utf8');
const track={source:'tx',title:'Example',artist:'A',album:'Album',duration:201};
function context() {
 const ctx=vm.createContext({window:{},URL,TextEncoder,TextDecoder,btoa,atob});
 vm.runInContext(adapter,ctx);return ctx;
}
(async()=>{
 const ok='https://example.org/test';
 const lx=source=>'lx.on("request",'+source+');lx.send("inited",{sources:{tx:{qualitys:[{type:"128k"}]}}})';
 const run=async(js,kind='MusicFree')=>{const ctx=context();await ctx.runSource(js,track,kind);return ctx.window.out};
 let ctx=context();
 let task=ctx.runSource(lx('async()=> (await lx.request("https://example.org/path?k=1",{qs:{a:"有 空格",b:[1,2]}})).body'),track,'洛雪');
 let r=ctx.window.pump().batch[0];assert.equal(r.url,'https://example.org/path?k=1&a=%E6%9C%89%20%E7%A9%BA%E6%A0%BC&b=1&b=2');
 ctx.window.finish(r.id,{status:200,body:JSON.stringify({url:ok})});await task;assert.equal(ctx.window.out.url,ok);
 ctx=context();
 task=ctx.runSource('const a=require("axios").default.create({baseURL:"https://example.org/api/"});exports.getMediaSource=async()=> (await a({url:"file",method:"post",headers:{"Content-Type":"application/x-www-form-urlencoded"},data:{id:"a b"}})).data',track,'MusicFree');
 r=ctx.window.pump().batch[0];assert.equal(r.url,'https://example.org/api/file');assert.equal(r.body,'id=a%20b');assert.equal(r.method,'POST');
 ctx.window.finish(r.id,{status:200,body:JSON.stringify({url:ok,headers:{}})});await task;assert.equal(ctx.window.out.url,ok);
 assert.equal((await run('exports.search=()=>[{name:"Example",singer:"A",interval:"03:21",albumName:"Album"}];exports.getMediaSource=t=>({data:{url:"'+ok+'"}})')).url,ok);
 assert.equal((await run('exports.getMediaSource=()=>({data:{url:"'+ok+'",trial:true}})')).reason,'preview');
 assert.equal((await run('exports.getMediaSource=()=>({url:"'+ok+'",headers:{cookie:"x"}})')).reason,'headers');
 assert.equal((await run('exports.getMediaSource=()=>Buffer.from("'+ok+'").toString()')).url,ok);
 assert.equal((await run('/* @name example */\n'+lx('({info})=>"https://example.org/"+lx.currentScriptInfo.name+"/"+info.type'),'洛雪')).url,'https://example.org/example/128k');
 const alias='lx.on("request",({source})=>"https://example.org/"+source);lx.send("inited",{sources:{qishui:{qualitys:["128k"]},bd:{qualities:["320k"],download:false}}})';
 ctx=context();await ctx.runSource(alias,{...track,source:'qs'},'洛雪',null,'all');
 assert.equal(ctx.window.out.platforms.qs.play[0],'128k');assert.equal(ctx.window.out.platforms.bodian.save.length,0);
 ctx=context();await ctx.runSource(alias,{...track,source:'qs'},'洛雪','128k');assert.equal(ctx.window.out.url,'https://example.org/qishui');
 assert.equal((await run('exports.search=()=>({data:{songs:[{title:"Example",artists:[{name:"A"}],duration:201000,album:{name:"Album"}}]}});exports.getMediaSource=t=>({data:"'+ok+'"})')).url,ok);
 assert.equal((await run('exports.search=()=>({list:[{title:"Example",artists:[{name:"B"}],duration:201000}]});exports.getMediaSource=t=>({data:"'+ok+'"})')).reason,'different recording');
 console.log('PASS 16 bridge assertions');
})().catch(e=>{console.error(e);process.exitCode=1})


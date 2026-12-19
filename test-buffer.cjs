const fs=require('node:fs'),vm=require('node:vm'),assert=require('node:assert/strict');
const ctx=vm.createContext({window:{},TextEncoder,TextDecoder,btoa,atob});vm.runInContext(fs.readFileSync('app/src/main/assets/fusion-adapter.js','utf8'),ctx);
(async()=>{
for (const encoding of ['utf8','hex','base64']) {
 const input=Buffer.from('星河 · 2026').toString(encoding);
 const code=`const b=lx.utils.buffer; lx.on(lx.EVENT_NAMES.request,()=>b.bufToString(b.from('${input}','${encoding}'))==='星河 · 2026'?'https://example.org/ok':'bad')`;
 await ctx.runSource(code,{source:'wy'},'洛雪');assert.equal(ctx.window.out.url,'https://example.org/ok');
}
console.log('PASS 3 buffer fixtures')})();

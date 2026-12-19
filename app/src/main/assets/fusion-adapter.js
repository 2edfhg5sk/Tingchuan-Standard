async function runSource(code, track, kind, quality, probe, allowHttp=false, allowHeaders=false) {
  window.out = null;
  const module = {exports:{}}, events = {request:'request', inited:'inited', updateAlert:'updateAlert'};
  const handlers = {};
  let seq=0;
  const waits = new Map();
  window.pending=[];
  const cancelled=[];
  window.pump=()=>({out:window.out,batch:window.pending.splice(0,4),cancel:cancelled.splice(0)});
  let init=null;
  const serviceIssue=value=>{
    const msg=String(value??'').trim();
    if(/^(?:HTTP\s*)?(?:401|403)\b|^(?:unauthorized|forbidden|未授权|授权失败|权限不足|请先登录|需要登录|会员专享)/i.test(msg))return 'denied';
    if(/^(?:HTTP\s*)?429\b|^(?:too many requests|请求过于频繁|请求太频繁)/i.test(msg))return 'rate_limit';
    if(/^(?:无音源|无此歌曲|歌曲不存在|未找到歌曲|该音质暂无资源|未找到音源|(?:song|track|music|audio|quality) (?:not found|unavailable))[.!。！]?$/i.test(msg))return 'empty';
    return null;
  };
  const encode=o=>Object.entries(o).filter(([,v])=>v!=null).flatMap(([k,v])=>
    (Array.isArray(v)?v:[v]).map(x=>encodeURIComponent(k)+'='+encodeURIComponent(String(x)))).join('&');
  const withParams=(raw,values)=>{
    if(!values)return raw;
    const params=encode(values);
    if(!params)return raw;
    const [url]=String(raw).split('#');
    return url+(/[?&]$/.test(url)?'':url.includes('?')?'&':'?')+params;
  };
  window.finish=(id,answer)=>{const done=waits.get(id);waits.delete(id);if(done)done(answer)};
  const get=(url,opts={})=>new Promise((resolve,reject)=>{
    opts=opts||{};
    if(opts.baseURL && !/^(?:[a-z][a-z\d+.-]*:)?\/\//i.test(url))
      url=String(opts.baseURL).replace(/\/+$/,'')+'/'+String(url).replace(/^\/+/, '');
    const method=String(opts.method||'GET').trim().toUpperCase();
    const cleartext=/^\s*http:/i.test(String(url));
    const extension=new Set();
    if (opts.headers) {
      const headers=Object.fromEntries(Object.entries(opts.headers).filter(([,value])=>value!=null&&value!=='').map(([key,v])=>[key.trim().toLowerCase(),v]));
      const keyHeader=Object.keys(headers).some(k=>['x-card-key','x-request-key'].includes(k));
      if(!allowHeaders) {
        if(Object.keys(headers).some(k=>['cookie','authorization','x-api-key'].includes(k.toLowerCase())))return reject(Error('requires_header'));
        if(keyHeader)return reject(Error('source_config'));
      }
      // Public LX protocol metadata only. The native broker repeats all checks.
      if(kind==='洛雪'){
        const version=v=>typeof v==='string' && /^\d{1,4}(?:\.\d{1,4}){1,3}$/.test(v);
        if(version(headers.ver) && version(headers['source-ver'])){
          extension.add('ver');extension.add('source-ver');
          if(typeof headers.tag==='string' && /^(?:[a-f0-9]{2}){1,256}$/.test(headers.tag))extension.add('tag');
        }
        if(headers['x-client-software']==='lx')extension.add('x-client-software');
      }
      // OkHttp owns these transport fields. Do not forward caller-supplied framing.
      for(const k of Object.keys(headers))if(['accept-encoding','connection','content-length','cache-control','pragma','host','sec-fetch-mode','sec-fetch-site','sec-fetch-dest','priority'].includes(k.toLowerCase()))delete headers[k];
      opts={...opts,headers};
    }
    if(cleartext && allowHttp!==true)return reject(Error('source_http'));
    const METHODS=['GET','POST','PUT','PATCH','DELETE','HEAD'];
    if (!METHODS.includes(method))return reject(Error('request_policy'));
    const publicHead=['user-agent','accept','accept-language','content-type','referer','origin','x-requested-with','x-token','x-client','x-license'];
    if (opts.headers && Object.keys(opts.headers).some(k=>!extension.has(k)&&!publicHead.includes(k.toLowerCase())&&!(allowHeaders && /^[a-z0-9-]{1,64}$/.test(k.toLowerCase())))) return reject(Error('requires_header'));
    const form=!!opts.form||Object.entries(opts.headers||{}).some(([k,v])=>k.toLowerCase()==='content-type'&&/^application\/x-www-form-urlencoded/i.test(v));
    const content=opts.body??opts.data??{};
    const body=(method!=='GET'&&method!=='HEAD')?(form?(typeof opts.form==='string'?opts.form:typeof content==='string'&&!opts.form?content:encode(opts.form||content)):typeof content==='string'?content:JSON.stringify(content)):'';
    if(body.length>65536) return reject(Error('size'));
    url=withParams(withParams(url,opts.qs),opts.params);
    const id=++seq; waits.set(id,a=>{
      if(!a)return reject(Error('request failed'));
      let data=a.body;
      if(opts.responseType!=='text' && opts.json!==false)try{data=JSON.parse(data)}catch(_){}
      // Same response shape for LX callbacks and MusicFree axios. Never copy arbitrary headers.
      const headers={};
      const type=a.headers?.['content-type'], length=a.headers?.['content-length'];
      if(typeof type==='string' && /^[\x20-\x7e]{1,256}$/.test(type))headers['content-type']=type;
      if(typeof length==='string' && /^\d{1,19}$/.test(length))headers['content-length']=length;
      resolve({status:a.status,statusCode:a.status,data,body:data,headers});
    });const headers={};
    for (const [k,v] of Object.entries(opts.headers||{})) {
      const lk=k.toLowerCase();
      if ((extension.has(k)||publicHead.includes(lk)||(allowHeaders && /^[a-z0-9-]{1,64}$/.test(lk))) && typeof v==='string' && v && v.length<=1024 && /^[ -~]+$/.test(v)) headers[lk]=v;
    }
    window.pending.push({id,method,body,form,url:String(url).slice(0,3073),headers});
  });
  const post=(url,data,opts={})=>get(url,{...opts,data,method:'POST'});
  window.fetch=(input,init={})=>{
    const url=typeof input==='string'?input:(input&&input.url)||String(input);
    const cfg=init||{};
    return get(url,{method:cfg.method||'GET',headers:cfg.headers||{},body:cfg.body,data:cfg.body}).then(r=>{
      const text=()=>Promise.resolve(typeof r.body==='string'?r.body:(r.body==null?'':JSON.stringify(r.body)));
      return {ok:r.status>=200&&r.status<300,status:r.status,statusText:'',headers:{get:k=>r.headers[String(k).toLowerCase()]||null},text,json:()=>text().then(t=>JSON.parse(t)),arrayBuffer:()=>text().then(t=>new TextEncoder().encode(t).buffer),clone(){return this}};
    });
  };
  const request=(url,opts,cb)=>{
    if(typeof opts==='function'){cb=opts;opts={}}
    let active=true;
    if(typeof cb!=='function') return get(url,opts);
    const before=seq,promise=get(url,opts), id=seq;
    const abort=()=>{if(active){active=false;if(timer)clearTimeout(timer);if(before!==id){cancelled.push(id);window.finish(id,null)}}};
    let timer;
    if(typeof setTimeout==='function') timer=setTimeout(()=>{if(active){abort();cb(Error('timeout'))}},Math.min(10000,Number(opts?.timeout)||9500));
    const done=(...args)=>{if(!active)return;active=false;if(timer)clearTimeout(timer);cb(...args)};
    promise.then(r=>done(null,r,r.body),e=>done(e));return abort;
  };
  // UTF-8/base64 helpers for self-contained LX sources. No Node native modules.
  const buffer = {
    from(value, encoding='utf8') {
      if (typeof value==='string') {
        if (encoding==='base64') return Uint8Array.from(atob(value),c=>c.charCodeAt(0));
        if (encoding==='hex') return Uint8Array.from(value.match(/../g)||[],s=>parseInt(s,16));
        return new TextEncoder().encode(value);
      }
      return new Uint8Array(value);
    },
    bufToString(value,encoding='utf8') {
      const bytes=new Uint8Array(value);
      if (encoding==='hex') return Array.from(bytes,n=>n.toString(16).padStart(2,'0')).join('');
      if (encoding==='base64') {
        let binary=''; for(let i=0;i<bytes.length;i+=8192) binary+=String.fromCharCode(...bytes.subarray(i,i+8192));
        return btoa(binary);
      }
      return new TextDecoder().decode(bytes);
    }
  };
  const axiosApi=(defaults={})=>{
    const config=o=>({...defaults,...o,headers:{...defaults.headers,...o?.headers}});
    const api=(url,opts)=>typeof url==='string'?get(url,config(opts)):get(url.url,config(url));
    api.get=(url,o)=>api(url,{...o,method:'GET'});
    api.post=(url,data,o)=>api(url,{...o,data,method:'POST'});
    api.put=(url,data,o)=>api(url,{...o,data,method:'PUT'});
    api.patch=(url,data,o)=>api(url,{...o,data,method:'PATCH'});
    api.delete=(url,o)=>api(url,{...o,method:o&&o.data!=null?'DELETE':'DELETE'});
    api.head=(url,o)=>api(url,{...o,method:'HEAD'});
    api.request=api;api.create=o=>axiosApi(config(o));api.default=api;
    return api;
  };
  const scriptField=key=>(code.slice(0,4096).match(new RegExp('@'+key+'[ \\t]+([^\\r\\n*]{1,128})'))?.[1]||'').trim();
  const currentScriptInfo={rawScript:code,name:scriptField('name'),version:scriptField('version'),author:scriptField('author'),description:scriptField('description')};
function utf8(s){return new TextEncoder().encode(String(s));}
function fromUtf8(b){return new TextDecoder().decode(b);}
function hex(b){return Array.from(b,n=>n.toString(16).padStart(2,'0')).join('');}
function unhex(s){s=String(s).replace(/[^0-9a-fA-F]/g,'');const a=new Uint8Array(s.length/2);for(let i=0;i<a.length;i++)a[i]=parseInt(s.substr(i*2,2),16);return a;}
function b64(b){let s='';for(let i=0;i<b.length;i+=8192)s+=String.fromCharCode(...b.subarray(i,i+8192));return btoa(s);}
function unb64(s){const bin=atob(String(s).replace(/\s/g,''));const a=new Uint8Array(bin.length);for(let i=0;i<bin.length;i++)a[i]=bin.charCodeAt(i);return a;}
function concat(){let n=0;for(const a of arguments)n+=a.length;const o=new Uint8Array(n);let p=0;for(const a of arguments){o.set(a,p);p+=a.length;}return o;}
function sha1(data){
  const b=Array.from(data), len=b.length; b.push(0x80); while((b.length%64)!==56)b.push(0);
  const bits=len*8; for(let i=7;i>=0;i--)b.push(Math.floor(bits/2**(8*i))&255);
  let h0=0x67452301,h1=0xEFCDAB89,h2=0x98BADCFE,h3=0x10325476,h4=0xC3D2E1F0;
  const rol=(x,n)=>(x<<n)|(x>>>(32-n));
  for(let i=0;i<b.length;i+=64){
    const w=new Array(80); for(let j=0;j<16;j++)w[j]=(b[i+j*4]<<24)|(b[i+j*4+1]<<16)|(b[i+j*4+2]<<8)|b[i+j*4+3];
    for(let j=16;j<80;j++)w[j]=rol(w[j-3]^w[j-8]^w[j-14]^w[j-16],1);
    let a=h0,bb=h1,c=h2,d=h3,e=h4;
    for(let j=0;j<80;j++){
      let f,k;
      if(j<20){f=(bb&c)|((~bb)&d);k=0x5A827999;}
      else if(j<40){f=bb^c^d;k=0x6ED9EBA1;}
      else if(j<60){f=(bb&c)|(bb&d)|(c&d);k=0x8F1BBCDC;}
      else {f=bb^c^d;k=0xCA62C1D6;}
      const t=(rol(a,5)+f+e+k+w[j])>>>0; e=d;d=c;c=rol(bb,30)>>>0;bb=a;a=t;
    }
    h0=(h0+a)>>>0;h1=(h1+bb)>>>0;h2=(h2+c)>>>0;h3=(h3+d)>>>0;h4=(h4+e)>>>0;
  }
  const out=new Uint8Array(20); const hs=[h0,h1,h2,h3,h4];
  for(let i=0;i<5;i++){out[i*4]=hs[i]>>>24;out[i*4+1]=(hs[i]>>>16)&255;out[i*4+2]=(hs[i]>>>8)&255;out[i*4+3]=hs[i]&255;}
  return out;
}
const K256=[0x428a2f98,0x71374491,0xb5c0fbcf,0xe9b5dba5,0x3956c25b,0x59f111f1,0x923f82a4,0xab1c5ed5,0xd807aa98,0x12835b01,0x243185be,0x550c7dc3,0x72be5d74,0x80deb1fe,0x9bdc06a7,0xc19bf174,0xe49b69c1,0xefbe4786,0x0fc19dc6,0x240ca1cc,0x2de92c6f,0x4a7484aa,0x5cb0a9dc,0x76f988da,0x983e5152,0xa831c66d,0xb00327c8,0xbf597fc7,0xc6e00bf3,0xd5a79147,0x06ca6351,0x14292967,0x27b70a85,0x2e1b2138,0x4d2c6dfc,0x53380d13,0x650a7354,0x766a0abb,0x81c2c92e,0x92722c85,0xa2bfe8a1,0xa81a664b,0xc24b8b70,0xc76c51a3,0xd192e819,0xd6990624,0xf40e3585,0x106aa070,0x19a4c116,0x1e376c08,0x2748774c,0x34b0bcb5,0x391c0cb3,0x4ed8aa4a,0x5b9cca4f,0x682e6ff3,0x748f82ee,0x78a5636f,0x84c87814,0x8cc70208,0x90befffa,0xa4506ceb,0xbef9a3f7,0xc67178f2];
function sha256(data){
  const b=Array.from(data), len=b.length; b.push(0x80); while((b.length%64)!==56)b.push(0);
  const bits=len*8; for(let i=7;i>=0;i--)b.push(Math.floor(bits/2**(8*i))&255);
  const h=[0x6a09e667,0xbb67ae85,0x3c6ef372,0xa54ff53a,0x510e527f,0x9b05688c,0x1f83d9ab,0x5be0cd19];
  const rotr=(x,n)=>(x>>>n)|(x<<(32-n));
  for(let i=0;i<b.length;i+=64){
    const w=new Array(64); for(let j=0;j<16;j++)w[j]=((b[i+j*4]<<24)|(b[i+j*4+1]<<16)|(b[i+j*4+2]<<8)|b[i+j*4+3])>>>0;
    for(let j=16;j<64;j++){const s0=rotr(w[j-15],7)^rotr(w[j-15],18)^(w[j-15]>>>3);const s1=rotr(w[j-2],17)^rotr(w[j-2],19)^(w[j-2]>>>10);w[j]=(w[j-16]+s0+w[j-7]+s1)>>>0;}
    let [a,bb,c,d,e,f,g,hh]=h;
    for(let j=0;j<64;j++){
      const S1=rotr(e,6)^rotr(e,11)^rotr(e,25); const ch=(e&f)^((~e)&g); const t1=(hh+S1+ch+K256[j]+w[j])>>>0;
      const S0=rotr(a,2)^rotr(a,13)^rotr(a,22); const maj=(a&bb)^(a&c)^(bb&c); const t2=(S0+maj)>>>0;
      hh=g;g=f;f=e;e=(d+t1)>>>0;d=c;c=bb;bb=a;a=(t1+t2)>>>0;
    }
    h[0]=(h[0]+a)>>>0;h[1]=(h[1]+bb)>>>0;h[2]=(h[2]+c)>>>0;h[3]=(h[3]+d)>>>0;h[4]=(h[4]+e)>>>0;h[5]=(h[5]+f)>>>0;h[6]=(h[6]+g)>>>0;h[7]=(h[7]+hh)>>>0;
  }
  const out=new Uint8Array(32); for(let i=0;i<8;i++){out[i*4]=h[i]>>>24;out[i*4+1]=(h[i]>>>16)&255;out[i*4+2]=(h[i]>>>8)&255;out[i*4+3]=h[i]&255;}
  return out;
}
function hmac(hash,key,data){
  let k=Array.from(key); if(k.length>64)k=Array.from(hash(new Uint8Array(k))); while(k.length<64)k.push(0);
  const ip=new Uint8Array(64), op=new Uint8Array(64); for(let i=0;i<64;i++){ip[i]=k[i]^0x36;op[i]=k[i]^0x5c;}
  return hash(concat(op,hash(concat(ip,data))));
}
// AES
const GF=new Uint8Array(256), INVS=new Uint8Array(256), SBOX=new Uint8Array(256), ISBOX=new Uint8Array(256);
(function(){
  let x=1;
  for(let i=0;i<255;i++){GF[x]=i; // log table; will use exp separately
  }
  // build exp/log
  const exp=new Uint8Array(512), log=new Uint8Array(256); x=1;
  for(let i=0;i<255;i++){exp[i]=x;log[x]=i;x^= (x<<1)^((x&0x80)?0x11b:0); x&=255;}
  for(let i=255;i<512;i++)exp[i]=exp[i-255];
  const mul=(a,b)=>a&&b?exp[log[a]+log[b]]:0;
  const inv=a=>a?exp[255-log[a]]:0;
  for(let i=0;i<256;i++){
    let s=i?inv(i):0;
    s=s^rotl8(s,1)^rotl8(s,2)^rotl8(s,3)^rotl8(s,4)^0x63;
    SBOX[i]=s; ISBOX[s]=i;
  }
  function rotl8(v,n){return ((v<<n)|(v>>(8-n)))&255;}
})();
const RCON=[0,1,2,4,8,16,32,64,128,27,54];
function aesEncryptBlock(block, w){
  const s=new Uint8Array(block);
  const add=(round)=>{for(let i=0;i<16;i++)s[i]^=w[round*16+i];};
  const sub=(box)=>{for(let i=0;i<16;i++)s[i]=box[s[i]];};
  const shift=()=>{const t=s.slice();
    s[1]=t[5];s[5]=t[9];s[9]=t[13];s[13]=t[1];
    s[2]=t[10];s[6]=t[14];s[10]=t[2];s[14]=t[6];
    s[3]=t[15];s[7]=t[3];s[11]=t[7];s[15]=t[11];
  };
  const mix=()=>{
    const a=s.slice();
    for(let c=0;c<4;c++){
      const i=c*4,x0=a[i],x1=a[i+1],x2=a[i+2],x3=a[i+3];
      const xtime=v=>((v<<1)^((v&0x80)?0x1b:0))&255;
      s[i]=xtime(x0)^(xtime(x1)^x1)^x2^x3;
      s[i+1]=x0^xtime(x1)^(xtime(x2)^x2)^x3;
      s[i+2]=x0^x1^xtime(x2)^(xtime(x3)^x3);
      s[i+3]=(xtime(x0)^x0)^x1^x2^xtime(x3);
    }
  };
  add(0);
  const rounds=w.length/16-1;
  for(let r=1;r<rounds;r++){ sub(SBOX); shift(); mix(); add(r); }
  sub(SBOX); shift(); add(rounds);
  return s;
}
function aesExpand(key){
  const nk=key.length/4, nr=nk+6; const w=new Uint8Array((nr+1)*16);
  w.set(key);
  for(let i=nk;i<4*(nr+1);i++){
    let t=[w[(i-1)*4],w[(i-1)*4+1],w[(i-1)*4+2],w[(i-1)*4+3]];
    if(i%nk===0){t=[SBOX[t[1]]^RCON[i/nk],SBOX[t[2]],SBOX[t[3]],SBOX[t[0]]];}
    else if(nk>6 && i%nk===4){t=[SBOX[t[0]],SBOX[t[1]],SBOX[t[2]],SBOX[t[3]]];}
    for(let j=0;j<4;j++)w[i*4+j]=w[(i-nk)*4+j]^t[j];
  }
  return w;
}
function aesEncrypt(data,key,iv,mode='cbc'){
  data=Uint8Array.from(data); key=Uint8Array.from(key); iv=iv?Uint8Array.from(iv):null;
  const w=aesExpand(key);
  const pad=16-(data.length%16); const all=concat(data,new Uint8Array(pad).fill(pad));
  const prev=new Uint8Array(16); if(mode==='cbc'&&iv)prev.set(iv);
  const res=[];
  for(let off=0;off<all.length;off+=16){
    const blk=new Uint8Array(16);
    for(let i=0;i<16;i++)blk[i]=all[off+i]^((mode==='cbc')?prev[i]:0);
    const enc=aesEncryptBlock(blk,w); res.push(...enc); if(mode==='cbc')prev.set(enc);
  }
  return new Uint8Array(res);
}

function aesDecryptBlock(block, w){
  const s=new Uint8Array(block); const rounds=w.length/16-1;
  const invShift=()=>{const t=s.slice();
    s[1]=t[13];s[5]=t[1];s[9]=t[5];s[13]=t[9];
    s[2]=t[10];s[6]=t[14];s[10]=t[2];s[14]=t[6];
    s[3]=t[7];s[7]=t[11];s[11]=t[15];s[15]=t[3];
  };
  const invMix=()=>{
    const a=s.slice(); const mul=(x,n)=>{let r=0;for(let i=0;i<8;i++){if(n&1)r^=x;const hi=x&0x80;x=(x<<1)&255;if(hi)x^=0x1b;n>>=1;}return r;};
    for(let c=0;c<4;c++){const i=c*4,x0=a[i],x1=a[i+1],x2=a[i+2],x3=a[i+3];
      s[i]=mul(x0,14)^mul(x1,11)^mul(x2,13)^mul(x3,9);
      s[i+1]=mul(x0,9)^mul(x1,14)^mul(x2,11)^mul(x3,13);
      s[i+2]=mul(x0,13)^mul(x1,9)^mul(x2,14)^mul(x3,11);
      s[i+3]=mul(x0,11)^mul(x1,13)^mul(x2,9)^mul(x3,14);
    }
  };
  const add=r=>{for(let i=0;i<16;i++)s[i]^=w[r*16+i];};
  const sub=()=>{for(let i=0;i<16;i++)s[i]=ISBOX[s[i]];};
  add(rounds);
  for(let r=rounds-1;r>0;r--){invShift();sub();add(r);invMix();}
  invShift();sub();add(0);
  return s;
}
function aesDecrypt(data,key,iv,mode='cbc'){
  data=Uint8Array.from(data); key=Uint8Array.from(key); iv=iv?Uint8Array.from(iv):null;
  if(data.length===0||data.length%16!==0)throw Error('aes data');
  const w=aesExpand(key); const prev=new Uint8Array(16); if(mode==='cbc'&&iv)prev.set(iv); const out=[];
  for(let off=0;off<data.length;off+=16){
    const blk=aesDecryptBlock(data.subarray(off,off+16),w);
    for(let i=0;i<16;i++)out.push(blk[i]^((mode==='cbc')?prev[i]:0));
    if(mode==='cbc')prev.set(data.subarray(off,off+16));
  }
  let pad=out[out.length-1]; if(pad<1||pad>16||!out.slice(-pad).every(x=>x===pad))throw Error('aes padding');
  return new Uint8Array(out.slice(0,out.length-pad));
}
function derLen(b,o){let l=b[o++];if(l&0x80){const n=l&0x7f;l=0;for(let i=0;i<n;i++)l=(l<<8)|b[o++];}return [l,o];}
function rsaPublicKey(pem){
  const body=String(pem).replace(/-----[^-]+-----/g,'').replace(/\s+/g,'');
  let b=unb64(body);
  let o=0;
  function seq(bytes,off){ if(bytes[off]!==0x30)throw Error('rsa key'); let [len,p]=derLen(bytes,off+1); return [bytes.subarray(p,p+len),p+len]; }
  let [top]=seq(b,0);
  if(top[0]===0x30){ // SPKI: algorithm seq + bitstring
    let [alg,p]=seq(top,0);
    if(top[p]!==0x03)throw Error('rsa key'); let [bl,p2]=derLen(top,p+1); let bit=top.subarray(p2,p2+bl); if(bit[0]!==0)throw Error('rsa key'); let inner=bit.subarray(1);
    let [rsa]=seq(inner,0); top=rsa;
  }
  let [nb,p]=seq? (()=>{ if(top[0]!==0x02)throw Error('rsa key'); let r=derLen(top,1); return [top.subarray(r[1],r[1]+r[0]),r[1]+r[0]]; })() : [];
  if(top[p]!==0x02)throw Error('rsa key'); let [el,p2]=derLen(top,p+1); let eb=top.subarray(p2,p2+el);
  const toBig=a=>{let s='';for(const x of a)s+=x.toString(16).padStart(2,'0');return BigInt('0x'+(s||'0'));};
  return {n:toBig(nb),e:toBig(eb),k:nb[0]===0?nb.length-1:nb.length};
}
function modPow(b,e,m){let r=1n;b%=m;while(e>0n){if(e&1n)r=r*b%m;b=b*b%m;e>>=1n;}return r;}
function rsaEncryptRaw(data,pem){
  const key=rsaPublicKey(pem), k=key.k; let inp=Uint8Array.from(data); if(inp.length>k)throw Error('rsa length');
  const padded=new Uint8Array(k); padded.set(inp,k-inp.length);
  let base=0n; for(const x of padded)base=(base<<8n)|BigInt(x);
  let out=modPow(base,key.e,key.n); const res=new Uint8Array(k);
  for(let i=k-1;i>=0;i--){res[i]=Number(out&255n);out>>=8n;}
  return res;
}

  // LX synchronous string digest for legacy script interoperability.
  const lxMd5=(()=>{
    const module={exports:{}},define=undefined;
    /* blueimp-md5 2.19.0
MIT License

Copyright © 2011 Sebastian Tschan, https://blueimp.net

Permission is hereby granted, free of charge, to any person obtaining a copy of
this software and associated documentation files (the "Software"), to deal in
the Software without restriction, including without limitation the rights to
use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of
the Software, and to permit persons to whom the Software is furnished to do so,
subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS
FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR
COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER
IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN
CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
    */
    !function(n){"use strict";function d(n,t){var r=(65535&n)+(65535&t);return(n>>16)+(t>>16)+(r>>16)<<16|65535&r}function f(n,t,r,e,o,u){return d((u=d(d(t,n),d(e,u)))<<o|u>>>32-o,r)}function l(n,t,r,e,o,u,c){return f(t&r|~t&e,n,t,o,u,c)}function g(n,t,r,e,o,u,c){return f(t&e|r&~e,n,t,o,u,c)}function v(n,t,r,e,o,u,c){return f(t^r^e,n,t,o,u,c)}function m(n,t,r,e,o,u,c){return f(r^(t|~e),n,t,o,u,c)}function c(n,t){var r,e,o,u;n[t>>5]|=128<<t%32,n[14+(t+64>>>9<<4)]=t;for(var c=1732584193,f=-271733879,i=-1732584194,a=271733878,h=0;h<n.length;h+=16)c=l(r=c,e=f,o=i,u=a,n[h],7,-680876936),a=l(a,c,f,i,n[h+1],12,-389564586),i=l(i,a,c,f,n[h+2],17,606105819),f=l(f,i,a,c,n[h+3],22,-1044525330),c=l(c,f,i,a,n[h+4],7,-176418897),a=l(a,c,f,i,n[h+5],12,1200080426),i=l(i,a,c,f,n[h+6],17,-1473231341),f=l(f,i,a,c,n[h+7],22,-45705983),c=l(c,f,i,a,n[h+8],7,1770035416),a=l(a,c,f,i,n[h+9],12,-1958414417),i=l(i,a,c,f,n[h+10],17,-42063),f=l(f,i,a,c,n[h+11],22,-1990404162),c=l(c,f,i,a,n[h+12],7,1804603682),a=l(a,c,f,i,n[h+13],12,-40341101),i=l(i,a,c,f,n[h+14],17,-1502002290),c=g(c,f=l(f,i,a,c,n[h+15],22,1236535329),i,a,n[h+1],5,-165796510),a=g(a,c,f,i,n[h+6],9,-1069501632),i=g(i,a,c,f,n[h+11],14,643717713),f=g(f,i,a,c,n[h],20,-373897302),c=g(c,f,i,a,n[h+5],5,-701558691),a=g(a,c,f,i,n[h+10],9,38016083),i=g(i,a,c,f,n[h+15],14,-660478335),f=g(f,i,a,c,n[h+4],20,-405537848),c=g(c,f,i,a,n[h+9],5,568446438),a=g(a,c,f,i,n[h+14],9,-1019803690),i=g(i,a,c,f,n[h+3],14,-187363961),f=g(f,i,a,c,n[h+8],20,1163531501),c=g(c,f,i,a,n[h+13],5,-1444681467),a=g(a,c,f,i,n[h+2],9,-51403784),i=g(i,a,c,f,n[h+7],14,1735328473),c=v(c,f=g(f,i,a,c,n[h+12],20,-1926607734),i,a,n[h+5],4,-378558),a=v(a,c,f,i,n[h+8],11,-2022574463),i=v(i,a,c,f,n[h+11],16,1839030562),f=v(f,i,a,c,n[h+14],23,-35309556),c=v(c,f,i,a,n[h+1],4,-1530992060),a=v(a,c,f,i,n[h+4],11,1272893353),i=v(i,a,c,f,n[h+7],16,-155497632),f=v(f,i,a,c,n[h+10],23,-1094730640),c=v(c,f,i,a,n[h+13],4,681279174),a=v(a,c,f,i,n[h],11,-358537222),i=v(i,a,c,f,n[h+3],16,-722521979),f=v(f,i,a,c,n[h+6],23,76029189),c=v(c,f,i,a,n[h+9],4,-640364487),a=v(a,c,f,i,n[h+12],11,-421815835),i=v(i,a,c,f,n[h+15],16,530742520),c=m(c,f=v(f,i,a,c,n[h+2],23,-995338651),i,a,n[h],6,-198630844),a=m(a,c,f,i,n[h+7],10,1126891415),i=m(i,a,c,f,n[h+14],15,-1416354905),f=m(f,i,a,c,n[h+5],21,-57434055),c=m(c,f,i,a,n[h+12],6,1700485571),a=m(a,c,f,i,n[h+3],10,-1894986606),i=m(i,a,c,f,n[h+10],15,-1051523),f=m(f,i,a,c,n[h+1],21,-2054922799),c=m(c,f,i,a,n[h+8],6,1873313359),a=m(a,c,f,i,n[h+15],10,-30611744),i=m(i,a,c,f,n[h+6],15,-1560198380),f=m(f,i,a,c,n[h+13],21,1309151649),c=m(c,f,i,a,n[h+4],6,-145523070),a=m(a,c,f,i,n[h+11],10,-1120210379),i=m(i,a,c,f,n[h+2],15,718787259),f=m(f,i,a,c,n[h+9],21,-343485551),c=d(c,r),f=d(f,e),i=d(i,o),a=d(a,u);return[c,f,i,a]}function i(n){for(var t="",r=32*n.length,e=0;e<r;e+=8)t+=String.fromCharCode(n[e>>5]>>>e%32&255);return t}function a(n){var t=[];for(t[(n.length>>2)-1]=void 0,e=0;e<t.length;e+=1)t[e]=0;for(var r=8*n.length,e=0;e<r;e+=8)t[e>>5]|=(255&n.charCodeAt(e/8))<<e%32;return t}function e(n){for(var t,r="0123456789abcdef",e="",o=0;o<n.length;o+=1)t=n.charCodeAt(o),e+=r.charAt(t>>>4&15)+r.charAt(15&t);return e}function r(n){return unescape(encodeURIComponent(n))}function o(n){return i(c(a(n=r(n)),8*n.length))}function u(n,t){return function(n,t){var r,e=a(n),o=[],u=[];for(o[15]=u[15]=void 0,16<e.length&&(e=c(e,8*n.length)),r=0;r<16;r+=1)o[r]=909522486^e[r],u[r]=1549556828^e[r];return t=c(o.concat(a(t)),512+8*t.length),i(c(u.concat(t),640))}(r(n),r(t))}function t(n,t,r){return t?r?u(t,n):e(u(t,n)):r?o(n):e(o(n))}"function"==typeof define&&define.amd?define(function(){return t}):"object"==typeof module&&module.exports?module.exports=t:n.md5=t}(this);
    return (value,key)=>{
      if(typeof value!=='string')throw TypeError('md5 requires a string');
      return key==null ? module.exports(value) : module.exports(value,String(key));
    };
  })();
  const asBuffer = bytes => {
    const b = bytes instanceof Uint8Array ? bytes : new Uint8Array(bytes || []);
    if (!Object.prototype.hasOwnProperty.call(b, 'toString') || b.toString === Object.prototype.toString) {
      Object.defineProperty(b, 'toString', { value: encoding => buffer.bufToString(b, encoding), configurable: true });
    }
    return b;
  };
  const ssafeBuffer = {
    from: (value, enc) => asBuffer(buffer.from(value, enc)), bufToString: buffer.bufToString, isBuffer: v => v instanceof Uint8Array,
    alloc: (n, fill) => { const b = new Uint8Array(Math.max(0, Number(n) || 0)); if (fill !== undefined) b.fill(typeof fill === 'number' ? fill & 255 : (cxToBytes(fill)[0] || 0)); return asBuffer(b); },
    allocUnsafe: n => asBuffer(new Uint8Array(Math.max(0, Number(n) || 0))),
    concat: (list) => { const parts = Array.from(list || []).map(v => cxToBytes(v)); const total = parts.reduce((n, p) => n + p.length, 0); const r = new Uint8Array(total); let off = 0; for (const p of parts) { r.set(p, off); off += p.length; } return asBuffer(r); },
    byteLength: v => cxToBytes(v).length
  };
  const cxToBytes = (v, enc) => {
    if (v == null) return new Uint8Array(0);
    if (typeof v === 'string') {
      if (enc === 'base64') return unb64(v);
      if (enc === 'hex') return unhex(v);
      if (enc === 'latin1' || enc === 'binary') return Uint8Array.from(v, c => c.charCodeAt(0) & 255);
      return utf8(v);
    }
    if (v.bytes instanceof Uint8Array) return v.bytes;
    if (v instanceof ArrayBuffer) return new Uint8Array(v);
    if (ArrayBuffer.isView(v)) return new Uint8Array(v.buffer, v.byteOffset, v.byteLength);
    if (Array.isArray(v)) return Uint8Array.from(v, x => Number(x) & 255);
    if (typeof v === 'object' && typeof v.toString === 'function' && v.toString !== Object.prototype.toString) return utf8(String(v));
    return utf8(String(v));
  };
  const cxRnd = n => { n = Number(n) || 0; const b = new Uint8Array(Math.max(0, Math.min(1048576, n))); for (let i = 0; i < b.length; i += 65536) crypto.getRandomValues(b.subarray(i, Math.min(b.length, i + 65536))); return b; };
  const lxCryptoApi = {
    aesEncrypt(buffer, mode, key, iv) {
      const m = String(mode || 'cbc').toLowerCase();
      const k = cxToBytes(key);
      if (![16, 24, 32].includes(k.length)) throw Error('aes key');
      return asBuffer(aesEncrypt(cxToBytes(buffer), k, m === 'cbc' ? cxToBytes(iv) : null, m === 'cbc' ? 'cbc' : 'ecb'));
    },
    rsaEncrypt(buffer, key) {
      const pem = typeof key === 'string' ? key : fromUtf8(cxToBytes(key));
      return asBuffer(rsaEncryptRaw(cxToBytes(buffer), pem));
    },
    randomBytes(size) { return asBuffer(cxRnd(size)); },
    md5(str) { return lxMd5(String(str)); }
  };
  const cxEnc = {
    Hex: { parse: s => cxWord(unhex(String(s || ''))), stringify: w => hex(cxToBytes(w)) },
    Base64: { parse: s => cxWord(unb64(String(s || ''))), stringify: w => b64(cxToBytes(w)) },
    Utf8: { parse: s => cxWord(utf8(String(s || ''))), stringify: w => fromUtf8(cxToBytes(w)) },
    Latin1: { parse: s => cxWord(Uint8Array.from(String(s || ''), c => c.charCodeAt(0) & 255)), stringify: w => Array.from(cxToBytes(w), x => String.fromCharCode(x)).join('') }
  };
  function cxWord(bytes) {
    const b = cxToBytes(bytes);
    const words = [];
    for (let i = 0; i < b.length; i++) words[i >>> 2] = (words[i >>> 2] | 0) | (b[i] << (24 - (i % 4) * 8));
    const w = { bytes: b, sigBytes: b.length, words };
    w.toString = encoder => {
      if (encoder && typeof encoder.stringify === 'function') return encoder.stringify(w);
      return hex(b);
    };
    w.clone = () => cxWord(new Uint8Array(b));
    w.concat = other => {
      const o = cxToBytes(other); const r = new Uint8Array(b.length + o.length); r.set(b); r.set(o, b.length); return cxWord(r);
    };
    return w;
  }
  const cxMsg = v => typeof v === 'string' ? v : fromUtf8(cxToBytes(v));
  const cxHashWord = fn => v => cxWord(fn(cxToBytes(v)));
  const cryptoJs = {
    enc: cxEnc,
    lib: { WordArray: { create: v => cxWord(v) } },
    mode: { CBC: { name: 'CBC' }, ECB: { name: 'ECB' } },
    pad: { Pkcs7: { name: 'Pkcs7' }, NoPadding: { name: 'NoPadding' } },
    MD5: v => cxWord(unhex(lxMd5(cxMsg(v)))),
    SHA1: cxHashWord(sha1), SHA256: cxHashWord(sha256), SHA224: cxHashWord(sha256), SHA512: cxHashWord(sha256),
    HmacSHA1: (m, k) => cxWord(hmac(sha1, cxToBytes(k), cxToBytes(m))),
    HmacSHA256: (m, k) => cxWord(hmac(sha256, cxToBytes(k), cxToBytes(m))),
    HmacMD5: (m, k) => cxWord(unhex(lxMd5(cxMsg(m), cxMsg(k)))),
    AES: {
      encrypt(message, key, cfg) {
        cfg = cfg || {};
        const data = cxToBytes(message);
        const k = cxToBytes(key);
        const mode = cfg.mode === cryptoJs.mode.ECB ? 'ecb' : 'cbc';
        const iv = mode === 'cbc' ? cxToBytes(cfg.iv || new Uint8Array(16)) : null;
        const out = aesEncrypt(data, k, iv, mode);
        const c = { ciphertext: cxWord(out), key: cxWord(k), iv: iv ? cxWord(iv) : null, salt: null };
        c.toString = encoder => encoder && typeof encoder.stringify === 'function' ? encoder.stringify(c.ciphertext) : b64(out);
        return c;
      },
      decrypt(cipher, key, cfg) {
        cfg = cfg || {};
        const raw = typeof cipher === 'string' ? unb64(cipher) : cxToBytes(cipher.ciphertext || cipher);
        const k = cxToBytes(key); const mode = cfg.mode === cryptoJs.mode.ECB ? 'ecb' : 'cbc';
        const iv = mode === 'cbc' ? cxToBytes(cfg.iv || new Uint8Array(16)) : null;
        return cxWord(aesDecrypt(raw, k, iv, mode));
      }
    }
  };
  cryptoJs.default = cryptoJs;
  function cxCreateHash(alg) {
    const name = String(alg || 'md5').toLowerCase().replace(/^sha-?/, 'sha');
    const chunks = [];
    return {
      update(data, enc) { chunks.push(cxToBytes(data, enc)); return this; },
      digest(enc) {
        const all = concat(...chunks);
        const out = name === 'sha1' ? sha1(all) : (name === 'sha256' || name === 'sha224') ? sha256(all) : unhex(lxMd5(fromUtf8(all)));
        if (enc === 'hex') return hex(out);
        if (enc === 'base64') return b64(out);
        return asBuffer(out);
      }
    };
  }
  function cxCreateHmac(alg, key) {
    const name = String(alg || 'sha1').toLowerCase().replace(/^sha-?/, 'sha');
    const chunks = [];
    return {
      update(data, enc) { chunks.push(cxToBytes(data, enc)); return this; },
      digest(enc) {
        const all = concat(...chunks); const k = cxToBytes(key);
        const out = name === 'sha256' ? hmac(sha256, k, all) : name === 'md5' ? unhex(lxMd5(fromUtf8(all), fromUtf8(k))) : hmac(sha1, k, all);
        if (enc === 'hex') return hex(out);
        if (enc === 'base64') return b64(out);
        return asBuffer(out);
      }
    };
  }
  const nodeCrypto = {
    createHash: cxCreateHash, createHmac: cxCreateHmac,
    randomBytes: n => asBuffer(cxRnd(n)),
    createCipheriv(alg, key, iv) {
      const mode = /ecb/i.test(alg) ? 'ecb' : 'cbc'; const k = cxToBytes(key); const ivb = cxToBytes(iv); const chunks = [];
      return {
        setAutoPadding() { return this; },
        update(data, enc) { chunks.push(cxToBytes(data, enc)); return this; },
        final(enc) { const out = aesEncrypt(concat(...chunks), k, mode === 'cbc' ? ivb : null, mode); return enc === 'hex' ? hex(out) : enc === 'base64' ? b64(out) : asBuffer(out); }
      };
    }
  };
  nodeCrypto.default = nodeCrypto;
  function cxQsStringify(obj, prefix) {
    if (obj == null) return '';
    if (typeof obj !== 'object') return encodeURIComponent(prefix || '') + '=' + encodeURIComponent(String(obj));
    const out = [];
    for (const k of Object.keys(obj)) {
      const v = obj[k]; if (v == null) continue;
      const key = prefix ? prefix + '[' + k + ']' : k;
      if (Array.isArray(v)) v.forEach((x, i) => out.push(cxQsStringify(x, prefix ? key + '[' + i + ']' : k + '[]')));
      else if (typeof v === 'object') out.push(cxQsStringify(v, key));
      else out.push(encodeURIComponent(key) + '=' + encodeURIComponent(String(v)));
    }
    return out.join('&');
  }
  const cxQs = {
    stringify: obj => cxQsStringify(obj, ''),
    parse: str => {
      const out = {}; String(str || '').replace(/^\?/, '').split('&').forEach(p => {
        if (!p) return; const i = p.indexOf('='); const k = decodeURIComponent((i < 0 ? p : p.slice(0, i)).replace(/\+/g, ' ')); const v = decodeURIComponent((i < 0 ? '' : p.slice(i + 1)).replace(/\+/g, ' '));
        if (k in out) { if (!Array.isArray(out[k])) out[k] = [out[k]]; out[k].push(v); } else out[k] = v;
      }); return out;
    }
  };
  const heDecode = s => { try { const ta = document.createElement('textarea'); ta.innerHTML = String(s == null ? '' : s); return ta.value; } catch (_) { return String(s == null ? '' : s); } };
  const heEncode = s => String(s == null ? '' : s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;').replace(/'/g, '&#39;');
  const heApi = { decode: heDecode, encode: heEncode }; heApi.default = heApi;
  function dayjs(value) {
    const d = value instanceof Date ? new Date(value.getTime()) : value == null ? new Date() : new Date(value);
    const pad = (n, l) => String(Math.abs(Math.floor(n))).padStart(l, '0');
    const api = {
      toDate: () => new Date(d.getTime()), valueOf: () => d.getTime(), unix: () => Math.floor(d.getTime() / 1000),
      year: () => d.getFullYear(), month: () => d.getMonth(), date: () => d.getDate(), hour: () => d.getHours(), minute: () => d.getMinutes(), second: () => d.getSeconds(),
      format(fmt) {
        return String(fmt || 'YYYY-MM-DDTHH:mm:ssZ').replace(/\[([^\]]*)]|YYYY|YY|MM|M|DD|D|HH|H|mm|m|ss|s|SSS|A|a/g, (m, lit) => {
          if (lit != null) return lit;
          switch (m) {
            case 'YYYY': return String(d.getFullYear()); case 'YY': return pad(d.getFullYear() % 100, 2);
            case 'MM': return pad(d.getMonth() + 1, 2); case 'M': return String(d.getMonth() + 1);
            case 'DD': return pad(d.getDate(), 2); case 'D': return String(d.getDate());
            case 'HH': return pad(d.getHours(), 2); case 'H': return String(d.getHours());
            case 'mm': return pad(d.getMinutes(), 2); case 'm': return String(d.getMinutes());
            case 'ss': return pad(d.getSeconds(), 2); case 's': return String(d.getSeconds());
            case 'SSS': return pad(d.getMilliseconds(), 3);
            case 'A': return d.getHours() < 12 ? 'AM' : 'PM'; case 'a': return d.getHours() < 12 ? 'am' : 'pm';
            default: return m;
          }
        });
      },
      add(n, unit) { const x = new Date(d.getTime()); const u = String(unit || 'ms').toLowerCase(); n = Number(n) || 0; if (u.startsWith('day')) x.setDate(x.getDate() + n); else if (u.startsWith('hour')) x.setHours(x.getHours() + n); else if (u.startsWith('min')) x.setMinutes(x.getMinutes() + n); else if (u.startsWith('month')) x.setMonth(x.getMonth() + n); else if (u.startsWith('year')) x.setFullYear(x.getFullYear() + n); else x.setSeconds(x.getSeconds() + n); return dayjs(x); },
      isBefore(o) { return d.getTime() < new Date(o instanceof Date ? o : o && o.toDate ? o.toDate() : o).getTime(); },
      isAfter(o) { return d.getTime() > new Date(o instanceof Date ? o : o && o.toDate ? o.toDate() : o).getTime(); },
      startOf(u) { const x = new Date(d.getTime()); u = String(u || 'day'); if (u.startsWith('year')) { x.setMonth(0); x.setDate(1); x.setHours(0, 0, 0, 0); } else if (u.startsWith('month')) { x.setDate(1); x.setHours(0, 0, 0, 0); } else if (u.startsWith('day')) { x.setHours(0, 0, 0, 0); } return dayjs(x); }
    };
    api.subtract = (n, u) => api.add(-Number(n || 0), u);
    return api;
  }
  dayjs.unix = sec => dayjs(Number(sec) * 1000);
  dayjs.extend = () => dayjs; dayjs.default = dayjs;
  function cxCheerioLoad(html) {
    const doc = new DOMParser().parseFromString(String(html == null ? '' : html), 'text/html');
    const normEl = x => x && x.nodes ? x.nodes : x;
    const wrap = nodes => {
      const arr = Array.from(nodes || []).filter(Boolean);
      const api = { length: arr.length, nodes: arr };
      api.get = i => i == null ? arr.slice() : arr[Number(i) < 0 ? arr.length + Number(i) : Number(i)];
      api.toArray = () => arr.slice();
      api.first = () => wrap(arr.slice(0, 1));
      api.last = () => wrap(arr.slice(-1));
      api.eq = i => wrap(arr.slice(Number(i), Number(i) + 1));
      api.each = fn => { arr.forEach((n, i) => fn.call(api, i, n)); return api; };
      api.map = fn => { const out = []; arr.forEach((n, i) => { const v = fn.call(api, i, n); if (v != null) out.push(v); }); return { toArray: () => out, get: i => i == null ? out : out[Number(i)], length: out.length }; };
      api.text = () => arr.map(n => n.textContent || '').join('');
      api.html = () => arr.length ? arr.map(n => n.innerHTML || '').join('') : '';
      api.attr = n => { if (n == null) return undefined; if (arr[0] && arr[0].getAttribute) { const v = arr[0].getAttribute(n); return v == null ? undefined : v; } return undefined; };
      api.prop = n => { const el = arr[0]; if (!el) return undefined; if (n === 'tagName' || n === 'nodeName') return (el.tagName || '').toUpperCase(); if (n === 'href' || n === 'src') return el.getAttribute ? el.getAttribute(n) || '' : ''; return el[n]; };
      api.val = () => { const el = arr[0]; return el ? (el.value != null ? el.value : el.getAttribute && el.getAttribute('value') || '') : undefined; };
      api.children = sel => { const out = []; arr.forEach(n => { if (n.children) for (const c of n.children) if (!sel || (c.matches && c.matches(sel))) out.push(c); }); return wrap(out); };
      api.find = sel => { const out = []; arr.forEach(n => { if (n.querySelectorAll) for (const c of n.querySelectorAll(sel)) out.push(c); }); return wrap(out); };
      api.filter = sel => wrap(arr.filter(n => { if (typeof sel === 'function') return sel.call(api, 0, n); if (!sel) return true; return n.matches ? n.matches(sel) : false; }));
      api.hasClass = c => !!(arr[0] && arr[0].classList && arr[0].classList.contains(c));
      api.next = () => wrap(arr.map(n => n.nextElementSibling).filter(Boolean));
      api.parent = () => wrap(arr.map(n => n.parentElement).filter(Boolean));
      return api;
    };
    const $ = (sel, ctx) => {
      if (sel && typeof sel === 'object') return wrap([normEl(sel)]);
      if (typeof sel === 'string' && /^\s*</.test(sel)) return wrap(new DOMParser().parseFromString(sel, 'text/html').body.children);
      const root = ctx ? (ctx.nodes ? ctx.nodes[0] : ctx) : doc;
      try { return wrap(root.querySelectorAll(String(sel || ''))); } catch (_) { return wrap([]); }
    };
    $.html = () => doc.documentElement ? doc.documentElement.outerHTML : '';
    $.root = () => wrap([doc.documentElement]);
    $.text = () => doc.documentElement ? doc.documentElement.textContent || '' : '';
    $.load = cxCheerioLoad;
    return $;
  }
  const cheerioApi = { load: cxCheerioLoad }; cheerioApi.default = cheerioApi;
  const cxRequire = name => {
    const n = String(name || '').replace(/^node:/, '');
    if (n === 'axios') return axiosApi();
    if (n === 'buffer') return { Buffer: ssafeBuffer };
    if (n === 'crypto-js') return cryptoJs;
    if (n === 'crypto') return nodeCrypto;
    if (n === 'cheerio') return cheerioApi;
    if (n === 'dayjs') return dayjs;
    if (n === 'he') return heApi;
    if (n === 'qs') return cxQs;
    if (n === 'url') return { URL, URLSearchParams };
    throw Error('external module');
  };

  const lx = {currentScriptInfo,env:'mobile',version:'2.0.0',EVENT_NAMES:events,request,
    on:(key,fn)=>{handlers[key]=fn},send:async(key,data)=>{if(key===events.inited)init=data||{}},utils:{buffer:Object.assign({},ssafeBuffer),crypto:lxCryptoApi}};
  try {
    window.lx = lx;
    Function('module','exports','lx','require','Buffer',code)(module,module.exports,lx,cxRequire,ssafeBuffer);
    const levels=xs=>{
      if(typeof xs==='string')return xs.trim().split(/[,|\s]+/).filter(Boolean);
      if(Array.isArray(xs))return xs.map(x=>typeof x==='string'?x:x?.type??x?.quality??x?.key).filter(Boolean);
      if(xs && typeof xs==='object')return Object.keys(xs).filter(k=>![false,0,null,'false','0'].includes(xs[k]));
      return xs;
    };
    const actions=cap=>cap?.actions==null?null:levels(cap.actions);
    const supports=(cap,action)=> {
      const flags=actions(cap);
      return flags==null?action==='musicUrl':Array.isArray(flags)&&flags.includes(action);
    };
    const describe=(obj,declared,allowed)=>{
      const supported=xs=>Array.isArray(levels(xs))?allowed.filter(x=>levels(xs).includes(x)):[];
      const explicit=obj.downloadQualities??obj.downloadQualitys;
      const restrictions=[obj.downloadQualities,obj.downloadQualitys].filter(x=>x!=null);
      const play=supported(declared);
      const blocked = [obj.download, obj.supportDownload, obj.allowDownload, obj.canDownload]
        .some(v=>v===false||v===0||v==='false'||v==='0') || obj.noDownload===true || obj.disableDownload===true;
      const save=blocked?[]:explicit==null?null:play.filter(x=>restrictions.every(xs=>xs && (typeof xs==='object'||typeof xs==='string') && supported(xs).includes(x)));
      return {play,save};
    };
    const lyrics=result=>{
      const text=x=>typeof x==='string' && x.length<=65536 && !/^\s*(https?:|<html|<!doctype)/i.test(x)?x:'';
      const lyric=text(typeof result==='string'?result:result?.lyric||result?.rawLrc||result?.lrc);
      if(!lyric.trim())throw Error('empty lyric');
      window.out={lyric, translation:text(result?.tlyric||result?.translation),roma:text(result?.rlyric||result?.roma)};
    };
    // A provider can wrap one stream in a JSON string or singleton array.
    // Never guess among multiple recordings. Validate restrictions at every layer.
    const asserted=v=>v!=null && v!==false && v!==0 && !(typeof v==='string' && /^(?:0|false|no)?$/i.test(v.trim()));
    const missingTier=new Error('empty');
    const extract=(value,depth=0)=>{
      if(depth>5)throw Error('invalid_response');
      if(value==null)throw missingTier;
      if(typeof value==='string'){
        const s=value.trim();
        if(s.length<=16384 && /^[\[{"]/.test(s))return extract(JSON.parse(s),depth+1);
        if(!s)throw missingTier;
        if(s.length>4096)throw Error('invalid_response');
        const issue=serviceIssue(s);
        if(issue==='empty')throw missingTier;
        if(issue)throw Error(issue);
        return s;
      }
      if(typeof value!=='object')throw Error('empty');
      if(['isTrial','is_trial','preview','trial','isPreview','is_preview','freeTrialInfo'].some(key=>asserted(value[key])))throw Error('preview');
      for(const h of [value.headers,value.header]){
        if(h && (typeof h!=='object'||Object.values(h).some(v=>v!=null && v!=='')))throw Error('headers');
      }
      if(value.userAgent)throw Error('headers');
      for(const field of ['code','status','statusCode']){
        const code=String(value[field]??'');
        if(['401','403'].includes(code))throw Error('denied');
        if(code==='429')throw Error('rate_limit');
      }
      if(value.success===false || value.error || value.message || value.msg){
        const issue=serviceIssue(value.message||value.msg||value.error);
        if(issue==='empty')throw missingTier;
        if(issue)throw Error(issue);
        if(value.success===false || value.error)throw Error('invalid_response');
      }
      if(Array.isArray(value)){
        if(value.length!==1)throw Error('empty');
        return extract(value[0],depth+1);
      }
      const fields=['url','musicUrl','playUrl','music_url','play_url','audioUrl','audio_url','src',
        'playURL','musicURL','audioURL','streamUrl','stream_url','streamURL','songUrl','song_url','listenUrl','listen_url','data','result','body','response'];
      for(const k of fields){
        const v=value[k];
        if(v==null || v==='' || typeof v==='number' || typeof v==='boolean')continue;
        if(typeof v==='string' && !/^\s*(?:https?:\/\/|[\[{"])/i.test(v))continue;
        // Some wrappers include an empty data object before their actual result.
        // Never skip an ambiguous list, preview marker or required header.
        if(typeof v==='object'&&!Array.isArray(v)&&Object.keys(v).length===0)continue;
        return extract(v,depth+1);
      }
      // A nonempty status object isn't evidence that a different quality exists.
      const blank=fields.some(k=>Object.prototype.hasOwnProperty.call(value,k) && (value[k]===null || value[k]===''));
      if(blank && Object.keys(value).every(k=>fields.includes(k)))throw missingTier;
      throw Error('invalid_response');
    };
    const resolveTier=async(types,defaults,request)=>{
      const order=Array.isArray(track.playOrder)?track.playOrder:defaults;
      const options=quality?[quality]:order.filter(t=>types.includes(t));
      if(!options.length)throw Error('unsupported_source');
      const fetchTier=async type=>{
        const reply=await request(type);
        return extract(reply);
      };
      // Fallback only for a clear miss during automatic playback. Explicit
      // quality, manual tests and saves must never be silently relabelled.
      try{return await fetchTier(options[0])}
      catch(e){
        const why=serviceIssue(typeof e==='string'?e:e?.message);
        if(quality || !Array.isArray(track.playOrder) || options.length<2 ||
           !(why==='empty' || e===missingTier))throw e;
        return fetchTier(options[1]);
      }
    };
    let r;
    if (kind === '洛雪') {
      for(let n=0;init?.status!==false&&(!init||!handlers.request)&&n<180&&typeof setTimeout==='function';n++) await new Promise(done=>setTimeout(done,40));
      if(!handlers.request||init?.status===false||(!init&&typeof setTimeout==='function'))throw Error('init');
      const aliases={qs:'qishui',tx:'qq',wy:'netease',kw:'kuwo',kg:'kugou',bodian:'bd'};
      const platform=id=>init?.sources?.[id]?id:(init?.sources?.[aliases[id]]?aliases[id]:id);
      if(probe==='all'){
        const platforms={};
        for(const id of ['wy','tx','kg','qs','kw','bodian','mg']){
          const c=init?.sources?.[platform(id)];
          if(!c || !supports(c,'musicUrl'))continue;
          platforms[id]=describe(c,c.qualitys||c.qualities,['128k','320k','flac','flac24bit']);
        }
        window.out={platforms};return;
      }
      const source=platform(track.source);
      const cap=init?.sources?.[source];
      track={...track,source};
      if(probe==='lyric'){
        if(!supports(cap,'lyric'))throw Error('unsupported_source');
        lyrics(await handlers.request({source:track.source,action:'lyric',info:{musicInfo:track}}));return;
      }
      if(init?.sources&&(!cap||!supports(cap,'musicUrl')))throw Error('unsupported_source');
      const types=levels(cap?.qualitys||cap?.qualities||['320k']);
      if(!Array.isArray(types)) throw Error('unsupported_source');
      if(probe && probe!=='lyric'){window.out={qualities:types.filter(t=>['128k','320k','flac','flac24bit'].includes(t))};return}
      if(quality && !types.includes(quality)) throw Error('unsupported_source');
      const order=track.preferred==='hires'?['flac24bit','flac','320k','128k']:
        track.preferred==='lossless'?['flac','320k','flac24bit','128k']:
        track.preferred==='standard'?['128k','320k','flac','flac24bit']:['320k','128k','flac','flac24bit'];
      r=await resolveTier(types,order,type=>handlers.request({source:track.source,action:'musicUrl',info:{musicInfo:track,type}}));
    } else {
      const plugin = module.exports.default || module.exports;
      const types=levels(plugin.supportedQualities||plugin.qualities||plugin.qualitys||['standard']);
      if((probe==='lyric'?typeof plugin.getLyric!=='function':typeof plugin.getMediaSource!=='function')||!Array.isArray(types))throw Error('unsupported_source');
      if(probe==='all'){
        window.out={platforms:{mf:describe(plugin,plugin.supportedQualities||plugin.qualities||plugin.qualitys,['low','standard','high','super'])}};return;
      }
      if(probe && probe!=='lyric'){window.out={qualities:types.filter(t=>['low','standard','high','super'].includes(t))};return}
      if(quality&&!types.includes(quality))throw Error('unsupported_source');
      let picked = {...track,platform:plugin.platform||track.source};
      if (typeof plugin.search === 'function') {
        const result=await plugin.search(track.title + ' ' + track.artist,1,'music');
        const list=[result,result?.data,result?.data?.list,result?.list,result?.data?.songs,result?.songs,result?.data?.musicList,result?.musicList,result?.data?.items,result?.items,result?.data?.music?.list,result?.music?.list].find(x=>Array.isArray(x)&&x.length)||[];
        const norm = x=>String(x||'').normalize('NFKC').replace(/\s/g,'').toLowerCase();
        const seconds = t=>{
          if(t.durationMs!=null && t.duration==null && t.interval==null)return Number(t.durationMs)/1000;
          const d=t.duration??t.interval;
          if(typeof d==='string' && /^\d+:[0-5]\d:[0-5]\d$/.test(d))
            return d.split(':').reduce((n,x)=>n*60+Number(x),0);
          if(typeof d==='string'&&/^\d+:[0-5]\d$/.test(d))return Number(d.split(':')[0])*60+Number(d.split(':')[1]);
          return d>10000?d/1000:Number(d);
        };
        const label=v=>typeof v==='string'?v:v?.name??v?.title;
        const artist=t=>{
          const who=t.artist||t.singer||t.author||t.artists||t.singers||t.artistName||t.singerName;
          return norm(Array.isArray(who)?who.map(label).join('/'):label(who));
        };
        const album=t=>norm(label(t.album??t.albumName));
        const matches = list.filter(t=>t && norm(track.title) && norm(t.title??t.name??t.songName)===norm(track.title) && artist(track) && artist(t)===artist(track) && seconds(t)>0 && track.duration>0 && Math.abs(seconds(t)-track.duration)<=2.5);
        // A matching album can narrow ambiguous hits only when it identifies one recording.
        const versions=t=>[...new Set((String(label(t.album??t.albumName)||'').normalize('NFKC').toLowerCase()
          .match(/\b(?:live|dj|remix|acoustic|instrumental|cover|demo|remastered?|slowed)\b|现场|翻唱|伴奏|纯音乐|演唱会|加速|慢版|重制|混音|清唱|变调|串烧|伴唱/g)||[]))].sort().join('|');
        const exact=matches.filter(t=>album(track)&&album(t)===album(track));
        const compatible=matches.filter(t=>versions(t)===versions(track));
        picked=exact.length===1 ? exact[0] : exact.length===0 && compatible.length===1 ? compatible[0] : null;
        if (!picked) throw Error('different recording');
      }
      if(probe==='lyric'){lyrics(await plugin.getLyric(picked));return}
      const order=['lossless','hires'].includes(track.preferred)?['super','high','standard','low']:
        ['higher','exhigh'].includes(track.preferred)?['high','standard','super','low']:['standard','low','high','super'];
      r=await resolveTier(types,order,type=>plugin.getMediaSource(picked,type));
    }
    window.out={url:r};
  } catch (e) {
    const reason=e instanceof SyntaxError ? (seq?'invalid_response':'syntax') :
      e instanceof ReferenceError ? 'missing_api' : String(e?.message||'script').slice(0,64);
    // Map only explicit missing-track signals. Keep permission, rate and network errors terminal.
    const msg=String(typeof e==='string'?e:e?.message||'').trim();
    const issue=serviceIssue(msg);
    if(issue)window.out={error:true,reason:issue};
    else if(!seq && probe==='all' && e instanceof TypeError)window.out={error:true,reason:'init_api'};
    else if(/^(?:timeout|timed out|请求超时|网络超时)$/i.test(msg))
      window.out={error:true,reason:'timeout'};
    else if(!seq && probe==='all' && reason==='script')window.out={error:true,reason:'init'};
    else window.out={error:true,reason};
  }
}

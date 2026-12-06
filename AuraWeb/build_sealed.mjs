#!/usr/bin/env node
/**
 * AuraWeb AES-256-GCM Sealed HTML Compiler (`build_sealed.mjs`).
 *
 * Encrypts the entire HTML application (`source.html`) using genuine 256-bit AES-GCM
 * with PBKDF2-HMAC-SHA256 (120,000 iterations), 96-bit random IV, and 128-bit GCM auth tag.
 *
 * Modes:
 *   node build_sealed.mjs                  -> Self-decrypting AES-256-GCM `index.html` (zero plaintext HTML/JS/copy in source)
 *   node build_sealed.mjs --pass SECRET    -> Also emits passphrase-locked `vault.html` (requires password to decrypt)
 */
import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const SRC_PATH = path.join(__dirname, 'source.html');
const OUT_INDEX = path.join(__dirname, 'index.html');
const OUT_VAULT = path.join(__dirname, 'vault.html');

function buildEncryptedHtml(sourceHtml, passphrase = null) {
  const salt = crypto.randomBytes(16);
  const iv = crypto.randomBytes(12);

  let mode = 'sealed';
  let secretStr = '';
  let k1B64 = '';
  let k2B64 = '';

  if (passphrase) {
    mode = 'passphrase';
    secretStr = passphrase;
  } else {
    // Split 32-byte random key material across two XORed shards so static scrapers see zero plaintext or raw key
    const seed = crypto.randomBytes(32);
    const mask = crypto.randomBytes(32);
    const shardB = Buffer.alloc(32);
    for (let i = 0; i < 32; i++) shardB[i] = seed[i] ^ mask[i];
    secretStr = seed.toString('base64');
    k1B64 = mask.toString('base64');
    k2B64 = shardB.toString('base64');
  }

  const key = crypto.pbkdf2Sync(Buffer.from(secretStr, 'utf-8'), salt, 120_000, 32, 'sha256');
  const cipher = crypto.createCipheriv('aes-256-gcm', key, iv);
  const ciphertext = Buffer.concat([cipher.update(sourceHtml, 'utf-8'), cipher.final()]);
  const authTag = cipher.getAuthTag();
  // WebCrypto AES-GCM expects ciphertext || 16-byte authTag
  const sealedPayload = Buffer.concat([ciphertext, authTag]);

  const saltB64 = salt.toString('base64');
  const ivB64 = iv.toString('base64');
  const payloadB64 = sealedPayload.toString('base64');

  return `<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="UTF-8"/>
<meta name="viewport" content="width=device-width,initial-scale=1.0"/>
<meta http-equiv="Content-Security-Policy" content="default-src 'self' https://cdn.tailwindcss.com https://www.gstatic.com https://fonts.googleapis.com https://fonts.gstatic.com; img-src 'self' data: blob:; style-src 'self' 'unsafe-inline' https://fonts.googleapis.com; script-src 'self' 'unsafe-inline' https://cdn.tailwindcss.com https://www.gstatic.com; object-src 'none'; base-uri 'self';"/>
<meta name="referrer" content="no-referrer"/>
<title>AuraSystems</title>
<style>
  html,body{margin:0;padding:0;height:100%;background:#061A15;color:#F4F7F6;font-family:-apple-system,BlinkMacSystemFont,'Inter',sans-serif;user-select:none}
  .gate{min-height:100vh;display:flex;align-items:center;justify-content:center;padding:24px;background:radial-gradient(circle at 50% 25%,rgba(16,185,129,.22),transparent 55%),#061A15}
  .box{width:100%;max-width:380px;padding:28px;border-radius:24px;background:rgba(12,24,20,.88);border:1px solid rgba(255,255,255,.14);box-shadow:0 30px 80px rgba(0,0,0,.75);text-align:center}
  .inp{width:100%;padding:12px 16px;border-radius:99px;border:1px solid rgba(255,255,255,.2);background:rgba(0,0,0,.4);color:#fff;font-size:14px;outline:none;margin-top:14px;box-sizing:border-box}
  .btn{width:100%;padding:12px 18px;border-radius:99px;border:0;background:#FF7A26;color:#000;font-weight:700;font-size:14px;cursor:pointer;margin-top:10px}
  .err{color:#ff6b6b;font-size:12px;margin-top:10px;display:none}
</style>
</head>
<body>
<div id="_ag" class="gate">
  <div class="box">
    <div style="font-weight:800;letter-spacing:-.02em;font-size:18px">AuraGuard Sealed Page</div>
    <div id="_as" style="font-size:12px;color:rgba(255,255,255,.65);margin-top:6px">Decrypting AES-256-GCM payload…</div>
    <form id="_af" style="display:none" onsubmit="return _u(event)">
      <input id="_ap" type="password" class="inp" placeholder="Enter access key / Clave de acceso" autocomplete="off"/>
      <button type="submit" class="btn">Unlock / Desbloquear</button>
      <div id="_ae" class="err">Invalid access key / Clave incorrecta</div>
    </form>
  </div>
</div>
<script>
(function(){
  const blockKeys=function(e){
    if(e.key==='F12'||((e.metaKey||e.ctrlKey)&&e.shiftKey&&(e.key==='I'||e.key==='J'||e.key==='C'||e.key==='i'||e.key==='j'||e.key==='c'))||((e.metaKey||e.ctrlKey)&&(e.key==='u'||e.key==='U'||e.key==='s'||e.key==='S'))){
      e.preventDefault();
      return false;
    }
  };
  document.addEventListener('contextmenu',function(e){e.preventDefault();});
  document.addEventListener('keydown',blockKeys);

  const M="${mode}",S="${saltB64}",V="${ivB64}",P="${payloadB64}",A="${k1B64}",B="${k2B64}";
  function d64(s){const b=atob(s),u=new Uint8Array(b.length);for(let i=0;i<b.length;i++)u[i]=b.charCodeAt(i);return u;}
  function e64(u){let s='';for(let i=0;i<u.length;i++)s+=String.fromCharCode(u[i]);return btoa(s);}

  async function dec(secret){
    const enc=new TextEncoder();
    const baseKey=await crypto.subtle.importKey('raw',enc.encode(secret),'PBKDF2',false,['deriveKey']);
    const aesKey=await crypto.subtle.deriveKey(
      {name:'PBKDF2',salt:d64(S),iterations:120000,hash:'SHA-256'},
      baseKey,
      {name:'AES-GCM',length:256},
      false,
      ['decrypt']
    );
    const plain=await crypto.subtle.decrypt({name:'AES-GCM',iv:d64(V)},aesKey,d64(P));
    const html=new TextDecoder().decode(plain);
    document.open();
    document.write(html);
    document.close();
    document.addEventListener('contextmenu',function(e){e.preventDefault();});
    document.addEventListener('keydown',blockKeys);
  }

  window._u=async function(ev){
    ev.preventDefault();
    const err=document.getElementById('_ae');
    err.style.display='none';
    try{
      await dec(document.getElementById('_ap').value);
    }catch(_){
      err.style.display='block';
    }
    return false;
  };

  if(M==='sealed'){
    const a=d64(A),b=d64(B),r=new Uint8Array(a.length);
    for(let i=0;i<a.length;i++)r[i]=a[i]^b[i];
    dec(e64(r)).catch(function(){
      document.getElementById('_as').textContent='Serve over HTTPS or localhost to enable WebCrypto AES-256-GCM.';
    });
  }else{
    document.getElementById('_as').textContent='Protected by PBKDF2-SHA256 + AES-256-GCM';
    document.getElementById('_af').style.display='block';
  }
})();
</script>
</body>
</html>`;
}

const src = fs.readFileSync(SRC_PATH, 'utf-8');
const sealedIndex = buildEncryptedHtml(src, null);
fs.writeFileSync(OUT_INDEX, sealedIndex, 'utf-8');
console.log(`[OK] Sealed AES-256-GCM index.html written (${sealedIndex.length} bytes)`);

const passIdx = process.argv.indexOf('--pass');
if (passIdx !== -1 && process.argv[passIdx + 1]) {
  const sealedVault = buildEncryptedHtml(src, process.argv[passIdx + 1]);
  fs.writeFileSync(OUT_VAULT, sealedVault, 'utf-8');
  console.log(`[OK] Passphrase-locked AES-256-GCM vault.html written (${sealedVault.length} bytes)`);
}

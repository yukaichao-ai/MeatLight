const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const html = fs.readFileSync(path.join(__dirname,'../app/src/main/assets/index.html'),'utf8');
const script = html.match(/<script>([\s\S]*?)<\/script>/)[1].replace(/\nloadSample\(\);\s*$/, '\n');
const els = new Map();
function element(){return {style:{},classList:{toggle(){},remove(){}},addEventListener(){},getContext(){return {}}};}
function get(id){if(!els.has(id))els.set(id,element());return els.get(id);}
const context=vm.createContext({document:{getElementById:get,createElement:element,addEventListener(){}},window:{addEventListener(){}},console});
vm.runInContext(script,context);
const run = code => vm.runInContext(code,context);
const arr = x => Array.from(x);
test('sRGB 查表往返 256 个值保持一致',()=>assert.equal(run('Array.from(lin).every((v,i)=>srgb(v)===i)'),true));
test('强度为零、亮度为零时像素不变',()=>assert.equal(run('gains=[.3,5,1.2]; strength=0; ev=0; lutDirty=true; refreshLut(); tables.every(t=>t.every((v,i)=>v===i))'),true));
test('紫红参考物校正为中性灰',()=>{const rgb=arr(run('strength=1; ev=0; ref=null; setReference([215,95,208]); refreshLut(); [tables[0][215],tables[1][95],tables[2][208]]'));assert.ok(Math.max(...rgb)-Math.min(...rgb)<=2,JSON.stringify(rgb));});
test('增益限制及暗参考拒绝',()=>{assert.equal(run('setReference([220,0,225]); Math.max(...gains)<=12 && Math.min(...gains)>=.2'),true);assert.equal(run('setReference([20,20,20])'),false);});
test('自动估算及手动区域采样',()=>{const result=run(`(()=>{let im={width:80,height:80,data:new Uint8Array(80*80*4)};for(let i=0;i<im.data.length;i+=4)im.data.set([215,95,208,255],i);return [estimate(im),regionSample(im,40,40,6)]})()`);for(const item of result)assert.deepEqual(arr(item),[215,95,208]);});
test('深暗画面不自动估算参考色',()=>assert.equal(run('estimate({width:80,height:80,data:new Uint8Array(80*80*4)})'),null));
test('没有原始 JPEG 样本，也不申请网络权限',()=>{assert.ok(!html.includes('data:image/jpeg;base64,/9j/'));const manifest=fs.readFileSync(path.join(__dirname,'../app/src/main/AndroidManifest.xml'),'utf8');assert.ok(!manifest.includes('android.permission.INTERNET'));});

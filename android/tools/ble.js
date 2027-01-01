// ---------- Bluetooth (done by the Android side, see MainActivity.java and BatteryReader.java) ----------
// The page asks through NB and hears back through window.__native({t:type, ...}).
const NB=MOCK?mockNative():window.NativeBle;
const SCAN_MS=MOCK?1500:12000,SHEET_MS=MOCK?6000:60000,FRESH_MS=20000;
const isMac=id=>/^([0-9A-F]{2}:){5}[0-9A-F]{2}$/i.test(id);
const heard=new Map();          // address -> {a,name,rssi,svcs,makers,first,at}
const waits=new Map();let reqId=0; // running reads
let problem=null,fixWait=null,scanUsers=0,scanErr='',onHeard=null,onScanErr=null;

window.__native=m=>{
  if(m.t==='state'){problem=m.problem;if(m.done&&fixWait){const f=fixWait;fixWait=null;f()}render();renderSheet()}
  else if(m.t==='adv'){
    const o=heard.get(m.a)||{a:m.a,name:'',svcs:[],makers:[],first:Date.now()};
    if(m.n)o.name=m.n;if(m.r!=null)o.rssi=m.r;
    o.svcs=[...new Set([...o.svcs,...m.s.map(x=>x.toLowerCase())])];o.makers=[...new Set([...o.makers,...m.c])];o.at=Date.now();
    heard.set(m.a,o);if(onHeard)onHeard();queueSheet();
  }
  else if(m.t==='scanErr'){scanErr='Android couldn\'t start the Bluetooth scan. Turn Bluetooth off and on, then try again.';if(onScanErr)onScanErr();if(sheet)endSheetScan()}
  else if(m.t==='scanWait'){toast('Android limits how often apps may scan. Starting again in a few seconds…')}
  else if(m.t==='scanEnd'){if(sheet)endSheetScan()}
  else if(m.t==='progress'){const w=waits.get(m.id);if(w)w.progress(m.m)}
  else if(m.t==='result'){const w=waits.get(m.id);if(w){waits.delete(m.id);w.done(m)}}
  else if(m.t==='saved')toast(m.ok?'Backup saved':'The backup couldn\'t be saved');
};
// Back button: close whatever is open. Returns true when something was.
window.__back=()=>{
  if(sheet){closeSheet();return true}
  if($('pop').classList.contains('show')){$('pop').classList.remove('show');return true}
  if(editing||editingBike||addingBike){editing=null;draft=null;editingBike=null;addingBike=false;render();return true}
  if(view!=='sensors'){view='sensors';render();return true}
  return false;
};

const PROBLEMS={
  none:['danger','This phone has no Bluetooth, so it can\'t check sensors.'],
  perm:['info','To find your sensors, the app needs Android\'s permission to use Bluetooth.','Allow'],
  denied:['warn','Bluetooth isn\'t allowed for this app. Open its settings, tap Permissions, and allow Nearby devices (Location on Android 11 and older).','Open settings'],
  off:['warn','Bluetooth is switched off.','Turn on'],
  location:['warn','On Android 11 and older, Bluetooth scanning only works while Location is switched on. The app doesn\'t read your location.','Open settings']};
function bleProblem(){const p=PROBLEMS[problem];return p?[p[0],esc(p[1])+(p[2]?` <button type="button" class="pill primary inline" data-fix="1">${p[2]}</button>`:'')]:null}
function askFix(){return new Promise(r=>{if(fixWait)fixWait();fixWait=r;NB.fix()})}
// Ask for whatever is missing. Permission first, then Bluetooth itself.
async function ensureReady(){
  for(let i=0;i<3&&problem;i++){const was=problem;if(was==='none')return false;await askFix();if(problem===was||was==='denied'||was==='location')break}
  return !problem;
}

function scanOn(){scanErr='';if(scanUsers++===0)NB.startScan()}
function scanOff(){if(scanUsers>0&&--scanUsers===0)NB.stopScan()}
const sleep=ms=>new Promise(r=>setTimeout(r,ms));

const savedAt=a=>sensors.find(s=>s.id===a);
const sameName=rec=>rec.btName?[...heard.values()].filter(h=>h.name===rec.btName&&!savedAt(h.a)):[];
// Sensors from a web app backup have no Bluetooth address yet, and a few sensors change theirs.
// Both are recognised by Bluetooth name, but only when exactly one nearby sensor has that name.
function findHeard(rec,final){
  const h=heard.get(rec.id);if(h&&Date.now()-h.at<FRESH_MS)return h;
  if(isMac(rec.id)&&!final)return null;
  const c=sameName(rec).filter(x=>Date.now()-x.at<FRESH_MS);
  if(c.length!==1||sensors.some(s=>s!==rec&&!isMac(s.id)&&s.btName===rec.btName))return null;
  return final||Date.now()-c[0].first>2000?c[0]:null;
}
// Listen until every one of these sensors was heard, or the time is up.
function listen(list){
  const all=()=>list.every(r=>findHeard(r));
  if(all())return Promise.resolve();
  return new Promise(res=>{
    let iv,to;const end=()=>{clearInterval(iv);clearTimeout(to);onHeard=onScanErr=null;scanOff();res()};
    onHeard=()=>{if(all())end()};onScanErr=end;iv=setInterval(onHeard,500);to=setTimeout(end,SCAN_MS);scanOn();
  });
}
function nativeRead(addr,progress){return new Promise(done=>{const id=++reqId;waits.set(id,{progress,done});NB.read(id,addr)})}

// Give a saved sensor its current Bluetooth address, keeping its name, bikes and history.
async function relink(rec,addr){
  if(rec.id===addr)return;
  const old=rec.id;await DB.del('sensors',old);
  for(const r of readings.filter(x=>x.sensorId===old)){r.sensorId=addr;await DB.put('readings',r)}
  for(const m of [busy,errs,okLogs])if(m.has(old)){m.set(addr,m.get(old));m.delete(old)}
  if(editing===old)editing=addr;
  if(openId===old)openId=addr;
  if(histFilter===old)histFilter=addr;
  if(lastRun)for(const k of ['ok','nobatt','fail'])lastRun[k]=lastRun[k].map(x=>x===old?addr:x);
  rec.id=addr;await saveSensor(rec);
}

let notAdded=null;const okLogs=new Map();
// Everything that talks to sensors goes through this queue, one job at a time.
let queue=Promise.resolve();
const enqueue=job=>{const p=queue.then(job);queue=p.catch(()=>{});return p};

// Connect to a sensor that was heard, read it and update its record. Returns ok, nobatt or fail.
async function readOne(rec,h){
  busy.set(rec.id,'Connecting…');errs.delete(rec.id);render();
  const r=await nativeRead(h.a,m=>{if(busy.has(rec.id)){busy.set(rec.id,m);render()}});
  const log=[`Check "${rec.name}" (${rec.btName||'no Bluetooth name'}), Android app v${APP_VERSION}, ${NB.device()}`,
    h.rssi!=null?`Heard at ${h.rssi} dBm`:'Already connected to this phone',...r.log];
  busy.delete(rec.id);
  if(h.name)rec.btName=h.name;
  if(r.svcs.length){rec.services=r.svcs;if(!rec.kindSet&&rec.kind==='other')rec.kind=detectKind(rec.btName,[...r.svcs,...h.svcs])}
  for(const k of ['maker','model','firmware'])if(r.info[k])rec[k]=r.info[k];
  if(r.connected)rec.seenAt=Date.now();
  let res;
  if(r.level!=null){res='ok';rec.battery=r.level;rec.checkedAt=Date.now();okLogs.set(rec.id,log)}
  else{
    res=r.connected?'nobatt':'fail';
    errs.set(rec.id,{at:Date.now(),log,missing:r.missing,msg:r.missing?'Connected, but this sensor doesn\'t offer the standard battery level.'
      :r.connected?'Connected, but the sensor didn\'t give its battery level. If a bike computer or another app is connected to it, turn that off and try again.'
      :'The sensor is nearby but wouldn\'t connect. Turn off any bike computer or app that\'s using it, then try again.'});
  }
  if(sensors.includes(rec)&&!rec.pending){await saveSensor(rec);if(res==='ok')await addReading(rec,r.level)}
  render();return res;
}

function checkSaved(rec){
  if(busy.has(rec.id))return;
  checkList([rec],false);
}
function checkAll(list){
  list=(list||sensors.filter(inFilter)).filter(s=>!busy.has(s.id));
  if(!list.length){if(!sensors.length)addSensor();return}
  checkList(list,true);
}
async function checkList(list,summary){
  for(const r of list){busy.set(r.id,'Waiting for the other check to finish…');errs.delete(r.id)}
  render();
  await enqueue(async()=>{
    try{
      if(!await ensureReady())return;
      list=list.filter(r=>sensors.includes(r));
      if(summary){lastRun={total:list.length,ok:[],nobatt:[],fail:[],running:true}}
      for(const r of list)busy.set(r.id,'Looking for it…');render();
      await listen(list);
      const found=[],lost=[];
      for(const r of list){const h=findHeard(r,true);h?found.push([r,h]):lost.push(r)}
      for(const r of lost){
        busy.delete(r.id);const many=sameName(r).length>1;
        errs.set(r.id,{at:Date.now(),find:true,msg:scanErr||(many?`More than one nearby sensor is called "${r.btName}".`
          :'Not found nearby. Wake it up (wet the strap, spin the wheel, switch it on, shift a gear) and turn off any bike computer or app that\'s using it.')});
        if(summary)lastRun.fail.push(r.id);
      }
      for(const [r] of found)busy.set(r.id,'Found it, waiting its turn…');
      render();
      for(const [r,h] of found){
        if(!sensors.includes(r))continue;
        await relink(r,h.a);
        const res=await readOne(r,h);
        if(summary){lastRun[res].push(r.id);render()}
        else if(res==='ok')toast(`${r.name}: ${r.battery}%`);
      }
    }finally{for(const r of list)busy.delete(r.id);if(summary&&lastRun)lastRun.running=false;render()}
  });
}
function runBanner(){
  if(!lastRun)return null;
  const n=ids=>ids.map(id=>sensors.find(s=>s.id===id)).filter(Boolean);
  const ok=n(lastRun.ok),nb=n(lastRun.nobatt),fail=n(lastRun.fail),done=ok.length+nb.length+fail.length;
  const parts=[lastRun.running?(done?`<b>Checked ${done} of ${lastRun.total}…</b>`:`<b>Looking for ${lastRun.total} sensor${lastRun.total===1?'':'s'}…</b>`):`<b>Checked ${ok.length} of ${lastRun.total}.</b>`];
  if(ok.length)parts.push('Read: '+ok.map(s=>`${esc(s.name)} ${s.battery}%`).join(', ')+'.');
  if(fail.length)parts.push(`Not reached: ${fail.map(s=>esc(s.name)).join(', ')}. Wake ${fail.length>1?'them':'it'} up, turn off your bike computer, then tap Check.`);
  if(nb.length)parts.push(`No battery level: ${nb.map(s=>esc(s.name)).join(', ')}.`);
  return [fail.length||nb.length?'warn':'info',parts.join(' ')+(lastRun.running?'':' <button type="button" class="link" data-dismiss="run">Dismiss</button>')];
}

// ---------- The app's own sensor list ----------
// sheet.target is set when the list is open to find one saved sensor again.
let sheet=null,sheetT=null,sheetQ=null;
const KNOWN=[U.hr,U.csc,U.power,U.ftms,U.rsc,U.battery,U.radar,U.sbi];
const likely=h=>h.svcs.some(u=>KNOWN.includes(u))||h.makers.includes(0x044A)||/^\d{4,6}-\d{1,3}$/.test(h.name)||detectKind(h.name,h.svcs)!=='other';
async function addSensor(){await openSheet(null)}
async function openSheet(target){
  if(!await ensureReady()){render();return toast('Bluetooth isn\'t ready. See the note at the top.')}
  if(sheet)return;
  notAdded=null;heard.clear();sheet={target,scanning:false,others:false};
  $('sheet').classList.add('show');startSheetScan();$('sheet-close').focus();render();
}
function startSheetScan(){if(!sheet||sheet.scanning)return;sheet.scanning=true;scanOn();clearTimeout(sheetT);sheetT=setTimeout(endSheetScan,SHEET_MS);renderSheet()}
function endSheetScan(){if(!sheet||!sheet.scanning)return;sheet.scanning=false;clearTimeout(sheetT);scanOff();renderSheet()}
function closeSheet(){endSheetScan();sheet=null;$('sheet').classList.remove('show')}
function queueSheet(){if(sheet&&!sheetQ)sheetQ=setTimeout(()=>{sheetQ=null;renderSheet()},400)}
function renderSheet(){
  if(!sheet)return;
  const t=sheet.target,all=[...heard.values()].sort((a,b)=>a.first-b.first);
  const good=all.filter(h=>likely(h)||(t&&h.name&&h.name===t.btName)||savedAt(h.a)),rest=all.filter(h=>!good.includes(h)).sort((a,b)=>!a.name-!b.name);
  $('sheet-title').textContent=t?`Find "${t.name}"`:'Add a sensor';
  $('sheet-sub').textContent=t?'Tap the sensor that belongs to this card. It keeps its name, bikes and history.':'Tap a sensor to read its battery and save it.';
  const row=h=>{
    const s=savedAt(h.a),k=KINDS[s?s.kind:detectKind(h.name,h.svcs)],bars=h.rssi==null?0:h.rssi>-60?4:h.rssi>-72?3:h.rssi>-84?2:1;
    return `<button type="button" class="found" data-addr="${esc(h.a)}"${s&&t&&s!==t?' disabled':''}><span class="ico" style="--kc:${k.color}" aria-hidden="true"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round">${k.icon}</svg></span>
      <span class="ft"><b>${esc(h.name||'No name')}</b><small>${esc(s?`Saved as ${s.name}`:k===KINDS.other?h.a:k.label)}</small></span>
      <span class="bars" role="img" aria-label="Signal ${bars} of 4">${[1,2,3,4].map(i=>`<i class="${i<=bars?'on':''}"></i>`).join('')}</span>
      <span class="fa">${s?(t&&s!==t?'Saved':'Check'):t?'Choose':'Add'}</span></button>`};
  $('sheet-state').innerHTML=sheet.scanning?'<span class="spin" aria-hidden="true"></span>Looking for sensors nearby…':`${esc(scanErr||'Finished looking.')} <button type="button" class="link" data-rescan="1">Look again</button>`;
  $('sheet-list').innerHTML=(good.length?good.map(row).join(''):`<p class="gempty">${sheet.scanning?'Nothing yet.':'No sensors found.'} Wake the sensor up: wear the strap, spin the wheel, switch the radar on, or shift a gear. Turn off your bike computer so the sensor is free.</p>`)
    +(rest.length?`<button type="button" class="pill others" data-others="1" aria-expanded="${sheet.others}">${sheet.others?'Hide':'Show'} ${rest.length} other Bluetooth device${rest.length===1?'':'s'}</button>${sheet.others?rest.map(row).join(''):''}`:'');
}
function pickHeard(addr){
  const h=heard.get(addr);if(!h||!sheet)return;
  const t=sheet.target,s=savedAt(addr);closeSheet();
  if(t&&sensors.includes(t)){enqueueRead(t,h);return}
  if(s){enqueueRead(s,h);return}
  // The same sensor, imported from the web app: update that card instead of adding a second one.
  const twins=h.name?sensors.filter(x=>!isMac(x.id)&&x.btName===h.name):[];
  if(twins.length===1&&[...heard.values()].filter(x=>x.name===h.name).length===1){toast(`"${twins[0].name}" is already saved, so its card is updated`);enqueueRead(twins[0],h);return}
  addHeard(h);
}
async function enqueueRead(rec,h){
  if(busy.has(rec.id))return;
  busy.set(rec.id,'Waiting for the other check to finish…');render();
  await enqueue(async()=>{
    try{if(!sensors.includes(rec))return;await relink(rec,h.a);if(await readOne(rec,h)==='ok')toast(`${rec.name}: ${rec.battery}%`)}
    finally{busy.delete(rec.id);render()}});
}
async function addHeard(h){
  const rec={id:h.a,btName:h.name,name:h.name||'Unnamed sensor',kind:detectKind(h.name,h.svcs),kindSet:false,battery:null,checkedAt:null,addedAt:Date.now(),
    bikeIds:bikes.some(b=>b.id===bikeFilter)?[bikeFilter]:[],pending:true};
  sensors.push(rec);view='sensors';busy.set(rec.id,'Waiting for the other check to finish…');render();
  await enqueue(async()=>{
    if(!sensors.includes(rec))return;
    const res=await readOne(rec,h);
    if(!sensors.includes(rec))return;
    if(res==='ok'){
      delete rec.pending;await saveSensor(rec);await addReading(rec,rec.battery);render();
      toast(`Added "${rec.name}" at ${rec.battery}%. Tap it, then Edit, to rename it or link bikes.`);return;
    }
    // Only kept without a reading if you ask for it.
    const er=errs.get(rec.id);sensors=sensors.filter(s=>s!==rec);errs.delete(rec.id);
    notAdded={name:rec.name,why:er.msg,log:er.log,keep:er.missing?null:{rec}};render();
  });
}
$('sheet').addEventListener('click',e=>{
  if(e.target===$('sheet')||e.target.closest('#sheet-close')){closeSheet();return}
  if(e.target.closest('[data-rescan]')){startSheetScan();return}
  if(e.target.closest('[data-others]')){sheet.others=!sheet.others;renderSheet();return}
  const f=e.target.closest('[data-addr]');if(f)pickHeard(f.dataset.addr);
});


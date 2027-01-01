"""Makes the Android app's page from the web app's index.html.

The screens are shared. This swaps the browser's Bluetooth code for the native one (ble.js, mock.js)
and the wording that only fits a browser. Every replacement must match, so a change in index.html
that it can't follow stops here with an error instead of giving a broken page.
Run after changing ../index.html:  python3 android/tools/make_page.py
"""
from pathlib import Path
here=Path(__file__).resolve().parent
src=(here.parents[1]/'index.html').read_text()
ble=(here/'ble.js').read_text(); mock=(here/'mock.js').read_text()
def rep(a,b,n=1):
    global src
    assert src.count(a)==n,(src.count(a),a[:90]); src=src.replace(a,b)
def cut(a,b,new):
    global src
    assert src.count(a)==1 and src.count(b)>=1,(src.count(a),src.count(b),a[:60],b[:60])
    i=src.index(a); j=src.index(b,i); src=src[:i]+new+src[j:]
# head
cut('<link rel="manifest"','<title>','')
cut('<link rel="preconnect" href="https://fonts.googleapis.com">','<script>\n  (function','<meta http-equiv="Content-Security-Policy" content="default-src \'self\' \'unsafe-inline\' data:">\n')
rep('<style>\n','<style>\n@font-face{font-family:Outfit;src:url(outfit.ttf) format("truetype");font-weight:100 900}\n')
rep('\n</style>','''
/* The app's own sensor list */
#sheet{align-items:flex-end;padding:0}
#sheet .pop-card{border-radius:24px 24px 0 0;max-width:34rem;height:85vh;max-height:85vh;display:flex;flex-direction:column;gap:.6rem;padding:1.1rem 1rem 0;overflow:hidden}
#sheet-sub{font-size:.82rem;color:var(--muted)}
#sheet-list{overflow-y:auto;display:flex;flex-direction:column;gap:.5rem;padding-bottom:1.2rem;overscroll-behavior:contain;flex:1}
#sheet-list>*{flex:none}
.found{display:flex;align-items:center;gap:.7rem;width:100%;text-align:left;border:1.5px solid var(--line);border-radius:16px;background:var(--sub);padding:.6rem .75rem;cursor:pointer}
.found:active{border-color:#2F5BEA}.found:disabled{opacity:.5}
.found .ico{width:2.3rem;height:2.3rem}.found .ico svg{width:1.15rem;height:1.15rem}
.found .ft{flex:1 1 auto;overflow-wrap:anywhere;line-height:1.25}.found small{display:block;font-size:.72rem;color:var(--muted)}
.found .fa{font-size:.8rem;font-weight:800;color:var(--readout);min-width:2.8rem;text-align:right}
.bars{display:inline-flex;align-items:flex-end;gap:2px;height:1rem;flex:none}.bars i{width:3px;border-radius:2px;background:var(--line)}
.bars i:nth-child(1){height:30%}.bars i:nth-child(2){height:53%}.bars i:nth-child(3){height:76%}.bars i:nth-child(4){height:100%}.bars i.on{background:var(--ok)}
.others{align-self:center;margin:.3rem 0}
</style>''')
# page
cut('<button type="button" class="pill toggle" id="btn-all-devices"','</div>\n      <div class="scrollx" id="bikebar"','')
rep('sat'*0+'<div class="pop" id="pop"','''<div class="pop" id="sheet" role="dialog" aria-modal="true" aria-labelledby="sheet-title">
  <div class="pop-card">
    <div class="pop-head"><h2 id="sheet-title">Add a sensor</h2><button type="button" class="pop-close" id="sheet-close">Close</button></div>
    <p id="sheet-sub"></p>
    <div class="status" id="sheet-state" role="status"></div>
    <div id="sheet-list"></div>
  </div>
</div>

<div class="pop" id="pop"''')
cut('<h3>Why you pick each sensor once</h3>','</div>\n        <div>\n          <h3>If a sensor','''<h3>Adding and checking</h3>
          <p><strong>Add sensor</strong> shows the sensors the app hears nearby. Tap one and it's read and saved. From then on, <strong>Check</strong> and <strong>Check all</strong> find your saved sensors by themselves and read them one after the other, with no list and no pairing.</p>
          <h3>How long it takes</h3>
          <p>The app listens for up to 12 seconds for a sensor to show up. Some radars accept a connection and then stay silent, so the app drops a silent connection after about 4 seconds and makes a new one, up to 6 times.</p>
        ''')
rep('Tick All devices next to Add sensor. Sensors that only use ANT+ can\'t be reached from a browser.','Tap "Show other Bluetooth devices" at the bottom of the list. Sensors that only use ANT+ can\'t be reached over Bluetooth.')
cut('<p>Your sensors, names and every reading are kept in a database inside this browser','</div>\n        <div class="full">\n          <h3>Sensor support','''<p>Your sensors, names and every reading stay in this app on this phone. The app has no internet access. Uninstalling it or clearing its storage deletes them, so use <strong>Export backup</strong> to save a JSON file. <strong>Import backup</strong> merges such a file in, including one from the web app, without removing anything already here.</p>
          <h3>Sensors from a web app backup</h3>
          <p>Browsers hide a sensor's real Bluetooth address, so an imported sensor is matched by its Bluetooth name on its first Check. If two nearby sensors share a name, tap <strong>Find it in the list</strong> and choose the right one.</p>
        ''')
i=src.index('<div class="full">\n          <h3>Browser support'); j=src.index('</div>\n      </div>\n    </details>',i)
src=src[:i]+src[j+len('</div>\n'):]
rep('Service through Web Bluetooth.</p>','Service.</p>')
rep('pick a sensor from the list your browser shows. The app reads its battery and saves it.','tap a sensor in the list. The app reads its battery and saves it.')
rep("If one isn't listed, tick All devices next to Add sensor.","If one isn't listed, tap \"Show other Bluetooth devices\" below the list.")
cut('<p class="howto-h">Works with</p>','<p class="howto-h">Your data</p>','')
rep("Sensors and readings are saved in this browser's database on this device. Export a backup to keep a copy or move it to another device.","Sensors and readings stay in this app on this phone. Export a backup to keep a copy. To bring your sensors over from the web app, tap Export backup there and Import backup here.")
# script
cut('const OPT=[','\nconst KINDS={','')
cut('// Bump with every change that reaches the site',"let LOW=20","// The version is set in app/build.gradle.\nconst APP_VERSION=window.NativeBle?NativeBle.version():'demo';\n")
rep('STALE_DAYS=30,OLD_DAYS=7,CONNECT_S=20;','OLD_DAYS=7;')
cut('let lastRun=null,tipHidden','\nfunction detectKind','let lastRun=null;\n')
rep("MOCK=DEMO||params.has('mock')","MOCK=DEMO||params.has('mock')||!window.NativeBle")
rep(",showAll=false,histFilter",",histFilter")
cut('const SETTLE_MS=','let openId=null','')
rep('errs=new Map(),devs=new Map();','errs=new Map();')
cut('let BT=MOCK','try{const v=localStorage',"let dbKind='indexeddb';\n")
rep("try{showAll=localStorage.getItem('sbc-all')==='1'}catch(e){}\n",'')
cut('async function requestPersist(){','async function addReading','async function saveSensor(rec){await DB.put(\'sensors\',rec)}\n')
cut('// ---------- Bluetooth ----------','// ---------- Rendering ----------',ble)
# card
rep('''${err.pick?` <button type="button" class="link" data-act="pick">Find it in the Bluetooth list</button>`:''}${err.pickAll?` <button type="button" class="link" data-act="pickall">Show every nearby device</button>`:''}''','''${err.find?` <button type="button" class="link" data-act="find">Find it in the list</button>`:''}''')
rep("${rec.pending?'<b>Not saved yet:</b> it\\'s only kept if it gives its battery level twice · ':''}","${rec.pending?'<b>Not saved yet</b> · ':''}")
cut(' · <span class="reconn">',"${rec.kind==='power'",'')
rep("  $('btn-all-devices').setAttribute('aria-pressed',String(showAll));\n",'')
rep("nothing is saved. <a href=\"./\">","nothing is saved. <a href=\"index.html\">")
rep("This browser won\\'t let the page use its database (private browsing?), so sensors are only kept until you close the tab.","The app couldn\\'t open its storage, so sensors are only kept until you close it.")
cut("  if(!MOCK&&BT&&!canRemember()","  const stale=",'')
rep('href="?demo"','href="index.html?demo"')
rep("n.textContent='Sensors are kept only until you close this tab, because this browser blocks the page\\'s database.'","n.textContent='Sensors are kept only until you close the app, because its storage couldn\\'t be opened.'")
cut("  n.textContent=`Saved in this browser","\n}\n\nlet tt","  n.textContent='Kept in this app on this phone. Uninstalling deletes them, so export a file now and then.';")
# events
cut("  const pk=e.target.closest('[data-pick]')","  const d=e.target.closest('[data-dismiss]')","  if(e.target.closest('[data-fix]')){ensureReady();return}\n")
cut("  if(d&&d.dataset.dismiss==='tip')","  if(d&&d.dataset.dismiss==='notadded')",'')
cut("    const {rec,first}=notAdded.keep","  }\n  if(d){lastRun","""    const {rec}=notAdded.keep;notAdded=null;delete rec.pending;
    if(!savedAt(rec.id)){sensors.push(rec);await saveSensor(rec)}
    render();toast(`Added "${rec.name}" without a reading`);return;
""")
rep("${notAdded.keep.first?` (${notAdded.keep.first.level}%)`:''}",'')
cut("$('btn-all-devices').addEventListener","\nasync function saveEdit",'')
cut("  else if(act==='pick')","  else if(act==='copylog')","  else if(act==='find')openSheet(rec);\n")
rep("try{await navigator.clipboard.writeText(((er&&er.log)||okLogs.get(rec.id)||[]).join('\\n'));toast('Details copied')}catch(x){toast('Copy not allowed here')}","NB.copy(((er&&er.log)||okLogs.get(rec.id)||[]).join('\\n'));toast('Details copied')")
rep("try{await navigator.clipboard.writeText('Sensor batteries\\n\\n'+txt);toast('Report copied')}catch(e){toast('Copy not allowed here')}","NB.copy('Sensor batteries\\n\\n'+txt);toast('Report copied')")
rep("devs.delete(rec.id);errs.delete(rec.id);busy.delete(rec.id);\n    await DB.del","errs.delete(rec.id);busy.delete(rec.id);\n    await DB.del")
rep("requestPersist();\n    addingBike",'\n    addingBike')
rep("requestPersist();render();toast(`Imported",'render();toast(`Imported')
cut("  const url=URL.createObjectURL","});\n$('btn-import')","  NB.save(`sensor-batteries-${new Date().toISOString().slice(0,10)}.json`,JSON.stringify(data,null,2));\n")
# import: the same sensor may be known here by address and in the file by a browser id
rep("    let added=0,newR=0;","    let added=0,newR=0;const ids=new Map(),idOf=id=>ids.get(id)||id;")
rep("      const cur=sensors.find(x=>x.id===clean.id);","""      let cur=sensors.find(x=>x.id===clean.id);
      if(!cur&&clean.btName){
        const same=sensors.filter(x=>x.btName===clean.btName),inFile=d.sensors.filter(x=>x&&x.btName===clean.btName);
        if(same.length===1&&inFile.length===1&&isMac(same[0].id)!==isMac(clean.id)){cur=same[0];ids.set(clean.id,cur.id)}
      }""")
rep("firmware:s.firmware?String(s.firmware).slice(0,40):undefined};","firmware:s.firmware?String(s.firmware).slice(0,40):undefined,\n        services:Array.isArray(s.services)?s.services.filter(x=>typeof x==='string'):undefined};")
rep("if(!r||!sensors.some(s=>s.id===r.sensorId)||","if(!r||!sensors.some(s=>s.id===idOf(r.sensorId))||")
rep("have.has(r.sensorId+'|'+r.at)","have.has(idOf(r.sensorId)+'|'+r.at)")
rep("const nr={sensorId:r.sensorId,","const nr={sensorId:idOf(r.sensorId),")
rep("have.add(r.sensorId+'|'+r.at)","have.add(nr.sensorId+'|'+r.at)")
rep("localStorage.setItem('sbcTheme',d?'dark':'light')}catch(e){}","localStorage.setItem('sbcTheme',d?'dark':'light')}catch(e){}NB.theme(d);")
cut('// ---------- Simulated sensors for the demo ----------','// ---------- Start ----------',mock)
cut("  if(BT&&BT.getAvailability)","  render();\n})();","  NB.theme(document.documentElement.classList.contains('dark'));NB.ready();\n")
cut("<script>if('serviceWorker'",'</body>','')
(here.parent/'app/src/main/assets/index.html').write_text(src)

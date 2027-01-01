// ---------- Simulated sensors for the demo and for tests ----------
function mockNative(){
  const pool=[['TICKR 7A21',[U.hr],82,'Wahoo Fitness','TICKR'],['RTL515-04512',[U.radar],46,'Garmin','Varia RTL515'],['RDR9250 A1B2',[U.sbi],18,'SHIMANO','RD-R9250'],
    ['15117-5',[U.battery],57,'Magene','L508'],['ASSIOMA34567R',[U.power,U.csc],91,'Favero','Assioma DUO'],['KICKR CORE 5D1F',[U.ftms,U.power],null,'Wahoo','KICKR CORE'],['Living room TV',[],null],['',[],null]];
  const mac=i=>'C0:00:00:00:00:0'+i,away=new Set((params.get('away')||'').split(',').filter(Boolean).map(Number));
  let prob=params.get('problem')||'',iv=null;const say=(m,ms=0)=>setTimeout(()=>window.__native(m),ms);
  const adv=i=>{const p=pool[i];if(!away.has(i))window.__native({t:'adv',a:mac(i),n:p[0],r:-50-i*7,s:p[1],c:[]})};
  return {version:()=>'demo',device:()=>'simulated phone',ready:()=>say({t:'state',problem:prob}),
    fix(){prob=params.has('refuse')?'denied':prob==='perm'&&params.has('thenoff')?'off':'';say({t:'state',problem:prob,done:true},50)},
    startScan(){window.__scans=(window.__scans||0)+1;if(params.has('scanfail'))return say({t:'scanErr',code:2});let i=0;iv=setInterval(()=>adv(i++%pool.length),80)},
    stopScan(){clearInterval(iv)},
    read(id,a){const i=+a.slice(-1),p=pool[i],quiet=params.get('quiet')===String(i);window.__reads=(window.__reads||[]).concat(a);
      say({t:'progress',id,m:'Reading battery…'},300);
      say({t:'result',id,level:quiet?null:p[2],connected:true,missing:p[2]==null,error:null,svcs:p[1].concat(p[2]==null?[]:[U.battery],[U.dis]),info:p[3]?{maker:p[3],model:p[4],firmware:'2.1.'+i}:{},log:['0.0s Connection 1','0.3s Connected',quiet?'4.3s Silent when asked for a value':'0.9s Battery: '+p[2]]},700)},
    theme(){},copy(t){window.__copied=t},save(n,t){window.__saved=t;say({t:'saved',ok:true})}};
}


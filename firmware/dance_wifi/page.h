// The control panel, served from flash. Kept in one file with no external assets: the robot
// may well be running as its own access point, with no route to the internet for a CDN.
#pragma once
#include <pgmspace.h>

const char PAGE_HTML[] PROGMEM = R"HTML(<!doctype html>
<html lang="es"><head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1">
<title>Triangulito</title>
<style>
:root{--bg:#14161a;--card:#1e2128;--line:#2c3038;--txt:#e8eaed;--dim:#9aa0a8;--on:#4ade80;--off:#f87171;--accent:#60a5fa}
*{box-sizing:border-box}
body{margin:0;background:var(--bg);color:var(--txt);font:16px/1.45 system-ui,-apple-system,Segoe UI,Roboto,sans-serif;padding:12px 12px 40px}
h1{font-size:18px;margin:0 0 4px}
h2{font-size:14px;text-transform:uppercase;letter-spacing:.08em;color:var(--dim);margin:22px 0 8px}
.card{background:var(--card);border:1px solid var(--line);border-radius:12px;padding:14px;margin-bottom:12px}
.row{display:flex;align-items:center;gap:10px;margin:10px 0}
.row label{flex:0 0 88px;font-size:13px;color:var(--dim)}
input[type=range]{flex:1;min-width:0;height:34px;accent-color:var(--accent)}
input[type=number]{width:72px;background:#0f1114;color:var(--txt);border:1px solid var(--line);border-radius:8px;padding:9px;font-size:16px;text-align:center}
input[type=text],input[type=password]{flex:1;min-width:0;background:#0f1114;color:var(--txt);border:1px solid var(--line);border-radius:8px;padding:10px;font-size:16px}
button{background:#2a2f38;color:var(--txt);border:1px solid var(--line);border-radius:10px;padding:11px 14px;font-size:15px;cursor:pointer}
button:active{background:#353b45}
button.big{flex:1;padding:16px;font-size:17px;font-weight:600}
button.on{background:var(--on);border-color:var(--on);color:#08120b}
button.danger{background:#3a2226;border-color:#5c2f36;color:#fca5a5}
.val{flex:0 0 52px;text-align:right;font-variant-numeric:tabular-nums;color:var(--dim);font-size:14px}
.pill{display:inline-flex;align-items:center;gap:6px;font-size:13px;color:var(--dim)}
.dot{width:9px;height:9px;border-radius:50%;background:var(--off);transition:background .1s}
.dot.live{background:var(--on)}
.beat{width:14px;height:14px;border-radius:50%;background:#2a2f38;transition:background .06s}
.beat.hit{background:var(--accent)}
.hint{font-size:13px;color:var(--dim);margin:8px 0 0}
.grid3{display:grid;grid-template-columns:88px 1fr 1fr;gap:8px;align-items:center;margin:8px 0}
.grid3 .h{font-size:12px;color:var(--dim);text-align:center}
.hide{display:none}
</style></head><body>

<h1>Triangulito</h1>
<div class="pill"><span class="dot" id="link"></span><span id="linktxt">conectando…</span></div>

<h2>Control directo</h2>
<div class="card" id="manual"></div>

<h2>Recorrido del baile</h2>
<div class="card">
  <div class="grid3"><span></span><span class="h">inicio</span><span class="h">fin</span></div>
  <div id="ranges"></div>
  <div class="row">
    <button class="big" onclick="send('save')">Guardar en la placa</button>
  </div>
  <p class="hint">Tocá un número y el servo va ahí, para que veas dónde queda antes de fijarlo.</p>
</div>

<h2>Baile</h2>
<div class="card">
  <div class="row">
    <button class="big" id="btnPlay" onclick="togglePlay()">Play</button>
    <button class="big" id="btnMic" onclick="toggleMic()">Escuchar</button>
  </div>
  <div class="row">
    <label>Tempo</label>
    <input type="range" id="bpm" min="50" max="200" step="1" oninput="onBpm(this.value)">
    <span class="val" id="bpmv">110</span>
  </div>
  <div class="row">
    <span class="pill"><span class="beat" id="beat"></span> <span id="micstat">micrófono apagado</span></span>
  </div>
  <p class="hint" id="bgrep"></p>
  <div class="row">
    <label>Nivel</label>
    <div style="flex:1;height:10px;background:#0f1114;border-radius:5px;overflow:hidden;position:relative">
      <div id="lvl" style="height:100%;width:0;background:var(--accent);transition:width .06s"></div>
      <div id="thr" style="position:absolute;top:0;bottom:0;width:2px;background:#f8a"></div>
    </div>
  </div>
  <div class="row"><label>Medición</label><span class="pill" id="dbs">-</span></div>
  <div class="row"><label>Umbral</label>
    <input type="range" id="sens" min="-90" max="-20" step="1" value="-55"
      oninput="document.getElementById('sensv').textContent=this.value+' dB'">
    <span class="val" id="sensv">-55 dB</span>
  </div>
  <div class="row">
    <button class="big" onclick="calibNoise()">Medir el ruido del robot</button>
  </div>
  <div class="row"><label>Robot</label><span class="pill" id="rdb">sin medir</span></div>
  <p class="hint">«Escuchar» usa el micrófono de tu celular, no el del robot: el robot no puede oír por encima de sus propios servos.</p>
</div>

<h2>Red</h2>
<div class="card">
  <div id="wifiNow" class="hint"></div>
  <div class="row"><input type="text" id="ssid" placeholder="nombre de la red" autocomplete="off"></div>
  <div class="row"><input type="password" id="pass" placeholder="contraseña" autocomplete="off"></div>
  <div class="row">
    <button class="big" onclick="saveWifi()">Guardar y reiniciar</button>
    <button onclick="scan()">Buscar</button>
  </div>
  <div id="nets" class="hint"></div>
  <div class="row"><button class="danger" onclick="forget()">Olvidar red guardada</button></div>
</div>

<script>
const NAMES=['brazo izq','brazo der','piernas'];
let ws,playing=false,mode=0,uiLock=0;

// ---------- build the controls ----------
const man=document.getElementById('manual');
const rng=document.getElementById('ranges');
NAMES.forEach((n,i)=>{
  man.insertAdjacentHTML('beforeend',
    `<div class="row"><label>${n}</label>
     <input type="range" min="0" max="180" step="1" id="m${i}" oninput="onManual(${i},this.value)">
     <span class="val" id="mv${i}">90</span></div>`);
  rng.insertAdjacentHTML('beforeend',
    `<div class="grid3"><label>${n}</label>
     <input type="number" id="s${i}" min="0" max="180" inputmode="numeric"
       oninput="touch()" onchange="onRange(${i})" onblur="onRange(${i})" onfocus="preview(${i},'s')">
     <input type="number" id="e${i}" min="0" max="180" inputmode="numeric"
       oninput="touch()" onchange="onRange(${i})" onblur="onRange(${i})" onfocus="preview(${i},'e')"></div>`);
});

// ---------- transport ----------
function connect(){
  ws=new WebSocket('ws://'+location.hostname+':81/');
  ws.onopen=()=>{link(true);send('get')};
  ws.onclose=()=>{link(false);setTimeout(connect,1200)};
  ws.onmessage=e=>onState(e.data);
}
function link(ok){
  document.getElementById('link').className='dot'+(ok?' live':'');
  document.getElementById('linktxt').textContent=ok?'conectado':'reconectando…';
}
function send(s){ if(ws&&ws.readyState===1) ws.send(s); }

function onState(s){
  const p=s.split(' ');
  if(p[0]!=='state')return;
  mode=+p[1]; playing=+p[2]===1;
  const bpm=+p[3];
  // Never fight the finger. The panel refreshes four times a second, so a field being typed
  // into gets overwritten mid-keystroke unless it is left strictly alone: the focus check is
  // what actually guarantees it, the timer only covers the moment just after letting go.
  if(Date.now()>uiLock){
    for(let i=0;i<3;i++){
      setIf('m'+i,Math.round(+p[4+i]));
      document.getElementById('mv'+i).textContent=Math.round(+p[4+i]);
      setIf('s'+i,Math.round(+p[7+i*2]));
      setIf('e'+i,Math.round(+p[8+i*2]));
    }
    setIf('bpm',Math.round(bpm));
    document.getElementById('bpmv').textContent=Math.round(bpm);
  }
  const b=document.getElementById('btnPlay');
  b.textContent=playing&&mode===1?'Stop':'Play';
  b.className='big'+(playing&&mode===1?' on':'');
}

// ---------- controls ----------
function touch(){ uiLock=Date.now()+2500; }
function setIf(id,v){
  const el=document.getElementById(id);
  if(el && el!==document.activeElement) el.value=v;   // the field you are in is untouchable
}
function onManual(i,v){ touch(); document.getElementById('mv'+i).textContent=v; send(`servo ${i} ${v}`); }
function onRange(i){
  touch();
  const s=parseFloat(document.getElementById('s'+i).value);
  const e=parseFloat(document.getElementById('e'+i).value);
  if(isNaN(s)||isNaN(e)) return;      // half-typed field: say nothing rather than send junk
  send(`range ${i} ${s} ${e}`);
}
function preview(i,which){
  touch();
  const v=+document.getElementById(which+i).value;
  if(!isNaN(v)) send(`servo ${i} ${v}`);
}
function onBpm(v){ touch(); document.getElementById('bpmv').textContent=v; send('bpm '+v); }
function togglePlay(){ send(playing&&mode===1?'stop':'play'); }

// ---------- the phone's ear ----------
// The robot's own microphone is useless while it moves: measured on the bench, dancing in a
// silent room reads the same level as music. Here the phone listens instead and sends only
// the beats - a few bytes each, no audio over the network.
let audioCtx,analyser,micStream,micTimer,micProc,micSink,wakeLock=null,aliveEl=null;
let hist=[],lastBeat=0,micOn=false;
let wave,lp=0,floorDb=null,musicOn=false,lastMusic=0,beatsSent=0,lastTel=0;
let ticks=0,hidAt=0,hidTicks=0,hidBeats=0;
let lastDb=-100,peakDb=-300,robotDb=null,calibrating=false;
const sleep=ms=>new Promise(r=>setTimeout(r,ms));

// Make the robot dance in silence and record how loud it is from wherever the phone is
// lying. Music then has to beat the robot, not just the room.
async function calibNoise(){
  if(!micOn){ alert("Prende primero Escuchar."); return; }
  calibrating=true;
  const st=document.getElementById("micstat");
  st.textContent="silencio por favor: midiendo al robot";
  send("play");
  await sleep(1500);
  let peak=-300, t0=Date.now();
  while(Date.now()-t0<4000){ if(lastDb>peak) peak=lastDb; await sleep(40); }
  send("stop");
  robotDb=peak;
  calibrating=false;
  document.getElementById("rdb").textContent=peak.toFixed(0)+" dB bailando";
  // Put the threshold just above the robot itself: it can never trigger on its own noise.
  const sl=document.getElementById("sens");
  sl.value=Math.min(-20,Math.max(-90,Math.round(peak+4)));
  document.getElementById("sensv").textContent=sl.value+" dB";
  st.textContent="listo, pone musica";
}

async function toggleMic(){
  const btn=document.getElementById('btnMic');
  if(micOn){
    micOn=false;
    clearInterval(micTimer);
    if(micProc){ micProc.onaudioprocess=null; micProc.disconnect(); micProc=null; }
    if(micSink){ micSink.disconnect(); micSink=null; }
    keepAwake(false);
    stopSilence();
    if(micStream) micStream.getTracks().forEach(t=>t.stop());
    if(audioCtx) audioCtx.close();
    micOn=false; musicOn=false; btn.className="big"; btn.textContent="Escuchar";
    document.getElementById('micstat').textContent='micrófono apagado';
    send('stop');
    return;
  }
  // On a plain http:// address Chrome does not merely deny the microphone, it does not
  // publish the API at all - navigator.mediaDevices is undefined, so the call throws
  // TypeError and looks like a permission problem when it is not one. Say so plainly.
  if(!navigator.mediaDevices || !navigator.mediaDevices.getUserMedia){
    document.getElementById('micstat').innerHTML=
      'Chrome no habilita el micrófono en direcciones <b>http://</b>. Hay que autorizar '+
      'esta dirección una sola vez desde <b>chrome://flags</b> &rarr; '+
      '<i>Insecure origins treated as secure</i>, agregando <b>'+location.origin+'</b>.';
    return;
  }
  try{
    // No AGC and no noise suppression: both flatten exactly the peaks a beat is made of.
    micStream=await navigator.mediaDevices.getUserMedia({audio:{
      echoCancellation:false,autoGainControl:false,noiseSuppression:false}});
  }catch(err){
    document.getElementById('micstat').textContent=
      (err.name==='NotAllowedError') ? 'rechazaste el permiso del micrófono'
                                     : 'no se pudo abrir el micrófono ('+err.name+')';
    return;
  }
  audioCtx=new (window.AudioContext||window.webkitAudioContext)();
  // Chrome on Android hands back a suspended context. Left asleep it produces silence
  // forever - every reading zero, every threshold pointless - and it looks exactly like a
  // broken microphone.
  if(audioCtx.state!=='running'){ try{ await audioCtx.resume(); }catch(e){} }

  const src=audioCtx.createMediaStreamSource(micStream);
  analyser=audioCtx.createAnalyser();
  analyser.fftSize=1024; analyser.smoothingTimeConstant=0;
  src.connect(analyser);
  wave=new Float32Array(analyser.fftSize);

  hist=[]; lastBeat=0; lp=0; floorDb=null; musicOn=false; lastMusic=0; beatsSent=0; peakDb=-300;
  micOn=true; btn.className='big on'; btn.textContent='Cortar';
  document.getElementById("micstat").textContent="contexto "+audioCtx.state;
  // Turning the ear on is not the same as hearing something. Stay parked until tick()
  // actually finds music - it is the one that sends "listen".
  send("stop");

  // Keep the screen from locking while the phone is on ear duty. Android releases this by
  // itself every time the tab stops being visible, so it has to be asked for again on the
  // way back - see the visibilitychange handler below.
  // The timer starts FIRST and unconditionally. It is the thing that is known to work, and
  // the whole ear hangs off it: if anything below throws or simply never fires, the panel
  // still measures instead of sitting at a dash, which is exactly what went wrong before.
  micTimer=setInterval(tick,20);

  keepAwake(true);

  // A hidden tab gets its timers throttled to about one tick per minute on Android, so a
  // timer alone dies the moment you leave Chrome. The audio graph does not run on timers:
  // hanging the analysis off the sound card's own callback keeps it firing in the background.
  // The node only gets pulled if it reaches the output, so it goes through a gain of zero -
  // nothing is played back and there is no feedback loop with the speaker. The timer is
  // cancelled only once this callback proves it is actually running.
  try{
    micProc=audioCtx.createScriptProcessor(1024,1,1);
    micProc.onaudioprocess=()=>{
      if(!micOn) return;
      if(micTimer){ clearInterval(micTimer); micTimer=0; }   // the audio thread took over
      tick();
    };
    micSink=audioCtx.createGain(); micSink.gain.value=0;
    src.connect(micProc); micProc.connect(micSink); micSink.connect(audioCtx.destination);
  }catch(e){ micProc=null; micSink=null; }

  // Android keeps a hidden tab's audio alive only while the page is playing something, and a
  // graph ending in a gain of zero counts as silent. Last of all, because it must never be
  // able to stop the measuring from starting.
  try{ playSilence(); }catch(e){}
}

// Chrome on Android keeps a hidden tab's audio running only while the page is actually
// PLAYING something. A microphone graph that ends in a gain of zero counts as silent, so the
// context gets parked as soon as the tab stops being visible - which is why moving the
// analysis off the timer was not enough by itself. Loop a clip of one bit of amplitude:
// inaudible (about -90 dBFS), but enough for the tab to be classified as playing media.
function playSilence(){
  if(aliveEl) return;
  const sr=8000, n=sr, buf=new ArrayBuffer(44+n*2), v=new DataView(buf);
  const put=(o,s)=>{ for(let i=0;i<s.length;i++) v.setUint8(o+i,s.charCodeAt(i)); };
  put(0,'RIFF');  v.setUint32(4,36+n*2,true);  put(8,'WAVEfmt ');
  v.setUint32(16,16,true); v.setUint16(20,1,true);  v.setUint16(22,1,true);
  v.setUint32(24,sr,true); v.setUint32(28,sr*2,true);
  v.setUint16(32,2,true);  v.setUint16(34,16,true); put(36,'data'); v.setUint32(40,n*2,true);
  for(let i=0;i<n;i++) v.setInt16(44+i*2, i%2?1:-1, true);
  aliveEl=new Audio(URL.createObjectURL(new Blob([buf],{type:'audio/wav'})));
  aliveEl.loop=true;
  aliveEl.play().catch(()=>{});
}
function stopSilence(){ if(aliveEl){ aliveEl.pause(); aliveEl=null; } }

async function keepAwake(on){
  try{
    if(on){
      if(!wakeLock && navigator.wakeLock){
        wakeLock=await navigator.wakeLock.request('screen');
        // The system drops it silently on every screen lock; forget it so it can be re-asked.
        wakeLock.addEventListener('release',()=>{ wakeLock=null; });
      }
    }
    else if(wakeLock){ await wakeLock.release(); wakeLock=null; }
  }catch(e){}
}

// The phone cannot be watched while it is in the background and the robot is running off its
// own charger, so the panel keeps its own record: how many measurements it managed to take
// while it was hidden. Reading that on the way back beats guessing from the outside.
document.addEventListener('visibilitychange',()=>{
  if(!micOn) return;
  if(document.visibilityState!=='visible'){
    hidAt=Date.now(); hidTicks=ticks; hidBeats=beatsSent;
    return;
  }
  if(hidAt){
    const secs=(Date.now()-hidAt)/1000, dt=ticks-hidTicks;
    document.getElementById('bgrep').textContent=
      'oculta '+secs.toFixed(0)+'s → '+dt+' mediciones ('+(dt/secs).toFixed(1)+
      '/s, normal ~47), '+(beatsSent-hidBeats)+' golpes, contexto '+
      (audioCtx?audioCtx.state:'-');
    hidAt=0;
  }
  // Coming back: the screen lock drops the wake lock on its own, and Chrome may have parked
  // the audio context while it was away. A parked context reads silence forever and never
  // says so, so both get picked up by hand.
  keepAwake(true);
  if(aliveEl && aliveEl.paused) aliveEl.play().catch(()=>{});
  if(audioCtx && audioCtx.state!=='running') audioCtx.resume().catch(()=>{});
});

function tick(){
  ticks++;              // counted so the panel can report what happened while it was hidden
  // getByteFrequencyData was the mistake here: it does not return energy, it returns
  // decibels already squashed into 0..255. Multiplying a logarithm by three means nothing,
  // which is why moving the sensitivity slider produced no sensible change. Work from the
  // raw waveform instead, and reason in dB, where a margin is an actual quantity.
  analyser.getFloatTimeDomainData(wave);

  let sum=0, bassSum=0;
  for(let i=0;i<wave.length;i++){
    const s=wave[i];
    sum += s*s;
    lp += 0.05*(s-lp);        // one-pole around 200Hz: the kick, not the voice
    bassSum += lp*lp;
  }
  const rms   = Math.sqrt(sum/wave.length);
  const wideDb= 20*Math.log10(rms+1e-9);    // whole spectrum: servos live in here too
  const bass  = bassSum/wave.length;

  // Judge on the bass alone. A servo is a small, stiff thing and cannot radiate low
  // frequencies - it does not move enough air. A loudspeaker is built to do exactly that.
  // On the robot this separation failed because the microphone touched the chassis and the
  // vibration arrived through the plastic, bypassing the air entirely. From across the room
  // that path does not exist, so the band that carries the kick carries almost no servo.
  const db   = 20*Math.log10(Math.sqrt(bass)+1e-9);
  const now  = Date.now();

  // Floor in dB: drop to a new quiet at once, climb back over about a minute. A margin in
  // dB is meaningful in a way a ratio on log-scaled bytes never was.
  if(floorDb===null) floorDb=db;
  else if(db<floorDb) floorDb += 0.25*(db-floorDb);
  else                floorDb += 0.0015*(db-floorDb);

  lastDb = db;
  if(db>peakDb) peakDb=db;               // peak hold, so music can be read off the screen

  // An absolute threshold in dBFS, not a margin over a tracked floor. The floor was the
  // whole problem: it fell fast and rose slowly, so in a quiet room it settled at the
  // microphone's own noise minimum, somewhere near -85dB. Thirty decibels above THAT is
  // still a whisper, which is why small noises from another room came through.
  // A fixed number can be set by looking: music reads about -30, a quiet room about -60.
  const thr=+document.getElementById('sens').value;
  const gate = musicOn ? thr-6 : thr;    // easier to stay than to start, so it does not chatter
  const music = db > gate;

  // Show the actual numbers. Guessing at this from the outside is what cost the whole
  // afternoon, on the robot and then again here.
  const pc=v=>Math.max(0,Math.min(100,(v+90)/70*100));      // -90..-20 dB across the bar
  document.getElementById('lvl').style.width=pc(db)+'%';
  document.getElementById("thr").style.left=pc(gate)+"%";
  document.getElementById('dbs').textContent=
    "grave "+db.toFixed(0)+"   pico "+peakDb.toFixed(0)+"   umbral "+gate.toFixed(0)+"   total "+wideDb.toFixed(0);

  // Send the same readings down to the robot, which prints them over USB. Without this the
  // phone side is a black box and every fix is a guess.
  if(now-lastTel>500){
    lastTel=now;
    send("mic bass="+db.toFixed(1)+" wide="+wideDb.toFixed(1)+" thr="+gate.toFixed(0)+
         " music="+(music?1:0)+" beats="+beatsSent);
  }

  if(calibrating) return;      // during the measurement nothing else should act on it

  const e=bass;
  hist.push(e); if(hist.length>50) hist.shift();
  if(hist.length<25) return;
  const avg=hist.reduce((a,b)=>a+b,0)/hist.length;

  if(music && avg>0 && e>avg*1.30 && now-lastBeat>260){
    lastBeat=now; beatsSent++;
    send("beat");
    const d=document.getElementById('beat');
    d.classList.add('hit'); setTimeout(()=>d.classList.remove('hit'),90);
  }

  // Tell the robot explicitly when the music is gone rather than letting it time out: the
  // phone is the one that can actually hear, so it is the one that should decide.
  if(music){
    lastMusic=now;
    if(!musicOn){ musicOn=true; send('listen'); }
    document.getElementById('micstat').textContent='música: sí';
  }else if(musicOn && now-lastMusic>1200){
    musicOn=false; send('stop');
    document.getElementById('micstat').textContent='música: no';
  }else if(!musicOn){
    document.getElementById('micstat').textContent='escuchando, sin música';
  }
}

// ---------- network setup ----------
document.getElementById('wifiNow').textContent='Estás en: '+location.host;
async function scan(){
  document.getElementById('nets').textContent='buscando…';
  try{
    const r=await fetch('/scan'); const list=await r.json();
    document.getElementById('nets').innerHTML=list.map(n=>
      `<div style="padding:6px 0;cursor:pointer" onclick="document.getElementById('ssid').value=${JSON.stringify(n.ssid)}">${n.ssid} <span style="opacity:.6">${n.rssi}dBm</span></div>`).join('');
  }catch(e){ document.getElementById('nets').textContent='no se pudo buscar'; }
}
async function saveWifi(){
  const ssid=document.getElementById('ssid').value, pass=document.getElementById('pass').value;
  if(!ssid){ alert('Falta el nombre de la red'); return; }
  await fetch('/wifi',{method:'POST',headers:{'Content-Type':'application/x-www-form-urlencoded'},
    body:'ssid='+encodeURIComponent(ssid)+'&pass='+encodeURIComponent(pass)});
  alert('Guardado. El robot se reinicia y se conecta a esa red.');
}
async function forget(){
  if(!confirm('¿Borrar la red guardada? El robot vuelve a levantar su propia red.'))return;
  await fetch('/forget',{method:'POST'});
}

connect();
</script></body></html>)HTML";

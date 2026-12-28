import jsQR from 'jsqr'
import qrcode from 'qrcode-generator'
import { Adpcm, channel, FRAME, Fx, Jitter, Mesh } from './core.js'
import { LocalLink, NetLink } from './links.js'

const $ = id => document.getElementById(id)
const mem = {}
const store = { get(k) { try { return localStorage.getItem(k) ?? mem[k] ?? '' } catch { return mem[k] ?? '' } }, set(k, v) { mem[k] = String(v); try { localStorage.setItem(k, v) } catch { } } }
let freq = store.get('freq') === '' ? 5 : +store.get('freq')
let on = false, mesh, net, ctx, stream, talking = false, held = false, level = 0, notice = '', wake, pair = null
let locals = []
const jitter = new Jitter(Fx.squelch())
const text = f => '446.' + String(f).padStart(2, '0')
const chan = () => channel(text(freq), store.get('code'))

// ---- hang
const WORKLET = `registerProcessor('mic',class extends AudioWorkletProcessor{process(i){const c=i[0][0];if(c)this.port.postMessage(c.slice());return true}})`
let pend = [], pos = 0, acc = 0, cnt = 0, enc, fx, burst, seq, playAt = 0, prev = 0
function captured(x) {
  if (!talking) return
  const r = ctx.sampleRate / 8000
  for (const s of x) { acc += s; cnt++; if (++pos >= r) { pos -= r; pend.push(Math.max(-1, Math.min(1, acc / cnt)) * 32767); acc = cnt = 0 } }
  while (pend.length >= FRAME) {
    const f = Int16Array.from(pend.splice(0, FRAME))
    level = fx.radio(f)
    mesh.sendAudio(burst, seq++, enc.encode(f))
  }
  if (seq >= 2000) release()
}
function play() {
  if (!on || !ctx) return
  if (playAt < ctx.currentTime + 0.01 && !jitter.busy) { if (!talking) level = 0 }
  while (playAt < ctx.currentTime + 0.12) {
    const f = jitter.pull(performance.now())
    if (!f) { prev = 0; return }
    const n = Math.round(ctx.sampleRate * FRAME / 8000), b = ctx.createBuffer(1, n, ctx.sampleRate), d = b.getChannelData(0)
    let pk = 0
    for (let i = 0; i < n; i++) {
      const p = i * FRAME / n, k = Math.floor(p), a = k ? f[k - 1] : prev
      d[i] = (a + (f[k] - a) * (p - k)) / 32768; pk = Math.max(pk, Math.abs(d[i]))
    }
    prev = f[FRAME - 1]; level = pk
    playAt = Math.max(playAt, ctx.currentTime + 0.03)
    const s = ctx.createBufferSource(); s.buffer = b; s.connect(ctx.destination); s.start(playAt)
    playAt += FRAME / 8000
  }
}

async function start() {
  if (on) return
  if (!store.get('code') || !store.get('name')) return settings()
  try {
    ctx = new (window.AudioContext || window.webkitAudioContext)()
    ctx.resume()
    try { if (navigator.audioSession) navigator.audioSession.type = 'play-and-record' } catch { }
    notice = 'Engedélyezd a mikrofont'; draw()
    stream = await navigator.mediaDevices.getUserMedia({ audio: { echoCancellation: false, noiseSuppression: true, autoGainControl: true } })
    const url = URL.createObjectURL(new Blob([WORKLET], { type: 'text/javascript' }))
    await ctx.audioWorklet.addModule(url); URL.revokeObjectURL(url)
    const w = new AudioWorkletNode(ctx, 'mic', { numberOfOutputs: 0 })
    ctx.createMediaStreamSource(stream).connect(w)
    w.port.onmessage = e => captured(e.data)
  } catch (e) {
    stream?.getTracks().forEach(t => t.stop()); ctx?.close(); ctx = null
    notice = 'Nem érem el a mikrofont. Engedélyezd a böngészőben.'; return draw()
  }
  notice = ''; playAt = 0
  const c = await chan()
  mesh = new Mesh(c)
  mesh.onAudio = (s, b, q, p) => { if (!talking) jitter.audio(s, b, q, p, performance.now()) }
  mesh.onEnd = (s, b, n) => jitter.end(s, b, n)
  net = new NetLink(mesh, c.topic, window.VETEL_BROKERS); mesh.add(net)
  on = true; awake(); mesh.sendPresence(store.get('name')); draw()
}
function stop() {
  release(); on = false; net?.close(); locals.forEach(l => l.close()); locals = []; jitter.reset()
  stream?.getTracks().forEach(t => t.stop()); ctx?.close(); ctx = null; wake?.release?.(); wake = null; draw()
}
async function awake() { try { wake = await navigator.wakeLock?.request('screen') } catch { } }
document.addEventListener('visibilitychange', () => { if (document.hidden) release(); else if (on) { ctx.resume(); awake() } })

async function retune() {
  store.set('freq', freq)
  if (!on) return
  release(); jitter.reset()
  const f = freq, c = await chan()
  if (f !== freq || !on) return
  mesh.setChannel(c); net.retune(c.topic)
  setTimeout(() => on && mesh.sendPresence(store.get('name')), 500)
}
function press() {
  if (!on) return start()
  if (talking || jitter.busy) { navigator.vibrate?.([30, 40, 30]); return }
  ctx.resume(); navigator.vibrate?.(25)
  pend = []; pos = acc = cnt = seq = 0; enc = new Adpcm(); fx = new Fx(); burst = mesh.newBurst(); talking = true; draw()
}
function release() {
  if (!talking) return
  talking = false; level = 0
  for (const f of Fx.roger()) mesh.sendAudio(burst, seq++, enc.encode(f))
  mesh.sendEnd(burst, seq); draw()
}

// ---- felulet
const dial = $('dial')
for (let i = 0; i < 24; i++) $('meter').append(document.createElement('i'))
function ticks(shift = 0) {
  const w = dial.clientWidth
  let h = ''
  for (let f = Math.max(0, freq - 40); f <= Math.min(99, freq + 40); f++) {
    const x = w / 2 + (f - freq) * 14 + shift
    if (x > -20 && x < w + 20) h += `<b class="${f % 5 ? '' : 'big'}" style="left:${x}px">${f % 5 ? '' : '.' + String(f).padStart(2, '0')}</b>`
  }
  $('ticks').innerHTML = h
}
function draw() {
  const ps = on ? mesh.live(performance.now()) : [], sp = on ? jitter.speaker : 0
  locals = locals.filter(l => l.open)
  document.body.classList.toggle('on', on); document.body.classList.toggle('tx', talking)
  $('power').textContent = on ? 'Kikapcsolás' : 'Bekapcsolás'
  $('freq').textContent = text(freq); dial.setAttribute('aria-valuenow', freq); dial.setAttribute('aria-valuetext', text(freq))
  $('status').textContent = notice || (!on ? 'Kikapcsolva' : !net.up && !locals.length ? 'Nincs net. Koppints: Térerő nélkül' : ps.length ? ps.length + ' társ a csatornán' : 'Várom a többieket')
  $('who').textContent = !on ? '' : talking ? 'Te beszélsz' : sp ? (mesh.peers.get(sp)?.name || 'Valaki') + ' beszél' : 'Szabad a csatorna'
  $('people').textContent = ps.map(p => p.name).join(', ')
  $('big').textContent = !on ? 'Bekapcsolás' : talking ? 'Adás' : 'Beszéd'
  $('small').textContent = !on ? 'Koppints' : talking ? 'Engedd el, ha kész' : 'Tartsd nyomva'
  ;[...$('meter').children].forEach((e, i) => e.classList.toggle('lit', i < Math.round(level * 24)))
}
setInterval(play, 20); setInterval(draw, 80); setInterval(() => on && mesh.sendPresence(store.get('name')), 5000)

let dx = 0, df = 0
dial.onpointerdown = e => { dial.setPointerCapture(e.pointerId); dx = e.clientX; df = freq }
dial.onpointermove = e => {
  if (!dial.hasPointerCapture(e.pointerId)) return
  const raw = df - (e.clientX - dx) / 14
  freq = Math.max(0, Math.min(99, Math.round(raw)))
  ticks(raw < 0 || raw > 99 ? 0 : (freq - raw) * 14); draw()
}
dial.onpointerup = dial.onpointercancel = () => { ticks(); if (freq !== df) retune() }
dial.onkeydown = e => { const d = { ArrowRight: 1, ArrowUp: 1, ArrowLeft: -1, ArrowDown: -1 }[e.key]; if (d) { e.preventDefault(); freq = Math.max(0, Math.min(99, freq + d)); ticks(); retune() } }
addEventListener('resize', () => ticks())

const ptt = $('ptt')
ptt.onpointerdown = e => { e.preventDefault(); if (!on) return; ptt.setPointerCapture(e.pointerId); held = true; press() }
ptt.onpointerup = ptt.onpointercancel = () => { held = false; release() }
ptt.onclick = () => { if (!on) start() }
ptt.onkeydown = e => { if (e.code === 'Space' && !e.repeat) { e.preventDefault(); press() } }
ptt.onkeyup = e => { if (e.code === 'Space') { e.preventDefault(); release() } }
document.addEventListener('contextmenu', e => e.preventDefault())
$('power').onclick = () => on ? stop() : start()

function settings() { $('name').value = store.get('name'); $('code').value = store.get('code'); $('set').showModal() }
$('settings').onclick = settings
$('setform').onsubmit = () => {
  const old = store.get('code')
  store.set('name', $('name').value.trim()); store.set('code', $('code').value.trim().toLowerCase())
  if (on) { if (old !== store.get('code')) retune(); else mesh.sendPresence(store.get('name')) } else start()
}
$('setcancel').onclick = () => $('set').close()

// ---- terero nelkul: QR-parositas
let cam
function camOff() { cam?.getTracks().forEach(t => t.stop()); cam = null; $('video').hidden = true }
async function scan(done) {
  $('qr').hidden = true
  try { cam = await navigator.mediaDevices.getUserMedia({ video: { facingMode: 'environment' } }) } catch { $('msg').textContent = 'Nem érem el a kamerát. Engedélyezd a böngészőben.'; return }
  const v = $('video'), cv = document.createElement('canvas'), g = cv.getContext('2d', { willReadFrequently: true }), mine = cam
  v.srcObject = cam; v.hidden = false; await v.play()
  const loop = async () => {
    if (cam !== mine) return
    if (v.videoWidth) {
      const k = Math.min(1, 640 / v.videoWidth); cv.width = v.videoWidth * k; cv.height = v.videoHeight * k
      g.drawImage(v, 0, 0, cv.width, cv.height)
      const r = jsQR(g.getImageData(0, 0, cv.width, cv.height).data, cv.width, cv.height)
      if (r?.data.startsWith('V1|')) { camOff(); return done(r.data) }
    }
    setTimeout(loop, 120)
  }
  loop()
}
function show(t) {
  const q = qrcode(0, 'L'); q.addData(t); q.make()
  $('qr').innerHTML = q.createSvgTag({ cellSize: 4, margin: 16, scalable: true }); $('qr').dataset.code = t; $('qr').hidden = false
}
function step(msg, a, fa, b, fb) {
  $('msg').textContent = msg
  for (const [id, t, f] of [['a', a, fa], ['b', b, fb]]) { $(id).hidden = !t; $(id).textContent = t || ''; $(id).onclick = f }
}
const linked = ok => { if (ok) { camOff(); $('qr').hidden = true; step('Összekapcsolva. Mehet a beszéd.', pair === 'host' ? 'Következő társ' : null, host) } }
const fail = e => { console.error(e); $('qr').hidden = true; step('Ez nem sikerült. Kezdjétek újra.', 'Újra', intro) }
export function hostGot(code) {
  const l = new LocalLink(mesh, false, linked); locals.push(l); l.open = true
  return l.answer(code).then(t => { show(t); step('Most ő olvassa be ezt a kódot.', 'Következő társ', host); return t }).catch(fail)
}
function host() { pair = 'host'; step('Olvasd be a társad telefonján látható kódot.'); scan(hostGot) }
let joining
export function join() {
  pair = 'join'; joining = new LocalLink(mesh, true, linked); locals.push(joining); joining.open = true
  step('Készül a kód.')
  return joining.offer().then(t => { show(t); step('Ezt a kódot olvassa be a központ. Ha megvan, olvasd be az övét.', 'Beolvasom az övét', () => { step('Olvasd be a központ kódját.'); scan(joinGot) }); return t }).catch(fail)
}
export function joinGot(code) { step('Kapcsolódás.'); setTimeout(() => $('msg').textContent === 'Kapcsolódás.' && fail(new Error('timeout')), 15000); return joining.accept(code).catch(fail) }
function intro() {
  camOff(); $('qr').hidden = true
  step('Egyikőtök kapcsolja be a hotspotot, a többiek csatlakozzanak rá Wi-Fin. Ő lesz a központ, vele mindenki egyszer összeolvassa a kódját.', 'Én vagyok a központ', host, 'Csatlakozom', join)
}
$('offline').onclick = async () => { if (!on) await start(); if (!on) return; intro(); $('pair').showModal() }
$('pairclose').onclick = () => $('pair').close()
$('pair').onclose = camOff
window.vetel = { join, hostGot, joinGot, press, release, state: () => ({ on, talking, busy: jitter.busy, peers: on ? mesh.live(performance.now()) : [], net: net?.up, locals: locals.length, level }) }

ticks(); draw()
if (!store.get('name')) settings()
if ('serviceWorker' in navigator) navigator.serviceWorker.register('sw.js').catch(() => { })

import { codebook, Receiver, transmit } from './modem.js'
export const TEXT = ['Gyertek ide', 'Várjatok', 'Megvagyok', 'Merre vagytok?', 'Igen', 'Nem', 'Indulunk', 'Segítség kell']
const RELAY = 128 // felso bit: tovabbadott jel, ezt mar senki nem adja tovabb
const $ = id => document.getElementById(id)
const get = (k, d) => { try { return localStorage.getItem('jel-' + k) ?? d } catch { return d } }, set = (k, v) => { try { localStorage.setItem('jel-' + k, v) } catch { } }
const mode = t => { try { if (navigator.audioSession) navigator.audioSession.type = t } catch { } }
let on = false, ctx, node, src, stream, rx, book, sending = false, level = 0, wake, queue = []
const seen = new Map()
const wait = ms => new Promise(r => setTimeout(r, ms))

for (let i = 1; i <= 8; i++) $('who').add(new Option(i + '. ember', i - 1))
for (let i = 1; i <= 16; i++) $('ch').add(new Option(i, i))
$('who').value = get('who', 0); $('ch').value = get('ch', 5); $('relay').checked = get('relay', '1') === '1'
$('who').onchange = e => set('who', e.target.value); $('relay').onchange = e => set('relay', e.target.checked ? '1' : '0')
$('ch').onchange = e => { set('ch', e.target.value); tune() }
TEXT.forEach((t, i) => { const b = document.createElement('button'); b.textContent = t; b.onclick = () => on && !sending && push(+$('who').value << 4 | i, 0); $('send').append(b) })
function tune() { book = codebook($('ch').value); if (ctx) rx = new Receiver(ctx.sampleRate, book, heard) }
function log(t) { const li = document.createElement('li'); li.textContent = new Date().toLocaleTimeString('hu') + '  ' + t; $('log').prepend(li); while ($('log').children.length > 12) $('log').lastChild.remove() }

async function micOpen() {
  mode('play-and-record')
  stream = await navigator.mediaDevices.getUserMedia({ audio: { echoCancellation: false, noiseSuppression: false, autoGainControl: false } })
  if (ctx.state !== 'running') await ctx.resume()
  src = ctx.createMediaStreamSource(stream); src.connect(node); rx.reset()
}
function micClose() { src?.disconnect(); src = null; stream?.getTracks().forEach(t => t.stop()); stream = null; mode('playback') }

async function start() {
  try {
    ctx = new (window.AudioContext || window.webkitAudioContext)(); ctx.resume(); tune()
    const u = URL.createObjectURL(new Blob([`registerProcessor('jel',class extends AudioWorkletProcessor{constructor(){super();this.b=new Float32Array(2048);this.n=0}process(i){const c=i[0][0];if(c)for(const v of c){this.b[this.n++]=v;if(this.n===2048){this.port.postMessage(this.b);this.n=0}}return true}})`], { type: 'text/javascript' }))
    await ctx.audioWorklet.addModule(u)
    node = new AudioWorkletNode(ctx, 'jel', { numberOfOutputs: 0 })
    node.port.onmessage = e => { if (!on || sending) return; let p = 0; for (const v of e.data) p += v * v; level = Math.sqrt(p / 2048); rx.push(e.data) }
    await micOpen()
    on = true; try { wake = await navigator.wakeLock?.request('screen') } catch { }
  } catch (e) { console.error(e); micClose(); ctx?.close(); ctx = null; $('status').textContent = 'Nem érem el a mikrofont. Engedélyezd a böngészőben.'; return }
  draw()
}
function stop() { on = false; queue = []; micClose(); ctx?.close(); ctx = null; wake?.release?.(); wake = null; draw() }
$('go').onclick = () => on ? stop() : start()

function heard(id) {
  const key = id & 127, now = Date.now(), who = key >> 4, t = TEXT[key & 15]
  if (!t) return
  const again = now - (seen.get(key) || 0) < 25000
  seen.set(key, now)
  queue = queue.filter(q => !(q.id & RELAY && (q.id & 127) === key)) // mas mar tovabbadta
  if (again) return
  $('msg').textContent = t; $('sub').textContent = `${who + 1}. ember${id & RELAY ? ', továbbadva' : ''}`
  log(`${who + 1}. ember: ${t}`); navigator.vibrate?.([200, 100, 200])
  if (!(id & RELAY) && $('relay').checked) push(key | RELAY, 2500 + Math.random() * 9000)
  say(`${who + 1}. ember: ${t}`)
}
async function say(t) {
  if (!window.speechSynthesis) return
  const u = new SpeechSynthesisUtterance(t); u.lang = 'hu-HU'; speechSynthesis.speak(u)
}
function push(id, delay) { queue.push({ id, at: Date.now() + delay }); pump() }
async function pump() {
  if (sending || !on) return
  const q = queue.find(q => q.at <= Date.now())
  if (!q) return
  queue.splice(queue.indexOf(q), 1); sending = true; draw()
  seen.set(q.id & 127, Date.now())
  try {
    micClose(); await wait(120); await ctx.resume() // zart mikrofonnal az iPhone teljes hangeron szol
    const x = transmit(q.id, book, ctx.sampleRate), b = ctx.createBuffer(1, x.length, ctx.sampleRate); b.getChannelData(0).set(x)
    const s = ctx.createBufferSource(); s.buffer = b; s.connect(ctx.destination); s.start()
    await wait(x.length / ctx.sampleRate * 1000 + 200)
    if (!(q.id & RELAY)) log('Te: ' + TEXT[q.id & 15])
    if (on) await micOpen()
  } catch (e) { console.error(e); if (on) $('sub').textContent = 'Nem érem el a mikrofont, kapcsold ki és be.' }
  sending = false; draw()
}
setInterval(pump, 250)
function draw() {
  document.body.classList.toggle('on', on); document.body.classList.toggle('tx', sending)
  $('go').textContent = on ? 'Kikapcsolás' : 'Bekapcsolás'
  $('status').textContent = !on ? 'Kikapcsolva' : sending ? 'Adás' : `Figyelek a ${$('ch').value}. csatornán`
  document.querySelector('#bar i').style.width = on && !sending ? Math.min(100, Math.max(0, 100 + 20 * Math.log10(level + 1e-5) * 1.2)) + '%' : 0
}
setInterval(() => (on || sending) && draw(), 150)
document.addEventListener('visibilitychange', async () => { if (!document.hidden && on) { ctx.resume(); try { wake = await navigator.wakeLock?.request('screen') } catch { } } })
window.jel = { push: (x) => rx?.push(x), heard, state: () => ({ on, sending, queue: queue.length, msg: $('msg').textContent, sub: $('sub').textContent }) }

import { createServer } from 'http'
import { readFileSync, existsSync } from 'fs'
import { Aedes } from 'aedes'
import { WebSocketServer, createWebSocketStream } from 'ws'
import { chromium } from 'playwright-core'
import * as C from './src/core.js'
const ok = (c, m) => { console.log((c ? 'ok   ' : 'HIBA ') + m); if (!c) process.exitCode = 1 }
const hex = b => Buffer.from(b).toString('hex')
const v = readFileSync('../tests/vectors.txt', 'utf8').trim().split('\n')
const ch = await C.channel('446.05', 'túra'), sine = Int16Array.from({ length: 240 }, (_, i) => ((i * 37) % 200 - 100) * 90)
const enc = new C.Adpcm().encode(sine)
ok(hex(ch.raw) === v[0] && String(ch.tag) === v[1], 'kulcs egyezik az Androiddal')
ok(hex(enc) === v[2] && String(C.Adpcm.decode(enc).reduce((h, s) => (Math.imul(h, 31) + s) | 0, 0)) === v[3], 'hangkodolas egyezik')
ok(hex(await C.seal(ch, 1, 0x01020304, 0x0a0b0c0d, 7, enc)) === v[4], 'titkositott csomag egyezik')

const broker = await Aedes.createBroker()
const ws = createServer(); new WebSocketServer({ server: ws }).on('connection', (s, r) => broker.handle(createWebSocketStream(s), r))
await new Promise(r => ws.listen(9001, r))
const T = { html: 'text/html', js: 'text/javascript', png: 'image/png', webmanifest: 'application/json' }
await new Promise(r => createServer((q, s) => { let f = 'dist' + q.url.split('?')[0]; if (f.endsWith('/')) f += 'index.html'; if (!existsSync(f)) { s.writeHead(404); return s.end() } s.writeHead(200, { 'content-type': T[f.split('.').pop()] }); s.end(readFileSync(f)) }).listen(9000, r))
const b = await chromium.launch({ executablePath: process.env.CHROME || '/usr/bin/google-chrome', args: ['--use-fake-ui-for-media-stream', '--use-fake-device-for-media-stream', '--autoplay-policy=no-user-gesture-required', '--no-proxy-server'] })
async function phone(name, brokers = ['ws://127.0.0.1:9001', 'ws://127.0.0.1:9001'], code = 'titkos kód') {
  const x = await b.newContext({ viewport: { width: 390, height: 780 }, permissions: ['microphone', 'camera'], hasTouch: true })
  await x.addInitScript(b => { window.VETEL_BROKERS = b }, brokers)
  const p = await x.newPage(); p.on('pageerror', e => { ok(false, name + ': ' + e.message) })
  await p.goto('http://localhost:9000/'); await p.fill('#name', name); await p.fill('#code', code); await p.click('.go')
  await p.waitForFunction(() => vetel.state().on, null, { timeout: 8000 })
  return p
}
const st = p => p.evaluate(() => vetel.state())
const talk = async (p, ms) => { const r = await p.locator('#ptt').boundingBox(); await p.mouse.move(r.x + r.width / 2, r.y + r.height / 2); await p.mouse.down(); await p.waitForTimeout(ms) }
const hears = p => p.waitForFunction(() => vetel.state().busy && vetel.state().level > .05, null, { timeout: 4000 }).then(() => true, () => false)
const sees = (p, n) => p.waitForFunction(n => vetel.state().peers.length === n, n, { timeout: 9000 }).then(() => true, () => false)

const a = await phone('Olivér'), c = await phone('Bence'), z = await phone('Idegen', undefined, 'másik kód')
ok(await sees(a, 1) && await sees(c, 1), 'neten latjak egymast')
ok(await a.evaluate(() => true), 'nyitva'); const t0 = Date.now(); await talk(a, 100); ok(await hears(c), `neten megszolal, ${Date.now() - t0} ms`)
ok((await c.textContent('#who')) === 'Olivér beszél', 'kiirja, ki beszel')
ok(!(await st(z)).busy && (await st(z)).peers.length === 0, 'mas csoportkod nem hallja')
await a.waitForTimeout(700); await a.screenshot({ path: '/tmp/w1.png' }); await c.screenshot({ path: '/tmp/w2.png' })
await a.mouse.up(); ok(await c.waitForFunction(() => !vetel.state().busy, null, { timeout: 5000 }).then(() => true, () => false), 'elengedes utan csend')
await talk(c, 100); ok(await hears(a), 'valasz is megszolal'); await c.mouse.up()
await a.waitForTimeout(1500); const d = await a.locator('#dial').boundingBox()
await a.mouse.move(200, d.y + 30); await a.mouse.down(); await a.mouse.move(200 - 14 * 7, d.y + 30, { steps: 9 }); await a.mouse.up()
ok(await a.textContent('#freq') === '446.12', 'a tekero valt'); await c.waitForTimeout(500); await talk(c, 600); ok(!(await st(a)).busy, 'mas frekvencian nem hallja'); await c.mouse.up()

const lone = await phone('Magányos', undefined, ''); await talk(lone, 1500); await lone.mouse.up(); await lone.waitForTimeout(400)
ok((await st(lone)).kept === 1, 'ha senki sincs ott, megorzi az uzenetet')
const late = await phone('Később', undefined, ''); const rx = await late.waitForFunction(() => vetel.state().busy && vetel.state().level > .02, null, { timeout: 12000 }).then(() => true, () => false)
ok(rx, 'kod nelkul, csak frekvenciaval, a kesobb erkezo is megkapja'); await lone.waitForTimeout(2500); ok((await st(lone)).kept === 0, 'leadas utan kiurul')
const none = ['ws://127.0.0.1:1'], h = await phone('Központ', none), j1 = await phone('Petra', none), j2 = await phone('Marci', none)
for (const j of [j1, j2]) {
  const o = await j.evaluate(() => vetel.join()); if (j === j1) { console.log('     QR hossza', o.length); await j.click('#offline'); await j.evaluate(() => vetel.join()).then(x => j.o = x); await j.waitForTimeout(200); await j.screenshot({ path: '/tmp/w3.png' }) }
  const an = await h.evaluate(x => vetel.hostGot(x), j.o || o); await j.evaluate(x => vetel.joinGot(x), an)
}
ok(await sees(h, 2) && await sees(j1, 2) && await sees(j2, 2), 'net nelkul, QR utan harman latjak egymast')
await j1.evaluate(() => document.getElementById('pair').close()); await talk(j1, 100)
ok(await hears(j2), 'net nelkul a kozponton at megszolal'); await j1.mouse.up()
await h.waitForTimeout(500); await h.context().setOffline(true); await h.reload(); ok(await h.title() === 'Vétel', 'net nelkul is megnyilik')
console.log(process.exitCode ? 'VAN HIBA' : 'MIND JO'); process.exit()

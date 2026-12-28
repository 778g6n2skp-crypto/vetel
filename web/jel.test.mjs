import { createServer } from 'http'; import { readFileSync, writeFileSync } from 'fs'; import { chromium } from 'playwright-core'
import { codebook, transmit } from './src/modem.js'
// valodi mikrofon-ut: a jelet WAV-kent adjuk a bongeszo mikrofonjanak, zajba rejtve
const fs = 48000, s = transmit(2 << 4 | 1, codebook('5'), fs), x = new Int16Array(fs * 12)
for (let i = 0; i < x.length; i++) x[i] = 1500 * (Math.random() * 2 - 1) + (i >= fs * 4 && i - fs * 4 < s.length ? s[i - fs * 4] * 250 : 0)
const h = Buffer.alloc(44); h.write('RIFF'); h.writeUInt32LE(36 + x.length * 2, 4); h.write('WAVEfmt ', 8); h.writeUInt32LE(16, 16); h.writeUInt16LE(1, 20); h.writeUInt16LE(1, 22); h.writeUInt32LE(fs, 24); h.writeUInt32LE(fs * 2, 28); h.writeUInt16LE(2, 32); h.writeUInt16LE(16, 34); h.write('data', 36); h.writeUInt32LE(x.length * 2, 40)
writeFileSync('/tmp/mic.wav', Buffer.concat([h, Buffer.from(x.buffer)]))
createServer((q, r) => { try { const f = q.url.split('?')[0]; const b = readFileSync('dist' + f); r.writeHead(200, { 'content-type': f.endsWith('html') ? 'text/html' : 'text/javascript' }); r.end(b) } catch { r.writeHead(404); r.end() } }).listen(9100)
const b = await chromium.launch({ executablePath: '/usr/bin/google-chrome', args: ['--use-fake-ui-for-media-stream', '--use-fake-device-for-media-stream', '--use-file-for-fake-audio-capture=/tmp/mic.wav', '--no-proxy-server'] })
const p = await (await b.newContext({ viewport: { width: 390, height: 780 }, permissions: ['microphone'] })).newPage(); let bad = 0
p.on('pageerror', e => { bad++; console.log('HIBA', e.message) })
await p.goto('http://localhost:9100/jel.html'); await p.screenshot({ path: '/tmp/j0.png' }); await p.click('#go')
const ok = (c, m) => { console.log((c ? 'ok   ' : 'HIBA ') + m); if (!c) bad++ }
ok(await p.waitForFunction(() => jel.state().msg === 'Várjatok', null, { timeout: 25000 }).then(() => true, () => false), 'zajba rejtett jelet a mikrofonbol kiolvassa')
await p.screenshot({ path: '/tmp/j1.png' }); ok((await p.evaluate(() => jel.state().sub)) === '3. ember' && (await p.evaluate(() => jel.state().queue)) === 1, 'tudja, ki kuldte, es tovabbadja')
await p.click('#send button'); await p.waitForTimeout(700); ok((await p.evaluate(() => jel.state().sending)), 'ad'); await p.waitForTimeout(3500); ok(!(await p.evaluate(() => jel.state().sending)), 'adas utan ujra figyel')
console.log(bad ? 'VAN HIBA' : 'MIND JO'); process.exit(bad ? 1 : 0)

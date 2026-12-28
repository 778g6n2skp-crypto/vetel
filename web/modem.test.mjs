import { codebook, transmit, Receiver, SYMS, N, BW } from './src/modem.js'
let sd = 7; const R = () => { sd = (Math.imul(sd, 1664525) + 1013904223) | 0; return (sd >>> 0) / 4294967296 }
const G = () => Math.sqrt(-2 * Math.log(R() + 1e-12)) * Math.cos(2 * Math.PI * R())
const book = codebook('5'), ok = (c, m) => { console.log((c ? 'ok   ' : 'HIBA ') + m); if (!c) process.exitCode = 1 }
/** snr: jel/zaj a 2-4 kHz-es savban, dB. walk: kozeledes m/s. */
function trial(id, snr, { fs = 44100, walk = 0, echo = false, rx = book } = {}) {
  const tx = transmit(id, book, 48000), k = 48000 / fs * (1 + walk / 343) * (1 + 40e-6), n = Math.floor(tx.length / k), pad = Math.floor(fs * (0.4 + R() * 0.6)), x = new Float32Array(pad + n + fs)
  const add = (g, d) => { for (let i = 0; i < n; i++) { const p = i * k, j = Math.floor(p); x[pad + d + i] += g * (tx[j] + ((tx[j + 1] ?? 0) - tx[j]) * (p - j)) } }
  add(1, 0); if (echo) { add(0.6, Math.floor(fs * 0.011)); add(0.4, Math.floor(fs * 0.034)) }
  const s = Math.sqrt(0.8 / 10 ** (snr / 10) * (fs / 2) / BW)
  for (let i = 0; i < x.length; i++) x[i] += s * G()
  const got = [], r = new Receiver(fs, rx, i => got.push(i))
  for (let i = 0; i < x.length; i += 1024) r.push(x.subarray(i, i + 1024))
  return got
}
const rate = (snr, o, n = 40) => { let c = 0; for (let i = 0; i < n; i++) { const id = Math.floor(R() * 256), g = trial(id, snr, o); c += g.length === 1 && g[0] === id } return Math.round(c / n * 100) }
console.log('jel hossza', SYMS * N / BW, 'mp')
for (const s of [0, -8, -10, -12, -14, -16]) console.log(`     jel/zaj ${s} dB: ${rate(s, {})}%`)
ok(rate(-10, {}) >= 95, 'a zaj tizedenel is atmegy')
ok(rate(-9, { walk: 1.5, echo: true }) >= 90, 'gyaloglas es visszhang mellett is')
ok(rate(-9, { walk: -1.5, fs: 48000 }) >= 90, 'tavolodva is, 48 kHz-en is')
let f = 0; for (let i = 0; i < 60; i++) f += trial(i, i % 30 - 10, { rx: codebook('6') }).length
ok(f === 0, 'mas csatorna nem hallja')
{ let c = 0; const r = new Receiver(16000, book, () => c++); const b = new Float32Array(16000); for (let i = 0; i < 600; i++) { for (let j = 0; j < b.length; j++) b[j] = G() * 0.1; r.push(b) } ok(c === 0, '10 perc zajban nincs teves uzenet') }

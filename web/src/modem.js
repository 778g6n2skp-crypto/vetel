// Hangmodem: LoRa-szeru csipogas 2-4 kHz kozott. Egy jel 2 mp, 8 bit (ki + mit), cserebe mely zajbol is kihalaszhato.
export const BW = 2000, FC = 3000, N = 256, PRE = 6, DN = 2, DATA = 8, SYMS = PRE + DN + DATA, FS = 4000, NB = FS * N / BW
const IDS = 256

/** Csatornankent mas, veletlenszeru kodszo minden uzenethez: a vevo a teljes kodszot keresi, nem bitenkent dont. */
export function codebook(ch) {
  let a = 0x9e3779b9
  for (const c of 'jel1|' + ch) a = Math.imul(a ^ c.codePointAt(0), 16777619)
  const r = () => { a = (a + 0x6d2b79f5) | 0; let t = Math.imul(a ^ a >>> 15, 1 | a); t = t + Math.imul(t ^ t >>> 7, 61 | t) ^ t; return ((t ^ t >>> 14) >>> 0) % N }
  return Array.from({ length: IDS }, () => Array.from({ length: DATA }, r))
}

export function transmit(id, book, fs) {
  const T = N / BW, len = Math.round(SYMS * T * fs), o = new Float32Array(len)
  let ph = 0
  for (let i = 0; i < len; i++) {
    const t = i / fs / T, k = Math.min(SYMS - 1, Math.floor(t)), u = t - k
    const s = k < PRE + DN ? 0 : book[id][k - PRE - DN]
    const x = (s / N + u) % 1, f = k >= PRE && k < PRE + DN ? FC + BW / 2 - x * BW : FC - BW / 2 + x * BW
    ph += 2 * Math.PI * f / fs
    o[i] = Math.tanh(2.5 * Math.sin(ph)) * 0.97 * Math.min(1, i / 200, (len - 1 - i) / 200)
  }
  return o
}

function fft(re, im, inv) {
  const n = re.length
  for (let i = 1, j = 0; i < n; i++) {
    let b = n >> 1
    for (; j & b; b >>= 1) j ^= b
    j ^= b
    if (i < j) { let t = re[i]; re[i] = re[j]; re[j] = t; t = im[i]; im[i] = im[j]; im[j] = t }
  }
  for (let l = 2; l <= n; l <<= 1) {
    const h = l >> 1, st = (inv ? 2 : -2) * Math.PI / l
    for (let k = 0; k < h; k++) {
      const c = Math.cos(st * k), s = Math.sin(st * k)
      for (let i = k; i < n; i += l) {
        const j = i + h, a = re[j] * c - im[j] * s, b = re[j] * s + im[j] * c
        re[j] = re[i] - a; im[j] = im[i] - b; re[i] += a; im[i] += b
      }
    }
  }
}

const M = 16384, STEP = 2048, SH = 12, PACK = SYMS * NB, SLACK = 100
/** Mozgas kozben a hang osszenyomodik: d mintanyi frekvencia-eltolashoz ennyivel csuszik a k. jel kezdete. */
const hz = d => d * BW * BW / N / FS, slip = (k, d) => Math.round(k * NB * (1 - hz(d) / FC))
function template(down) {
  const re = new Float64Array(NB), im = new Float64Array(NB)
  for (let i = 0; i < NB; i++) { const t = i / FS, p = 2 * Math.PI * (-BW / 2 * t + BW * BW / N * t * t / 2) * (down ? -1 : 1); re[i] = Math.cos(p); im[i] = Math.sin(p) }
  return [re, im]
}
const UP = template(false), DOWN = template(true)
const spec = ([r, i]) => { const a = new Float64Array(M), b = new Float64Array(M); a.set(r); b.set(i); fft(a, b); return [a, b] }
const UPF = spec(UP), DOWNF = spec(DOWN)
function corr(X, T) {
  const a = new Float64Array(M), b = new Float64Array(M)
  for (let i = 0; i < M; i++) { a[i] = X[0][i] * T[0][i] + X[1][i] * T[1][i]; b[i] = X[1][i] * T[0][i] - X[0][i] * T[1][i] }
  fft(a, b, true)
  for (let i = 0; i < M; i++) a[i] = (a[i] * a[i] + b[i] * b[i]) / M / M
  return a
}

const SL = Array.from({ length: 33 }, (_, d) => Array.from({ length: SYMS }, (_, k) => slip(k, d / 2 - 8)))
export class Receiver {
  constructor(fs, book, onMessage) {
    this.fs = fs; this.book = book; this.on = onMessage
    this.half = Math.ceil(fs / FS * 6)
    this.taps = new Float32Array(2 * this.half * 32 + 2)
    const w = 2 * 1250 / fs
    for (let i = 0; i < this.taps.length; i++) { const x = i / 32 - this.half, y = Math.PI * w * x; this.taps[i] = Math.abs(x) > this.half ? 0 : w * (y ? Math.sin(y) / y : 1) * (0.5 + 0.5 * Math.cos(Math.PI * x / this.half)) }
    this.reset()
  }
  reset() { this.raw = []; this.base = 0; this.next = this.half; this.re = new Float64Array(M); this.im = new Float64Array(M); this.fill = 0; this.quality = 0 }
  push(x) {
    for (const v of x) this.raw.push(v)
    const st = this.fs / FS
    while (this.next + this.half + 1 < this.base + this.raw.length) {
      const c = this.next, a = Math.ceil(c - this.half), b = Math.floor(c + this.half)
      let r = 0, q = 0
      for (let i = a; i <= b; i++) {
        const v = this.raw[i - this.base] * this.taps[Math.round((i - c + this.half) * 32)], p = -2 * Math.PI * ((FC * i / this.fs) % 1)
        r += v * Math.cos(p); q += v * Math.sin(p)
      }
      this.re[this.fill] = r; this.im[this.fill++] = q
      this.next += st
      if (this.fill === PACK + STEP + 2 * SH + SLACK) this.#search()
    }
    const cut = Math.floor(this.next - this.half) - this.base - 2
    if (cut > 4096) { this.raw.splice(0, cut); this.base += cut }
  }
  #search() {
    const { re, im, fill } = this, X = [re.slice(), im.slice()]
    X[0].fill(0, fill); X[1].fill(0, fill)
    const E = new Float64Array(fill + 1)
    for (let i = 0; i < fill; i++) E[i + 1] = E[i] + re[i] * re[i] + im[i] * im[i]
    fft(X[0], X[1])
    const U = corr(X, UPF), D = corr(X, DOWNF)
    let best = 0, t0 = 0, dl = 0
    for (let t = SH; t < STEP + SH; t++) {
      const e = NB * (E[t + (PRE + DN) * NB] - E[t]) + 1e-12
      for (let j = 0; j < 33; j++) {
        const d = j / 2 - 8, up = Math.round(t - d), dn = Math.round(t + d), sl = SL[j]
        let s = 0
        for (let i = 0; i < PRE; i++) s += U[up + sl[i]]
        for (let i = 0; i < DN; i++) s += D[dn + sl[PRE + i]]
        if (s / e > best) { best = s / e; t0 = t; dl = d }
      }
    }
    this.quality = best
    let used = STEP
    if (best > 0.012) {
      const m = this.#decode(t0, dl, E)
      if (m) { used = Math.min(fill, t0 + PACK - SH); this.on(m.id, m.score) }
    }
    re.copyWithin(0, used, fill); im.copyWithin(0, used, fill); this.fill = fill - used
  }
  #decode(t0, dl, E) {
    const f = hz(dl), S = []
    for (let k = 0; k < DATA; k++) {
      const a = new Float64Array(2 * NB), b = new Float64Array(2 * NB), o = t0 + SL[dl * 2 + 16][PRE + DN + k]
      for (let i = 0; i < NB; i++) {
        const p = -2 * Math.PI * f * (i / FS), c = Math.cos(p), s = Math.sin(p)
        const ur = UP[0][i] * c + UP[1][i] * s, ui = UP[0][i] * s - UP[1][i] * c // conj(fel) * eltolas
        a[i] = this.re[o + i] * ur - this.im[o + i] * ui; b[i] = this.re[o + i] * ui + this.im[o + i] * ur
      }
      fft(a, b)
      // fel lepes pontossaggal, mert mozgaskor a csucsok ket hely koze esnek
      S.push(Float64Array.from({ length: 2 * NB }, (_, s) => a[s] ** 2 + b[s] ** 2))
    }
    const e = NB * (E[t0 + SL[dl * 2 + 16][SYMS - 1] + NB] - E[t0 + SL[dl * 2 + 16][PRE + DN]]) + 1e-12
    let best = null
    for (let sh = -3; sh <= 3; sh++) {
      const at = (k, s) => S[k][(2 * s + sh + 2 * NB) % (2 * NB)] + S[k][(2 * s + 2 * N + sh + 2 * NB) % (2 * NB)]
      const top = []
      let max = 0, one = 0, two = 0, id = 0
      for (let k = 0; k < DATA; k++) { let m = 0; for (let s = 0; s < N; s++) m = Math.max(m, at(k, s)); max += m; top.push(m) }
      this.book.forEach((w, i) => { let s = 0; for (let k = 0; k < DATA; k++) s += at(k, w[k]); if (s > one) { two = one; one = s; id = i } else if (s > two) two = s })
      if (!best || one > best.one) best = { one, two, id, max, hit: top.filter((m, k) => at(k, this.book[id][k]) > 0.4 * m).length }
    }
    // a nyertes kodszonak szinte minden jelben a legerosebbnek kell lennie
    return best.one / e > 0.01 && best.one > 1.4 * best.two && best.one > 0.65 * best.max && best.hit >= 6 ? { id: best.id, score: best.one / e } : null
  }
}

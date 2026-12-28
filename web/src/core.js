// Ugyanaz a csomagformatum, mint az Android- es iPhone-valtozatban.
export const AUDIO = 1, END = 2, PRESENCE = 3, HELLO = 4, SIGNAL = 5, HEADER = 20, TAG = 16, MAX_TTL = 6, FRAME = 240
const te = new TextEncoder(), td = new TextDecoder()
const sha = async b => new Uint8Array(await crypto.subtle.digest('SHA-256', b))

export async function channel(freq, code) {
  const raw = await sha(te.encode(`VETEL1|${freq}|${code.normalize('NFC')}`))
  const t = new Uint8Array(4 + raw.length)
  t.set(te.encode('tag|')); t.set(raw, 4)
  const h = await sha(t)
  return {
    raw, tag: new DataView(h.buffer).getInt32(0),
    topic: 'vetel1/' + [...h.slice(4, 20)].map(x => x.toString(16).padStart(2, '0')).join(''),
    key: await crypto.subtle.importKey('raw', raw, 'AES-GCM', false, ['encrypt', 'decrypt'])
  }
}

function head(type, ttl, tag, s, b, q) {
  const h = new Uint8Array(HEADER), v = new DataView(h.buffer)
  h[0] = 1; h[1] = type; h[2] = ttl
  v.setInt32(4, tag); v.setInt32(8, s); v.setInt32(12, b); v.setInt32(16, q)
  return h
}
export const hello = id => head(HELLO, 0, 0, id, 0, 0)

export function parse(p) {
  if (p.length < HEADER || p[0] !== 1 || p[1] < 1 || p[1] > 5 || p[2] > MAX_TTL) return null
  if (p[1] !== HELLO && p.length < HEADER + TAG) return null
  const v = new DataView(p.buffer, p.byteOffset, p.length)
  return { type: p[1], ttl: p[2], tag: v.getInt32(4), sender: v.getInt32(8), burst: v.getInt32(12), seq: v.getInt32(16) }
}
const params = h => {
  const aad = h.slice(0, HEADER); aad[2] = 0
  return { name: 'AES-GCM', iv: h.slice(8, 20), additionalData: aad, tagLength: 128 }
}
export async function seal(ch, type, s, b, q, body) {
  const h = head(type, MAX_TTL, ch.tag, s, b, q)
  const c = new Uint8Array(await crypto.subtle.encrypt(params(h), ch.key, body))
  const o = new Uint8Array(HEADER + c.length); o.set(h); o.set(c, HEADER)
  return o
}
export async function open(ch, p) {
  try { return new Uint8Array(await crypto.subtle.decrypt(params(p), ch.key, p.slice(HEADER))) } catch { return null }
}

const IDX = [-1, -1, -1, -1, 2, 4, 6, 8]
const STEP = [7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31, 34, 37, 41, 45, 50, 55, 60, 66, 73, 80, 88, 97, 107, 118, 130, 143, 157, 173, 190, 209, 230, 253, 279, 307, 337, 371, 408, 449, 494, 544, 598, 658, 724, 796, 876, 963, 1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066, 2272, 2499, 2749, 3024, 3327, 3660, 4026, 4428, 4871, 5358, 5894, 6484, 7132, 7845, 8630, 9493, 10442, 11487, 12635, 13899, 15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767]
export class Adpcm {
  pred = 0; index = 0
  step(c) {
    const s = STEP[this.index]
    let d = s >> 3
    if (c & 4) d += s
    if (c & 2) d += s >> 1
    if (c & 1) d += s >> 2
    this.pred = Math.max(-32768, Math.min(32767, c & 8 ? this.pred - d : this.pred + d))
    this.index = Math.max(0, Math.min(88, this.index + IDX[c & 7]))
  }
  encode(pcm) {
    const o = new Uint8Array(3 + FRAME / 2)
    o[0] = this.pred >> 8; o[1] = this.pred; o[2] = this.index
    for (let i = 0; i < FRAME; i++) {
      const s = STEP[this.index]
      let d = pcm[i] - this.pred, c = 0
      if (d < 0) { c = 8; d = -d }
      if (d >= s) { c |= 4; d -= s }
      if (d >= s >> 1) { c |= 2; d -= s >> 1 }
      if (d >= s >> 2) c |= 1
      this.step(c)
      o[3 + (i >> 1)] |= i & 1 ? c : c << 4
    }
    return o
  }
  static decode(b) {
    if (b.length !== 3 + FRAME / 2 || b[2] > 88) return null
    const a = new Adpcm(), o = new Int16Array(FRAME)
    a.pred = (b[0] << 24 >> 16) | b[1]; a.index = b[2]
    for (let i = 0; i < FRAME; i++) { const v = b[3 + (i >> 1)]; a.step(i & 1 ? v & 15 : v >> 4); o[i] = a.pred }
    return o
  }
}

export class Fx {
  hx = 0; hy = 0; lp = 0
  radio(p) {
    let peak = 0
    for (let i = 0; i < p.length; i++) {
      const x = p[i] / 32768, h = 0.82 * (this.hy + x - this.hx)
      this.hx = x; this.hy = h
      this.lp += 0.75 * (h - this.lp)
      const y = Math.tanh(this.lp * 3.2) * 0.8
      peak = Math.max(peak, Math.abs(y)); p[i] = y * 32767
    }
    return peak
  }
  static #split(n, f) {
    return Array.from({ length: n }, (_, k) => Int16Array.from({ length: FRAME }, (_, i) => f(k * FRAME + i, n * FRAME)))
  }
  static roger() {
    return Fx.#split(6, (i, n) => Math.sin(2 * Math.PI * (i < n / 2 ? 1250 : 940) * i / 8000) * Math.min(1, Math.min(i, n - 1 - i) / 60) * 9000)
  }
  static squelch() { return Fx.#split(5, (i, n) => (Math.random() * 2 - 1) * 5000 * (1 - i / n)) }
}

export class Jitter {
  buf = new Map(); cur = null; done = null
  constructor(tail, pre = 10) { this.tail = tail; this.pre = pre }
  get busy() { return this.cur !== null }
  get speaker() { return this.cur ? this.s : 0 }
  audio(s, b, seq, pcm, now) {
    if (seq < 0 || seq > 4000) return
    const k = s + ':' + b
    if (this.cur) { if (this.cur !== k) return } else {
      if (this.done === k) return
      this.cur = k; this.s = s; this.buf.clear(); this.next = 0; this.total = -1; this.waited = 0; this.tp = -1; this.last = null
      this.playing = false; this.t0 = now
    }
    if (this.tp >= 0) return
    if (!this.playing) this.next = this.buf.size ? Math.min(this.next, seq) : seq
    if (seq >= this.next) this.buf.set(seq, pcm)
  }
  end(s, b, n) { if (this.cur === s + ':' + b) this.total = n }
  reset() { if (this.cur) this.#finish() }
  #finish() { this.done = this.cur; this.cur = null; this.buf.clear() }
  pull(now) {
    if (!this.cur) return null
    if (!this.playing) {
      if (this.buf.size < this.pre && this.total < 0 && now - this.t0 < 600) return null
      this.playing = true
    }
    if (this.tp >= 0) return this.#tail()
    const f = this.buf.get(this.next)
    if (f) { this.buf.delete(this.next++); this.waited = 0; return this.last = f }
    if (this.total >= 0 && this.next >= this.total) { this.tp = 0; return this.#tail() }
    if (this.buf.size) this.next++
    else if (++this.waited > 50) { this.tp = 0; return this.#tail() }
    const o = this.last ? this.last.map(x => x / 3) : new Int16Array(FRAME)
    this.last = null
    return o
  }
  #tail() { const f = this.tail[this.tp++]; if (this.tp >= this.tail.length) this.#finish(); return f }
}

/** link: {send(bytes), central, net}. net: internetes kapcsolat, sok tarssal egyszerre. */
export class Mesh {
  links = new Map(); peers = new Map(); seen = new Set(); viaNet = new Map(); out = Promise.resolve(); in = Promise.resolve()
  onSignal = () => { }; near = new Map(); onAudio = () => { }; onEnd = () => { }; outbox = []; nextAt = 0
  constructor(ch) {
    this.ch = ch
    const r = crypto.getRandomValues(new Int32Array(2)); this.id = r[0] || 1; this.burst = r[1]
  }
  setChannel(c) { this.ch = c; this.peers.clear(); this.viaNet.clear(); this.outbox = [] }
  add(l) { this.links.set(l, 0); if (l.central) l.send(hello(this.id)) }
  remove(l) { this.links.delete(l) }
  live(now) { return [...this.peers.values()].filter(p => now - p.seen < 16000).sort((a, b) => a.name.localeCompare(b.name, 'hu')) }
  newBurst() { return this.burst = (this.burst + 1) | 0 }
  sendAudio(b, q, d, now) {
    if (!q && !this.live(now).length) { if (this.outbox.length >= 5) this.outbox.shift(); this.outbox.push({ b, at: now, packets: [], ended: false, pos: 0 }) }
    this.#send(AUDIO, b, q, d)
  }
  /** Amit senki nem hallott, megorizzuk, es valos idoben leadjuk, ha lesz valaki. Surun hivando, ha epp senki nem beszel. */
  pump(now) {
    this.outbox = this.outbox.filter(k => !(k.ended && !k.pos && now - k.at > 7.2e6))
    const k = this.outbox[0]
    if (!k?.ended || !this.live(now).length) return
    if (now - this.nextAt > 500) this.nextAt = now + 700
    while (now >= this.nextAt) {
      const p = k.packets[k.pos++]; this.nextAt += 28
      for (const l of this.links.keys()) l.send(p)
      if (k.pos >= k.packets.length) { this.outbox.shift(); this.nextAt += 1500; break }
    }
  }
  sendEnd(b, n) { this.#send(END, b, n, new Uint8Array(0)) }
  sendSignal(d) { this.#send(SIGNAL, this.newBurst(), 0, d) }
  sendPresence(n) { this.#send(PRESENCE, this.newBurst(), 0, te.encode([...n].slice(0, 20).join(''))) }
  #send(t, b, q, d) {
    const ch = this.ch
    this.out = this.out.then(async () => { const p = await seal(ch, t, this.id, b, q, d); const k = this.outbox.at(-1); if (t !== PRESENCE && k?.b === b && !k.ended) { k.packets.push(p); k.ended = t === END } for (const l of this.links.keys()) l.send(p) }).catch(console.error)
  }
  receive(from, raw, now) { this.in = this.in.then(() => this.#got(from, raw, now)).catch(console.error) }
  async #got(from, raw, now) {
    const p = parse(raw)
    if (!p || p.sender === this.id) return
    if (p.type === HELLO) {
      if (this.links.has(from)) { this.links.set(from, p.sender); if (!from.central) from.send(hello(this.id)) }
      return
    }
    if (from.net) this.viaNet.set(p.sender, now)
    const k = `${p.sender}:${p.burst}:${p.seq}:${p.type}`
    if (this.seen.has(k)) return
    this.seen.add(k)
    if (this.seen.size > 5000) for (const o of this.seen) { this.seen.delete(o); if (this.seen.size <= 4000) break }
    const ch = this.ch
    let body = null
    if (p.tag === ch.tag && !(body = await open(ch, raw))) return
    if (p.ttl > 1) {
      const f = raw.slice(); f[2]--
      for (const [l, id] of this.links) {
        if (l === from || (id && (id === p.sender || this.near.get(p.sender)?.has(id))) || (l.net && (from.net || now - (this.viaNet.get(p.sender) ?? -1e9) < 15000))) continue
        l.send(f)
      }
    }
    if (!body || ch !== this.ch) return
    if (p.type === AUDIO) { const a = Adpcm.decode(body); if (a) this.onAudio(p.sender, p.burst, p.seq, a) }
    else if (p.type === END) this.onEnd(p.sender, p.burst, p.seq)
    else if (p.type === SIGNAL) this.onSignal(p.sender, body)
    else this.peers.set(p.sender, { name: td.decode(body), seen: now, net: !!from.net })
  }
}

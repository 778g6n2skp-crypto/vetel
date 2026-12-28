import { LocalLink } from './links.js'
const HERE = 0, OFFER = 1, ANSWER = 2
const te = new TextEncoder(), td = new TextDecoder()

/**
 * Magatol osszekapcsolja az egy Wi-Fin levo telefonokat. Az adatcsere a Mesh-en megy: elobb neten,
 * kesobb a mar meglevo kozvetlen kapcsolatokon, igy net nelkul is helyre tud allni.
 */
export class Trip {
  links = new Map(); trying = new Map(); next = new Map(); fails = new Map(); on = false; holding = false; queue = Promise.resolve()
  constructor(mesh, mic) {
    this.mesh = mesh; this.mic = mic
    mesh.onSignal = (from, d) => this.#signal(from, d)
    this.timer = setInterval(() => this.#here(), 3000)
  }
  get count() { return [...this.links.values()].filter(l => l.open).length }
  has(id) { return !!this.links.get(id)?.open }
  enable() { this.on = true }
  async begin() {
    this.on = true; this.fails.clear(); this.next.clear()
    if (!this.holding) { this.holding = true; try { await this.mic.open() } catch { } }
    this.#here()
  }
  settle() { if (this.holding) { this.holding = false; this.mic.close() } }
  reset() { for (const l of [...this.links.values(), ...this.trying.values()]) l.close(); this.links.clear(); this.trying.clear(); this.next.clear(); this.fails.clear(); this.mesh.near.clear() }
  close() { clearInterval(this.timer); this.settle(); this.reset(); this.on = false }
  breakOne() { this.links.values().next().value?.close(() => { }) }

  #send(to, kind, bytes) {
    const d = new Uint8Array(5 + bytes.length)
    new DataView(d.buffer).setInt32(0, to); d[4] = kind; d.set(bytes, 5)
    this.mesh.sendSignal(d)
  }
  #here() {
    if (!this.on) return
    for (const [id, l] of this.links) if (l.dead) this.links.delete(id)
    const ids = [...this.links].filter(([, l]) => l.open).map(([id]) => id).slice(0, 40), b = new Uint8Array(ids.length * 4), v = new DataView(b.buffer)
    ids.forEach((id, i) => v.setInt32(i * 4, id))
    this.#send(0, HERE, b)
  }
  #make(id, central) {
    this.trying.get(id)?.close()
    const l = new LocalLink(this.mesh, central, ok => {
      if (ok) { if (this.links.get(id) !== l) this.links.get(id)?.close(); this.links.set(id, l); this.fails.delete(id) }
      else if (this.links.get(id) === l) this.links.delete(id)
      if (this.trying.get(id) === l) this.trying.delete(id)
    }, id)
    this.trying.set(id, l)
    setTimeout(() => {
      if (l.open || l.dead) return
      l.close()
      if (this.trying.get(id) === l) this.trying.delete(id)
      const n = (this.fails.get(id) || 0) + 1; this.fails.set(id, n)
      this.next.set(id, performance.now() + (this.holding ? 1000 : Math.min(120000, 8000 * 2 ** n)))
    }, 9000)
    return l
  }
  /** Egyszerre egy ajanlat keszul. A mikrofont csak akkor nyitja, ha epp senki nem beszel. */
  #work(f) {
    this.queue = this.queue.then(async () => {
      const own = !this.holding && this.mic.idle()
      if (own) try { await this.mic.open() } catch { }
      try { await f() } finally { if (own) this.mic.close() }
    }).catch(console.error)
  }
  #signal(from, d) {
    if (!this.on || d.length < 5) return
    const v = new DataView(d.buffer, d.byteOffset, d.length), to = v.getInt32(0), kind = d[4]
    if (kind === HERE) {
      const s = new Set(); for (let i = 5; i + 4 <= d.length; i += 4) s.add(v.getInt32(i))
      this.mesh.near.set(from, s)
      if (this.mesh.id < from && !this.has(from) && !this.trying.has(from) && performance.now() >= (this.next.get(from) || 0)) {
        const l = this.#make(from, true)
        this.#work(async () => { if (!l.dead) this.#send(from, OFFER, te.encode(await l.offer())) })
      }
      return
    }
    if (to !== this.mesh.id) return
    const t = td.decode(d.subarray(5))
    if (kind === OFFER) { const l = this.#make(from, false); this.#work(async () => { if (!l.dead) this.#send(from, ANSWER, te.encode(await l.answer(t))) }) }
    else if (kind === ANSWER) { const l = this.trying.get(from); if (l?.central && l.pc.signalingState === 'have-local-offer') l.accept(t).catch(console.error) }
  }
}

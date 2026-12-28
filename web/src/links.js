import mqtt from 'mqtt'

/** Internet: nyilvanos MQTT-kozvetitokon megy, csak titkositott csomag. Ket kiszolgalo, hogy az egyik kiesese ne szamitson. */
export const BROKERS = ['wss://broker.emqx.io:8084/mqtt', 'wss://broker.hivemq.com:8884/mqtt']
export class NetLink {
  net = true; central = false; queue = []; clients = []
  constructor(mesh, topic, brokers = BROKERS) {
    this.mesh = mesh; this.topic = topic
    for (const url of brokers) {
      const c = mqtt.connect(url, { reconnectPeriod: 4000, connectTimeout: 8000, keepalive: 30, queueQoSZero: false, clientId: 'v' + Math.random().toString(36).slice(2) })
      c.on('connect', () => c.subscribe(this.topic))
      c.on('error', () => { })
      c.on('message', (t, m) => {
        if (t !== this.topic) return
        for (let i = 0; i + 1 < m.length;) { const n = m[i]; if (i + 1 + n > m.length) break; mesh.receive(this, Uint8Array.from(m.subarray(i + 1, i + 1 + n)), performance.now()); i += 1 + n }
      })
      this.clients.push(c)
    }
  }
  get up() { return this.clients.some(c => c.connected) }
  retune(topic) { for (const c of this.clients) if (c.connected) { c.unsubscribe(this.topic); c.subscribe(topic) } this.topic = topic; this.queue = [] }
  send(p) { // 90 ms-onkent egy uzenetbe gyujtve
    if (p.length > 255) return
    this.queue.push(p)
    if (!this.timer) this.timer = setTimeout(() => {
      this.timer = 0
      const q = this.queue.splice(0), m = new Uint8Array(q.reduce((a, b) => a + b.length + 1, 0))
      let i = 0
      for (const p of q) { m[i++] = p.length; m.set(p, i); i += p.length }
      if (m.length) for (const c of this.clients) if (c.connected) c.publish(this.topic, m)
    }, 90)
  }
  close() { clearTimeout(this.timer); for (const c of this.clients) c.end(true) }
}

/** Kozvetlen kapcsolat kozos hotspoton, net nelkul. A ket telefon QR-koddal cserel adatot. */
const pick = (s, r) => (s.match(r) || [])[1]
export function pack(sdp) {
  const hex = pick(sdp, /a=fingerprint:sha-256 ([0-9A-F:]+)/i)
  const c = [...sdp.matchAll(/a=candidate:\S+ 1 udp \d+ (\S+) (\d+) typ host/gi)].map(m => m[1] + ' ' + m[2])
  const v4 = c.filter(x => /^\d+\./.test(x) && !x.startsWith('127.'))
  return ['V1', pick(sdp, /a=ice-ufrag:(\S+)/), pick(sdp, /a=ice-pwd:(\S+)/), hex.replace(/:/g, ''), ...(v4.length ? v4 : c).slice(0, v4.length ? 3 : 1)].join('|')
}
export function unpack(t, answer) {
  const [v, u, p, f, ...c] = t.split('|')
  if (v !== 'V1' || !/^[\w+/]{4,}$/.test(u) || !/^[\w+/]{22,}$/.test(p) || !/^[0-9a-f]{64}$/i.test(f) || c.some(x => !/^[\w.:-]+ \d+$/.test(x))) throw new Error('Ez nem Vétel-kód')
  return ['v=0', 'o=- 1 2 IN IP4 127.0.0.1', 's=-', 't=0 0', 'a=group:BUNDLE 0', 'm=application 9 UDP/DTLS/SCTP webrtc-datachannel', 'c=IN IP4 0.0.0.0',
    ...c.map((x, i) => `a=candidate:${i + 1} 1 udp ${2122260223 - i} ${x} typ host generation 0`), `a=ice-ufrag:${u}`, `a=ice-pwd:${p}`,
    `a=fingerprint:sha-256 ${f.toUpperCase().match(/../g).join(':')}`, `a=setup:${answer ? 'active' : 'actpass'}`, 'a=mid:0', 'a=sctp-port:5000', 'a=max-message-size:262144', ''].join('\r\n')
}
const gathered = pc => new Promise(r => {
  if (pc.iceGatheringState === 'complete') return r()
  pc.addEventListener('icegatheringstatechange', () => pc.iceGatheringState === 'complete' && r()); setTimeout(r, 3000)
})
export class LocalLink {
  net = false
  constructor(mesh, central, onState, peer = 0) {
    this.peer = peer
    this.mesh = mesh; this.central = central
    this.pc = new RTCPeerConnection()
    this.dc = this.pc.createDataChannel('v', { negotiated: true, id: 1, ordered: false, maxRetransmits: 2 })
    this.dc.binaryType = 'arraybuffer'
    this.dc.onopen = () => { this.open = true; mesh.add(this); if (peer) mesh.links.set(this, peer); onState?.(true) }
    this.dc.onclose = () => this.close(onState)
    this.dc.onmessage = e => mesh.receive(this, new Uint8Array(e.data), performance.now())
    this.pc.onconnectionstatechange = () => this.pc.connectionState === 'failed' && this.close(onState)
  }
  async offer() { await this.pc.setLocalDescription(await this.pc.createOffer()); await gathered(this.pc); return pack(this.pc.localDescription.sdp) }
  async answer(t) {
    await this.pc.setRemoteDescription({ type: 'offer', sdp: unpack(t, false) })
    await this.pc.setLocalDescription(await this.pc.createAnswer()); await gathered(this.pc)
    return pack(this.pc.localDescription.sdp)
  }
  accept(t) { return this.pc.setRemoteDescription({ type: 'answer', sdp: unpack(t, true) }) }
  send(p) { if (this.dc.readyState === 'open' && this.dc.bufferedAmount < 20000) this.dc.send(p) }
  close(cb) { if (this.dead) return; this.dead = true; this.open = false; this.mesh.remove(this); this.pc.close(); cb?.(false) }
}

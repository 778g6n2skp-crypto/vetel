import CryptoKit
import Foundation

// Ugyanaz a formatum, mint android/.../core/*.java. Egyutt modositsd oket.

enum Proto {
    static let version: UInt8 = 1, header = 20, tagLen = 16, maxTTL = 6
    static let audio: UInt8 = 1, end: UInt8 = 2, presence: UInt8 = 3, hello: UInt8 = 4

    struct Channel {
        let key: [UInt8]
        let tag: Int32
        let topic: String
        init(freq: String, code: String) {
            let c = code.precomposedStringWithCanonicalMapping
            key = Array(SHA256.hash(data: Data("VETEL1|\(freq)|\(c)".utf8)))
            let h = Array(SHA256.hash(data: Data(Array("tag|".utf8) + key)))
            tag = Proto.int(h, 0)
            topic = "vetel1/" + h[4..<20].map { String(format: "%02x", $0) }.joined()
        }
    }

    struct Packet {
        let type: UInt8, ttl: Int, tag: Int32, sender: Int32, burst: Int32, seq: Int32
    }

    static func int(_ b: [UInt8], _ o: Int) -> Int32 {
        var v: UInt32 = 0
        for i in 0..<4 { v = v << 8 | UInt32(b[o + i]) }
        return Int32(bitPattern: v)
    }

    private static func bytes(_ v: Int32) -> [UInt8] {
        let u = UInt32(bitPattern: v)
        return [UInt8(truncatingIfNeeded: u >> 24), UInt8(truncatingIfNeeded: u >> 16),
                UInt8(truncatingIfNeeded: u >> 8), UInt8(truncatingIfNeeded: u)]
    }

    private static func head(_ type: UInt8, _ ttl: Int, _ tag: Int32, _ s: Int32, _ b: Int32, _ q: Int32) -> [UInt8] {
        var h: [UInt8] = [version, type, UInt8(ttl), 0]
        h += bytes(tag)
        h += bytes(s)
        h += bytes(b)
        h += bytes(q)
        return h
    }

    static func helloPacket(_ sender: Int32) -> [UInt8] { head(hello, 0, 0, sender, 0, 0) }

    static func parse(_ p: [UInt8]) -> Packet? {
        guard p.count >= header, p[0] == version, p[1] >= audio, p[1] <= hello, Int(p[2]) <= maxTTL else { return nil }
        if p[1] != hello && p.count < header + tagLen { return nil }
        return Packet(type: p[1], ttl: Int(p[2]), tag: int(p, 4), sender: int(p, 8), burst: int(p, 12), seq: int(p, 16))
    }

    static func seal(_ ch: Channel, _ type: UInt8, _ s: Int32, _ b: Int32, _ q: Int32, _ body: [UInt8]) -> [UInt8]? {
        let h = head(type, maxTTL, ch.tag, s, b, q)
        var aad = h
        aad[2] = 0
        guard let n = try? AES.GCM.Nonce(data: Data(h[8..<20])),
              let box = try? AES.GCM.seal(Data(body), using: SymmetricKey(data: ch.key), nonce: n, authenticating: Data(aad))
        else { return nil }
        return h + Array(box.ciphertext) + Array(box.tag)
    }

    static func open(_ ch: Channel, _ p: [UInt8]) -> [UInt8]? {
        guard p.count >= header + tagLen else { return nil }
        var aad = Array(p[0..<header])
        aad[2] = 0
        let cut = p.count - tagLen
        guard let n = try? AES.GCM.Nonce(data: Data(p[8..<20])),
              let box = try? AES.GCM.SealedBox(nonce: n, ciphertext: Data(p[header..<cut]), tag: Data(p[cut...])),
              let d = try? AES.GCM.open(box, using: SymmetricKey(data: ch.key), authenticating: Data(aad))
        else { return nil }
        return Array(d)
    }
}

struct Adpcm {
    static let rate = 8000, frame = 240, bytes = 3 + 240 / 2
    private static let idx = [-1, -1, -1, -1, 2, 4, 6, 8]
    private static let steps: [Int] = [
        7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31, 34, 37, 41, 45, 50, 55,
        60, 66, 73, 80, 88, 97, 107, 118, 130, 143, 157, 173, 190, 209, 230, 253, 279, 307, 337, 371, 408, 449, 494,
        544, 598, 658, 724, 796, 876, 963, 1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066, 2272, 2499, 2749, 3024,
        3327, 3660, 4026, 4428, 4871, 5358, 5894, 6484, 7132, 7845, 8630, 9493, 10442, 11487, 12635, 13899, 15289,
        16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767]
    private var pred = 0, index = 0

    private mutating func step(_ code: Int) {
        let s = Adpcm.steps[index]
        var d = s >> 3
        if code & 4 != 0 { d += s }
        if code & 2 != 0 { d += s >> 1 }
        if code & 1 != 0 { d += s >> 2 }
        pred = max(-32768, min(32767, code & 8 != 0 ? pred - d : pred + d))
        index = max(0, min(88, index + Adpcm.idx[code & 7]))
    }

    mutating func encode(_ pcm: [Int16]) -> [UInt8] {
        var o = [UInt8](repeating: 0, count: Adpcm.bytes)
        let u = UInt16(bitPattern: Int16(pred))
        o[0] = UInt8(u >> 8)
        o[1] = UInt8(u & 255)
        o[2] = UInt8(index)
        for i in 0..<Adpcm.frame {
            let s = Adpcm.steps[index]
            var d = Int(pcm[i]) - pred
            var c = 0
            if d < 0 { c = 8; d = -d }
            if d >= s { c |= 4; d -= s }
            if d >= s >> 1 { c |= 2; d -= s >> 1 }
            if d >= s >> 2 { c |= 1 }
            step(c)
            o[3 + i / 2] |= UInt8(i & 1 == 0 ? c << 4 : c)
        }
        return o
    }

    static func decode(_ b: [UInt8]) -> [Int16]? {
        guard b.count == bytes, b[2] <= 88 else { return nil }
        var a = Adpcm()
        a.pred = Int(Int16(bitPattern: UInt16(b[0]) << 8 | UInt16(b[1])))
        a.index = Int(b[2])
        var o = [Int16](repeating: 0, count: frame)
        for i in 0..<frame {
            let v = Int(b[3 + i / 2])
            a.step(i & 1 == 0 ? v >> 4 : v & 15)
            o[i] = Int16(a.pred)
        }
        return o
    }
}

/// Kisimitja a Bluetooth egyenetlenseget. Egyszerre egy beszelo szol.
final class Jitter {
    private struct Key: Equatable { var s: Int32; var b: Int32 }
    private var buf: [Int: [Int16]] = [:]
    private let tail: [[Int16]]
    private var cur: Key?, done: Key?
    private var next = 0, total = -1, waited = 0, tailPos = -1
    private var started = 0.0, playing = false
    private var last: [Int16]?

    init(tail: [[Int16]]) { self.tail = tail }

    var busy: Bool { cur != nil }
    var speaker: Int32 { cur?.s ?? 0 }

    func audio(_ s: Int32, _ b: Int32, _ seq: Int, _ pcm: [Int16], now: Double) {
        guard seq >= 0, seq <= 4000 else { return }
        let k = Key(s: s, b: b)
        if let c = cur {
            if c != k { return }
        } else {
            if done == k { return }
            cur = k
            buf = [:]; next = 0; total = -1; waited = 0; tailPos = -1; last = nil; playing = false
            started = now
        }
        if tailPos >= 0 { return }
        if !playing { next = buf.isEmpty ? seq : min(next, seq) }
        if seq >= next { buf[seq] = pcm }
    }

    func end(_ s: Int32, _ b: Int32, _ count: Int) { if cur == Key(s: s, b: b) { total = count } }

    func reset() { if cur != nil { finish() } }

    private func finish() { done = cur; cur = nil; buf = [:] }

    func pull(now: Double) -> [Int16]? {
        guard busy else { return nil }
        if !playing {
            if buf.count < 10 && total < 0 && now - started < 0.6 { return nil }
            playing = true
        }
        if tailPos >= 0 { return nextTail() }
        if let f = buf.removeValue(forKey: next) {
            next += 1; waited = 0; last = f
            return f
        }
        if total >= 0 && next >= total { tailPos = 0; return nextTail() }
        if !buf.isEmpty { next += 1; return conceal() }
        waited += 1
        if waited > 50 { tailPos = 0; return nextTail() }
        return conceal()
    }

    private func nextTail() -> [Int16]? {
        guard tailPos < tail.count else { finish(); return nil }
        let f = tail[tailPos]
        tailPos += 1
        if tailPos >= tail.count { finish() }
        return f
    }

    private func conceal() -> [Int16] {
        let o = last?.map { $0 / 3 } ?? [Int16](repeating: 0, count: Adpcm.frame)
        last = nil
        return o
    }
}

struct Fx {
    private var hpX = 0.0, hpY = 0.0, lp = 0.0

    mutating func radio(_ p: inout [Int16]) -> Float {
        var peak = 0.0
        for i in p.indices {
            let x = Double(p[i]) / 32768
            let h = 0.82 * (hpY + x - hpX)
            hpX = x; hpY = h
            lp += 0.75 * (h - lp)
            let y = tanh(lp * 3.2) * 0.8
            peak = max(peak, abs(y))
            p[i] = Int16(y * 32767)
        }
        return Float(peak)
    }

    private static func split(_ a: [Int16]) -> [[Int16]] {
        stride(from: 0, to: a.count, by: Adpcm.frame).map { Array(a[$0..<$0 + Adpcm.frame]) }
    }

    static func roger() -> [[Int16]] {
        let n = 6 * Adpcm.frame
        var a = [Int16](repeating: 0, count: n)
        for i in 0..<n {
            let hz: Double = i < n / 2 ? 1250 : 940
            let env = min(1.0, Double(min(i, n - 1 - i)) / 60)
            a[i] = Int16(sin(2 * Double.pi * hz * Double(i) / 8000) * env * 9000)
        }
        return split(a)
    }

    static func squelch() -> [[Int16]] {
        let n = 5 * Adpcm.frame
        var a = [Int16](repeating: 0, count: n)
        for i in 0..<n {
            a[i] = Int16(Double.random(in: -1...1) * 5000 * (1 - Double(i) / Double(n)))
        }
        return split(a)
    }
}

protocol MeshLink: AnyObject {
    var isCentral: Bool { get }
    /// true, ha internetes ut, sok tarssal egyszerre
    var isNet: Bool { get }
    func send(_ p: [UInt8])
}

extension MeshLink { var isNet: Bool { false } }

/// Csomagok kiszurese, megfejtese es tovabbadasa. Csak a radio sorarol hivhato.
final class Mesh {
    struct Peer { var name: String; var hops: Int; var seen: Double; var net: Bool }
    /// Amit senki nem hallott, megorizzuk, es leadjuk, ha lesz valaki hallotavon.
    private struct Kept { let burst: Int32; let at: Double; var packets: [[UInt8]] = []; var ended = false; var pos = 0 }
    private var outbox: [Kept] = [], nextAt = 0.0, viaNet: [Int32: Double] = [:]
    let myId: Int32
    private(set) var channel: Proto.Channel
    private var links: [(link: MeshLink, id: Int32)] = []
    private var peers: [Int32: Peer] = [:]
    private var seen = Set<String>(), order: [String] = []
    private var burst: Int32
    var onAudio: (Int32, Int32, Int, [Int16]) -> Void = { _, _, _, _ in }
    var onEnd: (Int32, Int32, Int) -> Void = { _, _, _ in }

    init(channel: Proto.Channel, id: Int32 = Int32.random(in: 1...Int32.max), burst: Int32 = Int32.random(in: Int32.min...Int32.max)) {
        self.channel = channel
        myId = id
        self.burst = burst
    }

    func setChannel(_ c: Proto.Channel) { channel = c; peers = [:]; viaNet = [:]; outbox = [] }

    func addLink(_ l: MeshLink) {
        links.append((l, 0))
        if l.isCentral { l.send(Proto.helloPacket(myId)) }
    }
    func removeLink(_ l: MeshLink) { links.removeAll { $0.link === l } }
    func linkedTo(_ id: Int32) -> Bool { links.contains { $0.id == id } }
    func linkId(_ l: MeshLink) -> Int32 { links.first { $0.link === l }?.id ?? 0 }

    func livePeers(now: Double) -> [Peer] {
        peers.values.filter { now - $0.seen < 16 }.sorted { $0.name.lowercased() < $1.name.lowercased() }
    }
    func name(of id: Int32) -> String { peers[id]?.name ?? "" }

    func newBurst() -> Int32 { burst = burst &+ 1; return burst }
    func sendAudio(_ b: Int32, _ seq: Int, _ d: [UInt8], now: Double) {
        if seq == 0 && livePeers(now: now).isEmpty {
            if outbox.count >= 5 { outbox.removeFirst() }
            outbox.append(Kept(burst: b, at: now))
        }
        originate(Proto.audio, b, seq, d)
    }
    var kept: Int { outbox.count }

    /// Surun hivando, ha epp senki nem beszel. Valos idoben adja le a megorzott uzeneteket.
    func pump(now: Double) {
        outbox.removeAll { $0.ended && $0.pos == 0 && now - $0.at > 7200 }
        guard let k = outbox.first, k.ended, !livePeers(now: now).isEmpty else { return }
        if now - nextAt > 0.5 { nextAt = now + 0.7 }
        guard now >= nextAt else { return }
        let p = k.packets[k.pos]
        outbox[0].pos += 1
        nextAt += 0.028
        if k.pos + 1 >= k.packets.count { outbox.removeFirst(); nextAt += 1.5 }
        for l in targets(except: nil) { l.send(p) }
    }
    func sendEnd(_ b: Int32, _ count: Int) { originate(Proto.end, b, count, []) }
    func sendPresence(_ name: String) {
        var n = name
        while n.utf8.count > 40 { n.removeLast() }
        originate(Proto.presence, newBurst(), 0, Array(n.utf8))
    }

    private func originate(_ t: UInt8, _ b: Int32, _ q: Int, _ body: [UInt8]) {
        guard let p = Proto.seal(channel, t, myId, b, Int32(q), body) else { return }
        if t != Proto.presence, let i = outbox.indices.last, outbox[i].burst == b, !outbox[i].ended {
            outbox[i].packets.append(p)
            outbox[i].ended = t == Proto.end
        }
        for l in targets(except: nil) { l.send(p) }
    }

    private func targets(except: MeshLink?) -> [MeshLink] {
        var best: [Int32: MeshLink] = [:]
        var out: [MeshLink] = []
        let skip = except.map { linkId($0) } ?? 0
        for (l, id) in links {
            if l === except || (id != 0 && id == skip) { continue }
            if id == 0 { out.append(l); continue }
            if best[id] == nil || l.isCentral == (myId < id) { best[id] = l }
        }
        return out + Array(best.values)
    }

    func onPacket(_ from: MeshLink, _ raw: [UInt8], now: Double) {
        guard let p = Proto.parse(raw), p.sender != myId else { return }
        if p.type == Proto.hello {
            guard let i = links.firstIndex(where: { $0.link === from }) else { return }
            links[i].id = p.sender
            if !from.isCentral { from.send(Proto.helloPacket(myId)) }
            return
        }
        if from.isNet { viaNet[p.sender] = now }
        let k = "\(p.sender):\(p.burst):\(p.seq):\(p.type)"
        guard seen.insert(k).inserted else { return }
        order.append(k)
        if order.count > 5000 {
            for o in order[0..<1000] { seen.remove(o) }
            order.removeFirst(1000)
        }
        var body: [UInt8]?
        if p.tag == channel.tag {
            body = Proto.open(channel, raw)
            if body == nil { return }
        }
        if p.ttl > 1 {
            var f = raw
            f[2] = UInt8(p.ttl - 1)
            let online = from.isNet || now - (viaNet[p.sender] ?? -1000) < 15
            for l in targets(except: from) where !l.isNet || !online { l.send(f) }
        }
        guard let b = body else { return }
        switch p.type {
        case Proto.audio:
            if let pcm = Adpcm.decode(b) { onAudio(p.sender, p.burst, Int(p.seq), pcm) }
        case Proto.end:
            onEnd(p.sender, p.burst, Int(p.seq))
        default:
            peers[p.sender] = Peer(name: String(decoding: b, as: UTF8.self), hops: Proto.maxTTL - p.ttl, seen: now, net: from.isNet)
        }
    }
}

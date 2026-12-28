import Foundation
import Network

/// Internetes ut: minimalis MQTT 3.1.1 kliens, ket nyilvanos kozvetiton. Csak titkositott csomag megy at rajta. A kozos `q` soron fut.
final class NetLink: MeshLink {
    static let brokers = ["broker.emqx.io", "broker.hivemq.com"]
    private let q: DispatchQueue
    private let mesh: Mesh
    private var topic: String
    private var conns: [Conn] = []
    private var queue: [UInt8] = []
    private var armed = false

    init(queue: DispatchQueue, mesh: Mesh, topic: String) {
        q = queue
        self.mesh = mesh
        self.topic = topic
        conns = NetLink.brokers.map { Conn($0, self) }
        conns.forEach { $0.open() }
    }

    var isCentral: Bool { false }
    var isNet: Bool { true }
    var up: Bool { conns.contains { $0.up } }

    func send(_ p: [UInt8]) { // 90 ms-onkent egy uzenetbe gyujtve
        guard up, p.count < 256 else { return }
        queue.append(UInt8(p.count))
        queue += p
        if armed { return }
        armed = true
        q.asyncAfter(deadline: .now() + 0.09) { [weak self] in
            guard let self = self else { return }
            self.armed = false
            let d = self.queue
            self.queue = []
            if !d.isEmpty { for c in self.conns where c.up { c.write(0x30, NetLink.str(self.topic) + d) } }
        }
    }

    func retune(_ t: String) {
        let old = topic
        topic = t
        queue = []
        for c in conns where c.up {
            c.write(0xA2, [0, 2] + NetLink.str(old))
            c.subscribe()
        }
    }

    func close() { conns.forEach { $0.close() } }

    fileprivate static func str(_ s: String) -> [UInt8] {
        let b = Array(s.utf8)
        return [UInt8(b.count >> 8), UInt8(b.count & 255)] + b
    }

    fileprivate func message(_ d: [UInt8]) {
        guard d.count > 2 else { return }
        let tl = Int(d[0]) << 8 | Int(d[1])
        var i = 2 + tl
        guard i <= d.count, String(decoding: d[2..<i], as: UTF8.self) == topic else { return }
        while i < d.count {
            let l = Int(d[i])
            i += 1
            if i + l > d.count { return }
            mesh.onPacket(self, Array(d[i..<i + l]), now: ProcessInfo.processInfo.systemUptime)
            i += l
        }
    }

    private final class Conn {
        let host: String
        unowned let net: NetLink
        private var c: NWConnection?
        private var buf: [UInt8] = []
        private var closed = false, heard = 0.0, gen = 0
        private(set) var up = false

        init(_ h: String, _ n: NetLink) { host = h; net = n }

        func open() {
            guard !closed else { return }
            gen += 1
            let mine = gen
            buf = []
            up = false
            heard = ProcessInfo.processInfo.systemUptime
            let k = NWConnection(host: NWEndpoint.Host(host), port: 8883, using: .tls)
            c = k
            k.stateUpdateHandler = { [weak self] s in
                guard let self = self, self.gen == mine else { return }
                switch s {
                case .ready:
                    let id = "v" + String(UInt64.random(in: 1...UInt64.max), radix: 36)
                    self.write(0x10, [0, 4, 77, 81, 84, 84, 4, 2, 0, 60] + NetLink.str(id))
                    self.read(k, mine)
                case .failed, .cancelled: self.retry(mine)
                default: break
                }
            }
            k.start(queue: net.q)
            watch(mine)
        }

        /// 20 mp-enkent eletjel; ha 45 mp-ig nincs valasz, ujrakapcsolodunk.
        private func watch(_ mine: Int) {
            net.q.asyncAfter(deadline: .now() + 20) { [weak self] in
                guard let self = self, self.gen == mine, !self.closed else { return }
                let quiet = ProcessInfo.processInfo.systemUptime - self.heard
                if quiet > (self.up ? 45 : 15) { self.retry(mine); return }
                if self.up { self.write(0xC0, []) }
                self.watch(mine)
            }
        }

        private func retry(_ mine: Int) {
            guard gen == mine else { return }
            gen += 1
            up = false
            c?.cancel()
            c = nil
            if closed { return }
            let next = gen
            net.q.asyncAfter(deadline: .now() + 4) { [weak self] in if let s = self, s.gen == next { s.open() } }
        }

        func close() {
            closed = true
            up = false
            gen += 1
            c?.cancel()
            c = nil
        }

        func subscribe() { write(0x82, [0, 1] + NetLink.str(net.topic) + [0]) }

        func write(_ type: UInt8, _ body: [UInt8]) {
            var o: [UInt8] = [type]
            var n = body.count
            repeat {
                let b = UInt8(n & 127)
                n >>= 7
                o.append(n > 0 ? b | 128 : b)
            } while n > 0
            c?.send(content: Data(o + body), completion: .contentProcessed { _ in })
        }

        private func read(_ k: NWConnection, _ mine: Int) {
            k.receive(minimumIncompleteLength: 1, maximumLength: 65536) { [weak self] d, _, end, err in
                guard let self = self, self.gen == mine else { return }
                if let d = d { self.heard = ProcessInfo.processInfo.systemUptime; self.buf += Array(d); self.parse(mine) }
                guard self.gen == mine else { return }
                if end || err != nil { self.retry(mine) } else { self.read(k, mine) }
            }
        }

        private func parse(_ mine: Int) {
            while buf.count >= 2 {
                var n = 0, sh = 0, i = 1
                while true {
                    if i >= buf.count { return }
                    let b = Int(buf[i])
                    i += 1
                    n |= (b & 127) << sh
                    sh += 7
                    if b < 128 { break }
                    if sh >= 28 { retry(mine); return }
                }
                if n > 100_000 { retry(mine); return }
                if buf.count < i + n { return }
                let type = buf[0] >> 4, d = Array(buf[i..<i + n])
                buf.removeFirst(i + n)
                if type == 2 {
                    guard n >= 2, d[1] == 0 else { retry(mine); return }
                    up = true
                    subscribe()
                } else if type == 3 { net.message(d) }
            }
        }
    }
}

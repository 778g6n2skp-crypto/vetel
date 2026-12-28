import CoreBluetooth
import Foundation

/// Bluetooth LE: a telefon egyszerre hirdet, keres, fogad es kapcsolodik. Minden a kozos `q` soron fut.
final class BleNet: NSObject {
    static let service = CBUUID(string: "7E7E1A01-446A-4C5B-9D1E-5645544C0001")
    static let char = CBUUID(string: "7E7E1A01-446A-4C5B-9D1E-5645544C0002")
    static let maxQueue = 80

    private let q: DispatchQueue
    private let mesh: Mesh
    private var cm: CBCentralManager!
    private var pm: CBPeripheralManager!
    private var local: CBMutableCharacteristic?
    private var outgoing: [UUID: OutLink] = [:]
    private var incoming: [UUID: InLink] = [:]
    private var known: [UUID: Int32] = [:]
    private var retryAt: [UUID: Double] = [:]
    private var timer: DispatchSourceTimer?
    private var stopped = false

    init(queue: DispatchQueue, mesh: Mesh) {
        q = queue
        self.mesh = mesh
        super.init()
        cm = CBCentralManager(delegate: self, queue: q)
        pm = CBPeripheralManager(delegate: self, queue: q)
        let t = DispatchSource.makeTimerSource(queue: q)
        t.schedule(deadline: .now() + 10, repeating: 10)
        t.setEventHandler { [weak self] in self?.rescan() }
        t.resume()
        timer = t
    }

    var problem: String {
        switch cm.state {
        case .poweredOff: return "Kapcsold be a Bluetootht"
        case .unauthorized: return "Engedélyezd a Bluetootht a Beállításokban"
        case .unsupported: return "Ez a telefon nem tud Bluetooth LE-t"
        default: return ""
        }
    }

    func stop() {
        stopped = true
        timer?.cancel()
        if cm.state == .poweredOn {
            cm.stopScan()
            for l in outgoing.values { cm.cancelPeripheralConnection(l.p) }
        }
        if pm.state == .poweredOn {
            pm.stopAdvertising()
            pm.removeAllServices()
        }
        reset()
    }

    private func reset() {
        for l in outgoing.values { mesh.removeLink(l) }
        for l in incoming.values { mesh.removeLink(l) }
        outgoing = [:]
        incoming = [:]
    }

    /// Az iOS egy telefont keresesenkent egyszer jelez, ezert idonkent ujrakezdjuk.
    private func rescan() {
        guard !stopped, cm.state == .poweredOn else { return }
        cm.stopScan()
        cm.scanForPeripherals(withServices: [BleNet.service])
    }

    fileprivate func pumpIncoming() { for l in incoming.values { l.pump() } }

    final class OutLink: MeshLink {
        let p: CBPeripheral
        var c: CBCharacteristic?
        var ready = false
        private var queue: [[UInt8]] = [], wrote = false
        init(_ p: CBPeripheral) { self.p = p }
        var isCentral: Bool { true }
        func send(_ d: [UInt8]) {
            if queue.count >= BleNet.maxQueue { queue.removeFirst() }
            queue.append(d)
            pump()
        }
        func pump() {
            guard let c = c, p.state == .connected else { return }
            // az elso iras elott az iOS nem mindig jelez szabad helyet
            while !queue.isEmpty && (!wrote || p.canSendWriteWithoutResponse) {
                wrote = true
                let d = queue.removeFirst()
                if d.count <= p.maximumWriteValueLength(for: .withoutResponse) {
                    p.writeValue(Data(d), for: c, type: .withoutResponse)
                }
            }
        }
    }

    final class InLink: MeshLink {
        let c: CBCentral
        unowned let net: BleNet
        private var queue: [[UInt8]] = []
        init(_ c: CBCentral, _ n: BleNet) { self.c = c; net = n }
        var isCentral: Bool { false }
        func send(_ d: [UInt8]) {
            if queue.count >= BleNet.maxQueue { queue.removeFirst() }
            queue.append(d)
            pump()
        }
        func pump() {
            guard let ch = net.local else { return }
            while let d = queue.first {
                if d.count <= c.maximumUpdateValueLength,
                   !net.pm.updateValue(Data(d), for: ch, onSubscribedCentrals: [c]) { return }
                queue.removeFirst()
            }
        }
    }

    private func drop(_ id: UUID, wait: Double) {
        guard let l = outgoing.removeValue(forKey: id) else { return }
        let peer = mesh.linkId(l)
        if peer != 0 { known[id] = peer }
        mesh.removeLink(l)
        retryAt[id] = now() + wait
        if l.p.state != .disconnected { cm.cancelPeripheralConnection(l.p) }
    }
}

func now() -> Double { ProcessInfo.processInfo.systemUptime }

extension BleNet: CBCentralManagerDelegate, CBPeripheralDelegate {
    func centralManagerDidUpdateState(_ c: CBCentralManager) {
        if c.state == .poweredOn { rescan() } else { reset() }
    }

    func centralManager(_ c: CBCentralManager, didDiscover p: CBPeripheral, advertisementData: [String: Any], rssi: NSNumber) {
        let id = p.identifier
        guard !stopped, outgoing[id] == nil, outgoing.count < 5, now() >= retryAt[id] ?? 0 else { return }
        if let k = known[id], mesh.linkedTo(k) { return }
        let l = OutLink(p)
        outgoing[id] = l
        p.delegate = self
        c.connect(p)
        q.asyncAfter(deadline: .now() + 12) { [weak self, weak l] in
            guard let self = self, let l = l, !l.ready, self.outgoing[id] === l else { return }
            self.drop(id, wait: 4)
        }
    }

    func centralManager(_ c: CBCentralManager, didConnect p: CBPeripheral) { p.discoverServices([BleNet.service]) }
    func centralManager(_ c: CBCentralManager, didFailToConnect p: CBPeripheral, error: Error?) { drop(p.identifier, wait: 4) }
    func centralManager(_ c: CBCentralManager, didDisconnectPeripheral p: CBPeripheral, error: Error?) {
        drop(p.identifier, wait: 1)
        rescan()
    }

    func peripheral(_ p: CBPeripheral, didDiscoverServices error: Error?) {
        guard let s = p.services?.first(where: { $0.uuid == BleNet.service }) else { drop(p.identifier, wait: 4); return }
        p.discoverCharacteristics([BleNet.char], for: s)
    }
    func peripheral(_ p: CBPeripheral, didDiscoverCharacteristicsFor s: CBService, error: Error?) {
        guard let c = s.characteristics?.first(where: { $0.uuid == BleNet.char }) else { drop(p.identifier, wait: 4); return }
        outgoing[p.identifier]?.c = c
        p.setNotifyValue(true, for: c)
    }
    func peripheral(_ p: CBPeripheral, didUpdateNotificationStateFor c: CBCharacteristic, error: Error?) {
        guard let l = outgoing[p.identifier], !l.ready else { return }
        guard c.isNotifying else { drop(p.identifier, wait: 4); return }
        l.ready = true
        mesh.addLink(l)
    }
    func peripheral(_ p: CBPeripheral, didModifyServices s: [CBService]) { drop(p.identifier, wait: 1) }
    func peripheralIsReady(toSendWriteWithoutResponse p: CBPeripheral) { outgoing[p.identifier]?.pump() }
    func peripheral(_ p: CBPeripheral, didUpdateValueFor c: CBCharacteristic, error: Error?) {
        guard let l = outgoing[p.identifier], let v = c.value else { return }
        mesh.onPacket(l, Array(v), now: now())
        let peer = mesh.linkId(l)
        if peer != 0 { known[p.identifier] = peer }
    }
}

extension BleNet: CBPeripheralManagerDelegate {
    func peripheralManagerDidUpdateState(_ m: CBPeripheralManager) {
        guard m.state == .poweredOn, !stopped else { return }
        m.removeAllServices()
        let c = CBMutableCharacteristic(type: BleNet.char, properties: [.write, .writeWithoutResponse, .notify],
                                        value: nil, permissions: [.writeable])
        let s = CBMutableService(type: BleNet.service, primary: true)
        s.characteristics = [c]
        local = c
        m.add(s)
    }
    func peripheralManager(_ m: CBPeripheralManager, didAdd s: CBService, error: Error?) {
        if !m.isAdvertising { m.startAdvertising([CBAdvertisementDataServiceUUIDsKey: [BleNet.service]]) }
    }
    func peripheralManager(_ m: CBPeripheralManager, central c: CBCentral, didSubscribeTo ch: CBCharacteristic) {
        if let old = incoming[c.identifier] { mesh.removeLink(old) }
        m.setDesiredConnectionLatency(.low, for: c)
        let l = InLink(c, self)
        incoming[c.identifier] = l
        mesh.addLink(l)
    }
    func peripheralManager(_ m: CBPeripheralManager, central c: CBCentral, didUnsubscribeFrom ch: CBCharacteristic) {
        if let l = incoming.removeValue(forKey: c.identifier) { mesh.removeLink(l) }
    }
    func peripheralManager(_ m: CBPeripheralManager, didReceiveWrite requests: [CBATTRequest]) {
        for r in requests {
            guard let l = incoming[r.central.identifier], let v = r.value else { continue }
            mesh.onPacket(l, Array(v), now: now())
            let peer = mesh.linkId(l)
            if peer != 0 { known[r.central.identifier] = peer }
        }
        if let f = requests.first { m.respond(to: f, withResult: .success) }
    }
    func peripheralManagerIsReady(toUpdateSubscribers m: CBPeripheralManager) { pumpIncoming() }
}

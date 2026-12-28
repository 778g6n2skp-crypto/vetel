import AVFoundation
import SwiftUI
import UIKit

/// A kepernyo allapota. A radio sajat soron fut, innen csak pillanatkepet olvasunk.
final class Radio: ObservableObject {
    @Published var on = false
    @Published var freq = UserDefaults.standard.object(forKey: "freq") as? Int ?? 5
    @Published var talking = false
    @Published var level: Float = 0
    @Published var status = "Kikapcsolva"
    @Published var who = ""
    @Published var people = ""
    @Published var needsSetup = UserDefaults.standard.string(forKey: "name") == nil

    var name: String { UserDefaults.standard.string(forKey: "name") ?? "" }
    var code: String { UserDefaults.standard.string(forKey: "code") ?? "" }

    private let q = DispatchQueue(label: "radio", qos: .userInteractive)
    private var core: Core?
    private var ui: Timer?
    private var held = false

    private final class Core {
        let mesh: Mesh, ble: BleNet, net: NetLink, voice: Voice
        var name: String
        var beacon: DispatchSourceTimer?
        init(_ q: DispatchQueue, _ ch: Proto.Channel, _ name: String) {
            self.name = name
            mesh = Mesh(channel: ch)
            voice = Voice(queue: q, mesh: mesh)
            ble = BleNet(queue: q, mesh: mesh)
            net = NetLink(queue: q, mesh: mesh, topic: ch.topic)
            q.async { [mesh, net] in mesh.addLink(net) }
            mesh.onAudio = { [unowned self] s, b, n, p in if !voice.talking { voice.jitter.audio(s, b, n, p, now: now()) } }
            mesh.onEnd = { [unowned self] s, b, n in voice.jitter.end(s, b, n) }
            let t = DispatchSource.makeTimerSource(queue: q)
            t.schedule(deadline: .now() + 1, repeating: 5)
            t.setEventHandler { [unowned self] in mesh.sendPresence(self.name) }
            t.resume()
            beacon = t
        }
        func close() { beacon?.cancel(); voice.close(); ble.stop(); net.close() }
    }

    static func text(_ f: Int) -> String { String(format: "446.%02d", f) }
    private var channel: Proto.Channel { Proto.Channel(freq: Radio.text(freq), code: code) }

    func start() {
        guard core == nil, !needsSetup else { return }
        AVAudioSession.sharedInstance().requestRecordPermission { ok in
            DispatchQueue.main.async {
                guard self.core == nil else { return }
                guard ok else { self.status = "Engedélyezd a mikrofont a Beállításokban"; return }
                self.core = Core(self.q, self.channel, self.name)
                self.on = true
                self.ui = Timer.scheduledTimer(withTimeInterval: 0.07, repeats: true) { [weak self] _ in self?.refresh() }
            }
        }
    }

    func stop() {
        ui?.invalidate()
        ui = nil
        if let c = core { q.async { c.close() } }
        core = nil
        on = false; talking = false; level = 0; status = "Kikapcsolva"; who = ""; people = ""
    }

    private func refresh() {
        guard let c = core, UIApplication.shared.applicationState == .active else { return }
        q.async {
            let ps = c.mesh.livePeers(now: now())
            let t = c.voice.talking, l = c.voice.level, sp = c.voice.jitter.speaker
            let up = c.net.up, kept = c.mesh.kept
            let nm = sp == 0 ? "" : c.mesh.name(of: sp)
            let bad = c.ble.problem.isEmpty ? c.voice.problem : c.ble.problem
            DispatchQueue.main.async {
                guard self.core === c else { return }
                self.talking = t
                self.level = l
                self.status = !bad.isEmpty ? bad : ps.isEmpty ? (up ? "Várom a többieket" : "Nincs net, Bluetoothon keresek") : "\(ps.count) társ a csatornán"
                self.who = t ? "Te beszélsz" : sp != 0 ? (nm.isEmpty ? "Valaki" : nm) + " beszél" : kept > 0 ? "Üzenet megőrizve, leadom, ha lesz valaki" : "Szabad a csatorna"
                self.people = ps.map { $0.net ? $0.name : $0.hops > 0 ? "\($0.name) (Bluetooth, \($0.hops) közvetítővel)" : "\($0.name) (Bluetooth)" }.joined(separator: ", ")
            }
        }
    }

    func tune(_ f: Int) {
        guard f != UserDefaults.standard.object(forKey: "freq") as? Int else { return }
        UserDefaults.standard.set(f, forKey: "freq")
        apply()
    }

    func save(name n: String, code c: String) {
        let t = n.trimmingCharacters(in: .whitespaces)
        UserDefaults.standard.set(t.isEmpty ? "iPhone" : t, forKey: "name")
        UserDefaults.standard.set(c.trimmingCharacters(in: .whitespaces).lowercased(), forKey: "code")
        needsSetup = false
        apply()
        start()
    }

    private func apply() {
        guard let c = core else { return }
        let ch = channel, n = name
        q.async {
            c.voice.release()
            c.voice.jitter.reset()
            c.mesh.setChannel(ch)
            c.net.retune(ch.topic)
            c.name = n
            c.mesh.sendPresence(n)
        }
    }

    func press() {
        guard !held else { return }
        held = true
        guard let c = core else { start(); return }
        q.async {
            let ok = c.voice.press()
            DispatchQueue.main.async {
                if ok { UIImpactFeedbackGenerator(style: .heavy).impactOccurred() }
                else { UINotificationFeedbackGenerator().notificationOccurred(.error) }
            }
        }
    }

    func release() {
        guard held else { return }
        held = false
        if let c = core { q.async { c.voice.release() } }
    }
}

import AVFoundation

/// Mikrofon es hangszoro. A kozos `q` soron fut, kiveve a mikrofon visszahivasat.
final class Voice {
    let jitter = Jitter(tail: Fx.squelch())
    private let q: DispatchQueue
    private let mesh: Mesh
    private let out = AVAudioEngine(), player = AVAudioPlayerNode()
    private var mic: AVAudioEngine?
    private let playFormat = AVAudioFormat(commonFormat: .pcmFormatFloat32, sampleRate: 8000, channels: 1, interleaved: false)!
    private let micFormat = AVAudioFormat(commonFormat: .pcmFormatInt16, sampleRate: 8000, channels: 1, interleaved: true)!
    private var timer: DispatchSourceTimer?
    private var queued = 0, epoch = 0
    private var pending: [Int16] = [], enc = Adpcm(), fx = Fx(), burst: Int32 = 0, seq = 0
    private(set) var talking = false
    private(set) var level: Float = 0
    private(set) var problem = ""
    private var observers: [NSObjectProtocol] = []

    init(queue: DispatchQueue, mesh: Mesh) {
        q = queue
        self.mesh = mesh
        out.attach(player)
        out.connect(player, to: out.mainMixerNode, format: playFormat)
        let nc = NotificationCenter.default
        observers.append(nc.addObserver(forName: .AVAudioEngineConfigurationChange, object: out, queue: nil) { [weak self] _ in
            self?.q.async { self?.start() }
        })
        observers.append(nc.addObserver(forName: AVAudioSession.interruptionNotification, object: nil, queue: nil) { [weak self] n in
            let raw = n.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt
            self?.q.async {
                if raw == AVAudioSession.InterruptionType.ended.rawValue { self?.start() } else { self?.release() }
            }
        })
        let t = DispatchSource.makeTimerSource(queue: q)
        t.schedule(deadline: .now(), repeating: .milliseconds(15))
        t.setEventHandler { [weak self] in self?.tick() }
        t.resume()
        timer = t
        q.async { self.start() } // csak a timer beallitasa utan
    }

    /// A lejatszo vegig fut (csendet jatszik), ez tartja eletben az appot zarolt kepernyonel.
    private func start() {
        guard timer != nil else { return }
        do {
            let s = AVAudioSession.sharedInstance()
            try s.setCategory(.playAndRecord, mode: .default, options: [.defaultToSpeaker, .allowBluetoothA2DP, .mixWithOthers])
            try s.setActive(true)
            if !out.isRunning { try out.start() }
            epoch += 1
            queued = 0
            player.stop()
            player.play()
            problem = ""
        } catch { problem = "Nem indul a hang, zárd be a többi hívást" }
    }

    private func tick() {
        if !talking && !jitter.busy { mesh.pump(now: now()) }
        guard out.isRunning else { return }
        while queued < 4 {
            guard let f = jitter.pull(now: now()) else {
                if queued == 0 && !talking { level = 0 }
                return
            }
            guard let b = AVAudioPCMBuffer(pcmFormat: playFormat, frameCapacity: AVAudioFrameCount(f.count)),
                  let d = b.floatChannelData?[0] else { return }
            b.frameLength = AVAudioFrameCount(f.count)
            var pk: Float = 0
            for i in f.indices { d[i] = Float(f[i]) / 32768; pk = max(pk, abs(d[i])) }
            level = pk
            queued += 1
            let e = epoch
            player.scheduleBuffer(b) { [weak self] in
                self?.q.async { if let s = self, s.epoch == e { s.queued -= 1 } }
            }
        }
    }

    func press() -> Bool {
        if jitter.busy || talking { return false }
        let e = AVAudioEngine()
        let input = e.inputNode
        let f = input.outputFormat(forBus: 0)
        guard f.sampleRate > 0, f.channelCount > 0, let conv = AVAudioConverter(from: f, to: micFormat) else {
            problem = "Nem érem el a mikrofont"
            return false
        }
        burst = mesh.newBurst()
        let mine = burst
        input.installTap(onBus: 0, bufferSize: 1024, format: f) { [weak self, micFormat] buf, _ in
            let cap = AVAudioFrameCount(Double(buf.frameLength) * 8000 / f.sampleRate) + 32
            guard let o = AVAudioPCMBuffer(pcmFormat: micFormat, frameCapacity: cap) else { return }
            var used = false
            var err: NSError?
            conv.convert(to: o, error: &err) { _, st in
                if used { st.pointee = .noDataNow; return nil }
                used = true
                st.pointee = .haveData
                return buf
            }
            guard err == nil, let d = o.int16ChannelData?[0] else { return }
            let s = Array(UnsafeBufferPointer(start: d, count: Int(o.frameLength)))
            self?.q.async { self?.captured(s, mine) }
        }
        do { try e.start() } catch {
            input.removeTap(onBus: 0)
            problem = "Nem érem el a mikrofont"
            return false
        }
        problem = ""
        mic = e
        pending = []; enc = Adpcm(); fx = Fx(); seq = 0
        talking = true
        return true
    }

    private func captured(_ s: [Int16], _ b: Int32) {
        guard talking, b == burst else { return }
        pending += s
        while pending.count >= Adpcm.frame {
            var f = Array(pending[0..<Adpcm.frame])
            pending.removeFirst(Adpcm.frame)
            level = fx.radio(&f)
            mesh.sendAudio(burst, seq, enc.encode(f), now: now())
            seq += 1
        }
        if seq >= 2000 { release() }
    }

    func release() {
        guard talking else { return }
        talking = false
        level = 0
        mic?.inputNode.removeTap(onBus: 0)
        mic?.stop()
        mic = nil
        for f in Fx.roger() { mesh.sendAudio(burst, seq, enc.encode(f), now: now()); seq += 1 }
        mesh.sendEnd(burst, seq)
    }

    func close() {
        release()
        timer?.cancel()
        timer = nil
        observers.forEach { NotificationCenter.default.removeObserver($0) }
        player.stop()
        out.stop()
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
    }
}

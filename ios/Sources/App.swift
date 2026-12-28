import SwiftUI

@main
struct VetelApp: App {
    @StateObject private var radio = Radio()
    @Environment(\.scenePhase) private var phase

    var body: some Scene {
        WindowGroup {
            RadioScreen().environmentObject(radio)
                .onAppear {
                    UIApplication.shared.isIdleTimerDisabled = true
                    radio.start()
                }
                .onChange(of: phase) { p in if p != .active { radio.release() } }
        }
    }
}

private extension Color {
    init(hex: UInt32) {
        self.init(red: Double(hex >> 16 & 255) / 255, green: Double(hex >> 8 & 255) / 255, blue: Double(hex & 255) / 255)
    }
    static let shell = Color(hex: 0x23403A), edge = Color(hex: 0x19302B), lcd = Color(hex: 0xD5DDB8), ink = Color(hex: 0x1B2A20)
    static let signal = Color(hex: 0xF0BE3C), pale = Color(hex: 0xE9EDE0), live = Color(hex: 0xE4572E)
}

struct RadioScreen: View {
    @EnvironmentObject var r: Radio
    @State private var settings = false

    var body: some View {
        ZStack {
            Color.shell.ignoresSafeArea()
            VStack(spacing: 18) {
                HStack {
                    Button(r.on ? "Kikapcsolás" : "Bekapcsolás") { r.on ? r.stop() : r.start() }
                    Spacer()
                    Button("Beállítások") { settings = true }
                }
                .font(.system(size: 16, weight: .medium)).foregroundColor(.pale)
                .frame(minHeight: 44).padding(.horizontal, 20)
                display.padding(.horizontal, 20)
                Dial(freq: $r.freq) { r.tune($0) }.frame(height: 74)
                ptt.frame(maxHeight: .infinity)
            }
        }
        .preferredColorScheme(.dark)
        .sheet(isPresented: $settings) { SettingsSheet(name: r.name, code: r.code).environmentObject(r) }
        .onAppear { settings = r.needsSetup }
    }

    private var display: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(r.status).font(.system(size: 16, weight: .medium))
            Text(Radio.text(r.freq)).font(.system(size: 66, weight: .bold, design: .monospaced))
                .lineLimit(1).minimumScaleFactor(0.5).frame(maxWidth: .infinity)
            HStack(spacing: 4) {
                ForEach(0..<24, id: \.self) { i in
                    Rectangle().frame(height: 8).opacity(i < Int((r.level * 24).rounded()) ? 1 : 0.16)
                }
            }.accessibilityHidden(true)
            Text(r.who.isEmpty ? " " : r.who).font(.system(size: 17, weight: .medium))
            Text(r.people.isEmpty ? " " : r.people).font(.system(size: 14)).lineLimit(2)
        }
        .foregroundColor(.ink).padding(16)
        .background(RoundedRectangle(cornerRadius: 10).fill(r.on ? Color.lcd : Color(hex: 0x8E987F)))
    }

    private var ptt: some View {
        GeometryReader { g in
            let s = max(120, min(g.size.width * 0.72, g.size.height - 40))
            ZStack {
                Circle().fill(Color.edge).frame(width: s + 20, height: s + 20)
                Circle().fill(!r.on ? Color(hex: 0x6E7A66) : r.talking ? Color.live : Color.signal)
                    .frame(width: r.talking ? s - 8 : s, height: r.talking ? s - 8 : s)
                VStack(spacing: 6) {
                    Text(r.talking ? "Adás" : "Beszéd").font(.system(size: 32, weight: .medium))
                    Text(r.talking ? "Engedd el, ha kész" : "Tartsd nyomva").font(.system(size: 16))
                }.foregroundColor(r.talking ? .white : .ink)
            }
            .contentShape(Circle())
            .gesture(DragGesture(minimumDistance: 0).onChanged { _ in r.press() }.onEnded { _ in r.release() })
            .accessibilityElement(children: .combine).accessibilityAddTraits(.isButton)
            .position(x: g.size.width / 2, y: g.size.height / 2)
        }
    }
}

struct Dial: View {
    @Binding var freq: Int
    let done: (Int) -> Void
    @State private var from: Int?
    @State private var shift: CGFloat = 0
    private let step: CGFloat = 14

    var body: some View {
        Canvas { c, size in
            let mid = size.width / 2
            for f in max(0, freq - 40)...min(99, freq + 40) {
                let x = mid + CGFloat(f - freq) * step + shift
                let big = f % 5 == 0
                var l = Path()
                l.move(to: CGPoint(x: x, y: 10))
                l.addLine(to: CGPoint(x: x, y: big ? 34 : 24))
                c.stroke(l, with: .color(.pale.opacity(big ? 1 : 0.5)), lineWidth: 2)
                if big {
                    c.draw(Text(String(format: ".%02d", f)).font(.system(size: 14, weight: .bold, design: .monospaced)).foregroundColor(.pale),
                           at: CGPoint(x: x, y: 52))
                }
            }
            var n = Path()
            n.move(to: CGPoint(x: mid, y: 0))
            n.addLine(to: CGPoint(x: mid, y: 40))
            c.stroke(n, with: .color(.signal), lineWidth: 3)
        }
        .background(Color.edge)
        .contentShape(Rectangle())
        .gesture(DragGesture(minimumDistance: 2).onChanged { g in
            let start = from ?? freq
            from = start
            let raw = CGFloat(start) - g.translation.width / step
            let new = max(0, min(99, Int(raw.rounded())))
            shift = (raw < 0 || raw > 99) ? 0 : (CGFloat(new) - raw) * step
            if new != freq { freq = new; UISelectionFeedbackGenerator().selectionChanged() }
        }.onEnded { _ in from = nil; shift = 0; done(freq) })
        .accessibilityElement().accessibilityLabel("Frekvencia").accessibilityValue(Radio.text(freq))
        .accessibilityAdjustableAction { d in
            freq = max(0, min(99, freq + (d == .increment ? 1 : -1)))
            done(freq)
        }
    }
}

struct SettingsSheet: View {
    @EnvironmentObject var r: Radio
    @Environment(\.dismiss) private var dismiss
    @State var name: String
    @State var code: String

    var body: some View {
        NavigationView {
            Form {
                Section(footer: Text("Ezt látják a többiek.")) { TextField("Neved", text: $name) }
                Section(footer: Text("Nem kötelező. Nélküle bárki hallhat, aki ugyanerre a frekvenciára áll.")) {
                    TextField("Csoportkód", text: $code).autocapitalization(.none).disableAutocorrection(true)
                }
            }
            .navigationTitle("Beállítások").navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Mentés") { r.save(name: String(name.prefix(20)), code: code); dismiss() }
                }
            }
        }
        .navigationViewStyle(.stack)
        .interactiveDismissDisabled(r.needsSetup)
    }
}

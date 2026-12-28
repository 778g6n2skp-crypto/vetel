import Foundation

func hex(_ b: [UInt8]) -> String { b.map { String(format: "%02x", $0) }.joined() }
func check(_ c: Bool, _ m: String) { print((c ? "ok  " : "HIBA ") + m); if !c { exit(1) } }

let v = try String(contentsOfFile: "tests/vectors.txt", encoding: .utf8).split(separator: "\n").map(String.init)
let ch = Proto.Channel(freq: "446.05", code: "túra")
check(hex(ch.key) == v[0], "kulcs egyezik az Androiddal")
check(String(ch.tag) == v[1], "csatornajel egyezik")
let sine = (0..<240).map { Int16((($0 * 37) % 200 - 100) * 90) }
var a = Adpcm()
let e = a.encode(sine)
check(hex(e) == v[2], "hangkodolas egyezik")
var h: Int32 = 0
for s in Adpcm.decode(e)! { h = h &* 31 &+ Int32(s) }
check(String(h) == v[3], "hang visszafejtese egyezik")
let p = Proto.seal(ch, Proto.audio, 0x01020304, 0x0a0b0c0d, 7, e)!
check(hex(p) == v[4], "titkositott csomag egyezik")
check(Proto.open(ch, p)! == e, "csomag visszafejtheto")
check(Proto.open(Proto.Channel(freq: "446.06", code: "túra"), p) == nil, "mas frekvencia nem hallja")

final class L: MeshLink {
    let isCentral: Bool
    var peer: Mesh!
    weak var other: L?
    init(_ c: Bool) { isCentral = c }
    func send(_ d: [UInt8]) { peer.onPacket(other!, d, now: 0) }
}
var got = 0, ends = 0, keep: [L] = []
let n = (1...4).map { Mesh(channel: ch, id: Int32($0), burst: Int32($0 * 100)) }
for i in 0..<3 {
    let x = L(true), y = L(false)
    x.peer = n[i + 1]; x.other = y; y.peer = n[i]; y.other = x
    keep += [x, y]
    n[i + 1].addLink(y)
    n[i].addLink(x)
}
let j = Jitter(tail: Fx.squelch())
n[3].onAudio = { s, b, q, d in got += 1; j.audio(s, b, q, d, now: 0) }
n[3].onEnd = { s, b, c in ends += 1; j.end(s, b, c) }
let b = n[0].newBurst()
for i in 0..<20 { n[0].sendAudio(b, i, e) }
n[0].sendEnd(b, 20)
check(got == 20 && ends == 1, "lancban atjut")
var k = 0
while j.pull(now: 0) != nil { k += 1 }
check(k == 25 && !j.busy, "lejatszas")
print("MIND JO")

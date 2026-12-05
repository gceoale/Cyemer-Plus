// Draws the app icon: the moon emblem from Cyemer's cape texture on a dark
// rounded square. Run once; the result (AppIcon.png) is committed.
//   swift tools/make-icon.swift ../src/main/resources/assets/dynamic_fps/textures/cyemer.png AppIcon.png
import AppKit

let args = CommandLine.arguments
guard args.count == 3, let cape = NSImage(contentsOfFile: args[1]),
      let capeCG = cape.cgImage(forProposedRect: nil, context: nil, hints: nil) else {
    fatalError("usage: make-icon.swift <cape.png> <out.png>")
}
// The emblem on the cape's front face, in the texture's pixel space.
let crop = CGRect(x: 60, y: 160, width: 260, height: 260)
guard let emblem = capeCG.cropping(to: crop) else { fatalError("crop failed") }

let size = 1024
let ctx = CGContext(data: nil, width: size, height: size, bitsPerComponent: 8, bytesPerRow: 0,
                    space: CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)!
let inset: CGFloat = 100
let box = CGRect(x: inset, y: inset, width: CGFloat(size) - 2 * inset, height: CGFloat(size) - 2 * inset)
let path = CGPath(roundedRect: box, cornerWidth: box.width * 0.225, cornerHeight: box.width * 0.225, transform: nil)

ctx.saveGState()
ctx.setShadow(offset: CGSize(width: 0, height: -12), blur: 30, color: NSColor.black.withAlphaComponent(0.45).cgColor)
ctx.addPath(path)
ctx.setFillColor(NSColor(calibratedWhite: 0.07, alpha: 1).cgColor)
ctx.fillPath()
ctx.restoreGState()

ctx.saveGState()
ctx.addPath(path)
ctx.clip()
let gradient = CGGradient(colorsSpace: CGColorSpace(name: CGColorSpace.sRGB)!,
                          colors: [NSColor(calibratedWhite: 0.16, alpha: 1).cgColor, NSColor(calibratedWhite: 0.04, alpha: 1).cgColor] as CFArray,
                          locations: [0, 1])!
let center = CGPoint(x: box.midX, y: box.midY)
ctx.drawRadialGradient(gradient, startCenter: center, startRadius: 0, endCenter: center, endRadius: box.width * 0.75, options: [])
ctx.interpolationQuality = .high
// The emblem sits on the cape's own dark cloth. Turn its brightness into
// coverage, dropping the cloth to nothing, and paint white through that, so
// no square of cloth shows against the icon's background.
let w = emblem.width, h = emblem.height
let gray = CGContext(data: nil, width: w, height: h, bitsPerComponent: 8, bytesPerRow: w,
                     space: CGColorSpaceCreateDeviceGray(), bitmapInfo: CGImageAlphaInfo.none.rawValue)!
gray.draw(emblem, in: CGRect(x: 0, y: 0, width: w, height: h))
let px = gray.data!.bindMemory(to: UInt8.self, capacity: w * h)
for i in 0..<(w * h) {
    let v = Double(px[i]) / 255
    px[i] = UInt8(max(0, min(1, (v - 0.13) / 0.8)) * 255)
}
let mask = gray.makeImage()!
let emblemSize = box.width * 0.86
let emblemRect = CGRect(x: center.x - emblemSize / 2, y: center.y - emblemSize / 2, width: emblemSize, height: emblemSize)
ctx.clip(to: emblemRect, mask: mask)
ctx.setFillColor(NSColor(calibratedWhite: 0.97, alpha: 1).cgColor)
ctx.fill(emblemRect)
ctx.restoreGState()

let rep = NSBitmapImageRep(cgImage: ctx.makeImage()!)
try! rep.representation(using: .png, properties: [:])!.write(to: URL(fileURLWithPath: args[2]))
print("wrote \(args[2])")

// Cut the foreground subject (the phone) out of a photo using Apple's Vision framework
// (macOS 14+). Writes a transparent PNG cropped to the subject.
// Usage: swift cutout.swift <in.jpg> <out.png>
import AppKit
import CoreImage
import Vision

let args = CommandLine.arguments
guard args.count == 3, let image = CIImage(contentsOf: URL(fileURLWithPath: args[1])) else {
    FileHandle.standardError.write("usage: cutout <in> <out.png>\n".data(using: .utf8)!)
    exit(2)
}
let request = VNGenerateForegroundInstanceMaskRequest()
let handler = VNImageRequestHandler(ciImage: image)
do {
    try handler.perform([request])
    guard let result = request.results?.first else { print("no subject found"); exit(1) }
    // Pick the instance whose box is tallest (a standing phone), falling back to all instances.
    let instances = result.allInstances
    let buffer = try result.generateMaskedImage(ofInstances: instances, from: handler, croppedToInstancesExtent: true)
    let out = CIImage(cvPixelBuffer: buffer)
    let ctx = CIContext()
    guard let cg = ctx.createCGImage(out, from: out.extent) else { exit(1) }
    let rep = NSBitmapImageRep(cgImage: cg)
    try rep.representation(using: .png, properties: [:])!.write(to: URL(fileURLWithPath: args[2]))
    print("ok \(Int(out.extent.width))x\(Int(out.extent.height)) instances=\(instances.count)")
} catch {
    print("error: \(error)"); exit(1)
}

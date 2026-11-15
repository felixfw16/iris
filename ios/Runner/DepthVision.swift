import CoreGraphics
import Foundation

/// YOLO26n-depth: RGB /255 letterbox 640, output 1x1x640x640 in metres.
final class DepthVision {
    private let models: ModelFiles
    private var session: OnnxSession?

    init(models: ModelFiles) { self.models = models }

    var available: Bool { models.has("depth") }

    func measure(_ image: CGImage, _ objects: inout [SeenObject]) throws {
        let active = try session ?? OnnxSession(path: try models.file("depth").path)
        session = active
        let size = ObjectDecoder.size
        let geometry = try ObjectDecoder.letterbox(width: image.width, height: image.height)
        let input = try ObjectDecoder.tensor(image, geometry)
        let output = try active.run(input, shape: [1, 3, size, size])
        guard output.shape == [1, 1, size, size] else {
            throw SessionError.unavailable("Ukuran keluaran depth tidak sesuai.")
        }
        let depth = output.values
        // Inset 30% on every side so the sample stays inside the object, then map that
        // window through the same letterbox scale and offset the input used.
        for index in objects.indices {
            let box = objects[index].box
            let left = ObjectDecoder.clamp(
                Int((Float(box.minX) + Float(box.width) * 0.3) * geometry.scale + Float(geometry.left)), 0, size - 1)
            let right = ObjectDecoder.clamp(
                Int((Float(box.maxX) - Float(box.width) * 0.3) * geometry.scale + Float(geometry.left)), left, size - 1)
            let top = ObjectDecoder.clamp(
                Int((Float(box.minY) + Float(box.height) * 0.3) * geometry.scale + Float(geometry.top)), 0, size - 1)
            let bottom = ObjectDecoder.clamp(
                Int((Float(box.maxY) - Float(box.height) * 0.3) * geometry.scale + Float(geometry.top)), top, size - 1)
            var values: [Float] = []
            for y in stride(from: top, through: bottom, by: 2) {
                for x in stride(from: left, through: right, by: 2) {
                    values.append(depth[y * size + x])
                }
            }
            objects[index].meters = VisionMath.reliableDepth(values)
        }
    }

    func close() {
        session?.close()
        session = nil
    }
}

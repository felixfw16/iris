import CoreGraphics
import Foundation

struct SeenObject {
    let label: String
    let score: Float
    var box: CGRect
    var meters: Float?

    func map(width: Int) -> [String: Any?] {
        [
            "label": label,
            "confidence": Double(score),
            "position": VisionMath.position(centerX: Float(box.midX) / Float(max(width, 1))),
            "meters": meters.map { Double($0) },
            "box": [Double(box.minX), Double(box.minY), Double(box.maxX), Double(box.maxY)],
        ]
    }
}

/// YOLOv8n Open Images V7: RGB /255 letterbox 640, output 1x605x8400.
final class ObjectVision {
    private let models: ModelFiles
    private var session: OnnxSession?
    private var labels: [String]?

    init(models: ModelFiles) { self.models = models }

    var available: Bool { models.has("objects") && models.has("objectLabels") }

    func detect(_ image: CGImage) throws -> [SeenObject] {
        let names = try labelNames()
        let active = try session ?? OnnxSession(path: try models.file("objects").path)
        session = active
        let geometry = try ObjectDecoder.letterbox(width: image.width, height: image.height)
        let input = try ObjectDecoder.tensor(image, geometry)
        let output = try active.run(input, shape: [1, 3, ObjectDecoder.size, ObjectDecoder.size])
        guard output.shape == [1, 4 + ObjectDecoder.classes, ObjectDecoder.anchors] else {
            throw SessionError.unavailable("Format model objek tidak sesuai.")
        }
        return try ObjectDecoder.decode(output.values, geometry).map { box in
            SeenObject(
                label: names[box.classId],
                score: box.score,
                box: CGRect(
                    x: CGFloat(box.left),
                    y: CGFloat(box.top),
                    width: CGFloat(box.right - box.left),
                    height: CGFloat(box.bottom - box.top)
                )
            )
        }
    }

    private func labelNames() throws -> [String] {
        if let labels { return labels }
        let data = try Data(contentsOf: try models.file("objectLabels"))
        guard let parsed = try? JSONSerialization.jsonObject(with: data) as? [String],
              parsed.count == ObjectDecoder.classes else {
            throw SessionError.unavailable("Label model objek tidak sesuai.")
        }
        labels = parsed
        return parsed
    }

    func close() {
        session?.close()
        session = nil
    }
}

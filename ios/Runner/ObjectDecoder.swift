import CoreGraphics
import Foundation

/// The same letterbox geometry is used for RGB preprocessing and restoring camera boxes.
enum ObjectDecoder {
    static let size = 640
    static let classes = 601
    static let anchors = 8400
    static let maxResults = 10
    static let minScore: Float = 0.4

    struct Geometry {
        let sourceWidth: Int
        let sourceHeight: Int
        let width: Int
        let height: Int
        let left: Int
        let top: Int
        /// Uniform fit factor. The per-axis factors differ from it only by the pixel rounding.
        let scale: Float
        var scaleX: Float { Float(width) / Float(sourceWidth) }
        var scaleY: Float { Float(height) / Float(sourceHeight) }
    }

    struct Box {
        let classId: Int
        let score: Float
        let left: Float
        let top: Float
        let right: Float
        let bottom: Float
    }

    static func letterbox(width: Int, height: Int) throws -> Geometry {
        guard width > 0, height > 0 else {
            throw SessionError.invalid("Ukuran gambar kamera tidak valid.")
        }
        let scale = min(Float(size) / Float(width), Float(size) / Float(height))
        let w = clamp(Int((Float(width) * scale).rounded()), 1, size)
        let h = clamp(Int((Float(height) * scale).rounded()), 1, size)
        return Geometry(
            sourceWidth: width,
            sourceHeight: height,
            width: w,
            height: h,
            left: (size - w) / 2,
            top: (size - h) / 2,
            scale: scale
        )
    }

    /// RGB /255 NCHW with the 114 pad value, identical to the Android preprocessing.
    static func tensor(_ image: CGImage, _ geometry: Geometry) throws -> [Float] {
        let pixels = try rgba(image, width: geometry.width, height: geometry.height)
        let area = size * size
        var data = [Float](repeating: 114.0 / 255.0, count: 3 * area)
        for index in 0..<(geometry.width * geometry.height) {
            let target = (index / geometry.width + geometry.top) * size + index % geometry.width + geometry.left
            let source = index * 4
            data[target] = Float(pixels[source]) / 255
            data[area + target] = Float(pixels[source + 1]) / 255
            data[2 * area + target] = Float(pixels[source + 2]) / 255
        }
        return data
    }

    static func decode(_ output: [Float], _ geometry: Geometry) throws -> [Box] {
        guard output.count == (4 + classes) * anchors else {
            throw SessionError.unavailable("Format model objek tidak sesuai.")
        }
        var candidates: [Box] = []
        var scores = [Float](repeating: minScore, count: anchors)
        var classIds = [Int](repeating: -1, count: anchors)
        // Traverse each contiguous score row to avoid strided reads on the phone CPU.
        for category in 0..<classes {
            let offset = (category + 4) * anchors
            for anchor in 0..<anchors {
                let value = output[offset + anchor]
                if value.isFinite, value <= 1, value >= scores[anchor] {
                    scores[anchor] = value
                    classIds[anchor] = category
                }
            }
        }
        for anchor in 0..<anchors {
            let classId = classIds[anchor]
            if classId < 0 { continue }
            let score = scores[anchor]
            let x = output[anchor]
            let y = output[anchors + anchor]
            let w = output[2 * anchors + anchor]
            let h = output[3 * anchors + anchor]
            if !x.isFinite || !y.isFinite || !w.isFinite || !h.isFinite || w <= 0 || h <= 0 { continue }
            let width = Float(geometry.sourceWidth)
            let height = Float(geometry.sourceHeight)
            let left = clamp((x - w / 2 - Float(geometry.left)) / geometry.scaleX, 0, width)
            let right = clamp((x + w / 2 - Float(geometry.left)) / geometry.scaleX, 0, width)
            let top = clamp((y - h / 2 - Float(geometry.top)) / geometry.scaleY, 0, height)
            let bottom = clamp((y + h / 2 - Float(geometry.top)) / geometry.scaleY, 0, height)
            if right > left, bottom > top {
                candidates.append(Box(classId: classId, score: score, left: left, top: top, right: right, bottom: bottom))
            }
        }
        // Class-agnostic NMS also suppresses OIV7 parent/child duplicates (e.g. person/man).
        // Ties break on anchor order: sorted(by:) is not a stable sort, and Kotlin's
        // sortedByDescending is, so without the second key the two platforms can keep
        // different boxes from one frame.
        let ordered = candidates.enumerated()
            .sorted { ($0.element.score, -$0.offset) > ($1.element.score, -$1.offset) }
            .map { $0.element }
        var kept: [Box] = []
        for candidate in ordered.prefix(300) {
            if !kept.contains(where: { overlap($0, candidate) > 0.5 }) { kept.append(candidate) }
            if kept.count == maxResults { break }
        }
        return kept
    }

    static func overlap(_ a: Box, _ b: Box) -> Float {
        let intersection = max(0, min(a.right, b.right) - max(a.left, b.left)) *
            max(0, min(a.bottom, b.bottom) - max(a.top, b.top))
        let union = (a.right - a.left) * (a.bottom - a.top) + (b.right - b.left) * (b.bottom - b.top) - intersection
        return union > 0 ? intersection / union : 0
    }

    static func overlap(_ a: CGRect, _ b: CGRect) -> Float {
        let intersection = a.intersection(b)
        let area = intersection.isNull ? 0 : intersection.width * intersection.height
        let union = a.width * a.height + b.width * b.height - area
        return union > 0 ? Float(area / union) : 0
    }

    static func clamp(_ value: Float, _ lower: Float, _ upper: Float) -> Float {
        min(max(value, lower), max(lower, upper))
    }

    static func clamp(_ value: Int, _ lower: Int, _ upper: Int) -> Int {
        min(max(value, lower), max(lower, upper))
    }

    /// Scales the frame into width x height and returns tightly packed RGBA bytes.
    ///
    /// The buffer is allocated explicitly: a CGContext retains the pointer it is given,
    /// so it must not be built over memory whose lifetime ends with a closure.
    private static func rgba(_ image: CGImage, width: Int, height: Int) throws -> [UInt8] {
        let count = width * height * 4
        let buffer = UnsafeMutablePointer<UInt8>.allocate(capacity: count)
        buffer.initialize(repeating: 0, count: count)
        defer { buffer.deinitialize(count: count); buffer.deallocate() }
        guard let context = CGContext(
            data: buffer,
            width: width,
            height: height,
            bitsPerComponent: 8,
            bytesPerRow: width * 4,
            space: CGColorSpaceCreateDeviceRGB(),
            bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue
        ) else {
            throw SessionError.unavailable("Gambar kamera tidak dapat diproses.")
        }
        context.interpolationQuality = .high
        context.draw(image, in: CGRect(x: 0, y: 0, width: width, height: height))
        return Array(UnsafeBufferPointer(start: buffer, count: count))
    }
}

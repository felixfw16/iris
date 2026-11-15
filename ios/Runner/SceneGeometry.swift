import CoreGraphics
import CoreImage
import CoreVideo
import Foundation
import UIKit

#if canImport(ARKit)
import ARKit
import Metal
import simd
#endif

/// Indonesian narration for the ARKit mesh classes, and the shared capability gate.
///
/// `SceneSupport` stays outside the availability-gated code so the host can report
/// the gate on every iOS version, including the ones where the scene layer is absent.
enum SceneSupport {
    static let unsupported = "Pemetaan ruang belum didukung pada perangkat ini."

    /// Scene reconstruction needs iOS 13.4 and scene depth needs iOS 14. The scene
    /// layer takes 14.0 as one floor so a device either has the whole feature or none of it.
    static var available: Bool {
        #if canImport(ARKit)
        if #available(iOS 14.0, *) { return SceneGeometry.meshSupported || SceneGeometry.depthSupported }
        return false
        #else
        return false
        #endif
    }

    static func status() -> [String: Bool] {
        #if canImport(ARKit)
        if #available(iOS 14.0, *) {
            return [
                "supported": SceneGeometry.meshSupported || SceneGeometry.depthSupported,
                "mesh": SceneGeometry.meshSupported,
                "depth": SceneGeometry.depthSupported,
            ]
        }
        #endif
        return ["supported": false, "mesh": false, "depth": false]
    }
}

#if canImport(ARKit)

/// ARKit scene reconstruction and scene depth.
///
/// While this session runs it owns the camera, so it also publishes every frame back to
/// the host: `AVCaptureSession` cannot run at the same time and the object detector still
/// needs frames. Nothing here consults a language model. Each reading is arithmetic over
/// the depth buffer or the mesh, so the spoken alert cannot be invented.
@available(iOS 14.0, *)
final class SceneGeometry: NSObject, ARSessionDelegate {
    /// Needs the LiDAR scanner. Both gates are read before any session is configured.
    static var meshSupported: Bool {
        ARWorldTrackingConfiguration.supportsSceneReconstruction(.meshWithClassification)
    }

    static var depthSupported: Bool {
        ARWorldTrackingConfiguration.supportsFrameSemantics(.sceneDepth)
    }

    struct SeatCandidate {
        let distance: Float
        let point: CGPoint
        let area: Float
    }

    struct PathReading {
        let nearest: Float?
        let sampled: Int
        let accepted: Int
        let source: String
    }

    /// Faces examined per anchor. A room mesh reaches tens of thousands of faces and the
    /// readings only need a proportion per class, so large anchors are stride-sampled.
    private static let faceBudget = 3000
    private static let clearMeters: Float = 2.5
    private static let obstacleMeters: Float = 1.0

    private let session = ARSession()
    private let queue = DispatchQueue(label: "com.mfa.iris.scene")
    private let publish: (CGImage, Int) -> Void
    private let renderer = CIContext(options: [.useSoftwareRenderer: false])
    private let frameLock = NSLock()
    private var started = false
    private var mapped = false
    private var lastPublishedAt: Double = 0

    init(publish: @escaping (CGImage, Int) -> Void) {
        self.publish = publish
        super.init()
        session.delegate = self
        session.delegateQueue = queue
    }

    var running: Bool {
        frameLock.lock()
        defer { frameLock.unlock() }
        return started
    }

    func start() throws {
        guard SceneGeometry.meshSupported || SceneGeometry.depthSupported else {
            throw SessionError.unavailable(SceneSupport.unsupported)
        }
        let configuration = ARWorldTrackingConfiguration()
        configuration.worldAlignment = .gravity
        configuration.planeDetection = []
        if SceneGeometry.meshSupported { configuration.sceneReconstruction = .meshWithClassification }
        if SceneGeometry.depthSupported { configuration.frameSemantics.insert(.sceneDepth) }
        frameLock.lock()
        started = true
        let first = !mapped
        mapped = true
        frameLock.unlock()
        // Only the first run resets. A resume keeps the mesh already mapped, so the
        // surface and seat readings do not start from nothing after every stop.
        session.run(configuration, options: first ? [.resetTracking, .removeExistingAnchors] : [])
    }

    func stop() {
        session.pause()
        frameLock.lock()
        started = false
        lastPublishedAt = 0
        frameLock.unlock()
    }

    func session(_ session: ARSession, didUpdate frame: ARFrame) {
        frameLock.lock()
        let now = Date().timeIntervalSince1970 * 1000
        let due = now - lastPublishedAt >= 180
        if due { lastPublishedAt = now }
        frameLock.unlock()
        guard due else { return }
        guard let image = portrait(frame.capturedImage) else { return }
        publish(image, Int(now))
    }

    func session(_ session: ARSession, didFailWithError error: Error) {
        frameLock.lock()
        started = false
        frameLock.unlock()
    }

    /// Waits for the first frame. Tracking needs a moment of motion before the mesh exists.
    /// The frame is read from the session rather than held between calls: ARKit reuses the
    /// underlying buffers, and retaining one starves the capture pipeline.
    private func frame() throws -> ARFrame {
        for _ in 0..<40 {
            frameLock.lock()
            let active = started
            frameLock.unlock()
            if active, let candidate = session.currentFrame { return candidate }
            Thread.sleep(forTimeInterval: 0.05)
        }
        throw SessionError.unavailable("Pemetaan ruang belum siap. Gerakkan ponsel perlahan lalu coba lagi.")
    }

    /// Current camera frame as a portrait CGImage, matching what `CameraView` publishes.
    func snapshot() throws -> CGImage {
        guard let image = portrait(try frame().capturedImage) else {
            throw SessionError.unavailable("Frame kamera tidak dapat dibaca.")
        }
        return image
    }

    private func portrait(_ buffer: CVPixelBuffer) -> CGImage? {
        let image = CIImage(cvPixelBuffer: buffer).oriented(.right)
        return renderer.createCGImage(image, from: image.extent)
    }

    // MARK: - Deterministic path reading

    /// Nearest surface in the centred 40% of the frame, from the depth buffer when the
    /// device has one and from the mesh otherwise. No model is consulted.
    func path() throws -> PathReading {
        let frame = try self.frame()
        if let depth = frame.sceneDepth {
            let reading = corridor(depth)
            if reading.accepted > 0 { return reading }
        }
        return meshCorridor(frame)
    }

    /// Spoken alert. Absence of a reading is never reported as a clear path.
    func describePath(_ reading: PathReading) -> String {
        guard let nearest = reading.nearest else {
            return "Jarak di depan belum dapat dipastikan. Gerakkan ponsel perlahan lalu coba lagi."
        }
        let distance = String(format: "%.1f", nearest)
        if nearest < SceneGeometry.obstacleMeters {
            return "Hati-hati, ada penghalang sekitar \(distance) meter tepat di depan."
        }
        if nearest >= SceneGeometry.clearMeters {
            return "Jalur di depan lapang sampai sekitar \(distance) meter. Tetap gunakan tongkat Anda."
        }
        return "Ada objek sekitar \(distance) meter di depan."
    }

    /// Samples the centred window of the depth map and keeps only high-confidence pixels.
    /// The window is centred on both axes, so it holds whatever the phone points at
    /// without depending on the device orientation.
    private func corridor(_ depth: ARDepthData) -> PathReading {
        let map = depth.depthMap
        guard CVPixelBufferGetPixelFormatType(map) == kCVPixelFormatType_DepthFloat32 else {
            return PathReading(nearest: nil, sampled: 0, accepted: 0, source: "depth")
        }
        let width = CVPixelBufferGetWidth(map)
        let height = CVPixelBufferGetHeight(map)
        let confidence = depth.confidenceMap
        CVPixelBufferLockBaseAddress(map, .readOnly)
        if let confidence { CVPixelBufferLockBaseAddress(confidence, .readOnly) }
        defer {
            if let confidence { CVPixelBufferUnlockBaseAddress(confidence, .readOnly) }
            CVPixelBufferUnlockBaseAddress(map, .readOnly)
        }
        guard let base = CVPixelBufferGetBaseAddress(map) else {
            return PathReading(nearest: nil, sampled: 0, accepted: 0, source: "depth")
        }
        let rowBytes = CVPixelBufferGetBytesPerRow(map)
        let confidenceBase = confidence.flatMap { CVPixelBufferGetBaseAddress($0) }
        let confidenceRowBytes = confidence.map { CVPixelBufferGetBytesPerRow($0) } ?? 0
        let confidenceWidth = confidence.map { CVPixelBufferGetWidth($0) } ?? 0
        let confidenceHeight = confidence.map { CVPixelBufferGetHeight($0) } ?? 0
        var values: [Float] = []
        var sampled = 0
        let left = Int(Double(width) * 0.3)
        let right = Int(Double(width) * 0.7)
        let top = Int(Double(height) * 0.3)
        let bottom = Int(Double(height) * 0.7)
        for y in stride(from: top, to: max(top + 1, bottom), by: 2) {
            let row = base.advanced(by: y * rowBytes).assumingMemoryBound(to: Float32.self)
            for x in stride(from: left, to: max(left + 1, right), by: 2) {
                sampled += 1
                if let confidenceBase, confidenceWidth > 0, confidenceHeight > 0 {
                    let cx = min(x * confidenceWidth / max(width, 1), confidenceWidth - 1)
                    let cy = min(y * confidenceHeight / max(height, 1), confidenceHeight - 1)
                    let level = confidenceBase.advanced(by: cy * confidenceRowBytes + cx)
                        .assumingMemoryBound(to: UInt8.self).pointee
                    guard Int(level) >= ARConfidenceLevel.medium.rawValue else { continue }
                }
                let value = Float(row[x])
                guard value.isFinite, value > 0.1, value < 8 else { continue }
                values.append(value)
            }
        }
        // The nearest tenth of the accepted samples, medianed: one spurious near pixel
        // cannot raise an obstacle alert on its own.
        let sorted = values.sorted()
        let count = max(1, sorted.count / 10)
        let nearest = sorted.isEmpty ? nil : VisionMath.median(Array(sorted.prefix(count)))
        return PathReading(nearest: nearest, sampled: sampled, accepted: values.count, source: "depth")
    }

    /// Fallback for devices with a classified mesh but no scene depth: the closest mesh
    /// vertex inside a forward cone, measured from the camera.
    private func meshCorridor(_ frame: ARFrame) -> PathReading {
        let origin = frame.camera.transform.columns.3
        let camera = SIMD3<Float>(origin.x, origin.y, origin.z)
        // ARKit camera space looks down its own negative Z axis.
        let heading = -SIMD3<Float>(
            frame.camera.transform.columns.2.x,
            frame.camera.transform.columns.2.y,
            frame.camera.transform.columns.2.z
        )
        var nearest: Float?
        var sampled = 0
        var accepted = 0
        for anchor in frame.anchors.compactMap({ $0 as? ARMeshAnchor }) {
            let geometry = anchor.geometry
            let vertices = geometry.vertices
            guard vertices.format == MTLVertexFormat.float3 else { continue }
            let step = max(1, vertices.count / 400)
            for index in stride(from: 0, to: vertices.count, by: step) {
                sampled += 1
                let local = geometry.vertex(at: UInt32(index))
                let world = anchor.transform * SIMD4<Float>(local.x, local.y, local.z, 1)
                let offset = SIMD3<Float>(world.x, world.y, world.z) - camera
                let forward = simd_dot(offset, heading)
                guard forward > 0.1 else { continue }
                let lateral = simd_length(offset - forward * heading)
                // Roughly a half-metre-wide corridor at two metres out.
                guard lateral <= 0.25 + forward * 0.12 else { continue }
                accepted += 1
                let distance = simd_length(offset)
                if distance.isFinite, nearest == nil || distance < nearest! { nearest = distance }
            }
        }
        return PathReading(nearest: nearest, sampled: sampled, accepted: accepted, source: "mesh")
    }

    // MARK: - Mesh classification

    /// Area in square metres per mesh class, keyed by the Indonesian narration word.
    func surfaces() throws -> [(label: String, area: Float)] {
        let frame = try self.frame()
        guard SceneGeometry.meshSupported else {
            throw SessionError.unavailable("Klasifikasi permukaan memerlukan sensor pemetaan ruang.")
        }
        var totals: [ARMeshClassification: Float] = [:]
        for anchor in frame.anchors.compactMap({ $0 as? ARMeshAnchor }) {
            accumulate(anchor, into: &totals)
        }
        guard !totals.isEmpty else {
            throw SessionError.unavailable("Permukaan ruang belum terpetakan. Gerakkan ponsel perlahan ke sekeliling.")
        }
        return totals
            .map { (SceneGeometry.name($0.key), $0.value) }
            .sorted { $0.1 > $1.1 }
    }

    func describeSurfaces(_ surfaces: [(label: String, area: Float)]) -> String {
        let named = surfaces.filter { $0.area >= 0.2 && $0.label != SceneGeometry.name(.none) }
        guard !named.isEmpty else {
            return "Permukaan di sekitar belum dapat dikenali."
        }
        let listed = named.prefix(4).map { "\($0.label) sekitar \(String(format: "%.1f", $0.area)) meter persegi" }
        return "Terpetakan \(listed.joined(separator: ", "))."
    }

    private func accumulate(_ anchor: ARMeshAnchor, into totals: inout [ARMeshClassification: Float]) {
        let geometry = anchor.geometry
        let faces = geometry.faces
        guard geometry.vertices.format == MTLVertexFormat.float3,
              faces.bytesPerIndex == 4,
              faces.indexCountPerPrimitive == 3,
              faces.count > 0 else { return }
        let step = max(1, faces.count / SceneGeometry.faceBudget)
        for index in stride(from: 0, to: faces.count, by: step) {
            let indices = geometry.vertexIndices(ofFaceWithIndex: index)
            guard indices.count == 3 else { continue }
            let a = geometry.vertex(at: indices[0])
            let b = geometry.vertex(at: indices[1])
            let c = geometry.vertex(at: indices[2])
            // Anchor transforms are rigid, so a triangle's area is the same in world space.
            let area = simd_length(simd_cross(b - a, c - a)) / 2
            guard area.isFinite, area > 0 else { continue }
            let classification = geometry.classification(ofFaceWithIndex: index)
            // Scale the sampled area back up to the faces the stride skipped.
            totals[classification, default: 0] += area * Float(step)
        }
    }

    static func name(_ classification: ARMeshClassification) -> String {
        switch classification {
        case .wall: return "dinding"
        case .floor: return "lantai"
        case .ceiling: return "plafon"
        case .table: return "meja"
        case .seat: return "tempat duduk"
        case .window: return "jendela"
        case .door: return "pintu"
        case .none: return "permukaan tidak dikenali"
        @unknown default: return "permukaan tidak dikenali"
        }
    }

    // MARK: - Seats

    /// Seat-classified mesh clusters, projected into the portrait frame so the caller can
    /// cross-check occupancy against the object detector running on the same frame.
    func seats() throws -> (candidates: [SeatCandidate], viewport: CGSize) {
        let frame = try self.frame()
        guard SceneGeometry.meshSupported else {
            throw SessionError.unavailable("Pencarian tempat duduk memerlukan sensor pemetaan ruang.")
        }
        let buffer = frame.capturedImage
        // The frame is rotated into portrait before projection, so the points it returns
        // share one coordinate space with the detector boxes.
        let viewport = CGSize(width: CVPixelBufferGetHeight(buffer), height: CVPixelBufferGetWidth(buffer))
        let origin = frame.camera.transform.columns.3
        let camera = SIMD3<Float>(origin.x, origin.y, origin.z)
        var candidates: [SeatCandidate] = []
        for anchor in frame.anchors.compactMap({ $0 as? ARMeshAnchor }) {
            guard let cluster = seatCluster(anchor) else { continue }
            let world = anchor.transform * SIMD4<Float>(cluster.centroid.x, cluster.centroid.y, cluster.centroid.z, 1)
            let position = SIMD3<Float>(world.x, world.y, world.z)
            let point = frame.camera.projectPoint(
                position,
                orientation: .portrait,
                viewportSize: viewport
            )
            guard point.x.isFinite, point.y.isFinite else { continue }
            candidates.append(SeatCandidate(
                distance: simd_length(position - camera),
                point: point,
                area: cluster.area
            ))
        }
        return (candidates.sorted { $0.distance < $1.distance }, viewport)
    }

    private func seatCluster(_ anchor: ARMeshAnchor) -> (centroid: SIMD3<Float>, area: Float)? {
        let geometry = anchor.geometry
        let faces = geometry.faces
        guard geometry.vertices.format == MTLVertexFormat.float3,
              faces.bytesPerIndex == 4,
              faces.indexCountPerPrimitive == 3,
              faces.count > 0 else { return nil }
        let step = max(1, faces.count / SceneGeometry.faceBudget)
        var total = SIMD3<Float>(0, 0, 0)
        var area: Float = 0
        var weight: Float = 0
        for index in stride(from: 0, to: faces.count, by: step) {
            guard geometry.classification(ofFaceWithIndex: index) == .seat else { continue }
            let indices = geometry.vertexIndices(ofFaceWithIndex: index)
            guard indices.count == 3 else { continue }
            let a = geometry.vertex(at: indices[0])
            let b = geometry.vertex(at: indices[1])
            let c = geometry.vertex(at: indices[2])
            let face = simd_length(simd_cross(b - a, c - a)) / 2
            guard face.isFinite, face > 0 else { continue }
            total += ((a + b + c) / 3) * face
            area += face * Float(step)
            weight += face
        }
        // A quarter square metre keeps a few stray seat-classified faces from being read out.
        guard weight > 0, area >= 0.25 else { return nil }
        return (total / weight, area)
    }
}

@available(iOS 14.0, *)
private extension ARMeshGeometry {
    func vertex(at index: UInt32) -> SIMD3<Float> {
        let pointer = vertices.buffer.contents()
            .advanced(by: vertices.offset + vertices.stride * Int(index))
            .assumingMemoryBound(to: Float.self)
        return SIMD3<Float>(pointer[0], pointer[1], pointer[2])
    }

    func vertexIndices(ofFaceWithIndex index: Int) -> [UInt32] {
        let perFace = faces.indexCountPerPrimitive
        let base = faces.buffer.contents()
        return (0..<perFace).map {
            base.advanced(by: (index * perFace + $0) * faces.bytesPerIndex)
                .assumingMemoryBound(to: UInt32.self).pointee
        }
    }

    func classification(ofFaceWithIndex index: Int) -> ARMeshClassification {
        guard let classification, classification.format == MTLVertexFormat.uchar else { return .none }
        let pointer = classification.buffer.contents()
            .advanced(by: classification.offset + classification.stride * index)
        let value = Int(pointer.assumingMemoryBound(to: CUnsignedChar.self).pointee)
        return ARMeshClassification(rawValue: value) ?? .none
    }
}

#endif

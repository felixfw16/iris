import Foundation

#if canImport(onnxruntime_c)
import onnxruntime_c
let onnxRuntimeLinked = true
#else
let onnxRuntimeLinked = false
#endif

/// One ONNX Runtime session over a bundled model file.
///
/// The runtime is ONNX Runtime 1.22.0 from NuGet, fetched by
/// scripts/fetch_onnxruntime_ios.sh into ios/Frameworks and called through its C API.
/// Without that folder the project still compiles and every call throws
/// `SessionError.unavailable`, the failure callers already handle.
final class OnnxSession {
    static let unlinked = "Runtime ONNX belum tertaut pada paket iOS ini."

    #if canImport(onnxruntime_c)
    private static let api: UnsafePointer<OrtApi>? = OrtGetApiBase().pointee.GetApi(UInt32(ORT_API_VERSION))
    private static let environment: OpaquePointer? = {
        guard let api = OnnxSession.api else { return nil }
        var env: OpaquePointer?
        guard (try? ortCheck(api, api.pointee.CreateEnv(ORT_LOGGING_LEVEL_WARNING, "iris", &env))) != nil else {
            return nil
        }
        return env
    }()

    private let api: UnsafePointer<OrtApi>
    private var session: OpaquePointer?
    private var memory: OpaquePointer?
    private let input: String
    private let output: String

    /// Two intra-op threads and one inter-op thread, matching the Android sessions.
    init(path: String) throws {
        guard let api = OnnxSession.api, let environment = OnnxSession.environment else {
            throw SessionError.unavailable("Runtime ONNX gagal dimulai.")
        }
        var options: OpaquePointer?
        try ortCheck(api, api.pointee.CreateSessionOptions(&options))
        defer { api.pointee.ReleaseSessionOptions(options) }
        try ortCheck(api, api.pointee.SetIntraOpNumThreads(options, 2))
        try ortCheck(api, api.pointee.SetInterOpNumThreads(options, 1))

        var created: OpaquePointer?
        try ortCheck(api, api.pointee.CreateSession(environment, path, options, &created))
        var memory: OpaquePointer?
        do {
            var inputs = 0, outputs = 0
            try ortCheck(api, api.pointee.SessionGetInputCount(created, &inputs))
            try ortCheck(api, api.pointee.SessionGetOutputCount(created, &outputs))
            guard inputs > 0, outputs > 0 else {
                throw SessionError.unavailable("Model ONNX tidak memiliki masukan atau keluaran.")
            }
            input = try OnnxSession.name(api, created, output: false)
            output = try OnnxSession.name(api, created, output: true)
            guard !input.isEmpty else {
                throw SessionError.unavailable("Model ONNX tidak memiliki masukan atau keluaran.")
            }
            try ortCheck(api, api.pointee.CreateCpuMemoryInfo(OrtArenaAllocator, OrtMemTypeDefault, &memory))
        } catch {
            api.pointee.ReleaseMemoryInfo(memory)
            api.pointee.ReleaseSession(created)
            throw error
        }
        self.api = api
        self.session = created
        self.memory = memory
    }

    deinit { close() }

    /// Runs the first input and returns the first output as floats plus its shape.
    func run(_ values: [Float], shape: [Int]) throws -> (values: [Float], shape: [Int]) {
        guard let session, let memory else { throw SessionError.unavailable(OnnxSession.unlinked) }
        var data = values
        let dims = shape.map { Int64($0) }
        // The tensor borrows `data` without copying, so the run stays inside this closure.
        return try data.withUnsafeMutableBytes { bytes -> (values: [Float], shape: [Int]) in
            var tensor: OpaquePointer?
            try dims.withUnsafeBufferPointer { d in
                try ortCheck(api, api.pointee.CreateTensorWithDataAsOrtValue(
                    memory, bytes.baseAddress, bytes.count, d.baseAddress, d.count,
                    ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &tensor))
            }
            defer { api.pointee.ReleaseValue(tensor) }

            var produced: OpaquePointer?
            try input.withCString { inName in
                try output.withCString { outName in
                    let inNames: [UnsafePointer<CChar>?] = [inName]
                    let outNames: [UnsafePointer<CChar>?] = [outName]
                    let inValues: [OpaquePointer?] = [tensor]
                    try ortCheck(api, api.pointee.Run(session, nil, inNames, inValues, 1, outNames, 1, &produced))
                }
            }
            guard let produced else {
                throw SessionError.unavailable("Model ONNX tidak mengembalikan keluaran.")
            }
            defer { api.pointee.ReleaseValue(produced) }

            var info: OpaquePointer?
            try ortCheck(api, api.pointee.GetTensorTypeAndShape(produced, &info))
            defer { api.pointee.ReleaseTensorTypeAndShapeInfo(info) }
            var count = 0, rank = 0
            try ortCheck(api, api.pointee.GetTensorShapeElementCount(info, &count))
            try ortCheck(api, api.pointee.GetDimensionsCount(info, &rank))
            var outShape = [Int64](repeating: 0, count: rank)
            try ortCheck(api, api.pointee.GetDimensions(info, &outShape, rank))
            var raw: UnsafeMutableRawPointer?
            try ortCheck(api, api.pointee.GetTensorMutableData(produced, &raw))
            guard let raw else {
                throw SessionError.unavailable("Model ONNX tidak mengembalikan keluaran.")
            }
            let floats = Array(UnsafeBufferPointer(start: raw.assumingMemoryBound(to: Float.self), count: count))
            return (floats, outShape.map { Int($0) })
        }
    }

    func close() {
        api.pointee.ReleaseMemoryInfo(memory)
        memory = nil
        api.pointee.ReleaseSession(session)
        session = nil
    }

    private static func name(_ api: UnsafePointer<OrtApi>, _ session: OpaquePointer?, output: Bool) throws -> String {
        var allocator: UnsafeMutablePointer<OrtAllocator>?
        try ortCheck(api, api.pointee.GetAllocatorWithDefaultOptions(&allocator))
        var raw: UnsafeMutablePointer<CChar>?
        try ortCheck(api, output
            ? api.pointee.SessionGetOutputName(session, 0, allocator, &raw)
            : api.pointee.SessionGetInputName(session, 0, allocator, &raw))
        guard let raw else { return "" }
        defer {
            if let status = api.pointee.AllocatorFree(allocator, raw) { api.pointee.ReleaseStatus(status) }
        }
        return String(cString: raw)
    }
    #else
    init(path: String) throws {
        throw SessionError.unavailable(OnnxSession.unlinked)
    }

    func run(_ values: [Float], shape: [Int]) throws -> (values: [Float], shape: [Int]) {
        throw SessionError.unavailable(OnnxSession.unlinked)
    }

    func close() {}
    #endif
}

#if canImport(onnxruntime_c)
/// Turns an ONNX Runtime status into a thrown error and frees it. A nil status is success.
private func ortCheck(_ api: UnsafePointer<OrtApi>, _ status: OrtStatusPtr?) throws {
    guard let status else { return }
    let message = api.pointee.GetErrorMessage(status).map { String(cString: $0) } ?? "kesalahan tidak diketahui"
    api.pointee.ReleaseStatus(status)
    throw SessionError.unavailable("ONNX Runtime: \(message)")
}
#endif

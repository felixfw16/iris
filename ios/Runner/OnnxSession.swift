import Foundation

#if canImport(onnxruntime_objc)
import onnxruntime_objc
#elseif canImport(onnxruntime)
import onnxruntime
#endif

#if canImport(onnxruntime_objc) || canImport(onnxruntime)
let onnxRuntimeLinked = true
#else
let onnxRuntimeLinked = false
#endif

/// One ONNX Runtime session over a bundled model file.
///
/// The project compiles with or without the `onnxruntime-objc` pod. Without it every
/// call throws `SessionError.unavailable`, which is the same failure the callers
/// already reported before the runtime was wired in.
final class OnnxSession {
    static let unlinked = "Runtime ONNX belum tertaut pada paket iOS ini."

    #if canImport(onnxruntime_objc) || canImport(onnxruntime)
    private static let environment: ORTEnv? = try? ORTEnv(loggingLevel: ORTLoggingLevel.warning)
    private let session: ORTSession
    private let inputs: [String]
    private let outputs: [String]

    /// Two intra-op threads, matching the Android sessions. The Objective-C API exposes
    /// no inter-op setter, so that half of the Android configuration has no counterpart.
    init(path: String) throws {
        guard let environment = OnnxSession.environment else {
            throw SessionError.unavailable("Runtime ONNX gagal dimulai.")
        }
        let options = try ORTSessionOptions()
        try options.setIntraOpNumThreads(2)
        session = try ORTSession(env: environment, modelPath: path, sessionOptions: options)
        inputs = try session.inputNames()
        outputs = try session.outputNames()
        guard inputs.first?.isEmpty == false, !outputs.isEmpty else {
            throw SessionError.unavailable("Model ONNX tidak memiliki masukan atau keluaran.")
        }
    }

    /// Runs the first input and returns the first output as floats plus its shape.
    func run(_ values: [Float], shape: [Int]) throws -> (values: [Float], shape: [Int]) {
        guard let input = inputs.first, let output = outputs.first else {
            throw SessionError.unavailable(OnnxSession.unlinked)
        }
        let data = values.withUnsafeBufferPointer { NSMutableData(bytes: $0.baseAddress, length: $0.count * 4) }
        let tensor = try ORTValue(
            tensorData: data,
            elementType: ORTTensorElementDataType.float,
            shape: shape.map { NSNumber(value: $0) }
        )
        let result = try session.run(
            withInputs: [input: tensor],
            outputNames: Set([output]),
            runOptions: nil
        )
        guard let produced = result[output] else {
            throw SessionError.unavailable("Model ONNX tidak mengembalikan keluaran.")
        }
        let info = try produced.tensorTypeAndShapeInfo()
        let raw = Data(referencing: try produced.tensorData())
        let floats = raw.withUnsafeBytes { buffer -> [Float] in
            Array(buffer.bindMemory(to: Float.self))
        }
        return (floats, info.shape.map { $0.intValue })
    }

    func close() {}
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

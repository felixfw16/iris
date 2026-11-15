import Foundation

/// Fast path for explicit camera requests; other requests go to the model.
enum AssistantToolRouter {
    private static let text = try? NSRegularExpression(
        pattern: "\\b(teks|tulisan)\\b|\\b(baca|bacakan)\\s+(ini|itu)\\b",
        options: .caseInsensitive)
    private static let scene = try? NSRegularExpression(
        pattern: "(di\\s*depan|di\\s*sekitar|ada apa|apa (ini|itu)|\\b(lihat|kamera)\\b)",
        options: .caseInsensitive)

    static func route(_ question: String) -> String? {
        if matches(text, question) { return "read_text" }
        if matches(scene, question) { return "detect_objects" }
        return nil
    }

    private static func matches(_ expression: NSRegularExpression?, _ value: String) -> Bool {
        guard let expression else { return false }
        return expression.firstMatch(in: value, range: NSRange(value.startIndex..., in: value)) != nil
    }
}

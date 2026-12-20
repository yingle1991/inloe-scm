import Foundation
import Vision

let args = CommandLine.arguments
guard args.count > 1 else { print("[]"); exit(0) }
var results: [[String: Any]] = []
for path in args.dropFirst() {
    let url = URL(fileURLWithPath: path)
    let request = VNRecognizeTextRequest()
    request.recognitionLevel = .accurate
    request.recognitionLanguages = ["zh-Hans", "en-US"]
    request.usesLanguageCorrection = true
    let handler = VNImageRequestHandler(url: url, options: [:])
    do {
        try handler.perform([request])
        let lines = (request.results ?? []).compactMap { $0.topCandidates(1).first?.string }
        results.append(["text": lines.joined(separator: "\n"), "lines": lines.count])
    } catch {
        results.append(["text": "", "lines": 0])
    }
}
let data = try JSONSerialization.data(withJSONObject: results, options: [])
print(String(data: data, encoding: .utf8)!)

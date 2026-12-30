// Local macOS Vision recognizer. Read a single page rendered by PDFBox; no filesystem writes.
import Foundation
import Vision
import ImageIO
import Darwin

let bytes = FileHandle.standardInput.readDataToEndOfFile()
guard let source = CGImageSourceCreateWithData(bytes as CFData,nil),
      let image = CGImageSourceCreateImageAtIndex(source,0,nil) else { exit(2) }
let request = VNRecognizeTextRequest()
request.recognitionLevel = .accurate
request.usesLanguageCorrection = true
let languages = try request.supportedRecognitionLanguages()
request.recognitionLanguages = ["zh-Hans","en-US"].filter{ languages.contains($0) }
try VNImageRequestHandler(cgImage:image,options:[:]).perform([request])
for entry in request.results ?? [] {
    if let text = entry.topCandidates(1).first, text.confidence >= 0.45 {
        print(text.string)
    }
}

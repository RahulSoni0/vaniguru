// Fallback PDF text dump with macOS PDFKit: prints pages separated by \f.
import Foundation
import PDFKit
let url = URL(fileURLWithPath: CommandLine.arguments[1])
guard let doc = PDFDocument(url: url) else { exit(2) }
var out: [String] = []
for i in 0..<doc.pageCount { out.append(doc.page(at: i)?.string ?? "") }
print(out.joined(separator: "\u{0C}"), terminator: "")

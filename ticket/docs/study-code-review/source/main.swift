import AppKit

guard CommandLine.arguments.count == 3 else {
    fatalError("Usage: study-design-images <ticket directory> <output directory>")
}

let repo = URL(fileURLWithPath: CommandLine.arguments[1], isDirectory: true)
let output = URL(fileURLWithPath: CommandLine.arguments[2], isDirectory: true)
let images = output.appendingPathComponent("pages", isDirectory: true)
try FileManager.default.createDirectory(at: images, withIntermediateDirectories: true)
let pages = firstPages + lastPages
precondition(pages.map(\.number) == Array(1...10))

func canvas(_ width: Int, _ height: Int) -> CGContext {
    CGContext(data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: 0,
              space: CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)!
}

func png(_ context: CGContext, _ target: URL) throws {
    try NSBitmapImageRep(cgImage: context.makeImage()!).representation(using: .png, properties: [:])!
        .write(to: target, options: .atomic)
}

func pngName(_ page: Page) -> String { String(format: "page-%02d.png", page.number) }

func render(_ page: Page) throws {
    let zoom: CGFloat = 1.2
    let context = canvas(1920, 1080)
    context.translateBy(x: 0, y: 1080)
    context.scaleBy(x: zoom, y: -zoom)
    context.interpolationQuality = .high
    NSGraphicsContext.saveGraphicsState()
    NSGraphicsContext.current = NSGraphicsContext(cgContext: context, flipped: true)
    let layout = Layout(context, repo, page)
    if page.number != 1 { layout.frame() }
    page.draw(layout)
    if page.number != 1 { layout.footer() }
    NSGraphicsContext.restoreGraphicsState()
    try png(context, images.appendingPathComponent(pngName(page)))
    print("Rendered \(page.number) · \(page.heading)")
}

func boardName(_ group: ArraySlice<Page>) -> String {
    String(format: "overview-%02d-%02d.png", group.first!.number, group.last!.number)
}

func board(_ group: ArraySlice<Page>) throws {
    let boardW = 1800
    let boardH = 858
    let frameWidth: CGFloat = 550
    let frameHeight = frameWidth * pageHeight / pageWidth
    let gap: CGFloat = 27
    let cg = canvas(boardW, boardH)
    cg.interpolationQuality = .high
    cg.setFillColor(gallery.cgColor)
    cg.fill(CGRect(x: 0, y: 0, width: boardW, height: boardH))

    func origin(_ index: Int) -> (CGFloat, CGFloat) {
        let row = index < 3 ? 0 : 1
        let count = row == 0 ? 3 : 2
        let column = row == 0 ? index : index - 3
        let rowWidth = CGFloat(count) * frameWidth + CGFloat(count - 1) * gap
        return ((CGFloat(boardW) - rowWidth) / 2 + CGFloat(column) * (frameWidth + gap),
                107 + CGFloat(row) * (frameHeight + 59))
    }
    for (index, page) in group.enumerated() {
        let (x, y) = origin(index)
        let image = NSImage(contentsOf: images.appendingPathComponent(pngName(page)))!
            .cgImage(forProposedRect: nil, context: nil, hints: nil)!
        let bottom = CGFloat(boardH) - y - frameHeight
        cg.setFillColor(rule.cgColor)
        cg.fill(CGRect(x: x - 1, y: bottom - 1, width: frameWidth + 2, height: frameHeight + 2))
        cg.draw(image, in: CGRect(x: x, y: bottom, width: frameWidth, height: frameHeight))
    }
    cg.translateBy(x: 0, y: CGFloat(boardH))
    cg.scaleBy(x: 1, y: -1)
    NSGraphicsContext.saveGraphicsState()
    NSGraphicsContext.current = NSGraphicsContext(cgContext: cg, flipped: true)
    func caption(_ value: String, x: CGFloat, y: CGFloat, w: CGFloat, size: CGFloat, family: Family, tone: NSColor) {
        let draw = NSAttributedString(string: value, attributes: [.font: font(family, size), .foregroundColor: tone])
        draw.draw(with: CGRect(x: x, y: y, width: w, height: 49), options: [.usesLineFragmentOrigin, .usesFontLeading])
    }
    caption("Ticket 설계 읽기", x: 48, y: 22, w: 1100, size: 40, family: .serif, tone: ink)
    caption(String(format: "%02d–%02d쪽", group.first!.number, group.last!.number),
            x: 1515, y: 40, w: 225, size: 21, family: .bold, tone: copper)
    for (index, page) in group.enumerated() {
        let (x, y) = origin(index)
        caption(String(format: "%02d", page.number) + "  " + page.heading,
                x: x, y: y + frameHeight + 11, w: frameWidth, size: 20, family: .bold, tone: ink)
    }
    NSGraphicsContext.restoreGraphicsState()
    try png(cg, output.appendingPathComponent(boardName(group)))
}

func html(_ value: String) -> String {
    value.replacingOccurrences(of: "&", with: "&amp;")
         .replacingOccurrences(of: "<", with: "&lt;")
         .replacingOccurrences(of: ">", with: "&gt;")
         .replacingOccurrences(of: "\"", with: "&quot;")
}

func sourceLink(_ ref: Reference) -> String {
    let target = repo.appendingPathComponent(ref.path).standardizedFileURL.resolvingSymlinksInPath()
    precondition(FileManager.default.fileExists(atPath: target.path), "Missing reference \(ref.path)")
    let from = output.standardizedFileURL.resolvingSymlinksInPath().pathComponents
    let to = target.pathComponents
    let common = zip(from, to).prefix(while: { $0.0 == $0.1 }).count
    let url = (Array(repeating: "..", count: from.count - common) + Array(to.dropFirst(common)))
        .map { $0.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed) ?? $0 }.joined(separator: "/")
    let name = target.lastPathComponent + (ref.line.map { " · \($0)행" } ?? "")
    return "<a href=\"\(html(url))\">\(html(name))</a>"
}

let list = pages.map { page in
    let src = "pages/" + pngName(page)
    let heading = "\(page.number)쪽 · \(page.heading)"
    let refs = page.references.map(sourceLink).joined(separator: " · ")
    return """
    <li><figure><a href="\(src)" aria-label="\(html(heading)) 원본"><img width="1920" height="1080" loading="lazy" src="\(src)" alt="\(html(heading))"></a>
    <figcaption><a href="\(src)"><strong>\(html(heading))</strong></a><small>\(html(page.phase)) · \(page.minutes)</small>
    <details><summary>코드와 문서 근거</summary><p>\(refs)</p></details></figcaption></figure></li>
    """
}.joined(separator: "\n")
let galleryHTML = """
<!doctype html>
<html lang="ko"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<title>Ticket 설계 읽기 · 이미지 시안 10쪽</title>
<style>
*{box-sizing:border-box}body{margin:0;background:#faf4e8;color:#182e3c;font:17px/1.55 "Apple SD Gothic Neo",sans-serif}
main{max-width:1300px;margin:auto;padding:44px 26px 60px}header{border-top:2px solid #814829;padding-top:14px}
h1{font:clamp(34px,5vw,54px)/1.25 AppleMyungjo,serif;margin:0}p{margin:8px 0 15px}nav{display:flex;gap:22px;flex-wrap:wrap}
a{color:#265e56;text-underline-offset:3px}a:focus-visible{outline:2px solid #814829;outline-offset:4px}
ol{display:grid;grid-template-columns:repeat(auto-fit,minmax(360px,1fr));list-style:none;gap:22px;padding:0;margin:33px 0}
figure{margin:0}img{display:block;width:100%;height:auto;border:1px solid #d8cab6;margin-bottom:7px}small{display:block;color:#425763}
details{margin-top:5px;font-size:14px}summary{cursor:pointer}details p{overflow-wrap:anywhere}
@media(max-width:480px){main{padding:29px 16px}ol{grid-template-columns:1fr}}
</style></head>
<body><main><header><h1>Ticket 설계 읽기</h1>
<p>150분 스터디 · 16:9 이미지 10쪽. 지면을 누르면 1920×1080 원본을 볼 수 있습니다.</p>
<nav aria-label="지면 모음"><a href="overview-01-05.png">1–5쪽 모아 보기</a><a href="overview-06-10.png">6–10쪽 모아 보기</a></nav>
</header><ol>\(list)</ol></main></body></html>
"""

for page in pages { try render(page) }
try board(pages.prefix(5))
try board(pages.suffix(5))
try galleryHTML.write(to: output.appendingPathComponent("index.html"), atomically: true, encoding: .utf8)

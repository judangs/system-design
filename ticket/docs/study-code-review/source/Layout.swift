import AppKit

let pageWidth: CGFloat = 1600
let pageHeight: CGFloat = 900
let margin: CGFloat = 86
let contentWidth: CGFloat = pageWidth - 2 * margin

func rgb(_ color: UInt32) -> NSColor {
    NSColor(srgbRed: Double((color >> 16) & 255) / 255,
            green: Double((color >> 8) & 255) / 255,
            blue: Double(color & 255) / 255, alpha: 1)
}

let paper = rgb(0xFAF4E8)
let ink = rgb(0x182E3C)
let muted = rgb(0x425763)
let copper = rgb(0x814829)
let teal = rgb(0x265E56)
let rule = rgb(0xD8CAB6)
let pale = rgb(0xEFE7D8)
let chalk = rgb(0xF8ECDD)
let mint = rgb(0xE7EDE4)
let rose = rgb(0xF1E0D2)
let gallery = rgb(0xEAE3D6)
let white = rgb(0xFFF9EF)

enum Family { case serif, body, bold, mono }

func font(_ family: Family, _ size: CGFloat) -> NSFont {
    let names: [Family: String] = [.serif: "AppleMyungjo", .body: "AppleSDGothicNeo-Regular",
                                  .bold: "AppleSDGothicNeo-Bold", .mono: "Menlo-Regular"]
    return NSFont(name: names[family]!, size: size) ?? NSFont.systemFont(ofSize: size)
}

struct Reference {
    let path: String
    let line: Int?
    init(_ path: String, _ line: Int? = nil) { self.path = path; self.line = line }
}

struct Page {
    let number: Int
    let heading: String
    let phase: String
    let minutes: String
    let lead: String
    let references: [Reference]
    let draw: (Layout) -> Void
}

final class Layout {
    let cg: CGContext
    let repo: URL
    let page: Page

    init(_ cg: CGContext, _ repo: URL, _ page: Page) {
        self.cg = cg
        self.repo = repo
        self.page = page
    }

    func fill(_ x: CGFloat, _ y: CGFloat, _ w: CGFloat, _ h: CGFloat, _ color: NSColor) {
        cg.setFillColor(color.cgColor)
        cg.fill(CGRect(x: x, y: y, width: w, height: h))
    }

    func line(_ x: CGFloat, _ y: CGFloat, _ tx: CGFloat, _ ty: CGFloat,
              tone: NSColor = rule, weight: CGFloat = 1, dashed: Bool = false) {
        cg.saveGState()
        cg.setStrokeColor(tone.cgColor)
        cg.setLineWidth(weight)
        if dashed { cg.setLineDash(phase: 0, lengths: [6, 5]) }
        cg.move(to: CGPoint(x: x, y: y))
        cg.addLine(to: CGPoint(x: tx, y: ty))
        cg.strokePath()
        cg.restoreGState()
    }

    func arrow(_ x: CGFloat, _ y: CGFloat, _ tx: CGFloat, _ ty: CGFloat, tone: NSColor = teal) {
        line(x, y, tx, ty, tone: tone, weight: 2.2)
        let angle = atan2(ty - y, tx - x)
        for shift in [-0.48, 0.48] {
            line(tx, ty, tx - 10 * cos(angle + shift), ty - 10 * sin(angle + shift), tone: tone, weight: 2.2)
        }
    }

    func dot(_ x: CGFloat, _ y: CGFloat, _ radius: CGFloat = 5, tone: NSColor = teal) {
        cg.setFillColor(tone.cgColor)
        cg.fillEllipse(in: CGRect(x: x - radius, y: y - radius, width: radius * 2, height: radius * 2))
    }

    func outline(_ x: CGFloat, _ y: CGFloat, _ w: CGFloat, _ h: CGFloat, tone: NSColor = rule) {
        cg.setStrokeColor(tone.cgColor)
        cg.setLineWidth(1.1)
        cg.stroke(CGRect(x: x, y: y, width: w, height: h))
    }

    @discardableResult
    func text(_ value: String, _ x: CGFloat, _ y: CGFloat, _ width: CGFloat, _ size: CGFloat,
              family: Family = .body, tone: NSColor = ink, lineSpacing: CGFloat = 5,
              align: NSTextAlignment = .left, until: CGFloat? = nil, paint: Bool = true) -> CGFloat {
        let style = NSMutableParagraphStyle()
        style.alignment = align
        style.lineSpacing = lineSpacing
        style.lineBreakMode = .byWordWrapping
        if family == .mono { style.headIndent = 18 } else { style.lineBreakStrategy = .hangulWordPriority }
        let attrs: [NSAttributedString.Key: Any] = [.font: font(family, size), .foregroundColor: tone, .paragraphStyle: style]
        let string = NSAttributedString(string: value, attributes: attrs)
        let options: NSString.DrawingOptions = [.usesLineFragmentOrigin, .usesFontLeading]
        let h = ceil(string.boundingRect(with: CGSize(width: width, height: 2000), options: options).height)
        let bottom = until ?? pageHeight - 13
        precondition(x >= 0 && x + width <= pageWidth + 1 && y + h <= bottom,
                     "Page \(page.number): \(value.prefix(70)) at \(y) height \(h), max \(bottom)")
        if paint {
            string.draw(with: CGRect(x: x, y: y, width: width, height: h + 3), options: options)
        }
        return h
    }

    @discardableResult
    func prose(_ values: [String], x: CGFloat, y: CGFloat, width: CGFloat, until: CGFloat,
               size: CGFloat = 25, gap: CGFloat = 15) -> CGFloat {
        var next = y
        for value in values {
            next += text(value, x, next, width, size, lineSpacing: 7, until: until) + gap
        }
        return next
    }

    func frame() {
        fill(0, 0, pageWidth, pageHeight, paper)
        line(margin, 55, pageWidth - margin, 55, tone: copper, weight: 1.6)
        text(page.phase, margin, 70, 1050, 19, family: .bold, tone: copper)
        text(page.minutes, 1120, 70, 394, 19, tone: muted, align: .right)
        text(page.heading, margin - 1, 109, contentWidth + 1, 56, family: .serif, until: 190)
        text(page.lead, margin, 194, contentWidth, 26, tone: muted, until: 240)
        line(margin, 239, pageWidth - margin, 239)
    }

    func footer() {
        line(margin, 842, pageWidth - margin, 842)
        text("Ticket 설계 읽기", margin, 855, 700, 17, family: .bold, tone: muted)
        text(String(format: "%02d  /  10", page.number), 1320, 851, 194, 21,
             family: .mono, tone: copper, align: .right)
    }

    func label(_ value: String, _ x: CGFloat, _ y: CGFloat, _ w: CGFloat) {
        text(value, x, y, w, 20, family: .bold, tone: copper)
    }

    func chip(_ title: String, _ detail: String, x: CGFloat, y: CGFloat, width: CGFloat,
              shade: NSColor = mint, color: NSColor = teal, height: CGFloat = 71) {
        fill(x, y, width, height, shade)
        text(title, x + 10, y + 9, width - 20, 23, family: .bold, tone: color, align: .center, until: y + 38)
        text(detail, x + 10, y + 39, width - 20, 17, align: .center, until: y + height - 3)
    }

    func note(_ title: String, _ detail: String, x: CGFloat, y: CGFloat, width: CGFloat,
              accent: NSColor = copper, until: CGFloat = 828, size: CGFloat = 22) {
        line(x, y, x + 53, y, tone: accent, weight: 2)
        text(title, x, y + 12, width, 17, family: .bold, tone: accent, until: until)
        text(detail, x, y + 41, width, size, lineSpacing: 5, until: until)
    }

    @discardableResult
    func source(_ file: String, _ ranges: [ClosedRange<Int>], x: CGFloat, y: CGFloat, width: CGFloat,
                size: CGFloat = 20, mark: Set<Int> = [], until: CGFloat) -> CGFloat {
        let fileURL = repo.appendingPathComponent(file)
        let all = try! String(contentsOf: fileURL, encoding: .utf8).components(separatedBy: "\n")
        let selected = ranges.flatMap { Array($0) }
        precondition(!selected.isEmpty && selected.allSatisfy { all.indices.contains($0 - 1) }, file)
        let baseline = selected.filter { !all[$0 - 1].isEmpty }
            .map { all[$0 - 1].prefix(while: { $0 == " " }).count }.min() ?? 0
        let list = ranges.map { $0.count == 1 ? "\($0.lowerBound)" : "\($0.lowerBound)–\($0.upperBound)" }.joined(separator: ", ")
        let title = "\(fileURL.lastPathComponent) · \(list)행 발췌"
        let gutter: CGFloat = 57
        var lines: [(Int?, String, CGFloat)] = []
        var previous: Int?
        let lineGap: CGFloat = 3
        for index in selected {
            if let prev = previous, index > prev + 1 { lines.append((nil, "…", size + 2)) }
            let code = String(all[index - 1].dropFirst(baseline))
            let h = code.isEmpty ? size : text(code, x + gutter + 17, y, width - gutter - 34,
                                                 size, family: .mono, lineSpacing: 2, paint: false)
            lines.append((index, code, h))
            previous = index
        }
        let headingHeight = text(title, x + 14, y + 12, width - 28, 16, family: .bold, tone: copper, paint: false)
        let bodyY = y + 23 + headingHeight
        let end = bodyY + lines.map { $0.2 + lineGap }.reduce(0, +) + 12
        precondition(end <= until, "Page \(page.number): source \(file) end \(end) exceeds \(until)")
        fill(x, y, width, end - y, pale)
        text(title, x + 14, y + 12, width - 28, 16, family: .bold, tone: copper)
        line(x + gutter, bodyY - 1, x + gutter, end - 11)
        var row = bodyY
        for (number, code, h) in lines {
            if let number {
                if mark.contains(number) { fill(x + gutter + 3, row - 1, width - gutter - 11, h + 2, mint) }
                text(String(number), x + 5, row + 2, gutter - 14, size - 3, family: .mono, tone: muted, align: .right)
            }
            if !code.isEmpty {
                text(code, x + gutter + 17, row, width - gutter - 34, size, family: .mono,
                     tone: number == nil ? muted : ink, lineSpacing: 2)
            }
            row += h + lineGap
        }
        return end
    }
}

let k = "backend/src/main/kotlin/org/study/"
let r = "backend/src/main/resources/"
let booking = k + "booking/BookingService.kt"
let idem = k + "booking/BookingIdempotencyRepository.kt"
let seat = k + "screening/SeatRepository.kt"
let queueLua = r + "redis/waiting-room.lua"
let cacheLua = r + "redis/seat-map-fill.lua"
let notifier = k + "events/BookingEventNotifier.kt"

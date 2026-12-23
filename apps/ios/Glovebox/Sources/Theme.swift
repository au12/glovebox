import ImageIO
import SwiftUI
import UIKit

// Glovebox's look, the same as the web pages (wwwroot/css/glovebox.css) and the Android app (ui/Theme.kt): the
// instrument cluster. Monochrome chrome, colour kept for the telltales, Barlow throughout.

private func dyn(_ light: UInt32, _ dark: UInt32, _ la: CGFloat = 1, _ da: CGFloat = 1) -> Color {
    func c(_ v: UInt32, _ a: CGFloat) -> UIColor {
        UIColor(red: CGFloat((v >> 16) & 0xFF) / 255, green: CGFloat((v >> 8) & 0xFF) / 255, blue: CGFloat(v & 0xFF) / 255, alpha: a)
    }
    return Color(UIColor { $0.userInterfaceStyle == .dark ? c(dark, da) : c(light, la) })
}

enum GB {
    static let bg = dyn(0xF1F3F6, 0x0F1620)
    static let surface = dyn(0xFFFFFF, 0x151E29)
    static let raised = dyn(0xFFFFFF, 0x1B2533)
    static let sunken = dyn(0xE9EDF2, 0x0C121A)
    static let line = dyn(0xDCE2EA, 0x243142)
    static let lineStrong = dyn(0xC3CDD9, 0x33445A)
    static let text = dyn(0x121A24, 0xE8EDF3)
    static let text2 = dyn(0x4A5869, 0xA2AFBF)
    static let text3 = dyn(0x7B8899, 0x6F7D90)
    static let ink = dyn(0x121A24, 0xE8EDF3)
    static let onInk = dyn(0xFFFFFF, 0x0F1620)

    static let red = dyn(0xE5483B, 0xFF6457), redText = dyn(0xC0352A, 0xFF8278), redSoft = dyn(0xE5483B, 0xFF6457, 0.11, 0.14)
    static let orange = dyn(0xF08A24, 0xFF9A42), orangeText = dyn(0xB45A08, 0xFFAA62), orangeSoft = dyn(0xF08A24, 0xFF9A42, 0.13, 0.14)
    static let amber = dyn(0xF2BE2C, 0xF4C542), amberText = dyn(0x8E6A00, 0xF6CF5E), amberSoft = dyn(0xF2BE2C, 0xF4C542, 0.18, 0.14)
    static let green = dyn(0x22A565, 0x4CCF89), greenText = dyn(0x157A49, 0x63D99A), greenSoft = dyn(0x22A565, 0x4CCF89, 0.11, 0.12)
    static let blue = dyn(0x2F7FE0, 0x5AAEFF), blueText = dyn(0x1E64BA, 0x7DBFFF), blueSoft = dyn(0x2F7FE0, 0x5AAEFF, 0.11, 0.13)

    static let drumEdge = dyn(0x2A3646, 0x2C3A4C), drumFace = dyn(0x121A24, 0x0B1118), drumText = dyn(0xF4F7FB, 0xF1F5FA)
    static let drumWell = dyn(0xE9EDF2, 0x070B10), drumWellLine = dyn(0xDCE2EA, 0x1E2937)

    /// A telltale's lamp, readable text in its colour, and a soft wash behind it.
    static func status(_ s: DueStatus) -> (fill: Color, text: Color, soft: Color) {
        switch s {
        case .overdue: (red, redText, redSoft)
        case .urgent: (orange, orangeText, orangeSoft)
        case .soon: (amber, amberText, amberSoft)
        case .info: (blue, blueText, blueSoft)
        case .ok: (green, greenText, greenSoft)
        }
    }
}

extension Font {
    /// Barlow for reading, scaling with the reader's text size.
    static func barlow(_ size: CGFloat, _ weight: Font.Weight = .regular, relativeTo style: Font.TextStyle = .body) -> Font {
        let name = switch weight {
        case .bold, .heavy, .black: "Barlow-Bold"
        case .semibold: "Barlow-SemiBold"
        case .medium: "Barlow-Medium"
        default: "Barlow-Regular"
        }
        return .custom(name, size: size, relativeTo: style)
    }
    /// Barlow Semi Condensed, for titles.
    static func display(_ size: CGFloat, relativeTo style: Font.TextStyle = .title) -> Font {
        .custom(size >= 20 ? "BarlowSemiCondensed-Bold" : "BarlowSemiCondensed-SemiBold", size: size, relativeTo: style)
    }
    static let gbBody = barlow(17)
    static let gbCallout = barlow(15)
    static let gbFootnote = barlow(13, relativeTo: .footnote)
    static let gbHeadline = barlow(17, .semibold, relativeTo: .headline)
    static let gbSub = barlow(15, .semibold, relativeTo: .subheadline)
}

// MARK: surfaces

/// The web's card: a surface with a hairline border.
struct CardStyle: ViewModifier {
    var radius: CGFloat = 16
    var fill: Color = GB.surface
    func body(content: Content) -> some View {
        content.background(fill, in: RoundedRectangle(cornerRadius: radius, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: radius, style: .continuous).strokeBorder(GB.line, lineWidth: 1))
            .clipShape(RoundedRectangle(cornerRadius: radius, style: .continuous))
    }
}

extension View {
    func card(radius: CGFloat = 16, fill: Color = GB.surface) -> some View { modifier(CardStyle(radius: radius, fill: fill)) }

    /// Eases in the first time it is shown; later rows wait a beat longer, so a list arrives as a cascade.
    func reveal(_ index: Int = 0) -> some View { modifier(Reveal(index: index)) }
}

struct Reveal: ViewModifier {
    let index: Int
    @State private var shown = false
    @Environment(\.accessibilityReduceMotion) private var still
    func body(content: Content) -> some View {
        content.opacity(shown || still ? 1 : 0).offset(y: shown || still ? 0 : 14)
            .onAppear { withAnimation(.easeOut(duration: 0.4).delay(Double(min(index, 8)) * 0.045)) { shown = true } }
    }
}

/// A card that springs in a touch when pressed.
struct PressStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label.scaleEffect(configuration.isPressed ? 0.985 : 1).animation(.spring(response: 0.25, dampingFraction: 0.7), value: configuration.isPressed)
    }
}

/// The web's primary button: ink on paper (paper on ink at night).
struct InkButtonStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label.font(.barlow(15, .semibold)).foregroundStyle(GB.onInk).padding(.horizontal, 16).frame(minHeight: 46)
            .frame(maxWidth: .infinity).background(GB.ink.opacity(configuration.isPressed ? 0.85 : 1), in: RoundedRectangle(cornerRadius: 10, style: .continuous))
    }
}

/// The web's secondary button: a raised surface with a hairline.
struct QuietButtonStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label.font(.barlow(15, .semibold)).foregroundStyle(GB.text).padding(.horizontal, 16).frame(minHeight: 46)
            .frame(maxWidth: .infinity).background(configuration.isPressed ? GB.sunken : GB.raised, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: 10, style: .continuous).strokeBorder(GB.lineStrong, lineWidth: 1))
    }
}

/// "Coming up ................ All reminders"
struct BlockHead: View {
    let title: String
    var action: String? = nil
    var onAction: () -> Void = {}
    var body: some View {
        HStack(alignment: .firstTextBaseline) {
            Text(title).font(.display(22, relativeTo: .title2)).foregroundStyle(GB.text)
            Spacer()
            if let action { Button(action, action: onAction).font(.barlow(15, .semibold)).foregroundStyle(GB.text).underline() }
        }
        .padding(.top, 6)
    }
}

// MARK: telltales

/// A telltale lamp. The pressing ones carry a soft halo, as on the web; an overdue one breathes slowly.
struct Dot: View {
    let status: DueStatus
    var size: CGFloat = 9
    var breathe = false
    @State private var glow = false
    @Environment(\.accessibilityReduceMotion) private var still

    var body: some View {
        let c = GB.status(status)
        ZStack {
            if status == .overdue || status == .urgent || status == .soon {
                Circle().fill(c.soft).frame(width: size + 6, height: size + 6).opacity(breathe && status == .overdue && glow ? 0.5 : 1)
            }
            Circle().fill(c.fill).frame(width: size, height: size)
        }
        .frame(width: size + 6, height: size + 6)
        .onAppear { if breathe && status == .overdue && !still { withAnimation(.easeInOut(duration: 1.1).repeatForever(autoreverses: true)) { glow = true } } }
        .accessibilityHidden(true)
    }
}

/// A status pill: lamp and word. On a photo it is dark glass with the telltale's colour as text.
struct Pill: View {
    let text: String
    var status: DueStatus? = nil
    var onPhoto = false
    var lamp = true

    var body: some View {
        var fg = GB.text2, bg = GB.sunken
        if onPhoto {
            bg = Color(red: 0.04, green: 0.055, blue: 0.08).opacity(0.73)
            switch status {
            case .overdue: fg = Color(red: 1, green: 0.51, blue: 0.47)
            case .urgent: fg = Color(red: 1, green: 0.67, blue: 0.38)
            case .soon: fg = Color(red: 0.96, green: 0.81, blue: 0.37)
            case .ok: fg = Color(red: 0.44, green: 0.89, blue: 0.65)
            default: fg = Color(white: 0.88)
            }
        } else if let status {
            fg = GB.status(status).text
            bg = GB.status(status).soft
        }
        return HStack(spacing: 6) {
            if lamp { Circle().fill(fg).frame(width: 7, height: 7) }
            Text(text).font(.barlow(13, .semibold, relativeTo: .caption)).lineLimit(1)
        }
        .foregroundStyle(fg).padding(.horizontal, 10).padding(.vertical, 4).background(bg, in: Capsule())
    }
}

/// The licence plate, as on the web card.
struct PlateBadge: View {
    let text: String
    var body: some View {
        Text(text.uppercased()).font(.custom("BarlowSemiCondensed-SemiBold", size: 14)).tracking(0.9).lineLimit(1)
            .foregroundStyle(Color(red: 0.07, green: 0.1, blue: 0.14)).padding(.horizontal, 7).padding(.vertical, 1)
            .background(Color(red: 0.96, green: 0.97, blue: 0.98), in: RoundedRectangle(cornerRadius: 5))
            .overlay(RoundedRectangle(cornerRadius: 5).strokeBorder(Color(red: 0.07, green: 0.1, blue: 0.14), lineWidth: 1.5))
    }
}

/// How much of a reminder's interval is used up: the web's gauge, with a tick every tenth and a blue mark where the heads-up
/// falls. The fill sweeps in when it first shows.
struct Gauge: View {
    let progress: Double
    let status: DueStatus
    var mark: Double? = nil
    @State private var shown = 0.0

    var body: some View {
        let fill = status == .info ? GB.green : GB.status(status).fill
        GeometryReader { geo in
            let w = geo.size.width
            ZStack(alignment: .leading) {
                Capsule().fill(GB.sunken).frame(height: 8)
                Capsule().fill(fill).frame(width: max(6, min(w, w * shown)), height: 8)
                ForEach(1..<10, id: \.self) { i in Rectangle().fill(GB.bg.opacity(0.7)).frame(width: 1, height: 8).offset(x: w * Double(i) / 10 - 0.5) }
                if let mark, mark > 0.02, mark < 0.98 {
                    RoundedRectangle(cornerRadius: 1).fill(GB.blue).frame(width: 2, height: 16).offset(x: w * mark - 1)
                    Circle().fill(GB.blue).frame(width: 7, height: 7).overlay(Circle().stroke(GB.surface, lineWidth: 1.5)).offset(x: w * mark - 3.5, y: -8)
                }
            }
            .frame(height: 16)
        }
        .frame(height: 16)
        .onAppear { withAnimation(.easeOut(duration: 0.7).delay(0.12)) { shown = min(max(progress, 0), 1) } }
        .accessibilityElement().accessibilityLabel("\(Int(min(max(progress, 0), 1) * 100))% of the interval used")
    }
}

// MARK: the odometer

/// The odometer as drums, Glovebox's signature: six digits on dark rollers, the way the web pages show a car's reading.
/// With `roll` the drums spin up from zero when the reading first appears; a reading that changes later rolls on.
struct Odometer: View {
    enum Size { case small, medium, large
        var font: CGFloat { switch self { case .small: 18; case .medium: 27; case .large: 36 } }
        var pad: CGFloat { self == .small ? 2 : 3 }
        var radius: CGFloat { self == .small ? 7 : 9 }
    }
    let value: Int
    let unit: String
    var size: Size = .medium
    var roll = false
    var onPhoto = false

    var body: some View {
        let digits = Array(String(max(0, value)).leftPad(6))
        HStack(alignment: .lastTextBaseline, spacing: size == .small ? 5 : 8) {
            HStack(spacing: 2) {
                ForEach(Array(digits.enumerated()), id: \.offset) { i, ch in
                    Drum(digit: ch.wholeNumberValue ?? 0, index: i, size: size, roll: roll).id(digits.count - i)
                }
            }
            .padding(size.pad)
            .background(onPhoto ? Color.black.opacity(0.6) : GB.drumWell, in: RoundedRectangle(cornerRadius: size.radius, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: size.radius, style: .continuous).strokeBorder(onPhoto ? Color.white.opacity(0.12) : GB.drumWellLine, lineWidth: 1))
            Text(unit).font(.barlow(size == .small ? 11 : size.font * 0.4, .semibold)).foregroundStyle(onPhoto ? Color.white.opacity(0.75) : GB.text2)
        }
        .accessibilityElement().accessibilityLabel("\(value.formatted()) \(unit)")
    }
}

private extension String {
    func leftPad(_ n: Int) -> String { count >= n ? self : String(repeating: "0", count: n - count) + self }
}

private struct Drum: View {
    let digit: Int
    let index: Int
    let size: Odometer.Size
    let roll: Bool
    @State private var position: Double = -1
    @Environment(\.accessibilityReduceMotion) private var still

    var body: some View {
        DrumFace(position: max(position, 0), size: size)
            .onAppear {
                guard position < 0 else { return }
                if roll && !still {
                    position = 0
                    withAnimation(.timingCurve(0.2, 0.8, 0.2, 1, duration: 1.4).delay(Double(index) * 0.06 + 0.12)) { position = Double(digit) }
                } else { position = Double(digit) }
            }
            .onChange(of: digit) { _, d in withAnimation(.timingCurve(0.2, 0.8, 0.2, 1, duration: 0.7)) { position = Double(d) } }
    }
}

/// One drum at a position between 0 and 9; SwiftUI animates the position frame by frame, so the figures roll.
private struct DrumFace: View, Animatable {
    var position: Double
    let size: Odometer.Size
    var animatableData: Double { get { position } set { position = newValue } }

    var body: some View {
        let w = size.font * 0.78, h = size.font * 1.22
        let p = min(max(position, 0), 9)
        let low = Int(p.rounded(.down))
        let turn = p - Double(low)
        ZStack {
            LinearGradient(stops: [.init(color: GB.drumEdge, location: 0), .init(color: GB.drumFace, location: 0.48), .init(color: GB.drumFace, location: 0.52), .init(color: GB.drumEdge, location: 1)],
                           startPoint: .top, endPoint: .bottom)
            figure(low).offset(y: -h * turn)
            if turn > 0 && low < 9 { figure(low + 1).offset(y: h * (1 - turn)) }
            LinearGradient(stops: [.init(color: .black.opacity(0.35), location: 0), .init(color: .clear, location: 0.28), .init(color: .clear, location: 0.72), .init(color: .black.opacity(0.35), location: 1)],
                           startPoint: .top, endPoint: .bottom)
        }
        .frame(width: w, height: h)
        .clipShape(RoundedRectangle(cornerRadius: size == .small ? 3 : 4, style: .continuous))
    }

    private func figure(_ d: Int) -> some View {
        Text(String(d)).font(.custom("BarlowCondensed-SemiBold", size: size.font)).foregroundStyle(GB.drumText)
            .frame(width: size.font * 0.78, height: size.font * 1.22)
    }
}

// MARK: photos and the mark

/// A car's photo, or the web's empty frame with a car in it. The photo fades in once it is on the phone.
struct VehiclePhoto: View {
    let image: String?
    var iconSize: CGFloat = 54
    /// Where words stand in the middle: how far the car that stands in for a photo is moved up.
    var iconLift: CGFloat = 0
    var maxPixels: CGFloat = 1400
    @EnvironmentObject private var model: AppModel
    @State private var loaded: UIImage?

    var body: some View {
        ZStack {
            LinearGradient(colors: [GB.raised, GB.sunken], startPoint: .topLeading, endPoint: .bottomTrailing)
            if let loaded {
                Image(uiImage: loaded).resizable().scaledToFill().transition(.opacity)
            } else {
                Image(systemName: "car.side").font(.system(size: iconSize * 0.7, weight: .light)).foregroundStyle(GB.text3.opacity(0.7)).offset(y: -iconLift)
            }
        }
        .clipped()
        .task(id: "\(image ?? "")-\(model.filesChanged)") {
            guard let image else { loaded = nil; return }
            if let cached = PhotoCache.shared.get(image, maxPixels) { loaded = cached; return }
            guard let file = await model.photo(image) else { return }
            let decoded = await Task.detached { PhotoCache.decode(file, maxPixels) }.value
            if let decoded { PhotoCache.shared.put(image, maxPixels, decoded); withAnimation(.easeOut(duration: 0.25)) { loaded = decoded } }
        }
    }
}

/// Decoded car photos, sized for where they are shown.
final class PhotoCache {
    static let shared = PhotoCache()
    private let cache = NSCache<NSString, UIImage>()
    init() { cache.totalCostLimit = 32 * 1024 * 1024 }
    func get(_ image: String, _ px: CGFloat) -> UIImage? { cache.object(forKey: "\(image)@\(Int(px))" as NSString) }
    func put(_ image: String, _ px: CGFloat, _ img: UIImage) { cache.setObject(img, forKey: "\(image)@\(Int(px))" as NSString, cost: Int(img.size.width * img.size.height * img.scale * img.scale * 4)) }
    func clear() { cache.removeAllObjects() }

    /// Decodes no bigger than needed, upright, without ever failing loudly.
    static func decode(_ url: URL, _ maxPixels: CGFloat) -> UIImage? {
        guard let src = CGImageSourceCreateWithURL(url as CFURL, nil) else { return nil }
        let opts: [CFString: Any] = [kCGImageSourceCreateThumbnailFromImageAlways: true, kCGImageSourceCreateThumbnailWithTransform: true,
                                     kCGImageSourceThumbnailMaxPixelSize: maxPixels]
        guard let cg = CGImageSourceCreateThumbnailAtIndex(src, 0, opts as CFDictionary) else { return nil }
        return UIImage(cgImage: cg)
    }
}

/// The darkening at the foot of a photo that keeps the plate and odometer readable.
struct PhotoShade: View {
    var strong: Bool
    var body: some View {
        LinearGradient(colors: [.clear, Color(red: 0.02, green: 0.04, blue: 0.06).opacity(strong ? 0.72 : 0.28)], startPoint: .center, endPoint: .bottom)
            .allowsHitTesting(false)
    }
}

struct BrandMark: View {
    var body: some View { Image("BrandMark").resizable().scaledToFit().accessibilityHidden(true) }
}

struct EmptyState<Action: View>: View {
    let title: String
    let text: String
    var symbol: String? = nil
    @ViewBuilder var action: () -> Action

    var body: some View {
        VStack(spacing: 8) {
            if let symbol { Image(systemName: symbol).font(.system(size: 34, weight: .light)).foregroundStyle(GB.text3) } else { BrandMark().frame(width: 120) }
            Text(title).font(.display(22)).multilineTextAlignment(.center).foregroundStyle(GB.text)
            Text(text).font(.gbCallout).foregroundStyle(GB.text2).multilineTextAlignment(.center)
            action().padding(.top, 6)
        }
        .padding(.horizontal, 24).padding(.vertical, 32).frame(maxWidth: .infinity)
    }
}

extension EmptyState where Action == EmptyView {
    init(title: String, text: String, symbol: String? = nil) { self.init(title: title, text: text, symbol: symbol) { EmptyView() } }
}

/// "Offline copy from 2 h ago." and the like.
struct Notice: View {
    let text: String
    var symbol: String? = nil
    var tone: DueStatus? = nil
    var body: some View {
        let fg = tone.map { GB.status($0).text } ?? GB.text2
        HStack(alignment: .top, spacing: 9) {
            if let symbol { Image(systemName: symbol).foregroundStyle(fg) }
            Text(text).font(.gbFootnote).foregroundStyle(fg).frame(maxWidth: .infinity, alignment: .leading)
        }
        .padding(.horizontal, 12).padding(.vertical, 9)
        .background(tone.map { GB.status($0).soft } ?? GB.sunken, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
    }
}

struct IconChip: View {
    let symbol: String
    var size: CGFloat = 32
    var body: some View {
        Image(systemName: symbol).font(.system(size: size * 0.45)).foregroundStyle(GB.text2)
            .frame(width: size, height: size).background(GB.sunken, in: RoundedRectangle(cornerRadius: 9, style: .continuous))
    }
}

extension Date {
    /// "2 h ago", "just now".
    var ago: String {
        let s = -timeIntervalSinceNow
        if s < 60 { return "just now" }
        if s < 3600 { return "\(Int(s / 60)) min ago" }
        if s < 86_400 { return "\(Int(s / 3600)) h ago" }
        return "\(Int(s / 86_400)) d ago"
    }
}

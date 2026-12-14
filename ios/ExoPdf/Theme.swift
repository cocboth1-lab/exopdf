import SwiftUI
import UIKit

/// ExoPdf colour tokens, the same values as the Android and Windows apps.
/// Each one switches between the Light and Night palettes with the system appearance.
enum Exo {
    static let porcelain = Color(light: 0xEEF1F6, dark: 0x151925)
    static let paper = Color(light: 0xFFFFFF, dark: 0x1F2537)
    static let ink = Color(light: 0x1B2236, dark: 0xE6E9F2)
    static let ink2 = Color(light: 0x4A536B, dark: 0xB3BAD0)
    static let mist = Color(light: 0x8A93AB, dark: 0x8790AB)
    static let line = Color(light: 0xDCE1EA, dark: 0x2D3550)
    static let cobalt = Color(light: 0x3346F0, dark: 0x4F5EFF)
    static let cobaltSoft = Color(light: 0xE3E7FF, dark: 0x283066)
    static let bench = Color(light: 0xE2E6EE, dark: 0x262C3F)
    /// Floating pills: always dark so they stand out against the page.
    static let chrome = Color(UIColor(hex: 0x1B2236))
    static let signal = Color(UIColor(hex: 0xE5484D))

    static let benchUI = UIColor(light: 0xE2E6EE, dark: 0x262C3F)
}

extension UIColor {
    convenience init(hex: UInt32, alpha: CGFloat = 1) {
        self.init(red: CGFloat((hex >> 16) & 0xFF) / 255,
                  green: CGFloat((hex >> 8) & 0xFF) / 255,
                  blue: CGFloat(hex & 0xFF) / 255,
                  alpha: alpha)
    }

    convenience init(light: UInt32, dark: UInt32) {
        self.init { traits in
            UIColor(hex: traits.userInterfaceStyle == .dark ? dark : light)
        }
    }
}

extension Color {
    init(light: UInt32, dark: UInt32) {
        self.init(uiColor: UIColor(light: light, dark: dark))
    }
}

/// Schibsted Grotesk is a variable font: the weight is set on its wght axis.
/// Sizes follow Dynamic Type through the given text style.
enum ExoFont {
    private static let wghtAxis = 0x7767_6874 // 'wght'

    static func ui(_ size: CGFloat, weight: CGFloat, style: UIFont.TextStyle = .body) -> UIFont {
        let base = UIFontDescriptor(fontAttributes: [.name: "SchibstedGrotesk-Regular"])
        let variation = UIFontDescriptor.AttributeName(rawValue: kCTFontVariationAttribute as String)
        let descriptor = base.addingAttributes([variation: [wghtAxis: weight]])
        let font = UIFont(descriptor: descriptor, size: size)
        return UIFontMetrics(forTextStyle: style).scaledFont(for: font)
    }

    static func font(_ size: CGFloat, _ weight: CGFloat, style: UIFont.TextStyle = .body) -> Font {
        Font(ui(size, weight: weight, style: style) as CTFont)
    }
}

/// The type scale, matched to the Android app and sized up slightly for iOS.
enum ExoType {
    static let brand = ExoFont.font(24, 800, style: .title2)
    static let title = ExoFont.font(18, 700, style: .headline)
    static let section = ExoFont.font(15, 700, style: .subheadline)
    static let body = ExoFont.font(16, 400)
    static let bodyStrong = ExoFont.font(15.5, 600)
    static let small = ExoFont.font(13, 500, style: .footnote)
    static let label = ExoFont.font(12, 600, style: .caption1)
}

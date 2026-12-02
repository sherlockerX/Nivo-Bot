import SwiftUI

/// 原生矢量裁切形状，未知旧值回退为圆角方形，不使用远程图片资源。
struct NivoMosaicTileShape: Shape {
    var kind: String

    func path(in rect: CGRect) -> Path {
        switch kind {
        case "cloud": return NivoMosaicCloudShape().path(in: rect)
        case "square": return Path(rect)
        case "circle": return Path(ellipseIn: rect)
        case "hexagon": return polygon(sides: 6, in: rect)
        case "triangle": return polygon(sides: 3, in: rect)
        case "heart": return heart(in: rect)
        case "blob1", "blob2", "blob3": return blob(in: rect)
        default: return Path(roundedRect: rect, cornerRadius: min(rect.width, rect.height) * 0.25)
        }
    }

    private func polygon(sides: Int, in rect: CGRect) -> Path {
        Path { path in
            for index in 0..<sides {
                let angle = -Double.pi / 2 + Double(index) * 2 * .pi / Double(sides)
                let point = CGPoint(x: rect.midX + cos(angle) * rect.width / 2, y: rect.midY + sin(angle) * rect.height / 2)
                if index == 0 { path.move(to: point) } else { path.addLine(to: point) }
            }
            path.closeSubpath()
        }
    }

    private func heart(in rect: CGRect) -> Path {
        func point(_ x: Double, _ y: Double) -> CGPoint { CGPoint(x: rect.minX + x * rect.width, y: rect.minY + y * rect.height) }
        return Path { path in
            path.move(to: point(0.5, 0.94))
            path.addCurve(to: point(0.06, 0.3), control1: point(0.22, 0.73), control2: point(-0.04, 0.52))
            path.addCurve(to: point(0.5, 0.2), control1: point(0.15, 0.02), control2: point(0.4, 0.03))
            path.addCurve(to: point(0.94, 0.3), control1: point(0.6, 0.03), control2: point(0.85, 0.02))
            path.addCurve(to: point(0.5, 0.94), control1: point(1.04, 0.52), control2: point(0.78, 0.73))
            path.closeSubpath()
        }
    }

    private func blob(in rect: CGRect) -> Path {
        let phase = kind == "blob2" ? 0.8 : kind == "blob3" ? 1.6 : 0.0
        return Path { path in
            for index in 0..<72 {
                let angle = Double(index) * .pi / 36
                let radius = 0.43 + sin(3 * angle + phase) * 0.045 + cos(2 * angle - phase) * 0.025
                let point = CGPoint(x: rect.midX + cos(angle) * rect.width * radius, y: rect.midY + sin(angle) * rect.height * radius)
                if index == 0 { path.move(to: point) } else { path.addLine(to: point) }
            }
            path.closeSubpath()
        }
    }
}

/// 与Android相同的十瓣云形；按短边等比缩放，照片、空位和编辑预览共用轮廓。
struct NivoMosaicCloudShape: Shape {
    private struct Puff: Sendable {
        let center: CGPoint
        let radius: CGFloat
        let start: Double
        let sweep: Double
    }

    private static let puffs: [Puff] = {
        let halfAngle = Double.pi / 10
        let chord = sin(halfAngle)
        let lift = 0.15 * chord
        let radius = sqrt(chord * chord + lift * lift)
        let reach = cos(halfAngle) + lift
        return (0..<10).map { index in
            let from = -Double.pi / 2 + 2 * halfAngle * Double(index)
            let to = from + 2 * halfAngle
            let centerX = reach * cos(from + halfAngle)
            let centerY = reach * sin(from + halfAngle)
            let start = atan2(sin(from) - centerY, cos(from) - centerX)
            let end = atan2(sin(to) - centerY, cos(to) - centerX)
            let sweep = (end - start + 2 * Double.pi).truncatingRemainder(dividingBy: 2 * Double.pi)
            return Puff(center: CGPoint(x: CGFloat(centerX), y: CGFloat(centerY)), radius: CGFloat(radius),
                        start: start, sweep: sweep)
        }
    }()

    /// 连续圆弧避免用折线模拟云边，尺寸改变时仍保持圆润。
    func path(in rect: CGRect) -> Path {
        let puff = Self.puffs[0]
        let reach = hypot(puff.center.x, puff.center.y) + puff.radius
        let core = min(rect.width, rect.height) / (2 * reach)
        return Path { path in
            path.move(to: CGPoint(x: rect.midX, y: rect.midY - core))
            for puff in Self.puffs {
                path.addArc(center: CGPoint(x: rect.midX + puff.center.x * core,
                                            y: rect.midY + puff.center.y * core),
                            radius: puff.radius * core, startAngle: .radians(puff.start),
                            endAngle: .radians(puff.start + puff.sweep), clockwise: false)
            }
            path.closeSubpath()
        }
    }
}

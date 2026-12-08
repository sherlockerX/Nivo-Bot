import Foundation
#if canImport(CoreGraphics)
import CoreGraphics
#endif

/// 与安卓MosaicForm相同的八种日布局，日期轮换和历史图案保持稳定。
enum NivoMosaicForm: String, CaseIterable, Codable, Sendable {
    case heart, diamond, flower, triangle, ring, star, jigsaw, cross

    /// 使用相同SplitMix64洗牌；负epoch day采用向下整除，不受平台余数规则影响。
    static func auto(day: Int64) -> NivoMosaicForm {
        let size: Int64 = 8
        let block = day >= 0 ? day / size : (day + 1) / size - 1
        let position = Int((day % size + size) % size)
        var order = blockOrder(block)
        if order[0] == blockOrder(block - 1).last { order.swapAt(0, 1) }
        return allCases[order[position]]
    }

    /// 少量记录采用紧凑布局，满后切换较大布局；更多记录仍可从下方列表打开。
    func slots(count: Int) -> [CGPoint] {
        let small = smallSlots
        return count <= small.count ? small : largeSlots
    }

    private var smallSlots: [CGPoint] {
        switch self {
        case .heart: return Self.rows([[-1, 1], [-1.5, -0.5, 0.5, 1.5], [-1, 0, 1], [-0.5, 0.5], [0]])
        case .diamond: return Self.rows([[0], [-0.5, 0.5], [-1, 0, 1], [-0.5, 0.5], [0]])
        case .flower: return [CGPoint.zero] + Self.ring(6, radius: 1.25)
        case .triangle: return Self.rows([[0], [-0.5, 0.5], [-1, 0, 1], [-1.5, -0.5, 0.5, 1.5]])
        case .ring: return Self.ring(8, radius: 1.41)
        case .star: return [CGPoint.zero] + Self.ring(5, radius: 1) + Self.ring(5, radius: 2)
        case .jigsaw: return Self.points([(0, -2), (-1, -1), (0, -1), (1, -1), (-1, 0), (0, 0), (1, 0), (2, 0), (-1, 1), (0, 1), (1, 1)])
        case .cross: return Self.points([(0, -2), (0, -1), (-2, 0), (-1, 0), (0, 0), (1, 0), (2, 0), (0, 1), (0, 2)])
        }
    }

    private var largeSlots: [CGPoint] {
        switch self {
        case .heart: return Self.rows([[-2, -1, 1, 2], [-2.5, -1.5, -0.5, 0.5, 1.5, 2.5], [-2, -1, 0, 1, 2], [-1.5, -0.5, 0.5, 1.5], [-1, 0, 1], [-0.5, 0.5], [0]])
        case .diamond: return Self.rows([[0], [-0.5, 0.5], [-1, 0, 1], [-1.5, -0.5, 0.5, 1.5], [-1, 0, 1], [-0.5, 0.5], [0]])
        case .flower: return [CGPoint.zero] + Self.ring(6, radius: 1.1) + Self.ring(12, radius: 2.2)
        case .triangle: return Self.rows([[0], [-0.5, 0.5], [-1, 0, 1], [-1.5, -0.5, 0.5, 1.5], [-2, -1, 0, 1, 2], [-2.5, -1.5, -0.5, 0.5, 1.5, 2.5]])
        case .ring: return Self.ring(16, radius: 2.77)
        case .star:
            // 明确坐标类型并分步合并，避免数组字面量落入Foundation的IndexPath加法重载。
            var slots = [CGPoint.zero]
            slots.append(contentsOf: Self.ring(5, radius: 1))
            slots.append(contentsOf: Self.ring(5, radius: 1.6, offset: 36))
            slots.append(contentsOf: Self.ring(5, radius: 2))
            slots.append(contentsOf: Self.ring(5, radius: 3))
            return slots
        case .jigsaw: return Self.points([(0, -2.5), (-1.5, -1.5), (-0.5, -1.5), (0.5, -1.5), (1.5, -1.5), (-1.5, -0.5), (-0.5, -0.5), (0.5, -0.5), (1.5, -0.5), (2.5, 0), (-1.5, 0.5), (-0.5, 0.5), (0.5, 0.5), (1.5, 0.5), (-1.5, 1.5), (-0.5, 1.5), (0.5, 1.5), (1.5, 1.5)])
        case .cross: return Self.points([(0, -4), (0, -3), (0, -2), (0, -1), (-4, 0), (-3, 0), (-2, 0), (-1, 0), (0, 0), (1, 0), (2, 0), (3, 0), (4, 0), (0, 1), (0, 2), (0, 3), (0, 4)])
        }
    }

    private static func rows(_ rows: [[Double]]) -> [CGPoint] {
        rows.enumerated().flatMap { row, values in values.map { CGPoint(x: $0, y: Double(row) * 0.866) } }
    }

    private static func points(_ values: [(Double, Double)]) -> [CGPoint] { values.map { CGPoint(x: $0.0, y: $0.1) } }

    private static func ring(_ count: Int, radius: Double, offset: Double = 0) -> [CGPoint] {
        let start: Double = -Double.pi / 2 + offset * Double.pi / 180
        let step: Double = 2 * Double.pi / Double(count)
        return (0..<count).map { index in
            let angle = start + step * Double(index)
            return CGPoint(x: CGFloat(radius * cos(angle)), y: CGFloat(radius * sin(angle)))
        }
    }

    private static func blockOrder(_ block: Int64) -> [Int] {
        var order = Array(0..<8)
        var state = UInt64(bitPattern: block)
        for index in stride(from: 7, through: 1, by: -1) {
            state &+= 0x9E3779B97F4A7C15
            var value = state
            value = (value ^ (value >> 30)) &* 0xBF58476D1CE4E5B9
            value = (value ^ (value >> 27)) &* 0x94D049BB133111EB
            value ^= value >> 31
            let position = Int((value >> 1) % UInt64(index + 1))
            order.swapAt(index, position)
        }
        return order
    }
}

/// 画布布局只依赖容器大小，命中区域不越界，也不侵入相邻碎片。
struct NivoMosaicCanvasLayout {
    let centers: [CGPoint]
    let tileSide: CGFloat
    let containedTileSide: CGFloat
    let targetSide: CGFloat
    var supportsDirectInteraction: Bool { targetSide >= 44 }

    /// 小屏或密集图案改走选择菜单；不能用重叠的44点按钮假装扩大点击范围。
    init(form: NivoMosaicForm, count: Int, size: CGSize) {
        let slots = form.slots(count: count)
        let minX = slots.map(\.x).min() ?? 0
        let maxX = slots.map(\.x).max() ?? 0
        let minY = slots.map(\.y).min() ?? 0
        let maxY = slots.map(\.y).max() ?? 0
        let width = max(0, size.width)
        let height = max(0, size.height)
        let unit = min(70, min(max(0, width - 12) / (maxX - minX + 1),
                              max(0, height - 12) / (maxY - minY + 1)))
        let separation = Self.minimumSeparation(slots) * unit
        let availableSide = max(0, min(unit, separation - 2))
        // 云朵接近圆形，保留完整直径；旧方形单元收在互不重叠的方框内。
        tileSide = unit * 0.94
        containedTileSide = max(0, min(tileSide, 2 * availableSide - tileSide))
        targetSide = min(max(44, tileSide), availableSide)
        centers = slots.map {
            CGPoint(x: width / 2 + ($0.x - (minX + maxX) / 2) * unit,
                    y: height / 2 + ($0.y - (minY + maxY) / 2) * unit)
        }
    }

    /// 以两点的最大轴向距离限制正方形命中区，斜排单元也不会重叠。
    private static func minimumSeparation(_ slots: [CGPoint]) -> CGFloat {
        var minimum = CGFloat.greatestFiniteMagnitude
        for (index, first) in slots.enumerated() {
            for second in slots.dropFirst(index + 1) {
                minimum = min(minimum, max(abs(first.x - second.x), abs(first.y - second.y)))
            }
        }
        return minimum
    }
}


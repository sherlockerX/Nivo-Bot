import Foundation
#if canImport(CoreGraphics)
import CoreGraphics
#endif
import XCTest
@testable import Minis

/// 验证真实画布布局的触控边界；不以这些几何断言代替iPhone界面验收。
final class NivoMosaicCanvasLayoutTests: XCTestCase {
    /// 八种图案在小屏、横屏和iPad宽度下，大小布局都不产生越界或相邻按钮重叠。
    func testTargetsStayInsideCanvasAndDoNotOverlap() {
        let sizes = [240.0, 288, 343, 398, 700].flatMap { width in
            [280.0, 300, 360].map { CGSize(width: width, height: $0) }
        }
        for size in sizes {
            for form in NivoMosaicForm.allCases {
                for count in [0, 7, 12, 26, 100] {
                    assertTargets(form: form, count: count, size: size)
                }
            }
        }
    }

    /// 普通手机空心形可以直接点选，密集十字图交由菜单，不能硬塞重叠的44点按钮。
    func testCompactLayoutUsesSelectionFallback() {
        let size = CGSize(width: 288, height: 300)
        let empty = NivoMosaicCanvasLayout(form: .heart, count: 0, size: size)
        let dense = NivoMosaicCanvasLayout(form: .cross, count: 17, size: size)
        XCTAssertTrue(empty.supportsDirectInteraction)
        XCTAssertGreaterThanOrEqual(empty.targetSide, 44)
        XCTAssertFalse(dense.supportsDirectInteraction)
        XCTAssertLessThan(dense.targetSide, 44)
    }

    /// 暂时为零的容器尺寸不能产生无穷坐标或负的视图大小。
    func testZeroSizeProducesFiniteGeometry() {
        for form in NivoMosaicForm.allCases {
            let layout = NivoMosaicCanvasLayout(form: form, count: 0, size: .zero)
            XCTAssertEqual(layout.tileSide, 0)
            XCTAssertEqual(layout.targetSide, 0)
            XCTAssertTrue(layout.centers.allSatisfy { $0.x.isFinite && $0.y.isFinite })
            XCTAssertFalse(layout.supportsDirectInteraction)
        }
    }

    /// 提取布局计算不能改变历史日期的八日轮换及整日图案。
    func testDateCycleKeepsEveryFormWithoutAdjacentRepeats() {
        for block: Int64 in -20...20 {
            let forms = (0..<8).map { NivoMosaicForm.auto(day: block * 8 + Int64($0)) }
            XCTAssertEqual(Set(forms), Set(NivoMosaicForm.allCases))
            XCTAssertNotEqual(forms.last, NivoMosaicForm.auto(day: (block + 1) * 8))
        }
    }

    private func assertTargets(form: NivoMosaicForm, count: Int, size: CGSize,
                               file: StaticString = #filePath, line: UInt = #line) {
        let layout = NivoMosaicCanvasLayout(form: form, count: count, size: size)
        let half = layout.targetSide / 2
        XCTAssertGreaterThan(layout.tileSide, 0, file: file, line: line)
        XCTAssertLessThanOrEqual(layout.containedTileSide, layout.targetSide, file: file, line: line)
        for (index, center) in layout.centers.enumerated() {
            XCTAssertGreaterThanOrEqual(center.x - half, 0, file: file, line: line)
            XCTAssertGreaterThanOrEqual(center.y - half, 0, file: file, line: line)
            XCTAssertLessThanOrEqual(center.x + half, size.width, file: file, line: line)
            XCTAssertLessThanOrEqual(center.y + half, size.height, file: file, line: line)
            for other in layout.centers.dropFirst(index + 1) {
                XCTAssertGreaterThanOrEqual(max(abs(center.x - other.x), abs(center.y - other.y)),
                                           layout.targetSide + 1.99, file: file, line: line)
                XCTAssertGreaterThan(hypot(center.x - other.x, center.y - other.y),
                                     layout.tileSide, file: file, line: line)
                // 旧方形的最近角点也要留在相邻云朵外，混排时不能遮住照片。
                let gapX = max(0, abs(center.x - other.x) - layout.containedTileSide / 2)
                let gapY = max(0, abs(center.y - other.y) - layout.containedTileSide / 2)
                XCTAssertGreaterThan(hypot(gapX, gapY), layout.tileSide / 2, file: file, line: line)
            }
        }
    }
}

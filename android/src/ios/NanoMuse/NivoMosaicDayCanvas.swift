import SwiftUI

/// 一天由云形碎片逐渐拼成；保留旧记录自己的形状、裁切和完整列表入口。
struct NivoMosaicDayCanvas: View {
    let day: Int64
    let entries: [NivoMosaicEntry]
    let habits: [NivoMosaicHabit]
    let marks: [NivoMosaicHabitDay]
    let form: String?
    let access: NivoLifeScope
    let onEntry: (NivoMosaicEntry) -> Void
    let onHabit: (NivoMosaicHabit) -> Void
    let onEmpty: () -> Void
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.colorSchemeContrast) private var contrast
    @ScaledMetric(relativeTo: .subheadline) private var menuHeight: CGFloat = 44

    private var isFuture: Bool { day > NivoLifeDay.value() }

    var body: some View {
        let selected = form.flatMap(NivoMosaicForm.init(rawValue:)) ?? NivoMosaicForm.auto(day: day)
        let linkedHabits = Set(entries.compactMap(\.habitID))
        let unfilled = habits.filter { !linkedHabits.contains($0.id) }
        GeometryReader { geometry in
            let layout = NivoMosaicCanvasLayout(form: selected, count: entries.count + unfilled.count,
                                                size: CGSize(width: geometry.size.width, height: 300))
            if layout.supportsDirectInteraction && !dynamicTypeSize.isAccessibilitySize {
                diagram(layout: layout, unfilled: unfilled, interactive: true)
                    .frame(height: 300)
            } else {
                // 图案依旧完整展示；密集单元共用菜单入口，避免小按钮点到相邻照片。
                Menu {
                    selectionActions(unfilled: unfilled)
                } label: {
                    VStack(spacing: 0) {
                        diagram(layout: layout, unfilled: unfilled, interactive: false)
                            .frame(height: 300).accessibilityHidden(true)
                        Label(AppLocalized("Browse fragments"), systemImage: "chevron.down")
                            .font(.subheadline.weight(.medium))
                            .foregroundStyle(NanoMuseTones.ink)
                            .frame(minHeight: menuHeight)
                    }.frame(maxWidth: .infinity).contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel(AppLocalized("Browse fragments"))
                .disabled(isFuture && entries.isEmpty)
            }
        }
        .frame(height: 300 + menuHeight)
        .padding(.vertical, 6)
    }

    /// 视觉轮廓与按钮命中区分离，云朵凹口周围的空白仍可以点击。
    private func diagram(layout: NivoMosaicCanvasLayout, unfilled: [NivoMosaicHabit], interactive: Bool) -> some View {
        ZStack {
            ForEach(layout.centers.indices, id: \.self) { index in
                let preferredSide = visualSide(index: index, unfilled: unfilled, layout: layout)
                let side = interactive ? min(preferredSide, layout.targetSide) : preferredSide
                Group {
                    if interactive {
                        Button { select(index: index, unfilled: unfilled) } label: {
                            tile(index: index, side: side, unfilled: unfilled)
                                .frame(width: side, height: side)
                                .frame(width: layout.targetSide, height: layout.targetSide)
                                .contentShape(Rectangle())
                        }
                        .buttonStyle(NivoMosaicTileButtonStyle())
                        .disabled(isFuture && index >= entries.count)
                        .accessibilityLabel(tileLabel(index: index, unfilled: unfilled))
                        .accessibilityHidden(index > entries.count + unfilled.count)
                    } else {
                        tile(index: index, side: side, unfilled: unfilled)
                            .frame(width: side, height: side)
                    }
                }.position(layout.centers[index])
            }
        }
    }

    /// 旧方形与云形混排时缩进方形的角，云朵仍保持连贯的整体图案。
    private func visualSide(index: Int, unfilled: [NivoMosaicHabit], layout: NivoMosaicCanvasLayout) -> CGFloat {
        let shape: String
        if index < entries.count { shape = entries[index].shape ?? "rounded" }
        else if index - entries.count < unfilled.count { shape = unfilled[index - entries.count].shape ?? "rounded" }
        else { shape = "cloud" }
        return shape == "cloud" || shape == "circle" ? layout.tileSide : layout.containedTileSide
    }

    @ViewBuilder
    private func tile(index: Int, side: CGFloat, unfilled: [NivoMosaicHabit]) -> some View {
        if index < entries.count {
            entryTile(entries[index], side: side)
        } else if index - entries.count < unfilled.count {
            habitTile(unfilled[index - entries.count], side: side)
        } else {
            emptyTile(isNext: index == entries.count + unfilled.count, side: side)
        }
    }

    private func entryTile(_ entry: NivoMosaicEntry, side: CGFloat) -> some View {
        let shape = NivoMosaicTileShape(kind: entry.shape ?? "rounded")
        return ZStack {
            NanoMuseTones.action.opacity(0.14)
            if let path = entry.mediaPath {
                NivoMosaicPhoto(path: path, crop: entry.crop ?? NivoMosaicCrop(), access: access)
            } else if side >= 52 && !dynamicTypeSize.isAccessibilitySize {
                VStack(spacing: 2) {
                    if let mood = entry.mood { Text(NivoMosaicDisplay.mood(mood)) }
                    Text(entry.text).font(.caption2).lineLimit(2).multilineTextAlignment(.center)
                }.padding(.horizontal, side * 0.16)
            } else {
                Image(systemName: "text.alignleft").font(.system(size: min(18, side * 0.32)))
            }
        }
        .clipShape(shape)
        .overlay(shape.stroke(NanoMuseTones.ink.opacity(contrast == .increased ? 0.45 : 0.10), lineWidth: 1))
    }

    private func habitTile(_ habit: NivoMosaicHabit, side: CGFloat) -> some View {
        let isDone = marks.contains { $0.habitID == habit.id && $0.day == day && $0.status == .done }
        let shape = NivoMosaicTileShape(kind: habit.shape ?? "rounded")
        return ZStack {
            shape.fill(NanoMuseTones.action.opacity(isDone ? 0.20 : 0.06))
            shape.stroke(NanoMuseTones.ink.opacity(contrast == .increased ? 0.6 : 0.32),
                         style: StrokeStyle(lineWidth: 1, lineCap: .round, lineJoin: .round,
                                            dash: isDone ? [] : [3, 4]))
            VStack(spacing: 3) {
                Image(systemName: isDone ? "checkmark" : "repeat").font(.system(size: min(18, side * 0.32)))
                if side >= 52 && !dynamicTypeSize.isAccessibilitySize {
                    Text(habit.title).font(.caption2).lineLimit(1)
                }
            }.padding(.horizontal, side * 0.16)
        }.foregroundStyle(NanoMuseTones.ink).clipShape(shape)
    }

    private func emptyTile(isNext: Bool, side: CGFloat) -> some View {
        let isPrimary = isNext && !isFuture
        let ink = isPrimary ? NanoMuseTones.action : NanoMuseTones.ink
        let opacity = contrast == .increased ? 0.65 : (isFuture ? 0.18 : isPrimary ? 0.55 : 0.25)
        return ZStack {
            NivoMosaicCloudShape().fill(ink.opacity(isPrimary ? 0.09 : 0.025))
            NivoMosaicCloudShape().stroke(ink.opacity(opacity),
                style: StrokeStyle(lineWidth: isPrimary ? 1.5 : 1, lineCap: .round, lineJoin: .round, dash: [3, 4]))
            if isPrimary {
                Image(systemName: "plus").font(.system(size: min(22, side * 0.32), weight: .medium))
                    .foregroundStyle(NanoMuseTones.action)
            }
        }
    }

    /// 菜单也列出图案容量之外的记录，辅助字号下不依赖小图里的文字。
    @ViewBuilder
    private func selectionActions(unfilled: [NivoMosaicHabit]) -> some View {
        Button(action: onEmpty) { Label(AppLocalized("Add a fragment"), systemImage: "plus") }.disabled(isFuture)
        ForEach(entries) { entry in
            Button { onEntry(entry) } label: {
                Label(entryLabel(entry), systemImage: entry.mediaPath == nil ? "text.alignleft" : "photo")
            }
        }
        ForEach(unfilled) { habit in
            Button { onHabit(habit) } label: { Label(habit.title, systemImage: "repeat") }.disabled(isFuture)
        }
    }

    private func select(index: Int, unfilled: [NivoMosaicHabit]) {
        if index < entries.count { onEntry(entries[index]) }
        else if !isFuture && index - entries.count < unfilled.count { onHabit(unfilled[index - entries.count]) }
        else if !isFuture { onEmpty() }
    }

    private func tileLabel(index: Int, unfilled: [NivoMosaicHabit]) -> String {
        if index < entries.count { return entryLabel(entries[index]) }
        if index - entries.count < unfilled.count { return unfilled[index - entries.count].title }
        return AppLocalized("Add a fragment")
    }

    private func entryLabel(_ entry: NivoMosaicEntry) -> String {
        entry.text.isEmpty ? AppLocalized(entry.mediaPath == nil ? "Fragment" : "Attached photo") : String(entry.text.prefix(120))
    }
}

/// 轻量按压反馈不增加持续动画或离屏模糊。
private struct NivoMosaicTileButtonStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label.opacity(configuration.isPressed ? 0.60 : 1)
    }
}

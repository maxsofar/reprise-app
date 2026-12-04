import PlayerCore
import SwiftUI

/// Shows or Movies: every poster in a grid.
public struct BrowseView: View {
    public enum Kind: String, Hashable, Sendable { case shows, movies }
    private enum Sort: String, CaseIterable { case added = "Recently Added", title = "Title", year = "Year" }

    @Environment(AppModel.self) private var model
    let kind: Kind
    @State private var sort = Sort.added

    public init(kind: Kind) { self.kind = kind }

    public var body: some View {
        let items = sorted(kind == .shows ? model.shows : model.movies)
        ScrollView {
            VStack(alignment: .leading, spacing: 20) {
                HStack(alignment: .firstTextBaseline) {
                    Text(kind == .shows ? "Shows" : "Movies").font(.largeTitle.weight(.bold))
                    Text("\(items.count)").font(.title2).foregroundStyle(.tertiary)
                    Spacer()
                    Picker("Sort", selection: $sort) {
                        ForEach(Sort.allCases, id: \.self) { Text($0.rawValue) }
                    }
                    .pickerStyle(.menu)
                    .fixedSize()
                }
                if items.isEmpty {
                    ContentUnavailableView(kind == .shows ? "No shows" : "No movies",
                                           systemImage: kind == .shows ? "tv" : "film")
                        .padding(.top, 60)
                } else {
                    LazyVGrid(columns: [GridItem(.adaptive(minimum: 150, maximum: 190), spacing: 22, alignment: .top)],
                              alignment: .leading, spacing: 28) {
                        ForEach(items) { PosterTile(torrent: $0, width: nil) }
                    }
                }
            }
            .padding(.horizontal, Layout.gutter)
            .padding(.vertical, 28)
        }
        .background(Palette.background)
    }

    private func sorted(_ items: [Torrent]) -> [Torrent] {
        switch sort {
        case .added: items
        case .title: items.sorted { $0.info.title.localizedStandardCompare($1.info.title) == .orderedAscending }
        case .year: items.sorted { ($0.info.year ?? 0) > ($1.info.year ?? 0) }
        }
    }
}

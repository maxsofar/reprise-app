import Foundation
import Testing
@testable import PlayerCore

struct FileArtTests {
    @Test func releaseNames() {
        #expect(FileArt.guess("The.White.Lotus.S02.1080p.WEB-DL.DDP5.1") == NameGuess(title: "The White Lotus", year: nil, isSeries: true))
        #expect(FileArt.guess("The.Office.S02E03.720p.mkv", isFile: true) == NameGuess(title: "The Office", year: nil, isSeries: true))
        #expect(FileArt.guess("Dune (2021) 2160p HDR") == NameGuess(title: "Dune", year: 2021, isSeries: false))
        #expect(FileArt.guess("Dune.Part.Two.2024.1080p.BluRay.x264.mkv", isFile: true) == NameGuess(title: "Dune Part Two", year: 2024, isSeries: false))
        #expect(FileArt.guess("1917.2019.BDRip") == NameGuess(title: "1917", year: 2019, isSeries: false))
        #expect(FileArt.guess("Bruce Almighty [Брюс всемогущий] (2003) 1920x1080 BDRip RusEngSubsChpt.mkv", isFile: true) == NameGuess(title: "Bruce Almighty", year: 2003, isSeries: false))
        #expect(FileArt.guess("Dune [2021] 2160p") == NameGuess(title: "Dune", year: 2021, isSeries: false))
        #expect(FileArt.guess("Белый лотос. Сезон 2") == NameGuess(title: "Белый лотос", year: nil, isSeries: true))
        #expect(FileArt.guess("[Group] Fargo") == NameGuess(title: "Fargo", year: nil, isSeries: false, isRelease: false))
        #expect(FileArt.guess("Music")?.isRelease == false)
        #expect(FileArt.guess("Breaking.Bad")?.isRelease == true)
    }

    @Test func namesWithNoTitle() {
        for name in ["Season 2", "Сезон 1", "Movies", "Сериалы", "D", "1080p", "04"] {
            #expect(FileArt.guess(name) == nil, "\(name)")
        }
        #expect(FileArt.guess("Серия 04.avi", isFile: true) == nil)
    }

    @Test func titlesFromFolders() {
        func g(_ path: String, file: Bool = true) -> NameGuess? { FileArt.guess(path: path.components(separatedBy: "/"), isFile: file) }
        #expect(g("TV/The White Lotus/Season 2/Серия 04.avi")?.title == "The White Lotus")
        #expect(g("TV/The White Lotus/Season 2/Серия 04.avi")?.isSeries == true)
        #expect(g("Fargo/Season 1/05. The Six Ungraspables.mkv")?.title == "Fargo")
        #expect(g("Shows/Lost.S01.720p/Lost.S01E01.mkv")?.title == "Lost")
        #expect(g("Shows/Lost/Season 3", file: false)?.title == "Lost")
        #expect(g("D/Movies", file: false) == nil)
        // A video's folder holds media, plain name or not.
        #expect(g("D/Breaking Bad/Серия 04.avi")?.isRelease == true)
        // Only three folders up: a home folder's name isn't a show's.
        #expect(g("/Users/Max/a/b/c/Серия 04.avi") == nil)
    }

    @Test func episodesFromFolders() {
        #expect(FileArt.episodeNumber(path: "Show/Season 2/Серия 04.avi") == .init(season: 2, episode: 4))
        #expect(FileArt.episodeNumber(path: "Show/Show.S01E03.mkv") == .init(season: 1, episode: 3))
        #expect(FileArt.episodeNumber(path: "Show/Extras/Making of.mkv") == nil)
    }

    @Test func foldersThatHoldMedia() {
        #expect(FileArt.holdsMedia(folders: [], hasVideos: true))
        #expect(FileArt.holdsMedia(folders: ["Season 1"], hasVideos: false))
        #expect(!FileArt.holdsMedia(folders: ["Albums"], hasVideos: false))
    }

    @Test func picksTheCloseOne() {
        func t(_ id: Int, _ name: String, _ series: Bool, _ year: Int?, _ original: String? = nil) -> TMDBTitle {
            TMDBTitle(id: id, title: name, originalTitle: original, isSeries: series, year: year)
        }
        let results = [t(1, "Дюна", false, 1984, "Dune"), t(2, "Дюна", false, 2021, "Dune"), t(3, "Дюна", true, 2000, "Dune")]
        #expect(FileArt.pick(NameGuess(title: "Dune", year: 2021, isSeries: false), from: results)?.id == 2)
        #expect(FileArt.pick(NameGuess(title: "Dune", year: nil, isSeries: false), from: results)?.id == 1)
        #expect(FileArt.pick(NameGuess(title: "Dune", year: nil, isSeries: true), from: results)?.id == 3)
        #expect(FileArt.pick(NameGuess(title: "Holiday Photos", year: nil, isSeries: false), from: [t(4, "The Holiday", false, 2006)]) == nil)
        #expect(FileArt.pick(NameGuess(title: "Dune Part Two", year: 2024, isSeries: false),
                             from: [t(5, "Дюна: Часть вторая", false, 2024, "Dune: Part Two")])?.id == 5)
    }

    @Test func parsesSearch() throws {
        let json = #"{"results":[{"media_type":"tv","id":7,"name":"Белый лотос","original_name":"The White Lotus","first_air_date":"2021-07-11","backdrop_path":"/b.jpg"},{"media_type":"person","id":8,"name":"X"},{"media_type":"movie","id":9,"title":"No Picture"}]}"#
        let titles = TMDBClient.parseSearch(Data(json.utf8))
        #expect(titles.map(\.id) == [7])
        #expect(titles.first?.year == 2021)
        #expect(titles.first?.backdropURL?.absoluteString == "https://image.tmdb.org/t/p/w780/b.jpg")
    }
}

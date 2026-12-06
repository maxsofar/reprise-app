import Foundation
import Testing
@testable import PlayerCore

struct TitleInfoLocalizedTests {
    @Test func lampaRecordKeepsItsTMDBId() {
        let data = #"{"movie":{"id":111,"name":"Белый лотос","original_name":"The White Lotus","first_air_date":"2021-07-11"}}"#
        let info = TitleInfo.parse(torrentTitle: "x", poster: nil, data: data)
        #expect(info.tmdbId == 111)
        #expect(info.isSeries)
    }

    @Test func otherSourcesGetNoTMDBId() {
        let data = #"{"movie":{"id":5,"source":"cub","title":"Фильм"}}"#
        #expect(TitleInfo.parse(torrentTitle: "x", poster: nil, data: data).tmdbId == nil)
    }

    @Test func localizedTextReplacesTheStoredOneAndKeepsWhatTMDBLacks() throws {
        let stored = TitleInfo(title: "Белый лотос", originalTitle: "The White Lotus", year: 2021, overview: "Описание",
                               posterURL: URL(string: "https://x/ru.jpg"), isSeries: true, tmdbId: 111)
        let answer = #"{"name":"The White Lotus","original_name":"The White Lotus","overview":"","poster_path":"/en.jpg"}"#
        let l = try #require(LocalizedTitle.parse(Data(answer.utf8), isSeries: true))
        let out = stored.localized(l)
        #expect(out.title == "The White Lotus")
        #expect(out.originalTitle == "The White Lotus")  // TMDB's own original title stays
        #expect(out.overview == "Описание")  // TMDB has none in that language: the stored text stays
        #expect(out.posterURL?.absoluteString == "https://image.tmdb.org/t/p/w342/en.jpg")
        #expect(out.tmdbId == 111)
    }

    @Test func contentLanguageSettings() {
        #expect(ContentLanguage.tmdb(for: "library") == ContentLanguage.tmdb(for: nil))
        #expect(ContentLanguage.tmdb(for: "de") == "de")
        #expect(ContentLanguage.tmdb(for: nil) != nil)
    }
}

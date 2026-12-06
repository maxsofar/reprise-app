import SwiftUI
#if canImport(AppKit)
import AppKit
#elseif canImport(UIKit)
import UIKit
#endif

/// The credit The Movie Database asks for wherever its data is used: its logo and this wording.
/// The logo is TMDB's own artwork (themoviedb.org/about/logos-attribution), embedded so no resource bundle is needed.
public struct TMDBCredit: View {
    public init() {}

    public var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            if let logo {
                Image(decorative: logo, scale: 4).resizable().scaledToFit().frame(width: 120)
            }
            Text("This product uses the TMDB API but is not endorsed or certified by TMDB.")
                .foregroundStyle(.secondary)
            Link("themoviedb.org", destination: URL(string: "https://www.themoviedb.org")!)
        }
        .padding(.vertical, 4)
    }

    private var logo: CGImage? {
        guard let data = Data(base64Encoded: Self.logoPNG), let provider = CGDataProvider(data: data as CFData) else { return nil }
        return CGImage(pngDataProviderSource: provider, decode: nil, shouldInterpolate: true, intent: .defaultIntent)
    }

    private static let logoPNG =
        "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" +
        "UT5VbICbnYH0jAGApMnQd4WQnEpjCYtWVwAu3l4pCxWT3+YCAdDlboSTs0Ev7F7hMwInZ0ObRWMIAMv8LVjgaQjF5NTzPMtemhut" +
        "aCb/zDMGjNrq9Nz9/PDu4FEt1vfVerxpKHyT3QVF04pOtvP3TCgF7CyLTrcHZtzkJYn3gGcY2BkGKs01mMVkp7oGpThAhoCAmTK2" +
        "DpaFl7ehyW4HAV6ZFKVHDvI3MCv9AdHNc/cvdnuD/7V5gypTDaNiCud0daPLVcaxrhpTs8MOjQKSpkFUtYKVkrFRJQbvCvNhCAFH" +
        "CGwMAy/PoclmAyH413BSfOhQv5dZHfBKHo59YJXPM3bNxl1qSlVxcksjLl04V70E5mhNYCZAyCvBKLZEBVWh9I3vvN37Br3kfff8" +
        "eWiSc7PMx7bHkm37EqJjmdf5xYSiNscUDbJGoepOJvM6GS3SxnV4KkRV5+1pmlr9EYN8zZZf5DedyVs/famy9fVlauydarv6ToPC" +
        "sSV/ApB5xhDAwTBo4BnEFO3pgZT69NENdu7ogC3mYsj9xzTa4+TQh6VnnjsDwykVn13gQY+bRzXo/wMEgqWbKYqbUAAAAABJRU5E" +
        "rkJggg=="
}

/// The notice FFmpeg's licence (LGPL) asks of apps that include it.
public struct FFmpegCredit: View {
    public init() {}

    public var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("This app uses libraries from FFmpeg, licensed under the LGPL 2.1 or later.")
                .foregroundStyle(.secondary)
            Link("Source and build options", destination: URL(string: "https://github.com/maxsofar/reprise-app/blob/main/THIRD-PARTY-NOTICES.md")!)
        }
        .padding(.vertical, 4)
    }
}

import AVFoundation
import RemuxEngine
import SwiftUI

/// Draws the current picture subtitle (PGS, VobSub) where the disc put it, over the video.
/// The canvas is as wide as the video and centered on it, so text meant for the black bars of a
/// cropped film still lands there.
public struct BitmapSubtitleOverlay: View {
    let controller: PlayerController

    public init(controller: PlayerController) { self.controller = controller }

    public var body: some View {
        GeometryReader { geo in
            if let event = controller.subtitlePicture {
                let size = controller.videoSize.width > 0 ? controller.videoSize : event.canvas
                let video = AVMakeRect(aspectRatio: size, insideRect: CGRect(origin: .zero, size: geo.size))
                let scale = video.width / event.canvas.width
                let top = video.midY - event.canvas.height * scale / 2
                ForEach(event.pictures.indices, id: \.self) { i in
                    let picture = event.pictures[i]
                    Image(decorative: picture.image, scale: 1)
                        .resizable()
                        .frame(width: picture.frame.width * scale, height: picture.frame.height * scale)
                        .position(x: video.minX + picture.frame.midX * scale, y: top + picture.frame.midY * scale)
                }
            }
        }
        .allowsHitTesting(false)
    }
}

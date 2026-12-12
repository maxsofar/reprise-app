import CFFmpeg
import CoreGraphics
import Foundation

/// What a picture subtitle track (PGS, VobSub) shows from `time` until the next event.
public struct BitmapSubtitleEvent: @unchecked Sendable {
    public struct Picture {
        public let image: CGImage
        /// Where it goes, in the subtitle canvas's pixels, origin top left.
        public let frame: CGRect
    }

    public let time: Double
    /// Empty: whatever was showing is taken down.
    public let pictures: [Picture]
    /// The canvas the frames refer to, usually 1920×1080 whatever the video's own size.
    public let canvas: CGSize
}

/// Decodes one picture subtitle track's packets, in order. Not thread-safe.
final class BitmapSubtitleDecoder {
    private var context: UnsafeMutablePointer<AVCodecContext>?
    private let secondsPerTick: Double

    init?(stream: UnsafeMutablePointer<AVStream>) {
        let par = stream.pointee.codecpar!
        guard let codec = avcodec_find_decoder(par.pointee.codec_id), let ctx = avcodec_alloc_context3(codec) else { return nil }
        context = ctx
        secondsPerTick = Double(stream.pointee.time_base.num) / Double(stream.pointee.time_base.den)
        guard avcodec_parameters_to_context(ctx, par) >= 0, avcodec_open2(ctx, codec, nil) >= 0 else { return nil }
    }

    deinit { avcodec_free_context(&context) }

    func decode(_ packet: DemuxedPacket) -> BitmapSubtitleEvent? {
        guard let context, !packet.data.isEmpty, let pkt = av_packet_alloc() else { return nil }
        defer { var p: UnsafeMutablePointer<AVPacket>? = pkt; av_packet_free(&p) }
        guard av_new_packet(pkt, Int32(packet.data.count)) >= 0 else { return nil }
        packet.data.withUnsafeBytes { raw in
            _ = memcpy(pkt.pointee.data, raw.baseAddress!, raw.count)
        }
        pkt.pointee.pts = packet.pts

        var subtitle = AVSubtitle()
        var got: Int32 = 0
        guard avcodec_decode_subtitle2(context, &subtitle, &got, pkt) >= 0, got != 0 else { return nil }
        defer { avsubtitle_free(&subtitle) }

        var pictures: [BitmapSubtitleEvent.Picture] = []
        for i in 0..<Int(subtitle.num_rects) {
            guard let rect = subtitle.rects?[i]?.pointee, let image = Self.image(rect) else { continue }
            pictures.append(.init(image: image, frame: CGRect(x: Int(rect.x), y: Int(rect.y), width: Int(rect.w), height: Int(rect.h))))
        }
        let width = context.pointee.width > 0 ? context.pointee.width : 1920
        let height = context.pointee.height > 0 ? context.pointee.height : 1080
        return BitmapSubtitleEvent(time: Double(packet.pts) * secondsPerTick + Double(subtitle.start_display_time) / 1000,
                                   pictures: pictures, canvas: CGSize(width: Int(width), height: Int(height)))
    }

    /// The decoder gives one byte per pixel into a palette of 0xAARRGGBB words.
    private static func image(_ rect: AVSubtitleRect) -> CGImage? {
        let width = Int(rect.w), height = Int(rect.h), stride = Int(rect.linesize.0)
        guard width > 0, height > 0, let indices = rect.data.0, let paletteBytes = rect.data.1 else { return nil }
        let palette = UnsafeRawPointer(paletteBytes).bindMemory(to: UInt32.self, capacity: 256)
        var pixels = [UInt32](repeating: 0, count: width * height)
        for y in 0..<height {
            for x in 0..<width {
                let color = palette[Int(indices[y * stride + x])]
                let a = color >> 24
                // CoreGraphics wants the colors already multiplied by their alpha.
                let r = ((color >> 16) & 0xFF) * a / 255
                let g = ((color >> 8) & 0xFF) * a / 255
                let b = (color & 0xFF) * a / 255
                pixels[y * width + x] = a << 24 | r << 16 | g << 8 | b
            }
        }
        let data = pixels.withUnsafeBytes { Data($0) }
        guard let provider = CGDataProvider(data: data as CFData), let space = CGColorSpace(name: CGColorSpace.sRGB) else { return nil }
        return CGImage(width: width, height: height, bitsPerComponent: 8, bitsPerPixel: 32, bytesPerRow: width * 4, space: space,
                       bitmapInfo: CGBitmapInfo(rawValue: CGImageAlphaInfo.premultipliedFirst.rawValue | CGBitmapInfo.byteOrder32Little.rawValue),
                       provider: provider, decode: nil, shouldInterpolate: true, intent: .defaultIntent)
    }
}

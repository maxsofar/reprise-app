// Bridge to FFmpeg's libavformat/libavcodec. Macros that Swift can't import are re-exposed as
// inline functions here.
#pragma once

#include <libavformat/avformat.h>
#include <libavcodec/avcodec.h>
#include <libavutil/avutil.h>
#include <libavutil/dict.h>
#include <libavutil/dovi_meta.h>
#include <libavutil/error.h>
#include <libavutil/mathematics.h>
#include <libavutil/audio_fifo.h>
#include <libavutil/channel_layout.h>
#include <libavutil/samplefmt.h>
#include <libswresample/swresample.h>
#include <string.h>

static inline int64_t cff_nopts(void) { return AV_NOPTS_VALUE; }
static inline int cff_eof(void) { return AVERROR_EOF; }
static inline int cff_eagain(void) { return AVERROR(EAGAIN); }
static inline uint32_t cff_tag(char a, char b, char c, char d) { return MKTAG(a, b, c, d); }
static inline int cff_compliance_unofficial(void) { return FF_COMPLIANCE_UNOFFICIAL; }
static inline int cff_disposition_attached_pic(void) { return AV_DISPOSITION_ATTACHED_PIC; }
static inline int cff_disposition_default(void) { return AV_DISPOSITION_DEFAULT; }
static inline int cff_disposition_forced(void) { return AV_DISPOSITION_FORCED; }
static inline int cff_pkt_flag_key(void) { return AV_PKT_FLAG_KEY; }
static inline int cff_seek_backward(void) { return AVSEEK_FLAG_BACKWARD; }
static inline AVRational cff_time_base_q(void) { return (AVRational){1, AV_TIME_BASE}; }

/// Dolby Vision configuration from a stream's codec parameters, or NULL.
static inline const AVDOVIDecoderConfigurationRecord *cff_dovi_config(const AVCodecParameters *par) {
    const AVPacketSideData *sd = av_packet_side_data_get(par->coded_side_data, par->nb_coded_side_data,
                                                         AV_PKT_DATA_DOVI_CONF);
    return sd ? (const AVDOVIDecoderConfigurationRecord *)sd->data : NULL;
}

/// Drops Dolby Vision configuration (used for profile 7, which Apple can't decode: the HDR10
/// base layer plays instead).
static inline void cff_remove_dovi(AVCodecParameters *par) {
    av_packet_side_data_remove(par->coded_side_data, &par->nb_coded_side_data, AV_PKT_DATA_DOVI_CONF);
}

static inline const char *cff_err2str(int err, char *buf, size_t size) {
    av_strerror(err, buf, size);
    return buf;
}

// MARK: - Audio transcoding (DTS / TrueHD → AC-3)

/// Decodes an audio track Apple can't play and re-encodes it as AC-3 (5.1 at 640 kb/s, or
/// mono/stereo for small tracks), resampling to 48 kHz and downmixing 7.1 as needed.
/// Not thread-safe: use one transcoder per track from one queue.
typedef struct CFFTranscoder {
    AVCodecContext *dec;
    AVCodecContext *enc;
    SwrContext *swr;
    AVAudioFifo *fifo;
    AVFrame *frame;
    AVRational in_tb;
    int in_rate, in_format, in_channels;
    /// Timestamp of the first sample in the FIFO, in the encoder time base (1/48000).
    int64_t next_pts;
    int has_origin;
} CFFTranscoder;

static inline int cff__open_encoder(CFFTranscoder *t, int source_channels) {
    const AVCodec *codec = avcodec_find_encoder(AV_CODEC_ID_AC3);
    if (!codec) return AVERROR_ENCODER_NOT_FOUND;
    AVCodecContext *enc = avcodec_alloc_context3(codec);
    if (!enc) return AVERROR(ENOMEM);
    AVChannelLayout surround = AV_CHANNEL_LAYOUT_5POINT1, stereo = AV_CHANNEL_LAYOUT_STEREO, mono = AV_CHANNEL_LAYOUT_MONO;
    const AVChannelLayout *layout = source_channels > 2 ? &surround : source_channels == 1 ? &mono : &stereo;
    av_channel_layout_copy(&enc->ch_layout, layout);
    enc->sample_rate = 48000;
    enc->sample_fmt = AV_SAMPLE_FMT_FLTP;
    enc->bit_rate = source_channels > 2 ? 640000 : 256000;
    enc->time_base = (AVRational){1, 48000};
    int r = avcodec_open2(enc, codec, NULL);
    if (r < 0) { avcodec_free_context(&enc); return r; }
    t->enc = enc;
    return 0;
}

static inline void cff_transcoder_free(CFFTranscoder *t) {
    if (!t) return;
    avcodec_free_context(&t->dec);
    avcodec_free_context(&t->enc);
    swr_free(&t->swr);
    if (t->fifo) av_audio_fifo_free(t->fifo);
    av_frame_free(&t->frame);
    av_free(t);
}

/// `tb` is the source stream's time base; packet timestamps passed in later use it.
static inline CFFTranscoder *cff_transcoder_open(const AVCodecParameters *par, AVRational tb, int *err) {
    int r = 0;
    CFFTranscoder *t = av_mallocz(sizeof(CFFTranscoder));
    if (!t) { *err = AVERROR(ENOMEM); return NULL; }
    t->in_tb = tb;
    const AVCodec *dc = avcodec_find_decoder(par->codec_id);
    if (!dc) { r = AVERROR_DECODER_NOT_FOUND; goto fail; }
    if (!(t->dec = avcodec_alloc_context3(dc))) { r = AVERROR(ENOMEM); goto fail; }
    if ((r = avcodec_parameters_to_context(t->dec, par)) < 0) goto fail;
    t->dec->pkt_timebase = tb;
    if ((r = avcodec_open2(t->dec, dc, NULL)) < 0) goto fail;
    int channels = par->ch_layout.nb_channels > 0 ? par->ch_layout.nb_channels : 6;
    if ((r = cff__open_encoder(t, channels)) < 0) goto fail;
    t->fifo = av_audio_fifo_alloc(t->enc->sample_fmt, t->enc->ch_layout.nb_channels, 8192);
    t->frame = av_frame_alloc();
    if (!t->fifo || !t->frame) { r = AVERROR(ENOMEM); goto fail; }
    *err = 0;
    return t;
fail:
    *err = r;
    cff_transcoder_free(t);
    return NULL;
}

static inline const AVCodecContext *cff_transcoder_encoder(const CFFTranscoder *t) { return t->enc; }

/// Forgets buffered audio, e.g. after a seek. The next packet starts a new timeline.
static inline int cff_transcoder_reset(CFFTranscoder *t) {
    avcodec_flush_buffers(t->dec);
    int channels = t->enc->ch_layout.nb_channels;
    avcodec_free_context(&t->enc);
    int r = cff__open_encoder(t, channels > 2 ? 6 : channels); // the AC-3 encoder keeps lookahead state
    av_audio_fifo_reset(t->fifo);
    swr_free(&t->swr);
    t->has_origin = 0;
    return r;
}

static inline int cff__push_frame(CFFTranscoder *t, const AVFrame *f) {
    int r;
    if (!t->swr || f->sample_rate != t->in_rate || f->format != t->in_format || f->ch_layout.nb_channels != t->in_channels) {
        swr_free(&t->swr);
        AVChannelLayout in;
        if (f->ch_layout.order == AV_CHANNEL_ORDER_UNSPEC) av_channel_layout_default(&in, f->ch_layout.nb_channels);
        else if ((r = av_channel_layout_copy(&in, &f->ch_layout)) < 0) return r;
        r = swr_alloc_set_opts2(&t->swr, &t->enc->ch_layout, t->enc->sample_fmt, t->enc->sample_rate,
                                &in, f->format, f->sample_rate, 0, NULL);
        av_channel_layout_uninit(&in);
        if (r < 0) return r;
        if ((r = swr_init(t->swr)) < 0) return r;
        t->in_rate = f->sample_rate;
        t->in_format = f->format;
        t->in_channels = f->ch_layout.nb_channels;
    }
    if (!t->has_origin) {
        int64_t pts = f->best_effort_timestamp != AV_NOPTS_VALUE ? f->best_effort_timestamp : f->pts;
        if (pts == AV_NOPTS_VALUE) return 0; // can't place it on the timeline yet
        t->next_pts = av_rescale_q(pts, t->in_tb, t->enc->time_base);
        t->has_origin = 1;
    }
    int capacity = swr_get_out_samples(t->swr, f->nb_samples);
    if (capacity <= 0) return 0;
    uint8_t **buf = NULL;
    if ((r = av_samples_alloc_array_and_samples(&buf, NULL, t->enc->ch_layout.nb_channels, capacity,
                                                t->enc->sample_fmt, 0)) < 0) return r;
    int n = swr_convert(t->swr, buf, capacity, (const uint8_t * const *)f->extended_data, f->nb_samples);
    if (n > 0) r = av_audio_fifo_write(t->fifo, (void **)buf, n);
    av_freep(&buf[0]);
    av_freep(&buf);
    return n < 0 ? n : (r < 0 ? r : 0);
}

/// Decodes one source packet into the FIFO. Damaged packets are skipped, as a player would.
static inline int cff_transcoder_send(CFFTranscoder *t, const uint8_t *data, int size, int64_t pts, int64_t duration) {
    AVPacket *pkt = av_packet_alloc();
    if (!pkt) return AVERROR(ENOMEM);
    int r = av_new_packet(pkt, size);
    if (r < 0) { av_packet_free(&pkt); return r; }
    memcpy(pkt->data, data, size);
    pkt->pts = pts;
    pkt->dts = pts;
    pkt->duration = duration;
    r = avcodec_send_packet(t->dec, pkt);
    av_packet_free(&pkt);
    if (r == AVERROR(ENOMEM)) return r;
    while ((r = avcodec_receive_frame(t->dec, t->frame)) >= 0) {
        int e = cff__push_frame(t, t->frame);
        av_frame_unref(t->frame);
        if (e < 0) return e;
    }
    return r == AVERROR(ENOMEM) ? r : 0;
}

/// Encodes the next AC-3 frame into `out` when enough audio is buffered. Returns 0 with a
/// packet (pts in 1/48000), or AVERROR(EAGAIN) when more input is needed.
static inline int cff_transcoder_receive(CFFTranscoder *t, AVPacket *out) {
    for (;;) {
        int r = avcodec_receive_packet(t->enc, out);
        if (r != AVERROR(EAGAIN)) return r;
        int fs = t->enc->frame_size;
        if (av_audio_fifo_size(t->fifo) < fs) return AVERROR(EAGAIN);
        AVFrame *f = av_frame_alloc();
        if (!f) return AVERROR(ENOMEM);
        f->nb_samples = fs;
        f->format = t->enc->sample_fmt;
        f->sample_rate = t->enc->sample_rate;
        if ((r = av_channel_layout_copy(&f->ch_layout, &t->enc->ch_layout)) < 0 ||
            (r = av_frame_get_buffer(f, 0)) < 0) { av_frame_free(&f); return r; }
        av_audio_fifo_read(t->fifo, (void **)f->extended_data, fs);
        f->pts = t->next_pts;
        t->next_pts += fs;
        r = avcodec_send_frame(t->enc, f);
        av_frame_free(&f);
        if (r < 0) return r;
    }
}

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

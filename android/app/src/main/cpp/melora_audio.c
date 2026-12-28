#define _FILE_OFFSET_BITS 64

#include <errno.h>
#include <fcntl.h>
#include <inttypes.h>
#include <jni.h>
#include <limits.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

#include <libavcodec/avcodec.h>
#include <libavformat/avformat.h>
#include <libavutil/avstring.h>
#include <libavutil/crc.h>
#include <libavutil/dict.h>
#include <libavutil/intreadwrite.h>
#include <libavutil/mathematics.h>
#include <libavutil/mem.h>
#include <libavutil/time.h>
#include <libswresample/swresample.h>

enum {
    INPUT_BUFFER_SIZE = 32 * 1024,
    MAX_PCM_BYTES = 16 * 1024 * 1024,
    OPEN_TIMEOUT_US = 5 * AV_TIME_BASE,
    SEEK_TIMEOUT_US = 3 * AV_TIME_BASE,
    READ_TIMEOUT_US = 5 * AV_TIME_BASE,
    INFO_SIZE = 10,
};

enum MeloraCodec {
    CODEC_APE = 1,
    CODEC_ALAC,
    CODEC_WMA,
    CODEC_DSF,
    CODEC_WMA_LOSSLESS,
    CODEC_DFF,
    CODEC_MP3,
    CODEC_AAC,
    CODEC_OPUS,
};

typedef struct MeloraAudio {
    int fd;
    int64_t start_offset;
    int64_t length;
    int64_t input_pos;
    int64_t deadline;
    AVIOContext *io;
    AVFormatContext *format;
    AVCodecContext *decoder;
    AVStream *stream;
    AVPacket *packet;
    AVFrame *frame;
    SwrContext *resampler;
    int resampler_input_rate;
    enum AVSampleFormat resampler_input_format;
    AVChannelLayout resampler_input_layout;

    enum MeloraCodec codec;
    bool raw_dsd;
    int output_rate;
    int output_channels;
    enum AVSampleFormat output_format;
    int frame_bytes;
    int64_t total_frames;

    uint8_t *pcm;
    unsigned pcm_capacity;
    int pcm_size;
    int pcm_offset;
    int64_t origin_pts;
    int64_t output_cursor;
    int64_t seek_target;
    int64_t ape_packet_end;
    int64_t opus_eos_offset;
    bool drain_sent;
    bool decoder_eof;
    bool eof;
    bool failed;
} MeloraAudio;

static int interrupted(void *context)
{
    const MeloraAudio *audio = context;
    return audio->deadline > 0 && av_gettime_relative() >= audio->deadline;
}

static int read_input(void *context, uint8_t *buffer, int size)
{
    MeloraAudio *audio = context;
    if (size <= 0)
        return AVERROR(EINVAL);
    if (interrupted(audio))
        return AVERROR_EXIT;
    if (audio->input_pos == audio->length)
        return AVERROR_EOF;

    const size_t count = FFMIN(size, audio->length - audio->input_pos);
    ssize_t result;
    do {
        result = pread(audio->fd, buffer, count, audio->start_offset + audio->input_pos);
    } while (result < 0 && errno == EINTR && !interrupted(audio));
    if (result < 0)
        return AVERROR(errno);
    if (result == 0)
        return AVERROR(EIO);
    audio->input_pos += result;
    return (int)result;
}

static int64_t seek_input(void *context, int64_t offset, int whence)
{
    MeloraAudio *audio = context;
    whence &= ~AVSEEK_FORCE;
    if (whence == AVSEEK_SIZE)
        return audio->length;
    if (interrupted(audio))
        return AVERROR_EXIT;

    int64_t base;
    switch (whence) {
    case SEEK_SET: base = 0; break;
    case SEEK_CUR: base = audio->input_pos; break;
    case SEEK_END: base = audio->length; break;
    default: return AVERROR(EINVAL);
    }
    if (offset < -base || offset > audio->length - base)
        return AVERROR(EINVAL);
    audio->input_pos = base + offset;
    return audio->input_pos;
}

static enum MeloraCodec supported_codec(const char *container, enum AVCodecID id, bool cue)
{
    // 仅分轨需要在裁剪之前解开完整的压缩帧，整曲仍由平台解码。
    if (cue && id == AV_CODEC_ID_OPUS && strcmp(container, "ogg") == 0)
        return CODEC_OPUS;
    if (cue && id == AV_CODEC_ID_MP3 && strcmp(container, "mp3") == 0)
        return CODEC_MP3;
    if (cue && id == AV_CODEC_ID_AAC && av_match_name("mov", container))
        return CODEC_AAC;
    if (strcmp(container, "ape") == 0 && id == AV_CODEC_ID_APE)
        return CODEC_APE;
    if (av_match_name("mov", container) && id == AV_CODEC_ID_ALAC)
        return CODEC_ALAC;
    if (strcmp(container, "asf") == 0) {
        switch (id) {
        case AV_CODEC_ID_WMAV1:
        case AV_CODEC_ID_WMAV2:
        case AV_CODEC_ID_WMAPRO:
        case AV_CODEC_ID_WMAVOICE:
            return CODEC_WMA;
        case AV_CODEC_ID_WMALOSSLESS:
            return CODEC_WMA_LOSSLESS;
        default:
            return 0;
        }
    }
    if (strcmp(container, "dsf") == 0 || strcmp(container, "iff") == 0) {
        switch (id) {
        case AV_CODEC_ID_DSD_LSBF:
        case AV_CODEC_ID_DSD_MSBF:
        case AV_CODEC_ID_DSD_LSBF_PLANAR:
        case AV_CODEC_ID_DSD_MSBF_PLANAR:
        case AV_CODEC_ID_DST:
            return strcmp(container, "dsf") == 0 ? CODEC_DSF : CODEC_DFF;
        default:
            return 0;
        }
    }
    return 0;
}

static bool pick_stream(MeloraAudio *audio, bool cue)
{
    const AVFormatContext *format = audio->format;
    const char *container = format->iformat->name;
    const bool mov = av_match_name("mov", container);
    unsigned audio_tracks = 0;
    for (unsigned index = 0; index < format->nb_streams; index++) {
        AVStream *stream = format->streams[index];
        if (mov && stream->codecpar->codec_type == AVMEDIA_TYPE_VIDEO &&
            !(stream->disposition & AV_DISPOSITION_ATTACHED_PIC))
            return false;
        if (stream->codecpar->codec_type != AVMEDIA_TYPE_AUDIO)
            continue;
        audio_tracks++;
        const enum MeloraCodec codec = supported_codec(container, stream->codecpar->codec_id, cue);
        if (codec && (!audio->stream || (stream->disposition & AV_DISPOSITION_DEFAULT))) {
            audio->codec = codec;
            audio->stream = stream;
        }
    }
    if (!audio->stream || ((mov || audio->codec == CODEC_OPUS) && audio_tracks != 1))
        return false;

    for (unsigned index = 0; index < format->nb_streams; index++) {
        AVStream *stream = format->streams[index];
        if (stream != audio->stream)
            stream->discard = AVDISCARD_ALL;
    }
    return true;
}

static AVCodecContext *open_decoder(const AVStream *stream, bool request_dsd)
{
    const AVCodec *codec = avcodec_find_decoder(stream->codecpar->codec_id);
    if (!codec)
        return NULL;
    AVCodecContext *decoder = avcodec_alloc_context3(codec);
    if (!decoder)
        return NULL;
    if (avcodec_parameters_to_context(decoder, stream->codecpar) < 0) {
        avcodec_free_context(&decoder);
        return NULL;
    }
    decoder->pkt_timebase = stream->time_base;
    decoder->thread_count = 1;
    if (request_dsd)
        decoder->request_sample_fmt = AV_SAMPLE_FMT_DSD;
    if (avcodec_open2(decoder, codec, NULL) < 0)
        avcodec_free_context(&decoder);
    return decoder;
}

static bool is_dsd(const MeloraAudio *audio)
{
    return audio->codec == CODEC_DSF || audio->codec == CODEC_DFF;
}

static int source_bit_depth(const MeloraAudio *audio)
{
    if (is_dsd(audio))
        return 1;
    if (audio->codec == CODEC_WMA || audio->codec == CODEC_MP3 || audio->codec == CODEC_AAC || audio->codec == CODEC_OPUS)
        return 0;
    const int raw_depth = audio->decoder->bits_per_raw_sample;
    if (raw_depth > 0 && raw_depth <= 32)
        return raw_depth;
    const int coded_depth = audio->stream->codecpar->bits_per_coded_sample;
    return coded_depth > 0 && coded_depth <= 32 ? coded_depth : 0;
}

static int64_t aac_gapless_frames(const MeloraAudio *audio, int64_t frames)
{
    const AVDictionaryEntry *tag = av_dict_get(audio->format->metadata, "iTunSMPB", NULL, AV_DICT_MATCH_CASE);
    uint64_t reserved, priming, padding, samples;
    int end[4];
    if (!tag || frames <= 0 ||
        sscanf(tag->value, "%16"SCNx64"%n %16"SCNx64"%n %16"SCNx64"%n %16"SCNx64"%n",
               &reserved, &end[0], &priming, &end[1], &padding, &end[2], &samples, &end[3]) != 4)
        return frames;
    for (int i = 0; i < 4; i++) {
        const char next = tag->value[end[i]];
        if ((i < 3 || next) && !av_isspace(next))
            return frames;
    }

    // 无编辑列表时，容器时长仍包含解码器按 iTunSMPB 丢弃的首尾样本。
    // 同时写入两种标记的文件通常已把 duration 缩到有效区间。
    if (!samples || samples >= (uint64_t)frames ||
        priming != (uint64_t)audio->stream->codecpar->initial_padding ||
        priming > (uint64_t)frames - samples || padding != (uint64_t)frames - samples - priming)
        return frames;
    return (int64_t)samples;
}

// 串接的 Ogg 可能复用同一个 AVStream，但末页的采样位置只属于最后一段。
// 只接受首尾同一条逻辑流的分轨。用独立的短读检查末页，不改变解码器的读取位置。
static int64_t opus_frames(MeloraAudio *audio)
{
    enum { HEADER = 27, MAX_PAGE = HEADER + 255 + 255 * 255 };
    const AVStream *stream = audio->stream;
    const int64_t origin = stream->start_time;
    const int skip = stream->codecpar->initial_padding;
    uint8_t first[HEADER];
    if (origin < 0 || skip < 0 || stream->time_base.num != 1 || stream->time_base.den != 48000 ||
        audio->output_rate != 48000 || audio->length < HEADER ||
        pread(audio->fd, first, HEADER, audio->start_offset) != HEADER ||
        memcmp(first, "OggS", 4) || first[4] || first[5] != 2)
        return -1;

    int64_t frames = -1;
    const int size = FFMIN(audio->length, MAX_PAGE);
    uint8_t *tail = av_malloc(size);
    if (!tail)
        return -1;
    const int64_t offset = audio->start_offset + audio->length - size;
    if (pread(audio->fd, tail, size, offset) == size) {
        for (int i = size - HEADER; i >= 0; i--) {
            uint8_t *page = tail + i;
            if (memcmp(page, "OggS", 4) || page[4] || (page[5] & ~1) != 4)
                continue;
            int bytes = HEADER + page[26];
            if (bytes > size - i)
                continue;
            for (int j = 0; j < page[26]; j++)
                bytes += page[HEADER + j];
            if (bytes != size - i)
                continue;
            const uint32_t crc = AV_RB32(page + 22);
            AV_WB32(page + 22, 0);
            const uint32_t actual = av_crc(av_crc_get_table(AV_CRC_32_IEEE), 0, page, bytes);
            AV_WB32(page + 22, crc);
            if (actual != crc)
                continue;
            const uint64_t end = AV_RL64(page + 6);
            if (AV_RL32(page + 14) != AV_RL32(first + 14) || end > INT64_MAX || (int64_t)end <= origin)
                break;
            audio->opus_eos_offset = audio->length - bytes;
            const int64_t span = (int64_t)end - origin;
            if (stream->duration == (int64_t)end || stream->duration == span)
                frames = span - skip;
            break;
        }
    }
    av_free(tail);
    return frames;
}

static int64_t duration_frames(MeloraAudio *audio)
{
    if (audio->codec == CODEC_OPUS)
        return opus_frames(audio);
    const AVRational output_time_base = {1, audio->output_rate};
    /* DSF 采样数只由 data 块承载；块末的对齐填充和后附 ID3 都不能增加时长。 */
    if (audio->codec == CODEC_DSF) {
        uint8_t header[92];
        if (audio->length < (int64_t)sizeof(header) ||
            pread(audio->fd, header, sizeof(header), audio->start_offset) != sizeof(header))
            return -1;
        const uint64_t tag = AV_RL64(header + 20);
        const uint64_t samples = AV_RL64(header + 64) / 8;
        const uint64_t data_size = AV_RL64(header + 84);
        if (data_size < 12 || data_size > (uint64_t)audio->length - 80 ||
            (tag && tag < 80 + data_size) ||
            !samples || samples > (data_size - 12) / audio->decoder->ch_layout.nb_channels)
            return -1;
        return av_rescale_rnd(samples, audio->output_rate, audio->decoder->sample_rate, AV_ROUND_UP);
    }
    int64_t frames = -1;
    if (audio->stream->duration > 0)
        frames = av_rescale_q(audio->stream->duration, audio->stream->time_base, output_time_base);
    if (frames <= 0 && audio->format->duration > 0)
        frames = av_rescale_q(audio->format->duration, AV_TIME_BASE_Q, output_time_base);
    if (audio->codec == CODEC_AAC)
        frames = aac_gapless_frames(audio, frames);
    return frames > 0 ? frames : -1;
}

static int init_resampler(MeloraAudio *audio)
{
    AVFrame *frame = audio->frame;
    if (frame->sample_rate <= 0 || frame->ch_layout.nb_channels <= 0)
        return AVERROR_INVALIDDATA;

    int status = av_channel_layout_copy(&audio->resampler_input_layout, &frame->ch_layout);
    if (status < 0)
        return status;
    audio->resampler_input_rate = frame->sample_rate;
    audio->resampler_input_format = frame->format;
    AVChannelLayout default_layout = {0};
    if (frame->ch_layout.order == AV_CHANNEL_ORDER_UNSPEC)
        av_channel_layout_default(&default_layout, frame->ch_layout.nb_channels);
    const AVChannelLayout *input_layout = default_layout.nb_channels > 0 ? &default_layout : &frame->ch_layout;
    const AVChannelLayout output_layout = audio->output_channels == 1
        ? (AVChannelLayout)AV_CHANNEL_LAYOUT_MONO : (AVChannelLayout)AV_CHANNEL_LAYOUT_STEREO;
    status = swr_alloc_set_opts2(&audio->resampler, &output_layout, audio->output_format,
                                 audio->output_rate, input_layout, frame->format,
                                 frame->sample_rate, 0, NULL);
    av_channel_layout_uninit(&default_layout);
    if (status < 0)
        return status;
    return swr_init(audio->resampler);
}

/* Send the next packet only when receive_frame asks for input. */
static int feed_decoder(MeloraAudio *audio)
{
    while (!interrupted(audio)) {
        const int status = av_read_frame(audio->format, audio->packet);
        if (status == AVERROR_EOF) {
            audio->drain_sent = true;
            return avcodec_send_packet(audio->decoder, NULL);
        }
        if (status < 0)
            return status;
        if (audio->packet->stream_index == audio->stream->index) {
            const int result = avcodec_send_packet(audio->decoder, audio->packet);
            // APE 的包时间戳和时长均使用从零开始的原始采样帧。
            if (result >= 0 && audio->codec == CODEC_APE)
                audio->ape_packet_end = av_sat_add64(audio->packet->pts, audio->packet->duration);
            av_packet_unref(audio->packet);
            return result;
        }
        av_packet_unref(audio->packet);
    }
    return AVERROR_EXIT;
}

static int convert_frame(MeloraAudio *audio, const AVFrame *frame)
{
    if (frame && (frame->sample_rate != audio->resampler_input_rate ||
                  frame->format != audio->resampler_input_format ||
                  av_channel_layout_compare(&frame->ch_layout, &audio->resampler_input_layout) != 0))
        return AVERROR_INVALIDDATA;
    const int input_samples = frame ? frame->nb_samples : 0;
    const int capacity_frames = swr_get_out_samples(audio->resampler, input_samples);
    if (capacity_frames < 0)
        return capacity_frames;
    if (capacity_frames == 0)
        return 0;
    if (capacity_frames > MAX_PCM_BYTES / audio->frame_bytes)
        return AVERROR_INVALIDDATA;

    const size_t capacity_bytes = (size_t)capacity_frames * audio->frame_bytes;
    av_fast_malloc(&audio->pcm, &audio->pcm_capacity, capacity_bytes);
    if (!audio->pcm)
        return AVERROR(ENOMEM);

    const uint8_t *const *input = frame ? (const uint8_t *const *)frame->extended_data : NULL;
    const int frames = swr_convert(audio->resampler, &audio->pcm, capacity_frames, input, input_samples);
    if (frames <= 0)
        return frames;

    /* The cursor follows resampled frames, including output delayed by the filter. */
    const int64_t discard = audio->seek_target > audio->output_cursor
        ? FFMIN(frames, av_sat_sub64(audio->seek_target, audio->output_cursor)) : 0;
    audio->output_cursor = av_sat_add64(audio->output_cursor, frames);
    audio->pcm_size = frames * audio->frame_bytes;
    audio->pcm_offset = (int)discard * audio->frame_bytes;
    return audio->pcm_size - audio->pcm_offset;
}

static int64_t sample_from_pts(const MeloraAudio *audio, int64_t pts)
{
    const AVRational output_time_base = {1, audio->output_rate};
    const int64_t position = av_rescale_q(av_sat_sub64(pts, audio->origin_pts),
                                          audio->stream->time_base, output_time_base);
    const enum AVCodecID id = audio->decoder->codec_id;
    if ((id == AV_CODEC_ID_WMAV1 || id == AV_CODEC_ID_WMAV2 || id == AV_CODEC_ID_WMAVOICE) &&
        position >= 0 && audio->frame->nb_samples > 0 && position < INT64_MAX - audio->frame->nb_samples) {
        // ASF timestamps have millisecond precision, while these WMA blocks have fixed sample counts.
        const int block = audio->frame->nb_samples;
        const int64_t aligned = ((position + block / 2) / block) * block;
        if (llabs(aligned - position) <= audio->output_rate / 500)
            return aligned;
    }
    return position;
}

static int fill_pcm(MeloraAudio *audio)
{
    audio->pcm_size = 0;
    audio->pcm_offset = 0;
    while (!audio->eof && !interrupted(audio)) {
        if (audio->decoder_eof) {
            audio->pcm_size = audio->pcm_offset = 0;
            if (!audio->raw_dsd) {
                const int bytes = audio->resampler ? convert_frame(audio, NULL) : 0;
                if (bytes != 0)
                    return bytes;
                if (audio->pcm_size > 0)
                    continue; /* Resampler output was fully discarded. */
            }
            audio->eof = true;
            break;
        }

        int result = avcodec_receive_frame(audio->decoder, audio->frame);
        if (result == AVERROR_EOF) {
            audio->decoder_eof = true;
            continue;
        }
        if (result == AVERROR(EAGAIN)) {
            if (audio->drain_sent)
                return AVERROR_INVALIDDATA;
            result = feed_decoder(audio);
            if (result < 0)
                return result;
            continue;
        }
        if (result < 0)
            return result;

        if (audio->origin_pts == AV_NOPTS_VALUE) {
            audio->origin_pts = audio->frame->best_effort_timestamp;
            if (audio->origin_pts == AV_NOPTS_VALUE && audio->stream->start_time != AV_NOPTS_VALUE)
                audio->origin_pts = audio->stream->start_time;
        }
        if (audio->output_cursor == AV_NOPTS_VALUE) {
            const int64_t pts = audio->frame->best_effort_timestamp;
            if (pts == AV_NOPTS_VALUE || audio->origin_pts == AV_NOPTS_VALUE) {
                av_frame_unref(audio->frame);
                return AVERROR_INVALIDDATA;
            }
            audio->output_cursor = sample_from_pts(audio, pts);
            if (audio->output_cursor > audio->seek_target) {
                av_frame_unref(audio->frame);
                return AVERROR_INVALIDDATA;
            }
        }
        if (audio->raw_dsd) {
            const AVFrame *frame = audio->frame;
            if (frame->format != AV_SAMPLE_FMT_DSD || frame->ch_layout.nb_channels != 2 || frame->nb_samples <= 0) {
                av_frame_unref(audio->frame);
                return AVERROR_INVALIDDATA;
            }
            if (frame->nb_samples > MAX_PCM_BYTES / audio->frame_bytes) {
                av_frame_unref(audio->frame);
                return AVERROR_INVALIDDATA;
            }
            const size_t total_bytes = (size_t)frame->nb_samples * (size_t)audio->frame_bytes;
            av_fast_malloc(&audio->pcm, &audio->pcm_capacity, total_bytes);
            if (!audio->pcm) {
                av_frame_unref(audio->frame);
                return AVERROR(ENOMEM);
            }
            memcpy(audio->pcm, frame->data[0], total_bytes);
            const int frames = frame->nb_samples;
            const int64_t discard = audio->seek_target > audio->output_cursor
                ? FFMIN(frames, av_sat_sub64(audio->seek_target, audio->output_cursor)) : 0;
            audio->output_cursor = av_sat_add64(audio->output_cursor, frames);
            audio->pcm_size = (int)total_bytes;
            audio->pcm_offset = (int)discard * audio->frame_bytes;
            result = audio->pcm_size - audio->pcm_offset;
        } else {
            if (!audio->resampler)
                result = init_resampler(audio);
            if (result >= 0)
                result = convert_frame(audio, audio->frame);
        }
        av_frame_unref(audio->frame);
        if (result != 0)
            return result;
    }
    return interrupted(audio) ? AVERROR_EXIT : 0;
}

static void close_audio(MeloraAudio *audio)
{
    if (!audio)
        return;
    swr_free(&audio->resampler);
    av_channel_layout_uninit(&audio->resampler_input_layout);
    av_freep(&audio->pcm);
    av_packet_free(&audio->packet);
    av_frame_free(&audio->frame);
    avcodec_free_context(&audio->decoder);
    avformat_close_input(&audio->format);
    if (audio->io)
        av_freep(&audio->io->buffer);
    avio_context_free(&audio->io);
    if (audio->fd >= 0)
        close(audio->fd);
    free(audio);
}

static MeloraAudio *open_audio(int fd, int64_t start_offset, int64_t length, bool cue)
{
    struct stat info;
    if (fd < 0 || start_offset < 0 || length < -1 || fstat(fd, &info) != 0)
        return NULL;
    if (length == -1)
        length = info.st_size > start_offset ? info.st_size - start_offset : 0;
    if (length <= 0 || length > INT64_MAX - start_offset ||
        (S_ISREG(info.st_mode) && info.st_size > 0 && start_offset + length > info.st_size))
        return NULL;

    MeloraAudio *audio = calloc(1, sizeof(*audio));
    if (!audio)
        return NULL;
    audio->fd = fcntl(fd, F_DUPFD_CLOEXEC, 0);
    if (audio->fd < 0)
        goto failed;
    audio->start_offset = start_offset;
    audio->length = length;
    audio->origin_pts = AV_NOPTS_VALUE;
    audio->deadline = av_gettime_relative() + OPEN_TIMEOUT_US;

    uint8_t *buffer = av_malloc(INPUT_BUFFER_SIZE);
    if (!buffer)
        goto failed;
    audio->io = avio_alloc_context(buffer, INPUT_BUFFER_SIZE, 0, audio, read_input, NULL, seek_input);
    if (!audio->io) {
        av_free(buffer);
        goto failed;
    }
    audio->format = avformat_alloc_context();
    if (!audio->format)
        goto failed;
    audio->format->pb = audio->io;
    audio->format->flags |= AVFMT_FLAG_CUSTOM_IO;
    audio->format->interrupt_callback = (AVIOInterruptCB){interrupted, audio};
    audio->format->probesize = 512 * 1024;
    audio->format->max_analyze_duration = 2 * AV_TIME_BASE;
    if (avformat_open_input(&audio->format, NULL, NULL, NULL) < 0 || !pick_stream(audio, cue) ||
        avformat_find_stream_info(audio->format, NULL) < 0)
        goto failed;

    const bool want_raw_dsd = is_dsd(audio) && audio->stream->codecpar->ch_layout.nb_channels == 2;
    audio->decoder = open_decoder(audio->stream, want_raw_dsd);
    audio->packet = av_packet_alloc();
    audio->frame = av_frame_alloc();
    if (!audio->decoder || !audio->packet || !audio->frame ||
        audio->decoder->sample_rate <= 0 || audio->decoder->ch_layout.nb_channels <= 0)
        goto failed;

    // HE-AAC 的扩展采样率和多声道分轨留给平台，避免降混或改变输出规格。
    if ((audio->codec == CODEC_AAC && audio->decoder->profile != AV_PROFILE_AAC_LOW) ||
        ((audio->codec == CODEC_OPUS || audio->codec == CODEC_AAC) && audio->decoder->ch_layout.nb_channels > 2))
        goto failed;

    audio->raw_dsd = want_raw_dsd &&
        audio->decoder->sample_fmt == AV_SAMPLE_FMT_DSD &&
        audio->decoder->ch_layout.nb_channels == 2;
    if (audio->raw_dsd) {
        audio->output_rate = audio->decoder->sample_rate;
        audio->output_channels = 2;
        audio->output_format = AV_SAMPLE_FMT_DSD;
        audio->frame_bytes = 2;
    } else {
        const int source_rate = audio->decoder->sample_rate;
        audio->output_rate = is_dsd(audio) ? (source_rate % 44100 == 0 ? 88200 : 96000) : source_rate;
        audio->output_channels = FFMIN(2, audio->decoder->ch_layout.nb_channels);
        const int bit_depth = source_bit_depth(audio);
        const enum AVSampleFormat packed_format = av_get_packed_sample_fmt(audio->decoder->sample_fmt);
        const bool wide_output = is_dsd(audio) || bit_depth > 16 ||
            (audio->codec != CODEC_WMA && bit_depth == 0 && packed_format == AV_SAMPLE_FMT_S32);
        audio->output_format = wide_output ? AV_SAMPLE_FMT_S32 : AV_SAMPLE_FMT_S16;
        audio->frame_bytes = av_get_bytes_per_sample(audio->output_format) * audio->output_channels;
    }
    audio->total_frames = duration_frames(audio);
    if (audio->total_frames <= 0 || fill_pcm(audio) <= 0)
        goto failed;
    if (audio->codec == CODEC_OPUS && audio->origin_pts != audio->stream->start_time)
        goto failed;
    audio->deadline = 0;
    return audio;

failed:
    close_audio(audio);
    return NULL;
}

static bool independent_frames(const MeloraAudio *audio)
{
    return audio->codec == CODEC_ALAC || audio->codec == CODEC_APE || audio->raw_dsd;
}

static int seek_audio(MeloraAudio *audio, int64_t sample, int64_t preroll);

// ASF 可能只报告末包起点，无索引 MP3 的码率估时也可能截断末轨。只在播放时有界探测。
static int64_t measure_tail_frames(MeloraAudio *audio)
{
    const int64_t preroll = FFMAX(0, audio->total_frames - 2LL * audio->output_rate);
    audio->deadline = av_gettime_relative() + AV_TIME_BASE / 2;
    const int status = seek_audio(audio, INT64_MAX, preroll);
    if (status == 0 && audio->eof && audio->output_cursor > 0)
        return audio->output_cursor;
    return audio->codec == CODEC_MP3 ? 0 : av_sat_add64(audio->total_frames, audio->output_rate);
}

JNIEXPORT jlong JNICALL Java_com_leyu_melora_playback_local_NativeAudio_open(
    JNIEnv *env, jobject self, jint fd, jlong start_offset, jlong length, jlongArray info,
    jboolean playback, jboolean cue, jlong known_frames)
{
    (void)self;
    if (!info || (*env)->GetArrayLength(env, info) < INFO_SIZE)
        return 0;
    MeloraAudio *audio = open_audio(fd, start_offset, length, cue);
    if (!audio)
        return 0;
    const bool estimated_mp3 = audio->codec == CODEC_MP3 &&
        audio->format->duration_estimation_method == AVFMT_DURATION_FROM_BITRATE;
    if (playback && (audio->codec == CODEC_WMA || audio->codec == CODEC_WMA_LOSSLESS || estimated_mp3)) {
        if (known_frames <= 0) {
            known_frames = measure_tail_frames(audio);
            if (!known_frames) {
                close_audio(audio);
                return 0;
            }
            audio->deadline = av_gettime_relative() + SEEK_TIMEOUT_US;
            if (seek_audio(audio, 0, 0) <= 0) {
                close_audio(audio);
                audio = open_audio(fd, start_offset, length, cue);
                if (!audio)
                    return 0;
            }
            audio->deadline = 0;
        }
        audio->total_frames = known_frames;
    }

    const int64_t source_rate = (int64_t)audio->decoder->sample_rate * (is_dsd(audio) ? 8 : 1);
    const int64_t declared_bitrate = audio->stream->codecpar->bit_rate;
    const jlong values[INFO_SIZE] = {
        audio->output_rate,
        audio->output_channels,
        audio->total_frames,
        source_rate,
        source_bit_depth(audio),
        audio->decoder->ch_layout.nb_channels,
        declared_bitrate > 0 ? declared_bitrate : FFMAX(audio->decoder->bit_rate, 0),
        audio->codec,
        audio->frame_bytes / audio->output_channels,
        audio->length,
    };
    (*env)->SetLongArrayRegion(env, info, 0, INFO_SIZE, values);
    if ((*env)->ExceptionCheck(env)) {
        close_audio(audio);
        return 0;
    }
    return (jlong)(intptr_t)audio;
}

JNIEXPORT jint JNICALL Java_com_leyu_melora_playback_local_NativeAudio_read(
    JNIEnv *env, jobject self, jlong handle, jbyteArray target, jint offset, jint size)
{
    (void)self;
    MeloraAudio *audio = (MeloraAudio *)(intptr_t)handle;
    if (!audio || !target || offset < 0 || size < 0 || offset > (*env)->GetArrayLength(env, target) - size)
        return -1;
    if (size == 0)
        return 0;
    if (audio->failed)
        return -1;

    int total = 0;
    audio->deadline = av_gettime_relative() + READ_TIMEOUT_US;
    while (total < size) {
        if (audio->pcm_size == audio->pcm_offset) {
            const int result = fill_pcm(audio);
            if (result <= 0) {
                audio->failed = result < 0;
                break;
            }
        }
        const int count = FFMIN(audio->pcm_size - audio->pcm_offset, size - total);
        (*env)->SetByteArrayRegion(env, target, offset + total, count,
                                  (const jbyte *)(audio->pcm + audio->pcm_offset));
        if ((*env)->ExceptionCheck(env)) {
            audio->failed = true;
            break;
        }
        audio->pcm_offset += count;
        total += count;
    }
    audio->deadline = 0;
    return total == 0 && audio->failed ? -1 : total;
}

static int seek_audio(MeloraAudio *audio, int64_t sample, int64_t preroll)
{
    // APE 同一压缩包分多次输出。缓冲内直接定位，向前则沿用当前包的预测状态。
    if (audio->codec == CODEC_APE && !audio->failed && !audio->eof && sample < audio->ape_packet_end) {
        const int64_t buffered = audio->output_cursor - audio->pcm_size / audio->frame_bytes;
        if (sample >= buffered) {
            audio->seek_target = sample;
            if (sample < audio->output_cursor) {
                audio->pcm_offset = (int)(sample - buffered) * audio->frame_bytes;
                return audio->pcm_size - audio->pcm_offset;
            }
            const int bytes = fill_pcm(audio);
            if (bytes > 0 || interrupted(audio))
                return bytes;
        }
    }

    const int64_t origin = audio->origin_pts != AV_NOPTS_VALUE ? audio->origin_pts : 0;
    const AVRational output_time_base = {1, audio->output_rate};
    const int64_t start = audio->stream->start_time != AV_NOPTS_VALUE ? audio->stream->start_time : 0;
    // WMA Lossless 的首个 PCM 帧可能等到下一个 ASF 包才返回。用流起点查索引，
    // 否则首帧的滞后时间会把短距离跳转推到目标之后。
    const int64_t anchor = audio->codec == CODEC_WMA_LOSSLESS && audio->stream->start_time != AV_NOPTS_VALUE
        ? start : origin;
    // AAC 的首个有效包依赖编辑列表零点之前的预热包，向前一个时间刻度再向下找整包。
    const int64_t first = av_sat_sub64(FFMIN(origin, start), audio->codec == CODEC_AAC ? 1 : 0);
    int64_t timestamp = preroll == 0 ? first : av_sat_add64(anchor,
        av_rescale_q(preroll, output_time_base, audio->stream->time_base));
    // Ogg 末页的 granule 已扣除尾填充。复用句柄时若命中末页索引，必须从更早一页开始解码。
    if (audio->codec == CODEC_OPUS && preroll > 0) {
        int i = av_index_search_timestamp(audio->stream, timestamp, AVSEEK_FLAG_BACKWARD);
        while (i >= 0) {
            const AVIndexEntry *entry = avformat_index_get_entry(audio->stream, i--);
            if (entry->pos < audio->opus_eos_offset)
                break;
            timestamp = av_sat_sub64(entry->timestamp, 1);
        }
    }
    const int result = av_seek_frame(audio->format, audio->stream->index, timestamp, AVSEEK_FLAG_BACKWARD);
    if (result < 0)
        return result;

    // 独立帧可直接清空解码队列。WMA 与 DSD 转 PCM 需要重置跨帧的预测和滤波历史。
    if (independent_frames(audio)) {
        avcodec_flush_buffers(audio->decoder);
    } else {
        AVCodecContext *decoder = open_decoder(audio->stream, false);
        if (!decoder)
            return AVERROR_INVALIDDATA;
        avcodec_free_context(&audio->decoder);
        audio->decoder = decoder;
    }
    av_packet_unref(audio->packet);
    av_frame_unref(audio->frame);
    swr_free(&audio->resampler);
    av_channel_layout_uninit(&audio->resampler_input_layout);
    audio->pcm_size = 0;
    audio->pcm_offset = 0;
    audio->drain_sent = false;
    audio->decoder_eof = false;
    audio->eof = false;
    audio->failed = false;
    audio->output_cursor = preroll == 0 ? 0 : AV_NOPTS_VALUE;
    audio->seek_target = sample;
    audio->ape_packet_end = 0;
    return fill_pcm(audio);
}

JNIEXPORT jboolean JNICALL Java_com_leyu_melora_playback_local_NativeAudio_seek(
    JNIEnv *env, jobject self, jlong handle, jlong sample)
{
    (void)env;
    (void)self;
    MeloraAudio *audio = (MeloraAudio *)(intptr_t)handle;
    if (!audio || sample < 0)
        return JNI_FALSE;
    if (audio->total_frames > 0 && sample >= audio->total_frames) {
        audio->pcm_offset = audio->pcm_size;
        audio->eof = true;
        audio->failed = false;
        return JNI_TRUE;
    }

    audio->deadline = av_gettime_relative() + SEEK_TIMEOUT_US;
    // Some ASF indices lead into a packet that still needs audio from an earlier block.
    const int64_t preroll = independent_frames(audio) ? sample : FFMAX(0, sample - audio->output_rate / 2);
    int bytes = seek_audio(audio, sample, preroll);
    if (bytes <= 0 && preroll > 0 && !interrupted(audio))
        bytes = seek_audio(audio, sample, FFMAX(0, sample - 4LL * audio->output_rate));
    audio->deadline = 0;
    const bool at_end = bytes == 0 && audio->eof && audio->output_cursor > 0;
    audio->failed = bytes <= 0 && !at_end;
    return audio->failed ? JNI_FALSE : JNI_TRUE;
}

JNIEXPORT void JNICALL Java_com_leyu_melora_playback_local_NativeAudio_close(
    JNIEnv *env, jobject self, jlong handle)
{
    (void)env;
    (void)self;
    close_audio((MeloraAudio *)(intptr_t)handle);
}

enum { FLAC_STREAMINFO_BYTES = 34 };

typedef struct MeloraFlac {
    AVCodecContext *decoder;
    AVPacket *packet;
    AVFrame *frame;
    int channels;
    int sample_rate;
    int sample_bytes;
} MeloraFlac;

static void close_flac(MeloraFlac *flac)
{
    av_frame_free(&flac->frame);
    av_packet_free(&flac->packet);
    avcodec_free_context(&flac->decoder);
    free(flac);
}

JNIEXPORT jlong JNICALL Java_com_leyu_melora_playback_local_NativeAudio_flacOpen(
    JNIEnv *env, jobject self, jbyteArray streaminfo)
{
    (void)self;
    if (!streaminfo || (*env)->GetArrayLength(env, streaminfo) != FLAC_STREAMINFO_BYTES)
        return 0;
    const AVCodec *codec = avcodec_find_decoder(AV_CODEC_ID_FLAC);
    if (!codec)
        return 0;

    MeloraFlac *flac = calloc(1, sizeof(*flac));
    if (!flac)
        return 0;
    AVCodecContext *decoder = flac->decoder = avcodec_alloc_context3(codec);
    flac->packet = av_packet_alloc();
    flac->frame = av_frame_alloc();
    if (!decoder || !flac->packet || !flac->frame)
        goto failed;

    decoder->extradata = av_mallocz(FLAC_STREAMINFO_BYTES + AV_INPUT_BUFFER_PADDING_SIZE);
    if (!decoder->extradata)
        goto failed;
    decoder->extradata_size = FLAC_STREAMINFO_BYTES;
    (*env)->GetByteArrayRegion(env, streaminfo, 0, FLAC_STREAMINFO_BYTES, (jbyte *)decoder->extradata);
    if ((*env)->ExceptionCheck(env))
        goto failed;
    // 按 Media3 的压缩帧逐帧解码，不引入帧线程的延迟。
    decoder->thread_count = 1;
    decoder->request_sample_fmt = AV_SAMPLE_FMT_S16;
    decoder->err_recognition = AV_EF_CRCCHECK | AV_EF_EXPLODE;
    if (avcodec_open2(decoder, codec, NULL) < 0 || decoder->sample_rate <= 0)
        goto failed;
    flac->channels = decoder->ch_layout.nb_channels;
    flac->sample_rate = decoder->sample_rate;
    flac->sample_bytes = FFMAX(2, (decoder->bits_per_raw_sample + 7) / 8);
    return (jlong)(intptr_t)flac;

failed:
    close_flac(flac);
    return 0;
}

JNIEXPORT jint JNICALL Java_com_leyu_melora_playback_local_NativeAudio_flacDecode(
    JNIEnv *env, jobject self, jlong handle, jobject src_buf, jint offset, jint size, jobject dst_buf)
{
    (void)self;
    MeloraFlac *flac = (MeloraFlac *)(intptr_t)handle;
    if (!flac || !src_buf || !dst_buf || offset < 0 || size <= 0)
        return AVERROR(EINVAL);
    const uint8_t *src = (*env)->GetDirectBufferAddress(env, src_buf);
    uint8_t *dst = (*env)->GetDirectBufferAddress(env, dst_buf);
    const jlong dst_cap = (*env)->GetDirectBufferCapacity(env, dst_buf);
    if (!src || !dst || (jlong)offset + size > (*env)->GetDirectBufferCapacity(env, src_buf))
        return AVERROR(EINVAL);

    // 用 FFmpeg 的引用计数缓冲承载压缩帧，保留高速读取所需的零填充。
    AVPacket *packet = flac->packet;
    packet->size = 0;
    int result = av_grow_packet(packet, size);
    if (result < 0)
        return result;
    memcpy(packet->data, src + offset, size);
    result = avcodec_send_packet(flac->decoder, packet);
    if (result < 0)
        return result;
    AVFrame *frame = flac->frame;
    result = avcodec_receive_frame(flac->decoder, frame);
    if (result < 0)
        return result;

    const int expected_format = flac->sample_bytes == 2 ? AV_SAMPLE_FMT_S16 : AV_SAMPLE_FMT_S32;
    const int64_t samples = (int64_t)frame->nb_samples * flac->channels;
    const int64_t bytes = samples * flac->sample_bytes;
    if (frame->format != expected_format || frame->sample_rate != flac->sample_rate ||
        frame->ch_layout.nb_channels != flac->channels || bytes <= 0) {
        result = AVERROR_INVALIDDATA;
    } else if (bytes > dst_cap || bytes > INT_MAX) {
        result = AVERROR(ENOSPC);
    } else {
        if (flac->sample_bytes == 3) {
            // FFmpeg 将有效位左对齐在 S32 中。保留高 24 位，与紧凑 PCM 的幅度一致。
            for (int64_t i = 0; i < samples; i++)
                AV_WL24(dst + 3 * i, AV_RN32(frame->data[0] + 4 * i) >> 8);
        } else {
            memcpy(dst, frame->data[0], bytes);
        }
        result = (int)bytes;
    }
    av_frame_unref(frame);
    return result;
}

JNIEXPORT void JNICALL Java_com_leyu_melora_playback_local_NativeAudio_flacFlush(
    JNIEnv *env, jobject self, jlong handle)
{
    (void)env;
    (void)self;
    MeloraFlac *flac = (MeloraFlac *)(intptr_t)handle;
    if (flac)
        avcodec_flush_buffers(flac->decoder);
}

JNIEXPORT void JNICALL Java_com_leyu_melora_playback_local_NativeAudio_flacClose(
    JNIEnv *env, jobject self, jlong handle)
{
    (void)env;
    (void)self;
    MeloraFlac *flac = (MeloraFlac *)(intptr_t)handle;
    if (flac)
        close_flac(flac);
}

typedef struct MeloraDsdToPcm {
    SwrContext *swr;
    int channels;
    int in_rate;
    int out_rate;
} MeloraDsdToPcm;

JNIEXPORT jlong JNICALL Java_com_leyu_melora_playback_local_NativeAudio_dsdToPcmOpen(
    JNIEnv *env, jobject self, jint dsd_byte_rate, jint channels, jint pcm_rate)
{
    (void)env;
    (void)self;
    if (channels != 2 || dsd_byte_rate <= 0 || pcm_rate <= 0)
        return 0;
    MeloraDsdToPcm *ctx = calloc(1, sizeof(*ctx));
    if (!ctx)
        return 0;
    const AVChannelLayout layout = AV_CHANNEL_LAYOUT_STEREO;
    int status = swr_alloc_set_opts2(&ctx->swr, &layout, AV_SAMPLE_FMT_S32, pcm_rate,
                                     &layout, AV_SAMPLE_FMT_DSD, dsd_byte_rate, 0, NULL);
    if (status < 0 || swr_init(ctx->swr) < 0) {
        swr_free(&ctx->swr);
        free(ctx);
        return 0;
    }
    ctx->channels = channels;
    ctx->in_rate = dsd_byte_rate;
    ctx->out_rate = pcm_rate;
    return (jlong)(intptr_t)ctx;
}

JNIEXPORT jint JNICALL Java_com_leyu_melora_playback_local_NativeAudio_dsdToPcmConvert(
    JNIEnv *env, jobject self, jlong handle, jobject src_buf, jint src_offset, jint src_bytes,
    jobject dst_buf, jint dst_offset, jint dst_cap)
{
    (void)self;
    MeloraDsdToPcm *ctx = (MeloraDsdToPcm *)(intptr_t)handle;
    if (!ctx || !ctx->swr || !dst_buf || dst_offset < 0 || dst_cap < 0)
        return -1;
    uint8_t *dst_base = (*env)->GetDirectBufferAddress(env, dst_buf);
    jlong dst_buf_cap = (*env)->GetDirectBufferCapacity(env, dst_buf);
    if (!dst_base || dst_buf_cap < 0 || (jlong)dst_offset + dst_cap > dst_buf_cap)
        return -1;

    const uint8_t *in_ptr = NULL;
    int in_samples = 0;
    if (src_buf) {
        if (src_offset < 0 || src_bytes < 0)
            return -1;
        const uint8_t *src_base = (*env)->GetDirectBufferAddress(env, src_buf);
        jlong src_buf_cap = (*env)->GetDirectBufferCapacity(env, src_buf);
        if (!src_base || src_buf_cap < 0 || (jlong)src_offset + src_bytes > src_buf_cap)
            return -1;
        in_ptr = src_base + src_offset;
        in_samples = src_bytes / ctx->channels;
    }

    const int out_frame_bytes = ctx->channels * 4;
    const int max_out_frames = dst_cap / out_frame_bytes;
    if (max_out_frames <= 0)
        return 0;

    uint8_t *out_ptr = dst_base + dst_offset;
    const uint8_t *const *in_arg = in_ptr ? &in_ptr : NULL;
    const int frames = swr_convert(ctx->swr, &out_ptr, max_out_frames, in_arg, in_samples);
    if (frames < 0)
        return -1;
    return frames * out_frame_bytes;
}

JNIEXPORT void JNICALL Java_com_leyu_melora_playback_local_NativeAudio_dsdToPcmClose(
    JNIEnv *env, jobject self, jlong handle)
{
    (void)env;
    (void)self;
    MeloraDsdToPcm *ctx = (MeloraDsdToPcm *)(intptr_t)handle;
    if (!ctx)
        return;
    swr_free(&ctx->swr);
    free(ctx);
}

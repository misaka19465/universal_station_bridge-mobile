// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 BG5GEB <bg5geb@misakanet.team>
//
// This program is free software: you can redistribute it and/or modify
// it under the terms of the GNU Affero General Public License as published
// by the Free Software Foundation, either version 3 of the License, or
// (at your option) any later version.
//
// This program is distributed in the hope that it will be useful,
// but WITHOUT ANY WARRANTY; without even the implied warranty of
// MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
// GNU Affero General Public License for more details.
//
// You should have received a copy of the GNU Affero General Public License
// along with this program.  If not, see <https://www.gnu.org/licenses/>.

#include "ft8_core.h"

#include <limits.h>
#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "common/monitor.h"
#include "fft/kiss_fftr.h"
#include "ft8/constants.h"
#include "ft8/crc.h"
#include "ft8/decode.h"
#include "ft8/encode.h"
#include "ft8/message.h"
#include "ft8/pack.h"
#include "ft8/text.h"

#include "decode_params.h"
#include "fft_display.h"
#include "ft8_call_hash.h"
#include "ft8_fine.h"
#include "ft8_grid_shape.h"
#include "ft8_subtract.h"
#include "ft8_xslot.h"
#include "ftx_feed.h"
#include "ftx_hash_store.h"

// Non-static in ft8_lib/ft8/decode.c, not declared in decode.h.
int ft8_snr(const waterfall_t* wf, const candidate_t* candidate);

// Defined in ft8af_glue/gfsk.c.
void synth_gfsk_offset(const uint8_t* symbols, int n_sym, float f0,
                       float symbol_bt, float symbol_period,
                       int signal_rate, float* signal, int offset);
int synth_gfsk_output_len(int n_sym, float symbol_period, int signal_rate);

static void copy_str(char* dst, size_t dst_size, const char* src)
{
    if (!dst || dst_size == 0)
        return;
    if (!src)
    {
        dst[0] = '\0';
        return;
    }
    snprintf(dst, dst_size, "%s", src);
}

// ---------------------------------------------------------------------------
// Callsign hashing & grid check
// ---------------------------------------------------------------------------

uint32_t ft8_core_hash22(const char* callsign)
{
    if (!callsign)
        return 0;
    uint64_t n58 = 0;
    int i = 0;
    for (; callsign[i] != '\0' && i < 11; ++i)
    {
        char c = callsign[i];
        if (c >= 'a' && c <= 'z')
            c = (char)(c - 'a' + 'A');
        int j = nchar(c, FT8_CHAR_TABLE_ALPHANUM_SPACE_SLASH);
        if (j < 0)
            j = 0;
        n58 = 38 * n58 + (uint64_t)j;
    }
    for (; i < 11; ++i)
        n58 = 38 * n58;
    return (uint32_t)(((47055833459ull * n58) >> (64 - 22)) & 0x3FFFFFul);
}

uint32_t ft8_core_hash12(const char* callsign)
{
    return ft8_core_hash22(callsign) >> 10;
}

uint32_t ft8_core_hash10(const char* callsign)
{
    return ft8_core_hash22(callsign) >> 12;
}

bool ft8_core_looks_like_grid(const char* text)
{
    return ft8af_looks_like_grid(text);
}

// ---------------------------------------------------------------------------
// Packing, encoding & GFSK synthesis
// ---------------------------------------------------------------------------

int ft8_core_pack77(const char* message, uint8_t payload_out[FT8_CORE_PAYLOAD_BYTES])
{
    return pack77(message, payload_out);
}

int ft8_core_pack_free_text(const char* text, uint8_t payload_out[FT8_CORE_PAYLOAD_BYTES])
{
    return packtext77(text, payload_out);
}

void ft8_core_add_crc(const uint8_t payload[FT8_CORE_PAYLOAD_BYTES],
                      uint8_t a91_out[FT8_CORE_A91_BYTES])
{
    if (!payload || !a91_out)
        return;
    ftx_add_crc(payload, a91_out);
}

void ft8_core_encode_tones(const uint8_t payload[FT8_CORE_PAYLOAD_BYTES],
                           uint8_t tones_out[FT8_CORE_NUM_TONES])
{
    if (!payload || !tones_out)
        return;
    ft8_encode(payload, tones_out);
}

int ft8_core_waveform_sample_count(int sample_rate)
{
    return synth_gfsk_output_len(FT8_CORE_NUM_TONES, FT8_CORE_SYMBOL_PERIOD, sample_rate);
}

int ft8_core_synth_gfsk(const uint8_t tones[FT8_CORE_NUM_TONES],
                        float freq_hz, int sample_rate,
                        float* signal_out, int signal_cap)
{
    if (!tones || !signal_out || sample_rate <= 0)
        return 0;
    int out_len = synth_gfsk_output_len(FT8_CORE_NUM_TONES, FT8_CORE_SYMBOL_PERIOD, sample_rate);
    if (out_len <= 0 || out_len > signal_cap)
        return 0;
    synth_gfsk_offset(tones, FT8_CORE_NUM_TONES, freq_hz, FT8_CORE_SYMBOL_BT,
                      FT8_CORE_SYMBOL_PERIOD, sample_rate, signal_out, 0);
    return out_len;
}

int ft8_core_synth_gfsk_pcm16(const uint8_t tones[FT8_CORE_NUM_TONES],
                              float freq_hz, int sample_rate,
                              float amplitude, int16_t* pcm_out, int pcm_cap)
{
    if (!tones || !pcm_out || sample_rate <= 0)
        return 0;
    int out_len = synth_gfsk_output_len(FT8_CORE_NUM_TONES, FT8_CORE_SYMBOL_PERIOD, sample_rate);
    if (out_len <= 0 || out_len > pcm_cap)
        return 0;

    float* fbuf = (float*)malloc((size_t)out_len * sizeof(float));
    if (!fbuf)
        return 0;

    synth_gfsk_offset(tones, FT8_CORE_NUM_TONES, freq_hz, FT8_CORE_SYMBOL_BT,
                      FT8_CORE_SYMBOL_PERIOD, sample_rate, fbuf, 0);

    float scale = amplitude * 32767.0f;
    for (int i = 0; i < out_len; ++i)
    {
        float v = fbuf[i] * scale;
        if (v > 32767.0f)
            v = 32767.0f;
        else if (v < -32768.0f)
            v = -32768.0f;
        pcm_out[i] = (int16_t)lrintf(v);
    }
    free(fbuf);
    return out_len;
}

// ---------------------------------------------------------------------------
// Per-session multi-pass FT8 decoder
// ---------------------------------------------------------------------------

struct ft8_core_decoder
{
    monitor_t mon;
    bool mon_ready;

    float* samples;
    int max_samples;
    int num_fed;
    bool wf_dirty;

    ft8_fine_ctx_t* fine;
    bool fine_tried;

    int sample_rate;
    int64_t utc_ms;
    int ldpc_iterations;
    bool deep;

    candidate_t candidates[FT8AF_MAX_CANDIDATES];
    int num_candidates;

    uint8_t sub_done[FT8AF_MAX_CANDIDATES][FT8_CORE_PAYLOAD_BYTES];
    int sub_done_count;

    ftx_hash_store_t hashstore;
    ft8_xslot_state_t* xslot;
};

static _Thread_local ft8_core_decoder_t* tls_active_decoder = NULL;

static void decoder_hash_save(const char* callsign, uint32_t n22)
{
    ft8_core_decoder_t* d = tls_active_decoder;
    if (!d)
        return;
    ftx_hash_store_save(&d->hashstore, callsign, n22);
}

static bool decoder_hash_lookup(ftx_callsign_hash_type_e type, uint32_t hash, char* callsign)
{
    ft8_core_decoder_t* d = tls_active_decoder;
    if (!d)
    {
        callsign[0] = '\0';
        return false;
    }
    return ftx_hash_store_lookup(&d->hashstore, type, hash, callsign);
}

static void set_call_hashes(const char* call, uint32_t* h10, uint32_t* h12, uint32_t* h22)
{
    if (call && call[0] != '\0' && call[0] != '<')
    {
        uint32_t n22 = ft8_core_hash22(call);
        *h22 = n22;
        *h12 = n22 >> 10;
        *h10 = n22 >> 12;
    }
    else
    {
        *h22 = 0;
        *h12 = 0;
        *h10 = 0;
    }
}

ft8_core_decoder_t* ft8_core_decoder_create(int sample_rate, int max_samples,
                                            int min_freq_hz, int max_freq_hz)
{
    if (sample_rate <= 0)
        sample_rate = FT8_CORE_SAMPLE_RATE;
    if (max_samples <= 0)
        max_samples = FT8_CORE_SLOT_SECONDS * sample_rate;
    if (min_freq_hz <= 0)
        min_freq_hz = FT8_CORE_MIN_FREQ_HZ;
    if (max_freq_hz <= min_freq_hz)
        max_freq_hz = FT8_CORE_MAX_FREQ_HZ;
    if (max_freq_hz >= sample_rate / 2)
        max_freq_hz = sample_rate / 2 - 1;

    ft8_core_decoder_t* d = (ft8_core_decoder_t*)calloc(1, sizeof(ft8_core_decoder_t));
    if (!d)
        return NULL;

    d->sample_rate = sample_rate;
    d->max_samples = max_samples;
    d->ldpc_iterations = FT8AF_LDPC_ITERS_FAST;
    d->deep = false;

    d->samples = (float*)calloc((size_t)max_samples, sizeof(float));
    d->xslot = ft8_xslot_state_create();
    if (!d->samples || !d->xslot)
    {
        ft8_xslot_state_destroy(d->xslot);
        free(d->samples);
        free(d);
        return NULL;
    }

    monitor_config_t cfg;
    cfg.f_min = (float)min_freq_hz;
    cfg.f_max = (float)max_freq_hz;
    cfg.sample_rate = sample_rate;
    cfg.time_osr = FT8AF_TIME_OSR;
    cfg.freq_osr = FT8AF_FREQ_OSR;
    cfg.protocol = FTX_PROTOCOL_FT8;
    if (!monitor_init(&d->mon, &cfg))
    {
        ft8_core_decoder_destroy(d);
        return NULL;
    }
    d->mon_ready = true;
    return d;
}

void ft8_core_decoder_destroy(ft8_core_decoder_t* dec)
{
    if (!dec)
        return;
    if (dec->mon_ready)
        monitor_free(&dec->mon);
    ft8_fine_free(dec->fine);
    ft8_xslot_state_destroy(dec->xslot);
    free(dec->samples);
    free(dec);
}

void ft8_core_decoder_seed_callsign(ft8_core_decoder_t* dec, const char* callsign)
{
    if (!dec || !callsign || callsign[0] == '\0' || callsign[0] == '<')
        return;
    char upper[12];
    int len = 0;
    for (; callsign[len] != '\0' && len < 11; ++len)
    {
        char c = callsign[len];
        if (c >= 'a' && c <= 'z')
            c = (char)(c - 'a' + 'A');
        upper[len] = c;
    }
    upper[len] = '\0';
    if (len == 0 || callsign[len] != '\0')
        return;
    ftx_hash_store_save(&dec->hashstore, upper, ft8_core_hash22(upper));
}

void ft8_core_decoder_clear_xslot(ft8_core_decoder_t* dec)
{
    if (!dec)
        return;
    ft8_xslot_state_clear(dec->xslot);
}

void ft8_core_decoder_reset(ft8_core_decoder_t* dec, int64_t utc_ms)
{
    if (!dec || !dec->mon_ready)
        return;
    dec->utc_ms = utc_ms;
    dec->num_fed = 0;
    dec->wf_dirty = false;
    dec->sub_done_count = 0;
    dec->num_candidates = 0;
    ft8_fine_free(dec->fine);
    dec->fine = NULL;
    dec->fine_tried = false;
    monitor_reset(&dec->mon);
}

int ft8_core_decoder_feed_float(ft8_core_decoder_t* dec, const float* samples, int count)
{
    if (!dec || !dec->mon_ready || !samples || count <= 0)
        return 0;
    dec->wf_dirty = false;
    dec->sub_done_count = 0;
    dec->num_candidates = 0;
    int fed_count = (count <= dec->max_samples) ? count : dec->max_samples;
    dec->num_fed = ftx_feed_monitor(&dec->mon, dec->samples, dec->max_samples, samples, fed_count);
    ft8_fine_free(dec->fine);
    dec->fine = NULL;
    dec->fine_tried = false;
    return dec->num_fed;
}

int ft8_core_decoder_feed_int16(ft8_core_decoder_t* dec, const int16_t* samples, int count)
{
    if (!dec || !dec->mon_ready || !samples || count <= 0)
        return 0;
    int n = (count <= dec->max_samples) ? count : dec->max_samples;
    float* fbuf = (float*)malloc((size_t)n * sizeof(float));
    if (!fbuf)
        return 0;
    for (int i = 0; i < n; ++i)
        fbuf[i] = (float)samples[i] / 32768.0f;
    int fed = ft8_core_decoder_feed_float(dec, fbuf, n);
    free(fbuf);
    return fed;
}

void ft8_core_decoder_set_deep(ft8_core_decoder_t* dec, bool deep)
{
    if (!dec)
        return;
    dec->deep = deep;
    dec->ldpc_iterations = deep ? FT8AF_LDPC_ITERS_DEEP : FT8AF_LDPC_ITERS_FAST;
}

int ft8_core_decoder_find_sync(ft8_core_decoder_t* dec)
{
    if (!dec || !dec->mon_ready)
        return 0;
    if (dec->wf_dirty && dec->samples && dec->num_fed > 0)
    {
        monitor_reset(&dec->mon);
        for (int pos = 0; pos + dec->mon.block_size <= dec->num_fed; pos += dec->mon.block_size)
            monitor_process(&dec->mon, dec->samples + pos);
        ft8_fine_free(dec->fine);
        dec->fine = NULL;
        dec->fine_tried = false;
        dec->wf_dirty = false;
    }
    int min_score = dec->deep ? FT8AF_MIN_SCORE_DEEP : FT8AF_MIN_SCORE_FAST;
    dec->num_candidates = ft8_find_sync(&dec->mon.wf, FT8AF_MAX_CANDIDATES,
                                        dec->candidates, min_score);
    return dec->num_candidates;
}

bool ft8_core_decoder_analyze(ft8_core_decoder_t* dec, int candidate_idx,
                              ft8_core_decoded_t* out)
{
    if (!dec || !dec->mon_ready || !out ||
        candidate_idx < 0 || candidate_idx >= dec->num_candidates)
        return false;

    const candidate_t* cand = &dec->candidates[candidate_idx];
    float freq_hz = (dec->mon.min_bin + cand->freq_offset +
                     (float)cand->freq_sub / dec->mon.wf.freq_osr) / dec->mon.symbol_period;
    float time_sec = (cand->time_offset +
                      (float)cand->time_sub / dec->mon.wf.time_osr) * dec->mon.symbol_period;

    ftx_message_t message;
    decode_status_t status;
    int osd_depth = dec->deep ? FT8AF_OSD_DEPTH_DEEP : 0;
    bool decoded = ft8_decode_osd(&dec->mon.wf, cand, dec->ldpc_iterations, osd_depth,
                                  FT8AF_OSD_LDPC_ERR_GATE, &message, &status);

    if (!decoded && osd_depth > 0 && dec->samples && dec->num_fed > 0)
    {
        if (!dec->fine && !dec->fine_tried)
        {
            dec->fine = ft8_fine_init(dec->samples, dec->num_fed, dec->sample_rate);
            dec->fine_tried = true;
        }
        float llrs[FTX_LDPC_N];
        float f_fine = 0.0f, t_fine = 0.0f, quality = 0.0f;
        if (ft8_fine_demod(dec->fine, &dec->mon, cand, llrs, &f_fine, &t_fine, &quality) &&
            quality >= FT8AF_FINE_SYNC_MIN)
        {
            if (ftx_decode_llrs(FTX_PROTOCOL_FT8, llrs, dec->ldpc_iterations, osd_depth,
                                FT8AF_OSD_LDPC_ERR_GATE, &message, &status))
            {
                ftx_message_type_t mtype = ftx_message_get_type(&message);
                if (mtype == FTX_MESSAGE_TYPE_STANDARD ||
                    mtype == FTX_MESSAGE_TYPE_NONSTD_CALL ||
                    quality >= FT8AF_FINE_SYNC_MIN_RARE)
                    decoded = true;
            }
            if (!decoded)
            {
                memset(&status, 0, sizeof(status));
                decoded = ft8_xslot_state_try_history(dec->xslot, f_fine, dec->utc_ms,
                                                      llrs, &message, NULL);
            }
            if (!decoded &&
                ft8_xslot_state_try_accumulate(dec->xslot, f_fine, dec->utc_ms, llrs,
                                               dec->ldpc_iterations, osd_depth,
                                               FT8AF_OSD_LDPC_ERR_GATE, &message, &status))
            {
                ftx_message_type_t mtype = ftx_message_get_type(&message);
                if (mtype == FTX_MESSAGE_TYPE_STANDARD ||
                    mtype == FTX_MESSAGE_TYPE_NONSTD_CALL ||
                    quality >= FT8AF_FINE_SYNC_MIN_RARE)
                    decoded = true;
            }
            if (decoded)
            {
                freq_hz = f_fine;
                time_sec = t_fine;
            }
            else
            {
                ft8_xslot_state_store(dec->xslot, f_fine, dec->utc_ms, llrs);
            }
        }
    }

    if (!decoded)
        return false;

    ft8_xslot_state_remember(dec->xslot, message.payload, freq_hz, dec->utc_ms);

    memset(out, 0, sizeof(*out));
    out->freq_hz = freq_hz;
    out->time_sec = time_sec;
    out->time_offset_sec = time_sec - (float)monitor_stft_lag(&dec->mon) / dec->sample_rate - 0.5f;
    out->snr = ft8_snr(&dec->mon.wf, cand);
    out->score = cand->score;
    out->message_hash = message.hash;
    out->report = -100;
    memcpy(out->payload, message.payload, FT8_CORE_PAYLOAD_BYTES);
    ftx_add_crc(message.payload, out->a91);

    uint8_t i3 = ftx_message_get_i3(&message);
    uint8_t n3 = i3 == 0 ? ftx_message_get_n3(&message) : 0;
    ftx_message_type_t type = ftx_message_get_type(&message);
    out->i3 = i3;
    out->n3 = n3;

    tls_active_decoder = dec;
    ftx_callsign_hash_interface_t hash_if = { decoder_hash_lookup, decoder_hash_save };

    char call_to[20] = { 0 };
    char call_de[20] = { 0 };
    char extra[20] = { 0 };
    bool ok = false;

    if (type == FTX_MESSAGE_TYPE_FREE_TEXT)
    {
        char text[FTX_MAX_MESSAGE_LENGTH] = { 0 };
        ftx_message_decode_free(&message, text);
        copy_str(out->extra_info, sizeof(out->extra_info), text);
        ok = true;
    }
    else if (type == FTX_MESSAGE_TYPE_STANDARD)
    {
        ok = (ftx_message_decode_std(&message, &hash_if, call_to, call_de, extra) == FTX_MESSAGE_RC_OK);
    }
    else if (type == FTX_MESSAGE_TYPE_NONSTD_CALL)
    {
        ok = (ftx_message_decode_nonstd(&message, &hash_if, call_to, call_de, extra) == FTX_MESSAGE_RC_OK);
    }
    else if (type == FTX_MESSAGE_TYPE_ARRL_FD)
    {
        uint8_t r_flag_val = 0, num_tx_val = 0;
        char fd_class[2] = { 0 }, fd_section[4] = { 0 };
        if (ftx_message_decode_fd(&message, &hash_if, call_to, call_de,
                                  &r_flag_val, &num_tx_val, fd_class, fd_section) == FTX_MESSAGE_RC_OK)
        {
            copy_str(out->callsign_to, sizeof(out->callsign_to), call_to);
            copy_str(out->callsign_from, sizeof(out->callsign_from), call_de);
            set_call_hashes(call_to, &out->call_to_hash10, &out->call_to_hash12, &out->call_to_hash22);
            set_call_hashes(call_de, &out->call_from_hash10, &out->call_from_hash12, &out->call_from_hash22);
            out->r_flag = r_flag_val;
            out->eu_serial = num_tx_val;
            copy_str(out->arrl_class, sizeof(out->arrl_class), fd_class);
            copy_str(out->arrl_rac, sizeof(out->arrl_rac), fd_section);
            snprintf(out->extra_info, sizeof(out->extra_info), "%s%u%s %s",
                     r_flag_val ? "R " : "", (unsigned)num_tx_val, fd_class, fd_section);
            ok = true;
        }
    }
    else if (type == FTX_MESSAGE_TYPE_DXPEDITION)
    {
        uint16_t h10_val = 0;
        int8_t rpt_val = 0;
        if (ftx_message_decode_dxped(&message, &hash_if, call_to, call_de,
                                     &h10_val, &rpt_val) == FTX_MESSAGE_RC_OK)
        {
            copy_str(out->callsign_to, sizeof(out->callsign_to), call_to);
            copy_str(out->dx_call_to2, sizeof(out->dx_call_to2), call_de);
            set_call_hashes(call_to, &out->call_to_hash10, &out->call_to_hash12, &out->call_to_hash22);
            set_call_hashes(call_de, &out->call_from_hash10, &out->call_from_hash12, &out->call_from_hash22);
            out->call_from_hash10 = (uint32_t)h10_val;
            out->report = (int32_t)rpt_val;

            char fox_call[14] = { 0 };
            decoder_hash_lookup(FTX_CALLSIGN_HASH_10_BITS, h10_val, fox_call);
            snprintf(out->extra_info, sizeof(out->extra_info), "RR73; %s %s %+03d",
                     call_de, fox_call, (int)rpt_val);
            ok = true;
        }
    }
    else if (type == FTX_MESSAGE_TYPE_ARRL_RTTY)
    {
        uint8_t tu_val = 0, r_flag_val = 0;
        uint16_t rpt_val = 0;
        char state_str[8] = { 0 };
        bool is_serial_val = false;
        if (ftx_message_decode_rtty(&message, &hash_if, call_to, call_de,
                                    &tu_val, &r_flag_val, &rpt_val,
                                    state_str, &is_serial_val) == FTX_MESSAGE_RC_OK)
        {
            copy_str(out->callsign_to, sizeof(out->callsign_to), call_to);
            copy_str(out->callsign_from, sizeof(out->callsign_from), call_de);
            set_call_hashes(call_to, &out->call_to_hash10, &out->call_to_hash12, &out->call_to_hash22);
            set_call_hashes(call_de, &out->call_from_hash10, &out->call_from_hash12, &out->call_from_hash22);
            out->rtty_tu = (int32_t)tu_val;
            out->r_flag = (int32_t)r_flag_val;
            out->report = (int32_t)rpt_val;
            copy_str(out->rtty_state, sizeof(out->rtty_state), state_str);
            snprintf(out->extra_info, sizeof(out->extra_info), "%s%s%03u %s",
                     tu_val ? "TU; " : "", r_flag_val ? "R " : "",
                     (unsigned)rpt_val, state_str);
            ok = true;
        }
    }
    else if (type == FTX_MESSAGE_TYPE_WWROF)
    {
        uint8_t tu_val = 0, r_flag_val = 0;
        int8_t rpt_val = 0;
        char grid2[4] = { 0 };
        if (ftx_message_decode_wwrof(&message, &hash_if, call_to, call_de,
                                     &tu_val, &r_flag_val, &rpt_val, grid2) == FTX_MESSAGE_RC_OK)
        {
            copy_str(out->callsign_to, sizeof(out->callsign_to), call_to);
            copy_str(out->callsign_from, sizeof(out->callsign_from), call_de);
            set_call_hashes(call_to, &out->call_to_hash10, &out->call_to_hash12, &out->call_to_hash22);
            set_call_hashes(call_de, &out->call_from_hash10, &out->call_from_hash12, &out->call_from_hash22);
            out->rtty_tu = (int32_t)tu_val;
            out->r_flag = (int32_t)r_flag_val;
            out->report = (int32_t)rpt_val;
            copy_str(out->maiden_grid, sizeof(out->maiden_grid), grid2);
            snprintf(out->extra_info, sizeof(out->extra_info), "%s%s%+03d %s",
                     tu_val ? "TU; " : "", r_flag_val ? "R" : "",
                     (int)rpt_val, grid2);
            ok = true;
        }
    }
    else
    {
        _Static_assert(sizeof(out->extra_info) >= FTX_MAX_MESSAGE_LENGTH, "Decoded text must fit");
        ok = (ftx_message_decode(&message, &hash_if, out->extra_info) == FTX_MESSAGE_RC_OK);
    }

    tls_active_decoder = NULL;

    if (!ok)
        return false;

    if (type == FTX_MESSAGE_TYPE_STANDARD || type == FTX_MESSAGE_TYPE_NONSTD_CALL)
    {
        copy_str(out->callsign_to, sizeof(out->callsign_to), call_to);
        copy_str(out->callsign_from, sizeof(out->callsign_from), call_de);
        copy_str(out->extra_info, sizeof(out->extra_info), extra);
        if (type == FTX_MESSAGE_TYPE_STANDARD)
        {
            out->r_flag = (message.payload[7] >> 5) & 1;
            const char* value = extra;
            if (out->r_flag && extra[0] == 'R')
                value = trim_front(extra + 1);
            if (ft8af_looks_like_grid(value))
                copy_str(out->maiden_grid, sizeof(out->maiden_grid), value);
            else if (*value == '+' || *value == '-')
                out->report = dd_to_int(value, 3);
        }
        set_call_hashes(call_to, &out->call_to_hash10, &out->call_to_hash12, &out->call_to_hash22);
        set_call_hashes(call_de, &out->call_from_hash10, &out->call_from_hash12, &out->call_from_hash22);
    }

    // Post-decode raw hash recovery for compound / hashed callsigns (FT8AF #392 / #402).
    if (type == FTX_MESSAGE_TYPE_NONSTD_CALL)
    {
        uint32_t n12 = 0;
        bool is_to = false;
        if (ft8af_nonstd_hash12(&message, &n12, &is_to))
        {
            if (is_to)
                out->call_to_hash12 = n12;
            else
                out->call_from_hash12 = n12;
        }
    }
    else
    {
        uint32_t n22 = 0;
        if ((call_to[0] == '\0' || call_to[0] == '<') && ft8af_call_hash22(&message, 0, &n22))
            out->call_to_hash22 = n22;
        if ((call_de[0] == '\0' || call_de[0] == '<') && ft8af_call_hash22(&message, 1, &n22))
            out->call_from_hash22 = n22;
    }

    return true;
}

bool ft8_core_decoder_subtract(ft8_core_decoder_t* dec,
                               const uint8_t a91[FT8_CORE_A91_BYTES],
                               float freq_hz, float time_sec)
{
    if (!dec || !dec->mon_ready || !a91)
        return false;

    if (dec->samples && dec->num_fed > 0)
    {
        for (int i = 0; i < dec->sub_done_count; ++i)
        {
            if (memcmp(dec->sub_done[i], a91, FT8_CORE_PAYLOAD_BYTES) == 0)
                return false;
        }
        if (ft8_subtract_signal_time(&dec->mon, dec->samples, dec->num_fed,
                                     dec->sample_rate, a91, freq_hz, time_sec))
        {
            dec->wf_dirty = true;
            if (dec->sub_done_count < FT8AF_MAX_CANDIDATES)
                memcpy(dec->sub_done[dec->sub_done_count++], a91, FT8_CORE_PAYLOAD_BYTES);
            return true;
        }
    }

    ft8_subtract_signal(&dec->mon, a91, freq_hz, time_sec);
    return true;
}

// ---------------------------------------------------------------------------
// FFT spectrum / waterfall display
// ---------------------------------------------------------------------------

struct ft8_core_spectrum
{
    int window_type;
    int avg_mode;

    kiss_fftr_cfg fft_cfg;
    int fft_n;

    float* window;
    int window_type_cached;
    int window_n;

    float* ema_acc;
    int ema_n;
    int ema_mode;
    bool ema_primed;
};

ft8_core_spectrum_t* ft8_core_spectrum_create(int window_type, int avg_mode)
{
    ft8_core_spectrum_t* s = (ft8_core_spectrum_t*)calloc(1, sizeof(ft8_core_spectrum_t));
    if (!s)
        return NULL;
    s->window_type = ft8af_sanitize_window_type(window_type);
    s->avg_mode = ft8af_sanitize_avg_mode(avg_mode);
    s->window_type_cached = -1;
    return s;
}

void ft8_core_spectrum_destroy(ft8_core_spectrum_t* spec)
{
    if (!spec)
        return;
    if (spec->fft_cfg)
        kiss_fftr_free(spec->fft_cfg);
    free(spec->window);
    free(spec->ema_acc);
    free(spec);
}

void ft8_core_spectrum_set_params(ft8_core_spectrum_t* spec, int window_type, int avg_mode)
{
    if (!spec)
        return;
    spec->window_type = ft8af_sanitize_window_type(window_type);
    int avg = ft8af_sanitize_avg_mode(avg_mode);
    if (avg != spec->avg_mode)
    {
        spec->avg_mode = avg;
        spec->ema_primed = false;
    }
}

void ft8_core_spectrum_reset(ft8_core_spectrum_t* spec)
{
    if (!spec)
        return;
    spec->ema_primed = false;
}

int ft8_core_spectrum_compute_float(ft8_core_spectrum_t* spec, const float* input, int n_samples,
                                    int32_t* out_bins, int out_cap, bool denoise)
{
    if (!spec || !input || !out_bins || n_samples <= 1 || out_cap <= 0)
        return 0;

    int nfft = (n_samples % 2 == 0) ? n_samples : (n_samples - 1);
    if (nfft <= 0)
        return 0;
    int n_bins = nfft / 2;

    if (!spec->fft_cfg || spec->fft_n != nfft)
    {
        kiss_fftr_cfg cfg = kiss_fftr_alloc(nfft, 0, NULL, NULL);
        if (!cfg)
            return 0;
        if (spec->fft_cfg)
            kiss_fftr_free(spec->fft_cfg);
        spec->fft_cfg = cfg;
        spec->fft_n = nfft;
    }

    kiss_fft_cpx* freq = (kiss_fft_cpx*)malloc((size_t)(n_bins + 1) * sizeof(kiss_fft_cpx));
    float* mag = (float*)malloc((size_t)n_bins * sizeof(float));
    int* display_full = (out_cap < n_bins) ? (int*)malloc((size_t)n_bins * sizeof(int)) : NULL;
    if (!freq || !mag || (out_cap < n_bins && !display_full))
    {
        free(freq);
        free(mag);
        free(display_full);
        return 0;
    }

    const float* fft_in = input;
    float* windowed = NULL;
    if (spec->window_type != FT8AF_WIN_RECT)
    {
        if (spec->window_type != spec->window_type_cached || spec->window_n != nfft)
        {
            float* w = (float*)realloc(spec->window, (size_t)nfft * sizeof(float));
            if (w)
            {
                spec->window = w;
                ft8af_window_fill(spec->window_type, spec->window, nfft);
                spec->window_type_cached = spec->window_type;
                spec->window_n = nfft;
            }
        }
        if (spec->window && spec->window_n == nfft)
        {
            windowed = (float*)malloc((size_t)nfft * sizeof(float));
            if (windowed)
            {
                ft8af_window_apply(spec->window, input, windowed, nfft);
                fft_in = windowed;
            }
        }
    }

    kiss_fftr(spec->fft_cfg, fft_in, freq);
    free(windowed);

    for (int i = 0; i < n_bins; ++i)
        mag[i] = sqrtf(freq[i].r * freq[i].r + freq[i].i * freq[i].i);

    if (spec->avg_mode > 0)
    {
        if (spec->ema_n != n_bins || spec->ema_mode != spec->avg_mode)
        {
            float* acc = (float*)realloc(spec->ema_acc, (size_t)n_bins * sizeof(float));
            if (acc)
            {
                spec->ema_acc = acc;
                spec->ema_n = n_bins;
                spec->ema_mode = spec->avg_mode;
                spec->ema_primed = false;
            }
        }
        if (spec->ema_acc && spec->ema_n == n_bins)
        {
            if (!spec->ema_primed)
            {
                memcpy(spec->ema_acc, mag, (size_t)n_bins * sizeof(float));
                spec->ema_primed = true;
            }
            else
            {
                ft8af_mag_ema(spec->ema_acc, mag, n_bins, spec->avg_mode == 1 ? 0.5f : 0.25f);
            }
            memcpy(mag, spec->ema_acc, (size_t)n_bins * sizeof(float));
        }
    }

    int written = (out_cap < n_bins) ? out_cap : n_bins;
    if (display_full)
    {
        ft8af_magnitudes_to_display(mag, n_bins, display_full, denoise ? 1 : 0);
        for (int i = 0; i < written; ++i)
            out_bins[i] = (int32_t)display_full[i];
        free(display_full);
    }
    else
    {
        // int and int32_t are identical on Android/iOS/Linux/macOS, convert safely if needed.
        if (sizeof(int) == sizeof(int32_t))
        {
            ft8af_magnitudes_to_display(mag, n_bins, (int*)out_bins, denoise ? 1 : 0);
        }
        else
        {
            int* tmp = (int*)malloc((size_t)n_bins * sizeof(int));
            if (tmp)
            {
                ft8af_magnitudes_to_display(mag, n_bins, tmp, denoise ? 1 : 0);
                for (int i = 0; i < written; ++i)
                    out_bins[i] = (int32_t)tmp[i];
                free(tmp);
            }
            else
            {
                written = 0;
            }
        }
    }

    free(mag);
    free(freq);
    return written;
}

int ft8_core_spectrum_compute_int16(ft8_core_spectrum_t* spec, const int16_t* input, int n_samples,
                                    int32_t* out_bins, int out_cap, bool denoise)
{
    if (!spec || !input || !out_bins || n_samples <= 1 || out_cap <= 0)
        return 0;
    float* fbuf = (float*)malloc((size_t)n_samples * sizeof(float));
    if (!fbuf)
        return 0;
    for (int i = 0; i < n_samples; ++i)
        fbuf[i] = (float)input[i] / 32768.0f;
    int written = ft8_core_spectrum_compute_float(spec, fbuf, n_samples, out_bins, out_cap, denoise);
    free(fbuf);
    return written;
}

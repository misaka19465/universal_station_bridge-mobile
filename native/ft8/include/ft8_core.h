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

#ifndef USB_MOBILE_FT8_CORE_H
#define USB_MOBILE_FT8_CORE_H

#include <stdbool.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#define FT8_CORE_SAMPLE_RATE 12000
#define FT8_CORE_USB_SAMPLE_RATE 48000
#define FT8_CORE_PAYLOAD_BYTES 10
#define FT8_CORE_A91_BYTES 12
#define FT8_CORE_NUM_TONES 79
#define FT8_CORE_SYMBOL_PERIOD 0.160f
#define FT8_CORE_SYMBOL_BT 2.0f
#define FT8_CORE_SLOT_SECONDS 15
#define FT8_CORE_MIN_FREQ_HZ 100
#define FT8_CORE_MAX_FREQ_HZ 3500
#define FT8_CORE_SNR_UNKNOWN (-2147483647 - 1)

typedef enum {
    FT8_CORE_WIN_RECT = 0,
    FT8_CORE_WIN_HANN = 1,
    FT8_CORE_WIN_HAMMING = 2,
    FT8_CORE_WIN_BLACKMAN = 3,
    FT8_CORE_WIN_BLACKMAN_HARRIS = 4,
} ft8_core_window_t;

typedef enum {
    FT8_CORE_AVG_OFF = 0,
    FT8_CORE_AVG_EMA_05 = 1,
    FT8_CORE_AVG_EMA_025 = 2,
} ft8_core_avg_t;

typedef struct {
    int32_t snr;
    float time_sec;        ///< Waterfall coordinate for ft8_core_decoder_subtract.
    float time_offset_sec; ///< DT relative to the nominal FT8 start 0.5 s into the UTC slot.
    float freq_hz;
    int32_t score;
    uint16_t message_hash;
    uint8_t i3;
    uint8_t n3;
    uint8_t payload[FT8_CORE_PAYLOAD_BYTES];
    uint8_t a91[FT8_CORE_A91_BYTES];
    int32_t report;
    int32_t rtty_tu;
    int32_t r_flag;
    int32_t eu_serial;
    uint32_t call_from_hash10;
    uint32_t call_from_hash12;
    uint32_t call_from_hash22;
    uint32_t call_to_hash10;
    uint32_t call_to_hash12;
    uint32_t call_to_hash22;
    char callsign_from[24];
    char callsign_to[24];
    char extra_info[64];
    char maiden_grid[8];
    char rtty_state[8];
    char arrl_class[4];
    char arrl_rac[8];
    char dx_call_to2[24];
} ft8_core_decoded_t;

typedef struct ft8_core_decoder ft8_core_decoder_t;
typedef struct ft8_core_spectrum ft8_core_spectrum_t;
typedef struct ft8_core_decimator ft8_core_decimator_t;
typedef struct ft8_core_resampler ft8_core_resampler_t;

// --- Callsign hashing & grid validation ------------------------------------

uint32_t ft8_core_hash22(const char* callsign);
uint32_t ft8_core_hash12(const char* callsign);
uint32_t ft8_core_hash10(const char* callsign);
bool ft8_core_looks_like_grid(const char* text);

// --- FT8 packing, encoding & GFSK synthesis --------------------------------

/// Return zero on success, or a negative value if the complete message cannot be represented.
int ft8_core_pack77(const char* message, uint8_t payload_out[FT8_CORE_PAYLOAD_BYTES]);
/// Force the free-text format. Return zero on success or a negative value for invalid text.
int ft8_core_pack_free_text(const char* text, uint8_t payload_out[FT8_CORE_PAYLOAD_BYTES]);
void ft8_core_add_crc(const uint8_t payload[FT8_CORE_PAYLOAD_BYTES],
                      uint8_t a91_out[FT8_CORE_A91_BYTES]);
void ft8_core_encode_tones(const uint8_t payload[FT8_CORE_PAYLOAD_BYTES],
                           uint8_t tones_out[FT8_CORE_NUM_TONES]);
int ft8_core_waveform_sample_count(int sample_rate);
/// Returns the full sample count on success, zero on failure.
int ft8_core_synth_gfsk(const uint8_t tones[FT8_CORE_NUM_TONES],
                        float freq_hz, int sample_rate,
                        float* signal_out, int signal_cap);
/// Returns the full sample count on success, zero on failure. No partial PCM is emitted.
int ft8_core_synth_gfsk_pcm16(const uint8_t tones[FT8_CORE_NUM_TONES],
                              float freq_hz, int sample_rate,
                              float amplitude, int16_t* pcm_out, int pcm_cap);

// --- FT8 multi-pass decoder (per-session isolated state) -------------------

ft8_core_decoder_t* ft8_core_decoder_create(int sample_rate, int max_samples,
                                            int min_freq_hz, int max_freq_hz);
void ft8_core_decoder_destroy(ft8_core_decoder_t* dec);
void ft8_core_decoder_seed_callsign(ft8_core_decoder_t* dec, const char* callsign);
void ft8_core_decoder_clear_xslot(ft8_core_decoder_t* dec);
void ft8_core_decoder_reset(ft8_core_decoder_t* dec, int64_t utc_ms);
int ft8_core_decoder_feed_float(ft8_core_decoder_t* dec, const float* samples, int count);
int ft8_core_decoder_feed_int16(ft8_core_decoder_t* dec, const int16_t* samples, int count);
void ft8_core_decoder_set_deep(ft8_core_decoder_t* dec, bool deep);
int ft8_core_decoder_find_sync(ft8_core_decoder_t* dec);
bool ft8_core_decoder_analyze(ft8_core_decoder_t* dec, int candidate_idx,
                              ft8_core_decoded_t* out);
bool ft8_core_decoder_subtract(ft8_core_decoder_t* dec,
                               const uint8_t a91[FT8_CORE_A91_BYTES],
                               float freq_hz, float time_sec);

// --- FFT spectrum / waterfall display --------------------------------------

ft8_core_spectrum_t* ft8_core_spectrum_create(int window_type, int avg_mode);
void ft8_core_spectrum_destroy(ft8_core_spectrum_t* spec);
void ft8_core_spectrum_set_params(ft8_core_spectrum_t* spec, int window_type, int avg_mode);
void ft8_core_spectrum_reset(ft8_core_spectrum_t* spec);
int ft8_core_spectrum_compute_float(ft8_core_spectrum_t* spec, const float* input, int n_samples,
                                    int32_t* out_bins, int out_cap, bool denoise);
int ft8_core_spectrum_compute_int16(ft8_core_spectrum_t* spec, const int16_t* input, int n_samples,
                                    int32_t* out_bins, int out_cap, bool denoise);

// --- Audio resampling (48 kHz <-> 12 kHz, Blackman-sinc FIR / polyphase) ---

int ft8_core_decimation_ratio(int input_rate, int target_rate);
ft8_core_decimator_t* ft8_core_decimator_create(int ratio, int taps_per_ratio);
void ft8_core_decimator_destroy(ft8_core_decimator_t* dec);
void ft8_core_decimator_reset(ft8_core_decimator_t* dec);
int ft8_core_decimator_num_taps(const ft8_core_decimator_t* dec);
int ft8_core_decimator_process_float(ft8_core_decimator_t* dec, const float* in, int n_in,
                                     float* out, int out_cap);
int ft8_core_decimator_process_int16(ft8_core_decimator_t* dec, const int16_t* in, int n_in,
                                     float* out, int out_cap);

ft8_core_resampler_t* ft8_core_resampler_create(int in_rate, int out_rate, int taps_per_phase);
void ft8_core_resampler_destroy(ft8_core_resampler_t* rs);
void ft8_core_resampler_reset(ft8_core_resampler_t* rs);
int ft8_core_resampler_num_taps(const ft8_core_resampler_t* rs);
int ft8_core_resampler_max_output(const ft8_core_resampler_t* rs, int n_in);
int ft8_core_resampler_process_float(ft8_core_resampler_t* rs, const float* in, int n_in,
                                     float* out, int out_cap);

int ft8_core_resample_oneshot_len(int n_in, int from_rate, int to_rate);
int ft8_core_resample_oneshot_float(const float* in, int n_in, int from_rate, int to_rate,
                                    float* out, int out_cap);

#ifdef __cplusplus
}
#endif

#endif // USB_MOBILE_FT8_CORE_H

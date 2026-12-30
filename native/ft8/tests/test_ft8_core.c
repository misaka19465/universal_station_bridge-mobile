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

#include <assert.h>
#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "common/wave.h"
#include "ft8/message.h"
#include "ft8_core.h"

#ifndef M_PI
#define M_PI 3.14159265358979323846
#endif

#ifdef TEST_ALLOC_FAILURE
static int fail_after = -1;
void* __real_malloc(size_t);
void* __real_calloc(size_t, size_t);

void* __wrap_malloc(size_t bytes)
{
    return fail_after >= 0 && fail_after-- == 0 ? NULL : __real_malloc(bytes);
}

void* __wrap_calloc(size_t count, size_t size)
{
    return fail_after >= 0 && fail_after-- == 0 ? NULL : __real_calloc(count, size);
}

static void test_synthesis_allocation_failure(void)
{
    const uint8_t tones[FT8_CORE_NUM_TONES] = { 0 };
    const int count = ft8_core_waveform_sample_count(12000);
    float* signal = malloc(count * sizeof(*signal));
    int16_t* pcm = malloc(count * sizeof(*pcm));
    assert(signal && pcm);
    for (int i = 0; i < 2; ++i)
    {
        signal[0] = 7.0f;
        fail_after = i;
        assert(ft8_core_synth_gfsk(tones, 1000, 12000, signal, count) == 0);
        assert(signal[0] == 7.0f);
    }
    for (int i = 0; i < 3; ++i)
    {
        pcm[0] = 123;
        fail_after = i;
        assert(ft8_core_synth_gfsk_pcm16(tones, 1000, 12000, 0.8f, pcm, count) == 0);
        assert(pcm[0] == 123);
    }
    fail_after = -1;
    free(signal);
    free(pcm);
}

static void test_decoder_allocation_failure(void)
{
    for (int i = 0; i < 32; ++i)
    {
        fail_after = i;
        ft8_core_decoder_t* dec = ft8_core_decoder_create(12000, 180000, 200, 3000);
        int remaining = fail_after;
        fail_after = -1;
        if (remaining >= 0)
        {
            assert(dec && i >= 7);
            ft8_core_decoder_destroy(dec);
            return;
        }
        assert(dec == NULL);
    }
    assert(false);
}
#endif

static void test_hashes_and_grid(void)
{
    uint32_t h22 = ft8_core_hash22("BG5GEB");
    assert(h22 == ft8_core_hash22("bg5geb"));
    assert(ft8_core_hash12("BG5GEB") == (h22 >> 10));
    assert(ft8_core_hash10("BG5GEB") == (h22 >> 12));
    assert(ft8_core_hash22("") == 0);
    assert(ft8_core_hash22(NULL) == 0);

    // Compound callsign hash consistency
    uint32_t c22 = ft8_core_hash22("SV8/DM5HF");
    assert(c22 != 0);
    assert(ft8_core_hash12("SV8/DM5HF") == (c22 >> 10));

    // Grid check must accept valid grids and explicitly reject RR73
    assert(ft8_core_looks_like_grid("PM01"));
    assert(ft8_core_looks_like_grid("FN31"));
    assert(!ft8_core_looks_like_grid("RR73"));
    assert(!ft8_core_looks_like_grid("RRR"));
    assert(!ft8_core_looks_like_grid("-12"));
    assert(!ft8_core_looks_like_grid("SS00"));
    assert(!ft8_core_looks_like_grid(NULL));
    printf("PASS test_hashes_and_grid\n");
}

static bool lookup_long_call(ftx_callsign_hash_type_e type, uint32_t hash, char* call)
{
    strcpy(call, "AB1CDE/XYZ1");
    return true;
}

static void test_bounded_message_decode(void)
{
    char text[FTX_MAX_MESSAGE_LENGTH];
    ftx_message_t msg = { .payload = { 0x01, 0, 0, 0, 0, 0, 0, 0, 0, 0x80 } };
    // Reserved n28 token in the first callsign of types 0.2 and 0.6.
    for (int bit = 0; bit <= 1; ++bit)
    {
        msg.payload[8] = bit;
        strcpy(text, "previous");
        assert(ftx_message_decode(&msg, NULL, text) == FTX_MESSAGE_RC_ERROR_CALLSIGN1);
        assert(text[0] == '\0');
    }
    msg.payload[0] = 0;
    msg.payload[4] = 0x10;
    assert(ftx_message_decode(&msg, NULL, text) == FTX_MESSAGE_RC_ERROR_CALLSIGN2);
    assert(text[0] == '\0');

    // Both n28 fields are inside the hashed callsign range. The fox also resolves to 11 characters.
    ftx_callsign_hash_interface_t hash_if = { lookup_long_call, NULL };
    msg = (ftx_message_t){ .payload = { 0x02, 0, 0, 0, 0x20, 0, 0, 0, 0, 0x40 } };
    assert(ftx_message_decode(&msg, &hash_if, text) == FTX_MESSAGE_RC_OK);
    assert(strcmp(text, "<AB1CDE/XYZ1> RR73; <AB1CDE/XYZ1> <AB1CDE/XYZ1> -30") == 0);
    msg.payload[3] = 0x08;
    msg.payload[4] = 0;
    msg.payload[9] = 0x80;
    assert(ftx_message_decode(&msg, &hash_if, text) == FTX_MESSAGE_RC_OK);
    assert(strcmp(text, "<AB1CDE/XYZ1>/P 520000 AA00AA") == 0);
    printf("PASS test_bounded_message_decode\n");
}

static void test_pack77_complete_input(void)
{
    const char* valid[] = {
        "CQ POTA BG5GEB PM01", "CQ DX Z33Z KN11", "CQ 003 BG5GEB PM01", "CQ SV8/DM5HF",
        "K1ABC BG5GEB -31", "K1ABC BG5GEB -32", "K1ABC BG5GEB R-50", "K1ABC BG5GEB +50",
        "K1ABC BG5GEB/P R PM01", "HELLO WORLD", "TNX 73 DE GEB", "ABCDEFGHIJKLM",
    };
    ftx_message_t msg;
    char text[FTX_MAX_MESSAGE_LENGTH];
    for (size_t i = 0; i < sizeof(valid) / sizeof(valid[0]); ++i)
    {
        assert(ft8_core_pack77(valid[i], msg.payload) == 0);
        assert(ftx_message_decode(&msg, NULL, text) == FTX_MESSAGE_RC_OK);
        assert(strcmp(text, valid[i]) == 0);
    }
    const char* invalid[] = {
        "", " ", "ABC!", "ABCDEFGHIJKLMN", "CQ", "CQ POTA", "CQ ABCDE BG5GEB PM01",
        "CQ BG5GEB PM01 EXTRA", "CQ BG5GEB PM0100", "CQ SV8/DM5HF PM01", "CQ AB1CDE/XYZ12",
        "K1ABC BG5GEB +51", "K1ABC BG5GEB R-51", "K1ABC BG5GEB R", "K1ABC BG5GEB -10X",
        "K1ABC/R BG5GEB/P RR73", "K1ABC/P BG5GEB/R 73", "W1AW K1AB ???",
    };
    for (size_t i = 0; i < sizeof(invalid) / sizeof(invalid[0]); ++i)
        assert(ft8_core_pack77(invalid[i], msg.payload) != 0);
    printf("PASS test_pack77_complete_input\n");
}

static void test_encode_and_roundtrip_12k_and_48k(void)
{
    uint8_t payload[FT8_CORE_PAYLOAD_BYTES];
    assert(ft8_core_pack77("CQ BG5GEB PM01", payload) == 0);

    uint8_t tones[FT8_CORE_NUM_TONES];
    ft8_core_encode_tones(payload, tones);
    for (int i = 0; i < FT8_CORE_NUM_TONES; ++i)
        assert(tones[i] < 8);

    // 12 kHz synthesis + decode
    int n12 = ft8_core_waveform_sample_count(FT8_CORE_SAMPLE_RATE);
    assert(n12 == 79 * 1920);
    float* slot12 = (float*)calloc(15 * FT8_CORE_SAMPLE_RATE, sizeof(float));
    assert(slot12 != NULL);
    int written = ft8_core_synth_gfsk(tones, 1500.0f, FT8_CORE_SAMPLE_RATE,
                                      slot12 + 6000, 15 * FT8_CORE_SAMPLE_RATE - 6000);
    assert(written == n12);

    ft8_core_decoder_t* dec = ft8_core_decoder_create(FT8_CORE_SAMPLE_RATE,
                                                      15 * FT8_CORE_SAMPLE_RATE, 100, 3500);
    assert(dec != NULL);
    ft8_core_decoder_reset(dec, 0);
    assert(ft8_core_decoder_feed_float(dec, slot12, 15 * FT8_CORE_SAMPLE_RATE) ==
           15 * FT8_CORE_SAMPLE_RATE);
    int nc = ft8_core_decoder_find_sync(dec);
    assert(nc > 0);

    bool found = false;
    for (int i = 0; i < nc; ++i)
    {
        ft8_core_decoded_t out;
        if (ft8_core_decoder_analyze(dec, i, &out))
        {
            if (strcmp(out.callsign_to, "CQ") == 0 &&
                strcmp(out.callsign_from, "BG5GEB") == 0 &&
                strcmp(out.extra_info, "PM01") == 0)
            {
                assert(strcmp(out.maiden_grid, "PM01") == 0);
                assert(fabsf(out.freq_hz - 1500.0f) < 3.0f);
                // Monitor STFT shifts waterfall time_sec forward by +0.20 s (2400 samples at 12 kHz)
                assert(fabsf(out.time_sec - 0.70f) < 0.15f);
                assert(fabsf(out.time_offset_sec) < 0.05f);
                found = true;
                break;
            }
        }
    }
    assert(found);

    // 48 kHz PCM16 synthesis -> streaming FIR 48k->12k decimation -> decode
    int n48 = ft8_core_waveform_sample_count(FT8_CORE_USB_SAMPLE_RATE);
    assert(n48 == 79 * 7680);
    int16_t* slot48 = (int16_t*)calloc(15 * FT8_CORE_USB_SAMPLE_RATE, sizeof(int16_t));
    assert(slot48 != NULL);
    int w48 = ft8_core_synth_gfsk_pcm16(tones, 1750.0f, FT8_CORE_USB_SAMPLE_RATE, 0.5f,
                                        slot48 + 24000, 15 * FT8_CORE_USB_SAMPLE_RATE - 24000);
    assert(w48 == n48);

    ft8_core_decimator_t* decim = ft8_core_decimator_create(4, 8);
    assert(decim != NULL);
    assert(ft8_core_decimator_num_taps(decim) == 65);
    memset(slot12, 0, (size_t)(15 * FT8_CORE_SAMPLE_RATE) * sizeof(float));
    int total_out = 0;
    for (int pos = 0; pos < 15 * FT8_CORE_USB_SAMPLE_RATE; pos += 480)
    {
        int got = ft8_core_decimator_process_int16(
            decim, slot48 + pos, 480, slot12 + total_out,
            15 * FT8_CORE_SAMPLE_RATE - total_out);
        total_out += got;
    }
    assert(total_out == 15 * FT8_CORE_SAMPLE_RATE);

    ft8_core_decoder_reset(dec, 30000);
    ft8_core_decoder_feed_float(dec, slot12, total_out);
    nc = ft8_core_decoder_find_sync(dec);
    bool found48 = false;
    for (int i = 0; i < nc; ++i)
    {
        ft8_core_decoded_t out;
        if (ft8_core_decoder_analyze(dec, i, &out))
        {
            if (strcmp(out.callsign_to, "CQ") == 0 &&
                strcmp(out.callsign_from, "BG5GEB") == 0 &&
                strcmp(out.extra_info, "PM01") == 0)
            {
                assert(fabsf(out.freq_hz - 1750.0f) < 3.0f);
                found48 = true;
                break;
            }
        }
    }
    assert(found48);

    // One-shot polyphase 12k -> 48k upsample -> decimate -> decode
    float* up48 = (float*)calloc(15 * FT8_CORE_USB_SAMPLE_RATE, sizeof(float));
    assert(up48 != NULL);
    int exp_up = ft8_core_resample_oneshot_len(n12, FT8_CORE_SAMPLE_RATE, FT8_CORE_USB_SAMPLE_RATE);
    assert(exp_up == n48);
    float* tx12 = (float*)calloc((size_t)n12, sizeof(float));
    assert(tx12 != NULL);
    assert(ft8_core_synth_gfsk(tones, 1200.0f, FT8_CORE_SAMPLE_RATE, tx12, n12) == n12);
    int got_up = ft8_core_resample_oneshot_float(
        tx12, n12, FT8_CORE_SAMPLE_RATE, FT8_CORE_USB_SAMPLE_RATE, up48 + 24000, n48);
    assert(got_up == n48);

    ft8_core_decimator_reset(decim);
    int out2 = ft8_core_decimator_process_float(decim, up48, 15 * FT8_CORE_USB_SAMPLE_RATE,
                                                slot12, 15 * FT8_CORE_SAMPLE_RATE);
    assert(out2 == 15 * FT8_CORE_SAMPLE_RATE);
    ft8_core_decoder_reset(dec, 60000);
    ft8_core_decoder_feed_float(dec, slot12, out2);
    nc = ft8_core_decoder_find_sync(dec);
    bool found_up = false;
    for (int i = 0; i < nc; ++i)
    {
        ft8_core_decoded_t out;
        if (ft8_core_decoder_analyze(dec, i, &out))
        {
            if (strcmp(out.callsign_from, "BG5GEB") == 0 && fabsf(out.freq_hz - 1200.0f) < 3.0f)
            {
                found_up = true;
                break;
            }
        }
    }
    assert(found_up);

    free(tx12);
    free(up48);
    free(slot48);
    free(slot12);
    ft8_core_decimator_destroy(decim);
    ft8_core_decoder_destroy(dec);
    printf("PASS test_encode_and_roundtrip_12k_and_48k\n");
}

static void test_compound_call_seed_and_hash_recovery(void)
{
    uint8_t payload[FT8_CORE_PAYLOAD_BYTES];
    // Standard frame with compound callsign: <SV8/DM5HF> W1AW FN31 -> 22-bit hash in call_to
    assert(ft8_core_pack77("SV8/DM5HF W1AW FN31", payload) == 0);
    uint8_t tones[FT8_CORE_NUM_TONES];
    ft8_core_encode_tones(payload, tones);

    float* slot12 = (float*)calloc(15 * FT8_CORE_SAMPLE_RATE, sizeof(float));
    assert(slot12 != NULL);
    ft8_core_synth_gfsk(tones, 1400.0f, FT8_CORE_SAMPLE_RATE, slot12 + 6000,
                        15 * FT8_CORE_SAMPLE_RATE - 6000);

    // Unseeded decoder: returns "<...>" plus recovered 22-bit hash
    ft8_core_decoder_t* unseeded = ft8_core_decoder_create(FT8_CORE_SAMPLE_RATE,
                                                           15 * FT8_CORE_SAMPLE_RATE, 100, 3500);
    ft8_core_decoder_reset(unseeded, 0);
    ft8_core_decoder_feed_float(unseeded, slot12, 15 * FT8_CORE_SAMPLE_RATE);
    int nc = ft8_core_decoder_find_sync(unseeded);
    bool got_hash = false;
    for (int i = 0; i < nc; ++i)
    {
        ft8_core_decoded_t out;
        if (ft8_core_decoder_analyze(unseeded, i, &out))
        {
            if (strcmp(out.callsign_from, "W1AW") == 0)
            {
                assert(strcmp(out.callsign_to, "<...>") == 0);
                assert(out.call_to_hash22 == ft8_core_hash22("SV8/DM5HF"));
                got_hash = true;
                break;
            }
        }
    }
    assert(got_hash);
    ft8_core_decoder_destroy(unseeded);

    // Seeded decoder: resolves "<SV8/DM5HF>" directly
    ft8_core_decoder_t* seeded = ft8_core_decoder_create(FT8_CORE_SAMPLE_RATE,
                                                         15 * FT8_CORE_SAMPLE_RATE, 100, 3500);
    ft8_core_decoder_seed_callsign(seeded, "SV8/DM5HF");
    ft8_core_decoder_reset(seeded, 0);
    ft8_core_decoder_feed_float(seeded, slot12, 15 * FT8_CORE_SAMPLE_RATE);
    nc = ft8_core_decoder_find_sync(seeded);
    bool resolved = false;
    for (int i = 0; i < nc; ++i)
    {
        ft8_core_decoded_t out;
        if (ft8_core_decoder_analyze(seeded, i, &out))
        {
            if (strcmp(out.callsign_from, "W1AW") == 0 &&
                strcmp(out.callsign_to, "<SV8/DM5HF>") == 0)
            {
                resolved = true;
                break;
            }
        }
    }
    assert(resolved);
    ft8_core_decoder_destroy(seeded);
    free(slot12);
    printf("PASS test_compound_call_seed_and_hash_recovery\n");
}

static void test_spectrum_fft_display(void)
{
    ft8_core_spectrum_t* spec = ft8_core_spectrum_create(FT8_CORE_WIN_HANN, FT8_CORE_AVG_OFF);
    assert(spec != NULL);

    const int n = 1920; // 160 ms at 12 kHz -> 6.25 Hz/bin, 960 bins
    float samples[1920];
    uint32_t rng = 0x12345678u;
    for (int i = 0; i < n; ++i)
    {
        rng = rng * 1664525u + 1013904223u;
        float noise = ((float)(rng & 0xFFFFu) / 32768.0f - 1.0f) * 0.005f;
        samples[i] = 0.5f * sinf(2.0f * (float)M_PI * 1500.0f * (float)i / 12000.0f) + noise;
    }

    int32_t raw_bins[960];
    int32_t denoise_bins[960];
    assert(ft8_core_spectrum_compute_float(spec, samples, n, raw_bins, 960, false) == 960);
    assert(ft8_core_spectrum_compute_float(spec, samples, n, denoise_bins, 960, true) == 960);

    // 1500 Hz / 6.25 Hz = bin 240
    for (int i = 0; i < 960; ++i)
    {
        assert(raw_bins[i] >= 0 && raw_bins[i] <= 255);
        assert(denoise_bins[i] >= 0 && denoise_bins[i] <= 255);
    }
    assert(raw_bins[240] == 255);
    assert(denoise_bins[240] >= 200);
    // Noise floor far from tone is ~40 in raw mode and near 0 in denoise mode
    int64_t raw_floor = 0, denoise_floor = 0;
    for (int i = 50; i < 150; ++i)
    {
        raw_floor += raw_bins[i];
        denoise_floor += denoise_bins[i];
    }
    assert(raw_floor / 100 >= 25 && raw_floor / 100 <= 65);
    assert(denoise_floor < raw_floor);

    // EMA averaging smooths subsequent frame
    ft8_core_spectrum_set_params(spec, FT8_CORE_WIN_HANN, FT8_CORE_AVG_EMA_05);
    assert(ft8_core_spectrum_compute_float(spec, samples, n, raw_bins, 960, false) == 960);
    assert(raw_bins[240] == 255);

    ft8_core_spectrum_destroy(spec);
    printf("PASS test_spectrum_fft_display\n");
}

static void test_on_air_wav_multipass_deep_decode(const char* wav_path)
{
    int sample_rate = 12000;
    int num_samples = 16 * 12000;
    float* signal = (float*)calloc((size_t)num_samples, sizeof(float));
    assert(signal != NULL);
    int rc = load_wav(signal, &num_samples, &sample_rate, wav_path);
    assert(rc == 0);
    assert(sample_rate == 12000);

    ft8_core_decoder_t* dec = ft8_core_decoder_create(sample_rate, num_samples, 100, 3500);
    assert(dec != NULL);
    ft8_core_decoder_reset(dec, 0);
    ft8_core_decoder_feed_float(dec, signal, num_samples);

    // Run fast pass + deep pass + subtract-and-redecode loop (same as FT8AF)
    uint8_t seen_payloads[128][FT8_CORE_PAYLOAD_BYTES];
    int seen_count = 0;

    for (int pass = 0; pass < 6; ++pass)
    {
        ft8_core_decoder_set_deep(dec, pass > 0);
        int nc = ft8_core_decoder_find_sync(dec);
        int new_in_pass = 0;
        ft8_core_decoded_t pass_msgs[64];
        int pass_count = 0;

        for (int i = 0; i < nc; ++i)
        {
            ft8_core_decoded_t msg;
            if (!ft8_core_decoder_analyze(dec, i, &msg))
                continue;
            bool dup = false;
            for (int k = 0; k < seen_count; ++k)
            {
                if (memcmp(seen_payloads[k], msg.payload, FT8_CORE_PAYLOAD_BYTES) == 0)
                {
                    dup = true;
                    break;
                }
            }
            if (!dup && seen_count < 128)
            {
                memcpy(seen_payloads[seen_count++], msg.payload, FT8_CORE_PAYLOAD_BYTES);
                new_in_pass++;
                if (pass_count < 64)
                    pass_msgs[pass_count++] = msg;
            }
        }
        if (pass >= 1)
        {
            for (int k = 0; k < pass_count; ++k)
                ft8_core_decoder_subtract(dec, pass_msgs[k].a91, pass_msgs[k].freq_hz, pass_msgs[k].time_sec);
            if (pass >= 2 && new_in_pass == 0)
                break;
        }
    }

    printf("PASS test_on_air_wav_multipass_deep_decode: decoded %d unique messages from %s\n",
           seen_count, wav_path);
    // websdr_test1 floor in FT8AF floors.txt is 15 matched truth decodes
    assert(seen_count >= 15);

    ft8_core_decoder_destroy(dec);
    free(signal);
}

int main(int argc, char** argv)
{
#ifdef TEST_ALLOC_FAILURE
    test_decoder_allocation_failure();
    test_synthesis_allocation_failure();
#endif
    test_hashes_and_grid();
    test_bounded_message_decode();
    test_pack77_complete_input();
    test_encode_and_roundtrip_12k_and_48k();
    test_compound_call_seed_and_hash_recovery();
    test_spectrum_fft_display();
    if (argc > 1)
        test_on_air_wav_multipass_deep_decode(argv[1]);
    return 0;
}

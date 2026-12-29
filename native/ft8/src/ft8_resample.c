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

// Pure-C99 ports of FT8AF's Blackman-windowed-sinc FIR decimator
// (fir_decimator.h), polyphase rational resampler (rational_resampler.h),
// and group-delay-compensated one-shot resampler (TxUpsampler.java).

#include "ft8_core.h"

#include <limits.h>
#include <math.h>
#include <stdlib.h>
#include <string.h>

#ifndef M_PI
#define M_PI 3.14159265358979323846
#endif

static int gcd_int(int a, int b)
{
    while (b != 0)
    {
        int t = a % b;
        a = b;
        b = t;
    }
    return a;
}

// ---------------------------------------------------------------------------
// Fixed-ratio Blackman-windowed-sinc FIR decimator (e.g. 48 kHz -> 12 kHz)
// ---------------------------------------------------------------------------

struct ft8_core_decimator
{
    int ratio;
    int num_taps;
    float* kernel;
    float* history;
    int pos;
    int phase;
};

int ft8_core_decimation_ratio(int input_rate, int target_rate)
{
    if (target_rate <= 0 || input_rate < target_rate)
        return 1;
    return input_rate / target_rate;
}

ft8_core_decimator_t* ft8_core_decimator_create(int ratio, int taps_per_ratio)
{
    if (ratio < 1)
        ratio = 1;
    if (taps_per_ratio < 1)
        taps_per_ratio = 8;

    int num_taps = 2 * taps_per_ratio * ratio + 1;
    int M = num_taps - 1;
    double fc = 0.45 / (double)ratio;

    ft8_core_decimator_t* dec = (ft8_core_decimator_t*)calloc(1, sizeof(ft8_core_decimator_t));
    if (!dec)
        return NULL;
    dec->kernel = (float*)malloc((size_t)num_taps * sizeof(float));
    dec->history = (float*)calloc((size_t)num_taps, sizeof(float));
    if (!dec->kernel || !dec->history)
    {
        free(dec->kernel);
        free(dec->history);
        free(dec);
        return NULL;
    }

    dec->ratio = ratio;
    dec->num_taps = num_taps;

    double sum = 0.0;
    for (int k = 0; k < num_taps; ++k)
    {
        double m = (double)k - (double)M / 2.0;
        double sinc = (fabs(m) < 1e-9) ? (2.0 * fc) : (sin(2.0 * M_PI * fc * m) / (M_PI * m));
        double w = 0.42 - 0.5 * cos(2.0 * M_PI * (double)k / (double)M)
                   + 0.08 * cos(4.0 * M_PI * (double)k / (double)M);
        double h = sinc * w;
        dec->kernel[k] = (float)h;
        sum += h;
    }

    float norm = (sum > 1e-12) ? (float)(1.0 / sum) : 1.0f;
    for (int k = 0; k < num_taps; ++k)
        dec->kernel[k] *= norm;

    return dec;
}

void ft8_core_decimator_destroy(ft8_core_decimator_t* dec)
{
    if (!dec)
        return;
    free(dec->kernel);
    free(dec->history);
    free(dec);
}

void ft8_core_decimator_reset(ft8_core_decimator_t* dec)
{
    if (!dec)
        return;
    memset(dec->history, 0, (size_t)dec->num_taps * sizeof(float));
    dec->pos = 0;
    dec->phase = 0;
}

int ft8_core_decimator_num_taps(const ft8_core_decimator_t* dec)
{
    return dec ? dec->num_taps : 0;
}

static float decimator_dot(const ft8_core_decimator_t* dec)
{
    const int N = dec->num_taps;
    float acc = 0.0f;
    int idx = dec->pos;
    for (int k = 0; k < N; ++k)
    {
        acc += dec->history[idx] * dec->kernel[k];
        idx = (idx + 1 == N) ? 0 : idx + 1;
    }
    return acc;
}

int ft8_core_decimator_process_float(ft8_core_decimator_t* dec, const float* in, int n_in,
                                     float* out, int out_cap)
{
    if (!dec || !in || !out || n_in <= 0 || out_cap <= 0)
        return 0;
    const int N = dec->num_taps;
    int written = 0;
    for (int i = 0; i < n_in; ++i)
    {
        dec->history[dec->pos] = in[i];
        dec->pos = (dec->pos + 1 == N) ? 0 : dec->pos + 1;
        if (++dec->phase >= dec->ratio)
        {
            dec->phase = 0;
            if (written < out_cap)
                out[written++] = decimator_dot(dec);
        }
    }
    return written;
}

int ft8_core_decimator_process_int16(ft8_core_decimator_t* dec, const int16_t* in, int n_in,
                                     float* out, int out_cap)
{
    if (!dec || !in || !out || n_in <= 0 || out_cap <= 0)
        return 0;
    const int N = dec->num_taps;
    int written = 0;
    for (int i = 0; i < n_in; ++i)
    {
        dec->history[dec->pos] = (float)in[i] / 32768.0f;
        dec->pos = (dec->pos + 1 == N) ? 0 : dec->pos + 1;
        if (++dec->phase >= dec->ratio)
        {
            dec->phase = 0;
            if (written < out_cap)
                out[written++] = decimator_dot(dec);
        }
    }
    return written;
}

// ---------------------------------------------------------------------------
// Polyphase rational L/M resampler
// ---------------------------------------------------------------------------

struct ft8_core_resampler
{
    int L;
    int M;
    int num_taps;
    int hist_len;
    float* kernel;
    float* history;
    int pos;
    int64_t in_count;
    int64_t next_t;
};

static ft8_core_resampler_t* resampler_create_lm(int L, int M, int taps_per_phase)
{
    if (L < 1)
        L = 1;
    if (M < 1)
        M = 1;
    if (taps_per_phase < 1)
        taps_per_phase = 8;

    int lm = (L > M) ? L : M;
    int num_taps = 2 * taps_per_phase * lm + 1;
    int mid = num_taps - 1;
    int hist_len = (num_taps - 1) / L + 2;
    double fc = 0.45 / (double)lm;

    ft8_core_resampler_t* rs = (ft8_core_resampler_t*)calloc(1, sizeof(ft8_core_resampler_t));
    if (!rs)
        return NULL;
    rs->kernel = (float*)malloc((size_t)num_taps * sizeof(float));
    rs->history = (float*)calloc((size_t)hist_len, sizeof(float));
    if (!rs->kernel || !rs->history)
    {
        free(rs->kernel);
        free(rs->history);
        free(rs);
        return NULL;
    }

    rs->L = L;
    rs->M = M;
    rs->num_taps = num_taps;
    rs->hist_len = hist_len;

    for (int k = 0; k < num_taps; ++k)
    {
        double m = (double)k - (double)mid / 2.0;
        double sinc = (fabs(m) < 1e-9) ? (2.0 * fc) : (sin(2.0 * M_PI * fc * m) / (M_PI * m));
        double w = 0.42 - 0.5 * cos(2.0 * M_PI * (double)k / (double)mid)
                   + 0.08 * cos(4.0 * M_PI * (double)k / (double)mid);
        rs->kernel[k] = (float)(sinc * w);
    }

    for (int p = 0; p < L; ++p)
    {
        double sum = 0.0;
        for (int k = p; k < num_taps; k += L)
            sum += rs->kernel[k];
        if (fabs(sum) < 1e-12)
            continue;
        float norm = (float)(1.0 / sum);
        for (int k = p; k < num_taps; k += L)
            rs->kernel[k] *= norm;
    }

    return rs;
}

ft8_core_resampler_t* ft8_core_resampler_create(int in_rate, int out_rate, int taps_per_phase)
{
    if (in_rate <= 0 || out_rate <= 0)
        return resampler_create_lm(1, 1, taps_per_phase);
    int g = gcd_int(out_rate, in_rate);
    return resampler_create_lm(out_rate / g, in_rate / g, taps_per_phase);
}

void ft8_core_resampler_destroy(ft8_core_resampler_t* rs)
{
    if (!rs)
        return;
    free(rs->kernel);
    free(rs->history);
    free(rs);
}

void ft8_core_resampler_reset(ft8_core_resampler_t* rs)
{
    if (!rs)
        return;
    memset(rs->history, 0, (size_t)rs->hist_len * sizeof(float));
    rs->pos = 0;
    rs->in_count = 0;
    rs->next_t = 0;
}

int ft8_core_resampler_num_taps(const ft8_core_resampler_t* rs)
{
    return rs ? rs->num_taps : 0;
}

int ft8_core_resampler_max_output(const ft8_core_resampler_t* rs, int n_in)
{
    if (!rs || n_in <= 0)
        return 0;
    int64_t total = ((int64_t)n_in * rs->L + rs->M - 1) / rs->M + 2;
    if (total > INT_MAX)
        return 0;
    return (int)total;
}

static float resampler_interpolate_at(const ft8_core_resampler_t* rs, int64_t t)
{
    const int N = rs->num_taps;
    const int L = rs->L;
    const int hist_len = rs->hist_len;
    int64_t j = t / L;
    int k = (int)(t - j * L);
    int back = (int)(rs->in_count - 1 - j);
    int idx = rs->pos - 1 - back;
    while (idx < 0)
        idx += hist_len;
    float acc = 0.0f;
    while (k < N && j >= 0 && back < hist_len)
    {
        acc += rs->history[idx] * rs->kernel[k];
        k += L;
        --j;
        ++back;
        idx = (idx == 0) ? (hist_len - 1) : (idx - 1);
    }
    return acc;
}

int ft8_core_resampler_process_float(ft8_core_resampler_t* rs, const float* in, int n_in,
                                     float* out, int out_cap)
{
    if (!rs || !in || !out || n_in <= 0 || out_cap <= 0)
        return 0;
    int written = 0;
    for (int i = 0; i < n_in; ++i)
    {
        rs->history[rs->pos] = in[i];
        rs->pos = (rs->pos + 1 == rs->hist_len) ? 0 : rs->pos + 1;
        ++rs->in_count;
        int64_t newest_t = (rs->in_count - 1) * (int64_t)rs->L;
        while (rs->next_t <= newest_t)
        {
            if (written < out_cap)
                out[written++] = resampler_interpolate_at(rs, rs->next_t);
            rs->next_t += rs->M;
        }
    }
    return written;
}

// ---------------------------------------------------------------------------
// Group-delay-compensated one-shot resampler (mirrors TxUpsampler.java)
// ---------------------------------------------------------------------------

int ft8_core_resample_oneshot_len(int n_in, int from_rate, int to_rate)
{
    if (n_in <= 0 || from_rate <= 0 || to_rate <= 0)
        return 0;
    if (from_rate == to_rate)
        return n_in;
    int g = gcd_int(to_rate, from_rate);
    int L = to_rate / g;
    int M = from_rate / g;
    int64_t out_len = ((int64_t)n_in * L) / M;
    if (out_len <= 0 || out_len > INT_MAX)
        return 0;
    return (int)out_len;
}

int ft8_core_resample_oneshot_float(const float* in, int n_in, int from_rate, int to_rate,
                                    float* out, int out_cap)
{
    if (!in || !out || n_in <= 0 || from_rate <= 0 || to_rate <= 0 || out_cap <= 0)
        return 0;
    if (from_rate == to_rate)
    {
        if (n_in > out_cap)
            return 0;
        memcpy(out, in, (size_t)n_in * sizeof(float));
        return n_in;
    }

    int target_len = ft8_core_resample_oneshot_len(n_in, from_rate, to_rate);
    if (target_len <= 0 || target_len > out_cap)
        return 0;

    int g = gcd_int(to_rate, from_rate);
    int L = to_rate / g;
    int M = from_rate / g;

    ft8_core_resampler_t* rs = resampler_create_lm(L, M, 8);
    if (!rs)
        return 0;

    int group_delay_out = (rs->num_taps - 1) / (2 * M);
    int flush_inputs = (int)ceil((double)group_delay_out * (double)M / (double)L) + 2;
    int fed_len = n_in + flush_inputs;
    int tmp_cap = ft8_core_resampler_max_output(rs, fed_len);

    float* fed = (float*)calloc((size_t)fed_len, sizeof(float));
    float* tmp = (float*)malloc((size_t)tmp_cap * sizeof(float));
    if (!fed || !tmp)
    {
        free(fed);
        free(tmp);
        ft8_core_resampler_destroy(rs);
        return 0;
    }

    memcpy(fed, in, (size_t)n_in * sizeof(float));
    int produced = ft8_core_resampler_process_float(rs, fed, fed_len, tmp, tmp_cap);

    memset(out, 0, (size_t)target_len * sizeof(float));
    int available = produced - group_delay_out;
    int copy_len = (available < target_len) ? available : target_len;
    if (copy_len > 0)
        memcpy(out, tmp + group_delay_out, (size_t)copy_len * sizeof(float));

    free(fed);
    free(tmp);
    ft8_core_resampler_destroy(rs);
    return target_len;
}

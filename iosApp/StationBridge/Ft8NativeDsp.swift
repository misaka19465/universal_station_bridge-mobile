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

import CFt8Core
import Foundation
import Shared

/// iOS native FT8 DSP backend backed by the shared C99 library (`native/ft8` / `CFt8Core`).
final class IosFt8Dsp: NSObject, Ft8Dsp, @unchecked Sendable {
  static let shared = IosFt8Dsp()

  func hash22(callsign: String) -> Int32 {
    Int32(bitPattern: callsign.withCString { ft8_core_hash22($0) })
  }

  func hash12(callsign: String) -> Int32 {
    Int32(bitPattern: callsign.withCString { ft8_core_hash12($0) })
  }

  func hash10(callsign: String) -> Int32 {
    Int32(bitPattern: callsign.withCString { ft8_core_hash10($0) })
  }

  func looksLikeGrid(text: String) -> Bool {
    text.withCString { ft8_core_looks_like_grid($0) }
  }

  func pack77(message: String) -> KotlinByteArray? {
    guard !message.utf8.contains(0) else { return nil }
    var payload = [UInt8](repeating: 0, count: Int(FT8_CORE_PAYLOAD_BYTES))
    let rc = message.withCString { cstr in
      payload.withUnsafeMutableBufferPointer { buf in
        ft8_core_pack77(cstr, buf.baseAddress)
      }
    }
    return rc == 0 ? Self.toKotlinByteArray(payload) : nil
  }

  func packFreeText(text: String) -> KotlinByteArray? {
    guard !text.utf8.contains(0) else { return nil }
    var payload = [UInt8](repeating: 0, count: Int(FT8_CORE_PAYLOAD_BYTES))
    let rc = text.withCString { cstr in
      payload.withUnsafeMutableBufferPointer { buf in
        ft8_core_pack_free_text(cstr, buf.baseAddress)
      }
    }
    return rc == 0 ? Self.toKotlinByteArray(payload) : nil
  }

  func addCrc(payload: KotlinByteArray) -> KotlinByteArray {
    let input = Self.fromKotlinByteArray(payload, minCount: Int(FT8_CORE_PAYLOAD_BYTES))
    var a91 = [UInt8](repeating: 0, count: Int(FT8_CORE_A91_BYTES))
    input.withUnsafeBufferPointer { inBuf in
      a91.withUnsafeMutableBufferPointer { outBuf in
        ft8_core_add_crc(inBuf.baseAddress, outBuf.baseAddress)
      }
    }
    return Self.toKotlinByteArray(a91)
  }

  func encodeTones(payload: KotlinByteArray) -> KotlinByteArray {
    let input = Self.fromKotlinByteArray(payload, minCount: Int(FT8_CORE_PAYLOAD_BYTES))
    var tones = [UInt8](repeating: 0, count: Int(FT8_CORE_NUM_TONES))
    input.withUnsafeBufferPointer { inBuf in
      tones.withUnsafeMutableBufferPointer { outBuf in
        ft8_core_encode_tones(inBuf.baseAddress, outBuf.baseAddress)
      }
    }
    return Self.toKotlinByteArray(tones)
  }

  func waveformSampleCount(sampleRate: Int32) -> Int32 {
    ft8_core_waveform_sample_count(sampleRate)
  }

  func synthGfsk(tones: KotlinByteArray, freqHz: Float, sampleRate: Int32) -> KotlinFloatArray {
    let len = Int(ft8_core_waveform_sample_count(sampleRate))
    guard len > 0 else { return KotlinFloatArray(size: 0) }
    let toneBytes = Self.fromKotlinByteArray(tones, minCount: Int(FT8_CORE_NUM_TONES))
    var out = [Float](repeating: 0, count: len)
    let written = Int(
      toneBytes.withUnsafeBufferPointer { tBuf in
        out.withUnsafeMutableBufferPointer { oBuf in
          ft8_core_synth_gfsk(tBuf.baseAddress, freqHz, sampleRate, oBuf.baseAddress, Int32(len))
        }
      }
    )
    return Self.toKotlinFloatArray(Array(out.prefix(max(0, written))))
  }

  func synthGfskPcm16(
    tones: KotlinByteArray,
    freqHz: Float,
    sampleRate: Int32,
    amplitude: Float
  ) -> KotlinShortArray {
    let len = Int(ft8_core_waveform_sample_count(sampleRate))
    guard len > 0 else { return KotlinShortArray(size: 0) }
    let toneBytes = Self.fromKotlinByteArray(tones, minCount: Int(FT8_CORE_NUM_TONES))
    var out = [Int16](repeating: 0, count: len)
    let written = Int(
      toneBytes.withUnsafeBufferPointer { tBuf in
        out.withUnsafeMutableBufferPointer { oBuf in
          ft8_core_synth_gfsk_pcm16(
            tBuf.baseAddress, freqHz, sampleRate, amplitude, oBuf.baseAddress, Int32(len)
          )
        }
      }
    )
    return Self.toKotlinShortArray(Array(out.prefix(max(0, written))))
  }

  func createDecoder(
    sampleRate: Int32,
    maxSamples: Int32,
    minFreqHz: Int32,
    maxFreqHz: Int32
  ) -> (any Ft8NativeDecoder)? {
    IosFt8Decoder(
      sampleRate: sampleRate, maxSamples: maxSamples, minFreqHz: minFreqHz, maxFreqHz: maxFreqHz
    )
  }

  func createSpectrum(window: Ft8FftWindow, averaging: Ft8FftAveraging) -> (any Ft8NativeSpectrum)? {
    IosFt8Spectrum(window: window.nativeCode, averaging: averaging.nativeCode)
  }

  func createDecimator(ratio: Int32, tapsPerRatio: Int32) -> (any Ft8NativeDecimator)? {
    IosFt8Decimator(ratio: max(1, ratio), tapsPerRatio: tapsPerRatio)
  }

  func resampleOneshotLen(inputLength: Int32, fromRate: Int32, toRate: Int32) -> Int32 {
    ft8_core_resample_oneshot_len(inputLength, fromRate, toRate)
  }

  func resampleOneshotFloat(
    input: KotlinFloatArray,
    fromRate: Int32,
    toRate: Int32
  ) -> KotlinFloatArray {
    let src = Self.fromKotlinFloatArray(input, count: Int(input.size))
    let outLen = Int(ft8_core_resample_oneshot_len(Int32(src.count), fromRate, toRate))
    guard outLen > 0 else { return KotlinFloatArray(size: 0) }
    var out = [Float](repeating: 0, count: outLen)
    let written = Int(
      src.withUnsafeBufferPointer { inBuf in
        out.withUnsafeMutableBufferPointer { outBuf in
          ft8_core_resample_oneshot_float(
            inBuf.baseAddress, Int32(src.count), fromRate, toRate, outBuf.baseAddress, Int32(outLen)
          )
        }
      }
    )
    return Self.toKotlinFloatArray(Array(out.prefix(max(0, written))))
  }

  fileprivate static func fromKotlinByteArray(_ array: KotlinByteArray, minCount: Int = 0) -> [UInt8] {
    let n = Int(array.size)
    var result = [UInt8](repeating: 0, count: max(n, minCount))
    for i in 0..<n {
      result[i] = UInt8(bitPattern: array.get(index: Int32(i)))
    }
    return result
  }

  fileprivate static func toKotlinByteArray(_ bytes: [UInt8]) -> KotlinByteArray {
    let out = KotlinByteArray(size: Int32(bytes.count))
    for (i, b) in bytes.enumerated() {
      out.set(index: Int32(i), value: Int8(bitPattern: b))
    }
    return out
  }

  fileprivate static func fromKotlinFloatArray(_ array: KotlinFloatArray, count: Int) -> [Float] {
    let n = min(max(0, count), Int(array.size))
    var result = [Float](repeating: 0, count: n)
    for i in 0..<n {
      result[i] = array.get(index: Int32(i))
    }
    return result
  }

  fileprivate static func toKotlinFloatArray(_ values: [Float]) -> KotlinFloatArray {
    let out = KotlinFloatArray(size: Int32(values.count))
    for (i, v) in values.enumerated() {
      out.set(index: Int32(i), value: v)
    }
    return out
  }

  fileprivate static func fromKotlinShortArray(_ array: KotlinShortArray, count: Int) -> [Int16] {
    let n = min(max(0, count), Int(array.size))
    var result = [Int16](repeating: 0, count: n)
    for i in 0..<n {
      result[i] = array.get(index: Int32(i))
    }
    return result
  }

  fileprivate static func toKotlinShortArray(_ values: [Int16]) -> KotlinShortArray {
    let out = KotlinShortArray(size: Int32(values.count))
    for (i, v) in values.enumerated() {
      out.set(index: Int32(i), value: v)
    }
    return out
  }

  fileprivate static func toKotlinIntArray(_ values: [Int32]) -> KotlinIntArray {
    let out = KotlinIntArray(size: Int32(values.count))
    for (i, v) in values.enumerated() {
      out.set(index: Int32(i), value: v)
    }
    return out
  }

  fileprivate static func cString<T>(_ tuple: T) -> String {
    withUnsafeBytes(of: tuple) { raw in
      guard let base = raw.baseAddress else { return "" }
      return String(cString: base.assumingMemoryBound(to: CChar.self))
    }
  }

  fileprivate static func tupleBytes<T>(_ tuple: T, count: Int) -> [UInt8] {
    withUnsafeBytes(of: tuple) { raw in
      Array(raw.prefix(count))
    }
  }
}

private final class IosFt8Decoder: NSObject, Ft8NativeDecoder, @unchecked Sendable {
  private var handle: OpaquePointer?

  init?(sampleRate: Int32, maxSamples: Int32, minFreqHz: Int32, maxFreqHz: Int32) {
    handle = ft8_core_decoder_create(sampleRate, maxSamples, minFreqHz, maxFreqHz)
    guard handle != nil else { return nil }
  }

  deinit {
    close()
  }

  func seedCallsign(callsign: String) {
    guard let handle else { return }
    callsign.withCString { ft8_core_decoder_seed_callsign(handle, $0) }
  }

  func clearXslot() {
    guard let handle else { return }
    ft8_core_decoder_clear_xslot(handle)
  }

  func reset(utcMillis: Int64) {
    guard let handle else { return }
    ft8_core_decoder_reset(handle, utcMillis)
  }

  func feedFloat(samples: KotlinFloatArray, count: Int32) -> Int32 {
    guard let handle else { return 0 }
    let buf = IosFt8Dsp.fromKotlinFloatArray(samples, count: Int(count))
    guard !buf.isEmpty else { return 0 }
    return buf.withUnsafeBufferPointer { ft8_core_decoder_feed_float(handle, $0.baseAddress, Int32(buf.count)) }
  }

  func feedInt16(samples: KotlinShortArray, count: Int32) -> Int32 {
    guard let handle else { return 0 }
    let buf = IosFt8Dsp.fromKotlinShortArray(samples, count: Int(count))
    guard !buf.isEmpty else { return 0 }
    return buf.withUnsafeBufferPointer { ft8_core_decoder_feed_int16(handle, $0.baseAddress, Int32(buf.count)) }
  }

  func setDeep(deep: Bool) {
    guard let handle else { return }
    ft8_core_decoder_set_deep(handle, deep)
  }

  func findSync() -> Int32 {
    guard let handle else { return 0 }
    return ft8_core_decoder_find_sync(handle)
  }

  func analyze(candidateIndex: Int32) -> Ft8RawDecode? {
    guard let handle else { return nil }
    var out = ft8_core_decoded_t()
    guard ft8_core_decoder_analyze(handle, candidateIndex, &out) else { return nil }

    let payload = IosFt8Dsp.toKotlinByteArray(
      IosFt8Dsp.tupleBytes(out.payload, count: Int(FT8_CORE_PAYLOAD_BYTES))
    )
    let a91 = IosFt8Dsp.toKotlinByteArray(
      IosFt8Dsp.tupleBytes(out.a91, count: Int(FT8_CORE_A91_BYTES))
    )
    return Ft8RawDecode(
      snr: out.snr,
      timeSec: out.time_sec,
      timeOffsetSec: out.time_offset_sec,
      freqHz: out.freq_hz,
      score: out.score,
      messageHash: Int32(out.message_hash),
      i3: Int32(out.i3),
      n3: Int32(out.n3),
      report: out.report,
      payload: payload,
      a91: a91,
      rttyTu: out.rtty_tu,
      rFlag: out.r_flag,
      euSerial: out.eu_serial,
      callFromHash10: Int64(out.call_from_hash10),
      callFromHash12: Int64(out.call_from_hash12),
      callFromHash22: Int64(out.call_from_hash22),
      callToHash10: Int64(out.call_to_hash10),
      callToHash12: Int64(out.call_to_hash12),
      callToHash22: Int64(out.call_to_hash22),
      callsignFrom: IosFt8Dsp.cString(out.callsign_from),
      callsignTo: IosFt8Dsp.cString(out.callsign_to),
      extraInfo: IosFt8Dsp.cString(out.extra_info),
      maidenGrid: IosFt8Dsp.cString(out.maiden_grid),
      rttyState: IosFt8Dsp.cString(out.rtty_state),
      arrlClass: IosFt8Dsp.cString(out.arrl_class),
      arrlRac: IosFt8Dsp.cString(out.arrl_rac),
      dxCallTo2: IosFt8Dsp.cString(out.dx_call_to2)
    )
  }

  func subtract(a91: KotlinByteArray, freqHz: Float, timeSec: Float) -> Bool {
    guard let handle else { return false }
    let bytes = IosFt8Dsp.fromKotlinByteArray(a91, minCount: Int(FT8_CORE_A91_BYTES))
    return bytes.withUnsafeBufferPointer {
      ft8_core_decoder_subtract(handle, $0.baseAddress, freqHz, timeSec)
    }
  }

  func close() {
    if let handle {
      ft8_core_decoder_destroy(handle)
      self.handle = nil
    }
  }
}

private final class IosFt8Spectrum: NSObject, Ft8NativeSpectrum, @unchecked Sendable {
  private var handle: OpaquePointer?

  init?(window: Int32, averaging: Int32) {
    handle = ft8_core_spectrum_create(window, averaging)
    guard handle != nil else { return nil }
  }

  deinit {
    close()
  }

  func setParams(window: Ft8FftWindow, averaging: Ft8FftAveraging) {
    guard let handle else { return }
    ft8_core_spectrum_set_params(handle, window.nativeCode, averaging.nativeCode)
  }

  func reset() {
    guard let handle else { return }
    ft8_core_spectrum_reset(handle)
  }

  func computeFloat(samples: KotlinFloatArray, count: Int32, denoise: Bool) -> KotlinIntArray {
    guard let handle else { return KotlinIntArray(size: 0) }
    let input = IosFt8Dsp.fromKotlinFloatArray(samples, count: Int(count))
    let bins = input.count / 2
    guard bins > 0 else { return KotlinIntArray(size: 0) }
    var out = [Int32](repeating: 0, count: bins)
    let written = Int(
      input.withUnsafeBufferPointer { inBuf in
        out.withUnsafeMutableBufferPointer { outBuf in
          ft8_core_spectrum_compute_float(
            handle, inBuf.baseAddress, Int32(input.count), outBuf.baseAddress, Int32(bins), denoise
          )
        }
      }
    )
    return IosFt8Dsp.toKotlinIntArray(Array(out.prefix(max(0, written))))
  }

  func computeInt16(samples: KotlinShortArray, count: Int32, denoise: Bool) -> KotlinIntArray {
    guard let handle else { return KotlinIntArray(size: 0) }
    let input = IosFt8Dsp.fromKotlinShortArray(samples, count: Int(count))
    let bins = input.count / 2
    guard bins > 0 else { return KotlinIntArray(size: 0) }
    var out = [Int32](repeating: 0, count: bins)
    let written = Int(
      input.withUnsafeBufferPointer { inBuf in
        out.withUnsafeMutableBufferPointer { outBuf in
          ft8_core_spectrum_compute_int16(
            handle, inBuf.baseAddress, Int32(input.count), outBuf.baseAddress, Int32(bins), denoise
          )
        }
      }
    )
    return IosFt8Dsp.toKotlinIntArray(Array(out.prefix(max(0, written))))
  }

  func close() {
    if let handle {
      ft8_core_spectrum_destroy(handle)
      self.handle = nil
    }
  }
}

private final class IosFt8Decimator: NSObject, Ft8NativeDecimator, @unchecked Sendable {
  private var handle: OpaquePointer?
  private let ratio: Int

  init?(ratio: Int32, tapsPerRatio: Int32) {
    self.ratio = max(1, Int(ratio))
    handle = ft8_core_decimator_create(ratio, tapsPerRatio)
    guard handle != nil else { return nil }
  }

  deinit {
    close()
  }

  func reset() {
    guard let handle else { return }
    ft8_core_decimator_reset(handle)
  }

  func processInt16(samples: KotlinShortArray, count: Int32) -> KotlinFloatArray {
    guard let handle else { return KotlinFloatArray(size: 0) }
    let input = IosFt8Dsp.fromKotlinShortArray(samples, count: Int(count))
    guard !input.isEmpty else { return KotlinFloatArray(size: 0) }
    let cap = input.count / ratio + 2
    var out = [Float](repeating: 0, count: cap)
    let written = Int(
      input.withUnsafeBufferPointer { inBuf in
        out.withUnsafeMutableBufferPointer { outBuf in
          ft8_core_decimator_process_int16(
            handle, inBuf.baseAddress, Int32(input.count), outBuf.baseAddress, Int32(cap)
          )
        }
      }
    )
    return IosFt8Dsp.toKotlinFloatArray(Array(out.prefix(max(0, written))))
  }

  func processFloat(samples: KotlinFloatArray, count: Int32) -> KotlinFloatArray {
    guard let handle else { return KotlinFloatArray(size: 0) }
    let input = IosFt8Dsp.fromKotlinFloatArray(samples, count: Int(count))
    guard !input.isEmpty else { return KotlinFloatArray(size: 0) }
    let cap = input.count / ratio + 2
    var out = [Float](repeating: 0, count: cap)
    let written = Int(
      input.withUnsafeBufferPointer { inBuf in
        out.withUnsafeMutableBufferPointer { outBuf in
          ft8_core_decimator_process_float(
            handle, inBuf.baseAddress, Int32(input.count), outBuf.baseAddress, Int32(cap)
          )
        }
      }
    )
    return IosFt8Dsp.toKotlinFloatArray(Array(out.prefix(max(0, written))))
  }

  func close() {
    if let handle {
      ft8_core_decimator_destroy(handle)
      self.handle = nil
    }
  }
}

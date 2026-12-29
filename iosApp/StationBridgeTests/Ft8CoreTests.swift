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

import Shared
import XCTest
@testable import StationBridge

final class Ft8CoreTests: XCTestCase {
  override func setUp() {
    super.setUp()
    PlatformFt8Dsp.shared.register(dsp: IosFt8Dsp.shared)
  }

  func testHashesAndGridValidation() throws {
    let dsp = try XCTUnwrap(PlatformFt8Dsp.shared.current())
    let h22 = dsp.hash22(callsign: "BG5GEB")
    XCTAssertEqual(h22, dsp.hash22(callsign: "bg5geb"))
    XCTAssertEqual(dsp.hash12(callsign: "BG5GEB"), Int32(bitPattern: UInt32(bitPattern: h22) >> 10))
    XCTAssertEqual(dsp.hash10(callsign: "BG5GEB"), Int32(bitPattern: UInt32(bitPattern: h22) >> 12))
    XCTAssertTrue(dsp.looksLikeGrid(text: "PM01"))
    XCTAssertFalse(dsp.looksLikeGrid(text: "RR73"))
  }

  func test48kRoundTripThroughAudioPipelineAndSlotDecoder() throws {
    let dsp = try XCTUnwrap(PlatformFt8Dsp.shared.current())
    let txMessage = Ft8Message(
      utcMillis: 0,
      i3: 1,
      n3: 0,
      snr: Ft8Constants.shared.SNR_UNKNOWN,
      timeSec: 0,
      freqHz: 0,
      score: 0,
      messageHash: 0,
      callsignFrom: "BG5GEB",
      callsignTo: "CQ",
      modifier: "",
      extraInfo: "PM01",
      maidenGrid: "",
      report: Ft8Constants.shared.REPORT_NONE,
      rttyTu: 0,
      rFlag: 0,
      euSerial: 0,
      rttyState: "",
      arrlClass: "",
      arrlRac: "",
      dxCallTo2: "",
      callFromHash10: 0,
      callFromHash12: 0,
      callFromHash22: 0,
      callToHash10: 0,
      callToHash12: 0,
      callToHash22: 0,
      isWeakSignal: false,
      isOwnEcho: false,
      payload: KotlinByteArray(size: 0),
      a91: KotlinByteArray(size: 0)
    )
    let wave48k = try XCTUnwrap(
      Ft8MessagePacker.shared.encodeWaveform48kPcm16(
        message: txMessage, freqHz: 1750, dsp: dsp, amplitude: 0.6
      )
    )
    XCTAssertEqual(wave48k.size, 79 * 7680)

    let total48k = 15 * Int(Ft8Constants.shared.USB_SAMPLE_RATE)
    var slot48k = [Int16](repeating: 0, count: total48k)
    for i in 0..<Int(wave48k.size) {
      slot48k[24_000 + i] = wave48k.get(index: Int32(i))
    }

    let pipeline = Ft8AudioPipeline(
      dsp: dsp,
      window: .hann,
      averaging: .off,
      denoiseSpectrum: false,
      emitEarlyWindow: true
    )
    defer { pipeline.close() }

    var spectrumFrames = 0
    var fullSlot: Ft8CapturedSlot?
    let blockSize = 480
    for blockIdx in 0..<(total48k / blockSize) {
      let chunk = KotlinShortArray(size: Int32(blockSize))
      let base = blockIdx * blockSize
      for j in 0..<blockSize {
        chunk.set(index: Int32(j), value: slot48k[base + j])
      }
      let out = pipeline.pushPcm48k(
        stream: 1,
        index: Int64(blockIdx),
        receivedAtMillis: Int64(blockIdx * 10),
        samples48k: chunk
      )
      XCTAssertFalse(out.interrupted)
      spectrumFrames += out.spectrumFrames.count
      for captured in out.capturedSlots where captured.isFullSlot {
        fullSlot = captured
      }
    }

    XCTAssertGreaterThanOrEqual(spectrumFrames, 90)
    let slot = try XCTUnwrap(fullSlot)

    let decoder = Ft8SlotDecoder(
      dsp: dsp,
      hashMap: Ft8CallsignHashMap(),
      sampleRate: Ft8Constants.shared.SAMPLE_RATE,
      maxSamples: Ft8Constants.shared.SLOT_SECONDS * Ft8Constants.shared.SAMPLE_RATE,
      minFreqHz: Ft8Constants.shared.MIN_FREQ_HZ,
      maxFreqHz: Ft8Constants.shared.MAX_FREQ_HZ
    )
    defer { decoder.close() }

    let result = decoder.decodeSlot(
      samples: slot.samples12k,
      utcMillis: 0,
      depth: .deep,
      ownCallsign: "",
      maxSubtractPasses: 16,
      deepBudgetMillis: 5000,
      onPassDecoded: nil
    )
    let texts = result.messages.map { $0.formattedText(hashMap: decoder.hashMap, showWeakPrefix: false) }
    XCTAssertTrue(texts.contains("CQ BG5GEB PM01"), "Decoded: \(texts)")
  }

  func testOpenSourceLicensesIncludeFt8Components() {
    let names = OpenSourceLicenses.shared.iosComponents.map(\.name)
    XCTAssertTrue(names.contains("FT8AF"))
    XCTAssertTrue(names.contains("ft8_lib"))
    XCTAssertTrue(names.contains("KISS FFT"))
    XCTAssertEqual(OpenSourceLicenses.shared.licenseDocuments.count, 4)
  }
}

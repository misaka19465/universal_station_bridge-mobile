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

final class LocalizationTests: XCTestCase {
  func testAppBundleMatchesSharedLocales() {
    let locales = AppLocales.shared
    XCTAssertEqual(Bundle.main.developmentLocalization, locales.fallback)
    XCTAssertEqual(Set(Bundle.main.localizations).subtracting(["Base"]), Set(locales.supported))
  }

  func testEveryLocalizationHasADisplayName() throws {
    for tag in AppLocales.shared.supported {
      let url = try XCTUnwrap(Bundle.main.url(forResource: tag, withExtension: "lproj"))
      let bundle = try XCTUnwrap(Bundle(url: url))
      let key = "CFBundleDisplayName"
      let name = bundle.localizedString(forKey: key, value: nil, table: "InfoPlist")
      XCTAssertEqual(name, "USB Mobile", tag)
    }
  }

  func testEveryDxccEntityIsTranslatedInAllSupportedLocales() throws {
    let missingMarker = "__MISSING_DXCC__"
    for tag in AppLocales.shared.supported {
      let url = try XCTUnwrap(Bundle.main.url(forResource: tag, withExtension: "lproj"))
      let bundle = try XCTUnwrap(Bundle(url: url))
      for entity in DxccResolver.shared.entities {
        let translated = bundle.localizedString(forKey: entity.localizationKey, value: missingMarker, table: "Dxcc")
        XCTAssertNotEqual(translated, missingMarker, "\(tag) missing \(entity.localizationKey)")
        XCTAssertFalse(translated.isEmpty, "\(tag) empty \(entity.localizationKey)")
      }
    }
  }
}

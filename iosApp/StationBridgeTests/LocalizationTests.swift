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
      XCTAssertNotEqual(name, key, tag)
      XCTAssertFalse(name.isEmpty, tag)
    }
  }
}

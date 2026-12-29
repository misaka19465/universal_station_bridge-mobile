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

@preconcurrency import Shared
import SwiftUI
import UniformTypeIdentifiers

// NOTE: 预检后文件字节和选项只读，确认导入时的数据库访问由 Kotlin 会话串行调度。
extension Shared.PendingAdiImport: @unchecked Swift.Sendable {}

@MainActor
final class LogbookController: ObservableObject {
  enum Operation { case importing, exporting }

  @Published private(set) var busy: Operation?
  @Published private(set) var recordCount: Int?
  @Published var choosingFile = false
  @Published private(set) var pending: PendingAdiImport?
  @Published var previewPresented = false
  // NOTE: 独立保存弹窗标题，避免关闭“没有新记录”弹窗退场动画期间标题闪回。
  @Published private(set) var previewTitle: LocalizedStringKey = "Import log"
  @Published private(set) var document: LogDocument?
  @Published private(set) var exportPresented = false
  @Published private(set) var exportFilename = ""
  @Published private(set) var exportCount = 0

  func refreshCount() async {
    if let count = try? await IosLogbook.shared.loadRecordCount() {
      recordCount = count.intValue
    }
  }

  func summary(_ preview: PendingAdiImport) -> String {
    let new = Int(preview.newRecordsCount)
    let duplicates = Int(preview.totalDuplicateCount)
    let invalid = Int(preview.invalidCount)
    let mismatch = Int(preview.stationCallsignMismatchCount)
    let missing = Int(preview.stationCallsignMissingCount)
    var lines = [
      String(localized: "Ready to import (\(new))\nSkipped duplicates (\(duplicates))\nSkipped invalid records (\(invalid))")
    ]
    if mismatch > 0 { lines.append(String(localized: "Different station call sign (\(mismatch))")) }
    if missing > 0 { lines.append(String(localized: "Missing station call sign (\(missing))")) }
    return lines.joined(separator: "\n")
  }

  func inspect(_ url: URL, callsign: String, onNotice: @escaping (LocalizedStringKey) -> Void) {
    // NOTE: 文件选择器放宽到 .data 以兼容各云盘提供程序对 .adi/.adif 的异常 UTI 标注，选取后再校验扩展名。
    guard ["adi", "adif"].contains(url.pathExtension.lowercased()) else {
      onNotice("No contacts found. Choose an ADIF file (.adi or .adif).")
      return
    }
    transfer(.importing, onNotice: onNotice) {
      let limit = Int(IosLogbook.shared.maxImportBytes)
      let data = try await Task.detached(priority: .userInitiated) {
        try Self.readCoordinatedData(from: url, maxBytes: limit)
      }.value
      let preview = try await IosLogbook.shared.prepareImport(data: data, callsign: callsign)
      if preview.hasRecords {
        self.previewTitle = preview.newRecordsCount == 0 ? "No new contacts" : "Import log"
        self.pending = preview
        self.previewPresented = true
      } else {
        onNotice("No contacts found. Choose an ADIF file (.adi or .adif).")
      }
    }
  }

  func confirm(_ preview: PendingAdiImport, onNotice: @escaping (LocalizedStringKey) -> Void) {
    transfer(.importing, onNotice: onNotice) {
      let result = try await preview.confirm()
      if let count = try? await IosLogbook.shared.loadRecordCount() {
        self.recordCount = count.intValue
      }
      onNotice("Contacts imported (\(Int(result.importedCount)))")
    }
  }

  func prepareExport(onNotice: @escaping (LocalizedStringKey) -> Void) {
    transfer(.exporting, onNotice: onNotice) {
      let file = try await IosLogbook.shared.prepareExport()
      self.recordCount = Int(file.recordCount)
      guard file.recordCount > 0 else {
        onNotice("No contacts to export.")
        return
      }
      // NOTE: 传入不含后缀的 fileStem，由已声明的 UTType 自动追加 .adi，避免出现双后缀。
      self.exportFilename = file.fileStem
      self.exportCount = Int(file.recordCount)
      self.document = LogDocument(text: file.text)
      self.exportPresented = true
    }
  }

  func dismissPreview() {
    previewPresented = false
    pending = nil
  }

  func clearExport() {
    exportPresented = false
    document = nil
  }

  private func transfer(
    _ operation: Operation,
    onNotice: @escaping (LocalizedStringKey) -> Void,
    work: @escaping @MainActor () async throws -> Void
  ) {
    guard busy == nil else { return }
    busy = operation
    Task {
      defer { busy = nil }
      do {
        try await work()
      } catch {
        onNotice(operation == .importing
          ? "Couldn’t import the log. Check the file and try again."
          : "Couldn’t export the log. Check the save location and try again.")
      }
    }
  }

  private nonisolated static func readCoordinatedData(from url: URL, maxBytes: Int) throws -> Data {
    let scoped = url.startAccessingSecurityScopedResource()
    defer { if scoped { url.stopAccessingSecurityScopedResource() } }
    // NOTE: 通过 NSFileCoordinator 读取以触发 iCloud Drive 与第三方 File Provider 的按需下载。
    var coordinationError: NSError?
    var readResult: Result<Data, Error>?
    NSFileCoordinator().coordinate(readingItemAt: url, options: [], error: &coordinationError) { coordinatedURL in
      readResult = Result {
        if let size = try coordinatedURL.resourceValues(forKeys: [.fileSizeKey]).fileSize,
           size > maxBytes {
          throw CocoaError(.fileReadTooLarge)
        }
        let handle = try FileHandle(forReadingFrom: coordinatedURL)
        defer { try? handle.close() }
        var data = Data()
        while let chunk = try handle.read(upToCount: 65_536), !chunk.isEmpty {
          data.append(chunk)
          if data.count > maxBytes {
            throw CocoaError(.fileReadTooLarge)
          }
        }
        return data
      }
    }
    if let coordinationError { throw coordinationError }
    guard let readResult else { throw CocoaError(.fileReadUnknown) }
    return try readResult.get()
  }
}

struct LogbookSection: View {
  @ObservedObject var controller: LogbookController
  let onNotice: (LocalizedStringKey) -> Void

  var body: some View {
    Section {
      Group {
        Button { controller.choosingFile = true } label: {
          HStack {
            Text("Import log")
            Spacer()
            if controller.busy == .importing { ProgressView() }
          }
        }
        Button { controller.prepareExport(onNotice: onNotice) } label: {
          HStack {
            Text("Export log")
            Spacer()
            if controller.busy == .exporting { ProgressView() }
          }
        }
      }
      .disabled(controller.busy != nil)
    } header: {
      Text("Logbook")
    } footer: {
      if let count = controller.recordCount {
        Text("Contacts (\(count))")
      }
    }
  }
}

extension View {
  // NOTE: 将导入、导出和确认弹窗挂在 Form 外层且分置不同节点，避免 iOS 16+ 同视图修饰器冲突与列表单元复用失效。
  func logbookTransfers(
    controller: LogbookController,
    callsign: String,
    onNotice: @escaping (LocalizedStringKey) -> Void
  ) -> some View {
    self
      .task { await controller.refreshCount() }
      .background {
        Color.clear.fileImporter(
          isPresented: Binding(
            get: { controller.choosingFile },
            set: { controller.choosingFile = $0 }
          ),
          allowedContentTypes: [.data]
        ) { result in
          switch result {
          case .success(let url): controller.inspect(url, callsign: callsign, onNotice: onNotice)
          case .failure: onNotice("Couldn’t import the log. Check the file and try again.")
          }
        }
      }
      .background {
        Color.clear.fileExporter(
          isPresented: Binding(
            get: { controller.exportPresented },
            set: { if !$0 { controller.clearExport() } }
          ),
          document: controller.document,
          contentType: LogDocument.adi,
          defaultFilename: controller.exportFilename
        ) { result in
          switch result {
          case .success: onNotice("Contacts exported (\(controller.exportCount))")
          case .failure: onNotice("Couldn’t export the log. Check the save location and try again.")
          }
        }
      }
      .alert(
        controller.previewTitle,
        isPresented: Binding(
          get: { controller.previewPresented },
          set: { if !$0 { controller.dismissPreview() } }
        ),
        presenting: controller.pending
      ) { preview in
        if preview.newRecordsCount > 0 {
          Button("Import") { controller.confirm(preview, onNotice: onNotice) }
          Button("Cancel", role: .cancel) {}
        } else {
          Button("Done", role: .cancel) {}
        }
      } message: { preview in
        Text(verbatim: controller.summary(preview))
      }
  }
}

struct LogDocument: FileDocument {
  static let adi = UTType(importedAs: "com.bg5geb.usbmobile.adif", conformingTo: .data)
  static let readableContentTypes = [adi]
  let text: String

  init(text: String) {
    self.text = text
  }

  init(configuration: ReadConfiguration) throws {
    guard let data = configuration.file.regularFileContents else { throw CocoaError(.fileReadCorruptFile) }
    text = String(decoding: data, as: UTF8.self)
  }

  func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
    FileWrapper(regularFileWithContents: Data(text.utf8))
  }
}

import Foundation

/// Appends every log line to a text file in the app Documents directory — the file the
/// "Share logs" sheet sends through the system share sheet.
///
/// Lines queue in memory and flush in batches (never on the log call path). Trimming keeps
/// the newest 250MB once the file exceeds 500MB, copying the tail in chunks so a huge log
/// never loads fully into memory.
final class FileLogStore: @unchecked Sendable {
    private static let fileName = "unlock-log.txt"
    private static let maxBytes: UInt64 = 500_000_000
    private static let trimKeepBytes: UInt64 = 250_000_000
    private static let trimChunkBytes = 1_000_000
    private static let pendingCap = 500

    private var pending: [String] = []
    private var trimming = false
    private let queue = DispatchQueue(label: "dogasur.logs.file", qos: .utility)

    private var fileURL: URL {
        FileManager.default.urls(for: .documentDirectory, in: .userDomainMask).first!
            .appendingPathComponent(FileLogStore.fileName)
    }

    private func localDay(_ date: Date) -> String {
        let calendar = Calendar.current
        return String(
            format: "%04d-%02d-%02d",
            calendar.component(.year, from: date),
            calendar.component(.month, from: date),
            calendar.component(.day, from: date)
        )
    }

    /// Persists one log line. Safe to call from anywhere; it never throws and never does I/O inline.
    func append(_ entry: LogEntry) {
        let line = "\(localDay(Date())) \(entry.timestamp) \(entry.level.rawValue.uppercased()) \(entry.message)"
        queue.async {
            self.pending.append(line)
            if self.pending.count >= 8 {
                self.flush()
            }
        }
    }

    /// Writes queued lines. Failures stay queued so a later line can retry.
    func flush() {
        guard !pending.isEmpty else { return }
        let chunk = pending.joined(separator: "\n") + "\n"
        do {
            let url = fileURL
            if !FileManager.default.fileExists(atPath: url.path) {
                FileManager.default.createFile(atPath: url.path, contents: nil)
            }
            let handle = try FileHandle(forWritingTo: url)
            try handle.seekToEnd()
            try handle.write(contentsOf: Data(chunk.utf8))
            try handle.close()
            pending.removeAll(keepingCapacity: true)
            trimIfNeeded()
        } catch {
            if pending.count > FileLogStore.pendingCap {
                pending.removeFirst(pending.count - FileLogStore.pendingCap)
            }
        }
    }

    /// Keeps the newest TRIM_KEEP_BYTES, chunked through a temp file so appends that land
    /// during the copy survive the swap.
    private func trimIfNeeded() {
        guard !trimming else { return }
        let url = fileURL
        guard let size = try? FileManager.default.attributesOfItem(atPath: url.path)[.size] as? UInt64,
              size > FileLogStore.maxBytes else { return }
        trimming = true
        let temp = url.appendingPathExtension("trim")
        defer { trimming = false }
        do {
            try? FileManager.default.removeItem(at: temp)
            FileManager.default.createFile(atPath: temp.path, contents: nil)
            let reader = try FileHandle(forReadingFrom: url)
            let writer = try FileHandle(forWritingTo: temp)
            var offset = size - FileLogStore.trimKeepBytes
            var skippedPartialLine = false
            while offset < size {
                let length = Int(min(UInt64(FileLogStore.trimChunkBytes), size - offset))
                reader.seek(toFileOffset: offset)
                var data = reader.readData(ofLength: length)
                if !skippedPartialLine {
                    if let newline = data.firstIndex(of: 0x0a) {
                        data = data.subdata(in: Int(newline + 1) ..< Int(data.count))
                        skippedPartialLine = true
                    } else {
                        offset += UInt64(length)
                        continue
                    }
                }
                try writer.write(contentsOf: data)
                offset += UInt64(length)
            }
            // Lines appended during the copy must survive the swap.
            let grown = (try? FileManager.default.attributesOfItem(atPath: url.path)[.size] as? UInt64) ?? size
            if grown > size {
                reader.seek(toFileOffset: size)
                try writer.write(contentsOf: reader.readData(ofLength: Int(grown - size)))
            }
            try reader.close()
            try writer.close()
            try FileManager.default.replaceItemAt(url, withItemAt: temp)
        } catch {
            try? FileManager.default.removeItem(at: temp)
        }
    }

    /// The log file URL for the share sheet (streams the file; never loads it into memory).
    func logFileForSharing() -> URL? {
        queue.sync {
            flush()
        }
        let url = fileURL
        guard let size = try? FileManager.default.attributesOfItem(atPath: url.path)[.size] as? UInt64,
              size > 0 else { return nil }
        return url
    }
}

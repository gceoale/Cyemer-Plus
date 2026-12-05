import Foundation

enum Jars {
    /// Whether a jar holds Cyemer's classes. Reads only the zip's central
    /// directory, the list of entry names at the end of the file, so checking
    /// a whole mods folder is quick.
    static func isCyemer(_ url: URL) -> Bool {
        guard let handle = try? FileHandle(forReadingFrom: url) else { return false }
        defer { try? handle.close() }
        guard let size = try? handle.seekToEnd(), size >= 22 else { return false }
        let tailLength = min(size, 65_557)
        guard (try? handle.seek(toOffset: size - tailLength)) != nil,
              let tail = try? handle.read(upToCount: Int(tailLength)) else { return false }
        let bytes = [UInt8](tail)
        var eocd = bytes.count - 22
        while eocd >= 0 {
            if bytes[eocd] == 0x50, bytes[eocd + 1] == 0x4B, bytes[eocd + 2] == 0x05, bytes[eocd + 3] == 0x06 { break }
            eocd -= 1
        }
        guard eocd >= 0 else { return false }
        let cdSize = UInt64(le32(bytes, eocd + 12))
        let cdOffset = UInt64(le32(bytes, eocd + 16))
        guard cdSize > 0, cdSize < 64 << 20, cdOffset + cdSize <= size,
              (try? handle.seek(toOffset: cdOffset)) != nil,
              let directory = try? handle.read(upToCount: Int(cdSize)) else { return false }
        return directory.range(of: Data("com/slither/cyemer/".utf8)) != nil
    }

    private static func le32(_ b: [UInt8], _ i: Int) -> UInt32 {
        UInt32(b[i]) | UInt32(b[i + 1]) << 8 | UInt32(b[i + 2]) << 16 | UInt32(b[i + 3]) << 24
    }

    static func modified(_ url: URL) -> Date? {
        (try? FileManager.default.attributesOfItem(atPath: url.path))?[.modificationDate] as? Date
    }

    /// Copies by writing a temporary file and renaming it over the target, so
    /// a running game, or HotReload watching the file, never sees half a jar.
    static func install(_ source: URL, to target: URL) throws {
        let fm = FileManager.default
        let tmp = target.deletingLastPathComponent().appendingPathComponent(".\(target.lastPathComponent).part")
        try? fm.removeItem(at: tmp)
        try fm.copyItem(at: source, to: tmp)
        if fm.fileExists(atPath: target.path) {
            _ = try fm.replaceItemAt(target, withItemAt: tmp)
        } else {
            try fm.moveItem(at: tmp, to: target)
        }
    }
}

/// A running Minecraft, found from the process list.
struct Game {
    let pid: Int32
    /// Its full command line.
    let command: String
    /// Its working folder: the instance's game folder.
    let folder: String?
    /// Cyemer's jar is open in it, so Cyemer is loaded.
    let cyemerLoaded: Bool
}

enum Games {
    /// Every Minecraft that Prism started.
    static func running() -> [Game] {
        guard let listing = run("/bin/ps", ["-axww", "-o", "pid=,command="]) else { return [] }
        var games: [Game] = []
        for line in listing.split(separator: "\n") {
            let trimmed = line.trimmingCharacters(in: .whitespaces)
            guard trimmed.contains("java"),
                  trimmed.contains("org.prismlauncher.EntryPoint") || trimmed.contains("net.fabricmc.loader"),
                  let space = trimmed.firstIndex(of: " "),
                  let pid = Int32(trimmed[..<space]) else { continue }
            let open = openFiles(pid)
            games.append(Game(
                pid: pid,
                command: String(trimmed),
                folder: open.cwd,
                cyemerLoaded: open.files.contains(Paths.liveJar.path)
            ))
        }
        return games
    }

    private static func openFiles(_ pid: Int32) -> (cwd: String?, files: Set<String>) {
        guard let out = run("/usr/sbin/lsof", ["-n", "-P", "-Ffn", "-p", String(pid)]) else { return (nil, []) }
        var cwd: String?
        var files = Set<String>()
        var fd = ""
        for line in out.split(separator: "\n") {
            if line.hasPrefix("f") {
                fd = String(line.dropFirst())
            } else if line.hasPrefix("n") {
                let path = String(line.dropFirst())
                if fd == "cwd" { cwd = path }
                files.insert(path)
            }
        }
        return (cwd, files)
    }

    static func run(_ tool: String, _ args: [String]) -> String? {
        let p = Process()
        p.executableURL = URL(fileURLWithPath: tool)
        p.arguments = args
        let pipe = Pipe()
        p.standardOutput = pipe
        p.standardError = FileHandle.nullDevice
        do { try p.run() } catch { return nil }
        let data = pipe.fileHandleForReading.readDataToEndOfFile()
        p.waitUntilExit()
        return String(data: data, encoding: .utf8)
    }
}

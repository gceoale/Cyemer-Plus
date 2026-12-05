import AppKit
import Foundation

/// Where everything lives.
enum Paths {
    static let home = FileManager.default.homeDirectoryForCurrentUser

    /// The app's own folder. Deliberately a path with no spaces in it: it ends
    /// up inside a Java argument, and Prism splits those on spaces.
    static let cyemer = home.appendingPathComponent("Library/Cyemer", isDirectory: true)
    /// The jar Minecraft loads. `gradlew build` installs here and HotReload watches it.
    static let liveJar = cyemer.appendingPathComponent("cyemer.jar")
    /// Fabric mod lists, one per instance: each holds the jar's path while
    /// Cyemer should load into that instance and is empty otherwise.
    static let lists = cyemer.appendingPathComponent("lists", isDirectory: true)

    static func loadList(for instance: Instance) -> URL {
        let safe = instance.id.unicodeScalars.map { CharacterSet.alphanumerics.contains($0) ? String($0) : "-" }.joined()
        return lists.appendingPathComponent("\(safe).txt")
    }
    /// Where Cyemer jars found in a mods folder are moved to.
    static let removed = cyemer.appendingPathComponent("Removed From Mods", isDirectory: true)

    static let prismData = home.appendingPathComponent("Library/Application Support/PrismLauncher", isDirectory: true)
    static let prismConfig = prismData.appendingPathComponent("prismlauncher.cfg")

    /// The Java argument that makes Fabric load every mod named in the instance's list.
    static func jvmArgument(for instance: Instance) -> String {
        let arg = "-Dfabric.addMods=@" + loadList(for: instance).path
        return arg.contains(" ") ? "\"\(arg)\"" : arg
    }
}

/// Reads and edits the Qt-style INI files Prism keeps its settings in,
/// leaving every line it does not touch exactly as it was.
struct IniFile {
    let url: URL
    private(set) var lines: [String]

    init?(url: URL) {
        guard let text = try? String(contentsOf: url, encoding: .utf8) else { return nil }
        self.url = url
        self.lines = text.components(separatedBy: "\n")
        if self.lines.last == "" { self.lines.removeLast() }
    }

    /// The value of a key in [General], unquoted, or nil if it is not there.
    func get(_ key: String) -> String? {
        guard let i = index(of: key) else { return nil }
        let raw = String(lines[i].dropFirst(key.count + 1))
        return Self.unquote(raw)
    }

    mutating func set(_ key: String, _ value: String) {
        let line = "\(key)=\(Self.quote(value))"
        if let i = index(of: key) {
            lines[i] = line
            return
        }
        guard let general = lines.firstIndex(of: "[General]") else {
            lines.insert(contentsOf: ["[General]", line], at: 0)
            return
        }
        // Keys in a section are kept sorted; put it where it belongs.
        var at = general + 1
        while at < lines.count, !lines[at].hasPrefix("["), !lines[at].isEmpty {
            if let eq = lines[at].firstIndex(of: "="), String(lines[at][..<eq]) > key { break }
            at += 1
        }
        lines.insert(line, at: at)
    }

    /// Writes to a temporary file and renames it into place, so Prism never reads half a file.
    func save() throws {
        let tmp = url.deletingLastPathComponent().appendingPathComponent(".\(url.lastPathComponent).cyemer-tmp")
        try (lines.joined(separator: "\n") + "\n").write(to: tmp, atomically: false, encoding: .utf8)
        _ = try FileManager.default.replaceItemAt(url, withItemAt: tmp)
    }

    private func index(of key: String) -> Int? {
        var inGeneral = false
        for (i, line) in lines.enumerated() {
            if line.hasPrefix("[") {
                inGeneral = line == "[General]"
                continue
            }
            if inGeneral, line.hasPrefix(key + "=") { return i }
        }
        return nil
    }

    static func unquote(_ raw: String) -> String {
        guard raw.count >= 2, raw.hasPrefix("\""), raw.hasSuffix("\"") else { return raw }
        var out = ""
        var escaped = false
        for c in raw.dropFirst().dropLast() {
            if escaped {
                switch c {
                case "n": out.append("\n")
                case "t": out.append("\t")
                default: out.append(c)
                }
                escaped = false
            } else if c == "\\" {
                escaped = true
            } else {
                out.append(c)
            }
        }
        return out
    }

    /// Plain values are written as they are, like Prism writes them; only ones
    /// that would read back differently get quotes.
    static func quote(_ value: String) -> String {
        let special = value.contains { "\"\\,;".contains($0) } || value.hasPrefix("@") || value.hasPrefix(" ") || value.hasSuffix(" ")
        guard special else { return value }
        let escaped = value.replacingOccurrences(of: "\\", with: "\\\\").replacingOccurrences(of: "\"", with: "\\\"")
        return "\"\(escaped)\""
    }
}

/// One Prism instance that can run Cyemer: Fabric on Minecraft 1.21.11.
struct Instance: Identifiable, Hashable {
    /// Prism's id for it, which is its folder name; `--launch` takes this.
    let id: String
    let name: String
    let folder: URL
    let lastLaunch: Double

    var config: URL { folder.appendingPathComponent("instance.cfg") }

    var modsFolder: URL {
        let dot = folder.appendingPathComponent(".minecraft/mods", isDirectory: true)
        if FileManager.default.fileExists(atPath: dot.path) { return dot }
        return folder.appendingPathComponent("minecraft/mods", isDirectory: true)
    }

    var gameFolder: URL { modsFolder.deletingLastPathComponent() }
}

enum Prism {
    static let bundleID = "org.prismlauncher.PrismLauncher"

    static var appURL: URL? {
        NSWorkspace.shared.urlForApplication(withBundleIdentifier: bundleID)
            ?? { let u = URL(fileURLWithPath: "/Applications/Prism Launcher.app"); return FileManager.default.fileExists(atPath: u.path) ? u : nil }()
    }

    static var isRunning: Bool {
        !NSRunningApplication.runningApplications(withBundleIdentifier: bundleID).isEmpty
    }

    /// The instances folder from Prism's settings: absolute, or relative to Prism's data folder.
    static var instancesFolder: URL {
        let configured = IniFile(url: Paths.prismConfig)?.get("InstanceDir") ?? "instances"
        if configured.hasPrefix("/") { return URL(fileURLWithPath: configured, isDirectory: true) }
        return Paths.prismData.appendingPathComponent(configured.isEmpty ? "instances" : configured, isDirectory: true)
    }

    /// Every Fabric 1.21.11 instance, most recently played first.
    static func instances() -> [Instance] {
        let fm = FileManager.default
        guard let entries = try? fm.contentsOfDirectory(at: instancesFolder, includingPropertiesForKeys: [.isDirectoryKey], options: [.skipsHiddenFiles]) else { return [] }
        var found: [Instance] = []
        for folder in entries {
            guard let cfg = IniFile(url: folder.appendingPathComponent("instance.cfg")),
                  let packData = try? Data(contentsOf: folder.appendingPathComponent("mmc-pack.json")),
                  let pack = try? JSONSerialization.jsonObject(with: packData) as? [String: Any],
                  let components = pack["components"] as? [[String: Any]] else { continue }
            let fabric = components.contains { ($0["uid"] as? String) == "net.fabricmc.fabric-loader" }
            let mc = components.contains { ($0["uid"] as? String) == "net.minecraft" && ($0["version"] as? String) == "1.21.11" }
            guard fabric && mc else { continue }
            found.append(Instance(
                id: folder.lastPathComponent,
                name: cfg.get("name") ?? folder.lastPathComponent,
                folder: folder,
                lastLaunch: Double(cfg.get("lastLaunchTime") ?? "") ?? 0
            ))
        }
        return found.sorted { $0.lastLaunch > $1.lastLaunch }
    }

    /// Whether this instance already passes Cyemer's load list to Java.
    static func isSetUp(_ instance: Instance) -> Bool {
        guard let cfg = IniFile(url: instance.config) else { return false }
        return cfg.get("OverrideJavaArgs") == "true" && (cfg.get("JvmArgs") ?? "").contains("-Dfabric.addMods=@" + Paths.loadList(for: instance).path)
    }

    /// Adds Cyemer's argument to the instance's Java arguments. Prism must not
    /// be running: it keeps its settings in memory and writes them back over
    /// the file, which would undo this.
    static func setUp(_ instance: Instance) throws {
        guard var cfg = IniFile(url: instance.config) else { throw CocoaError(.fileReadUnknown) }
        let overriding = cfg.get("OverrideJavaArgs") == "true"
        let current = overriding ? (cfg.get("JvmArgs") ?? "") : (IniFile(url: Paths.prismConfig)?.get("JvmArgs") ?? "")
        let undoKey = "undo.\(instance.id)"
        if UserDefaults.standard.dictionary(forKey: undoKey) == nil {
            UserDefaults.standard.set(["override": overriding, "args": cfg.get("JvmArgs") ?? ""], forKey: undoKey)
        }
        var parts = splitArgs(current).filter { !$0.replacingOccurrences(of: "\"", with: "").hasPrefix("-Dfabric.addMods=") }
        parts.append(Paths.jvmArgument(for: instance))
        cfg.set("OverrideJavaArgs", "true")
        cfg.set("JvmArgs", parts.joined(separator: " "))
        try cfg.save()
    }

    /// Takes Cyemer's argument back out, restoring what the instance had before.
    static func remove(_ instance: Instance) throws {
        guard var cfg = IniFile(url: instance.config) else { return }
        let undoKey = "undo.\(instance.id)"
        let kept = splitArgs(cfg.get("JvmArgs") ?? "").filter { !$0.replacingOccurrences(of: "\"", with: "").hasPrefix("-Dfabric.addMods=") }
        if let undo = UserDefaults.standard.dictionary(forKey: undoKey), let wasOverriding = undo["override"] as? Bool, !wasOverriding, kept.isEmpty {
            cfg.set("OverrideJavaArgs", "false")
        }
        cfg.set("JvmArgs", kept.joined(separator: " "))
        try cfg.save()
        UserDefaults.standard.removeObject(forKey: undoKey)
    }

    /// Splits on spaces, keeping double-quoted runs together.
    static func splitArgs(_ s: String) -> [String] {
        var out: [String] = []
        var cur = ""
        var quoted = false
        for c in s {
            if c == "\"" { quoted.toggle(); cur.append(c); continue }
            if c == " " && !quoted {
                if !cur.isEmpty { out.append(cur); cur = "" }
                continue
            }
            cur.append(c)
        }
        if !cur.isEmpty { out.append(cur) }
        return out
    }

    /// Launches the instance through Prism. Going through Launch Services
    /// rather than spawning Prism ourselves keeps Prism and the game their own
    /// apps: they keep their own permissions and outlive this one. If Prism is
    /// already open, the new copy hands the launch to it and exits.
    static func launch(_ instance: Instance, completion: @escaping (Error?) -> Void) {
        guard let app = appURL else {
            completion(CocoaError(.fileNoSuchFile))
            return
        }
        let config = NSWorkspace.OpenConfiguration()
        config.arguments = ["--launch", instance.id]
        config.createsNewApplicationInstance = true
        config.activates = false
        NSWorkspace.shared.openApplication(at: app, configuration: config) { _, error in
            DispatchQueue.main.async { completion(error) }
        }
    }

    static func open() {
        guard let app = appURL else { return }
        let config = NSWorkspace.OpenConfiguration()
        config.activates = false
        NSWorkspace.shared.openApplication(at: app, configuration: config) { _, _ in }
    }

    /// Asks Prism to quit and waits up to `timeout` seconds for it to go.
    static func quit(timeout: TimeInterval = 15) -> Bool {
        let apps = NSRunningApplication.runningApplications(withBundleIdentifier: bundleID)
        apps.forEach { $0.terminate() }
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            if apps.allSatisfy({ $0.isTerminated }) { return true }
            Thread.sleep(forTimeInterval: 0.2)
        }
        return apps.allSatisfy { $0.isTerminated }
    }
}

import AppKit
import Foundation

/// Everything the app does, on a timer:
///  - keeps Cyemer's jar in ~/Library/Cyemer, from the copy inside the app
///  - while "Load Cyemer" is on, names that jar in the chosen instance's load
///    list, so any launch of that instance loads Cyemer without it being in
///    the mods folder
///  - sets the chosen instance up once to read its list (one Java argument)
///  - moves any Cyemer jar out of the chosen instance's mods folder
///  - tells you whether that instance's game has Cyemer in it
/// Only the instance picked in the window is ever touched.
final class Loader: ObservableObject {
    enum Setup: Equatable {
        case checking
        case ready
        case working(String)
        case waitingForGame
        case failed(String)
    }

    enum GameState: Equatable {
        case notRunning
        case withCyemer
        case withoutCyemer
    }

    @Published var instances: [Instance] = []
    /// The picker's selection. Changing it hands the choice to the work queue.
    @Published var selectedID: String {
        didSet {
            guard oldValue != selectedID, !selectedID.isEmpty else { return }
            UserDefaults.standard.set(selectedID, forKey: "instance")
            let id = selectedID
            work.async {
                self.chosenID = id
                self.writeLoadLists()
            }
            refresh()
        }
    }
    @Published var loadEnabled: Bool {
        didSet {
            UserDefaults.standard.set(loadEnabled, forKey: "load")
            let wanted = loadEnabled
            work.async {
                self.wantLoad = wanted
                self.writeLoadLists()
            }
        }
    }
    @Published var autoLaunch: Bool {
        didSet { UserDefaults.standard.set(autoLaunch, forKey: "autoLaunch") }
    }
    @Published private(set) var setup: Setup = .checking
    @Published private(set) var game: GameState = .notRunning
    @Published private(set) var modsNote = "Checking..."
    @Published private(set) var jarNote = "Checking..."
    @Published private(set) var message: String?
    @Published private(set) var launching = false
    @Published private(set) var noInstancesReason: String?

    private let work = DispatchQueue(label: "cyemer.loader")
    private var timer: Timer?
    private var tickQueued = false
    private var readStarted: Date?
    private let quitLock = NSLock()
    private var quitting = false

    // Owned by the work queue. The work queue never waits on the main thread,
    // so quitting (which waits on the work queue) can never deadlock.
    /// The instance the app manages. Decided once on the work queue and then
    /// only changed by the picker, so a slow check can never pick a second one.
    private var chosenID: String?
    private var known: [Instance] = []
    private var wantLoad: Bool
    private var launchBusy = false
    private var written: [URL: String] = [:]
    private var scanned: [String: Bool] = [:]
    private var liveJarKey = ""
    private var liveJarIsCyemer = false
    private var setupRetryAt = Date.distantPast
    private var firstRefreshDone = false
    private var lastMoved: [String] = []

    var selected: Instance? { instances.first { $0.id == selectedID } }

    init() {
        let defaults = UserDefaults.standard
        defaults.register(defaults: ["load": true, "autoLaunch": false])
        let saved = defaults.string(forKey: "instance")
        selectedID = saved ?? ""
        chosenID = saved
        loadEnabled = defaults.bool(forKey: "load")
        wantLoad = defaults.bool(forKey: "load")
        autoLaunch = defaults.bool(forKey: "autoLaunch")
    }

    func start() {
        // The single list from the first version of the app; lists are per instance now.
        try? FileManager.default.removeItem(at: Paths.cyemer.appendingPathComponent("load.txt"))
        refresh()
        timer = Timer.scheduledTimer(withTimeInterval: 2.0, repeats: true) { [weak self] _ in self?.refresh() }
    }

    /// Quitting the app turns loading off: the next launch without the app is plain.
    /// A game already running keeps Cyemer; nothing can take it out of a running game.
    /// Done right here rather than on the work queue, which may be stuck
    /// waiting on a macOS permission prompt; the lists live in ~/Library,
    /// which needs no permission.
    func shutdown() {
        timer?.invalidate()
        quitLock.lock()
        quitting = true
        quitLock.unlock()
        let lists = (try? FileManager.default.contentsOfDirectory(at: Paths.lists, includingPropertiesForKeys: nil)) ?? []
        for list in lists where list.pathExtension == "txt" {
            try? "".write(to: list, atomically: true, encoding: .utf8)
        }
    }

    func refresh() {
        guard !tickQueued else { return }
        tickQueued = true
        work.async {
            self.tick()
            DispatchQueue.main.async { self.tickQueued = false }
        }
    }

    func play() {
        guard let instance = selected, !launching else { return }
        launching = true
        message = nil
        work.async {
            self.launchBusy = true
            self.ensureSetUp(instance, forLaunch: true)
            guard Prism.isSetUp(instance) else {
                self.launchBusy = false
                self.publish { self.launching = false }
                return
            }
            self.syncJar()
            self.cleanMods(instance)
            self.writeLoadLists()
            DispatchQueue.main.async {
                Prism.launch(instance) { error in
                    self.launching = false
                    self.work.async { self.launchBusy = false }
                    if let error {
                        self.message = "Prism didn't start: \(error.localizedDescription)"
                    }
                }
            }
        }
    }

    func removeFromInstance() {
        guard let instance = selected else { return }
        work.async {
            if Prism.isRunning && !Games.running().isEmpty {
                self.publish { self.message = "Close Minecraft first." }
                return
            }
            let wasRunning = Prism.isRunning
            if wasRunning && !Prism.quit() {
                self.publish { self.message = "Prism didn't quit, so the instance wasn't changed." }
                return
            }
            do {
                try Prism.remove(instance)
                self.publish { self.message = "Removed Cyemer's Java argument from \(instance.name)." }
            } catch {
                self.publish { self.message = "Couldn't edit \(instance.name): \(error.localizedDescription)" }
            }
            if wasRunning { Prism.open() }
            self.publish { self.loadEnabled = false }
        }
    }

    func showFolder() {
        NSWorkspace.shared.activateFileViewerSelecting([Paths.liveJar])
    }

    // MARK: - The work, off the main thread

    private func tick() {
        let fm = FileManager.default
        try? fm.createDirectory(at: Paths.lists, withIntermediateDirectories: true)

        syncJar()

        // Reading an external drive can wait on a macOS permission prompt; say
        // so in the window instead of looking stuck.
        let started = Date()
        publish { self.readStarted = started }
        DispatchQueue.main.asyncAfter(deadline: .now() + 3) {
            if self.readStarted == started && self.instances.isEmpty {
                self.noInstancesReason = "Waiting for macOS to let Cyemer read \(Prism.instancesFolder.path). If it asked, click Allow."
            }
        }
        let found = Prism.instances()
        publish { self.readStarted = nil }
        known = found
        if chosenID == nil || !found.contains(where: { $0.id == chosenID }) {
            // First run, or the saved instance is gone: one this app already set
            // up, else the most recently played one with Cyemer in its mods
            // folder, else the last one played. Decided here once; after this
            // only the picker changes it.
            let setUpBefore = found.first { instance in
                (IniFile(url: instance.config)?.get("JvmArgs") ?? "").contains("-Dfabric.addMods=@" + Paths.cyemer.path)
            }
            let hasJar = found.first { instance in
                let mods = (try? fm.contentsOfDirectory(at: instance.modsFolder, includingPropertiesForKeys: nil)) ?? []
                return mods.contains { $0.pathExtension == "jar" && Jars.isCyemer($0) }
            }
            chosenID = (setUpBefore ?? hasJar ?? found.first)?.id
        }
        let instance = found.first { $0.id == chosenID }

        let reason: String?
        if Prism.appURL == nil {
            reason = "Prism Launcher isn't installed."
        } else if found.isEmpty {
            reason = "No Fabric 1.21.11 instance found in \(Prism.instancesFolder.path). If it's on an external drive, allow Cyemer under System Settings > Privacy & Security > Files and Folders."
        } else {
            reason = nil
        }
        let id = chosenID
        publish {
            self.instances = found
            self.noInstancesReason = reason
            if let id, id != self.selectedID {
                self.selectedID = id
                UserDefaults.standard.set(id, forKey: "instance")
            }
        }
        guard let instance else { return }

        noticeOutsideDisarm(instance)
        writeLoadLists()
        cleanMods(instance)
        if !launchBusy {
            ensureSetUp(instance, forLaunch: false)
        }
        let state = updateGame(instance)

        if !firstRefreshDone {
            firstRefreshDone = true
            DispatchQueue.main.async {
                if self.autoLaunch && state == .notRunning { self.play() }
            }
        }
    }

    /// The jar inside the app is the fallback. A newer one in ~/Library/Cyemer
    /// (from `gradlew build`) is kept; an older one is replaced.
    private func syncJar() {
        let live = Paths.liveJar
        let bundled = Bundle.main.url(forResource: "cyemer", withExtension: "jar")
        let attrs = try? FileManager.default.attributesOfItem(atPath: live.path)
        let key = "\(attrs?[.size] ?? 0)-\((attrs?[.modificationDate] as? Date)?.timeIntervalSince1970 ?? 0)"
        if key != liveJarKey {
            liveJarKey = key
            liveJarIsCyemer = attrs != nil && Jars.isCyemer(live)
        }
        if let bundled {
            let liveDate = Jars.modified(live) ?? .distantPast
            let bundledDate = Jars.modified(bundled) ?? .distantPast
            if !liveJarIsCyemer || bundledDate > liveDate {
                do {
                    try Jars.install(bundled, to: live)
                    liveJarKey = ""
                    liveJarIsCyemer = true
                } catch {
                    publish { self.jarNote = "Couldn't copy Cyemer's jar: \(error.localizedDescription)" }
                    return
                }
            }
        }
        guard FileManager.default.fileExists(atPath: live.path) else {
            publish { self.jarNote = "No Cyemer jar. Run gradlew build, or rebuild the app." }
            return
        }
        let built = Jars.modified(live).map { Self.dateFormatter.string(from: $0) } ?? "unknown"
        publish { self.jarNote = "Build from \(built)" }
    }

    private static let dateFormatter: DateFormatter = {
        let f = DateFormatter()
        f.dateStyle = .medium
        f.timeStyle = .short
        return f
    }()

    /// Something else emptied the chosen instance's list (SelfDestruct does):
    /// show loading as off instead of quietly turning it back on.
    private func noticeOutsideDisarm(_ instance: Instance) {
        let list = Paths.loadList(for: instance)
        guard let mine = written[list] else { return }
        let now = (try? String(contentsOf: list, encoding: .utf8)) ?? ""
        guard now != mine else { return }
        written[list] = now
        let armed = !now.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        wantLoad = armed
        publish { if self.loadEnabled != armed { self.loadEnabled = armed } }
    }

    /// The chosen instance's list names the jar while loading is on; every
    /// other list is empty, so no other instance ever loads Cyemer.
    private func writeLoadLists() {
        quitLock.lock()
        let stop = quitting
        quitLock.unlock()
        if stop { return }
        let fm = FileManager.default
        try? fm.createDirectory(at: Paths.lists, withIntermediateDirectories: true)
        var lists = Set((try? fm.contentsOfDirectory(at: Paths.lists, includingPropertiesForKeys: nil)) ?? [])
            .filter { $0.pathExtension == "txt" }
        let chosen = known.first { $0.id == chosenID }
        if let chosen { lists.insert(Paths.loadList(for: chosen)) }
        for list in lists {
            let armed = wantLoad && chosen.map { Paths.loadList(for: $0) == list } == true
            let content = armed ? Paths.liveJar.path + "\n" : ""
            if written[list] == content { continue }
            do {
                try content.write(to: list, atomically: true, encoding: .utf8)
                written[list] = content
            } catch {
                publish { self.message = "Couldn't write the load list: \(error.localizedDescription)" }
            }
        }
    }

    /// A Cyemer jar in the mods folder would load twice next to the one in
    /// ~/Library/Cyemer and Fabric refuses to start. It is moved, not deleted.
    private func cleanMods(_ instance: Instance) {
        let fm = FileManager.default
        guard let jars = try? fm.contentsOfDirectory(at: instance.modsFolder, includingPropertiesForKeys: [.fileSizeKey, .contentModificationDateKey]) else {
            publish { self.modsNote = "Couldn't read the mods folder" }
            return
        }
        for jar in jars where jar.pathExtension.lowercased() == "jar" {
            let values = try? jar.resourceValues(forKeys: [.fileSizeKey, .contentModificationDateKey])
            let key = "\(jar.path)|\(values?.fileSize ?? 0)|\(values?.contentModificationDate?.timeIntervalSince1970 ?? 0)"
            let isCyemer = scanned[key] ?? Jars.isCyemer(jar)
            scanned[key] = isCyemer
            guard isCyemer else { continue }
            let folder = Paths.removed.appendingPathComponent(instance.id, isDirectory: true)
            try? fm.createDirectory(at: folder, withIntermediateDirectories: true)
            var target = folder.appendingPathComponent(jar.lastPathComponent)
            if fm.fileExists(atPath: target.path) {
                let stamp = Int(Date().timeIntervalSince1970)
                target = folder.appendingPathComponent("\(jar.deletingPathExtension().lastPathComponent)-\(stamp).jar")
            }
            if (try? fm.moveItem(at: jar, to: target)) != nil {
                lastMoved.append(jar.lastPathComponent)
            }
        }
        let note = lastMoved.isEmpty ? "No Cyemer jar in it" : "Moved \(lastMoved.joined(separator: ", ")) out (kept in Show Files)"
        publish { self.modsNote = note }
    }

    private func ensureSetUp(_ instance: Instance, forLaunch: Bool) {
        if Prism.isSetUp(instance) {
            publish { self.setup = .ready }
            return
        }
        if !forLaunch && Date() < setupRetryAt { return }
        if Prism.isRunning && !Games.running().isEmpty {
            publish { self.setup = .waitingForGame }
            return
        }
        let wasRunning = Prism.isRunning
        if wasRunning {
            publish { self.setup = .working("Restarting Prism once to set up \(instance.name)...") }
            guard Prism.quit() else {
                setupRetryAt = Date().addingTimeInterval(30)
                publish { self.setup = .failed("Prism didn't quit. Quit it and Cyemer finishes setting up.") }
                return
            }
        } else {
            publish { self.setup = .working("Setting up \(instance.name)...") }
        }
        do {
            try Prism.setUp(instance)
            publish { self.setup = .ready }
        } catch {
            setupRetryAt = Date().addingTimeInterval(30)
            publish { self.setup = .failed("Couldn't edit \(instance.name)'s settings: \(error.localizedDescription)") }
        }
        // Launching opens Prism anyway; otherwise put it back the way it was.
        if wasRunning && !forLaunch { Prism.open() }
    }

    @discardableResult
    private func updateGame(_ instance: Instance) -> GameState {
        let folder = instance.gameFolder.resolvingSymlinksInPath().path
        let list = Paths.loadList(for: instance).path
        let games = Games.running().filter { game in
            guard let cwd = game.folder else { return game.command.contains(list) }
            return URL(fileURLWithPath: cwd).resolvingSymlinksInPath().path == folder
        }
        let state: GameState
        if games.isEmpty {
            state = .notRunning
        } else if games.contains(where: { $0.cyemerLoaded }) {
            state = .withCyemer
        } else {
            state = .withoutCyemer
        }
        publish { self.game = state }
        return state
    }

    private func publish(_ change: @escaping () -> Void) {
        DispatchQueue.main.async(execute: change)
    }
}

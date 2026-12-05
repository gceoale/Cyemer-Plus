import AppKit
import SwiftUI

@main
struct CyemerApp: App {
    @NSApplicationDelegateAdaptor(AppDelegate.self) private var delegate

    var body: some Scene {
        Window("Cyemer", id: "main") {
            ContentView(loader: delegate.loader)
                .frame(width: 440)
                .fixedSize(horizontal: false, vertical: true)
        }
        .windowResizability(.contentSize)
        .windowStyle(.hiddenTitleBar)
    }
}

final class AppDelegate: NSObject, NSApplicationDelegate {
    let loader = Loader()

    func applicationDidFinishLaunching(_ notification: Notification) {
        loader.start()
    }

    func applicationShouldTerminateAfterLastWindowClosed(_ sender: NSApplication) -> Bool {
        true
    }

    func applicationWillTerminate(_ notification: Notification) {
        loader.shutdown()
    }
}

struct ContentView: View {
    @ObservedObject var loader: Loader

    var body: some View {
        VStack(alignment: .leading, spacing: 18) {
            header
            loadToggle
            instancePicker
            statusRows
            if let message = loader.message {
                Text(message)
                    .font(.callout)
                    .foregroundStyle(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
            actions
            Divider()
            Text("This app doesn't need to stay open. While the switch is on, launching the instance from Prism loads Cyemer. Turning it off makes the next launch plain; a game already running keeps Cyemer until it closes. New builds from gradlew build load in-game through HotReload.")
                .font(.caption)
                .foregroundStyle(.secondary)
                .fixedSize(horizontal: false, vertical: true)
        }
        .padding(24)
        .padding(.top, 8)
    }

    private var header: some View {
        HStack(spacing: 14) {
            Image(nsImage: NSApp.applicationIconImage)
                .resizable()
                .frame(width: 52, height: 52)
            VStack(alignment: .leading, spacing: 2) {
                Text("Cyemer")
                    .font(.system(size: 26, weight: .bold, design: .rounded))
                Text(loader.jarNote)
                    .font(.callout)
                    .foregroundStyle(.secondary)
            }
            Spacer()
        }
    }

    private var loadToggle: some View {
        Toggle(isOn: $loader.loadEnabled) {
            VStack(alignment: .leading, spacing: 2) {
                Text("Load Cyemer into Minecraft")
                    .font(.headline)
                Text(loader.loadEnabled ? "Every launch of the instance loads Cyemer, from Prism or from here." : "Launches are plain Minecraft.")
                    .font(.callout)
                    .foregroundStyle(.secondary)
            }
        }
        .toggleStyle(.switch)
        .padding(14)
        .background(RoundedRectangle(cornerRadius: 10).fill(Color.primary.opacity(0.05)))
    }

    @ViewBuilder
    private var instancePicker: some View {
        if loader.instances.isEmpty {
            Text(loader.noInstancesReason ?? "Looking for Prism instances...")
                .font(.callout)
                .foregroundStyle(.secondary)
                .fixedSize(horizontal: false, vertical: true)
        } else {
            Picker("Instance", selection: $loader.selectedID) {
                ForEach(loader.instances) { instance in
                    Text(instance.name).tag(instance.id)
                }
            }
        }
    }

    private var statusRows: some View {
        VStack(alignment: .leading, spacing: 10) {
            row("Setup", setupText, setupColor)
            row("Mods folder", loader.modsNote, .green)
            row("Minecraft", gameText, gameColor)
        }
    }

    private func row(_ title: String, _ value: String, _ color: Color) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: 10) {
            Circle().fill(color).frame(width: 8, height: 8)
            Text(title)
                .frame(width: 92, alignment: .leading)
                .foregroundStyle(.secondary)
            Text(value)
                .fixedSize(horizontal: false, vertical: true)
            Spacer(minLength: 0)
        }
        .font(.callout)
    }

    private var actions: some View {
        HStack {
            Button {
                loader.play()
            } label: {
                Text(loader.launching ? "Starting..." : "Play")
                    .frame(minWidth: 90)
            }
            .keyboardShortcut(.defaultAction)
            .controlSize(.large)
            .disabled(loader.selected == nil || loader.launching || loader.game != .notRunning)

            Button("Show Files") { loader.showFolder() }
                .controlSize(.large)

            Spacer()

            Menu {
                Toggle("Start Minecraft when Cyemer opens", isOn: $loader.autoLaunch)
                Divider()
                Button("Remove Cyemer from this instance", role: .destructive) { loader.removeFromInstance() }
                    .disabled(loader.selected == nil)
            } label: {
                Image(systemName: "ellipsis.circle")
            }
            .menuStyle(.borderlessButton)
            .fixedSize()
        }
    }

    private var setupText: String {
        switch loader.setup {
        case .checking: return "Checking..."
        case .ready: return "Ready"
        case .working(let what): return what
        case .waitingForGame: return "Close Minecraft once to finish setting up"
        case .failed(let why): return why
        }
    }

    private var setupColor: Color {
        switch loader.setup {
        case .ready: return .green
        case .failed: return .red
        default: return .orange
        }
    }

    private var gameText: String {
        switch loader.game {
        case .notRunning: return "Not running"
        case .withCyemer: return "Running with Cyemer"
        case .withoutCyemer: return "Running without Cyemer. Restart it to load Cyemer."
        }
    }

    private var gameColor: Color {
        switch loader.game {
        case .notRunning: return .secondary
        case .withCyemer: return .green
        case .withoutCyemer: return .orange
        }
    }
}

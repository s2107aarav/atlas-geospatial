import AppKit
import Foundation

@MainActor
final class AtlasAppDelegate: NSObject, NSApplicationDelegate {
    private var window: NSWindow!
    private var runtime: Process?
    private var statusTimer: Timer?
    private var didOpenBrowser = false
    private var statusLabel: NSTextField!
    private var detailLabel: NSTextField!
    private var indicator: NSView!
    private var openButton: NSButton!
    private var logURL: URL!
    private var statusURL: URL!
    private var projectRoot: URL!

    func applicationDidFinishLaunching(_ notification: Notification) {
        guard let root = Bundle.main.object(forInfoDictionaryKey: "AtlasProjectRoot") as? String else {
            showStartupFailure("The project folder could not be located.")
            return
        }
        projectRoot = URL(fileURLWithPath: root, isDirectory: true)
        let support = FileManager.default.homeDirectoryForCurrentUser
            .appendingPathComponent("Library/Application Support/Atlas", isDirectory: true)
        statusURL = support.appendingPathComponent("runtime-status.json")
        logURL = support.appendingPathComponent("logs/atlas-runtime.log")
        try? FileManager.default.removeItem(at: statusURL)
        if let iconURL = Bundle.main.url(forResource: "Atlas", withExtension: "icns"),
           let appIcon = NSImage(contentsOf: iconURL) {
            NSApp.applicationIconImage = appIcon
        }
        buildWindow()
        startRuntime()
    }

    func applicationShouldTerminateAfterLastWindowClosed(_ sender: NSApplication) -> Bool { true }

    func applicationShouldTerminate(_ sender: NSApplication) -> NSApplication.TerminateReply {
        statusTimer?.invalidate()
        guard let runtime, runtime.isRunning else { return .terminateNow }
        setStatus("Stopping Atlas…", detail: "Closing the API, worker, interface, and services Atlas started.", tone: .orange)
        runtime.terminate()
        DispatchQueue.global(qos: .userInitiated).async { [weak self, weak runtime] in
            runtime?.waitUntilExit()
            DispatchQueue.main.async {
                self?.runtime = nil
                NSApp.reply(toApplicationShouldTerminate: true)
            }
        }
        return .terminateLater
    }

    private func buildWindow() {
        let rect = NSRect(x: 0, y: 0, width: 520, height: 375)
        window = NSWindow(contentRect: rect, styleMask: [.titled, .closable, .miniaturizable], backing: .buffered, defer: false)
        window.appearance = NSAppearance(named: .aqua)
        window.title = "Atlas Presenter"
        window.center()
        window.isReleasedWhenClosed = false
        window.contentView = NSView(frame: rect)
        window.contentView?.wantsLayer = true
        window.contentView?.layer?.backgroundColor = NSColor(calibratedRed: 0.965, green: 0.965, blue: 0.94, alpha: 1).cgColor

        let icon = NSImageView(frame: NSRect(x: 34, y: 278, width: 54, height: 54))
        icon.image = NSImage(named: NSImage.applicationIconName)
        icon.imageScaling = .scaleProportionallyUpOrDown
        window.contentView?.addSubview(icon)

        let title = label("Atlas", size: 25, weight: .semibold, color: NSColor(calibratedRed: 0.08, green: 0.20, blue: 0.15, alpha: 1))
        title.frame = NSRect(x: 101, y: 302, width: 300, height: 31)
        window.contentView?.addSubview(title)
        let subtitle = label("GEOSPATIAL INTELLIGENCE WORKSPACE", size: 10, weight: .medium, color: NSColor(calibratedRed: 0.36, green: 0.42, blue: 0.38, alpha: 1))
        subtitle.frame = NSRect(x: 103, y: 286, width: 330, height: 14)
        window.contentView?.addSubview(subtitle)

        let card = NSView(frame: NSRect(x: 28, y: 110, width: 464, height: 153))
        card.wantsLayer = true
        card.layer?.backgroundColor = NSColor.white.cgColor
        card.layer?.cornerRadius = 14
        card.layer?.borderWidth = 1
        card.layer?.borderColor = NSColor(calibratedWhite: 0.87, alpha: 1).cgColor
        window.contentView?.addSubview(card)

        indicator = NSView(frame: NSRect(x: 22, y: 111, width: 10, height: 10))
        indicator.wantsLayer = true
        indicator.layer?.cornerRadius = 5
        card.addSubview(indicator)
        statusLabel = label("Starting Atlas…", size: 16, weight: .semibold, color: NSColor(calibratedRed: 0.08, green: 0.20, blue: 0.15, alpha: 1))
        statusLabel.frame = NSRect(x: 44, y: 104, width: 390, height: 24)
        card.addSubview(statusLabel)
        detailLabel = label("Checking services and preparing the project workspace.", size: 12, weight: .regular, color: NSColor(calibratedRed: 0.34, green: 0.39, blue: 0.36, alpha: 1))
        detailLabel.frame = NSRect(x: 44, y: 65, width: 390, height: 33)
        detailLabel.maximumNumberOfLines = 2
        card.addSubview(detailLabel)

        let note = label("Quit this window to stop the processes Atlas starts.", size: 11, weight: .regular, color: NSColor(calibratedRed: 0.38, green: 0.43, blue: 0.40, alpha: 1))
        note.frame = NSRect(x: 44, y: 25, width: 390, height: 17)
        card.addSubview(note)

        openButton = NSButton(title: "Open Atlas", target: self, action: #selector(openAtlas))
        openButton.frame = NSRect(x: 28, y: 44, width: 218, height: 42)
        openButton.bezelStyle = .rounded
        openButton.controlSize = .large
        openButton.keyEquivalent = "\r"
        openButton.isEnabled = false
        openButton.contentTintColor = .white
        openButton.attributedTitle = NSAttributedString(string: "Open Atlas", attributes: [
            .foregroundColor: NSColor.white,
            .font: NSFont.systemFont(ofSize: 13, weight: .semibold),
        ])
        openButton.wantsLayer = true
        openButton.layer?.backgroundColor = NSColor(calibratedRed: 0.12, green: 0.34, blue: 0.25, alpha: 1).cgColor
        openButton.layer?.cornerRadius = 9
        window.contentView?.addSubview(openButton)

        let logButton = NSButton(title: "Open startup log", target: self, action: #selector(openLog))
        logButton.frame = NSRect(x: 260, y: 48, width: 232, height: 34)
        logButton.bezelStyle = .rounded
        logButton.contentTintColor = NSColor(calibratedRed: 0.08, green: 0.20, blue: 0.15, alpha: 1)
        window.contentView?.addSubview(logButton)

        let footer = label("Your local satellite images and case data stay in this project.", size: 10, weight: .regular, color: NSColor(calibratedRed: 0.44, green: 0.48, blue: 0.45, alpha: 1))
        footer.alignment = .center
        footer.frame = NSRect(x: 30, y: 18, width: 460, height: 15)
        window.contentView?.addSubview(footer)

        window.makeKeyAndOrderFront(nil)
        NSApp.activate(ignoringOtherApps: true)
    }

    private func label(_ text: String, size: CGFloat, weight: NSFont.Weight, color: NSColor) -> NSTextField {
        let field = NSTextField(labelWithString: text)
        field.font = .systemFont(ofSize: size, weight: weight)
        field.textColor = color
        field.lineBreakMode = .byWordWrapping
        return field
    }

    private func startRuntime() {
        let script = projectRoot.appendingPathComponent("scripts/atlas-runtime.py")
        guard FileManager.default.fileExists(atPath: script.path) else {
            setStatus("Launcher setup is incomplete", detail: "The Atlas runtime script is missing from the project folder.", tone: .red)
            return
        }
        let task = Process()
        task.executableURL = URL(fileURLWithPath: "/usr/bin/python3")
        task.arguments = [script.path, projectRoot.path]
        task.currentDirectoryURL = projectRoot
        task.environment = [
            "PATH": "/opt/homebrew/bin:/opt/homebrew/sbin:/usr/local/bin:/usr/bin:/bin:/usr/sbin:/sbin",
            "HOME": FileManager.default.homeDirectoryForCurrentUser.path,
            "USER": NSUserName(),
            "TMPDIR": NSTemporaryDirectory(),
        ]
        task.standardOutput = FileHandle.nullDevice
        task.standardError = FileHandle.nullDevice
        task.terminationHandler = { [weak self] task in
            DispatchQueue.main.async {
                guard let self else { return }
                self.runtime = nil
                self.statusTimer?.invalidate()
                if task.terminationStatus != 0 {
                    let detail = (try? Data(contentsOf: self.statusURL))
                        .flatMap { try? JSONSerialization.jsonObject(with: $0) as? [String: Any] }
                        .flatMap { $0["message"] as? String }
                        ?? "Open the startup log for the missing service or setup step."
                    self.setStatus("Atlas could not start", detail: detail, tone: .red)
                } else if !self.statusLabel.stringValue.hasPrefix("Atlas is stopping") {
                    self.setStatus("Atlas has stopped", detail: "Everything started by Atlas has been shut down.", tone: .gray)
                }
                self.openButton.isEnabled = false
            }
        }
        do {
            try task.run()
            runtime = task
            statusTimer = Timer.scheduledTimer(withTimeInterval: 1, repeats: true) { [weak self] _ in
                Task { @MainActor in self?.refreshStatus() }
            }
            refreshStatus()
        } catch {
            setStatus("Atlas could not start", detail: error.localizedDescription, tone: .red)
        }
    }

    private func refreshStatus() {
        guard let data = try? Data(contentsOf: statusURL),
              let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else { return }
        let phase = json["phase"] as? String ?? "checking"
        let message = json["message"] as? String ?? "Starting Atlas…"
        let ready = json["ready"] as? Bool ?? false
        let error = json["error"] as? Bool ?? false
        setStatus(ready ? "Atlas is ready" : (error ? "Atlas could not start" : message),
                  detail: ready ? "The interface, API, database, and worker are running." : message,
                  tone: ready ? .green : (error ? .red : .orange))
        openButton.isEnabled = ready
        if phase == "ready" && !didOpenBrowser {
            didOpenBrowser = true
            openAtlas()
        }
    }

    private func setStatus(_ title: String, detail: String, tone: NSColor) {
        statusLabel?.stringValue = title
        detailLabel?.stringValue = detail
        indicator?.layer?.backgroundColor = tone.cgColor
    }

    @objc private func openAtlas() {
        NSWorkspace.shared.open(URL(string: "http://localhost:5173")!)
    }

    @objc private func openLog() {
        if FileManager.default.fileExists(atPath: logURL.path) { NSWorkspace.shared.open(logURL) }
        else { NSWorkspace.shared.open(projectRoot.appendingPathComponent("docs/ATLAS_PRESENTATION.md")) }
    }

    private func showStartupFailure(_ message: String) {
        let alert = NSAlert()
        alert.messageText = "Atlas could not start"
        alert.informativeText = message
        alert.runModal()
        NSApp.terminate(nil)
    }
}

@main
enum AtlasLauncher {
    @MainActor
    static func main() {
        let app = NSApplication.shared
        app.setActivationPolicy(.regular)
        let delegate = AtlasAppDelegate()
        app.delegate = delegate
        app.run()
    }
}

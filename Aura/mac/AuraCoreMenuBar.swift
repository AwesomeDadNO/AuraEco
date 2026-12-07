import AppKit
import Foundation

final class AuraCoreMenuBar: NSObject, NSApplicationDelegate {
    private let statusItem = NSStatusBar.system.statusItem(withLength: NSStatusItem.variableLength)
    private let baseURL = URL(string: "http://127.0.0.1:8989")!
    private var server: Process?
    private var timer: Timer?
    private var attachedToExistingServer = false
    private var quitAfterStop = false
    private var lastAction = ""
    private var launching = false

    func applicationDidFinishLaunching(_ notification: Notification) {
        NSApp.setActivationPolicy(.accessory)
        buildMenu()
        refreshStatus()
        startIfNeeded()
        timer = Timer.scheduledTimer(withTimeInterval: 2, repeats: true) { [weak self] _ in
            self?.refreshStatus()
        }
    }

    func applicationWillTerminate(_ notification: Notification) {
        timer?.invalidate()
    }

    private func buildMenu() {
        let menu = NSMenu()
        let state = NSMenuItem(title: "AuraCore kobler til …", action: nil, keyEquivalent: "")
        state.tag = 100
        menu.addItem(state)
        menu.addItem(.separator())
        menu.addItem(item("Åpne AuraCore", #selector(openDashboard)))
        menu.addItem(item("Start server", #selector(startServer)))
        menu.addItem(item("Start server på nytt", #selector(restartServer)))
        menu.addItem(item("Stopp server", #selector(stopServer)))
        menu.addItem(.separator())
        menu.addItem(item("Avslutt AuraCore", #selector(quitAuraCore)))
        statusItem.menu = menu
    }

    private func item(_ title: String, _ action: Selector) -> NSMenuItem {
        let result = NSMenuItem(title: title, action: action, keyEquivalent: "")
        result.target = self
        return result
    }

    private func refreshStatus() {
        request("GET", path: "/api/v1/link/info") { [weak self] _, data in
            guard let self else { return }
            let active = data != nil
            DispatchQueue.main.async {
                self.setActive(active)
                if active && self.server == nil { self.attachedToExistingServer = true }
                if !active, let process = self.server, !process.isRunning {
                    let code = process.terminationStatus
                    self.server = nil
                    if code == 75 && !self.quitAfterStop {
                        self.launchServer()
                    } else if self.quitAfterStop {
                        NSApp.terminate(nil)
                    }
                } else if !active && self.quitAfterStop {
                    NSApp.terminate(nil)
                } else if !active && self.lastAction == "restart" {
                    self.lastAction = ""
                    self.attachedToExistingServer = false
                    self.launchServer()
                } else if !active {
                    self.attachedToExistingServer = false
                }
            }
        }
    }

    private func setActive(_ active: Bool) {
        if let state = statusItem.menu?.item(withTag: 100) {
            state.title = active ? "AuraCore aktiv" : "AuraCore stoppet"
        }
        statusItem.button?.image = statusImage(active: active)
        statusItem.button?.toolTip = active ? "AuraCore kjører" : "AuraCore er stoppet"
    }

    private func statusImage(active: Bool) -> NSImage {
        let image = NSImage(size: NSSize(width: 18, height: 18), flipped: false) { rect in
            let barColor = NSColor.labelColor
            barColor.setFill()
            let heights: [CGFloat] = [5, 10, 15, 10, 6]
            for (index, height) in heights.enumerated() {
                NSBezierPath(roundedRect: NSRect(x: CGFloat(1 + index * 3), y: (18 - height) / 2, width: 2, height: height), xRadius: 1, yRadius: 1).fill()
            }
            (active ? NSColor.systemGreen : NSColor.systemGray).setFill()
            NSBezierPath(ovalIn: NSRect(x: 12, y: 0, width: 6, height: 6)).fill()
            return true
        }
        image.isTemplate = false
        return image
    }

    @objc private func openDashboard() {
        NSWorkspace.shared.open(baseURL)
    }

    @objc private func startServer() {
        guard server == nil && !attachedToExistingServer else { return }
        startIfNeeded()
    }

    @objc private func restartServer() {
        lastAction = "restart"
        request("POST", path: "/api/v1/admin/server/restart") { [weak self] ok, _ in
            if ok == nil {
                self?.lastAction = ""
                self?.attachedToExistingServer = false
                self?.launchServer()
            }
        }
    }

    @objc private func stopServer() {
        lastAction = "quit"
        request("POST", path: "/api/v1/admin/server/quit") { _, _ in }
    }

    @objc private func quitAuraCore() {
        quitAfterStop = true
        if server == nil && !attachedToExistingServer {
            NSApp.terminate(nil)
            return
        }
        request("POST", path: "/api/v1/admin/server/quit") { [weak self] ok, _ in
            if ok == nil {
                self?.quitAfterStop = false
                NSApp.terminate(nil)
            }
        }
    }

    private func launchServer() {
        guard !launching && server == nil else { return }
        launching = true
        let executable = Bundle.main.bundleURL.appendingPathComponent("Contents/MacOS/AuraCoreServer")
        guard FileManager.default.isExecutableFile(atPath: executable.path) else { launching = false; return }
        let process = Process()
        process.executableURL = executable
        process.arguments = ["-open", "never"]
        var environment = ProcessInfo.processInfo.environment
        environment["AURACORE_SUPERVISED"] = "1"
        process.environment = environment
        process.terminationHandler = { [weak self] process in
            DispatchQueue.main.async {
                guard let self else { return }
                self.launching = false
                self.server = nil
                if process.terminationStatus == 75 && !self.quitAfterStop {
                    self.launchServer()
                } else if self.quitAfterStop {
                    NSApp.terminate(nil)
                } else {
                    self.setActive(false)
                }
            }
        }
        do {
            try process.run()
            server = process
            attachedToExistingServer = false
        } catch {
            launching = false
            setActive(false)
        }
    }

    private func startIfNeeded() {
        guard server == nil && !launching else { return }
        request("GET", path: "/api/v1/link/info") { [weak self] data, _ in
            guard let self else { return }
            DispatchQueue.main.async {
                if data != nil {
                    self.attachedToExistingServer = true
                    self.setActive(true)
                } else {
                    self.attachedToExistingServer = false
                    self.launchServer()
                }
            }
        }
    }

    private func request(_ method: String, path: String, completion: @escaping (Data?, Data?) -> Void) {
        let url = URL(string: path, relativeTo: baseURL)!.absoluteURL
        var request = URLRequest(url: url)
        request.httpMethod = method
        request.timeoutInterval = 2
        URLSession.shared.dataTask(with: request) { data, response, _ in
            let status = (response as? HTTPURLResponse)?.statusCode ?? 0
            completion((200..<300).contains(status) ? data ?? Data() : nil, data)
        }.resume()
    }
}

let application = NSApplication.shared
let delegate = AuraCoreMenuBar()
application.delegate = delegate
application.run()

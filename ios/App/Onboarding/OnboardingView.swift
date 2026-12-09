import SwiftUI
import ClackpadCore

/// First-run guided setup. Kotlin source: SettingsActivity tour (`tour`, `sizeChooser`,
/// `tutorial_seen`) and the Android "enable the keyboard" checklist, adapted to iOS:
/// adding a keyboard happens in the Settings app, so this explains where, watches for it,
/// and is honest about Full Access.
struct OnboardingView: View {
    @EnvironmentObject var model: AppModel
    @Environment(\.dismiss) private var dismiss
    @State private var step = 0
    @State private var testText = ""
    private let steps = 5

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                TabView(selection: $step) {
                    welcome.tag(0)
                    size.tag(1)
                    addKeyboard.tag(2)
                    FullAccessExplainerContent().padding().tag(3)
                    tryIt.tag(4)
                }
                .tabViewStyle(.page(indexDisplayMode: .always))
                .indexViewStyle(.page(backgroundDisplayMode: .always))
                HStack {
                    if step > 0 { Button("Back") { withAnimation { step -= 1 } } }
                    Spacer()
                    Button(step == steps - 1 ? "Done" : "Next") {
                        if step == steps - 1 { finish() } else { withAnimation { step += 1 } }
                    }
                    .buttonStyle(.borderedProminent)
                }
                .padding()
            }
            .background(Theme.bg)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Skip") { finish() } } }
        }
        .onAppear { model.refreshKeyboardState() }
    }

    private func finish() {
        model.write("tutorial_seen", true)
        dismiss()
    }

    private func page<C: View>(_ title: String, _ symbol: String, @ViewBuilder _ content: () -> C) -> some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                Image(systemName: symbol).font(.system(size: 44)).foregroundStyle(Theme.accent)
                Text(title).font(.largeTitle.bold())
                content()
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding()
        }
    }

    private var welcome: some View {
        page("Welcome to Clackpad", "keyboard") {
            Text("A split QWERTY built for thumbs, with glide typing, a precision trackpad and real, layered haptics.")
            Text("Everything runs on your iPhone. Clackpad has no account, no analytics and collects nothing.")
                .foregroundStyle(Theme.sub)
        }
    }

    private static let sizes: [(String, Double, String)] = [("Compact", 0.9, "for dainty fingers"), ("Medium", 1.15, "balanced"), ("Large", 1.4, "easy to hit")]

    private var size: some View {
        page("Pick your size", "arrow.up.and.down.square") {
            let cur = model.prefs.float("key_h", 1.2)
            let sel = Self.sizes.min { abs($0.1 - cur) < abs($1.1 - cur) }?.1
            HStack(spacing: 10) {
                ForEach(Self.sizes, id: \.0) { s in
                    Button { model.write("key_h", s.1) } label: {
                        VStack(spacing: 6) {
                            Text(s.0).font(.headline)
                            Text(s.2).font(.caption).foregroundStyle(Theme.sub).multilineTextAlignment(.center)
                        }
                        .frame(maxWidth: .infinity, minHeight: 80)
                        .background(RoundedRectangle(cornerRadius: 14).stroke(sel == s.1 ? Theme.accent : Color.white.opacity(0.15), lineWidth: sel == s.1 ? 2.5 : 1))
                    }
                    .buttonStyle(.plain)
                    .foregroundStyle(sel == s.1 ? Theme.accent : Theme.fg)
                    .accessibilityAddTraits(sel == s.1 ? .isSelected : [])
                }
            }
            Text("You can fine-tune key height any time in Settings › Keys.").font(.footnote).foregroundStyle(Theme.sub)
        }
    }

    private var addKeyboard: some View {
        page("Add Clackpad", "plus.rectangle.on.rectangle") {
            VStack(alignment: .leading, spacing: 10) {
                instruction(1, "Open the Settings app.")
                instruction(2, "Go to General › Keyboard › Keyboards.")
                instruction(3, "Tap Add New Keyboard… and choose Clackpad.")
                instruction(4, "In any text field, hold the globe key and pick Clackpad.")
            }
            Button("Open Settings") { SystemSettings.open() }.buttonStyle(.bordered)
            Text("iOS opens Clackpad's own page; go back one level to Settings, then into General.")
                .font(.caption).foregroundStyle(Theme.sub)
            status
        }
    }

    @ViewBuilder private var status: some View {
        switch model.keyboardState {
        case .notAdded: Label("Not added yet", systemImage: "circle.dashed").foregroundStyle(Theme.sub)
        case .addedNoFullAccess: Label("Clackpad is added", systemImage: "checkmark.circle.fill").foregroundStyle(Color(hex: "#3DDC84"))
        case .ready: Label("Clackpad is added, with Full Access", systemImage: "checkmark.seal.fill").foregroundStyle(Color(hex: "#3DDC84"))
        }
    }

    private func instruction(_ n: Int, _ text: String) -> some View {
        HStack(alignment: .top, spacing: 10) {
            Text("\(n)").font(.headline).frame(width: 26, height: 26).background(Circle().fill(Theme.card))
            Text(text)
        }
    }

    private var tryIt: some View {
        page("Make it yours", "paintpalette") {
            Text("Pick a look, then try it below. Switch to Clackpad with the globe key.")
            QuickThemeRow()
            TextField("Type here to try Clackpad", text: $testText, axis: .vertical)
                .lineLimit(3...6)
                .padding(12)
                .background(RoundedRectangle(cornerRadius: 12).fill(Theme.card))
            Text("Open any section in Settings to theme the keycaps, rearrange the row and add gestures, with a live preview.")
                .font(.footnote).foregroundStyle(Theme.sub)
        }
    }
}

/// "What Full Access allows" as its own screen (Settings › Privacy, Home status card).
struct FullAccessExplainerView: View {
    var body: some View {
        ScrollView { FullAccessExplainerContent().padding() }
            .background(Theme.bg)
            .navigationTitle("Full Access")
            .navigationBarTitleDisplayMode(.inline)
    }
}

/// The honest Full Access explanation: what it unlocks, what it does not mean.
struct FullAccessExplainerContent: View {
    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            Label("Full Access is optional", systemImage: "lock.open").font(.title2.bold())
            Text("Typing, glide, autocorrect, suggestions and the trackpad all work without it.")
            Text("With Full Access, the keyboard can also:").font(.headline)
            bullet("waveform", "Vibrate: iOS only lets keyboards use haptics with Full Access.")
            bullet("slider.horizontal.3", "Use the settings, themes, notes and words you set up in this app. iOS only shares the App Group storage with keyboards that have Full Access; without it the keyboard uses its defaults.")
            bullet("doc.on.clipboard", "Keep a clipboard history and paste images, GIFs and stickers.")
            bullet("speaker.wave.2", "Play Clackpad's own key sounds.")
            bullet("network", "Reach the network, but only for things you turn on: online GIF search with your Tenor key, or AI with your own endpoint. Both are off by default.")
            Text("What Clackpad never does").font(.headline)
            Text("iOS warns that a keyboard with Full Access could transmit what you type. Clackpad doesn't: it has no analytics, no tracking and no server of its own, and it learns nothing in password or other private fields. Clackpad collects nothing.")
            Text("To turn it on: Settings › General › Keyboard › Keyboards › Clackpad › Allow Full Access.")
                .font(.footnote).foregroundStyle(Theme.sub)
            Button("Open Settings") { SystemSettings.open() }.buttonStyle(.bordered)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private func bullet(_ symbol: String, _ text: String) -> some View {
        HStack(alignment: .top, spacing: 10) {
            Image(systemName: symbol).frame(width: 24).foregroundStyle(Theme.accent)
            Text(text)
        }
    }
}

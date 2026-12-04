import SwiftUI

/// The container app iOS requires for a custom keyboard extension to be
/// installable. It has no typing surface of its own — its only job is to
/// exist so `KeyboardExtension` can be enabled under
/// Settings > General > Keyboard > Keyboards.
@main
struct ClackpadApp: App {
    var body: some Scene {
        WindowGroup {
            ContentView()
        }
    }
}

struct ContentView: View {
    var body: some View {
        VStack(spacing: 16) {
            Text("Clackpad").font(.largeTitle).bold()
            Text("To start typing with Clackpad, enable it under:")
                .multilineTextAlignment(.center)
            Text("Settings ▸ General ▸ Keyboard ▸ Keyboards ▸ Add New Keyboard ▸ Clackpad")
                .font(.callout)
                .multilineTextAlignment(.center)
                .padding(.horizontal)
            Text("Full Access is not required — Clackpad's core typing (autocorrect, suggestions, glide typing) works entirely on-device.")
                .font(.footnote)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
                .padding(.horizontal)
            Text("Clackpad has no analytics, no tracking and no network access. The only crash data that can ever exist is what Apple itself collects for TestFlight / App Store builds if you opted in to share it with developers in iOS Settings; Clackpad adds no reporting of its own.")
                .font(.footnote)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
                .padding(.horizontal)
        }
        .padding()
    }
}

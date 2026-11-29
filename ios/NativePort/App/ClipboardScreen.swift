import SwiftUI
import UIKit
import UniformTypeIdentifiers

struct ClipboardScreen: View {
    @State private var shelf = ClipboardShelf()
    @State private var draft = ""
    @State private var saveError = false

    var body: some View {
        List {
            Section {
                TextEditor(text: $draft)
                    .frame(minHeight: 75)
                    .accessibilityLabel("Clip text")
                Button("Save clip") {
                    update { $0.add(draft) }
                    if !saveError { draft = "" }
                }
                .disabled(draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ||
                          draft.utf8.count > ClipboardShelf.maxLength)
            } header: {
                Text("New clip")
            } footer: {
                Text("Enter text or use Paste. Saved clips are available from the Clackpad keyboard.")
            }
            Section {
                NavigationLink(destination: MediaShelfScreen()) {
                    Label("GIFs and Stickers", systemImage: "photo.on.rectangle")
                }
                Picker("Remove unpinned clips after", selection: Binding(
                    get: { shelf.expiry }, set: { expiry in update { $0.expiry = expiry; $0.prune() } }
                )) {
                    ForEach(ClipboardShelf.Expiry.allCases, id: \.self) { Text($0.rawValue) }
                }
            }
            Section("Saved clips") {
                if shelf.clips.isEmpty { Text("No saved clips.").foregroundStyle(.secondary) }
                ForEach(shelf.clips.sorted { $0.pinned && !$1.pinned }) { clip in
                    VStack(alignment: .leading, spacing: 6) {
                        Text(clip.text).lineLimit(4)
                        if clip.pinned {
                            Label("Pinned", systemImage: "pin").font(.caption).foregroundStyle(.secondary)
                        }
                    }
                    .contextMenu {
                        Button("Copy", systemImage: "doc.on.doc") {
                            UIPasteboard.general.setItems([[UTType.plainText.identifier: clip.text]], options: [.localOnly: true])
                        }
                        Button(clip.pinned ? "Unpin" : "Pin", systemImage: clip.pinned ? "pin.slash" : "pin") {
                            update { value in
                                if let index = value.clips.firstIndex(where: { $0.id == clip.id }) {
                                    value.clips[index].pinned.toggle()
                                }
                            }
                        }
                        Button("Delete", systemImage: "trash", role: .destructive) {
                            update { $0.clips.removeAll { $0.id == clip.id } }
                        }
                    }
                    .swipeActions {
                        Button(role: .destructive) { update { $0.clips.removeAll { $0.id == clip.id } } } label: {
                            Label("Delete", systemImage: "trash")
                        }
                    }
                }
            }
        }
        .navigationTitle("Clipboard")
        .task { shelf = ClipboardShelf.load() }
        .alert("The clipboard shelf couldn’t be saved", isPresented: $saveError) {}
    }

    private func update(_ change: (inout ClipboardShelf) -> Void) {
        var updated = shelf
        change(&updated)
        do {
            try updated.save()
            shelf = updated
            saveError = false
        } catch {
            saveError = true
        }
    }
}

import UIKit
import UniformTypeIdentifiers

final class JotpadShareController: UIViewController {
    private let textView = UITextView()
    private let save = UIButton(type: .system)
    private let status = UILabel()

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = .systemBackground
        let title = UILabel()
        title.text = "Save to Jotpad"
        title.font = .preferredFont(forTextStyle: .title2)
        title.adjustsFontForContentSizeCategory = true
        status.font = .preferredFont(forTextStyle: .footnote)
        status.text = "Opening shared text…"
        status.textColor = .secondaryLabel
        status.numberOfLines = 0
        textView.font = .preferredFont(forTextStyle: .body)
        textView.adjustsFontForContentSizeCategory = true
        textView.accessibilityLabel = "Shared note Markdown"
        textView.layer.borderColor = UIColor.separator.cgColor
        textView.layer.borderWidth = 1
        textView.layer.cornerRadius = 8
        textView.isEditable = false

        save.setTitle("Save note", for: .normal)
        save.isEnabled = false
        save.addTarget(self, action: #selector(saveNote), for: .touchUpInside)
        let cancel = UIButton(type: .system)
        cancel.setTitle("Cancel", for: .normal)
        cancel.addTarget(self, action: #selector(close), for: .touchUpInside)
        let actions = UIStackView(arrangedSubviews: [cancel, save])
        actions.distribution = .fillEqually
        let stack = UIStackView(arrangedSubviews: [title, status, textView, actions])
        stack.axis = .vertical
        stack.spacing = 12
        stack.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(stack)
        NSLayoutConstraint.activate([
            stack.topAnchor.constraint(equalTo: view.safeAreaLayoutGuide.topAnchor, constant: 18),
            stack.leadingAnchor.constraint(equalTo: view.layoutMarginsGuide.leadingAnchor),
            stack.trailingAnchor.constraint(equalTo: view.layoutMarginsGuide.trailingAnchor),
            stack.bottomAnchor.constraint(equalTo: view.keyboardLayoutGuide.topAnchor, constant: -14),
            actions.heightAnchor.constraint(greaterThanOrEqualToConstant: 44)
        ])
        loadText()
    }

    private func loadText() {
        let items = extensionContext?.inputItems.compactMap { $0 as? NSExtensionItem } ?? []
        if let text = items.compactMap({ $0.attributedContentText?.string }).first, !text.isEmpty {
            loaded(text)
            return
        }
        guard let provider = items.compactMap(\.attachments).flatMap({ $0 })
            .first(where: { $0.hasItemConformingToTypeIdentifier(UTType.text.identifier) }) else {
            loaded(nil)
            return
        }
        provider.loadItem(forTypeIdentifier: UTType.text.identifier, options: nil) { [weak self] value, _ in
            let content: String?
            switch value {
            case let text as String: content = text
            case let data as Data where data.count <= JotpadInboxItem.maxBytes:
                content = String(data: data, encoding: .utf8)
            case let file as URL:
                content = Self.read(file)
            default: content = nil
            }
            DispatchQueue.main.async { self?.loaded(content) }
        }
    }

    private static func read(_ file: URL) -> String? {
        let scoped = file.startAccessingSecurityScopedResource()
        defer { if scoped { file.stopAccessingSecurityScopedResource() } }
        guard file.isFileURL, let handle = try? FileHandle(forReadingFrom: file) else { return nil }
        defer { try? handle.close() }
        guard let data = try? handle.read(upToCount: JotpadInboxItem.maxBytes + 1),
              data.count <= JotpadInboxItem.maxBytes else { return nil }
        if data.starts(with: [0xff, 0xfe]) || data.starts(with: [0xfe, 0xff]) {
            return String(data: data, encoding: .utf16)
        }
        return String(data: data, encoding: .utf8)
    }

    private func loaded(_ text: String?) {
        guard let text, text.utf8.count <= JotpadInboxItem.maxBytes, !text.contains("\0") else {
            status.text = "Choose a text or Markdown item under 2 MB."
            return
        }
        textView.isEditable = true
        textView.text = text
        status.text = "Review the text before saving it to Jotpad."
        save.isEnabled = true
    }

    @objc private func saveNote() {
        do {
            try JotpadInboxItem.enqueue(textView.text)
            extensionContext?.completeRequest(returningItems: nil)
        } catch {
            status.text = "The note couldn’t be saved. Check the text size and try again."
        }
    }

    @objc private func close() {
        extensionContext?.cancelRequest(withError: CocoaError(.userCancelled))
    }
}

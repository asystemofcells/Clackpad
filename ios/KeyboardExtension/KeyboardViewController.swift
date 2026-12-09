import UIKit
import ClackpadCore
import ClackpadKit

/// Entry point for the iOS keyboard extension: a thin `UIInputViewController` that
/// forwards every lifecycle call to `KeyboardController` (ports `HorizKeebService`'s
/// `InputMethodService` overrides: onCreate / onStartInputView / onFinishInputView /
/// onUpdateSelection / onConfigurationChanged / onTrimMemory). All keyboard logic lives in
/// `ClackpadKit/Controller`.
final class KeyboardViewController: UIInputViewController {
    private var controller: KeyboardController!

    override func loadView() {
        // UIInputView + UIInputViewAudioFeedback: required for playInputClick (the system key click).
        let v = ClackpadInputView(frame: .zero, inputViewStyle: .keyboard)
        v.allowsSelfSizing = true
        view = v
    }

    override func viewDidLoad() {
        super.viewDidLoad()
        Prefs.shared = Prefs(store: AppGroup.prefStore())
        Resources.shared = Resources(baseURL: Bundle.main.resourceURL ?? Bundle(for: Self.self).bundleURL)
        controller = KeyboardController(viewController: self, prefs: .shared, resources: .shared)
        controller.install(in: view)
    }

    override func viewWillAppear(_ animated: Bool) {
        super.viewWillAppear(animated)
        controller.viewWillAppear()
    }

    override func viewDidAppear(_ animated: Bool) {
        super.viewDidAppear(animated)
        controller.viewDidAppear()
    }

    override func viewWillDisappear(_ animated: Bool) {
        super.viewWillDisappear(animated)
        controller.viewWillDisappear()
    }

    override func viewDidLayoutSubviews() {
        super.viewDidLayoutSubviews()
        controller.viewDidLayoutSubviews()
    }

    override func viewWillTransition(to size: CGSize, with coordinator: UIViewControllerTransitionCoordinator) {
        super.viewWillTransition(to: size, with: coordinator)
        controller.viewWillTransition(to: size)
    }

    override func traitCollectionDidChange(_ previousTraitCollection: UITraitCollection?) {
        super.traitCollectionDidChange(previousTraitCollection)
        controller.traitCollectionDidChange()
    }

    override func textWillChange(_ textInput: UITextInput?) {
        super.textWillChange(textInput)
        controller.textWillChange()
    }

    override func textDidChange(_ textInput: UITextInput?) {
        super.textDidChange(textInput)
        controller.textDidChange()
    }

    override func selectionWillChange(_ textInput: UITextInput?) {
        super.selectionWillChange(textInput)
    }

    override func selectionDidChange(_ textInput: UITextInput?) {
        super.selectionDidChange(textInput)
        controller.selectionDidChange()
    }

    override func didReceiveMemoryWarning() {
        super.didReceiveMemoryWarning()
        controller.didReceiveMemoryWarning()
    }
}

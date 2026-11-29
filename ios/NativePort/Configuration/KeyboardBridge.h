#import <UIKit/UIKit.h>

// UIKit can return nil while the host disconnects, even though the protocol
// declares this property nonnull. Import the return value as an Optional.
static inline NSUUID * _Nullable ClackpadDocumentIdentifier(id<UITextDocumentProxy> _Nonnull proxy) {
    return proxy.documentIdentifier;
}

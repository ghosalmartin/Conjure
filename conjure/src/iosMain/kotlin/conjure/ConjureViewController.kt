package conjure

import androidx.compose.ui.window.ComposeUIViewController
import platform.UIKit.UIViewController

/**
 * Conjure in UIKit, or in SwiftUI through a UIViewControllerRepresentable: [spellbook]'s content, showing what [link]
 * resolves to, or with no link the component `app`. Push it, present it or add it as a child, as any view controller.
 */
public fun ConjureViewController(spellbook: Spellbook, link: String? = null): UIViewController =
    ComposeUIViewController { Conjure(spellbook, link) }

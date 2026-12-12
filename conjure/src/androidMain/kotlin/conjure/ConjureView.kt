package conjure

import android.content.Context
import android.util.AttributeSet
import android.widget.FrameLayout
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy

/**
 * Conjure in a View layout, for an app not written in Compose: set [spellbook], and [link] for one screen, or leave
 * it null for the component `app`. Its composition lasts as long as the window it is attached to, or the Fragment's
 * view if it is in one.
 */
public class ConjureView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : FrameLayout(context, attrs) {
    private var book by mutableStateOf<Spellbook?>(null)
    private var shown by mutableStateOf<String?>(null)

    /** Whose content it draws. */
    public var spellbook: Spellbook?
        get() = book
        set(value) { book = value }

    /** The link of the screen it draws; null for the component `app`. */
    public var link: String?
        get() = shown
        set(value) { shown = value }

    init {
        addView(ComposeView(context).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent { book?.let { Conjure(it, shown) } }
        })
    }
}

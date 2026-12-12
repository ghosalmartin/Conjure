package conjure

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

/**
 * Going back, as content keeps navigation: [possible] when `session.stack` holds a screen to go back from, and [go]
 * performs `{"back": true}`. Platforms hand it to their own back gesture, button or key; when it isn't possible,
 * they do what they would do anyway, such as leaving the app.
 */
public class Back(public val possible: Boolean, public val go: () -> Unit)

/** The [Back] for now, kept up to date with `session.stack`. */
@Composable
public fun rememberBack(): Back {
    val possible = !(valueAt("session.stack") as? List<*>).isNullOrEmpty()
    val perform = rememberPerform()
    return remember(possible, perform) { Back(possible) { perform(BACK, null) } }
}

private val BACK = mapOf("back" to true)

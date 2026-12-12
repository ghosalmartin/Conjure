package conjure

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/** On desktop there is neither Google Pay nor Apple Pay: none is available, and each payment fails, unless the app gives [FakePayments]. */
internal actual fun platformPayments(): Payments = Payments.Unavailable("Payments aren't available on desktop")

/** On desktop a `payButton` is a plain button. */
internal actual val nativePayButtons: Boolean = false

@Composable
internal actual fun NativePayButton(kind: String, style: String, corners: Double?, networks: List<String>, enabled: Boolean, onTap: () -> Unit, modifier: Modifier) {}

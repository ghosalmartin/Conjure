package conjure

import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import kotlin.test.Test
import kotlin.test.assertEquals

class DropInTest {
    @Test
    fun `the app's MaterialTheme becomes Conjure's colour tokens`() {
        val colours = hostColours(lightColorScheme(primary = Color(0xFF6200EE), onPrimary = Color.White, error = Color(0xFFB00020)))["colors"] as Map<*, *>
        val look = Look(mapOf("colors" to colours))
        assertEquals(Color(0xFF6200EE), look.colour("accent"))
        assertEquals(Color.White, look.colour("onAccent"))
        assertEquals(Color(0xFFB00020), look.colour("danger"))
        assertEquals(Color(0xFF6200EE).copy(alpha = 0.5f), look.colour("accent/50"), "and work as any token does")
    }
}

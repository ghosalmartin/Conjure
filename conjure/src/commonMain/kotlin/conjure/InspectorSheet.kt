package conjure

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import spellbook.Compute
import spellbook.reactive.Computed

private object Unread

/**
 * What is behind a long-pressed component: the component as drawn, what the store holds at its route before anything
 * is computed, and what that computes to, live. What the store holds can be edited here, as new content would change it.
 */
@Composable
internal fun InspectorSheet(inspector: Inspector) {
    if (!inspector.open) return
    val route = inspector.route
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.5f)).clickable { inspector.close() }, contentAlignment = Alignment.BottomCenter) {
        Column(
            Modifier.fillMaxWidth().fillMaxHeight(0.75f)
                .background(Color(0xFF12151C), RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp))
                .clickable(enabled = false) {}
                .padding(18.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Label("Inspector · debug builds only")
                    Text(route?.joinToString(".") ?: "this component", color = Color(0xFF8AB4FF), fontFamily = FontFamily.Monospace, fontSize = 15.sp)
                }
                TextButton(onClick = { inspector.close() }) { Text("Close") }
            }
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                inspector.value?.let {
                    Label("This component, as drawn")
                    Code(it.pretty().clipped())
                }
                if (route != null) Stored(route, inspector.element)
            }
        }
    }
}

@Composable
private fun Stored(route: List<Any>, element: Any?) {
    val spellbook = LocalSpellbook.current
    val scope = rememberCoroutineScope()
    val stored by produceState<Any?>(Unread, route) { spellbook.stored(route).collect { value = it } }
    // A template computes with its component as `item`; anything else is read as it is.
    val computed by produceState<Computed?>(null, route, stored, element) {
        if (stored === Unread) return@produceState
        (if (element != null) spellbook.reactive.stream(stored, element) else spellbook.reactive.stream(reading(route))).collect { value = it }
    }
    var editing by remember(route) { mutableStateOf<String?>(null) }
    var problem by remember(route) { mutableStateOf<String?>(null) }
    val expression = stored is Map<*, *> && Compute.RETURNS in (stored as Map<*, *>)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { Label(if (element != null && expression) "The template at ${route.joinToString(".")}" else if (expression) "In the store at ${route.joinToString(".")}: an expression" else "In the store at ${route.joinToString(".")}") }
        if (stored !== Unread && editing == null) TextButton(onClick = { editing = stored.pretty() }) { Text("Edit") }
    }
    val text = editing
    if (text == null) Code(if (stored === Unread) "…" else stored?.pretty()?.clipped() ?: "nothing")
    else {
        OutlinedTextField(
            value = text, onValueChange = { editing = it },
            textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = Color(0xFFCFD6E4)),
            modifier = Modifier.fillMaxWidth(),
        )
        problem?.let { Text(it, color = Color(0xFFFF6B6B), fontSize = 12.sp) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                runCatching { parseJson(text) }
                    .onFailure { problem = "Not JSON: ${it.message}" }
                    .onSuccess { value -> scope.launch { spellbook.set(route, value) }; editing = null; problem = null }
            }) { Text("Put in the store") }
            TextButton(onClick = { editing = null; problem = null }) { Text("Cancel") }
        }
    }
    if (expression) {
        Label(if (element != null) "Computes to, for this component, live" else "Computes to, live")
        Code(
            when (val c = computed) {
                is Computed.Value -> c.value.pretty().clipped()
                is Computed.Loading -> "loading: ${c.exception.message}"
                is Computed.Failed -> "failed: ${c.exception.message}"
                null -> "…"
            },
        )
    }
}

private fun String.clipped() = if (length > 4_000) take(4_000) + "\n…" else this

@Composable
private fun Label(text: String) {
    Text(text.uppercase(), color = Color(0xFF8A93A6), fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp, modifier = Modifier.padding(top = 10.dp))
}

@Composable
private fun Code(text: String) {
    Text(
        text, color = Color(0xFFCFD6E4), fontFamily = FontFamily.Monospace, fontSize = 11.sp,
        modifier = Modifier.fillMaxWidth().background(Color(0xFF0B0D12), RoundedCornerShape(8.dp)).padding(10.dp),
    )
}

@OptIn(ExperimentalSerializationApi::class)
private val json = Json {
    prettyPrint = true
    prettyPrintIndent = "  "
}

private fun Any?.toJson(): JsonElement = when (this) {
    null -> JsonNull
    is Map<*, *> -> JsonObject(entries.associate { (k, v) -> k.toString() to v.toJson() })
    is List<*> -> JsonArray(map { it.toJson() })
    is String -> JsonPrimitive(this)
    is Boolean -> JsonPrimitive(this)
    is Number -> JsonPrimitive(this)
    else -> JsonPrimitive(toString())
}

internal fun Any?.pretty(): String = json.encodeToString(JsonElement.serializer(), toJson())

/** JSON text as the maps, lists, strings, numbers, booleans and nulls that the store and the expressions use. */
public fun parseJson(text: String): Any? = json.parseToJsonElement(text).toTree()

private fun JsonElement.toTree(): Any? = when (this) {
    JsonNull -> null
    is JsonObject -> mapValues { it.value.toTree() }
    is JsonArray -> map { it.toTree() }
    is JsonPrimitive -> when {
        isString -> content
        booleanOrNull != null -> booleanOrNull
        longOrNull != null -> longOrNull!!.let { if (it in Int.MIN_VALUE..Int.MAX_VALUE) it.toInt() else it }
        else -> doubleOrNull
    }
}

package conjure

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import spellbook.reactive.Computed
import spellbook.reactive.Route

/*
 * Forms, as data. A `form` primitive draws its `fields`, which may be any components, and keeps its state in the store
 * at `forms.<id>`, for content to read:
 *
 * - `values`: each field's value by its `name`, what the form will submit;
 * - `errors`: for each field that breaks a rule, the first such rule's message;
 * - `valid`: whether no field breaks a rule;
 * - `touched`: true for each field the person has finished with: left a text field, or changed any other;
 * - `attempted`: whether the person has tried to submit, valid or not;
 * - `submitting`, while its `onSubmit` is being done, and `submitted`, once it has been.
 *
 * So content shows a field's error only once it is touched or a submit was attempted, disables the submit button
 * until the form is valid, or shows what was sent once it is submitted.
 *
 * `rules` are [{field, valid, message}]: `valid` is an expression computed with `{value, values}` as `item`, the
 * field's value, missing until it has one, and all of them, so a rule can compare fields, such as a password and its confirmation; it holds when
 * it computes to true, and breaks when it is false or fails. `message`, text or an expression, is the error.
 *
 * Steps for actions: `{"submit": id}` marks every field touched, puts the keyboard away and checks the rules; if they
 * hold, it does the form's `onSubmit`, with `{id, values}` as `item`, and otherwise moves focus to the first field in
 * error. A form submits once at a time: a second `submit` while one is under way, from a second tap, say, does nothing,
 * so an order isn't placed twice. `{"reset": id}` puts back the form's initial `values` and forgets what was touched. `{"focus": id}` moves
 * focus to the field with that id, and `{"blur": true}` lets go of focus, putting the keyboard away.
 *
 * Forms emit `form.submit` when they submit and `form.invalid` when a submit finds errors, with `form`, the id, and
 * for invalid, `fields`, those in error: never the values, which may be secret.
 */

/** What a form's primitive declares: its rules, what submitting does, and the values it starts with. */
internal class FormSpec(val rules: List<Map<*, *>>, val onSubmit: Any?, val initial: Map<*, *>?)

/** The forms drawn, by id, for steps to find, and the focus steps ask for, for fields to follow. */
internal class Forms {
    private val specs = MutableStateFlow<Map<String, FormSpec>>(emptyMap())

    /** An id for the field with it to take focus, or null for whichever has it to let go. */
    val focus: MutableSharedFlow<String?> = MutableSharedFlow(extraBufferCapacity = 16)

    fun declare(id: String, spec: FormSpec) = specs.update { it + (id to spec) }

    /** Forgets [spec], unless another has been declared for [id] since, as when a form is drawn again. */
    fun forget(id: String, spec: FormSpec) = specs.update { if (it[id] === spec) it - id else it }

    fun spec(id: String): FormSpec? = specs.value[id]

    private val submitting = HashSet<String>()
    private val lock = Mutex()

    /** Marks [id] as submitting and says true, unless it already is. */
    suspend fun begin(id: String): Boolean = lock.withLock { submitting.add(id) }

    /** Marks [id] as no longer submitting. */
    suspend fun end(id: String) = lock.withLock { submitting.remove(id) }
}

/** Where a form keeps [keys] of its state: `forms.<id>.<keys>`. */
internal fun formRoute(id: String, vararg keys: Any): Route = listOf<Any>("forms", id) + keys

/**
 * The errors [values] make with [rules]: for each field that breaks one, the first such rule's message, computed with
 * `{value, values}` as `item` like the rule. A rule without a field or a condition is ignored.
 */
internal suspend fun Spellbook.errors(rules: List<Map<*, *>>, values: Map<*, *>): Map<String, Any?> {
    val errors = LinkedHashMap<String, Any?>()
    for (rule in rules) {
        val field = rule["field"]?.toString() ?: continue
        val valid = rule["valid"] ?: continue
        if (field in errors) continue
        // A field with no value yet has none in `item`, so reading it fails, and `exists` is false.
        val element = buildMap {
            if (field in values) put("value", values[field])
            put("values", values)
        }
        if (compute(valid, element) == true) continue
        errors[field] = rule["message"]?.let { compute(it, element) } ?: "Invalid"
    }
    return errors
}

private suspend fun Spellbook.compute(expression: Any?, element: Any?): Any? =
    (reactive.stream(expression, element).first { it !is Computed.Loading } as? Computed.Value)?.value

private suspend fun Spellbook.values(id: String): Map<*, *> = stored(formRoute(id, "values")).first() as? Map<*, *> ?: emptyMap<Any, Any>()

/** Starts the form [id]: gives it its initial values, if it has none yet, and checks them. */
internal suspend fun Spellbook.start(id: String, spec: FormSpec) {
    if (stored(formRoute(id, "values")).first() == null) set(formRoute(id, "values"), spec.initial ?: emptyMap<String, Any?>())
    validate(id)
}

/** Checks the form [id]'s values against its rules, keeping `errors` and `valid`; whether it is valid. */
internal suspend fun Spellbook.validate(id: String): Boolean {
    val spec = forms.spec(id) ?: return false
    val errors = errors(spec.rules, values(id))
    set(formRoute(id, "errors"), errors)
    set(formRoute(id, "valid"), errors.isEmpty())
    return errors.isEmpty()
}

/** Submits the form [id], if it is drawn: see the top of this file. */
internal suspend fun Spellbook.submit(id: String) {
    val spec = forms.spec(id) ?: return
    if (!forms.begin(id)) return
    try {
        submitting(id, spec)
    } finally {
        withContext(NonCancellable) { forms.end(id) }
    }
}

/** [submit], once it is the only one under way for the form [id]. */
private suspend fun Spellbook.submitting(id: String, spec: FormSpec) {
    val values = values(id)
    val touched = (stored(formRoute(id, "touched")).first() as? Map<*, *>).orEmpty()
    val fields = spec.rules.mapNotNull { it["field"]?.toString() } + values.keys.map { it.toString() }
    set(formRoute(id, "touched"), touched + fields.associateWith { true })
    set(formRoute(id, "attempted"), true)
    forms.focus.tryEmit(null)
    if (!validate(id)) {
        val errors = (stored(formRoute(id, "errors")).first() as? Map<*, *>).orEmpty().keys.map { it.toString() }
        errors.firstOrNull()?.let { forms.focus.tryEmit(it) }
        emit("form.invalid", mapOf("form" to id, "fields" to errors))
        return
    }
    set(formRoute(id, "submitting"), true)
    emit("form.submit", mapOf("form" to id))
    try {
        perform(spec.onSubmit, mapOf("id" to id, "values" to values))
    } finally {
        // Even when what submitted it is cancelled, the form mustn't be left submitting for ever.
        withContext(NonCancellable) { set(formRoute(id, "submitting"), false) }
    }
    set(formRoute(id, "submitted"), true)
}

/** Puts the form [id] back as it started. */
internal suspend fun Spellbook.reset(id: String) {
    val spec = forms.spec(id)
    set(formRoute(id, "values"), spec?.initial ?: emptyMap<String, Any?>())
    set(formRoute(id, "touched"), emptyMap<String, Any?>())
    set(formRoute(id, "attempted"), false)
    set(formRoute(id, "submitted"), false)
    set(formRoute(id, "submitting"), false)
    validate(id)
}

/** Does [step] if it is a form or focus step, `submit`, `reset`, `focus` or `blur`; false if it isn't one. */
internal suspend fun Spellbook.formStep(step: Map<*, *>): Boolean {
    when {
        "submit" in step -> submit(step["submit"]?.toString() ?: return true)
        "reset" in step -> reset(step["reset"]?.toString() ?: return true)
        "focus" in step -> forms.focus.tryEmit(step["focus"]?.toString())
        "blur" in step -> forms.focus.tryEmit(null)
        else -> return false
    }
    return true
}

package conjure

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.roundToLong

/*
 * Payments, as data: Google Pay on Android and Apple Pay on iOS, asked for by a `pay` step in an action.
 *
 * ```json
 * {"pay": {"id": "order-123",
 *          "total": {"amount": 42.5, "currency": "GBP", "label": "Shop"},
 *          "items": [{"label": "Tea", "amount": 40, "type": "final"}, {"label": "Tax", "amount": 2.5, "type": "pending"}],
 *          "country": "GB",
 *          "merchant": {"name": "Shop", "id": "merchant.com.example"},
 *          "networks": ["visa", "mastercard", "amex"],
 *          "shipping": {"required": true, "options": [{"id": "standard", "label": "Standard", "amount": 0, "detail": "3-5 days"}]},
 *          "contact": {"email": true, "phone": false, "name": true},
 *          "gateway": {"name": "example", "merchant": "exampleGatewayMerchantId", "parameters": {}},
 *          "onSuccess": action, "onCancel": action, "onFailure": action}}
 * ```
 *
 * Every value is computed as any step's is, with what was tapped as `item`, except the three actions, which are kept
 * as they are and performed when the payment ends, each with what happened as `item`:
 * - `onSuccess` with `{id, method, token, network, amount, contact, shipping}`: `token` is the platform's payment
 *   token, a JSON string from Google Pay, and from Apple Pay `{paymentData, transactionIdentifier, paymentMethod}`;
 *   `contact` has the `email`, `phone`, `name` and billing `address` asked for; `shipping` has the `address` and the
 *   chosen `option`;
 * - `onCancel` with `{id}`, when the person closes the sheet;
 * - `onFailure` with `{id, error}`, a message, when the platform can't pay, or there are no payments here at all.
 *
 * The payment is authorised on the device: nothing is charged until a server sends the token to the gateway named in
 * `gateway` (Google Pay asks for one; Apple Pay's token is the same whichever gateway charges it). `onSuccess`
 * usually does that, with an `http` expression in a `set` step, or a custom step. On iOS the sheet stays open,
 * spinning, until `onSuccess` has been performed, so a request made there is part of paying.
 *
 * With shipping `options`, `total` is what the order costs before shipping, and the chosen option's amount is added to
 * it: on iOS as the person chooses, and on Android the first option, as Google Pay's sheet can't offer a choice
 * without a callback service. `items` are shown above the total; a `pending` item, or a total whose `type` is
 * `pending`, is an amount that may change.
 *
 * A payment runs in [Spellbook.scope], so it outlives the screen that asked for it, and an activity made again on a
 * rotation still hears how it ended. While a payment is under way, another `pay` with its id, from a second tap, say,
 * is ignored: nothing is written or emitted for it, and none of its actions is performed.
 *
 * What is happening is written at `payments.<id>`: `{status, error}`, the status `pending`, `authorised`, `cancelled`
 * or `failed`. Each payment emits `payment.started`, then `payment.authorised`, `payment.cancelled` or
 * `payment.failed`, with its `id`, `amount`, `currency` and `method`, and for failed, the `error`: never the token.
 *
 * At start, `payments.available` says which the device can use, `{googlePay, applePay}`, so content can show the
 * right button, or none.
 */

/** A line shown above the total: [pending] when its amount may still change. */
public data class PaymentItem(val label: String, val amount: Double, val pending: Boolean = false)

/** A way to send the order, which costs [amount] on top of the total. */
public data class ShippingOption(val id: String, val label: String, val amount: Double, val detail: String? = null)

/** Who charges the token, for Google Pay's tokenization: `{"name": "stripe", "merchant": "…", "parameters": {…}}`. */
public data class PaymentGateway(val name: String, val merchant: String? = null, val parameters: Map<String, String> = emptyMap())

/** A `pay` step's values, computed, as the platforms are asked to pay them. */
public data class PaymentRequest(
    val id: String,
    val amount: Double,
    val currency: String,
    val label: String? = null,
    val pending: Boolean = false,
    val items: List<PaymentItem> = emptyList(),
    val country: String = "US",
    val merchantName: String? = null,
    /** The Apple Pay merchant id; without one, the app's own, given to `ApplePay`. */
    val merchantId: String? = null,
    val networks: List<String> = DEFAULT_NETWORKS,
    val shippingRequired: Boolean = false,
    val shippingOptions: List<ShippingOption> = emptyList(),
    val email: Boolean = false,
    val phone: Boolean = false,
    val name: Boolean = false,
    val gateway: PaymentGateway? = null,
) {
    /** What is paid with [option] chosen: the total and the option's amount. */
    public fun total(option: ShippingOption? = shippingOptions.firstOrNull()): Double = amount + (option?.amount ?: 0.0)

    /** What is shown as the payee: the total's label, or the merchant's name. */
    public val payee: String get() = label ?: merchantName ?: "Total"

    public companion object {
        public val DEFAULT_NETWORKS: List<String> = listOf("visa", "mastercard", "amex")

        /** The request a computed `pay` step's values make, or null without an `id` or a total with an amount and a currency. */
        public fun from(spec: Map<*, *>): PaymentRequest? {
            val id = spec["id"]?.toString() ?: return null
            val total = spec["total"] as? Map<*, *> ?: return null
            val amount = (total["amount"] as? Number)?.toDouble() ?: return null
            val currency = total["currency"]?.toString()?.uppercase() ?: return null
            val merchant = spec["merchant"] as? Map<*, *>
            val shipping = spec["shipping"] as? Map<*, *>
            val contact = spec["contact"] as? Map<*, *>
            val gateway = spec["gateway"] as? Map<*, *>
            val options = (shipping?.get("options") as? List<*>).orEmpty().filterIsInstance<Map<*, *>>().mapNotNull { o ->
                val oid = o["id"]?.toString() ?: return@mapNotNull null
                ShippingOption(oid, o["label"]?.toString() ?: oid, (o["amount"] as? Number)?.toDouble() ?: 0.0, o["detail"]?.toString())
            }
            return PaymentRequest(
                id = id,
                amount = amount,
                currency = currency,
                label = total["label"]?.toString(),
                pending = total["type"] == "pending",
                items = (spec["items"] as? List<*>).orEmpty().filterIsInstance<Map<*, *>>().mapNotNull { i ->
                    val label = i["label"]?.toString() ?: return@mapNotNull null
                    PaymentItem(label, (i["amount"] as? Number)?.toDouble() ?: 0.0, i["type"] == "pending")
                },
                country = spec["country"]?.toString()?.uppercase() ?: "US",
                merchantName = merchant?.get("name")?.toString(),
                merchantId = merchant?.get("id")?.toString(),
                networks = (spec["networks"] as? List<*>)?.map { it.toString().lowercase() }?.ifEmpty { null } ?: DEFAULT_NETWORKS,
                shippingRequired = shipping?.get("required") == true,
                shippingOptions = options,
                email = contact?.get("email") == true,
                phone = contact?.get("phone") == true,
                name = contact?.get("name") == true,
                gateway = gateway?.get("name")?.toString()?.let { name ->
                    PaymentGateway(
                        name,
                        gateway["merchant"]?.toString(),
                        (gateway["parameters"] as? Map<*, *>).orEmpty().entries.associate { (k, v) -> k.toString() to v.toString() },
                    )
                },
            )
        }
    }
}

/** How a payment ended. */
public sealed interface PaymentResult {
    /**
     * Paid, as far as the device goes: [token] is for a server to charge. [amount] is what was authorised, with the
     * shipping chosen; [contact] and [shipping] are what was asked for.
     */
    public data class Authorised(
        val token: Any?,
        val network: String? = null,
        val amount: Double? = null,
        val contact: Map<String, Any?>? = null,
        val shipping: Map<String, Any?>? = null,
    ) : PaymentResult

    public data object Cancelled : PaymentResult

    public data class Failed(val error: String) : PaymentResult
}

/**
 * Where payments are made: Google Pay on Android, Apple Pay on iOS, nothing on desktop, or [FakePayments] for demos
 * and tests. Give the app's to [Spellbook.payments].
 */
public interface Payments {
    /** Its name, as events and `onSuccess` say: `googlePay`, `applePay`, `fake` or `none`. */
    public val method: String

    /** Which payments this device can make, as `payments.available` holds them: `{googlePay, applePay}`. */
    public suspend fun available(): Map<String, Boolean>

    /**
     * Asks the person to pay [request]. Once they have, and before the platform's sheet closes where it can wait,
     * [authorised] is called with what they authorised; then that is returned. A cancel or a failure is returned
     * without calling it.
     */
    public suspend fun pay(request: PaymentRequest, authorised: suspend (PaymentResult.Authorised) -> Unit): PaymentResult

    /** No payments, as on desktop: none is available, and each fails with [error]. */
    public class Unavailable(private val error: String = "Payments aren't available here") : Payments {
        override val method: String = "none"
        override suspend fun available(): Map<String, Boolean> = NONE_AVAILABLE
        override suspend fun pay(request: PaymentRequest, authorised: suspend (PaymentResult.Authorised) -> Unit): PaymentResult =
            PaymentResult.Failed(error)
    }

    public companion object {
        public val NONE_AVAILABLE: Map<String, Boolean> = mapOf("googlePay" to false, "applePay" to false)
    }
}

/**
 * Payments that only pretend, for demos and tests: each payment is [result] of its request, authorised with a fake
 * token unless it says otherwise. [available] is what `payments.available` says, with `fake` true besides. The
 * requests asked for are kept in [requests].
 */
public class FakePayments(
    private val available: Map<String, Boolean> = Payments.NONE_AVAILABLE,
    private val result: (PaymentRequest) -> PaymentResult = { PaymentResult.Authorised(token = "fake-token-${it.id}", network = it.networks.firstOrNull(), amount = it.total()) },
) : Payments {
    override val method: String = "fake"
    public val requests: MutableList<PaymentRequest> = mutableListOf()

    override suspend fun available(): Map<String, Boolean> = available + ("fake" to true)

    override suspend fun pay(request: PaymentRequest, authorised: suspend (PaymentResult.Authorised) -> Unit): PaymentResult {
        requests += request
        val outcome = result(request)
        if (outcome is PaymentResult.Authorised) authorised(outcome)
        return outcome
    }
}

/** This platform's payments: Google Pay on Android, Apple Pay on iOS, none on desktop. */
internal expect fun platformPayments(): Payments

/** Writes `payments.available`: which payments the device can make. */
internal suspend fun Spellbook.checkPayments() {
    val available = runCatching { payments.available() }.getOrDefault(Payments.NONE_AVAILABLE)
    set(listOf("payments", "available"), available)
}

/** The actions a `pay` step performs when the payment ends, which are performed then, not computed with the step. */
private val PAY_ACTIONS = listOf("onSuccess", "onCancel", "onFailure")

/**
 * [step] as it is to be computed: a `pay` step's actions are wrapped so they compute to themselves, to be performed
 * later with what happened as `item`; every other step is as it is.
 */
internal fun holdingPayActions(step: Map<*, *>): Map<*, *> {
    val pay = step["pay"] as? Map<*, *> ?: return step
    val held = pay.mapValues { (key, value) ->
        // A list's elements that aren't expressions come back as they are, with nothing inside them computed.
        if (key in PAY_ACTIONS && value != null) mapOf(spellbook.Compute.RETURNS to mapOf("list" to listOf(value))) else value
    }
    return step + ("pay" to held)
}

/**
 * Does a computed `pay` step: writes `payments.<id>` and emits as it goes, asks [Spellbook.payments] to pay, and
 * performs the step's `onSuccess`, `onCancel` or `onFailure` with what happened. A step without an id or a total
 * fails, and says why. The payment runs in [Spellbook.scope], and this waits for it; if what waits is cancelled, the
 * payment goes on. A second `pay` for an id already under way returns at once, doing nothing.
 */
internal suspend fun Spellbook.pay(step: Map<*, *>) {
    val spec = step["pay"] as? Map<*, *> ?: return
    val id = spec["id"]?.toString()
    if (id != null && !payingLock.withLock { paying.add(id) }) return
    // Its own events go no deeper than those of the action that asked for it.
    scope.launch(coroutineContext[Emitting] ?: EmptyCoroutineContext) {
        try {
            paying(spec)
        } finally {
            if (id != null) withContext(NonCancellable) { payingLock.withLock { paying.remove(id) } }
        }
    }.join()
}

/** [pay], in [Spellbook.scope], once it is the only payment with its id under way. */
private suspend fun Spellbook.paying(spec: Map<*, *>) {
    fun action(key: String) = (spec[key] as? List<*>)?.firstOrNull()
    val payments = payments
    val request = PaymentRequest.from(spec)
    val id = spec["id"]?.toString()
    if (request == null) {
        val error = if (id == null) "A payment needs an id" else "A payment needs a total, with an amount and a currency"
        if (id != null) set(listOf("payments", id), mapOf("status" to "failed", "error" to error))
        emit("payment.failed", mapOf("id" to id, "method" to payments.method, "error" to error))
        perform(action("onFailure"), mapOf("id" to id, "error" to error))
        return
    }
    val route = listOf("payments", request.id)
    val properties = mapOf("id" to request.id, "amount" to request.total(), "currency" to request.currency, "method" to payments.method)
    set(route, mapOf("status" to "pending", "error" to null))
    emit("payment.started", properties)

    var confirmed = false
    suspend fun succeed(result: PaymentResult.Authorised) {
        if (confirmed) return
        confirmed = true
        set(route, mapOf("status" to "authorised", "error" to null))
        emit("payment.authorised", properties + ("amount" to (result.amount ?: request.total())))
        perform(action("onSuccess"), successItem(request, payments.method, result))
    }
    val result = try {
        payments.pay(request) { succeed(it) }
    } catch (e: CancellationException) {
        // Only the Spellbook's scope ending cancels a payment: it isn't left pending.
        if (!confirmed) withContext(NonCancellable) { set(route, mapOf("status" to "cancelled", "error" to null)) }
        throw e
    } catch (e: Throwable) {
        PaymentResult.Failed(e.message ?: "The payment failed")
    }
    when (result) {
        is PaymentResult.Authorised -> succeed(result)
        PaymentResult.Cancelled -> if (!confirmed) {
            set(route, mapOf("status" to "cancelled", "error" to null))
            emit("payment.cancelled", properties)
            perform(action("onCancel"), mapOf("id" to request.id))
        }
        is PaymentResult.Failed -> if (!confirmed) {
            set(route, mapOf("status" to "failed", "error" to result.error))
            emit("payment.failed", properties + ("error" to result.error))
            perform(action("onFailure"), mapOf("id" to request.id, "error" to result.error))
        }
    }
}

/** What `onSuccess` is given as `item`. */
internal fun successItem(request: PaymentRequest, method: String, result: PaymentResult.Authorised): Map<String, Any?> = mapOf(
    "id" to request.id,
    "method" to method,
    "token" to result.token,
    "network" to result.network,
    "amount" to (result.amount ?: request.total()),
    "currency" to request.currency,
    "contact" to result.contact,
    "shipping" to result.shipping,
)

/** Currencies with no minor unit, and with three digits of one; every other has two. */
private val NO_DECIMALS = setOf("BIF", "CLP", "DJF", "GNF", "ISK", "JPY", "KMF", "KRW", "PYG", "RWF", "UGX", "VND", "VUV", "XAF", "XOF", "XPF")
private val THREE_DECIMALS = setOf("BHD", "IQD", "JOD", "KWD", "LYD", "OMR", "TND")

/** [amount] written as the platforms take it: plainly, with as many decimals as [currency] has, such as "12.99". */
public fun amountText(amount: Double, currency: String): String {
    val places = when (currency.uppercase()) {
        in NO_DECIMALS -> 0
        in THREE_DECIMALS -> 3
        else -> 2
    }
    var scale = 1L
    repeat(places) { scale *= 10 }
    val minor = (abs(amount) * scale).roundToLong()
    val sign = if (amount < 0 && minor != 0L) "-" else ""
    val whole = minor / scale
    if (places == 0) return "$sign$whole"
    return "$sign$whole.${(minor % scale).toString().padStart(places, '0')}"
}

/**
 * What a payment sheet that lists amounts shows for [request] with [option] chosen, as Apple Pay's summary items are:
 * the items, the shipping chosen, and last, the total, labelled with the payee.
 */
internal fun summaryItems(request: PaymentRequest, option: ShippingOption?): List<PaymentItem> =
    request.items + listOfNotNull(option?.let { PaymentItem(it.label, it.amount) }) +
        PaymentItem(request.payee, request.total(option), request.pending)

package conjure

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/*
 * Google Pay's requests and answers are JSON (its API version 2), so they are made and read here, in common code,
 * where they can be tested; the Android side only hands the text to the PaymentsClient.
 */

/** Google Pay's name for each card network content may name; others are left out. */
private val GOOGLE_NETWORKS = mapOf(
    "amex" to "AMEX", "discover" to "DISCOVER", "electron" to "ELECTRON", "elo" to "ELO", "interac" to "INTERAC",
    "jcb" to "JCB", "maestro" to "MAESTRO", "mastercard" to "MASTERCARD", "visa" to "VISA",
)

/** The card payment method Google Pay is to offer, for [networks], with [tokenization] if it is to make a token. */
internal fun googleCardMethod(networks: List<String>, tokenization: Map<String, Any?>? = null, billing: Map<String, Any?>? = null): Map<String, Any?> {
    val parameters = buildMap<String, Any?> {
        put("allowedAuthMethods", listOf("PAN_ONLY", "CRYPTOGRAM_3DS"))
        put("allowedCardNetworks", networks.mapNotNull { GOOGLE_NETWORKS[it.lowercase()] }.distinct().ifEmpty { listOf("VISA", "MASTERCARD") })
        if (billing != null) {
            put("billingAddressRequired", true)
            put("billingAddressParameters", billing)
        }
    }
    return buildMap {
        put("type", "CARD")
        put("parameters", parameters)
        if (tokenization != null) put("tokenizationSpecification", tokenization)
    }
}

/** An IsReadyToPayRequest for [networks], as Google Pay's JSON. */
internal fun googleReadyRequest(networks: List<String> = PaymentRequest.DEFAULT_NETWORKS): Map<String, Any?> = mapOf(
    "apiVersion" to 2,
    "apiVersionMinor" to 0,
    "allowedPaymentMethods" to listOf(googleCardMethod(networks)),
)

/** How Google Pay is to make the token: for the gateway the request names, or Google's example gateway, for TEST. */
internal fun googleTokenization(gateway: PaymentGateway?): Map<String, Any?> = when (gateway?.name) {
    // Encrypted for the merchant's own key, for merchants who are PCI DSS compliant: parameters give protocolVersion and publicKey.
    "direct" -> mapOf("type" to "DIRECT", "parameters" to gateway.parameters)
    else -> mapOf(
        "type" to "PAYMENT_GATEWAY",
        "parameters" to buildMap {
            put("gateway", gateway?.name ?: "example")
            put("gatewayMerchantId", gateway?.merchant ?: "exampleGatewayMerchantId")
            gateway?.parameters?.let { putAll(it) }
        },
    )
}

/**
 * A PaymentDataRequest for [request], as Google Pay's JSON. [merchantId] is the app's Google Pay merchant id, which
 * production needs and TEST doesn't. The first shipping option is added to the total, as a line of its own.
 */
internal fun googlePayRequest(request: PaymentRequest, merchantId: String? = null): Map<String, Any?> {
    val option = request.shippingOptions.firstOrNull()
    val billing = if (request.name || request.phone) mapOf("format" to "MIN", "phoneNumberRequired" to request.phone) else null
    val lines = request.items.map { item ->
        mapOf("label" to item.label, "type" to "LINE_ITEM", "price" to amountText(item.amount, request.currency), "status" to if (item.pending) "PENDING" else "FINAL")
    } + listOfNotNull(option?.let { mapOf("label" to it.label, "type" to "LINE_ITEM", "price" to amountText(it.amount, request.currency), "status" to "FINAL") })
    val pending = request.pending || request.items.any { it.pending }
    return buildMap {
        put("apiVersion", 2)
        put("apiVersionMinor", 0)
        put("allowedPaymentMethods", listOf(googleCardMethod(request.networks, googleTokenization(request.gateway), billing)))
        put("transactionInfo", buildMap {
            put("transactionId", request.id)
            put("totalPriceStatus", if (pending) "ESTIMATED" else "FINAL")
            put("totalPrice", amountText(request.total(option), request.currency))
            put("totalPriceLabel", request.label ?: "Total")
            put("currencyCode", request.currency)
            put("countryCode", request.country)
            if (lines.isNotEmpty()) put("displayItems", lines)
        })
        put("merchantInfo", buildMap {
            request.merchantName?.let { put("merchantName", it) }
            merchantId?.let { put("merchantId", it) }
        })
        if (request.email) put("emailRequired", true)
        if (request.shippingRequired) {
            put("shippingAddressRequired", true)
            put("shippingAddressParameters", mapOf("phoneNumberRequired" to request.phone))
        }
    }
}

/** What Google Pay's PaymentData, as its JSON, authorised for [request]. */
internal fun googlePayResult(request: PaymentRequest, data: Map<*, *>): PaymentResult.Authorised {
    val method = data["paymentMethodData"] as? Map<*, *>
    val info = method?.get("info") as? Map<*, *>
    val billing = info?.get("billingAddress") as? Map<*, *>
    val shipping = data["shippingAddress"] as? Map<*, *>
    val option = request.shippingOptions.firstOrNull()
    val contact = buildMap<String, Any?> {
        (data["email"] as? String)?.let { put("email", it) }
        ((billing?.get("phoneNumber") ?: shipping?.get("phoneNumber")) as? String)?.takeIf { it.isNotEmpty() }?.let { put("phone", it) }
        ((billing?.get("name") ?: shipping?.get("name")) as? String)?.takeIf { it.isNotEmpty() }?.let { put("name", it) }
        billing?.let { put("address", googleAddress(it)) }
    }
    val delivery = buildMap<String, Any?> {
        shipping?.let { put("address", googleAddress(it)) }
        option?.let { put("option", it.toMap()) }
    }
    return PaymentResult.Authorised(
        token = (method?.get("tokenizationData") as? Map<*, *>)?.get("token"),
        network = (info?.get("cardNetwork") as? String)?.lowercase(),
        amount = request.total(option),
        contact = contact.ifEmpty { null },
        shipping = delivery.ifEmpty { null },
    )
}

/** An address as content sees it from either platform: `{name, lines, city, region, postalCode, country, phone}`. */
private fun googleAddress(address: Map<*, *>): Map<String, Any?> = buildMap {
    fun text(key: String) = (address[key] as? String)?.takeIf { it.isNotEmpty() }
    text("name")?.let { put("name", it) }
    listOfNotNull(text("address1"), text("address2"), text("address3")).takeIf { it.isNotEmpty() }?.let { put("lines", it) }
    text("locality")?.let { put("city", it) }
    text("administrativeArea")?.let { put("region", it) }
    text("postalCode")?.let { put("postalCode", it) }
    text("countryCode")?.let { put("country", it) }
    text("phoneNumber")?.let { put("phone", it) }
}

internal fun ShippingOption.toMap(): Map<String, Any?> = mapOf("id" to id, "label" to label, "amount" to amount, "detail" to detail)

/** [value], maps, lists, strings, numbers, booleans and nulls, as JSON text. */
internal fun jsonText(value: Any?): String = value.toJsonElement().toString()

private fun Any?.toJsonElement(): JsonElement = when (this) {
    null -> JsonNull
    is Map<*, *> -> JsonObject(entries.associate { (k, v) -> k.toString() to v.toJsonElement() })
    is List<*> -> JsonArray(map { it.toJsonElement() })
    is String -> JsonPrimitive(this)
    is Boolean -> JsonPrimitive(this)
    is Number -> JsonPrimitive(this)
    else -> JsonPrimitive(toString())
}

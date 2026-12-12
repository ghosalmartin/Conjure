package conjure

import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import spellbook.Compute
import spellbook.reactive.Reactive
import spellbook.reactive.Route
import spellbook.reactive.Source
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class PaymentsTest {
    private class FakeStore(initial: Map<String, Any?>) : Source {
        val root = MutableStateFlow(initial)
        override fun stream(route: Route): Flow<Any?> = root.map { at(route) }
        fun at(route: Route): Any? = route.fold<Any, Any?>(root.value) { value, key -> (value as? Map<*, *>)?.get(key) }
        @Suppress("UNCHECKED_CAST")
        fun set(route: Route, value: Any?) {
            fun into(map: Map<String, Any?>, rest: Route): Map<String, Any?> {
                val key = rest.first().toString()
                return if (rest.size == 1) map + (key to value) else map + (key to into((map[key] as? Map<String, Any?>).orEmpty(), rest.drop(1)))
            }
            root.value = into(root.value, route)
        }
    }

    private fun item(vararg path: String) = mapOf(Compute.RETURNS to mapOf("item" to path.toList()))
    private fun from(vararg path: String) = mapOf(Compute.RETURNS to mapOf("from" to path.toList()))

    private val tracked = mutableListOf<Pair<String, Map<String, Any?>>>()

    /** A store whose rules track every payment event, and a spellbook paying with [payments]. */
    private fun spellbook(store: FakeStore, payments: Payments, scope: kotlinx.coroutines.CoroutineScope): Spellbook {
        store.set(listOf("events", "on"), listOf(mapOf("on" to "payment.*", "do" to mapOf("track" to item()))))
        return Spellbook(
            Reactive(store, settle = 10.milliseconds, scope = scope),
            stored = { store.stream(it) },
            write = { route, value -> store.set(route, value) },
            analytics = { event, properties -> tracked += event to properties },
            scope = scope,
        ).also { it.payments = payments }
    }

    private val order = mapOf(
        "id" to "order-1",
        "total" to mapOf("amount" to 12.99, "currency" to "gbp", "label" to "Conjure"),
        "country" to "GB",
        "onSuccess" to mapOf("set" to "result", "to" to mapOf("token" to item("token"), "id" to item("id"), "amount" to item("amount"))),
        "onCancel" to mapOf("set" to "result", "to" to mapOf("cancelled" to item("id"))),
        "onFailure" to mapOf("set" to "result", "to" to mapOf("error" to item("error"))),
    )

    @Test
    fun `a pay step computes its values, pays, writes its status and performs onSuccess with what was authorised`() = runTest {
        val store = FakeStore(mapOf("cart" to mapOf("total" to 30, "id" to "order-9")))
        val fake = FakePayments()
        val book = spellbook(store, fake, backgroundScope)
        book.perform(mapOf("pay" to order + mapOf("id" to from("cart", "id"), "total" to mapOf("amount" to from("cart", "total"), "currency" to "GBP"))))

        assertEquals(30.0, fake.requests.single().amount)
        assertEquals("order-9", fake.requests.single().id)
        assertEquals(mapOf("status" to "authorised", "error" to null), store.at(listOf("payments", "order-9")))
        assertEquals(mapOf("token" to "fake-token-order-9", "id" to "order-9", "amount" to 30.0), store.at(listOf("result")))
        // Rules' actions run on their own, so they are given a moment.
        delay(100)
        assertEquals(listOf("payment.started", "payment.authorised"), tracked.map { it.first })
        val authorised = tracked.last().second
        assertEquals(30.0, authorised["amount"])
        assertEquals("GBP", authorised["currency"])
        assertEquals("fake", authorised["method"])
        assertFalse(tracked.any { "token" in it.second }, "Events never carry the token")
    }

    @Test
    fun `a cancelled payment performs onCancel and a failed one onFailure, with the error`() = runTest {
        val store = FakeStore(emptyMap())
        val book = spellbook(store, FakePayments(result = { PaymentResult.Cancelled }), backgroundScope)
        book.perform(mapOf("pay" to order))
        assertEquals(mapOf("cancelled" to "order-1"), store.at(listOf("result")))
        assertEquals("cancelled", (store.at(listOf("payments", "order-1")) as Map<*, *>)["status"])

        book.payments = FakePayments(result = { PaymentResult.Failed("Declined") })
        book.perform(mapOf("pay" to order))
        assertEquals(mapOf("error" to "Declined"), store.at(listOf("result")))
        assertEquals(mapOf("status" to "failed", "error" to "Declined"), store.at(listOf("payments", "order-1")))
        // Rules' actions run on their own, so they are given a moment.
        delay(100)
        assertEquals(listOf("payment.started", "payment.cancelled", "payment.started", "payment.failed"), tracked.map { it.first })
        assertEquals("Declined", tracked.last().second["error"])
    }

    @Test
    fun `without payments, as on desktop, a payment fails and says so`() = runTest {
        val store = FakeStore(emptyMap())
        val book = spellbook(store, Payments.Unavailable("Payments aren't available on desktop"), backgroundScope)
        // Actions as a list of steps, or {do: steps}, are kept as they are until the payment ends.
        val failure = listOf(mapOf("set" to "result", "to" to mapOf("error" to item("error"))), mapOf("set" to "seen", "to" to item("id")))
        book.perform(mapOf("do" to listOf(mapOf("pay" to order + ("onFailure" to failure)))))
        assertEquals(mapOf("error" to "Payments aren't available on desktop"), store.at(listOf("result")))
        assertEquals("order-1", store.at(listOf("seen")))
        // Rules' actions run on their own, so they are given a moment.
        delay(100)
        assertEquals("none", tracked.last().second["method"])
    }

    @Test
    fun `a payment without a total fails without asking the platform`() = runTest {
        val store = FakeStore(emptyMap())
        val fake = FakePayments()
        val book = spellbook(store, fake, backgroundScope)
        book.perform(mapOf("pay" to order - "total"))
        assertTrue(fake.requests.isEmpty())
        assertEquals(mapOf("error" to "A payment needs a total, with an amount and a currency"), store.at(listOf("result")))
    }

    @Test
    fun `availability is written at payments available`() = runTest {
        val store = FakeStore(emptyMap())
        val book = spellbook(store, FakePayments(available = mapOf("googlePay" to true, "applePay" to false)), backgroundScope)
        book.checkPayments()
        assertEquals(mapOf("googlePay" to true, "applePay" to false, "fake" to true), store.at(listOf("payments", "available")))
        book.payments = Payments.Unavailable()
        book.checkPayments()
        assertEquals(Payments.NONE_AVAILABLE, store.at(listOf("payments", "available")))
    }

    private val full = PaymentRequest.from(mapOf(
        "id" to "order-123",
        "total" to mapOf("amount" to 42.5, "currency" to "GBP", "label" to "Shop"),
        "items" to listOf(mapOf("label" to "Tea", "amount" to 40, "type" to "final"), mapOf("label" to "Tax", "amount" to 2.5, "type" to "pending")),
        "country" to "gb",
        "merchant" to mapOf("name" to "Shop"),
        "networks" to listOf("visa", "Mastercard", "unknown"),
        "shipping" to mapOf("required" to true, "options" to listOf(
            mapOf("id" to "standard", "label" to "Standard", "amount" to 3.99, "detail" to "3-5 days"),
            mapOf("id" to "express", "label" to "Express", "amount" to 9),
        )),
        "contact" to mapOf("email" to true, "phone" to true, "name" to false),
        "gateway" to mapOf("name" to "stripe", "merchant" to "acct_placeholder", "parameters" to mapOf("stripe:version" to "2020-08-27")),
    ))!!

    @Test
    fun `a request reads every value of the step`() {
        assertEquals("GB", full.country)
        assertEquals(listOf("visa", "mastercard", "unknown"), full.networks)
        assertEquals(PaymentItem("Tax", 2.5, pending = true), full.items[1])
        assertEquals(ShippingOption("express", "Express", 9.0), full.shippingOptions[1])
        assertEquals(46.49, full.total(), 1e-9)
        assertEquals(51.5, full.total(full.shippingOptions[1]), 1e-9)
        assertEquals(PaymentGateway("stripe", "acct_placeholder", mapOf("stripe:version" to "2020-08-27")), full.gateway)
        assertTrue(full.email && full.phone && !full.name)
        assertNull(PaymentRequest.from(mapOf("id" to "x", "total" to mapOf("amount" to 1))))
    }

    @Suppress("UNCHECKED_CAST")
    @Test
    fun `a Google Pay request is built from the step, with the first shipping option in the total`() {
        val json = googlePayRequest(full, merchantId = "placeholder-merchant")
        val method = (json["allowedPaymentMethods"] as List<Map<String, Any?>>).single()
        val parameters = method["parameters"] as Map<String, Any?>
        assertEquals(listOf("VISA", "MASTERCARD"), parameters["allowedCardNetworks"])
        assertEquals(true, parameters["billingAddressRequired"])
        assertEquals(mapOf("type" to "PAYMENT_GATEWAY", "parameters" to mapOf("gateway" to "stripe", "gatewayMerchantId" to "acct_placeholder", "stripe:version" to "2020-08-27")), method["tokenizationSpecification"])
        val transaction = json["transactionInfo"] as Map<String, Any?>
        assertEquals("46.49", transaction["totalPrice"])
        assertEquals("ESTIMATED", transaction["totalPriceStatus"])
        assertEquals("GBP", transaction["currencyCode"])
        assertEquals("GB", transaction["countryCode"])
        assertEquals(listOf("40.00", "2.50", "3.99"), (transaction["displayItems"] as List<Map<String, Any?>>).map { it["price"] })
        assertEquals(mapOf("merchantName" to "Shop", "merchantId" to "placeholder-merchant"), json["merchantInfo"])
        assertEquals(true, json["emailRequired"])
        assertEquals(true, json["shippingAddressRequired"])
    }

    @Suppress("UNCHECKED_CAST")
    @Test
    fun `without a gateway Google Pay uses its example gateway, which TEST takes without a merchant account`() {
        val request = PaymentRequest(id = "a", amount = 12.99, currency = "GBP")
        val json = googlePayRequest(request)
        val method = (json["allowedPaymentMethods"] as List<Map<String, Any?>>).single()
        assertEquals(mapOf("gateway" to "example", "gatewayMerchantId" to "exampleGatewayMerchantId"), (method["tokenizationSpecification"] as Map<*, *>)["parameters"])
        assertEquals("FINAL", (json["transactionInfo"] as Map<*, *>)["totalPriceStatus"])
        assertFalse("shippingAddressRequired" in json)
        // As text, as the PaymentsClient takes it.
        assertEquals(json, parseJson(jsonText(json)).let { reparsed -> (reparsed as Map<*, *>).mapKeys { it.key.toString() } })
    }

    @Test
    fun `Google Pay's answer becomes what onSuccess is given`() {
        val data = parseJson("""
            {"apiVersion": 2, "apiVersionMinor": 0, "email": "ada@example.com",
             "paymentMethodData": {"type": "CARD", "description": "Visa 1111",
               "info": {"cardNetwork": "VISA", "cardDetails": "1111", "billingAddress": {"name": "Ada", "phoneNumber": "+44 20 0000 0000", "postalCode": "N1", "countryCode": "GB"}},
               "tokenizationData": {"type": "PAYMENT_GATEWAY", "token": "{\"id\":\"tok_placeholder\"}"}},
             "shippingAddress": {"name": "Ada", "address1": "1 Road", "address2": "", "locality": "London", "postalCode": "N1", "countryCode": "GB"}}
        """.trimIndent()) as Map<*, *>
        val result = googlePayResult(full, data)
        assertEquals("{\"id\":\"tok_placeholder\"}", result.token)
        assertEquals("visa", result.network)
        assertEquals(46.49, result.amount!!, 1e-9)
        assertEquals("ada@example.com", result.contact!!["email"])
        assertEquals("+44 20 0000 0000", result.contact!!["phone"])
        assertEquals("Ada", result.contact!!["name"])
        val shipping = result.shipping!!
        assertEquals(mapOf("name" to "Ada", "lines" to listOf("1 Road"), "city" to "London", "postalCode" to "N1", "country" to "GB"), shipping["address"])
        assertEquals("standard", (shipping["option"] as Map<*, *>)["id"])
        val item = successItem(full, "googlePay", result)
        assertEquals("order-123", item["id"])
        assertEquals("googlePay", item["method"])
    }

    @Test
    fun `the summary lists items, the shipping chosen and the total for the payee`() {
        val summary = summaryItems(full, full.shippingOptions[1])
        assertEquals(listOf("Tea", "Tax", "Express", "Shop"), summary.map { it.label })
        assertEquals(51.5, summary.last().amount, 1e-9)
        assertEquals(listOf("Shop"), summaryItems(PaymentRequest(id = "a", amount = 1.0, currency = "GBP", merchantName = "Shop"), null).map { it.label })
    }

    @Test
    fun `amounts are written with the currency's decimals`() {
        assertEquals("12.99", amountText(12.99, "GBP"))
        assertEquals("0.10", amountText(0.1, "EUR"))
        assertEquals("43", amountText(42.6, "JPY"))
        assertEquals("1.235", amountText(1.2349, "KWD"))
        assertEquals("-3.50", amountText(-3.5, "USD"))
        assertEquals("1000000.00", amountText(1_000_000.0, "USD"))
    }

    @Test
    fun `the plain button stands in for the platform's, saying what its kind does`() {
        val plain = plainPayButton(mapOf("type" to "payButton", "kind" to "checkout", "style" to "light", "onTap" to mapOf("pay" to order)))
        assertEquals("box", plain["type"])
        assertEquals("#FFFFFF", plain["background"])
        assertEquals("Check out", ((plain["children"] as List<*>).single() as Map<*, *>)["text"])
        assertTrue("onTap" in plain)
        assertFalse("onTap" in plainPayButton(mapOf("onTap" to 1), enabled = false))
    }

    /** Payments whose sheet stays open until [answer] is completed, counting how often each is asked for. */
    private class SlowPayments : Payments {
        override val method: String = "slow"
        val answer = kotlinx.coroutines.CompletableDeferred<PaymentResult>()
        var asked = 0
        override suspend fun available(): Map<String, Boolean> = Payments.NONE_AVAILABLE
        override suspend fun pay(request: PaymentRequest, authorised: suspend (PaymentResult.Authorised) -> Unit): PaymentResult {
            asked++
            return answer.await().also { if (it is PaymentResult.Authorised) authorised(it) }
        }
    }

    @Test
    fun `a second pay for a payment under way is ignored and touches nothing`() = runTest {
        val store = FakeStore(emptyMap())
        val slow = SlowPayments()
        val book = spellbook(store, slow, backgroundScope)
        val count = mapOf("onSuccess" to mapOf("add" to "successes", "value" to item("id")))
        val first = launch { book.perform(mapOf("pay" to order + count)) }
        delay(100)
        book.perform(mapOf("pay" to order + count))
        delay(100)
        assertEquals(1, slow.asked)
        assertEquals("pending", (store.at(listOf("payments", "order-1")) as Map<*, *>)["status"], "the second tap wrote nothing")
        assertEquals(listOf("payment.started"), tracked.map { it.first })
        slow.answer.complete(PaymentResult.Authorised("t"))
        first.join()
        delay(100)
        assertEquals(listOf("order-1"), store.at(listOf("successes")), "onSuccess performed once")
        assertEquals(listOf("payment.started", "payment.authorised"), tracked.map { it.first })
    }

    @Test
    fun `a payment outlives what asked for it`() = runTest {
        val store = FakeStore(emptyMap())
        val slow = SlowPayments()
        val book = spellbook(store, slow, backgroundScope)
        // As a tap's scope is cancelled when the activity is made again on a rotation.
        val tap = launch { book.perform(mapOf("pay" to order)) }
        delay(100)
        tap.cancel()
        slow.answer.complete(PaymentResult.Authorised("t"))
        delay(100)
        assertEquals("authorised", (store.at(listOf("payments", "order-1")) as Map<*, *>)["status"])
        assertEquals("t", (store.at(listOf("result")) as Map<*, *>)["token"])
        book.perform(mapOf("pay" to order))
        assertEquals(2, slow.asked, "and once it has ended, the same id can be paid again")
    }
}

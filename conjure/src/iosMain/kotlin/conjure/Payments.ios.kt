package conjure

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.UIKitView
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCAction
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import platform.Contacts.CNPostalAddress
import platform.Foundation.NSBundle
import platform.Foundation.NSDecimalNumber
import platform.Foundation.NSPersonNameComponents
import platform.Foundation.NSPersonNameComponentsFormatter
import platform.Foundation.NSSelectorFromString
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.create
import platform.PassKit.PKContact
import platform.PassKit.PKContactFieldEmailAddress
import platform.PassKit.PKContactFieldName
import platform.PassKit.PKContactFieldPhoneNumber
import platform.PassKit.PKContactFieldPostalAddress
import platform.PassKit.PKMerchantCapability3DS
import platform.PassKit.PKPayment
import platform.PassKit.PKPaymentAuthorizationController
import platform.PassKit.PKPaymentAuthorizationControllerDelegateProtocol
import platform.PassKit.PKPaymentAuthorizationResult
import platform.PassKit.PKPaymentAuthorizationStatus.PKPaymentAuthorizationStatusFailure
import platform.PassKit.PKPaymentAuthorizationStatus.PKPaymentAuthorizationStatusSuccess
import platform.PassKit.PKPaymentButton
import platform.PassKit.PKPaymentButtonStyleAutomatic
import platform.PassKit.PKPaymentButtonStyleBlack
import platform.PassKit.PKPaymentButtonStyleWhite
import platform.PassKit.PKPaymentButtonStyleWhiteOutline
import platform.PassKit.PKPaymentButtonTypeBook
import platform.PassKit.PKPaymentButtonTypeBuy
import platform.PassKit.PKPaymentButtonTypeCheckout
import platform.PassKit.PKPaymentButtonTypeDonate
import platform.PassKit.PKPaymentButtonTypeOrder
import platform.PassKit.PKPaymentButtonTypePlain
import platform.PassKit.PKPaymentButtonTypeSubscribe
import platform.PassKit.PKPaymentNetworkAmex
import platform.PassKit.PKPaymentNetworkDiscover
import platform.PassKit.PKPaymentNetworkElectron
import platform.PassKit.PKPaymentNetworkElo
import platform.PassKit.PKPaymentNetworkInterac
import platform.PassKit.PKPaymentNetworkJCB
import platform.PassKit.PKPaymentNetworkMaestro
import platform.PassKit.PKPaymentNetworkMasterCard
import platform.PassKit.PKPaymentNetworkVisa
import platform.PassKit.PKPaymentRequest
import platform.PassKit.PKPaymentRequestShippingMethodUpdate
import platform.PassKit.PKPaymentSummaryItem
import platform.PassKit.PKPaymentSummaryItemType.PKPaymentSummaryItemTypeFinal
import platform.PassKit.PKPaymentSummaryItemType.PKPaymentSummaryItemTypePending
import platform.PassKit.PKShippingMethod
import platform.UIKit.UIControlEventTouchUpInside
import platform.darwin.NSObject

/**
 * On iOS, Apple Pay, with the merchant id at `ApplePayMerchantIdentifier` in the app's Info.plist for payments whose
 * content gives none.
 */
internal actual fun platformPayments(): Payments = ApplePay()

/**
 * Apple Pay through a PKPaymentAuthorizationController, which shows its own sheet with no view controller. [merchantId]
 * is used for payments whose content names none; it must be one of the app's In-App Payments entitlement's.
 */
@OptIn(ExperimentalForeignApi::class)
public class ApplePay(
    private val merchantId: String? = NSBundle.mainBundle.objectForInfoDictionaryKey("ApplePayMerchantIdentifier") as? String,
) : Payments {
    override val method: String = "applePay"

    /** The sheet showing, kept here: the controller holds its delegate weakly. */
    private var showing: Sheet? = null

    override suspend fun available(): Map<String, Boolean> = mapOf(
        "googlePay" to false,
        "applePay" to PKPaymentAuthorizationController.canMakePaymentsUsingNetworks(networks(PaymentRequest.DEFAULT_NETWORKS)),
    )

    override suspend fun pay(request: PaymentRequest, authorised: suspend (PaymentResult.Authorised) -> Unit): PaymentResult = withContext(Dispatchers.Main) {
        if (showing != null) return@withContext PaymentResult.Failed("A payment is already in progress")
        val merchant = request.merchantId ?: merchantId
            ?: return@withContext PaymentResult.Failed("Apple Pay needs a merchant id: give the payment's merchant an id, or set ApplePayMerchantIdentifier in Info.plist")
        val sheet = Sheet(request, authorised)
        showing = sheet
        try {
            val controller = PKPaymentAuthorizationController(paymentRequest = paymentRequest(request, merchant))
            controller.delegate = sheet
            controller.presentWithCompletion { presented ->
                if (!presented) sheet.finish(PaymentResult.Failed("Apple Pay couldn't show its sheet: check the merchant id, the entitlement and the networks"))
            }
            sheet.done.await()
        } finally {
            showing = null
        }
    }

    private fun paymentRequest(request: PaymentRequest, merchant: String): PKPaymentRequest = PKPaymentRequest().apply {
        merchantIdentifier = merchant
        countryCode = request.country
        currencyCode = request.currency
        supportedNetworks = networks(request.networks)
        merchantCapabilities = PKMerchantCapability3DS
        paymentSummaryItems = summary(request, request.shippingOptions.firstOrNull())
        requiredBillingContactFields = setOfNotNull(if (request.name) PKContactFieldName else null)
        requiredShippingContactFields = setOfNotNull(
            if (request.shippingRequired) PKContactFieldPostalAddress else null,
            if (request.shippingRequired && request.name) PKContactFieldName else null,
            if (request.email) PKContactFieldEmailAddress else null,
            if (request.phone) PKContactFieldPhoneNumber else null,
        )
        if (request.shippingOptions.isNotEmpty()) {
            shippingMethods = request.shippingOptions.map { option ->
                PKShippingMethod.summaryItemWithLabel(option.label, decimal(option.amount, request.currency)).apply {
                    identifier = option.id
                    detail = option.detail
                }
            }
        }
    }

    /** The delegate for one sheet: it keeps the shipping chosen, and ends with what happened. */
    private class Sheet(
        private val request: PaymentRequest,
        private val authorised: suspend (PaymentResult.Authorised) -> Unit,
    ) : NSObject(), PKPaymentAuthorizationControllerDelegateProtocol {
        val done = CompletableDeferred<PaymentResult>()
        private var option: ShippingOption? = request.shippingOptions.firstOrNull()
        private var result: PaymentResult = PaymentResult.Cancelled

        fun finish(result: PaymentResult) {
            done.complete(result)
        }

        /** Authorised: the sheet spins until what `onSuccess` does is done, then says it succeeded, or failed if that threw. */
        override fun paymentAuthorizationController(
            controller: PKPaymentAuthorizationController,
            didAuthorizePayment: PKPayment,
            handler: (PKPaymentAuthorizationResult?) -> Unit,
        ) {
            val payment = authorisedFrom(didAuthorizePayment)
            MainScope().launch {
                val outcome = runCatching { authorised(payment) }
                result = outcome.fold({ payment }, { PaymentResult.Failed(it.message ?: "The payment couldn't be completed") })
                handler(PKPaymentAuthorizationResult(if (outcome.isSuccess) PKPaymentAuthorizationStatusSuccess else PKPaymentAuthorizationStatusFailure, null))
            }
        }

        /** A shipping method chosen: the total changes with it. */
        override fun paymentAuthorizationController(
            controller: PKPaymentAuthorizationController,
            didSelectShippingMethod: PKShippingMethod,
            handler: (PKPaymentRequestShippingMethodUpdate?) -> Unit,
        ) {
            option = request.shippingOptions.firstOrNull { it.id == didSelectShippingMethod.identifier } ?: option
            handler(PKPaymentRequestShippingMethodUpdate(paymentSummaryItems = summary(request, option)))
        }

        override fun paymentAuthorizationControllerDidFinish(controller: PKPaymentAuthorizationController) {
            controller.dismissWithCompletion { finish(result) }
        }

        private fun authorisedFrom(payment: PKPayment): PaymentResult.Authorised {
            val token = payment.token
            val method = token.paymentMethod
            val data = NSString.create(data = token.paymentData, encoding = NSUTF8StringEncoding)?.toString().orEmpty()
            val billing = payment.billingContact
            val shipping = payment.shippingContact
            val contact = buildMap<String, Any?> {
                shipping?.emailAddress?.let { put("email", it) }
                shipping?.phoneNumber?.stringValue?.let { put("phone", it) }
                (billing?.name ?: shipping?.name)?.let(::name)?.let { put("name", it) }
                billing?.postalAddress?.let { put("address", address(billing)) }
            }
            val delivery = buildMap<String, Any?> {
                shipping?.postalAddress?.let { put("address", address(shipping)) }
                option?.let { put("option", it.toMap()) }
            }
            return PaymentResult.Authorised(
                token = mapOf(
                    "paymentData" to data,
                    "transactionIdentifier" to token.transactionIdentifier,
                    "paymentMethod" to mapOf("displayName" to method.displayName, "network" to method.network, "type" to method.type.toInt()),
                ),
                network = method.network?.lowercase(),
                amount = request.total(option),
                contact = contact.ifEmpty { null },
                shipping = delivery.ifEmpty { null },
            )
        }
    }
}

/** What Apple Pay calls each network content may name; others are left out. */
@OptIn(ExperimentalForeignApi::class)
private fun networks(names: List<String>): List<String> = names.mapNotNull { name ->
    when (name.lowercase()) {
        "visa" -> PKPaymentNetworkVisa
        "mastercard" -> PKPaymentNetworkMasterCard
        "amex" -> PKPaymentNetworkAmex
        "discover" -> PKPaymentNetworkDiscover
        "jcb" -> PKPaymentNetworkJCB
        "interac" -> PKPaymentNetworkInterac
        "maestro" -> PKPaymentNetworkMaestro
        "electron" -> PKPaymentNetworkElectron
        "elo" -> PKPaymentNetworkElo
        else -> null
    }
}.distinct()

private fun decimal(amount: Double, currency: String): NSDecimalNumber = NSDecimalNumber(string = amountText(amount, currency))

/** Apple Pay's summary: the items, the shipping chosen, and the total, labelled with the payee. */
private fun summary(request: PaymentRequest, option: ShippingOption?): List<PKPaymentSummaryItem> = summaryItems(request, option).map {
    PKPaymentSummaryItem.summaryItemWithLabel(it.label, decimal(it.amount, request.currency), if (it.pending) PKPaymentSummaryItemTypePending else PKPaymentSummaryItemTypeFinal)
}

private fun name(components: NSPersonNameComponents): String? =
    NSPersonNameComponentsFormatter.localizedStringFromPersonNameComponents(components, style = 0, options = 0u).takeIf { it.isNotEmpty() }

/** An address as content sees it from either platform: `{name, lines, city, region, postalCode, country, phone}`. */
private fun address(contact: PKContact): Map<String, Any?> = buildMap {
    val postal: CNPostalAddress = contact.postalAddress ?: return@buildMap
    contact.name?.let(::name)?.let { put("name", it) }
    postal.street.split('\n').filter { it.isNotBlank() }.takeIf { it.isNotEmpty() }?.let { put("lines", it) }
    postal.city.takeIf { it.isNotEmpty() }?.let { put("city", it) }
    postal.state.takeIf { it.isNotEmpty() }?.let { put("region", it) }
    postal.postalCode.takeIf { it.isNotEmpty() }?.let { put("postalCode", it) }
    postal.ISOCountryCode.takeIf { it.isNotEmpty() }?.let { put("country", it.uppercase()) }
    contact.phoneNumber?.stringValue?.let { put("phone", it) }
}

internal actual val nativePayButtons: Boolean = true

/** On iOS, Apple Pay's own button. */
@OptIn(ExperimentalForeignApi::class)
@Composable
internal actual fun NativePayButton(kind: String, style: String, corners: Double?, networks: List<String>, enabled: Boolean, onTap: () -> Unit, modifier: Modifier) {
    val target = remember { Tapped() }
    target.onTap = onTap
    val type = when (kind) {
        "checkout" -> PKPaymentButtonTypeCheckout
        "book" -> PKPaymentButtonTypeBook
        "donate" -> PKPaymentButtonTypeDonate
        "order" -> PKPaymentButtonTypeOrder
        "subscribe" -> PKPaymentButtonTypeSubscribe
        "pay", "plain" -> PKPaymentButtonTypePlain
        else -> PKPaymentButtonTypeBuy
    }
    val look = when (style) {
        "light" -> PKPaymentButtonStyleWhite
        "outline" -> PKPaymentButtonStyleWhiteOutline
        "automatic" -> PKPaymentButtonStyleAutomatic
        else -> PKPaymentButtonStyleBlack
    }
    // A button's type and style are set when it is made, so a new one is made when they change.
    androidx.compose.runtime.key(type, look) {
        UIKitView(
            factory = {
                PKPaymentButton(paymentButtonType = type, paymentButtonStyle = look).apply {
                    addTarget(target, NSSelectorFromString("tapped"), UIControlEventTouchUpInside)
                }
            },
            modifier = modifier,
            update = { button ->
                corners?.let { button.cornerRadius = it }
                button.enabled = enabled
            },
        )
    }
}

/** What a tap on the platform's button calls. */
@OptIn(BetaInteropApi::class)
private class Tapped : NSObject() {
    var onTap: () -> Unit = {}

    @ObjCAction
    fun tapped() = onTap()
}

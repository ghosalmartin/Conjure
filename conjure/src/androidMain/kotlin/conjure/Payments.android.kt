package conjure

import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.tasks.Task
import com.google.android.gms.wallet.IsReadyToPayRequest
import com.google.android.gms.wallet.PaymentData
import com.google.android.gms.wallet.PaymentDataRequest
import com.google.android.gms.wallet.PaymentsClient
import com.google.android.gms.wallet.Wallet
import com.google.android.gms.wallet.WalletConstants
import com.google.android.gms.wallet.contract.ApiTaskResult
import com.google.android.gms.wallet.contract.TaskResultContracts
import com.google.pay.button.ButtonTheme
import com.google.pay.button.ButtonType
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/** On Android, Google Pay, once [installPayments] has been called. */
internal actual fun platformPayments(): Payments = GooglePay

/**
 * Sets up Google Pay for [activity]: a PaymentsClient for [environment], `WalletConstants.ENVIRONMENT_TEST` until the
 * app is approved for production, and a launcher for its sheet. Call it in `onCreate`, before `setContent`, every time
 * the activity is made. [merchantId] is the app's Google Pay merchant id, which production needs and TEST doesn't.
 *
 * The app's manifest must also say it uses Google Pay:
 * `<meta-data android:name="com.google.android.gms.wallet.api.enabled" android:value="true" />`.
 */
public fun installPayments(activity: ComponentActivity, environment: Int = WalletConstants.ENVIRONMENT_TEST, merchantId: String? = null) {
    GooglePay.install(activity, environment, merchantId)
}

/**
 * Google Pay through a PaymentsClient, its request built from the `pay` step as Google Pay's JSON, its sheet shown
 * through an Activity Result launcher the activity registered in [installPayments].
 *
 * The device shows one sheet at a time, so one payment is under way at a time, whichever Spellbook asked for it; while
 * it is, another fails, saying so, and leaves it alone. Everything about it is kept in its own [Call], so a payment
 * that ends can't clear another's, and touched only on the main thread.
 */
public object GooglePay : Payments {
    override val method: String = "googlePay"

    /** A payment under way: the answer it waits for, and the task to show, once it has finished, if not yet shown. */
    private class Call(val answer: CompletableDeferred<ApiTaskResult<PaymentData>>) {
        var task: Task<PaymentData>? = null
    }

    private var client: PaymentsClient? = null
    private var launcher: ActivityResultLauncher<Task<PaymentData>>? = null
    private var merchantId: String? = null
    private var call: Call? = null

    internal fun install(activity: ComponentActivity, environment: Int, merchantId: String?) {
        client = Wallet.getPaymentsClient(activity.applicationContext, Wallet.WalletOptions.Builder().setEnvironment(environment).build())
        this.merchantId = merchantId
        // The answer reaches whichever activity is registered when it comes, as after a rotation, and the payment waiting for it.
        val registered = activity.registerForActivityResult(TaskResultContracts.GetPaymentDataResult()) { result -> call?.answer?.complete(result) }
        launcher = registered
        activity.lifecycle.addObserver(LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_DESTROY && launcher === registered) launcher = null
        })
        // A task that finished while there was no activity to show it is shown by this one.
        call?.let { show(it) }
    }

    /** Shows [call]'s finished task through the launcher registered now, if there is one; otherwise the next will. */
    private fun show(call: Call) {
        val task = call.task ?: return
        if (this.call !== call || call.answer.isCompleted) return
        val launcher = launcher ?: return
        // A launcher whose activity has gone throws; the activity made next shows it instead.
        if (runCatching { launcher.launch(task) }.isSuccess) call.task = null
    }

    override suspend fun available(): Map<String, Boolean> {
        val client = client ?: return Payments.NONE_AVAILABLE
        val request = IsReadyToPayRequest.fromJson(jsonText(googleReadyRequest()))
        val ready = suspendCancellableCoroutine { continuation ->
            client.isReadyToPay(request).addOnCompleteListener { task -> continuation.resume(task.isSuccessful && task.result == true) }
        }
        return mapOf("googlePay" to ready, "applePay" to false)
    }

    override suspend fun pay(request: PaymentRequest, authorised: suspend (PaymentResult.Authorised) -> Unit): PaymentResult {
        val answer = withContext(Dispatchers.Main) {
            val client = client
            if (client == null || launcher == null) return@withContext PaymentResult.Failed("Google Pay isn't set up: call installPayments(activity) in onCreate")
            if (call != null) return@withContext PaymentResult.Failed("A payment is already in progress")
            val mine = Call(CompletableDeferred())
            call = mine
            try {
                // The contract takes the task once it has finished: then it shows the sheet if the task needs one, or
                // hands back the result, or the failure, as it is. Once this payment has ended, or been cancelled,
                // its task is shown no more.
                val task = client.loadPaymentData(PaymentDataRequest.fromJson(jsonText(googlePayRequest(request, merchantId))))
                task.addOnCompleteListener { done ->
                    mine.task = done
                    show(mine)
                }
                mine.answer.await()
            } finally {
                if (call === mine) call = null
            }
        }
        if (answer is PaymentResult) return answer
        val result = answer as ApiTaskResult<*>
        val data = result.result as? PaymentData
        return when (result.status.statusCode) {
            CommonStatusCodes.SUCCESS -> if (data == null) PaymentResult.Failed("Google Pay gave no payment") else {
                googlePayResult(request, parseJson(data.toJson()) as Map<*, *>).also { authorised(it) }
            }
            CommonStatusCodes.CANCELED -> PaymentResult.Cancelled
            else -> PaymentResult.Failed(result.status.statusMessage ?: "Google Pay failed (${CommonStatusCodes.getStatusCodeString(result.status.statusCode)})")
        }
    }
}

internal actual val nativePayButtons: Boolean = true

/** On Android, Google Pay's own button. */
@Composable
internal actual fun NativePayButton(kind: String, style: String, corners: Double?, networks: List<String>, enabled: Boolean, onTap: () -> Unit, modifier: Modifier) {
    val methods = remember(networks) { jsonText(listOf(googleCardMethod(networks, googleTokenization(null)))) }
    val light = style == "light" || style == "outline" || (style == "automatic" && isSystemInDarkTheme())
    com.google.pay.button.PayButton(
        onClick = onTap,
        allowedPaymentMethods = methods,
        modifier = modifier,
        theme = if (light) ButtonTheme.Light else ButtonTheme.Dark,
        type = when (kind) {
            "checkout" -> ButtonType.Checkout
            "pay" -> ButtonType.Pay
            "plain" -> ButtonType.Plain
            "book" -> ButtonType.Book
            "donate" -> ButtonType.Donate
            "order" -> ButtonType.Order
            "subscribe" -> ButtonType.Subscribe
            else -> ButtonType.Buy
        },
        radius = corners?.dp ?: 100.dp,
        enabled = enabled,
    )
}

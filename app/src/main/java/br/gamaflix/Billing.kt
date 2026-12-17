package br.gamaflix

import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClient.BillingResponseCode
import com.android.billingclient.api.BillingClient.ProductType
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesUpdatedListener
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * Pagamento pelo Google Play.
 *
 * Produtos (criar no Play Console com estes IDs):
 *  - Assinatura [SUB_ANNUAL]: plano base anual (R$ 15,00) com oferta de teste grátis de 5 dias
 *    para novos assinantes. O Google Play controla o teste (uma vez por conta) e a cobrança.
 *  - Produto único [LIFETIME]: acesso vitalício (R$ 30,00).
 *
 * O acesso fica guardado no aparelho (o app abre na hora) e é conferido com o Google Play
 * a cada abertura. Sem conexão, a última confirmação vale por [GRACE_MS].
 */
object Billing : PurchasesUpdatedListener {

    const val SUB_ANNUAL = "gamaflix_anual"
    const val LIFETIME = "gamaflix_vitalicio"

    /** Sem conseguir falar com o Google Play, a última confirmação continua valendo por 7 dias. */
    private const val GRACE_MS = 7L * 24 * 60 * 60 * 1000
    /** Intervalo mínimo entre conferências automáticas com o Google Play. */
    private const val RECHECK_MS = 6L * 60 * 60 * 1000

    enum class Plan { NONE, ANNUAL, LIFETIME }

    /** Resultado de uma compra, entregue à tela de planos. */
    sealed class Event {
        class Success(val plan: Plan) : Event()
        object Pending : Event()
        object Canceled : Event()
        class Error(val message: String) : Event()
    }

    /** Preços e ofertas vindos do Google Play (já no formato da moeda do usuário). */
    class Offers(
        val annual: ProductDetails?,
        val annualOfferToken: String?,
        val annualPrice: String?,
        /** Dias de teste grátis disponíveis para esta conta (0 = já usou ou não há teste). */
        val trialDays: Int,
        val lifetime: ProductDetails?,
        val lifetimeOfferToken: String?,
        val lifetimePrice: String?
    )

    /** Usado só nos testes automáticos: true = liberado, false = bloqueado. */
    @Volatile
    var testOverride: Boolean? = null

    /** Quem quer saber o resultado da compra (a tela de planos). */
    var onEvent: ((Event) -> Unit)? = null

    private lateinit var app: Context
    private var client: BillingClient? = null
    private val connectLock = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var lastCheck = 0L

    fun init(c: Context) {
        app = c.applicationContext
    }

    /** Esta versão do app cobra? (a versão "pessoal" não cobra) */
    val required: Boolean get() = BuildConfig.REQUIRE_PURCHASE

    /** Decisão imediata, sem rede: a pessoa pode usar o app? */
    fun allowed(c: Context): Boolean {
        testOverride?.let { return it }
        if (!required) return true
        val sp = prefs(c)
        if (!sp.getBoolean(K_ENTITLED, false)) return false
        return System.currentTimeMillis() - sp.getLong(K_CHECKED, 0) < GRACE_MS
    }

    /** Plano registrado no aparelho. */
    fun plan(c: Context): Plan = try {
        Plan.valueOf(prefs(c).getString(K_PLAN, Plan.NONE.name) ?: Plan.NONE.name)
    } catch (e: Exception) {
        Plan.NONE
    }

    /**
     * Confere com o Google Play de tempos em tempos (no máximo a cada [RECHECK_MS]).
     * `onResult` só é chamado quando a loja respondeu: true = acesso liberado.
     */
    fun refreshOnce(c: Context, onResult: (Boolean) -> Unit) {
        if (testOverride != null || !required) return
        val now = System.currentTimeMillis()
        if (now - lastCheck < RECHECK_MS) return
        lastCheck = now
        scope.launch {
            val plan = refresh(c) ?: return@launch
            onResult(plan != Plan.NONE)
        }
    }

    /**
     * Consulta as compras da conta no Google Play, confirma as que faltam e atualiza o acesso.
     * Devolve null quando não deu para falar com a loja (sem internet, sem Google Play).
     */
    suspend fun refresh(c: Context): Plan? {
        if (!connect()) return null
        val subs = queryPurchases(ProductType.SUBS) ?: return null
        val once = queryPurchases(ProductType.INAPP) ?: return null
        val all = subs + once
        all.filter { it.purchaseState == Purchase.PurchaseState.PURCHASED && !it.isAcknowledged }
            .forEach { acknowledge(it) }
        val plan = planOf(all)
        save(c, plan)
        return plan
    }

    /** Há pagamento aguardando confirmação (ex.: boleto, Pix)? */
    suspend fun hasPending(): Boolean {
        if (!connect()) return false
        val all = (queryPurchases(ProductType.SUBS) ?: emptyList()) + (queryPurchases(ProductType.INAPP) ?: emptyList())
        return all.any { it.purchaseState == Purchase.PurchaseState.PENDING }
    }

    /** Preços e ofertas para a tela de planos. null = Google Play indisponível. */
    suspend fun offers(): Offers? {
        if (!connect()) return null
        val sub = queryDetails(SUB_ANNUAL, ProductType.SUBS)
        val life = queryDetails(LIFETIME, ProductType.INAPP)

        // O Google Play só devolve as ofertas que esta conta pode usar:
        // se houver uma com a primeira fase gratuita, é o teste de 5 dias.
        val subOffers = sub?.subscriptionOfferDetails.orEmpty()
        val trial = subOffers.firstOrNull { o ->
            o.pricingPhases.pricingPhaseList.firstOrNull()?.priceAmountMicros == 0L
        }
        val base = subOffers.firstOrNull { it.offerId == null } ?: subOffers.firstOrNull()
        val chosen = trial ?: base
        val annualPrice = chosen?.pricingPhases?.pricingPhaseList?.lastOrNull()?.formattedPrice
        val trialDays = trial?.pricingPhases?.pricingPhaseList?.firstOrNull()?.billingPeriod?.let { days(it) } ?: 0

        val lifeOffer = life?.oneTimePurchaseOfferDetailsList?.firstOrNull()
        val lifePrice = lifeOffer?.formattedPrice ?: life?.oneTimePurchaseOfferDetails?.formattedPrice

        return Offers(sub, chosen?.offerToken, annualPrice, trialDays, life, lifeOffer?.offerToken, lifePrice)
    }

    /** Abre a tela de pagamento do Google Play. Devolve uma mensagem de erro, ou null se abriu. */
    fun buy(a: Activity, product: ProductDetails, offerToken: String?): String? {
        val c = client ?: return "Google Play indisponível"
        val p = BillingFlowParams.ProductDetailsParams.newBuilder().setProductDetails(product)
        if (!offerToken.isNullOrBlank()) p.setOfferToken(offerToken)
        val flow = BillingFlowParams.newBuilder().setProductDetailsParamsList(listOf(p.build())).build()
        val r = c.launchBillingFlow(a, flow)
        return if (r.responseCode == BillingResponseCode.OK) null else message(r)
    }

    /** Resposta do Google Play depois que a pessoa paga (ou desiste). */
    override fun onPurchasesUpdated(result: BillingResult, purchases: MutableList<Purchase>?) {
        when (result.responseCode) {
            BillingResponseCode.OK -> {
                val list = purchases.orEmpty()
                if (list.any { it.purchaseState == Purchase.PurchaseState.PENDING } &&
                    list.none { it.purchaseState == Purchase.PurchaseState.PURCHASED }
                ) {
                    onEvent?.invoke(Event.Pending)
                    return
                }
                scope.launch {
                    list.filter { it.purchaseState == Purchase.PurchaseState.PURCHASED && !it.isAcknowledged }
                        .forEach { acknowledge(it) }
                    val plan = refresh(app) ?: planOf(list).also { save(app, it) }
                    onEvent?.invoke(
                        if (plan != Plan.NONE) Event.Success(plan)
                        else Event.Error("Pagamento não confirmado. Tente novamente.")
                    )
                }
            }
            BillingResponseCode.USER_CANCELED -> onEvent?.invoke(Event.Canceled)
            BillingResponseCode.ITEM_ALREADY_OWNED -> scope.launch {
                val plan = refresh(app) ?: Plan.NONE
                onEvent?.invoke(
                    if (plan != Plan.NONE) Event.Success(plan)
                    else Event.Error("Você já possui este plano, mas não foi possível confirmar agora.")
                )
            }
            else -> onEvent?.invoke(Event.Error(message(result)))
        }
    }

    // ------------------------------------------------------------------ internos

    private fun planOf(list: List<Purchase>): Plan {
        val owned = list.filter { it.purchaseState == Purchase.PurchaseState.PURCHASED }.flatMap { it.products }
        return when {
            LIFETIME in owned -> Plan.LIFETIME
            SUB_ANNUAL in owned -> Plan.ANNUAL
            else -> Plan.NONE
        }
    }

    private fun save(c: Context, plan: Plan) {
        prefs(c).edit()
            .putBoolean(K_ENTITLED, plan != Plan.NONE)
            .putString(K_PLAN, plan.name)
            .putLong(K_CHECKED, System.currentTimeMillis())
            .apply()
    }

    private fun billingClient(): BillingClient = client ?: BillingClient.newBuilder(app)
        .setListener(this)
        .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
        .enableAutoServiceReconnection()
        .build()
        .also { client = it }

    /** Liga ao Google Play. false = loja indisponível neste aparelho ou sem conexão. */
    private suspend fun connect(): Boolean = connectLock.withLock {
        val c = try {
            billingClient()
        } catch (e: Exception) {
            return@withLock false
        }
        if (c.isReady) return@withLock true
        withTimeoutOrNull(10_000) { suspendCancellableCoroutine { cont ->
            try {
                c.startConnection(object : BillingClientStateListener {
                    override fun onBillingSetupFinished(r: BillingResult) {
                        if (cont.isActive) cont.resume(r.responseCode == BillingResponseCode.OK)
                    }

                    override fun onBillingServiceDisconnected() {
                        if (cont.isActive) cont.resume(false)
                    }
                })
            } catch (e: Exception) {
                if (cont.isActive) cont.resume(false)
            }
        } } ?: false
    }

    private suspend fun queryPurchases(type: String): List<Purchase>? = suspendCancellableCoroutine { cont ->
        val params = QueryPurchasesParams.newBuilder().setProductType(type).build()
        billingClient().queryPurchasesAsync(params) { r, list ->
            if (cont.isActive) cont.resume(if (r.responseCode == BillingResponseCode.OK) list else null)
        }
    }

    private suspend fun queryDetails(id: String, type: String): ProductDetails? = suspendCancellableCoroutine { cont ->
        val product = QueryProductDetailsParams.Product.newBuilder().setProductId(id).setProductType(type).build()
        val params = QueryProductDetailsParams.newBuilder().setProductList(listOf(product)).build()
        billingClient().queryProductDetailsAsync(params) { r, res ->
            if (cont.isActive) {
                cont.resume(if (r.responseCode == BillingResponseCode.OK) res.productDetailsList.firstOrNull() else null)
            }
        }
    }

    /** Confirma a compra no Google Play (sem isso, ela é estornada em 3 dias). */
    private suspend fun acknowledge(p: Purchase): Boolean = suspendCancellableCoroutine { cont ->
        val params = AcknowledgePurchaseParams.newBuilder().setPurchaseToken(p.purchaseToken).build()
        billingClient().acknowledgePurchase(params) { r ->
            if (cont.isActive) cont.resume(r.responseCode == BillingResponseCode.OK)
        }
    }

    /** "P5D" → 5, "P1W" → 7. */
    private fun days(period: String): Int {
        val m = Regex("P(?:(\\d+)W)?(?:(\\d+)D)?").matchEntire(period) ?: return 0
        val w = m.groupValues[1].toIntOrNull() ?: 0
        val d = m.groupValues[2].toIntOrNull() ?: 0
        return w * 7 + d
    }

    private fun message(r: BillingResult): String = when (r.responseCode) {
        BillingResponseCode.BILLING_UNAVAILABLE, BillingResponseCode.SERVICE_UNAVAILABLE,
        BillingResponseCode.SERVICE_DISCONNECTED -> "Google Play indisponível. Verifique a conexão e a conta Google da TV."
        BillingResponseCode.NETWORK_ERROR -> "Sem conexão com o Google Play. Tente novamente."
        BillingResponseCode.ITEM_UNAVAILABLE -> "Plano indisponível no momento."
        BillingResponseCode.ITEM_ALREADY_OWNED -> "Você já possui este plano."
        else -> "Não foi possível concluir (código ${r.responseCode})."
    }

    private fun prefs(c: Context): SharedPreferences =
        c.getSharedPreferences("acesso", Context.MODE_PRIVATE)

    private const val K_ENTITLED = "liberado"
    private const val K_PLAN = "plano"
    private const val K_CHECKED = "conferido"
}

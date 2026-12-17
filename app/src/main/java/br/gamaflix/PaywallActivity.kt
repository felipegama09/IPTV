package br.gamaflix

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Tela de planos (versão da Play Store): teste grátis de 5 dias + anual, ou vitalício.
 * Aparece sempre que a conta Google não tem um plano ativo.
 */
class PaywallActivity : TvActivity() {

    private lateinit var planAnnual: View
    private lateinit var planLifetime: View
    private lateinit var tvAnnualBadge: TextView
    private lateinit var tvAnnualPrice: TextView
    private lateinit var tvAnnualPer: TextView
    private lateinit var tvAnnualDesc: TextView
    private lateinit var tvAnnualCta: TextView
    private lateinit var tvLifePrice: TextView
    private lateinit var tvStatus: TextView

    private var offers: Billing.Offers? = null
    private var loadJob: Job? = null
    private var busy = false

    private val onEvent: (Billing.Event) -> Unit = { e ->
        busy = false
        when (e) {
            is Billing.Event.Success -> enter(e.plan)
            Billing.Event.Pending -> status("Pagamento em processamento. O acesso é liberado assim que o Google Play confirmar.")
            Billing.Event.Canceled -> status("Compra cancelada.")
            is Billing.Event.Error -> status(e.message, error = true)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!Billing.required) {
            // Versão pessoal: não cobra.
            enter(Billing.Plan.LIFETIME)
            return
        }
        setContentView(R.layout.activity_paywall)
        planAnnual = findViewById(R.id.planAnnual)
        planLifetime = findViewById(R.id.planLifetime)
        tvAnnualBadge = findViewById(R.id.tvAnnualBadge)
        tvAnnualPrice = findViewById(R.id.tvAnnualPrice)
        tvAnnualPer = findViewById(R.id.tvAnnualPer)
        tvAnnualDesc = findViewById(R.id.tvAnnualDesc)
        tvAnnualCta = findViewById(R.id.tvAnnualCta)
        tvLifePrice = findViewById(R.id.tvLifePrice)
        tvStatus = findViewById(R.id.tvStatus)

        listOf(planAnnual, planLifetime).forEach { card ->
            card.setOnFocusChangeListener { v, f -> Ui.focusScale(v, f, 1.04f) }
        }
        planAnnual.setOnClickListener { buyAnnual() }
        planLifetime.setOnClickListener { buyLifetime() }
        findViewById<View>(R.id.btnRestore).setOnClickListener { restore() }
        findViewById<View>(R.id.btnExit).setOnClickListener { finishAffinity() }

        Billing.onEvent = onEvent
        planAnnual.requestFocus()
        load()
    }

    /** Confere se a conta já tem plano (ex.: reinstalou o app) e busca os preços. */
    private fun load() {
        status("Conectando ao Google Play…")
        loadJob?.cancel()
        loadJob = lifecycleScope.launch {
            val plan = Billing.refresh(this@PaywallActivity)
            if (plan == null) {
                status(
                    "Não foi possível conectar ao Google Play. Confira a internet e se há uma conta Google na TV.",
                    error = true
                )
                return@launch
            }
            if (plan != Billing.Plan.NONE) {
                enter(plan)
                return@launch
            }
            val o = Billing.offers()
            offers = o
            if (o == null) {
                status("Google Play indisponível no momento. Tente novamente.", error = true)
                return@launch
            }
            showOffers(o)
            status(if (Billing.hasPending()) "Há um pagamento em processamento nesta conta." else "")
        }
    }

    private fun showOffers(o: Billing.Offers) {
        o.annualPrice?.let { tvAnnualPrice.text = it }
        o.lifetimePrice?.let { tvLifePrice.text = it }
        val price = o.annualPrice ?: tvAnnualPrice.text.toString()
        if (o.trialDays > 0) {
            tvAnnualBadge.text = "${o.trialDays} DIAS GRÁTIS"
            tvAnnualCta.text = "Começar teste grátis"
            tvAnnualDesc.text = "Teste grátis por ${o.trialDays} dias. Depois, $price por ano. " +
                "Cancele quando quiser no Google Play."
        } else {
            // Esta conta já usou o teste: assinatura direta.
            tvAnnualBadge.text = "ANUAL"
            tvAnnualCta.text = "Assinar"
            tvAnnualDesc.text = "$price por ano, com renovação automática. Cancele quando quiser no Google Play."
        }
        tvAnnualPer.text = "/ano"
    }

    private fun buyAnnual() {
        if (busy) return
        val o = offers
        val product = o?.annual
        if (product == null) {
            status("Plano anual indisponível no momento. Tente novamente em instantes.", error = true)
            load()
            return
        }
        val err = Billing.buy(this, product, o.annualOfferToken)
        if (err != null) status(err, error = true) else busy = true
    }

    private fun buyLifetime() {
        if (busy) return
        val o = offers
        val product = o?.lifetime
        if (product == null) {
            status("Plano vitalício indisponível no momento. Tente novamente em instantes.", error = true)
            load()
            return
        }
        val err = Billing.buy(this, product, o.lifetimeOfferToken)
        if (err != null) status(err, error = true) else busy = true
    }

    private fun restore() {
        status("Procurando compras nesta conta Google…")
        lifecycleScope.launch {
            when (val plan = Billing.refresh(this@PaywallActivity)) {
                null -> status("Não foi possível conectar ao Google Play.", error = true)
                Billing.Plan.NONE -> status("Nenhuma compra encontrada nesta conta Google.")
                else -> enter(plan)
            }
        }
    }

    /** Acesso liberado: segue para o app (login da lista ou Início). */
    private fun enter(plan: Billing.Plan) {
        if (Billing.required) {
            val msg = if (plan == Billing.Plan.LIFETIME) "Acesso vitalício liberado!" else "Acesso liberado!"
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }
        startActivity(
            Intent(this, LoginActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        )
        finish()
    }

    private fun status(text: String, error: Boolean = false) {
        if (!::tvStatus.isInitialized) return
        tvStatus.text = text
        tvStatus.setTextColor(getColor(if (error) R.color.accent else R.color.muted))
    }

    override fun onDestroy() {
        if (Billing.onEvent === onEvent) Billing.onEvent = null
        super.onDestroy()
    }
}

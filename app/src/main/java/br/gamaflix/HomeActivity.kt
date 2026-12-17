package br.gamaflix

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import coil.load
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Estilo dos cartões de uma faixa. */
enum class CardStyle { POSTER, WIDE, RANK }

/** Um cartão de faixa. `item` alimenta o destaque. */
class RowCard(
    val title: String,
    val logo: String?,
    val item: Item?,
    val sub: String? = null,
    val badge: String? = null,
    val rank: Int? = null,
    val onClick: () -> Unit
)

class RowData(val title: String, val cards: List<RowCard>, val style: CardStyle)

class HomeActivity : TvActivity() {

    private lateinit var rvRows: RecyclerView
    private lateinit var progress: View
    private lateinit var heroBg: ImageView
    private lateinit var heroPoster: ImageView
    private lateinit var tvHeroKind: TextView
    private lateinit var tvHeroTitle: TextView
    private lateinit var tvHeroMeta: TextView
    private lateinit var tvHeroPlot: TextView
    private lateinit var tvHeroNext: TextView
    private lateinit var rowsLm: TvLinearLayoutManager
    private val rowAdapter = RowAdapter { card -> showHero(card) }
    private var job: Job? = null
    private var heroJob: Job? = null
    private var heroKey: String? = null
    private var heroImageKey: String? = null
    private val heroInfo = HashMap<String, MediaInfo>()
    /** Assinatura do histórico usado na última montagem das faixas. */
    private var historyStamp: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Store.source == null) Store.source = Prefs.buildSource(this)
        if (Store.source == null) {
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
            return
        }
        setContentView(R.layout.activity_home)
        showCrashIfAny()
        rvRows = findViewById(R.id.rvRows)
        progress = findViewById(R.id.progress)
        heroBg = findViewById(R.id.heroBg)
        heroPoster = findViewById(R.id.heroPoster)
        tvHeroKind = findViewById(R.id.tvHeroKind)
        tvHeroTitle = findViewById(R.id.tvHeroTitle)
        tvHeroMeta = findViewById(R.id.tvHeroMeta)
        tvHeroPlot = findViewById(R.id.tvHeroPlot)
        tvHeroNext = findViewById(R.id.tvHeroNext)
        Ui.round(heroPoster, 8f)

        rowsLm = TvLinearLayoutManager(this)
        rowsLm.nav.keyline = Keyline.START
        rowsLm.nav.escapeTop = true
        // Ao trocar de faixa, o foco vai para o cartão mais próximo na horizontal.
        rowsLm.nav.focusInto = { row, focused -> TvFocusLogic.nearestIn(row, focused, R.id.rvCards) }
        rvRows.layoutManager = rowsLm
        rvRows.adapter = rowAdapter
        rvRows.itemAnimator = null
        rvRows.setItemViewCacheSize(4)

        Ui.bindTopBar(this, R.id.navHome)
        tvHeroTitle.text = "GamaFlix"
        tvHeroMeta.text = "Filmes, séries e canais ao vivo"
        tvHeroPlot.text = "Escolha um título para ver os detalhes."
    }

    override fun onResume() {
        super.onResume()
        if (isFinishing) return // sem plano ativo: indo para a tela de planos
        // Só remonta as faixas se o histórico mudou (assim o foco não se perde ao voltar).
        val stamp = History.all(this).let { h -> "${h.size}:${h.firstOrNull()?.at ?: 0}" }
        if (stamp != historyStamp || rowAdapter.itemCount == 0) {
            historyStamp = stamp
            loadRows()
        }
        if (Store.openSettings) {
            Store.openSettings = false
            openSettings()
        }
    }

    fun scrollToTop() {
        rvRows.scrollToPosition(0)
        rvRows.post { rvRows.findViewHolderForAdapterPosition(0)?.itemView?.findViewById<RecyclerView>(R.id.rvCards)?.getChildAt(0)?.requestFocus() }
    }

    /** Faixas da Início. Catálogos são baixados fora da tela; listas são montadas em segundo plano. */
    private fun loadRows() {
        val source = Store.source ?: return
        job?.cancel()
        progress.visibility = View.VISIBLE
        job = lifecycleScope.launch {
            var rows: List<RowData> = emptyList()
            try {
                val recent = History.all(this@HomeActivity)
                // Os três catálogos são baixados ao mesmo tempo.
                val (live, movies, series) = coroutineScope {
                    val l = async { Store.cache[Kind.LIVE] ?: source.load(Kind.LIVE) }
                    val m = async { Store.cache[Kind.MOVIE] ?: source.load(Kind.MOVIE) }
                    val s = async { Store.cache[Kind.SERIES] ?: source.load(Kind.SERIES) }
                    Triple(l.await(), m.await(), s.await())
                }
                Store.cache[Kind.LIVE] = live
                Store.cache[Kind.MOVIE] = movies
                Store.cache[Kind.SERIES] = series
                rows = withContext(Dispatchers.Default) { buildRows(recent, live, movies, series) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(this@HomeActivity, "Falha ao carregar: ${e.message ?: e.javaClass.simpleName}", Toast.LENGTH_LONG).show()
            } finally {
                progress.visibility = View.GONE
            }
            rowAdapter.set(rows)
            if (heroKey == null) rows.firstOrNull()?.cards?.firstOrNull()?.let { showHero(it) }
            // Primeiro cartão já focado: o controle funciona assim que a tela abre.
            rvRows.post {
                val f = currentFocus
                if (f == null || TOP_IDS.contains(f.id)) {
                    rvRows.findViewHolderForAdapterPosition(0)?.itemView
                        ?.findViewById<RecyclerView>(R.id.rvCards)?.getChildAt(0)?.requestFocus()
                }
            }
        }
    }

    private fun buildRows(recent: List<Hist>, live: Catalog, movies: Catalog, series: Catalog): List<RowData> {
        val rows = ArrayList<RowData>()

        val vod = recent.filter { it.kind != Kind.LIVE }.take(20)
        if (vod.isNotEmpty()) {
            rows.add(RowData("Continuar assistindo", vod.map { h ->
                val item = Item(h.id, h.name, h.logo, "", h.url, h.kind)
                RowCard(h.name, h.logo, item, badge = "▶ ${fmt(h.pos)}") {
                    if (h.kind == Kind.SERIES) playResume(item, h.pos) else openDetail(item)
                }
            }, CardStyle.POSTER))
        }

        val seen = recent.filter { it.kind == Kind.LIVE }.take(20)
        val channels: List<Item>
        val channelTitle: String
        if (seen.isNotEmpty()) {
            channels = seen.map { h -> Item(h.id, h.name, h.logo, "", h.url, Kind.LIVE) }
            channelTitle = "Canais que você assistiu"
        } else {
            val telecine = live.cats.filter { it.name.contains("telecine", ignoreCase = true) }.map { it.id }.toSet()
            val tc = if (telecine.isEmpty()) emptyList() else live.items.filter { it.cat in telecine }.take(20)
            channels = tc.ifEmpty { live.items.take(20) }
            channelTitle = if (tc.isNotEmpty()) "Canais Telecine" else "Canais ao vivo"
        }
        if (channels.isNotEmpty()) {
            rows.add(RowData(channelTitle, channels.mapIndexed { i, ch ->
                RowCard(ch.name, ch.logo, ch, sub = "Ao vivo", badge = "AO VIVO") { playChannels(channels, i) }
            }, CardStyle.WIDE))
        }

        val newMovies = movies.recent(40)
        if (newMovies.isNotEmpty()) {
            rows.add(RowData("Top 10 filmes", newMovies.take(10).mapIndexed { i, m ->
                RowCard(m.name, m.logo, m, rank = i + 1) { openDetail(m) }
            }, CardStyle.RANK))
            if (newMovies.size > 10) rows.add(RowData("Lançamentos em filmes", newMovies.drop(10).map { m ->
                RowCard(m.name, m.logo, m, badge = "NOVO") { openDetail(m) }
            }, CardStyle.POSTER))
        }

        val newSeries = series.recent(40)
        if (newSeries.isNotEmpty()) {
            rows.add(RowData("Top 10 séries", newSeries.take(10).mapIndexed { i, s ->
                RowCard(s.name, s.logo, s, rank = i + 1) { openDetail(s) }
            }, CardStyle.RANK))
            if (newSeries.size > 10) rows.add(RowData("Séries novas", newSeries.drop(10).map { s ->
                RowCard(s.name, s.logo, s, badge = "NOVO") { openDetail(s) }
            }, CardStyle.POSTER))
        }

        // Algumas categorias de filmes com bastante conteúdo.
        movies.nonEmptyCats
            .filter { (movies.counts[it.id] ?: 0) >= 8 }
            .take(4)
            .forEach { cat ->
                val list = movies.byCat[cat.id].orEmpty().take(24)
                rows.add(RowData(cat.name, list.map { m -> RowCard(m.name, m.logo, m) { openDetail(m) } }, CardStyle.POSTER))
            }
        return rows
    }

    /** Atualiza o destaque com o item focado. Texto na hora; sinopse e imagem com pequeno atraso. */
    private fun showHero(card: RowCard) {
        val item = card.item ?: return
        val key = "${item.kind}:${item.id}"
        if (heroKey == key) return
        heroKey = key
        tvHeroKind.text = Ui.kindLabel(item.kind)
        tvHeroTitle.text = item.name
        val cat = Ui.catName(item)
        tvHeroMeta.text = cat
        tvHeroPlot.text = ""
        tvHeroNext.visibility = View.GONE
        if (item.kind == Kind.LIVE) {
            heroPoster.visibility = View.GONE
        } else {
            heroPoster.visibility = View.VISIBLE
            heroPoster.load(item.logo) { size(256, 384) }
        }
        heroJob?.cancel()
        heroJob = lifecycleScope.launch {
            delay(320)
            val hero = try {
                loadHero(item)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Hero("", "", "", null, false)
            }
            if (heroKey != key) return@launch
            tvHeroPlot.text = hero.plot
            if (hero.meta.isNotBlank()) tvHeroMeta.text = listOf(hero.meta, cat).filter { it.isNotBlank() }.joinToString("  •  ")
            tvHeroNext.text = hero.next
            tvHeroNext.visibility = if (hero.next.isBlank()) View.GONE else View.VISIBLE
            setHeroImage(hero.image, hero.isBackdrop, key)
        }
    }

    private class Hero(val plot: String, val meta: String, val next: String, val image: String?, val isBackdrop: Boolean)

    /** Canais: programa atual e próximo do EPG. Filmes e séries: sinopse e ficha técnica. */
    private suspend fun loadHero(item: Item): Hero {
        if (item.kind == Kind.LIVE) {
            val progs = Store.source?.epg(item) ?: emptyList()
            val t = System.currentTimeMillis() / 1000
            val now = progs.firstOrNull { t >= it.start && t < it.stop }
            val next = progs.firstOrNull { it.start >= (now?.stop ?: t) }
            val plot = when {
                now == null -> ""
                now.desc.isNotBlank() -> "${now.title} — ${now.desc}"
                else -> now.title
            }
            val meta = if (now == null) "" else "Agora ${hm(now.start)} – ${hm(now.stop)}"
            val nextText = if (next == null) "" else "A seguir: ${next.title}  ·  ${hm(next.start)}"
            return Hero(plot, meta, nextText, item.logo, false)
        }
        val key = "${item.kind}:${item.id}"
        val info = heroInfo[key] ?: Store.source!!.info(item).also { heroInfo[key] = it }
        val meta = listOf(
            info.year,
            info.duration,
            if (info.rating.isNotBlank()) "★ ${info.rating}" else "",
            info.genre
        ).filter { it.isNotBlank() }.joinToString("  •  ")
        val backdrop = info.backdrop
        return if (!backdrop.isNullOrBlank()) Hero(info.plot, meta, "", backdrop, true)
        else Hero(info.plot, meta, "", info.poster ?: item.logo, false)
    }

    private fun hm(sec: Long): String =
        java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(sec * 1000))

    /**
     * Fundo do destaque, com transição suave e zoom lento.
     * Sem imagem de fundo própria, usa a capa em baixa resolução: ampliada, ela fica desfocada.
     */
    private fun setHeroImage(url: String?, isBackdrop: Boolean, key: String) {
        val imgKey = "$url|$isBackdrop"
        if (imgKey == heroImageKey) return
        heroImageKey = imgKey
        heroBg.animate().cancel()
        heroBg.animate().alpha(0f).setDuration(160).withEndAction {
            if (heroKey != key) return@withEndAction
            if (url.isNullOrBlank()) {
                heroBg.setImageDrawable(null)
                return@withEndAction
            }
            heroBg.load(url) {
                if (isBackdrop) size(1280, 720) else size(24, 36)
                listener(onSuccess = { _, _ ->
                    heroBg.scaleX = 1f
                    heroBg.scaleY = 1f
                    heroBg.animate().alpha(if (isBackdrop) 0.85f else 0.6f).setDuration(300).withEndAction {
                        heroBg.animate().scaleX(1.08f).scaleY(1.08f).setDuration(9000).start()
                    }.start()
                })
            }
        }.start()
    }

    private fun fmt(ms: Long): String {
        val s = ms / 1000
        val h = s / 3600
        val m = (s % 3600) / 60
        val sec = s % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%02d:%02d".format(m, sec)
    }

    private fun openDetail(item: Item) {
        Pick.item = item
        startActivity(Intent(this, DetailActivity::class.java))
    }

    /** Continua um episódio de onde parou (sem abrir a tela de detalhes). */
    private fun playResume(item: Item, pos: Long) {
        Store.playList = listOf(item)
        Store.playIndex = 0
        Store.zap = false
        Store.autoNext = false
        Resume.pos = pos
        startActivity(Intent(this, PlayerActivity::class.java))
    }

    /** Assiste um canal em tela cheia; setas trocam entre os canais da lista. */
    private fun playChannels(list: List<Item>, index: Int) {
        Store.playList = list
        Store.playIndex = index
        Store.zap = true
        Store.autoNext = false
        startActivity(Intent(this, PlayerActivity::class.java))
    }

    fun openSettings() {
        val actions = ArrayList<Pair<String, () -> Unit>>()
        if (Billing.required) actions.add("Minha assinatura" to { showSubscription() })
        actions.add("Atualizar lista" to { refreshList() })
        actions.add("Alterar dados da lista" to { editList() })
        actions.add("Apagar assistidos recentemente" to { confirmClearHistory() })
        actions.add("Sair da conta" to { logout() })
        AlertDialog.Builder(this, R.style.NovaDialog)
            .setTitle("Configurações")
            .setItems(actions.map { it.first }.toTypedArray()) { _, which -> actions[which].second() }
            .setNegativeButton("Fechar", null)
            .show()
    }

    /** Plano atual e atalho para gerenciar (ou cancelar) a assinatura no Google Play. */
    private fun showSubscription() {
        val plan = Billing.plan(this)
        val text = when (plan) {
            Billing.Plan.LIFETIME -> "Plano vitalício ativo. Acesso liberado para sempre nesta conta Google."
            Billing.Plan.ANNUAL -> "Assinatura anual ativa (ou em período de teste grátis).\n\n" +
                "Para cancelar ou trocar a forma de pagamento, use o Google Play."
            Billing.Plan.NONE -> "Nenhum plano ativo."
        }
        val b = AlertDialog.Builder(this, R.style.NovaDialog)
            .setTitle("Minha assinatura")
            .setMessage(text)
            .setNegativeButton("Fechar", null)
        if (plan == Billing.Plan.ANNUAL) {
            b.setPositiveButton("Gerenciar no Google Play") { _, _ ->
                val url = "https://play.google.com/store/account/subscriptions?sku=${Billing.SUB_ANNUAL}&package=$packageName"
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)))
                } catch (e: Exception) {
                    Toast.makeText(this, "Abra o Google Play > Pagamentos e assinaturas", Toast.LENGTH_LONG).show()
                }
            }
        }
        b.show()
    }

    /** Descarta o cache e baixa a lista de novo. */
    private fun refreshList() {
        Store.cache.clear()
        heroInfo.clear()
        Toast.makeText(this, "Atualizando lista...", Toast.LENGTH_SHORT).show()
        loadRows()
    }

    private fun editList() {
        startActivity(Intent(this, LoginActivity::class.java).putExtra("edit", true))
    }

    private fun confirmClearHistory() {
        AlertDialog.Builder(this, R.style.NovaDialog)
            .setTitle("Apagar assistidos recentemente?")
            .setMessage("Os filmes, séries e canais vistos recentemente serão removidos.")
            .setPositiveButton("Apagar") { _, _ ->
                History.clear(this)
                Toast.makeText(this, "Histórico apagado", Toast.LENGTH_SHORT).show()
                historyStamp = null
                loadRows()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun logout() {
        Prefs.clear(this)
        Store.reset()
        startActivity(Intent(this, LoginActivity::class.java))
        finish()
    }

    /** Se o app fechou sozinho na última vez, mostra o erro gravado para copiar e enviar. */
    private fun showCrashIfAny() {
        val f = File(filesDir, App.CRASH_FILE)
        if (!f.exists()) return
        val text = try { f.readText() } catch (e: Exception) { return }
        AlertDialog.Builder(this, R.style.NovaDialog)
            .setTitle("O app fechou inesperadamente")
            .setMessage(text.take(3500))
            .setPositiveButton("Copiar erro") { _, _ ->
                val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("erro", text))
                f.delete()
                Toast.makeText(this, "Erro copiado", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Fechar") { _, _ -> f.delete() }
            .setCancelable(false)
            .show()
    }

    companion object {
        private val TOP_IDS = setOf(
            R.id.navSearch, R.id.navHome, R.id.navLive, R.id.navMovies, R.id.navSeries, R.id.navSettings
        )
    }
}

/** Faixas (linhas) da Início e da Pesquisa. */
class RowAdapter(private val onFocusCard: (RowCard) -> Unit) : RecyclerView.Adapter<RowAdapter.VH>() {

    private var rows: List<RowData> = emptyList()
    private val pool = RecyclerView.RecycledViewPool()

    fun set(r: List<RowData>) {
        rows = r
        notifyDataSetChanged()
    }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val title: TextView = v.findViewById(R.id.rowTitle)
        val cards: RecyclerView = v.findViewById(R.id.rvCards)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val h = VH(LayoutInflater.from(parent.context).inflate(R.layout.item_row, parent, false))
        val lm = TvLinearLayoutManager(parent.context, RecyclerView.HORIZONTAL)
        lm.nav.keyline = Keyline.START
        lm.nav.escapeLeft = false
        h.cards.layoutManager = lm
        h.cards.itemAnimator = null
        h.cards.setRecycledViewPool(pool)
        return h
    }

    override fun getItemCount() = rows.size

    override fun onBindViewHolder(h: VH, i: Int) {
        val row = rows[i]
        h.title.text = row.title
        h.cards.adapter = CardAdapter(row.cards, row.style, onFocusCard)
    }
}

class CardAdapter(
    private val cards: List<RowCard>,
    private val style: CardStyle,
    private val onFocusCard: (RowCard) -> Unit
) : RecyclerView.Adapter<CardAdapter.VH>() {

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val frame: View = v.findViewById(R.id.frame)
        val img: ImageView = v.findViewById(R.id.img)
        val fallback: TextView = v.findViewById(R.id.fallback)
        val title: TextView? = v.findViewById(R.id.title)
        val sub: TextView? = v.findViewById(R.id.sub)
        val badge: TextView? = v.findViewById(R.id.badge)
        val rank: TextView? = v.findViewById(R.id.rank)
    }

    override fun getItemViewType(position: Int) = style.ordinal

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val layout = when (CardStyle.values()[viewType]) {
            CardStyle.POSTER -> R.layout.item_poster
            CardStyle.WIDE -> R.layout.item_wide
            CardStyle.RANK -> R.layout.item_rank
        }
        val v = LayoutInflater.from(parent.context).inflate(layout, parent, false)
        val d = parent.resources.displayMetrics.density
        val lp = RecyclerView.LayoutParams(v.layoutParams)
        lp.marginEnd = (14 * d).toInt()
        if (viewType == CardStyle.POSTER.ordinal) {
            lp.width = (104 * d).toInt()
            v.findViewById<View>(R.id.frame).layoutParams.height = (156 * d).toInt()
            v.findViewById<View>(R.id.title).visibility = View.GONE
        }
        v.layoutParams = lp
        val h = VH(v)
        Ui.round(h.frame, 8f)
        return h
    }

    override fun getItemCount() = cards.size

    override fun onBindViewHolder(h: VH, i: Int) {
        val card = cards[i]
        h.fallback.text = card.title
        h.title?.text = card.title
        h.sub?.let { s ->
            s.text = card.sub.orEmpty()
            s.visibility = if (card.sub.isNullOrBlank()) View.GONE else View.VISIBLE
        }
        h.badge?.let { b ->
            b.text = card.badge.orEmpty()
            b.visibility = if (card.badge.isNullOrBlank()) View.GONE else View.VISIBLE
        }
        h.rank?.text = card.rank?.toString().orEmpty()
        val wide = style == CardStyle.WIDE
        if (wide) {
            val pad = (14 * h.itemView.resources.displayMetrics.density).toInt()
            h.img.setPadding(pad, pad, pad, pad)
        }
        Ui.image(h.img, card.logo, h.fallback, if (wide) 320 else 240, if (wide) 180 else 360)
        h.itemView.setOnClickListener { card.onClick() }
        h.itemView.setOnFocusChangeListener { v, f ->
            Ui.focusScale(v, f, 1.08f)
            if (f) onFocusCard(card)
        }
    }
}

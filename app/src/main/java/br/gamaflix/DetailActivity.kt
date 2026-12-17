package br.gamaflix

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import coil.load
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class DetailActivity : TvActivity() {

    private lateinit var item: Item
    private lateinit var ivBackdrop: ImageView
    private lateinit var ivPoster: ImageView
    private lateinit var tvKind: TextView
    private lateinit var tvTitle: TextView
    private lateinit var tvMeta: TextView
    private lateinit var tvDirector: TextView
    private lateinit var tvCast: TextView
    private lateinit var tvPlot: TextView
    private lateinit var btnPlay: TextView
    private lateinit var btnContinue: TextView
    private lateinit var btnExternal: TextView
    private lateinit var epColumn: View
    private lateinit var tvEpHeader: TextView
    private lateinit var rvEps: RecyclerView
    private lateinit var progress: View

    private var episodes: List<Ep> = emptyList()
    private var selectedEp = 0
    private var continuePos = 0L
    private val epAdapter = EpAdapter { p ->
        selectedEp = p
        playEpisode(p)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val picked = Pick.item
        if (picked == null || Store.source == null) {
            finish()
            return
        }
        item = picked
        setContentView(R.layout.activity_detail)

        ivBackdrop = findViewById(R.id.ivBackdrop)
        ivPoster = findViewById(R.id.ivPoster)
        tvKind = findViewById(R.id.tvKind)
        tvTitle = findViewById(R.id.tvTitle)
        tvMeta = findViewById(R.id.tvMeta)
        tvDirector = findViewById(R.id.tvDirector)
        tvCast = findViewById(R.id.tvCast)
        tvPlot = findViewById(R.id.tvPlot)
        btnPlay = findViewById(R.id.btnPlay)
        btnContinue = findViewById(R.id.btnContinue)
        btnExternal = findViewById(R.id.btnExternal)
        epColumn = findViewById(R.id.epColumn)
        tvEpHeader = findViewById(R.id.tvEpHeader)
        rvEps = findViewById(R.id.rvEps)
        progress = findViewById(R.id.progress)
        Ui.round(ivPoster, 8f)

        tvKind.text = Ui.kindLabel(item.kind)
        tvTitle.text = item.name
        tvMeta.text = Ui.catName(item)
        val logo = item.logo
        if (!logo.isNullOrBlank()) {
            ivPoster.load(logo) { size(360, 540) }
            setBackdrop(logo, false)
        }

        val epLm = TvLinearLayoutManager(this)
        epLm.nav.keyline = Keyline.CENTER
        epLm.nav.escapeTop = false
        epLm.nav.escapeLeft = true
        rvEps.layoutManager = epLm
        rvEps.adapter = epAdapter
        rvEps.itemAnimator = null

        btnExternal.setOnClickListener { openExternal() }

        if (item.kind == Kind.SERIES) {
            // Séries: os episódios só são carregados quando a pessoa escolhe.
            btnPlay.text = "▶  Episódios"
            btnPlay.setOnClickListener { showEpisodes() }
        } else {
            btnPlay.setOnClickListener { playMovie(0L) }
            History.all(this).firstOrNull { it.url == item.url }?.takeIf { it.pos >= 5_000 }?.let { saved ->
                continuePos = saved.pos
                btnContinue.text = "↺  Continuar de ${fmt(saved.pos)}"
                btnContinue.visibility = View.VISIBLE
                btnContinue.setOnClickListener { playMovie(continuePos) }
            }
        }

        // Voltar com os episódios abertos fecha o painel (e não a tela).
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (epColumn.visibility == View.VISIBLE) {
                    hideEpisodes()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })

        (if (btnContinue.visibility == View.VISIBLE) btnContinue else btnPlay).requestFocus()
        loadInfo()
    }

    /** Fundo: imagem própria, ou a capa em baixa resolução (ampliada, fica desfocada). */
    private fun setBackdrop(url: String, isBackdrop: Boolean) {
        ivBackdrop.load(url) {
            if (isBackdrop) size(1280, 720) else size(24, 36)
            listener(onSuccess = { _, _ ->
                ivBackdrop.animate().alpha(if (isBackdrop) 0.8f else 0.55f).setDuration(300).start()
            })
        }
    }

    private fun loadInfo() {
        progress.visibility = View.VISIBLE
        lifecycleScope.launch {
            val info = try {
                Store.source!!.info(item)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                progress.visibility = View.GONE
                tvPlot.text = "Não foi possível carregar a sinopse (${e.message ?: "erro de conexão"})."
                return@launch
            }
            progress.visibility = View.GONE

            val backdrop = info.backdrop
            if (!backdrop.isNullOrBlank()) setBackdrop(backdrop, true)
            val poster = info.poster
            if (!poster.isNullOrBlank() && poster != item.logo) ivPoster.load(poster) { size(360, 540) }

            val rating = if (info.rating.isNotBlank()) "★ ${info.rating}" else ""
            val cat = Ui.catName(item)
            tvMeta.text = listOf(info.year, info.duration, rating, info.genre.ifBlank { cat })
                .filter { it.isNotBlank() }
                .joinToString("  •  ")
            tvDirector.text = if (info.director.isNotBlank()) "Direção: ${info.director}" else ""
            tvDirector.visibility = if (info.director.isNotBlank()) View.VISIBLE else View.GONE
            tvCast.text = if (info.cast.isNotBlank()) "Elenco: ${info.cast}" else ""
            tvCast.visibility = if (info.cast.isNotBlank()) View.VISIBLE else View.GONE
            tvPlot.text = info.plot
            tvPlot.visibility = if (info.plot.isNotBlank()) View.VISIBLE else View.GONE
        }
    }

    private var epRequested = false

    private fun showEpisodes() {
        epColumn.visibility = View.VISIBLE
        if (!BuildConfig.MOBILE) {
            // TV: o painel de episódios ocupa a direita, no lugar da capa.
            ivPoster.visibility = View.GONE
            setInfoEnd(420)
        }
        if (!epRequested) {
            epRequested = true
            tvEpHeader.text = "Carregando episódios..."
            loadEpisodes()
        } else {
            rvEps.post { Ui.focusRow(rvEps, selectedEp) }
        }
    }

    private fun hideEpisodes() {
        epColumn.visibility = View.GONE
        ivPoster.visibility = View.VISIBLE
        if (!BuildConfig.MOBILE) setInfoEnd(300)
        btnPlay.requestFocus()
    }

    /** Margem direita do texto (abre espaço para o painel de episódios). */
    private fun setInfoEnd(dp: Int) {
        val col = findViewById<View>(R.id.infoColumn)
        val px = (dp * resources.displayMetrics.density).toInt()
        col.setPadding(col.paddingLeft, col.paddingTop, px, col.paddingBottom)
    }

    private fun loadEpisodes() {
        lifecycleScope.launch {
            try {
                episodes = Store.source!!.episodes(item)
                epAdapter.set(episodes)
                tvEpHeader.text = if (episodes.isEmpty()) "Sem episódios disponíveis" else "Episódios (${episodes.size})"
                rvEps.post { Ui.focusRow(rvEps, 0) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                epRequested = false
                tvEpHeader.text = "Falha ao carregar episódios"
            }
        }
    }

    private fun playMovie(startMs: Long) {
        Store.playList = listOf(item)
        Store.playIndex = 0
        Store.zap = false
        Store.autoNext = false
        Resume.pos = startMs
        startActivity(Intent(this, PlayerActivity::class.java))
    }

    /** Toca o episódio escolhido e segue para o próximo sozinho. Retoma se já foi assistido. */
    private fun playEpisode(index: Int) {
        val ep = episodes.getOrNull(index) ?: return
        val items = episodes.map { Item(it.url, it.title, item.logo, "", it.url, Kind.SERIES) }
        Store.playList = items
        Store.playIndex = index
        Store.zap = false
        Store.autoNext = true
        Resume.pos = History.all(this).firstOrNull { it.url == ep.url }?.pos ?: 0L
        startActivity(Intent(this, PlayerActivity::class.java))
    }

    /** Abre o filme (ou o episódio selecionado) num app de mídia instalado no aparelho. */
    private fun openExternal() {
        val url = if (item.kind == Kind.SERIES) episodes.getOrNull(selectedEp)?.url else item.url
        if (url.isNullOrBlank()) {
            Toast.makeText(this, "Abra os episódios e escolha um", Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(url), "video/*")
        try {
            startActivity(Intent.createChooser(intent, "Abrir com"))
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, "Nenhum app de mídia encontrado", Toast.LENGTH_LONG).show()
        }
    }

    private fun fmt(ms: Long): String {
        val s = ms / 1000
        val h = s / 3600
        val m = (s % 3600) / 60
        val sec = s % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%02d:%02d".format(m, sec)
    }
}

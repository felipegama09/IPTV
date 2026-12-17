package br.gamaflix

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@UnstableApi
class LiveActivity : TvActivity() {

    private lateinit var rvCats: RecyclerView
    private lateinit var rvChannels: RecyclerView
    private lateinit var preview: PlayerView
    private lateinit var progress: View
    private lateinit var tvEmpty: TextView
    private lateinit var tvSectionCount: TextView
    private lateinit var tvPreviewHint: TextView
    private lateinit var tvChannelName: TextView
    private lateinit var tvNowTitle: TextView
    private lateinit var tvNowTime: TextView
    private lateinit var pbNow: ProgressBar
    private lateinit var tvNowDesc: TextView
    private lateinit var tvNextTitle: TextView
    private lateinit var tvNextTime: TextView

    // post(): a troca de categoria acontece depois do layout, nunca durante ele
    private val catAdapter = CatAdapter { i, byClick -> rvCats.post { onCat(i, byClick) } }
    private val channelAdapter = ChannelAdapter(
        onFocus = { p -> schedulePreview(p) },
        onClick = { p -> onChannelClick(p) },
        onNeedEpg = { loadEpg(it) }
    )

    private var cats: List<Cat> = emptyList()
    private var catIndex = 0
    private var channels: List<Item> = emptyList()
    private var selected = -1
    private var player: ExoPlayer? = null
    private var loadJob: Job? = null
    private val handler = Handler(Looper.getMainLooper())
    private val epgCache = HashMap<String, Pair<Long, List<Prog>>>()
    private val previewRunnable = Runnable { previewSelected() }
    private val ticker = object : Runnable {
        override fun run() {
            refreshNowNext()
            handler.postDelayed(this, 30_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Store.source == null) Store.source = Prefs.buildSource(this)
        if (Store.source == null) {
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
            return
        }
        setContentView(R.layout.activity_live)
        rvCats = findViewById(R.id.rvCats)
        rvChannels = findViewById(R.id.rvChannels)
        preview = findViewById(R.id.preview)
        progress = findViewById(R.id.progress)
        tvEmpty = findViewById(R.id.tvEmpty)
        tvSectionCount = findViewById(R.id.tvSectionCount)
        tvPreviewHint = findViewById(R.id.tvPreviewHint)
        tvChannelName = findViewById(R.id.tvChannelName)
        tvNowTitle = findViewById(R.id.tvNowTitle)
        tvNowTime = findViewById(R.id.tvNowTime)
        pbNow = findViewById(R.id.pbNow)
        tvNowDesc = findViewById(R.id.tvNowDesc)
        tvNextTitle = findViewById(R.id.tvNextTitle)
        tvNextTime = findViewById(R.id.tvNextTime)
        val previewBox = findViewById<View>(R.id.previewBox)
        if (BuildConfig.MOBILE) {
            // Celular: prévia na largura toda, em 16:9.
            previewBox.post {
                val lp = previewBox.layoutParams
                lp.height = previewBox.width * 9 / 16
                previewBox.layoutParams = lp
            }
        } else {
            Ui.round(previewBox, 8f)
        }

        // TV: coluna de categorias. Celular: faixa horizontal de chips.
        val catLm = TvLinearLayoutManager(this, if (BuildConfig.MOBILE) RecyclerView.HORIZONTAL else RecyclerView.VERTICAL)
        catLm.nav.keyline = Keyline.CENTER
        rvCats.layoutManager = catLm
        rvCats.adapter = catAdapter
        rvCats.itemAnimator = null

        val chLm = TvLinearLayoutManager(this)
        chLm.nav.keyline = Keyline.CENTER
        // Seta esquerda na lista de canais volta à categoria atual (não à linha alinhada).
        chLm.nav.onLeftEdge = { Ui.focusRow(rvCats, catIndex) }
        rvChannels.layoutManager = chLm
        rvChannels.adapter = channelAdapter
        rvChannels.itemAnimator = null
        rvChannels.setItemViewCacheSize(12)

        findViewById<TextView>(R.id.btnEpg).setOnClickListener { showFullEpg() }
        findViewById<TextView>(R.id.btnFull).setOnClickListener { if (selected >= 0) openFull(selected) }
        Ui.bindTopBar(this, R.id.navLive)
        loadCatalog()
    }

    private fun loadCatalog() {
        val source = Store.source ?: return
        progress.visibility = View.VISIBLE
        loadJob?.cancel()
        loadJob = lifecycleScope.launch {
            try {
                val c = Store.cache[Kind.LIVE] ?: source.load(Kind.LIVE).also { Store.cache[Kind.LIVE] = it }
                cats = listOf(Cat("*", "Todos")) + c.nonEmptyCats
                val counts = HashMap(c.counts)
                counts["*"] = c.items.size
                catIndex = 0
                catAdapter.setData(cats, 0, counts)
                tvSectionCount.text = "${c.items.size} canais  •  ${c.nonEmptyCats.size} categorias"
                showCategory(0)
                rvChannels.post { Ui.focusRow(rvChannels, 0) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                tvEmpty.text = "Falha ao carregar: ${e.message ?: e.javaClass.simpleName}"
                tvEmpty.visibility = View.VISIBLE
            } finally {
                progress.visibility = View.GONE
            }
        }
    }

    private fun onCat(i: Int, byClick: Boolean) {
        if (i == catIndex) {
            if (byClick) Ui.focusRow(rvChannels, 0)
            return
        }
        catIndex = i
        catAdapter.setSelected(i)
        showCategory(i)
        if (byClick) rvChannels.post { Ui.focusRow(rvChannels, 0) }
    }

    private fun showCategory(i: Int) {
        val c = Store.cache[Kind.LIVE] ?: return
        val cat = cats.getOrNull(i) ?: return
        channels = if (cat.id == "*") c.items else c.byCat[cat.id].orEmpty()
        channelAdapter.set(channels)
        rvChannels.scrollToPosition(0)
        tvEmpty.text = "Nenhum canal nesta categoria."
        tvEmpty.visibility = if (channels.isEmpty()) View.VISIBLE else View.GONE
        selected = -1
        if (channels.isNotEmpty()) schedulePreview(0) else refreshNowNext()
    }

    /**
     * Toque/OK num canal. TV: abre em tela cheia.
     * Celular: o primeiro toque mostra a prévia; tocar de novo no mesmo canal abre em tela cheia.
     */
    private fun onChannelClick(p: Int) {
        if (!BuildConfig.MOBILE || p == selected) {
            openFull(p)
            return
        }
        selected = p
        channelAdapter.select(p)
        refreshNowNext()
        handler.removeCallbacks(previewRunnable)
        previewSelected()
    }

    /** Espera o foco parar no canal antes de carregar a prévia (evita carregar a cada tecla). */
    private fun schedulePreview(p: Int) {
        selected = p
        channelAdapter.select(p)
        refreshNowNext()
        handler.removeCallbacks(previewRunnable)
        handler.postDelayed(previewRunnable, 600)
    }

    private fun previewSelected() {
        try {
            previewNow()
        } catch (e: Exception) {
            tvPreviewHint.text = "Erro na prévia"
            tvPreviewHint.visibility = View.VISIBLE
        }
    }

    private fun previewNow() {
        val item = channels.getOrNull(selected) ?: return
        val url = item.url ?: return
        val p = player ?: createPlayer().also { player = it }
        tvPreviewHint.text = if (BuildConfig.MOBILE) "Carregando... toque de novo para tela cheia" else "Carregando..."
        tvPreviewHint.visibility = View.VISIBLE
        p.setMediaItem(MediaItem.fromUri(url))
        p.prepare()
        p.playWhenReady = true
        loadEpg(item)
    }

    private fun createPlayer(): ExoPlayer {
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(Net.UA)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(10_000)
            .setReadTimeoutMs(15_000)
        val p = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(http))
            .build()
        p.volume = 0f // prévia sem som
        p.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) tvPreviewHint.visibility = View.GONE
            }

            override fun onPlayerError(error: PlaybackException) {
                tvPreviewHint.text = "Sem sinal"
                tvPreviewHint.visibility = View.VISIBLE
            }
        })
        preview.player = p
        return p
    }

    private fun stopPreview() {
        handler.removeCallbacks(previewRunnable)
        player?.stop()
    }

    private val epgGate = Semaphore(3)
    private val epgPending = HashSet<String>()

    private fun loadEpg(item: Item) {
        val cached = epgCache[item.id]
        if (cached != null && System.currentTimeMillis() - cached.first < 5 * 60_000) {
            channelAdapter.setNow(item.id, nowOf(cached.second, nowSec()))
            return
        }
        if (!epgPending.add(item.id)) return
        lifecycleScope.launch {
            val progs = try {
                epgGate.withPermit { Store.source?.epg(item) ?: emptyList() }
            } catch (e: CancellationException) {
                epgPending.remove(item.id)
                throw e
            } catch (e: Exception) {
                emptyList()
            }
            epgPending.remove(item.id)
            epgCache[item.id] = System.currentTimeMillis() to progs
            channelAdapter.setNow(item.id, nowOf(progs, nowSec()))
            if (channels.getOrNull(selected)?.id == item.id) refreshNowNext()
        }
    }

    private fun refreshNowNext() {
        val item = channels.getOrNull(selected)
        val progs: List<Prog> = item?.let { epgCache[it.id]?.second }.orEmpty()
        val t = nowSec()
        val now = nowOf(progs, t)
        val next = progs.firstOrNull { it.start >= (now?.stop ?: t) }

        tvChannelName.text = item?.name?.uppercase(Locale.getDefault()).orEmpty()
        tvNowTitle.text = now?.title ?: (item?.name ?: "Selecione um canal")
        tvNowTime.text = now?.let { "${hm(it.start)} – ${hm(it.stop)}" } ?: ""
        if (now != null && now.stop > now.start) {
            pbNow.progress = (((t - now.start) * 1000) / (now.stop - now.start)).toInt().coerceIn(0, 1000)
            pbNow.visibility = View.VISIBLE
        } else {
            pbNow.visibility = View.INVISIBLE
        }
        tvNowDesc.text = when {
            now != null && now.desc.isNotBlank() -> now.desc
            item != null && epgCache.containsKey(item.id) && progs.isEmpty() -> "Este canal não tem guia de programação."
            else -> ""
        }
        tvNextTitle.text = next?.let { "A seguir: ${it.title}" } ?: ""
        tvNextTime.text = next?.let { "${hm(it.start)} – ${hm(it.stop)}" } ?: ""
    }

    private fun openFull(p: Int) {
        if (channels.isEmpty()) return
        Store.playList = channels
        Store.playIndex = p
        Store.zap = true
        Store.autoNext = false
        stopPreview()
        startActivity(Intent(this, PlayerActivity::class.java))
    }

    /** Programação completa do canal (com descrição de cada programa). */
    private fun showFullEpg() {
        val item = channels.getOrNull(selected)
        if (item == null) {
            Toast.makeText(this, "Selecione um canal", Toast.LENGTH_SHORT).show()
            return
        }
        lifecycleScope.launch {
            val progs = try {
                Store.source?.epg(item) ?: emptyList()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emptyList()
            }
            if (progs.isEmpty()) {
                Toast.makeText(this@LiveActivity, "Este canal não tem programação disponível", Toast.LENGTH_LONG).show()
                return@launch
            }
            val text = progs.joinToString("\n\n") { p ->
                val head = "${hm(p.start)} – ${hm(p.stop)}  ${p.title}"
                if (p.desc.isNotBlank()) "$head\n${p.desc}" else head
            }
            AlertDialog.Builder(this@LiveActivity, R.style.NovaDialog)
                .setTitle(item.name)
                .setMessage(text)
                .setPositiveButton("Fechar", null)
                .show()
        }
    }

    private fun nowSec(): Long = System.currentTimeMillis() / 1000

    private fun nowOf(progs: List<Prog>, t: Long): Prog? = progs.firstOrNull { t >= it.start && t < it.stop }

    private fun hm(sec: Long): String =
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(sec * 1000))

    override fun onResume() {
        super.onResume()
        if (isFinishing) return // sem plano ativo: indo para a tela de planos
        handler.post(ticker)
        if (selected >= 0) schedulePreview(selected)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(ticker)
        stopPreview()
    }

    override fun onDestroy() {
        super.onDestroy()
        catAdapter.cancelPending()
        handler.removeCallbacksAndMessages(null)
        preview.player = null
        player?.release()
        player = null
    }
}

/** Lista de canais (tela Ao vivo e menu do player em tela cheia). */
class ChannelAdapter(
    private val onFocus: (Int) -> Unit,
    private val onClick: (Int) -> Unit,
    private val onNeedEpg: (Item) -> Unit = {}
) : RecyclerView.Adapter<ChannelAdapter.VH>() {

    private var data: List<Item> = emptyList()
    private var selectedPos = -1

    /** Marca o canal em prévia (fica destacado na lista). */
    fun select(p: Int) {
        if (p == selectedPos) return
        val old = selectedPos
        selectedPos = p
        if (old in data.indices) notifyItemChanged(old, PAYLOAD_SEL)
        if (p in data.indices) notifyItemChanged(p, PAYLOAD_SEL)
    }

    /** Programa atual de cada canal; null = canal sem guia. Ausente = ainda não carregado. */
    private val nowProgs = HashMap<String, Prog?>()

    /** Troca a lista inteira de uma vez (sem comparar item a item: rápido com listas enormes). */
    fun set(d: List<Item>) {
        data = d
        selectedPos = -1
        notifyDataSetChanged()
    }

    fun setNow(id: String, now: Prog?) {
        if (nowProgs.containsKey(id) && nowProgs[id] == now) return
        nowProgs[id] = now
        val i = data.indexOfFirst { it.id == id }
        // Só o texto do programa muda: a linha não é recriada (o foco fica onde está).
        if (i >= 0) notifyItemChanged(i, PAYLOAD_NOW)
    }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val num: TextView = v.findViewById(R.id.num)
        val logo: ImageView = v.findViewById(R.id.logo)
        val name: TextView = v.findViewById(R.id.name)
        val now: TextView = v.findViewById(R.id.now)
        val pb: ProgressBar = v.findViewById(R.id.pb)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val h = VH(LayoutInflater.from(parent.context).inflate(R.layout.item_channel, parent, false))
        h.itemView.setOnFocusChangeListener { v, focused ->
            Ui.focusScale(v, focused, 1.02f)
            val p = h.bindingAdapterPosition
            if (focused && p >= 0) onFocus(p)
        }
        h.itemView.setOnClickListener {
            val p = h.bindingAdapterPosition
            if (p >= 0) onClick(p)
        }
        return h
    }

    override fun getItemCount() = data.size

    override fun onBindViewHolder(h: VH, i: Int, payloads: MutableList<Any>) {
        if (payloads.isEmpty()) {
            onBindViewHolder(h, i)
        } else {
            h.itemView.isSelected = i == selectedPos
            bindNow(h, data[i])
        }
    }

    override fun onBindViewHolder(h: VH, i: Int) {
        val item = data[i]
        h.num.text = (i + 1).toString()
        h.itemView.isSelected = i == selectedPos
        h.name.text = item.name
        val logo = item.logo
        if (logo.isNullOrBlank()) {
            h.logo.dispose()
            h.logo.setImageDrawable(null)
        } else {
            h.logo.load(logo) { size(120, 120) }
        }
        bindNow(h, item)
        // Pede a programação atual deste canal (fora do layout, para não conflitar com a tela).
        if (!nowProgs.containsKey(item.id)) h.itemView.post { onNeedEpg(item) }
    }

    private fun bindNow(h: VH, item: Item) {
        val loaded = nowProgs.containsKey(item.id)
        val now = nowProgs[item.id]
        h.now.text = when {
            now != null -> now.title
            loaded -> "Ao vivo"
            else -> " "
        }
        if (now != null && now.stop > now.start) {
            val t = System.currentTimeMillis() / 1000
            h.pb.progress = (((t - now.start) * 1000) / (now.stop - now.start)).toInt().coerceIn(0, 1000)
            h.pb.visibility = View.VISIBLE
        } else {
            h.pb.visibility = View.GONE
        }
    }

    companion object {
        private const val PAYLOAD_NOW = "now"
        private const val PAYLOAD_SEL = "sel"
    }
}

package br.gamaflix

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withPermit

@UnstableApi
class PlayerActivity : TvActivity() {

    private var player: ExoPlayer? = null
    private lateinit var view: PlayerView
    private lateinit var osd: TextView
    private val handler = Handler(Looper.getMainLooper())
    private val hideOsd = Runnable { osd.visibility = View.GONE }

    private var index = 0
    private var triedTs = false
    private var resumeMs = 0L

    // Menu suspenso de canais (Ao vivo, tela cheia), aberto com a seta esquerda.
    private lateinit var menu: View
    /** Celular: botão "Canais" (na TV o menu abre com a seta esquerda). */
    private var btnMenu: View? = null
    private lateinit var rvMenuCats: RecyclerView
    private lateinit var rvMenuChannels: RecyclerView
    private var menuCats: List<Cat> = emptyList()
    private var menuCatIndex = 0
    private var menuChannels: List<Item> = emptyList()
    private val menuCatAdapter = CatAdapter { i, _ -> rvMenuCats.post { showMenuCategory(i) } }
    private val menuChannelAdapter = ChannelAdapter(
        onFocus = { },
        onClick = { p -> pickFromMenu(p) },
        onNeedEpg = { loadMenuEpg(it) }
    )
    private val epgGate = kotlinx.coroutines.sync.Semaphore(3)
    private val epgAsked = HashSet<String>()

    /** Programa atual de cada canal do menu (até 3 consultas ao mesmo tempo). */
    private fun loadMenuEpg(item: Item) {
        if (!epgAsked.add(item.id)) return
        lifecycleScope.launch {
            val progs = try {
                epgGate.withPermit { Store.source?.epg(item) ?: emptyList() }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                emptyList()
            }
            val t = System.currentTimeMillis() / 1000
            menuChannelAdapter.setNow(item.id, progs.firstOrNull { t >= it.start && t < it.stop })
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_player)
        view = findViewById(R.id.player)
        osd = findViewById(R.id.osd)
        menu = findViewById(R.id.menu)
        rvMenuCats = findViewById(R.id.rvMenuCats)
        rvMenuChannels = findViewById(R.id.rvMenuChannels)
        val catLm = TvLinearLayoutManager(this)
        catLm.nav.keyline = Keyline.CENTER
        catLm.nav.escapeTop = false
        rvMenuCats.layoutManager = catLm
        val chLm = TvLinearLayoutManager(this)
        chLm.nav.keyline = Keyline.CENTER
        chLm.nav.escapeTop = false
        chLm.nav.escapeRight = false
        // Seta esquerda na lista de canais volta às categorias do menu.
        chLm.nav.onLeftEdge = { Ui.focusRow(rvMenuCats, menuCatIndex) }
        rvMenuChannels.layoutManager = chLm
        rvMenuCats.adapter = menuCatAdapter
        rvMenuChannels.adapter = menuChannelAdapter
        rvMenuCats.itemAnimator = null
        rvMenuChannels.itemAnimator = null
        index = Store.playIndex
        resumeMs = Resume.pos
        Resume.pos = 0L
        view.useController = !Store.zap || BuildConfig.MOBILE
        if (BuildConfig.MOBILE) {
            btnMenu = findViewById(R.id.btnMenu)
            // Tela cheia limpa: nada aparece até o usuário tocar na tela.
            // O botão "Canais" surge e some junto com os controles do player.
            btnMenu?.visibility = View.GONE
            view.controllerAutoShow = false
            view.setControllerVisibilityListener(object : androidx.media3.ui.PlayerView.ControllerVisibilityListener {
                override fun onVisibilityChanged(visibility: Int) {
                    btnMenu?.visibility =
                        if (visibility == View.VISIBLE && canOpenMenu() && !menuOpen) View.VISIBLE else View.GONE
                }
            })
            btnMenu?.setOnClickListener { view.hideController(); if (menuOpen) hideMenu() else openMenu() }
            // Toque na parte vazia do menu fecha o menu.
            menu.setOnClickListener { hideMenu() }
        }
        if (Store.playList.isEmpty()) finish()
    }

    override fun onStart() {
        super.onStart()
        if (Store.playList.isEmpty()) return

        val load = DefaultLoadControl.Builder()
            .setBufferDurationsMs(15_000, 30_000, 2_000, 4_000)
            .setTargetBufferBytes(20 * 1024 * 1024)
            .setPrioritizeTimeOverSizeThresholds(false)
            .build()
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(Net.UA)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(20_000)
        val renderers = DefaultRenderersFactory(this)
            .setEnableDecoderFallback(true)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF)

        val p = ExoPlayer.Builder(this, renderers)
            .setLoadControl(load)
            .setMediaSourceFactory(DefaultMediaSourceFactory(http))
            .build()
        p.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                val cur = Store.playList.getOrNull(index)?.url
                if (Store.zap && !triedTs && cur != null && cur.contains("/live/") && cur.endsWith(".m3u8")) {
                    triedTs = true
                    start(cur.removeSuffix(".m3u8") + ".ts", 0)
                    return
                }
                showOsd("Não foi possível reproduzir (${error.errorCodeName})")
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state != Player.STATE_ENDED) return
                Store.playList.getOrNull(index)?.let { remember(it, 0L) }
                if (Store.autoNext && index < Store.playList.size - 1) play(index + 1) else finish()
            }
        })
        player = p
        view.player = p
        view.requestFocus()
        play(index, resumeMs)
        resumeMs = 0
    }

    override fun onStop() {
        super.onStop()
        saveProgress()
        player?.release()
        player = null
        view.player = null
    }

    /** Guarda a posição atual para retomar depois (só filmes e séries). */
    private fun saveProgress() {
        val p = player ?: return
        if (p.playbackState == Player.STATE_ENDED) return
        val item = Store.playList.getOrNull(index) ?: return
        if (Store.zap || item.kind == Kind.LIVE) return
        val pos = p.currentPosition
        if (pos < 5_000) return
        resumeMs = pos
        remember(item, pos)
    }

    private fun remember(item: Item, posMs: Long) {
        val url = item.url ?: return
        History.save(this, Hist(item.id, item.kind, item.name, item.logo, url, posMs, System.currentTimeMillis()))
    }

    private fun play(i: Int, startMs: Long = 0) {
        val item = Store.playList.getOrNull(i) ?: return
        index = i
        triedTs = false
        // No celular a tela cheia fica limpa: sem nome do canal/filme por cima do vídeo.
        if (!BuildConfig.MOBILE) showOsd(if (Store.zap) "${i + 1}  ·  ${item.name}" else item.name)
        remember(item, startMs)
        start(item.url ?: return, startMs)
    }

    private fun start(url: String, startMs: Long) {
        val p = player ?: return
        p.setMediaItem(MediaItem.fromUri(url), startMs)
        p.prepare()
        p.playWhenReady = true
    }

    private fun zap(delta: Int) {
        val n = Store.playList.size
        if (n == 0) return
        play(((index + delta) % n + n) % n)
    }

    private fun showOsd(text: String) {
        osd.text = text
        osd.visibility = View.VISIBLE
        handler.removeCallbacks(hideOsd)
        handler.postDelayed(hideOsd, 3500)
    }

    // ---------- Menu suspenso (Ao vivo) ----------

    private val menuOpen get() = menu.visibility == View.VISIBLE

    /** Só existe para canais ao vivo: filmes e séries não têm esse menu. */
    private fun canOpenMenu(): Boolean =
        Store.zap && Store.cache[Kind.LIVE] != null && Store.playList.firstOrNull()?.kind == Kind.LIVE

    private fun openMenu() {
        val c = Store.cache[Kind.LIVE] ?: return
        menuCats = listOf(Cat("*", "Todos")) + c.nonEmptyCats
        // Abre na categoria do canal que está tocando (ou em "Todos").
        val current = Store.playList.getOrNull(index)
        menuCatIndex = menuCats.indexOfFirst { it.id == current?.cat }.takeIf { it >= 0 } ?: 0
        val counts = HashMap(c.counts)
        counts["*"] = c.items.size
        menuCatAdapter.setData(menuCats, menuCatIndex, counts)
        menu.visibility = View.VISIBLE
        btnMenu?.visibility = View.GONE
        showMenuCategory(menuCatIndex)
        rvMenuCats.post { Ui.focusRow(rvMenuCats, menuCatIndex) }
    }

    private fun hideMenu() {
        if (!menuOpen) return
        menu.visibility = View.GONE
        btnMenu?.visibility = View.GONE
        view.requestFocus()
    }

    private fun showMenuCategory(i: Int) {
        val c = Store.cache[Kind.LIVE] ?: return
        val cat = menuCats.getOrNull(i) ?: return
        menuCatIndex = i
        menuCatAdapter.setSelected(i)
        menuChannels = if (cat.id == "*") c.items else c.byCat[cat.id].orEmpty()
        menuChannelAdapter.set(menuChannels)
        // Na categoria do canal atual, posiciona a lista no canal que está tocando.
        val current = Store.playList.getOrNull(index)
        val pos = menuChannels.indexOfFirst { it.id == current?.id }
        if (pos >= 0) rvMenuChannels.scrollToPosition(pos) else rvMenuChannels.scrollToPosition(0)
    }

    private fun pickFromMenu(p: Int) {
        if (p !in menuChannels.indices) return
        // Troca a lista de zapping pela categoria escolhida e toca o canal em tela cheia.
        Store.playList = menuChannels
        hideMenu()
        play(p)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN) return super.dispatchKeyEvent(event)

        if (menuOpen) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_BACK -> { hideMenu(); return true }
                // Seta esquerda na coluna de categorias fecha o menu (volta ao vídeo).
                KeyEvent.KEYCODE_DPAD_LEFT ->
                    if (rvMenuCats.hasFocus()) { hideMenu(); return true }
            }
            // Com o menu aberto, as demais teclas navegam dentro dele (não zapeiam).
            return super.dispatchKeyEvent(event)
        }

        if (Store.zap) {
            // Segurar a seta não troca dezenas de canais seguidos: um canal por toque.
            if (event.repeatCount > 0 && (event.keyCode == KeyEvent.KEYCODE_DPAD_UP || event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN)) {
                return true
            }
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> if (canOpenMenu()) { openMenu(); return true }
                KeyEvent.KEYCODE_DPAD_UP -> { zap(-1); return true }
                KeyEvent.KEYCODE_DPAD_DOWN -> { zap(1); return true }
                KeyEvent.KEYCODE_CHANNEL_UP -> { zap(1); return true }
                KeyEvent.KEYCODE_CHANNEL_DOWN -> { zap(-1); return true }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                    showOsd("${index + 1}  ·  ${Store.playList[index].name}")
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onResume() {
        super.onResume()
        if (BuildConfig.MOBILE) {
            // Celular: vídeo na tela inteira; as barras do sistema aparecem com um deslize.
            val c = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
            c.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            c.systemBarsBehavior =
                androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(hideOsd)
        super.onDestroy()
    }
}

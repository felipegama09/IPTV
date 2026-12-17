package br.gamaflix

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.widget.EditText
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.io.File
import java.io.FileOutputStream

/**
 * Testes de uso com o controle remoto, num emulador de Android TV, com uma lista falsa grande
 * (20 mil filmes, 3 mil séries, 2 mil canais) — sem internet.
 *
 * Simula "segurar a seta" (teclas repetidas a cada 25 ms) e confere, a cada passo,
 * que o foco não sai da lista (o defeito antigo: voltava para o menu superior).
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class NavigationTest {

    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx: Context = inst.targetContext
    private val opened = ArrayList<Activity>()

    @Before
    fun setUp() {
        // Estes testes usam o controle remoto: só na versão TV.
        org.junit.Assume.assumeFalse(BuildConfig.MOBILE)
        Prefs.clear(ctx)
        History.clear(ctx)
        File(ctx.filesDir, App.CRASH_FILE).delete()
        Store.reset()
        Store.source = FakeSource(ctx)
        // Navegação testada com acesso liberado; o bloqueio é testado em h1.
        Billing.testOverride = true
    }

    @After
    fun tearDown() {
        if (BuildConfig.MOBILE) return
        inst.runOnMainSync { opened.forEach { it.finish() } }
        opened.clear()
        inst.waitForIdleSync()
        Thread.sleep(300)
    }

    // ------------------------------------------------------------------ testes

    @Test
    fun a1_login_jaVemComLinkM3u() {
        val a = launch(LoginActivity::class.java)
        var text = ""
        inst.runOnMainSync { text = a.findViewById<EditText>(R.id.etServer).text.toString() }
        assertEquals(BuildConfig.DEFAULT_M3U, text)
        Thread.sleep(700) // fim da animação de abertura antes da captura
        // O link get.php é reconhecido: usa a API Xtream do mesmo servidor (bem mais rápida).
        val x = AutoSource.parse("http://vinagre.one/get.php?username=46948969&password=195913&type=m3u_plus&output=ts")
        assertEquals(Triple("http://vinagre.one", "46948969", "195913"), x)
        assertEquals(null, AutoSource.parse("http://exemplo.com/lista.m3u"))
        shot("01_login")
    }

    @Test
    fun b1_inicio_segurarSetasNaoPulaParaOMenu() {
        val a = launch(HomeActivity::class.java)
        val rows = a.findViewById<RecyclerView>(R.id.rvRows)
        waitUntil(30_000) { (rows.adapter?.itemCount ?: 0) >= 5 }
        waitFocus(a, R.id.rvRows)
        Thread.sleep(800) // imagens e destaque
        shot("02_inicio")
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        Thread.sleep(900)
        assertFocusIn(a, R.id.rvRows, "faixa Top 10")
        shot("02b_inicio_top10")
        press(KeyEvent.KEYCODE_DPAD_UP)

        // segura para a direita numa faixa
        hold(KeyEvent.KEYCODE_DPAD_RIGHT, 80) { assertFocusIn(a, R.id.rvRows, "direita na faixa") }
        // segura para baixo até a última faixa
        hold(KeyEvent.KEYCODE_DPAD_DOWN, 160) { assertFocusIn(a, R.id.rvRows, "descendo as faixas") }
        Thread.sleep(500)
        assertTrue("deveria estar na última faixa", focusedRow(a, rows) == rows.adapter!!.itemCount - 1)
        shot("03_inicio_ultima_faixa")
        // mais para baixo: continua na última faixa
        hold(KeyEvent.KEYCODE_DPAD_DOWN, 40) { assertFocusIn(a, R.id.rvRows, "abaixo da última faixa") }
        // segura para cima: sobe até a primeira faixa e só então pode ir ao menu
        hold(KeyEvent.KEYCODE_DPAD_UP, 200)
        assertTrue("deveria chegar ao menu superior", focusedIdIn(a, TOP))
    }

    @Test
    fun c1_filmes_gradeTravaNoFimEVoltaParaCategoriaAtual() {
        val a = launch(MainActivity::class.java) { putExtra("kind", Kind.MOVIE.name) }
        val grid = a.findViewById<RecyclerView>(R.id.rvItems)
        waitUntil(30_000) { (grid.adapter?.itemCount ?: 0) > 0 }
        Thread.sleep(800)
        // categorias → grade
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        waitFocus(a, R.id.rvItems)
        Thread.sleep(600)
        shot("04_filmes")

        // segura para baixo até o fim (300 lançamentos ≈ 60 linhas) e além
        hold(KeyEvent.KEYCODE_DPAD_DOWN, 500) { assertFocusIn(a, R.id.rvItems, "descendo a grade") }
        Thread.sleep(400)
        val n = grid.adapter!!.itemCount
        var pos = -1
        var span = 1
        inst.runOnMainSync {
            span = (grid.layoutManager as TvGridLayoutManager).spanCount
            pos = grid.findContainingItemView(a.currentFocus!!)?.let { grid.getChildAdapterPosition(it) } ?: -1
        }
        assertTrue("deveria estar na última linha (pos=$pos de $n)", pos >= n - span)
        shot("05_filmes_fim_da_grade")

        // seta esquerda até sair da grade: deve cair na categoria ATUAL (Lançamentos), não na alinhada
        hold(KeyEvent.KEYCODE_DPAD_LEFT, 30)
        Thread.sleep(400)
        assertTrue("foco deveria estar nas categorias", focusedIn(a, R.id.rvCats))
        var selected = false
        inst.runOnMainSync { selected = a.currentFocus?.isSelected == true }
        assertTrue("deveria voltar para a categoria selecionada", selected)
    }

    @Test
    fun c2_filmes_trocarCategoriasNaoTrava() {
        val a = launch(MainActivity::class.java) { putExtra("kind", Kind.MOVIE.name) }
        val grid = a.findViewById<RecyclerView>(R.id.rvItems)
        waitUntil(30_000) { (grid.adapter?.itemCount ?: 0) > 0 }
        waitFocus(a, R.id.rvCats)

        // segura para baixo pelas categorias; cada tecla deve ser atendida rápido
        var worst = 0L
        hold(KeyEvent.KEYCODE_DPAD_DOWN, 120, onTiming = { worst = maxOf(worst, it) }) {
            assertFocusIn(a, R.id.rvCats, "descendo categorias")
        }
        Thread.sleep(900)
        // sobe até "Todos" (20 mil filmes) e espera a grade trocar
        hold(KeyEvent.KEYCODE_DPAD_UP, 30, onTiming = { worst = maxOf(worst, it) }) {
            assertFocusIn(a, R.id.rvCats, "subindo categorias")
        }
        val cats = a.findViewById<RecyclerView>(R.id.rvCats)
        val t0 = SystemClock.uptimeMillis()
        inst.runOnMainSync { Ui.focusRow(cats, 0) } // "Todos"
        waitUntil(10_000) { (grid.adapter?.itemCount ?: 0) == FakeSource.MOVIES }
        val took = SystemClock.uptimeMillis() - t0
        // a tela continua respondendo
        val r0 = SystemClock.uptimeMillis()
        inst.runOnMainSync { }
        val resp = SystemClock.uptimeMillis() - r0
        assertTrue("tecla demorou ${worst}ms", worst < 1500)
        assertTrue("trocar para Todos demorou ${took}ms", took < 4000)
        assertTrue("tela travada (${resp}ms)", resp < 1000)
        shot("06_filmes_todos")
    }

    @Test
    fun d1_series_episodios() {
        val a = launch(MainActivity::class.java) { putExtra("kind", Kind.SERIES.name) }
        val grid = a.findViewById<RecyclerView>(R.id.rvItems)
        waitUntil(30_000) { (grid.adapter?.itemCount ?: 0) > 0 }
        Thread.sleep(800)
        shot("07_series")
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        waitFocus(a, R.id.rvItems)
        val d = pressAndWait(KeyEvent.KEYCODE_DPAD_CENTER, DetailActivity::class.java)
        Thread.sleep(1200)
        shot("08_detalhe_serie")
        press(KeyEvent.KEYCODE_DPAD_CENTER) // ▶ Episódios
        val eps = d.findViewById<RecyclerView>(R.id.rvEps)
        waitUntil { (eps.adapter?.itemCount ?: 0) == 12 }
        waitFocus(d, R.id.rvEps)
        hold(KeyEvent.KEYCODE_DPAD_DOWN, 60) { assertFocusIn(d, R.id.rvEps, "descendo episódios") }
        Thread.sleep(400)
        shot("09_episodios")
        press(KeyEvent.KEYCODE_BACK)
        Thread.sleep(400)
        var epsVisible = true
        inst.runOnMainSync { epsVisible = d.findViewById<View>(R.id.epColumn).visibility == View.VISIBLE }
        assertTrue("voltar deveria fechar os episódios", !epsVisible)
    }

    @Test
    fun e1_aoVivo_listaECategoria() {
        val a = launch(LiveActivity::class.java)
        val ch = a.findViewById<RecyclerView>(R.id.rvChannels)
        waitUntil(30_000) { (ch.adapter?.itemCount ?: 0) > 0 }
        waitFocus(a, R.id.rvChannels)
        Thread.sleep(1200)
        shot("10_ao_vivo")

        hold(KeyEvent.KEYCODE_DPAD_DOWN, 150) { assertFocusIn(a, R.id.rvChannels, "descendo canais") }
        // esquerda: volta para a categoria atual ("Todos")
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        Thread.sleep(400)
        assertTrue("foco deveria ir para as categorias", focusedIn(a, R.id.rvCats))
        var selected = false
        inst.runOnMainSync { selected = a.currentFocus?.isSelected == true }
        assertTrue("deveria voltar para a categoria selecionada", selected)

        // percorre categorias segurando a seta e para numa
        hold(KeyEvent.KEYCODE_DPAD_DOWN, 40) { assertFocusIn(a, R.id.rvCats, "descendo categorias") }
        hold(KeyEvent.KEYCODE_DPAD_DOWN, 200) { assertFocusIn(a, R.id.rvCats, "fim das categorias") }
        Thread.sleep(900)
        waitUntil { (ch.adapter?.itemCount ?: 0) == FakeSource.LIVE / FakeSource.CATS }
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        Thread.sleep(800)
        assertTrue("direita deveria ir aos canais", focusedIn(a, R.id.rvChannels))
        shot("11_ao_vivo_categoria")
    }

    @Test
    fun f1_player_menuSuspenso() {
        val live = runBlockingLoad(Kind.LIVE)
        Store.playList = live.items.take(400)
        Store.playIndex = 3
        Store.zap = true
        Store.autoNext = false
        val a = launch(PlayerActivity::class.java)
        Thread.sleep(1500)
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        waitUntil { a.findViewById<View>(R.id.menu).visibility == View.VISIBLE }
        waitFocus(a, R.id.rvMenuCats)
        Thread.sleep(800)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        waitFocus(a, R.id.rvMenuChannels)
        hold(KeyEvent.KEYCODE_DPAD_DOWN, 300) { assertFocusIn(a, R.id.rvMenuChannels, "descendo canais do menu") }
        Thread.sleep(500)
        shot("12_player_menu")
        press(KeyEvent.KEYCODE_BACK)
        waitUntil { a.findViewById<View>(R.id.menu).visibility != View.VISIBLE }
    }

    @Test
    fun g1_pesquisa() {
        val a = launch(SearchActivity::class.java)
        waitUntil { a.currentFocus is EditText }
        inst.sendStringSync("12")
        val rv = a.findViewById<RecyclerView>(R.id.rvResults)
        waitUntil(15_000) { (rv.adapter?.itemCount ?: 0) >= 3 }
        Thread.sleep(800)
        shot("13_pesquisa")
    }

    @Test
    fun h1_pagamento_semPlanoAbreTelaDePlanos() {
        if (!BuildConfig.REQUIRE_PURCHASE) return
        Billing.testOverride = false
        val m = inst.addMonitor(PaywallActivity::class.java.name, null, false)
        val i = Intent(ctx, HomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(i)
        val p = m.waitForActivityWithTimeout(10_000) ?: error("a tela de planos não abriu")
        inst.removeMonitor(m)
        opened.add(p)
        inst.waitForIdleSync()
        waitFocus(p, R.id.planAnnual)
        // sem Google Play no emulador: a tela avisa (e não trava esperando)
        waitUntil(20_000) {
            val t = p.findViewById<android.widget.TextView>(R.id.tvStatus).text.toString()
            t.contains("Google Play") && !t.startsWith("Conectando")
        }
        Thread.sleep(500)
        shot("14_planos")
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        waitFocus(p, R.id.planLifetime)
        Thread.sleep(400)
        shot("15_planos_vitalicio")
        // sem plano, nada do app abre por baixo
        var home = false
        inst.runOnMainSync { home = opened.any { it is HomeActivity && !it.isFinishing } }
        assertTrue("o Início não deveria ficar aberto sem plano", !home)
        Billing.testOverride = true
    }

    @Test
    fun z9_semCrash() {
        assertTrue("o app registrou um erro", !File(ctx.filesDir, App.CRASH_FILE).exists())
    }

    // ------------------------------------------------------------------ apoio

    private fun runBlockingLoad(k: Kind): Catalog =
        kotlinx.coroutines.runBlocking { Store.source!!.load(k).also { Store.cache[k] = it } }

    private fun <T : Activity> launch(cls: Class<T>, extra: Intent.() -> Unit = {}): T {
        val i = Intent(ctx, cls).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        i.extra()
        @Suppress("UNCHECKED_CAST")
        val a = inst.startActivitySync(i) as T
        opened.add(a)
        inst.waitForIdleSync()
        return a
    }

    /** Aperta a tecla e espera a tela `cls` abrir (o monitor é criado antes da tecla). */
    private fun <T : Activity> pressAndWait(code: Int, cls: Class<T>): T {
        val m = inst.addMonitor(cls.name, null, false)
        press(code)
        @Suppress("UNCHECKED_CAST")
        val a = (m.waitForActivityWithTimeout(10_000) ?: error("não abriu ${cls.simpleName}")) as T
        inst.removeMonitor(m)
        opened.add(a)
        inst.waitForIdleSync()
        return a
    }

    private fun press(code: Int) {
        val t = SystemClock.uptimeMillis()
        inst.sendKeySync(KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0))
        inst.sendKeySync(KeyEvent(t, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, code, 0))
        inst.waitForIdleSync()
    }

    /** Segura a tecla: `repeats` repetições a cada `stepMs` (como o controle faz). */
    private fun hold(
        code: Int, repeats: Int, stepMs: Long = 25,
        onTiming: ((Long) -> Unit)? = null, check: (() -> Unit)? = null
    ) {
        val down = SystemClock.uptimeMillis()
        inst.sendKeySync(KeyEvent(down, down, KeyEvent.ACTION_DOWN, code, 0))
        for (r in 1..repeats) {
            Thread.sleep(stepMs)
            val t0 = SystemClock.uptimeMillis()
            inst.sendKeySync(KeyEvent(down, t0, KeyEvent.ACTION_DOWN, code, r))
            onTiming?.invoke(SystemClock.uptimeMillis() - t0)
            if (check != null && r % 5 == 0) check()
        }
        inst.sendKeySync(KeyEvent(down, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, code, 0))
        inst.waitForIdleSync()
        check?.invoke()
    }

    private fun focusedIn(a: Activity, id: Int): Boolean {
        var ok = false
        inst.runOnMainSync {
            val target = a.findViewById<View>(id)
            var v: View? = a.currentFocus
            while (v != null) {
                if (v === target) {
                    ok = true
                    break
                }
                v = v.parent as? View
            }
        }
        return ok
    }

    private fun focusedIdIn(a: Activity, ids: Set<Int>): Boolean {
        var ok = false
        inst.runOnMainSync { ok = a.currentFocus?.id?.let { ids.contains(it) } == true }
        return ok
    }

    private fun focusedRow(a: Activity, rows: RecyclerView): Int {
        var p = -1
        inst.runOnMainSync {
            val f = a.currentFocus ?: return@runOnMainSync
            p = rows.findContainingItemView(f)?.let { rows.getChildAdapterPosition(it) } ?: -1
        }
        return p
    }

    private fun assertFocusIn(a: Activity, id: Int, what: String) {
        if (!focusedIn(a, id)) {
            var desc = "nenhum"
            inst.runOnMainSync {
                val f = a.currentFocus
                desc = if (f == null) "nenhum" else try {
                    a.resources.getResourceEntryName(f.id)
                } catch (e: Exception) {
                    f.javaClass.simpleName
                }
            }
            shot("ERRO_" + what.replace(' ', '_'))
            throw AssertionError("O foco saiu da lista ($what): foco em $desc")
        }
    }

    /** Espera o foco entrar na lista `id`. */
    private fun waitFocus(a: Activity, id: Int, timeoutMs: Long = 8_000) {
        val end = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < end) {
            if (focusedIn(a, id)) return
            Thread.sleep(100)
        }
        assertFocusIn(a, id, "esperando foco")
    }

    /** Espera a condição (avaliada na thread da tela) ficar verdadeira. */
    private fun waitUntil(timeoutMs: Long = 8_000, cond: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < end) {
            var ok = false
            inst.runOnMainSync { ok = try { cond() } catch (e: Exception) { false } }
            if (ok) return
            Thread.sleep(100)
        }
        shot("ERRO_tempo_esgotado_" + SystemClock.uptimeMillis())
        throw AssertionError("Tempo esgotado esperando a tela")
    }

    /** Captura da tela, salva para o relatório do teste. */
    private fun shot(name: String) {
        inst.waitForIdleSync()
        val bmp = inst.uiAutomation.takeScreenshot() ?: return
        val dir = File(ctx.filesDir, "shots").apply { mkdirs() }
        FileOutputStream(File(dir, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    companion object {
        private val TOP = setOf(
            R.id.navSearch, R.id.navHome, R.id.navLive, R.id.navMovies, R.id.navSeries, R.id.navSettings
        )
    }
}

/** Lista falsa, grande, gerada no aparelho (sem internet). Capas são imagens geradas. */
class FakeSource(private val ctx: Context) : Source {

    companion object {
        const val MOVIES = 20_000
        const val SERIES = 3_000
        const val LIVE = 2_000
        const val CATS = 40
        private val COLORS = intArrayOf(
            0xFF8E1220.toInt(), 0xFF243B6E.toInt(), 0xFF1E5A50.toInt(), 0xFF6E3C1E.toInt(),
            0xFF4E1E6E.toInt(), 0xFF3C3C46.toInt(), 0xFF145078.toInt(), 0xFF826414.toInt()
        )
    }

    private val posters: List<String> by lazy { (0 until 24).map { poster(it) } }
    private val logos: List<String> by lazy { (0 until 12).map { logo(it) } }

    override suspend fun load(kind: Kind): Catalog {
        val n = when (kind) {
            Kind.MOVIE -> MOVIES
            Kind.SERIES -> SERIES
            Kind.LIVE -> LIVE
        }
        val label = when (kind) {
            Kind.MOVIE -> "Filmes"
            Kind.SERIES -> "Séries"
            Kind.LIVE -> "Canais"
        }
        val cats = (0 until CATS).map { Cat("c$it", "$label | Categoria ${it + 1}") }
        val items = (0 until n).map { i ->
            val logo = if (kind == Kind.LIVE) logos[i % logos.size] else posters[i % posters.size]
            val name = when (kind) {
                Kind.LIVE -> "Canal ${i + 1} HD"
                Kind.MOVIE -> "Título ${i + 1}"
                Kind.SERIES -> "Série ${i + 1}"
            }
            Item(
                "${kind.name}$i", name, logo, "c${i % CATS}", "http://127.0.0.1:9/$i.ts", kind,
                if (kind == Kind.SERIES) "s$i" else null, added = i.toLong()
            )
        }
        return Catalog(cats, items)
    }

    override suspend fun episodes(item: Item): List<Ep> =
        (1..12).map { Ep("${item.name} S01E%02d".format(it), "http://127.0.0.1:9/e$it.ts") }

    override suspend fun epg(item: Item): List<Prog> {
        val t = System.currentTimeMillis() / 1000
        return listOf(
            Prog("Jornal da Tarde", "Notícias do dia, entrevistas e previsão do tempo.", t - 1500, t + 2100),
            Prog("Filme: Noite em Lisboa", "Um detetive aposentado volta à ativa.", t + 2100, t + 9300)
        )
    }

    override suspend fun info(item: Item): MediaInfo = MediaInfo(
        plot = "Uma história de suspense sobre escolhas e consequências, gravada em Lisboa e no Rio de Janeiro. " +
            "Quando um segredo antigo vem à tona, a família precisa decidir em quem confiar.",
        cast = "Ana Souza, Bruno Lima, Carla Dias",
        director = "Marcos Prado",
        genre = "Drama, Suspense",
        year = "2025",
        rating = "8.1",
        duration = "1h 52min"
    )

    private fun poster(i: Int): String {
        val f = File(ctx.cacheDir, "fake_p$i.png")
        if (!f.exists()) {
            val w = 240
            val h = 360
            val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(b)
            val base = COLORS[i % COLORS.size]
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), lighten(base), Color.BLACK, Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
            p.shader = null
            p.color = lighten(lighten(base))
            c.drawCircle(60f + (i * 37 % 120), 110f + (i * 23 % 80), 70f, p)
            p.color = Color.WHITE
            p.textSize = 30f
            p.isFakeBoldText = true
            p.textAlign = Paint.Align.CENTER
            c.drawText("TÍTULO", w / 2f, h - 70f, p)
            c.drawText("${i + 1}", w / 2f, h - 34f, p)
            FileOutputStream(f).use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        return "file://" + f.absolutePath
    }

    private fun logo(i: Int): String {
        val f = File(ctx.cacheDir, "fake_l$i.png")
        if (!f.exists()) {
            val b = Bitmap.createBitmap(200, 120, Bitmap.Config.ARGB_8888)
            val c = Canvas(b)
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.color = COLORS[i % COLORS.size]
            c.drawRoundRect(10f, 10f, 190f, 110f, 18f, 18f, p)
            p.color = Color.WHITE
            p.textSize = 44f
            p.isFakeBoldText = true
            p.textAlign = Paint.Align.CENTER
            c.drawText("TV${i + 1}", 100f, 76f, p)
            FileOutputStream(f).use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        return "file://" + f.absolutePath
    }

    private fun lighten(c: Int): Int {
        val r = minOf(255, (Color.red(c) * 1.5f).toInt())
        val g = minOf(255, (Color.green(c) * 1.5f).toInt())
        val bl = minOf(255, (Color.blue(c) * 1.5f).toInt())
        return Color.rgb(r, g, bl)
    }
}

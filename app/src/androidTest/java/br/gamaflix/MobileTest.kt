package br.gamaflix

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.io.File
import java.io.FileOutputStream

/**
 * Versão celular: usa toques de verdade na tela (não o controle remoto),
 * com a mesma lista falsa grande dos testes de TV.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class MobileTest {

    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx: Context = inst.targetContext
    private val opened = ArrayList<Activity>()

    @Before
    fun setUp() {
        assumeTrue(BuildConfig.MOBILE)
        // Celular em pé: evita que a primeira tela seja recriada por uma rotação do emulador.
        inst.uiAutomation.setRotation(android.app.UiAutomation.ROTATION_FREEZE_0)
        Prefs.clear(ctx)
        History.clear(ctx)
        File(ctx.filesDir, App.CRASH_FILE).delete()
        Store.reset()
        Store.source = FakeSource(ctx)
        Billing.testOverride = true
    }

    @After
    fun tearDown() {
        if (!BuildConfig.MOBILE) return
        inst.runOnMainSync { opened.forEach { it.finish() } }
        opened.clear()
        inst.waitForIdleSync()
        Thread.sleep(300)
    }

    @Test
    fun a1_login() {
        launch(LoginActivity::class.java)
        Thread.sleep(700)
        val a = current()
        var shown = false
        inst.runOnMainSync { shown = a.findViewById<EditText>(R.id.etServer)?.isShown == true }
        assertTrue("o campo do servidor deveria aparecer", shown)
        shot("m01_login")
    }

    @Test
    fun b1_inicio_e_menuInferior() {
        val a = launch(HomeActivity::class.java)
        val rows = a.findViewById<RecyclerView>(R.id.rvRows)
        waitUntil(30_000) { (rows.adapter?.itemCount ?: 0) >= 5 }
        Thread.sleep(1200)
        shot("m02_inicio")
        // rolar as faixas com o dedo
        swipeUp(rows)
        Thread.sleep(600)
        shot("m03_inicio_rolado")
        // menu inferior: Filmes
        val main = tapAndWait(a.findViewById(R.id.navMovies), MainActivity::class.java)
        val grid = main.findViewById<RecyclerView>(R.id.rvItems)
        waitUntil(30_000) { (grid.adapter?.itemCount ?: 0) > 0 }
        Thread.sleep(1000)
        shot("m04_filmes")
    }

    @Test
    fun c1_filmes_chipTrocaCategoria() {
        val a = launch(MainActivity::class.java) { putExtra("kind", Kind.MOVIE.name) }
        val grid = a.findViewById<RecyclerView>(R.id.rvItems)
        val cats = a.findViewById<RecyclerView>(R.id.rvCats)
        waitUntil(30_000) { (grid.adapter?.itemCount ?: 0) > 0 }
        Thread.sleep(600)
        var span = 0
        inst.runOnMainSync { span = (grid.layoutManager as TvGridLayoutManager).spanCount }
        assertTrue("celular deveria ter ao menos 3 colunas", span >= 3)
        // toca no chip "Todos" (posição 0)
        var chip: View? = null
        inst.runOnMainSync { chip = cats.findViewHolderForAdapterPosition(0)?.itemView }
        tap(chip!!)
        waitUntil(10_000) { grid.adapter?.itemCount == FakeSource.MOVIES }
        // toca no 3º chip (Categoria 1)
        inst.runOnMainSync { chip = cats.findViewHolderForAdapterPosition(2)?.itemView }
        tap(chip!!)
        waitUntil(10_000) { grid.adapter?.itemCount == FakeSource.MOVIES / FakeSource.CATS }
        Thread.sleep(800)
        shot("m05_filmes_categoria")
        // rolar a grade
        swipeUp(grid)
        Thread.sleep(500)
        assertTrue(a.findViewById<TextView>(R.id.tvCatTitle).text.contains("Categoria 1"))
    }

    @Test
    fun d1_aoVivo_toqueMostraPreviaESegundoToqueAbreTelaCheia() {
        val a = launch(LiveActivity::class.java)
        val ch = a.findViewById<RecyclerView>(R.id.rvChannels)
        waitUntil(30_000) { (ch.adapter?.itemCount ?: 0) > 0 }
        Thread.sleep(800)
        var row: View? = null
        inst.runOnMainSync { row = ch.findViewHolderForAdapterPosition(2)?.itemView }
        tap(row!!)
        Thread.sleep(700)
        var sel = false
        inst.runOnMainSync { sel = ch.findViewHolderForAdapterPosition(2)?.itemView?.isSelected == true }
        assertTrue("o canal tocado deveria ficar em destaque (prévia)", sel)
        shot("m06_ao_vivo")
        // segundo toque no mesmo canal: tela cheia
        inst.runOnMainSync { row = ch.findViewHolderForAdapterPosition(2)?.itemView }
        val p = tapAndWait(row!!, PlayerActivity::class.java)
        Thread.sleep(1500)
        val btn = p.findViewById<View>(R.id.btnMenu)
        // tela cheia limpa: nenhum botão até tocar na tela
        assertTrue("tela cheia deveria estar limpa", btn.visibility != View.VISIBLE)
        shot("m07a_tela_cheia_limpa")
        tap(p.findViewById(R.id.player))
        waitUntil { btn.visibility == View.VISIBLE }
        Thread.sleep(500)
        shot("m07b_toque_controles")
        tap(btn)
        waitUntil { p.findViewById<View>(R.id.menu).visibility == View.VISIBLE }
        Thread.sleep(800)
        shot("m07_player_menu")
        // toque num canal do menu troca o canal e fecha o menu
        val list = p.findViewById<RecyclerView>(R.id.rvMenuChannels)
        inst.runOnMainSync { row = list.findViewHolderForAdapterPosition(1)?.itemView }
        tap(row!!)
        waitUntil { p.findViewById<View>(R.id.menu).visibility != View.VISIBLE }
    }

    @Test
    fun e1_serie_episodios() {
        val series = kotlinx.coroutines.runBlocking { Store.source!!.load(Kind.SERIES).also { Store.cache[Kind.SERIES] = it } }
        Pick.item = series.items[5]
        val d = launch(DetailActivity::class.java)
        Thread.sleep(1500)
        shot("m08_detalhe")
        tap(d.findViewById(R.id.btnPlay))
        val eps = d.findViewById<RecyclerView>(R.id.rvEps)
        waitUntil { (eps.adapter?.itemCount ?: 0) == 12 }
        Thread.sleep(600)
        assertEquals(View.VISIBLE, d.findViewById<View>(R.id.ivPoster).visibility)
        shot("m09_episodios")
    }

    @Test
    fun f1_busca() {
        val a = launch(SearchActivity::class.java)
        waitUntil { a.currentFocus is EditText }
        inst.sendStringSync("12")
        val rv = a.findViewById<RecyclerView>(R.id.rvResults)
        waitUntil(15_000) { (rv.adapter?.itemCount ?: 0) >= 3 }
        Thread.sleep(800)
        shot("m10_busca")
    }

    @Test
    fun g1_planos() {
        if (!BuildConfig.REQUIRE_PURCHASE) return
        Billing.testOverride = false
        val m = inst.addMonitor(PaywallActivity::class.java.name, null, false)
        ctx.startActivity(Intent(ctx, HomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val p = m.waitForActivityWithTimeout(10_000) ?: error("a tela de planos não abriu")
        inst.removeMonitor(m)
        opened.add(p)
        waitUntil(20_000) {
            val t = p.findViewById<TextView>(R.id.tvStatus).text.toString()
            t.contains("Google Play") && !t.startsWith("Conectando")
        }
        Thread.sleep(500)
        shot("m11_planos")
        Billing.testOverride = true
    }

    @Test
    fun z9_semCrash() {
        assertTrue("o app registrou um erro", !File(ctx.filesDir, App.CRASH_FILE).exists())
    }

    // ------------------------------------------------------------------ apoio

    private fun <T : Activity> launch(cls: Class<T>, extra: Intent.() -> Unit = {}): T {
        val i = Intent(ctx, cls).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        i.extra()
        @Suppress("UNCHECKED_CAST")
        val a = inst.startActivitySync(i) as T
        opened.add(a)
        inst.waitForIdleSync()
        return a
    }

    /** A tela que está ativa agora (a mesma, ou a recriada depois de uma rotação). */
    private fun current(): Activity {
        var a: Activity? = null
        inst.runOnMainSync {
            a = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).firstOrNull()
        }
        return a ?: error("nenhuma tela ativa")
    }

    /** Toque de verdade no centro da view. */
    private fun tap(v: View) {
        val loc = IntArray(2)
        inst.runOnMainSync { v.getLocationOnScreen(loc) }
        val x = loc[0] + v.width / 2f
        val y = loc[1] + v.height / 2f
        val t = SystemClock.uptimeMillis()
        inst.sendPointerSync(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0))
        inst.sendPointerSync(MotionEvent.obtain(t, SystemClock.uptimeMillis() + 40, MotionEvent.ACTION_UP, x, y, 0))
        inst.waitForIdleSync()
    }

    private fun <T : Activity> tapAndWait(v: View, cls: Class<T>): T {
        val m = inst.addMonitor(cls.name, null, false)
        tap(v)
        @Suppress("UNCHECKED_CAST")
        val a = (m.waitForActivityWithTimeout(10_000) ?: error("não abriu ${cls.simpleName}")) as T
        inst.removeMonitor(m)
        opened.add(a)
        inst.waitForIdleSync()
        return a
    }

    /** Arrasta o dedo de baixo para cima sobre a view (rolar a lista). */
    private fun swipeUp(v: View) {
        val loc = IntArray(2)
        inst.runOnMainSync { v.getLocationOnScreen(loc) }
        val x = loc[0] + v.width / 2f
        val y0 = loc[1] + v.height * 0.8f
        val y1 = loc[1] + v.height * 0.2f
        val t = SystemClock.uptimeMillis()
        inst.sendPointerSync(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y0, 0))
        for (k in 1..10) {
            val y = y0 + (y1 - y0) * k / 10f
            inst.sendPointerSync(MotionEvent.obtain(t, t + k * 16L, MotionEvent.ACTION_MOVE, x, y, 0))
        }
        inst.sendPointerSync(MotionEvent.obtain(t, t + 180, MotionEvent.ACTION_UP, x, y1, 0))
        inst.waitForIdleSync()
    }

    private fun waitUntil(timeoutMs: Long = 8_000, cond: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < end) {
            var ok = false
            inst.runOnMainSync { ok = try { cond() } catch (e: Exception) { false } }
            if (ok) return
            Thread.sleep(100)
        }
        shot("ERRO_m_tempo_" + SystemClock.uptimeMillis())
        throw AssertionError("Tempo esgotado esperando a tela")
    }

    private fun shot(name: String) {
        inst.waitForIdleSync()
        val bmp = inst.uiAutomation.takeScreenshot() ?: return
        val dir = File(ctx.filesDir, "shots").apply { mkdirs() }
        FileOutputStream(File(dir, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}

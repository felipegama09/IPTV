package br.gamaflix

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Filmes e Séries: categorias à esquerda (com "Lançamentos") e grade de capas. */
class MainActivity : TvActivity() {

    companion object {
        /** Categoria virtual: os itens adicionados mais recentemente. */
        const val RECENT = "__recent__"
        private const val ALL = "*"
    }

    private lateinit var rvCats: RecyclerView
    private lateinit var rvItems: RecyclerView
    private lateinit var tvEmpty: TextView
    private lateinit var tvSection: TextView
    private lateinit var tvSectionCount: TextView
    private lateinit var tvCatTitle: TextView
    private lateinit var tvCatCount: TextView
    private lateinit var progress: View
    private lateinit var grid: TvGridLayoutManager
    private val itemAdapter = ItemAdapter(onClick = { list, pos -> onItem(list, pos) })
    private val catAdapter = CatAdapter { index, byClick -> rvCats.post { onCat(index, byClick) } }

    private var kind = Kind.MOVIE
    private var catalog: Catalog? = null
    private var cats: List<Cat> = emptyList()
    private var catIndex = 0
    private var job: Job? = null
    private var listJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Store.source == null) Store.source = Prefs.buildSource(this)
        if (Store.source == null) {
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
            return
        }
        setContentView(R.layout.activity_main)

        rvCats = findViewById(R.id.rvCats)
        rvItems = findViewById(R.id.rvItems)
        tvEmpty = findViewById(R.id.tvEmpty)
        tvSection = findViewById(R.id.tvSection)
        tvSectionCount = findViewById(R.id.tvSectionCount)
        tvCatTitle = findViewById(R.id.tvCatTitle)
        tvCatCount = findViewById(R.id.tvCatCount)
        progress = findViewById(R.id.progress)

        grid = TvGridLayoutManager(this, 5)
        grid.nav.keyline = Keyline.CENTER
        // Seta esquerda na primeira coluna: volta para a categoria atual (não a alinhada).
        grid.nav.onLeftEdge = { Ui.focusRow(rvCats, catIndex) }
        rvItems.layoutManager = grid
        rvItems.adapter = itemAdapter
        rvItems.itemAnimator = null
        rvItems.setItemViewCacheSize(10)
        rvItems.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            if (right - left != oldRight - oldLeft) rvItems.post { applyGrid() }
        }

        // TV: coluna de categorias. Celular: faixa horizontal de chips.
        val catLm = TvLinearLayoutManager(this, if (BuildConfig.MOBILE) RecyclerView.HORIZONTAL else RecyclerView.VERTICAL)
        catLm.nav.keyline = Keyline.CENTER
        rvCats.layoutManager = catLm
        rvCats.adapter = catAdapter
        rvCats.itemAnimator = null

        val start = intent.getStringExtra("kind")?.let { Kind.valueOf(it) } ?: Kind.MOVIE
        Ui.bindTopBar(this, if (start == Kind.SERIES) R.id.navSeries else R.id.navMovies)
        select(start)
    }

    /** Colunas conforme a largura (TV: no mínimo 5; celular: no mínimo 3). */
    private fun applyGrid() {
        val w = rvItems.width - rvItems.paddingLeft - rvItems.paddingRight
        if (w <= 0) return
        val d = resources.displayMetrics.density
        val cols = if (BuildConfig.MOBILE) maxOf(3, (w / (112 * d)).toInt()) else maxOf(5, (w / (128 * d)).toInt())
        if (grid.spanCount != cols) grid.spanCount = cols
        itemAdapter.setCell(w / cols, d)
    }

    private fun select(k: Kind) {
        kind = k
        tvSection.text = if (k == Kind.SERIES) "Séries" else "Filmes"
        job?.cancel()
        progress.visibility = View.VISIBLE
        tvEmpty.visibility = View.GONE

        job = lifecycleScope.launch {
            try {
                val c = Store.cache[k] ?: Store.source!!.load(k).also { Store.cache[k] = it }
                val counts = withContext(Dispatchers.Default) { c.counts.also { c.nonEmptyCats } }
                catalog = c
                val recentName = if (k == Kind.SERIES) "Séries novas" else "Lançamentos"
                cats = listOf(Cat(ALL, "Todos"), Cat(RECENT, recentName)) + c.nonEmptyCats
                val shown = HashMap(counts)
                shown[ALL] = c.items.size
                catIndex = 1
                catAdapter.setData(cats, catIndex, shown)
                tvSectionCount.text = "${c.items.size} títulos  •  ${c.nonEmptyCats.size} categorias"
                showCategory()
                rvCats.post { Ui.focusRow(rvCats, catIndex) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                showEmpty("Falha ao carregar: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                progress.visibility = View.GONE
            }
        }
    }

    private fun onCat(index: Int, byClick: Boolean) {
        if (index == catIndex) {
            // OK na categoria já aberta: vai para a grade.
            if (byClick) Ui.focusRow(rvItems, 0)
            return
        }
        catIndex = index
        catAdapter.setSelected(index)
        showCategory()
        if (byClick) rvItems.post { Ui.focusRow(rvItems, 0) }
    }

    /** Monta a lista da categoria em segundo plano e troca a grade de uma vez. */
    private fun showCategory() {
        val c = catalog ?: return
        val cat = cats.getOrNull(catIndex) ?: return
        tvCatTitle.text = cat.name
        listJob?.cancel()
        listJob = lifecycleScope.launch {
            val list = withContext(Dispatchers.Default) {
                when (cat.id) {
                    ALL -> c.items
                    RECENT -> c.recent(300)
                    else -> c.byCat[cat.id].orEmpty()
                }
            }
            if (cats.getOrNull(catIndex)?.id != cat.id) return@launch
            applyGrid()
            itemAdapter.set(list)
            rvItems.scrollToPosition(0)
            tvCatCount.text = if (list.size == 1) "1 título" else "${list.size} títulos"
            if (list.isEmpty()) showEmpty("Nada por aqui.") else tvEmpty.visibility = View.GONE
        }
    }

    private fun showEmpty(msg: String) {
        tvEmpty.text = msg
        tvEmpty.visibility = View.VISIBLE
    }

    private fun onItem(list: List<Item>, pos: Int) {
        Pick.item = list.getOrNull(pos) ?: return
        startActivity(Intent(this, DetailActivity::class.java))
    }

    override fun onDestroy() {
        catAdapter.cancelPending()
        super.onDestroy()
    }
}

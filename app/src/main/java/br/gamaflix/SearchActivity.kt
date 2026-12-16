package br.gamaflix

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield

/** Busca em canais, filmes e séries. Os resultados aparecem enquanto a pessoa digita. */
class SearchActivity : TvActivity() {

    private lateinit var etSearch: EditText
    private lateinit var tvHint: TextView
    private lateinit var rvResults: RecyclerView
    private val rowAdapter = RowAdapter { }
    private var job: Job? = null
    private val handler = Handler(Looper.getMainLooper())
    private val runSearch = Runnable { search(etSearch.text.toString()) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Store.source == null) Store.source = Prefs.buildSource(this)
        if (Store.source == null) {
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
            return
        }
        setContentView(R.layout.activity_search)
        etSearch = findViewById(R.id.etSearch)
        tvHint = findViewById(R.id.tvSearchHint)
        rvResults = findViewById(R.id.rvResults)
        val lm = TvLinearLayoutManager(this)
        lm.nav.keyline = Keyline.START
        lm.nav.focusInto = { row, focused -> TvFocusLogic.nearestIn(row, focused, R.id.rvCards) }
        rvResults.layoutManager = lm
        rvResults.adapter = rowAdapter
        rvResults.itemAnimator = null

        Ui.bindTopBar(this, R.id.navSearch)

        // Resultado aparece a cada letra (com um instante de espera); Enter busca na hora.
        etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {
                handler.removeCallbacks(runSearch)
                handler.postDelayed(runSearch, 300)
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        etSearch.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                handler.removeCallbacks(runSearch)
                search(etSearch.text.toString())
                true
            } else false
        }
        etSearch.requestFocus()
    }

    private fun search(raw: String) {
        val q = raw.trim()
        job?.cancel()
        if (q.isEmpty()) {
            rowAdapter.set(emptyList())
            tvHint.text = "Comece a digitar para ver os resultados."
            tvHint.visibility = View.VISIBLE
            return
        }
        val source = Store.source ?: return
        tvHint.text = "Buscando..."
        tvHint.visibility = View.VISIBLE
        job = lifecycleScope.launch {
            try {
                val live = Store.cache[Kind.LIVE] ?: source.load(Kind.LIVE).also { Store.cache[Kind.LIVE] = it }
                val movies = Store.cache[Kind.MOVIE] ?: source.load(Kind.MOVIE).also { Store.cache[Kind.MOVIE] = it }
                val series = Store.cache[Kind.SERIES] ?: source.load(Kind.SERIES).also { Store.cache[Kind.SERIES] = it }

                val found = withContext(Dispatchers.Default) {
                    Triple(
                        find(live.items, q),
                        find(movies.items, q),
                        find(series.items, q)
                    )
                }
                val ch = found.first
                val mv = found.second
                val sr = found.third

                val rows = ArrayList<RowData>()
                if (ch.isNotEmpty()) rows.add(RowData("Canais (${ch.size})", ch.mapIndexed { i, it ->
                    RowCard(it.name, it.logo, it, badge = "AO VIVO") { playChannels(ch, i) }
                }, CardStyle.WIDE))
                if (mv.isNotEmpty()) rows.add(RowData("Filmes (${mv.size})", mv.map { it ->
                    RowCard(it.name, it.logo, it) { openDetail(it) }
                }, CardStyle.POSTER))
                if (sr.isNotEmpty()) rows.add(RowData("Séries (${sr.size})", sr.map { it ->
                    RowCard(it.name, it.logo, it) { openDetail(it) }
                }, CardStyle.POSTER))

                rowAdapter.set(rows)
                tvHint.text = if (rows.isEmpty()) "Nenhum resultado para \"$q\"." else ""
                tvHint.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                tvHint.text = "Falha na busca: ${e.message ?: e.javaClass.simpleName}"
                tvHint.visibility = View.VISIBLE
            }
        }
    }

    /** Até 40 itens cujo nome contém o texto (ignora maiúsculas e acentos). */
    private suspend fun find(items: List<Item>, q: String): List<Item> {
        val needle = fold(q)
        val out = ArrayList<Item>()
        for ((n, it) in items.withIndex()) {
            // Para logo se a pessoa digitou outra letra (esta busca foi cancelada).
            if (n % 2000 == 0) yield()
            if (fold(it.name).contains(needle)) {
                out.add(it)
                if (out.size >= 40) break
            }
        }
        return out
    }

    private fun fold(s: String): String =
        java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD)
            .replace(ACCENTS, "")
            .lowercase()

    private fun openDetail(item: Item) {
        Pick.item = item
        startActivity(Intent(this, DetailActivity::class.java))
    }

    private fun playChannels(list: List<Item>, index: Int) {
        Store.playList = list
        Store.playIndex = index
        Store.zap = true
        Store.autoNext = false
        startActivity(Intent(this, PlayerActivity::class.java))
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    companion object {
        private val ACCENTS = Regex("\\p{Mn}+")
    }
}

package br.gamaflix

import android.content.Intent
import android.graphics.Outline
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load

/** Elementos visuais compartilhados: barra superior, animação de foco, imagens. */
object Ui {

    /** Cresce o item focado, com transição suave. */
    fun focusScale(v: View, focused: Boolean, scale: Float = 1.06f) {
        v.animate().cancel()
        val s = if (focused) scale else 1f
        v.animate().scaleX(s).scaleY(s).translationZ(if (focused) 8f else 0f).setDuration(150).start()
    }

    /** Recorta a view com cantos arredondados (capas, prévia de vídeo). */
    fun round(v: View, radiusDp: Float) {
        val r = radiusDp * v.resources.displayMetrics.density
        v.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, r)
            }
        }
        v.clipToOutline = true
    }

    /**
     * Carrega uma imagem; sem imagem (ou com erro), mostra `fallback` (o nome do título).
     * `w`/`h` limitam o tamanho decodificado (economiza memória da TV).
     */
    fun image(img: ImageView, url: String?, fallback: TextView?, w: Int, h: Int) {
        if (url.isNullOrBlank()) {
            img.dispose()
            img.setImageDrawable(null)
            fallback?.visibility = View.VISIBLE
            return
        }
        fallback?.visibility = View.VISIBLE
        img.load(url) {
            size(w, h)
            listener(
                onSuccess = { _, _ -> fallback?.visibility = View.GONE },
                onError = { _, _ -> fallback?.visibility = View.VISIBLE }
            )
        }
    }

    /** Foco na linha `i` de uma lista (rola até ela se ainda não estiver visível). */
    fun focusRow(rv: RecyclerView, i: Int) {
        if (i < 0) return
        val vh = rv.findViewHolderForAdapterPosition(i)
        if (vh != null) {
            vh.itemView.requestFocus()
            return
        }
        rv.scrollToPosition(i)
        rv.post { rv.findViewHolderForAdapterPosition(i)?.itemView?.requestFocus() }
    }

    /** Barra superior igual em todas as telas. `selected` é o id da aba atual. */
    fun bindTopBar(a: AppCompatActivity, selected: Int) {
        val pills = listOf(
            R.id.navSearch, R.id.navHome, R.id.navLive,
            R.id.navMovies, R.id.navSeries, R.id.navSettings
        )
        pills.forEach { id -> a.findViewById<TextView>(id).isSelected = id == selected }
        a.findViewById<TextView>(R.id.navSearch).setOnClickListener {
            if (selected != R.id.navSearch) go(a, SearchActivity::class.java)
        }
        a.findViewById<TextView>(R.id.navHome).setOnClickListener {
            if (a is HomeActivity) a.scrollToTop() else goHome(a)
        }
        a.findViewById<TextView>(R.id.navLive).setOnClickListener {
            if (selected != R.id.navLive) go(a, LiveActivity::class.java)
        }
        a.findViewById<TextView>(R.id.navMovies).setOnClickListener {
            if (selected != R.id.navMovies) go(a, MainActivity::class.java, Kind.MOVIE)
        }
        a.findViewById<TextView>(R.id.navSeries).setOnClickListener {
            if (selected != R.id.navSeries) go(a, MainActivity::class.java, Kind.SERIES)
        }
        a.findViewById<TextView>(R.id.navSettings).setOnClickListener {
            if (a is HomeActivity) a.openSettings()
            else {
                Store.openSettings = true
                goHome(a)
            }
        }
    }

    /** Abre outra seção. Quem está no Início fica por baixo, para o botão voltar funcionar. */
    private fun go(a: AppCompatActivity, cls: Class<*>, kind: Kind? = null) {
        val i = Intent(a, cls)
        if (kind != null) i.putExtra("kind", kind.name)
        a.startActivity(i)
        if (a !is HomeActivity) a.finish()
    }

    private fun goHome(a: AppCompatActivity) {
        a.startActivity(Intent(a, HomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
        a.finish()
    }

    /** Nome da categoria de um item (as categorias do Xtream são números). */
    fun catName(item: Item): String {
        val c = Store.cache[item.kind] ?: return ""
        return c.cats.firstOrNull { it.id == item.cat }?.name ?: item.cat
    }

    fun kindLabel(k: Kind) = when (k) {
        Kind.LIVE -> "AO VIVO"
        Kind.MOVIE -> "FILME"
        Kind.SERIES -> "SÉRIE"
    }
}

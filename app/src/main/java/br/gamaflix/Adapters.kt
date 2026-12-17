package br.gamaflix

import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

/**
 * Categorias (com contagem de itens).
 * Ao passar por uma categoria com o controle, o conteúdo só troca quando o foco para nela
 * (segurar a seta não recarrega a lista a cada passo).
 */
class CatAdapter(private val onPick: (index: Int, byClick: Boolean) -> Unit) :
    RecyclerView.Adapter<CatAdapter.VH>() {

    private var data: List<Cat> = emptyList()
    private var counts: Map<String, Int> = emptyMap()
    private var sel = 0
    private val focusHandler = Handler(Looper.getMainLooper())

    fun setData(d: List<Cat>, selected: Int, counts: Map<String, Int> = emptyMap()) {
        data = d
        sel = selected
        this.counts = counts
        notifyDataSetChanged()
    }

    fun setSelected(i: Int) {
        if (i == sel) return
        val old = sel
        sel = i
        notifyItemChanged(old, PAYLOAD_SEL)
        notifyItemChanged(i, PAYLOAD_SEL)
    }

    fun cancelPending() = focusHandler.removeCallbacksAndMessages(null)

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val name: TextView = v.findViewById(R.id.name)
        val count: TextView = v.findViewById(R.id.count)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val h = VH(LayoutInflater.from(parent.context).inflate(R.layout.item_cat, parent, false))
        h.itemView.setOnClickListener {
            val p = h.bindingAdapterPosition
            if (p >= 0) {
                focusHandler.removeCallbacksAndMessages(null)
                onPick(p, true)
            }
        }
        h.itemView.setOnFocusChangeListener { _, focused ->
            val p = h.bindingAdapterPosition
            if (focused && p >= 0) {
                focusHandler.removeCallbacksAndMessages(null)
                focusHandler.postDelayed({ onPick(p, false) }, 400)
            }
        }
        return h
    }

    override fun getItemCount() = data.size

    override fun onBindViewHolder(h: VH, i: Int) {
        val c = data[i]
        h.name.text = c.name
        val n = counts[c.id]
        h.count.text = n?.toString().orEmpty()
        h.count.visibility = if (n == null) View.GONE else View.VISIBLE
        h.itemView.isSelected = i == sel
    }

    override fun onBindViewHolder(h: VH, i: Int, payloads: MutableList<Any>) {
        if (payloads.isEmpty()) onBindViewHolder(h, i) else h.itemView.isSelected = i == sel
    }

    companion object {
        private const val PAYLOAD_SEL = "sel"
    }
}

/** Grade de capas (Filmes e Séries). */
class ItemAdapter(
    private val onClick: (List<Item>, Int) -> Unit
) : RecyclerView.Adapter<ItemAdapter.VH>() {

    /** Tamanho da capa em pixels (definido pela largura da grade). */
    private var posterW = 0
    private var posterH = 0
    private var cellW = 0
    private var data: List<Item> = emptyList()

    /** Troca a lista inteira de uma vez (rápido mesmo com dezenas de milhares de itens). */
    fun set(d: List<Item>) {
        data = d
        notifyDataSetChanged()
    }

    /** Ajusta o tamanho das capas à coluna. Devolve true se mudou. */
    fun setCell(cell: Int, density: Float): Boolean {
        if (cell == cellW) return false
        cellW = cell
        val gap = (14 * density).toInt()
        posterW = cell - gap
        posterH = (posterW * 1.5f).toInt()
        notifyDataSetChanged()
        return true
    }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val frame: View = v.findViewById(R.id.frame)
        val img: ImageView = v.findViewById(R.id.img)
        val title: TextView = v.findViewById(R.id.title)
        val fallback: TextView = v.findViewById(R.id.fallback)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val h = VH(LayoutInflater.from(parent.context).inflate(R.layout.item_poster, parent, false))
        Ui.round(h.frame, 8f)
        h.itemView.setOnClickListener {
            val p = h.bindingAdapterPosition
            if (p >= 0) onClick(data, p)
        }
        h.itemView.setOnFocusChangeListener { v, f -> Ui.focusScale(v, f, 1.08f) }
        return h
    }

    override fun getItemCount() = data.size

    override fun onBindViewHolder(h: VH, i: Int) {
        val item = data[i]
        val lp = h.itemView.layoutParams as ViewGroup.MarginLayoutParams
        if (posterW > 0 && lp.width != posterW) {
            lp.width = posterW
            lp.bottomMargin = (cellW - posterW)
            h.itemView.layoutParams = lp
        }
        val flp = h.frame.layoutParams
        if (posterH > 0 && flp.height != posterH) {
            flp.height = posterH
            h.frame.layoutParams = flp
        }
        h.title.text = item.name
        h.fallback.text = item.name
        Ui.image(h.img, item.logo, h.fallback, 240, 360)
    }
}

/** Lista de episódios de uma série. */
class EpAdapter(private val onClick: (Int) -> Unit) : RecyclerView.Adapter<EpAdapter.VH>() {

    private var data: List<Ep> = emptyList()

    fun set(d: List<Ep>) {
        data = d
        notifyDataSetChanged()
    }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val name: TextView = v.findViewById(R.id.name)
        val count: TextView = v.findViewById(R.id.count)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val h = VH(LayoutInflater.from(parent.context).inflate(R.layout.item_episode, parent, false))
        h.itemView.setOnClickListener {
            val p = h.bindingAdapterPosition
            if (p >= 0) onClick(p)
        }
        return h
    }

    override fun getItemCount() = data.size

    override fun onBindViewHolder(h: VH, i: Int) {
        h.name.text = data[i].title
        h.count.text = "▶"
        h.count.visibility = View.VISIBLE
    }
}

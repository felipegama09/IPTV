package br.gamaflix

import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.abs

/**
 * Navegação por controle remoto em listas e grades.
 *
 * O problema que isto resolve: ao segurar uma seta, o próximo item ainda não está desenhado;
 * o Android então procura "o que está abaixo" na tela inteira e o foco pula para o menu superior.
 * Aqui a lista decide sozinha para onde o foco vai: rola até o próximo item antes de movê-lo,
 * e nas bordas o foco fica parado (ou sai só pelo lado permitido).
 */

/** Como a lista rola para manter o item focado à vista. */
enum class Keyline { NONE, START, CENTER }

/** Regras de uma lista. */
class TvNav {
    /** Seta esquerda na primeira coluna (ex.: voltar à categoria atual). */
    var onLeftEdge: (() -> Unit)? = null
    /** Seta para cima na primeira linha sai da lista (vai para o menu superior). */
    var escapeTop = true
    /** Sem `onLeftEdge`: seta esquerda na primeira coluna sai da lista. */
    var escapeLeft = true
    /** Lista vertical simples: seta direita sai da lista (vai para o painel ao lado). */
    var escapeRight = true
    var keyline = Keyline.NONE
    /** Escolhe o item focável dentro do alvo (as faixas da tela inicial têm cartões dentro). */
    var focusInto: ((target: View, focused: View) -> View?)? = null
}

internal object TvFocusLogic {
    private const val ESCAPE = -1
    private const val STAY = -2
    private const val LEFT_EDGE = -3

    private fun target(pos: Int, n: Int, span: Int, vertical: Boolean, dir: Int, nav: TvNav): Int {
        if (vertical) {
            return when (dir) {
                View.FOCUS_DOWN -> when {
                    pos + span < n -> pos + span
                    // última linha incompleta: desce para o último item
                    pos / span < (n - 1) / span -> n - 1
                    else -> STAY
                }
                View.FOCUS_UP -> when {
                    pos - span >= 0 -> pos - span
                    nav.escapeTop -> ESCAPE
                    else -> STAY
                }
                View.FOCUS_RIGHT -> when {
                    span == 1 -> if (nav.escapeRight) ESCAPE else STAY
                    pos % span < span - 1 && pos + 1 < n -> pos + 1
                    else -> STAY
                }
                View.FOCUS_LEFT -> when {
                    span > 1 && pos % span > 0 -> pos - 1
                    nav.onLeftEdge != null -> LEFT_EDGE
                    nav.escapeLeft -> ESCAPE
                    else -> STAY
                }
                else -> ESCAPE
            }
        }
        return when (dir) {
            View.FOCUS_RIGHT -> if (pos + 1 < n) pos + 1 else STAY
            View.FOCUS_LEFT -> when {
                pos - 1 >= 0 -> pos - 1
                nav.onLeftEdge != null -> LEFT_EDGE
                nav.escapeLeft -> ESCAPE
                else -> STAY
            }
            else -> ESCAPE
        }
    }

    /** A RecyclerView desta lista que contém a view focada. */
    private fun owner(focused: View, lm: RecyclerView.LayoutManager): RecyclerView? {
        var p = focused.parent
        while (p != null) {
            if (p is RecyclerView && p.layoutManager === lm) return p
            p = p.parent
        }
        return null
    }

    fun intercept(lm: RecyclerView.LayoutManager, focused: View, dir: Int, span: Int, vertical: Boolean, nav: TvNav): View? {
        if (dir != View.FOCUS_UP && dir != View.FOCUS_DOWN && dir != View.FOCUS_LEFT && dir != View.FOCUS_RIGHT) return null
        val rv = owner(focused, lm) ?: return null
        val item = rv.findContainingItemView(focused) ?: return null
        val pos = rv.getChildAdapterPosition(item)
        val n = lm.itemCount
        if (pos == RecyclerView.NO_POSITION || n == 0) return null
        return when (val t = target(pos, n, maxOf(1, span), vertical, dir, nav)) {
            ESCAPE -> null
            STAY -> focused
            LEFT_EDGE -> {
                val cb = nav.onLeftEdge
                if (cb != null) rv.post { cb() }
                focused
            }
            else -> {
                val v = lm.findViewByPosition(t)
                val into = if (v != null) pick(v, focused, nav) else null
                if (into != null) {
                    into
                } else {
                    // Ainda não desenhado: rola até ele e move o foco no próximo quadro.
                    rv.scrollToPosition(t)
                    rv.post {
                        val now = lm.findViewByPosition(t) ?: return@post
                        (pick(now, focused, nav) ?: now).requestFocus()
                    }
                    focused
                }
            }
        }
    }

    private fun pick(target: View, focused: View, nav: TvNav): View? {
        val f = nav.focusInto ?: return if (target.isFocusable) target else null
        return f(target, focused)
    }

    /** Quanto rolar para o item focado ficar na posição de leitura (início ou centro). */
    fun keylineDelta(lm: RecyclerView.LayoutManager, child: View, vertical: Boolean, k: Keyline): Int {
        return if (vertical) {
            val top = lm.getDecoratedTop(child)
            val bottom = lm.getDecoratedBottom(child)
            when (k) {
                Keyline.START -> top - lm.paddingTop
                Keyline.CENTER -> {
                    val area = lm.height - lm.paddingTop - lm.paddingBottom
                    (top + bottom) / 2 - (lm.paddingTop + area / 2)
                }
                Keyline.NONE -> 0
            }
        } else {
            val left = lm.getDecoratedLeft(child)
            val right = lm.getDecoratedRight(child)
            when (k) {
                Keyline.START -> left - lm.paddingLeft
                Keyline.CENTER -> {
                    val area = lm.width - lm.paddingLeft - lm.paddingRight
                    (left + right) / 2 - (lm.paddingLeft + area / 2)
                }
                Keyline.NONE -> 0
            }
        }
    }

    fun scrollToKeyline(
        lm: RecyclerView.LayoutManager, parent: RecyclerView, child: View,
        immediate: Boolean, vertical: Boolean, k: Keyline
    ): Boolean {
        val d = keylineDelta(lm, child, vertical, k)
        if (d == 0) return false
        val dx = if (vertical) 0 else d
        val dy = if (vertical) d else 0
        if (immediate) parent.scrollBy(dx, dy) else parent.smoothScrollBy(dx, dy)
        return true
    }

    /** Cartão da faixa `row` mais próximo, na horizontal, do item focado (troca de faixa na Início). */
    fun nearestIn(row: View, focused: View, innerId: Int): View? {
        val inner = row.findViewById<RecyclerView>(innerId) ?: return null
        if (inner.childCount == 0) return null
        val loc = IntArray(2)
        focused.getLocationOnScreen(loc)
        val cx = loc[0] + focused.width / 2
        var best: View? = null
        var bestD = Int.MAX_VALUE
        for (i in 0 until inner.childCount) {
            val c = inner.getChildAt(i)
            if (!c.isFocusable) continue
            c.getLocationOnScreen(loc)
            val d = abs(loc[0] + c.width / 2 - cx)
            if (d < bestD) {
                bestD = d
                best = c
            }
        }
        return best
    }
}

/** Lista (vertical ou horizontal) com navegação de TV. */
class TvLinearLayoutManager(context: Context, orientation: Int = RecyclerView.VERTICAL) :
    LinearLayoutManager(context, orientation, false) {

    val nav = TvNav()

    override fun onInterceptFocusSearch(focused: View, direction: Int): View? =
        TvFocusLogic.intercept(this, focused, direction, 1, orientation == VERTICAL, nav)

    override fun requestChildRectangleOnScreen(
        parent: RecyclerView, child: View, rect: Rect, immediate: Boolean, focusedChildVisible: Boolean
    ): Boolean {
        if (nav.keyline == Keyline.NONE) {
            return super.requestChildRectangleOnScreen(parent, child, rect, immediate, focusedChildVisible)
        }
        return TvFocusLogic.scrollToKeyline(this, parent, child, immediate, orientation == VERTICAL, nav.keyline)
    }

    /** Desenha meia tela a mais em cada lado: o próximo item já está pronto quando a tecla chega. */
    override fun calculateExtraLayoutSpace(state: RecyclerView.State, extraLayoutSpace: IntArray) {
        super.calculateExtraLayoutSpace(state, extraLayoutSpace)
        val extra = if (orientation == VERTICAL) height / 2 else width / 2
        extraLayoutSpace[0] = maxOf(extraLayoutSpace[0], extra)
        extraLayoutSpace[1] = maxOf(extraLayoutSpace[1], extra)
    }
}

/** Grade com navegação de TV. */
class TvGridLayoutManager(context: Context, span: Int) : GridLayoutManager(context, span) {

    val nav = TvNav()

    override fun onInterceptFocusSearch(focused: View, direction: Int): View? =
        TvFocusLogic.intercept(this, focused, direction, spanCount, true, nav)

    override fun requestChildRectangleOnScreen(
        parent: RecyclerView, child: View, rect: Rect, immediate: Boolean, focusedChildVisible: Boolean
    ): Boolean {
        if (nav.keyline == Keyline.NONE) {
            return super.requestChildRectangleOnScreen(parent, child, rect, immediate, focusedChildVisible)
        }
        return TvFocusLogic.scrollToKeyline(this, parent, child, immediate, true, nav.keyline)
    }

    override fun calculateExtraLayoutSpace(state: RecyclerView.State, extraLayoutSpace: IntArray) {
        super.calculateExtraLayoutSpace(state, extraLayoutSpace)
        val extra = height / 2
        extraLayoutSpace[0] = maxOf(extraLayoutSpace[0], extra)
        extraLayoutSpace[1] = maxOf(extraLayoutSpace[1], extra)
    }
}

/**
 * Tela base: ao segurar uma seta, o controle repete a tecla muito rápido.
 * Deixamos passar no máximo uma repetição a cada [REPEAT_MS] — a lista acompanha sem perder o foco.
 */
open class TvActivity : AppCompatActivity() {

    private var lastRepeat = 0L

    /**
     * Sem plano ativo (versão da Play Store), qualquer tela leva para a tela de planos.
     * A conferência com o Google Play acontece em segundo plano; se o plano tiver acabado
     * (assinatura cancelada ou estornada), a tela de planos aparece.
     */
    override fun onResume() {
        super.onResume()
        if (this is PaywallActivity) return
        if (!Billing.allowed(this)) {
            openPaywall()
            return
        }
        Billing.refreshOnce(this) { ok -> if (!ok && !isFinishing) openPaywall() }
    }

    private fun openPaywall() {
        startActivity(
            Intent(this, PaywallActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        )
        finish()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount > 0 && isArrow(event.keyCode)) {
            val now = SystemClock.uptimeMillis()
            if (now - lastRepeat < REPEAT_MS) return true
            lastRepeat = now
        }
        return super.dispatchKeyEvent(event)
    }

    private fun isArrow(code: Int) = code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN ||
        code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT

    companion object {
        const val REPEAT_MS = 90L
    }
}

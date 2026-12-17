package br.gamaflix

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast

class LoginActivity : TvActivity() {

    companion object {
        /** Lista M3U que já vem preenchida no primeiro acesso (só na versão pessoal). */
        val DEFAULT_M3U: String get() = BuildConfig.DEFAULT_M3U
    }

    private var xtream = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Vindo de Configurações > Alterar dados da lista: mostra os dados atuais para editar.
        val editing = intent.getBooleanExtra("edit", false)

        // Login salvo: vai direto para a lista.
        if (!editing) Prefs.buildSource(this)?.let {
            Store.source = it
            goMain()
            return
        }

        setContentView(R.layout.activity_login)
        val tabX = findViewById<TextView>(R.id.tabXtream)
        val tabM = findViewById<TextView>(R.id.tabM3u)
        val etServer = findViewById<EditText>(R.id.etServer)
        val etUser = findViewById<EditText>(R.id.etUser)
        val etPass = findViewById<EditText>(R.id.etPass)
        val btn = findViewById<TextView>(R.id.btnEnter)

        fun mode(x: Boolean) {
            xtream = x
            tabX.isSelected = x
            tabM.isSelected = !x
            val vis = if (x) View.VISIBLE else View.GONE
            etUser.visibility = vis
            etPass.visibility = vis
            etServer.hint = if (x) "Servidor (ex.: http://exemplo.com:8080)" else "Link da lista M3U"
        }

        fun enter() {
            val s = etServer.text.toString().trim()
            val u = etUser.text.toString().trim()
            val p = etPass.text.toString().trim()
            if (s.isEmpty() || (xtream && (u.isEmpty() || p.isEmpty()))) {
                Toast.makeText(this, "Preencha todos os campos", Toast.LENGTH_SHORT).show()
                return
            }
            Prefs.save(this, if (xtream) "xtream" else "m3u", s, u, p)
            Store.reset()
            Store.source = Prefs.buildSource(this)
            goMain()
        }

        tabX.setOnClickListener { mode(true) }
        tabM.setOnClickListener { mode(false) }
        btn.setOnClickListener { enter() }
        etPass.setOnEditorActionListener { _, _, _ -> enter(); true }
        etServer.setOnEditorActionListener { _, _, _ ->
            if (!xtream) enter() else etUser.requestFocus()
            true
        }
        if (editing) {
            val cur = Prefs.current(this)
            etServer.setText(cur["server"])
            etUser.setText(cur["user"])
            etPass.setText(cur["pass"])
            mode(cur["mode"] != "m3u")
            btn.text = "Salvar alterações"
        } else {
            if (DEFAULT_M3U.isNotBlank()) {
                // Versão pessoal: aba M3U com o link já preenchido; basta apertar Entrar.
                mode(false)
                etServer.setText(DEFAULT_M3U)
                btn.requestFocus()
            } else {
                mode(true)
            }
        }
    }

    private fun goMain() {
        // Ao alterar, volta para a Home que já está aberta (ela recarrega com a nova lista).
        if (intent.getBooleanExtra("edit", false)) {
            Toast.makeText(this, "Lista atualizada", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        startActivity(Intent(this, HomeActivity::class.java))
        finish()
    }
}

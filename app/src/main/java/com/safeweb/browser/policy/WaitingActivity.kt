package com.safeweb.browser.policy

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.cookiegames.smartcookie.R

/**
 * The Waiting screen.
 *
 * One card per unlisted site waiting to open, nearest to opening at the top. The card carries
 * the host, the countdown and the bar; the three actions live behind a tap, which is his
 * decision rather than the render's.
 *
 * One clock: the digits and the bar both come from the stored deadline, so they cannot
 * disagree with the gate, and the bar shows elapsed time over the full window, drawn right to
 * left in RTL by the layout rather than by arithmetic here.
 */
class WaitingActivity : AppCompatActivity() {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var lock: LockState
    private lateinit var list: RecyclerView
    private lateinit var empty: TextView
    private lateinit var adapter: Adapter

    private val tick = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, 1000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // The window theme, decided the same way the browser decides its own.
        setTheme(ThemeChoice.style(this))
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_waiting)
        lock = LockState.get(this)
        list = findViewById(R.id.list)
        empty = findViewById(R.id.empty)
        adapter = Adapter { entry -> choose(entry) }
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter
        findViewById<ImageButton>(R.id.back).setOnClickListener { finish() }
        refresh()
    }

    override fun onResume() {
        super.onResume()
        handler.post(tick)
    }

    override fun onPause() {
        handler.removeCallbacks(tick)
        super.onPause()
    }

    private fun refresh() {
        val entries = lock.unlistedWaits()
        adapter.submit(entries, lock.unlistedWaitMinutes())
        empty.visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE
        list.visibility = if (entries.isEmpty()) View.GONE else View.VISIBLE
    }

    /** The three actions, behind the tap, as he asked for them. */
    private fun choose(entry: Triple<String, Long, Long>) {
        val host = entry.first
        AlertDialog.Builder(this)
            .setTitle(host)
            .setItems(
                arrayOf(
                    getString(R.string.waiting_action_open),
                    getString(R.string.waiting_action_cancel),
                    getString(R.string.waiting_action_block),
                )
            ) { _, which ->
                when (which) {
                    0 -> openWithPassword(host)
                    1 -> {
                        lock.cancelEntry(host)
                        refresh()
                    }
                    else -> {
                        lock.blockPermanently(host)
                        refresh()
                    }
                }
            }
            .show()
    }

    /**
     * The password route: the same timed pass the block page grants. If no password is set the
     * pass is granted directly, which is what the rest of the app does in that case.
     */
    private fun openWithPassword(host: String) {
        if (!lock.hasPassword()) {
            // No password is not permission: opening from here without one would be the same
            // free pass the block page refuses.
            toast(getString(R.string.safeweb_no_password_set))
            return
        }
        val input = android.widget.EditText(this).apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine()
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.waiting_action_open)
            .setView(input)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                when (val attempt = lock.attemptPassword(input.text.toString())) {
                    is LockState.Attempt.Ok -> grantAndClose(host, attempt.proof)
                    is LockState.Attempt.Wrong -> toast(getString(R.string.waiting_wrong_password, attempt.triesLeft))
                    is LockState.Attempt.Locked -> toast(getString(R.string.waiting_locked))
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun grantAndClose(host: String, proof: LockState.PasswordProof) {
        lock.grantPass(host, proof)
        lock.cancelEntry(host)
        refresh()
    }

    private fun toast(message: String) {
        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_SHORT).show()
    }

    private inner class Adapter(
        private val onClick: (Triple<String, Long, Long>) -> Unit,
    ) : RecyclerView.Adapter<Adapter.Holder>() {

        private var items: List<Triple<String, Long, Long>> = emptyList()
        private var windowMs: Long = 10 * 60_000L

        fun submit(entries: List<Triple<String, Long, Long>>, minutes: Int) {
            items = entries
            windowMs = (minutes.coerceAtLeast(1)) * 60_000L
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_waiting, parent, false)
            return Holder(view)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            holder.bind(items[position])
        }

        inner class Holder(view: View) : RecyclerView.ViewHolder(view) {
            private val host: TextView = view.findViewById(R.id.host)
            private val left: TextView = view.findViewById(R.id.left)
            private val bar: ProgressBar = view.findViewById(R.id.bar)

            fun bind(entry: Triple<String, Long, Long>) {
                val (name, start, deadline) = entry
                host.text = name
                val now = System.currentTimeMillis()
                val remaining = (deadline - now).coerceAtLeast(0L)
                left.text = format(remaining)
                // Elapsed over the full window, not remaining: the bar fills as time passes.
                val elapsed = (now - start).coerceIn(0L, windowMs)
                bar.progress = ((elapsed.toDouble() / windowMs.toDouble()) * 1000).toInt()
                itemView.setOnClickListener { onClick(entry) }
            }

            private fun format(ms: Long): String {
                val total = (ms / 1000L).toInt()
                return "%02d:%02d".format(total / 60, total % 60)
            }
        }
    }
}

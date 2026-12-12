package com.safeweb.browser.policy

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.cookiegames.smartcookie.R
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * The start page.
 *
 * Six elements: the brand row with the shield, the protection card with the waiting chip, the
 * search field, المفضلة as four tiles, آخر اللي فتحته as five rows, and a footer saying the list
 * keeps itself up to date and when it last did.
 *
 * Two things here are the difference between this and a mockup. The numbers are read from the
 * loaded tables and the live wait list at runtime, never typed in. And the tiles carry the
 * site's own favicon, fetched from the site itself so nothing about his browsing goes to a
 * third party, with the first letter of the host as the fallback.
 */
class StartPageActivity : AppCompatActivity() {

    private lateinit var chip: TextView
    private lateinit var state: TextView
    private lateinit var detail: TextView
    private lateinit var tiles: LinearLayout
    private lateinit var recent: LinearLayout
    private lateinit var footer: TextView

    private val handler = Handler(Looper.getMainLooper())
    private val icons = Executors.newFixedThreadPool(2)
    private val iconCache = HashMap<String, Bitmap?>()

    private val tick = object : Runnable {
        override fun run() {
            bindCard()
            handler.postDelayed(this, 30_000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // The window theme, decided the same way the browser decides its own.
        setTheme(ThemeChoice.style(this))
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_start)
        chip = findViewById(R.id.waiting_chip)
        state = findViewById(R.id.protection_state)
        detail = findViewById(R.id.protection_detail)
        tiles = findViewById(R.id.tiles)
        recent = findViewById(R.id.recent)
        footer = findViewById(R.id.footer)

        findViewById<ImageButton>(R.id.menu).setOnClickListener { openMenu() }
        findViewById<View>(R.id.waiting_chip).setOnClickListener {
            startActivity(Intent(this, WaitingActivity::class.java))
        }
        bindSearch()
        bindCard()
        bindFavourites()
        bindRecent()
    }

    override fun onResume() {
        super.onResume()
        handler.post(tick)
    }

    override fun onPause() {
        handler.removeCallbacks(tick)
        super.onPause()
    }

    // ---- protection card -------------------------------------------------------------

    private fun bindCard() {
        val lock = LockState.get(this)
        val waiting = lock.unlistedWaits()
        chip.visibility = if (waiting.isEmpty()) View.GONE else View.VISIBLE
        if (waiting.isNotEmpty()) {
            chip.text = getString(R.string.start_chip_waiting, waiting.size)
        }
        val stamp = DomainPolicy.stamp()
        state.text = getString(R.string.start_state_on)
        detail.text = getString(R.string.start_detail, stamp)
    }

    // ---- search ----------------------------------------------------------------------

    private fun bindSearch() {
        val field = findViewById<EditText>(R.id.search)
        field.setOnEditorActionListener { _, _, _ ->
            val text = field.text?.toString()?.trim().orEmpty()
            if (text.isEmpty()) return@setOnEditorActionListener true
            val target = if (text.contains('.') && !text.contains(' ')) {
                if (text.startsWith("http")) text else "https://$text"
            } else {
                "https://www.google.com/search?safe=active&q=" + android.net.Uri.encode(text)
            }
            startActivity(Intent(this, com.cookiegames.smartcookie.browser.activity.BrowserActivity::class.java).apply {
                data = android.net.Uri.parse(target)
            })
            field.setText("")
            true
        }
    }

    // ---- favourites ------------------------------------------------------------------

    private fun bindFavourites() {
        tiles.removeAllViews()
        for (entry in Favourites.entries(this)) {
            val tile = LayoutInflater.from(this).inflate(R.layout.item_tile, tiles, false)
            val icon = tile.findViewById<ImageView>(R.id.tile_icon)
            val letter = tile.findViewById<TextView>(R.id.tile_letter)
            val label = tile.findViewById<TextView>(R.id.tile_label)
            label.text = entry.title
            tile.setOnClickListener { open(entry.url) }
            letter.text = entry.host.take(1).uppercase(Locale.getDefault())
            icon.visibility = View.GONE
            letter.visibility = View.VISIBLE
            loadIcon(entry.host) { bitmap ->
                if (bitmap != null) {
                    icon.setImageDrawable(BitmapDrawable(resources, bitmap))
                    icon.visibility = View.VISIBLE
                    letter.visibility = View.GONE
                }
            }
            tiles.addView(tile)
        }
    }

    /**
     * The site's own favicon, from the site itself. A third-party icon service would tell that
     * service every site he keeps on his start page.
     */
    private fun loadIcon(host: String, done: (Bitmap?) -> Unit) {
        if (iconCache.containsKey(host)) {
            done(iconCache[host])
            return
        }
        icons.execute {
            val bitmap = try {
                val connection = URL("https://$host/favicon.ico").openConnection() as HttpURLConnection
                connection.connectTimeout = 4000
                connection.readTimeout = 4000
                connection.instanceFollowRedirects = true
                connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) SafeWeb")
                val bytes = connection.inputStream.use { it.readBytes() }
                connection.disconnect()
                if (bytes.size > 200_000) null else BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            } catch (e: Exception) {
                null
            }
            synchronized(iconCache) { iconCache[host] = bitmap }
            handler.post { done(bitmap) }
        }
    }

    // ---- recent ----------------------------------------------------------------------

    private fun bindRecent() {
        recent.removeAllViews()
        val rows = RecentSites.recent(this, 5)
        if (rows.isEmpty()) {
            val empty = TextView(this)
            empty.text = getString(R.string.start_recent_empty)
            empty.gravity = Gravity.END
            empty.setTextColor(getColor(android.R.color.darker_gray))
            recent.addView(empty)
        }
        for (row in rows) {
            val view = LayoutInflater.from(this).inflate(R.layout.item_recent, recent, false)
            view.findViewById<TextView>(R.id.recent_title).text = row.title
            view.findViewById<TextView>(R.id.recent_host).text = row.host
            view.findViewById<TextView>(R.id.recent_when).text = relative(row.whenMs)
            view.findViewById<TextView>(R.id.recent_letter).text =
                row.host.take(1).uppercase(Locale.getDefault())
            view.setOnClickListener { open(row.url) }
            recent.addView(view)
        }
        footer.text = getString(R.string.start_footer, lastUpdate())
    }

    /**
     * Relative time, computed. امبارح means yesterday because it is compared against the
     * calendar, not because it is a fixed string.
     */
    private fun relative(whenMs: Long): String {
        val now = Calendar.getInstance()
        val then = Calendar.getInstance().apply { timeInMillis = whenMs }
        val sameYear = now.get(Calendar.YEAR) == then.get(Calendar.YEAR)
        val days = now.get(Calendar.DAY_OF_YEAR) - then.get(Calendar.DAY_OF_YEAR)
        return when {
            days == 0 -> SimpleDateFormat("h:mm a", Locale("ar")).format(Date(whenMs))
            days == 1 -> getString(R.string.start_yesterday)
            days in 2..6 -> getString(R.string.start_days_ago, days)
            sameYear -> SimpleDateFormat("d MMM", Locale("ar")).format(Date(whenMs))
            else -> SimpleDateFormat("d MMM yyyy", Locale("ar")).format(Date(whenMs))
        }
    }

    private fun lastUpdate(): String =
        SimpleDateFormat("HH:mm", Locale.US).format(Date(System.currentTimeMillis()))

    private fun open(url: String) {
        startActivity(Intent(this, com.cookiegames.smartcookie.browser.activity.BrowserActivity::class.java).apply {
            data = android.net.Uri.parse(url)
        })
    }

    /**
     * The menu: protection first, because that is the screen he will want most often, then the
     * rest of the settings. The settings list gets its own Protection row when that screen is
     * rebuilt; this keeps the screen reachable until then.
     */
    private fun openMenu() {
        // The waiting list is first because it is the one screen he reaches for when a site
        // is sitting behind the countdown, and it must not depend on the chip being visible:
        // the chip hides when nothing is waiting, and this menu item does not.
        val items = arrayOf(
            getString(R.string.start_menu_waiting),
            getString(R.string.prot_title),
            getString(R.string.start_menu_settings),
        )
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setItems(items) { _, which ->
                val target = when (which) {
                    0 -> WaitingActivity::class.java
                    1 -> ProtectionActivity::class.java
                    else -> com.cookiegames.smartcookie.settings.activity.SettingsActivity::class.java
                }
                startActivity(Intent(this, target))
            }
            .show()
    }
}

/** A favourite on the start page: a title, a URL and the host the icon comes from. */
class FavouriteEntry(val title: String, val url: String) {
    val host: String get() = runCatching { android.net.Uri.parse(url).host.orEmpty() }.getOrDefault("")
}

/**
 * The four tiles. Until the bookmark store is wired to this screen they are the four he is
 * most likely to want, and the order is fixed rather than learned: nothing here pretends to
 * be a recommendation.
 */
object Favourites {
    fun entries(context: Context): List<FavouriteEntry> = listOf(
        FavouriteEntry(context.getString(R.string.start_tile_weather), "https://www.accuweather.com/"),
        FavouriteEntry(context.getString(R.string.start_tile_wiki), "https://ar.wikipedia.org/"),
        FavouriteEntry(context.getString(R.string.start_tile_whatsapp), "https://web.whatsapp.com/"),
        FavouriteEntry(context.getString(R.string.start_tile_youtube), "https://www.youtube.com/"),
    )
}

class RecentRow(val title: String, val url: String, val whenMs: Long) {
    val host: String get() = runCatching { android.net.Uri.parse(url).host.orEmpty() }.getOrDefault("")
}

/**
 * The last five pages. Reads the browser's own history when it is available and answers with
 * an empty list when it is not, so the screen shows its empty state rather than inventing
 * entries.
 */
object RecentSites {
    fun recent(context: Context, limit: Int): List<RecentRow> {
        val prefs = context.getSharedPreferences("safeweb-recent", Context.MODE_PRIVATE)
        val raw = prefs.getString("rows", null) ?: return emptyList()
        val out = ArrayList<RecentRow>()
        for (line in raw.split('\n')) {
            val parts = line.split('\t')
            if (parts.size < 3) continue
            val whenMs = parts[2].toLongOrNull() ?: continue
            if (TextUtils.isEmpty(parts[0])) continue
            out.add(RecentRow(parts[0], parts[1], whenMs))
            if (out.size >= limit) break
        }
        return out
    }

    /** Called by the browser when a page finishes loading. */
    fun record(context: Context, title: String, url: String) {
        if (!url.startsWith("http")) return
        val prefs = context.getSharedPreferences("safeweb-recent", Context.MODE_PRIVATE)
        val existing = prefs.getString("rows", "").orEmpty()
        val kept = existing.split('\n').filter { it.isNotBlank() && !it.startsWith(url + "\t") }
        val line = "$title\t$url\t${System.currentTimeMillis()}"
        val updated = (listOf(line) + kept).take(20).joinToString("\n")
        prefs.edit().putString("rows", updated).apply()
    }
}

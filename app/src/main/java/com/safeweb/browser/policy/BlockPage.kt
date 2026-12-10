package com.safeweb.browser.policy

/**
 * The block page. Deliberately has no "proceed" control: every way out is a separate,
 * slow route (password, countdown, or the AI hook) that the app has to act on itself.
 *
 * A hard-blocked or proxy-class site gets no route out at all, only "go back".
 *
 * The page is plain HTML with plain links to the safeweb:// scheme, so it works with
 * JavaScript turned off in the WebView.
 */
object BlockPage {

    fun html(
        host: String,
        url: String,
        reason: NavBlockReason,
        countdownMs: Long,
        hasPassword: Boolean,
        countdownMinutes: Int,
        tampered: Boolean,
        policyError: String? = null,
        detail: String? = null,
    ): String {
        val safeHost = escape(host)
        val encodedHost = encode(host)
        val encodedUrl = encode(url)

        val headline = "Blocked"
        val text = when {
            policyError != null ->
                "Nothing opens until the block list loads. Reason: ${escape(policyError)}"
            reason == NavBlockReason.HARD_BLOCKED ->
                "This site is on the hard-block list: adult content, gambling, or a proxy and " +
                        "DNS-bypass host. It does not open here, and it does not load inside " +
                        "other pages either. There is no way past this page for this site."
            reason == NavBlockReason.PROXY ->
                "This address is ${escape(detail ?: "a proxy")}. A proxy fetches the page " +
                        "somewhere else and hands it over, so the site you would be reading is " +
                        "not the site this browser is talking to. There is no way past this page " +
                        "for this address."
            reason == NavBlockReason.WORD ->
                "This page contains a word on the block list, so the page is closed. The site " +
                        "itself is not blocked: other pages on it can still open."
            reason == NavBlockReason.SHARED_HOSTING ->
                "This is anonymous shared hosting, where anyone can publish a page under " +
                        "someone else's domain. Pages on shared hosting never open in this browser."
            else -> "This site is not on your allowlist."
        }

        val blockedHard = reason == NavBlockReason.HARD_BLOCKED ||
            reason == NavBlockReason.PROXY ||
            reason == NavBlockReason.WORD

        val actions = StringBuilder()
        if (policyError == null && !blockedHard) {
            if (countdownMs > 0) {
                actions.append("<div class=\"wait\">Unlocks in ${duration(countdownMs)}</div>")
                actions.append(
                    link(
                        "safeweb://unlock?cmd=cancel&host=$encodedHost&u=$encodedUrl",
                        "Cancel the wait (it starts again from the beginning)"
                    )
                )
            } else {
                actions.append(
                    link(
                        "safeweb://unlock?cmd=countdown&host=$encodedHost&u=$encodedUrl",
                        "Wait ${humanMinutes(countdownMinutes)}, then open it once"
                    )
                )
            }
            if (hasPassword) {
                actions.append(
                    link(
                        "safeweb://unlock?cmd=password&host=$encodedHost&u=$encodedUrl",
                        "Enter the password"
                    )
                )
            }
            actions.append(
                link(
                    "safeweb://unlock?cmd=block&host=$encodedHost&u=$encodedUrl",
                    "Block this site permanently (cannot be undone)"
                )
            )
            actions.append(
                link(
                    "safeweb://unlock?cmd=ai&host=$encodedHost&u=$encodedUrl",
                    "Ask an AI to judge this page"
                )
            )
        }
        actions.append(link("safeweb://back", "Go back"))

        val refresh = if (countdownMs > 0) "<meta http-equiv=\"refresh\" content=\"60\">" else ""
        val warning = if (tampered) {
            "<p class=\"warn\">The lock file has been edited or replaced. The strictest " +
                    "values were kept.</p>"
        } else ""

        return """<!DOCTYPE html>
<html lang="en"><head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
$refresh
<title>Blocked</title>
<style>
  :root { color-scheme: dark; }
  body { margin:0; min-height:100vh; display:flex; align-items:center; justify-content:center;
         background:#14161a; color:#e7e9ee; font-family:system-ui,-apple-system,"Segoe UI",Roboto,sans-serif; }
  main { width:100%; max-width:34rem; padding:2rem 1.5rem; }
  h1 { font-size:1.6rem; font-weight:600; margin:0 0 .75rem; letter-spacing:-.01em; }
  .host { font-family:ui-monospace,SFMono-Regular,Menlo,monospace; font-size:.95rem;
          background:#1e2128; border:1px solid #2c313a; border-radius:.4rem;
          padding:.5rem .7rem; word-break:break-all; color:#cfd3db; margin-bottom:1.25rem; }
  p { line-height:1.55; color:#a9b0bd; margin:0 0 1.5rem; }
  a { display:block; padding:.85rem 1rem; margin:.5rem 0; border-radius:.5rem;
      border:1px solid #2c313a; background:#1b1e24; color:#e7e9ee;
      text-decoration:none; font-size:.95rem; }
  a:active { background:#232830; }
  .wait { padding:.85rem 1rem; margin:.5rem 0; border-radius:.5rem; border:1px solid #3a3f4a;
          background:#1b1e24; color:#f0c674; font-variant-numeric:tabular-nums; }
  .warn { color:#f0a674; font-size:.85rem; }
  footer { margin-top:2rem; color:#5d6472; font-size:.75rem; }
  @media (prefers-color-scheme: light) {
    :root { color-scheme: light; }
    body { background:#f6f7f9; color:#16181d; }
    .host { background:#eceef2; border-color:#d7dae0; color:#3a3f49; }
    p { color:#4a505b; }
    a { background:#ffffff; border-color:#d7dae0; color:#16181d; }
    a:active { background:#eceef2; }
    .wait { background:#ffffff; border-color:#d7dae0; color:#8a5a00; }
    .warn { color:#a34b00; }
    footer { color:#7b828f; }
  }
</style></head>
<body><main>
  <h1>$headline</h1>
  <div class="host">$safeHost</div>
  <p>$text</p>
  $warning
  $actions
  <footer>SafeWeb &middot; block list ${escape(DomainPolicy.stamp())}</footer>
</main></body></html>"""
    }

    /** Shown instead of a search that would have switched SafeSearch off. */
    fun safeSearchPage(fixedUrl: String): String {
        val safe = escape(fixedUrl)
        return """<!DOCTYPE html>
<html lang="en"><head>
<meta charset="utf-8">
<meta http-equiv="refresh" content="0; url=$safe">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>SafeSearch</title>
<style>
  :root { color-scheme: dark; }
  body { margin:0; min-height:100vh; display:flex; align-items:center; justify-content:center;
         background:#14161a; color:#e7e9ee; font-family:system-ui,-apple-system,"Segoe UI",Roboto,sans-serif; }
  main { max-width:34rem; padding:2rem 1.5rem; }
  a { color:#8ab4f8; }
  @media (prefers-color-scheme: light) {
    :root { color-scheme: light; }
    body { background:#f6f7f9; color:#16181d; }
    a { color:#1a56b3; }
  }
</style></head>
<body><main>
  <p>That link switched SafeSearch off. Loading the same search with it back on.</p>
  <p><a href="$safe">Continue</a></p>
</main></body></html>"""
    }

    private fun duration(ms: Long): String {
        val totalMinutes = ms / 60_000
        val days = totalMinutes / 1440
        val hours = (totalMinutes % 1440) / 60
        val minutes = totalMinutes % 60
        return when {
            days > 0 -> "${days}d ${hours}h ${minutes}m"
            hours > 0 -> "${hours}h ${minutes}m"
            else -> "${minutes}m"
        }
    }

    private fun humanMinutes(minutes: Int): String = when {
        minutes % 1440 == 0 && minutes >= 1440 -> "${minutes / 1440} days"
        minutes >= 60 && minutes % 60 == 0 -> "${minutes / 60} hours"
        else -> "$minutes minutes"
    }

    private fun link(href: String, label: String) =
        "<a href=\"${escape(href)}\">${escape(label)}</a>"

    private fun encode(text: String): String = try {
        java.net.URLEncoder.encode(text, "UTF-8")
    } catch (e: Exception) {
        ""
    }

    private fun escape(text: String): String = text
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&#39;")
}

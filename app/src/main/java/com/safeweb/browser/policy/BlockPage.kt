package com.safeweb.browser.policy

import java.util.Locale

/**
 * The block page. Deliberately has no "proceed" control: every way out is a separate,
 * slow route (password or countdown) that the app has to act on itself.
 *
 * A hard-blocked or proxy-class site gets no route out at all, only "go back".
 *
 * The page is plain HTML with plain links to the safeweb:// scheme, so it works with
 * JavaScript turned off in the WebView. Every sentence exists in Arabic and English and
 * follows the phone's language, right to left when Arabic.
 */
object BlockPage {

    private fun arabic(): Boolean = Locale.getDefault().language == "ar"

    private fun t(english: String, arabic: String): String = if (arabic()) arabic else english

    private fun langAttr(): String = if (arabic()) " lang=\"ar\" dir=\"rtl\"" else " lang=\"en\""

    /** The proxy details arrive in English; the Arabic page says them in Arabic. */
    private fun detailText(detail: String): String {
        if (!arabic()) return detail
        return when {
            detail.startsWith("an IPFS gateway") -> "بوابة IPFS"
            detail.startsWith("a translated copy") -> "نسخة مترجمة من موقع تاني"
            detail.startsWith("a translator") -> "مترجم بيجيب الصفحة بدالك"
            detail.startsWith("a cache or archive") -> "كاش أو أرشيف بيقدم نسخ مخزنة من الصفحات"
            detail.startsWith("a Wayback playback") -> "نسخة محفوظة من صفحة تانية في Wayback"
            detail.startsWith("a link that asks a server to fetch") -> "رابط بيطلب من سيرفر يجيب الصفحة"
            detail.startsWith("a proxy front end") -> "تطبيق وسيط بيشتغل من المتصفح"
            detail == "a proxy" -> "وسيط"
            else -> detail
        }
    }

    fun html(
        host: String,
        url: String,
        reason: NavBlockReason,
        countdownMs: Long,
        hasPassword: Boolean,
        tampered: Boolean,
        policyError: String? = null,
        detail: String? = null,
        /** The countdown period in days, offered only on the not-listed page. */
        waitDays: Int = 0,
    ): String {
        val safeHost = escape(host)
        val encodedHost = encode(host)
        val encodedUrl = encode(url)

        // Adult is a class with no way past it: no password, no countdown, go back only. The
        // old one-list pass existed because a single adult source can be wrong, and he decided
        // the class wins over that doubt.
        val suspect = false
        val headline = when {
            suspect -> t("Flagged by one adult list", "الموقع في قائمة واحدة للبالغين")
            else -> t("Blocked", "محجوب")
        }
        val text = when {
            suspect ->
                t(
                    "One adult list flags this site, and only one, so it may be a mistake. It " +
                            "stays blocked. The password opens it for " +
                            "${humanMinutes(LockState.SUSPECT_PASS_MINUTES)} and remembers nothing: " +
                            "when the time is up, or when SafeWeb is closed, it is blocked again.",
                    "قائمة واحدة للبالغين فيها الموقع ده، وقائمة واحدة بس، فممكن يكون غلط. هيفضل " +
                            "محجوب. كلمة السر بتفتحه ${humanMinutes(LockState.SUSPECT_PASS_MINUTES)} " +
                            "ومفيش حاجة بتتسجل: لما الوقت يخلص، أو لما تقفل SafeWeb، يرجع محجوب تاني."
                )
            policyError != null ->
                t(
                    "Nothing opens until the block list loads. Reason: ${escape(policyError)}",
                    "مفيش حاجة بتفتح لحد ما قائمة الحجب تتحمل. السبب: ${escape(policyError)}"
                )
            reason == NavBlockReason.HARD_BLOCKED ->
                t(
                    "This site is on the hard-block list: adult content, gambling, or a proxy and " +
                            "DNS-bypass host. It does not open here, and it does not load inside " +
                            "other pages either. There is no way past this page for this site.",
                    "الموقع ده في قائمة الحجب الصارم: محتوى للبالغين، أو مقامرة، أو وسيط بيتخطى " +
                            "حجب الـ DNS. مش بيفتح هنا، ومش بيتحمل جوه صفحات تانية كمان. مفيش طريق " +
                            "يتعدى الصفحة دي للموقع ده."
                )
            reason == NavBlockReason.ADULT_NAME ->
                t(
                    "This address is named like adult content, so it does not open here and it " +
                            "does not load inside other pages either.",
                    "عنوان الموقع نفسه بيقول إنه محتوى للبالغين، فمش بيفتح هنا ومش بيتحمل جوه " +
                            "صفحات تانية كمان."
                )
            reason == NavBlockReason.RANDOM_SUBDOMAIN ->
                t(
                    "This address is a random-looking name in front of a site nobody has listed. " +
                            "That is how the sites that get around a block are built, so it does " +
                            "not open here and there is no way past this page.",
                    "العنوان ده اسم عشوائي قدام موقع محدش يعرفه. دي الطريقة اللي المواقع بتتخطى " +
                            "بها الحجب، فمش بيفتح هنا ومفيش طريق يتعدى الصفحة دي."
                )
            reason == NavBlockReason.PROXY ->
                t(
                    "This address is ${escape(detail ?: "a proxy")}. A proxy fetches the page " +
                            "somewhere else and hands it over, so the site you would be reading is " +
                            "not the site this browser is talking to. There is no way past this page " +
                            "for this address.",
                    "العنوان ده ${escape(detailText(detail ?: "a proxy"))}. الوسيط بيجيب الصفحة من مكان تاني " +
                            "ويسلمها لك، فالموقع اللي هتقراه مش الموقع اللي المتصفح بيتكلم معاه. " +
                            "مفيش طريق يتعدى الصفحة دي للعنوان ده."
                )
            reason == NavBlockReason.WORD ->
                t(
                    "This page contains a word on the block list, so the page is closed. The site " +
                            "itself is not blocked: other pages on it can still open.",
                    "الصفحة دي فيها كلمة من قائمة الكلمات الممنوعة، فالصفحة اتقفلت. الموقع نفسه " +
                            "مش محجوب: صفحات تانية عليه ممكن تفتح عادي."
                )
            reason == NavBlockReason.SHARED_HOSTING ->
                t(
                    "This is anonymous shared hosting, where anyone can publish a page under " +
                            "someone else's domain. Pages on shared hosting never open in this browser.",
                    "دي استضافة مشتركة مفتوحة، أي حد يقدر ينشر صفحة تحت دومين حد تاني. الصفحات " +
                            "على الاستضافة المشتركة مش بتفتح في المتصفح ده أبدا."
                )
            reason == NavBlockReason.BAIT_WORD ->
                t(
                    "This address puts a word in front of a domain that has nothing to do with " +
                            "it, which is how these lists dress up a link. There is no way past " +
                            "this page.",
                    "العنوان ده بيحط كلمة قدام دومين ملهاش علاقة بيها، ودي طريقة القوايم دي في " +
                            "تزيين اللينكات. مفيش طريق يتعدى الصفحة دي."
                )
            reason == NavBlockReason.OBJECT_STORAGE ->
                t(
                    "This page is served from file storage, not from a website. A bucket hands " +
                            "out files, and anyone can put a page in one, so a page served that way " +
                            "is not a site you can trust. There is no way past this page.",
                    "الصفحة دي بتتحمّل من تخزين ملفات مش من موقع. الـ bucket بيطلع ملفات، وأي حد " +
                            "يقدر يحط صفحة فيه، فالصفحة اللي بتيجي بالطريقة دي مش موقع تثق فيه. " +
                            "مفيش طريق يتعدى الصفحة دي."
                )
            reason == NavBlockReason.SHELL ->
                t(
                    "This page wrote almost nothing of its own and loads its scripts or frames " +
                            "from somewhere nobody vetted, or it draws its content as pictures " +
                            "instead of text. Either way the page you would read was made " +
                            "somewhere else, so it is closed. There is no way past this page.",
                    "الصفحة دي مكتوبة قليل أوي من نفسها وبتجيب السكربتات أو الفريمات من مكان مش " +
                            "موثوق، أو بترسم محتواها صور مش نص. في الحالتين الصفحة اللي هتقراها اتعملت " +
                            "في مكان تاني، فاتقفلت. مفيش طريق يتعدى الصفحة دي."
                )
            reason == NavBlockReason.NOT_LISTED -> notListedText(hasPassword, waitDays)
            else -> t(
                "This page does not open here, and there is no way past this page.",
                "الصفحة دي مش بتفتح هنا، ومفيش طريق يتعدى الصفحة دي."
            )
        }

        // Shared hosting is in this set because its own notice already says pages there never
        // open, and it was the only page still being offered the wait and the password.
        val blockedHard = reason == NavBlockReason.HARD_BLOCKED ||
            reason == NavBlockReason.ADULT_SUSPECT ||
            reason == NavBlockReason.ADULT_NAME ||
            reason == NavBlockReason.RANDOM_SUBDOMAIN ||
            reason == NavBlockReason.PROXY ||
            reason == NavBlockReason.WORD ||
            reason == NavBlockReason.SHELL ||
            reason == NavBlockReason.OBJECT_STORAGE ||
            reason == NavBlockReason.BAIT_WORD ||
            reason == NavBlockReason.SCHEME ||
            reason == NavBlockReason.SHARED_HOSTING

        val actions = StringBuilder()
        if (suspect) {
            // One adult list can be wrong, so the password is the way past a false positive.
            // It is the only way, it buys one short window, and it writes nothing down: no
            // allow, no remembered exception, and the next visit asks again.
            if (hasPassword) {
                actions.append(
                    link(
                        "safeweb://unlock?cmd=pass&host=$encodedHost&u=$encodedUrl",
                        t(
                            "Enter the password to open it for " +
                                    "${humanMinutes(LockState.SUSPECT_PASS_MINUTES)}",
                            "ادخل كلمة السر عشان يفتح " +
                                    "${humanMinutes(LockState.SUSPECT_PASS_MINUTES)}"
                        )
                    )
                )
            } else {
                actions.append(
                    "<div class=\"note\">" + t(
                        "No password is set yet, so there is no way past this page. Set one in " +
                                "Settings, Parental controls.",
                        "مفيش كلمة سر متسجلة، فمفيش طريق يتعدى الصفحة دي. سجّلها من الإعدادات، " +
                                "الرقابة الأبوية."
                    ) + "</div>"
                )
            }
            actions.append(
                link(
                    "safeweb://unlock?cmd=block&host=$encodedHost&u=$encodedUrl",
                    t(
                        "Block this site permanently (cannot be undone)",
                        "احجب الموقع ده نهائي (مش ممكن التراجع)"
                    )
                )
            )
        } else if (policyError == null && !blockedHard) {
            // SafeWeb: two ways out, the password and the wait this page started. When the
            // wait ends the site opens for good. Nothing on any page offers a long wait any
            // more: the pages that used to are the pages that now have no way past at all.
            if (countdownMs > 0) {
                actions.append(
                    "<div class=\"wait\" id=\"sw-wait\" data-ms=\"$countdownMs\">" +
                            t("Opens in ${duration(countdownMs)}", "بيفتح بعد ${duration(countdownMs)}") +
                            "</div>"
                )
                actions.append(
                    link(
                        "safeweb://unlock?cmd=cancel&host=$encodedHost&u=$encodedUrl",
                        t(
                            "Cancel the entry (it stays blocked)",
                            "ألغي الطلب (الموقع يفضل محجوب)"
                        )
                    )
                )
            }
            if (!hasPassword) {
                // Two of the buttons below need a password, so with none set they lead to the
                // same place: the settings screen where one is created. Saying so beats letting
                // him find out by tapping both.
                actions.append(
                    "<div class=\"note\">" + t(
                        "Allowing this site for good also needs a password, so with none set both " +
                                "of those buttons take you to the same place: Settings, Parental " +
                                "controls, where you create one.",
                        "السماح للموقع نهائي محتاج كلمة سر كمان، فمفيش كلمة سر مسجلة الاتنين " +
                                "بيوصلوا لنفس المكان: الإعدادات، الرقابة الأبوية، وهناك تعمل واحدة."
                    ) + "</div>"
                )
            }
            if (hasPassword) {
                actions.append(
                    link(
                        "safeweb://unlock?cmd=password&host=$encodedHost&u=$encodedUrl",
                        t("Enter the password to open this site", "ادخل كلمة السر عشان الموقع يفتح")
                    )
                )
            } else {
                actions.append(
                    "<div class=\"note\">" + t(
                        "No password is set yet. Set one in Settings, Parental controls.",
                        "مفيش كلمة سر متسجلة. سجّلها من الإعدادات، الرقابة الأبوية."
                    ) + "</div>"
                )
            }
            // The countdown, offered only here: the site is on no list, so there is no class
            // behind it and he may want it without typing a password today. The period is his
            // setting, and the timer is the page's only self-changing part.
            if (countdownMs <= 0L && waitDays > 0) {
                actions.append(
                    link(
                        "safeweb://unlock?cmd=wait&host=$encodedHost&u=$encodedUrl",
                        t(
                            "Or wait: it opens by itself after $waitDays days",
                            "أو استنى: بيفتح لوحده بعد $waitDays يوم"
                        )
                    )
                )
            }
            // The wait is one way in. This is the other, and it is permanent: he decides
            // once per host, and Protection keeps the list so he can take it back.
            if (reason == NavBlockReason.NOT_LISTED) {
                actions.append(
                    link(
                        "safeweb://unlock?cmd=allow&host=$encodedHost&u=$encodedUrl",
                        t(
                            "Allow this site for good, so it never asks again",
                            "اسمح بالموقع ده نهائي، ومش هيسأل تاني"
                        )
                    )
                )
            }
            actions.append(
                link(
                    "safeweb://unlock?cmd=block&host=$encodedHost&u=$encodedUrl",
                    t(
                        "Block this site permanently (cannot be undone)",
                        "احجب الموقع ده نهائي (مش ممكن التراجع)"
                    )
                )
            )
        }
        // The one way out of a page that a mistake can explain: the app checks the address
        // itself, against namespaces whose registry vets who gets a name and against the
        // allowlist it ships. The page's own words are not evidence, so they are not asked.
        // Only the two pages where that check can pass get the button.
        if (reason == NavBlockReason.NOT_LISTED || reason == NavBlockReason.WORD) {
            actions.append(
                link(
                    "safeweb://unlock?cmd=review&host=$encodedHost&u=$encodedUrl",
                    t("Check this site again", "افحص الموقع ده تاني")
                )
            )
        }
        actions.append(link("safeweb://back", t("Go back", "رجوع")))

        // The wait is the one thing on this page that changes on its own, so it ticks. The
        // number is written once as a starting point and the timer rewrites it every second,
        // then reloads the page when it reaches zero: the reload is the request that opens the
        // site, so he does not have to go back and come again. The meta refresh stays as a
        // fallback for a phone with JavaScript turned off, where the timer cannot run.
        val refresh = if (countdownMs > 0) "<meta http-equiv=\"refresh\" content=\"60\">" else ""
        val timer = if (countdownMs > 0) timerJs() else ""
        val warning = if (tampered) {
            "<p class=\"warn\">" + t(
                "The lock file has been edited or replaced. The strictest values were kept.",
                "ملف القفل اتعدل أو اتستبدل، واتمسك بأشد القيم."
            ) + "</p>"
        } else ""

        return """<!DOCTYPE html>
<html${langAttr()}><head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
$refresh
<title>${t("Blocked", "محجوب")}</title>
<style>
  :root {
    --surface:#FCFAF6; --surface-low:#F7F4EE; --surface-c:#F2EEE7; --surface-ch:#ECE8E0;
    --on-surface:#1C1B17; --on-variant:#4C4A42; --outline:#7C796E; --outline-v:#D9D4C8;
    --primary:#2E5D4C; --on-primary:#FFFFFF; --primary-c:#C9E8D8; --on-primary-c:#0A2B20;
    --warning:#8A5A12; --error:#B3261E;
    color-scheme: light;
  }
  @media (prefers-color-scheme: dark) {
    :root {
      --surface:#121311; --surface-low:#191A17; --surface-c:#1D1E1B; --surface-ch:#282925;
      --on-surface:#E6E3DA; --on-variant:#C4C0B4; --outline:#8F8B7F; --outline-v:#3F403A;
      --primary:#9BD1B7; --on-primary:#00382A; --primary-c:#16473A; --on-primary-c:#B8EDD3;
      --warning:#E7C078; --error:#FFB4AB;
      color-scheme: dark;
    }
  }
  body { margin:0; min-height:100vh; display:flex; align-items:center; justify-content:center;
         background:var(--surface); color:var(--on-surface);
  @font-face { font-family:"IBM Plex Sans Arabic"; font-weight:400; font-display:swap;
    src:url("https://appassets.androidplatform.net/assets/fonts/IBMPlexSansArabic-Regular.ttf") format("truetype"); }
  @font-face { font-family:"IBM Plex Sans Arabic"; font-weight:500; font-display:swap;
    src:url("https://appassets.androidplatform.net/assets/fonts/IBMPlexSansArabic-Medium.ttf") format("truetype"); }
  @font-face { font-family:"IBM Plex Sans Arabic"; font-weight:600 700; font-display:swap;
    src:url("https://appassets.androidplatform.net/assets/fonts/IBMPlexSansArabic-SemiBold.ttf") format("truetype"); }
         font-family:"IBM Plex Sans Arabic","Noto Sans Arabic",system-ui,-apple-system,"Segoe UI",Roboto,Tahoma,sans-serif; }
  main { width:100%; max-width:34rem; padding:2rem 1.5rem; }
  h1 { font-size:24px; line-height:34px; font-weight:600; margin:0 0 12px; }
  .host { font-family:ui-monospace,SFMono-Regular,Menlo,monospace; font-size:13px; line-height:20px;
          background:var(--surface-ch); border:1px solid var(--outline-v); border-radius:8px;
          padding:8px 12px; word-break:break-all; color:var(--on-variant); margin-bottom:20px; }
  p { font-size:14px; line-height:23px; color:var(--on-variant); margin:0 0 20px; }
  a { display:block; padding:14px 16px; margin:8px 0; border-radius:12px;
      border:1px solid var(--outline-v); background:var(--surface-c); color:var(--on-surface);
      text-decoration:none; font-size:14px; line-height:20px; font-weight:600; }
  a:active { background:var(--surface-ch); }
  a.primary { background:var(--primary); border-color:var(--primary); color:var(--on-primary); }
  .wait { padding:14px 16px; margin:8px 0; border-radius:12px; border:1px solid var(--outline-v);
          background:var(--surface-c); color:var(--warning); font-size:14px; line-height:20px;
          font-variant-numeric:tabular-nums; }
  .warn { color:var(--error); font-size:12px; line-height:19px; }
  .note { color:var(--on-variant); font-size:13px; line-height:20px; margin:12px 0; }
  footer { margin-top:24px; color:var(--outline); font-size:11px; line-height:16px; }
</style></head>
<body><main>
  <h1>$headline</h1>
  <div class="host">$safeHost</div>
  <p>$text</p>
  $warning
  $actions
  <footer>SafeWeb &middot; ${t("block list", "قائمة الحجب")} ${escape(DomainPolicy.stamp())}</footer>
</main>
$timer
</body></html>"""
    }

    /**
     * Counts the wait down on the page itself. One second steps, and at zero the page reloads:
     * that reload is the request that opens the site once the wait has run out.
     */
    /**
     * A JavaScript string literal. Written here rather than taken from org.json: that class is a
     * stub in local unit tests, so using it made every block-page test throw before it could
     * assert anything.
     */

    /** The date a wait of [days] days ends, in the words the page uses. */
    private fun opensOn(days: Int): String = java.text.SimpleDateFormat(
        "d MMM", java.util.Locale.US,
    ).format(java.util.Date(System.currentTimeMillis() + days * 86_400_000L))

    /**
     * The not-listed page's own words, built from the routes that are actually offered.
     *
     * The page used to describe a password route whether or not a password existed, which told
     * him to do something the page did not offer. It now says only what is on it.
     */
    private fun notListedText(hasPassword: Boolean, waitDays: Int): String {
        val pass = if (hasPassword) {
            t("the password opens it for good", "كلمة السر بتفتحه نهائي")
        } else ""
        val wait = if (waitDays > 0) {
            t(
                "or wait $waitDays days and it opens by itself on ${opensOn(waitDays)}",
                "أو استنى $waitDays يوم وهيفتح لوحده في ${opensOn(waitDays)}",
            )
        } else ""
        return when {
            pass.isNotEmpty() && wait.isNotEmpty() -> t(
                "This site is not on the known list. Two ways past it: $pass, $wait.",
                "الموقع ده مش في قايمة المعروف. فيه طريقين: $pass، $wait.",
            )
            pass.isNotEmpty() -> t(
                "This site is not on the known list. One way past it: $pass.",
                "الموقع ده مش في قايمة المعروف. فيه طريق واحد: $pass.",
            )
            wait.isNotEmpty() -> t(
                "This site is not on the known list. One way past it: $wait.",
                "الموقع ده مش في قايمة المعروف. فيه طريق واحد: $wait.",
            )
            else -> t(
                "This site is not on the known list, and no way past it is set up yet. Set a " +
                        "password or a countdown period in Settings, Parental controls.",
                "الموقع ده مش في قايمة المعروف، ومفيش طريق للعدى لسه. سجّل كلمة سر أو مدة " +
                        "العد التنازلي من الإعدادات، الرقابة الأبوية.",
            )
        }
    }

    private fun jsString(value: String): String {
        val out = StringBuilder(value.length + 2)
        out.append('"')
        for (c in value) {
            when (c) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                '<' -> out.append("\\u003c")
                else -> out.append(c)
            }
        }
        out.append('"')
        return out.toString()
    }

    private fun timerJs(): String = """<script>
(function(){
  var el = document.getElementById('sw-wait');
  if (!el) return;
  var end = Date.now() + Number(el.getAttribute('data-ms') || 0);
  var prefix = ${jsString(t("Opens in ", "بيفتح بعد "))};
  function two(n) { return (n < 10 ? '0' : '') + n; }
  function show(ms) {
    var s = Math.ceil(ms / 1000);
    var d = Math.floor(s / 86400); s -= d * 86400;
    var h = Math.floor(s / 3600); s -= h * 3600;
    var m = Math.floor(s / 60); s -= m * 60;
    if (d > 0) return d + 'd ' + two(h) + ':' + two(m);
    if (h > 0) return h + ':' + two(m) + ':' + two(s);
    return m + ':' + two(s);
  }
  function tick() {
    var left = end - Date.now();
    if (left <= 0) { el.textContent = prefix + '0:00'; location.reload(); return; }
    el.textContent = prefix + show(left);
    setTimeout(tick, 1000);
  }
  tick();
})();
</script>"""

    /** Shown instead of a search that would have switched SafeSearch off. */
    fun safeSearchPage(fixedUrl: String): String {
        val safe = escape(fixedUrl)
        return """<!DOCTYPE html>
<html${langAttr()}><head>
<meta charset="utf-8">
<meta http-equiv="refresh" content="0; url=$safe">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>${t("SafeSearch", "البحث الآمن")}</title>
<style>
  :root { color-scheme: dark; }
  body { margin:0; min-height:100vh; display:flex; align-items:center; justify-content:center;
         background:#14161a; color:#e7e9ee; font-family:system-ui,-apple-system,"Segoe UI",Roboto,"Noto Naskh Arabic",Tahoma,sans-serif; }
  main { max-width:34rem; padding:2rem 1.5rem; }
  a { color:#8ab4f8; }
  @media (prefers-color-scheme: light) {
    :root { color-scheme: light; }
    body { background:#f6f7f9; color:#16181d; }
    a { color:#1a56b3; }
  }
</style></head>
<body><main>
  <p>${t(
            "That link switched SafeSearch off. Loading the same search with it back on.",
            "الرابط ده كان بيطفي البحث الآمن. بنحمل نفس البحث والبحث الآمن شغال."
        )}</p>
  <p><a href="$safe">${t("Continue", "متابعة")}</a></p>
</main></body></html>"""
    }

    /**
     * A notice over the page he is on, for a tapped link to a site that will not open.
     *
     * The full block page is for a typed address, the first page, and a reload: those are
     * him asking for that site. A tap on a link inside a page he is reading is not, so it
     * gets a card at the bottom that says what happened and offers the full page if he
     * wants the reasons. The card lives in a shadow root so the page's own CSS cannot
     * restyle it or hide it.
     */
    fun noticeJs(host: String, url: String, reason: NavBlockReason): String {
        val html = noticeHtml(host, url, reason)
        val quoted = org.json.JSONObject.quote(html)
        return "(function(){try{" +
                "var old=document.getElementById('safeweb-notice');if(old&&old.remove){old.remove();}" +
                "var w=document.createElement('div');w.id='safeweb-notice';" +
                "w.style.cssText='all:initial;position:fixed;left:0;right:0;bottom:0;z-index:2147483647;';" +
                "var root=w;try{if(w.attachShadow){root=w.attachShadow({mode:'open'});}}catch(e){}" +
                "root.innerHTML=$quoted;" +
                "(document.documentElement||document.body).appendChild(w);" +
                "}catch(e){}})()"
    }

    private fun noticeHtml(host: String, url: String, reason: NavBlockReason): String {
        val title = when (reason) {
            NavBlockReason.HARD_BLOCKED, NavBlockReason.ADULT_NAME, NavBlockReason.RANDOM_SUBDOMAIN,
            NavBlockReason.BAIT_WORD -> t("Blocked for good", "محجوب نهائي")
            NavBlockReason.PROXY, NavBlockReason.SHELL, NavBlockReason.OBJECT_STORAGE ->
                t("Closed", "اتقفل")
            NavBlockReason.SHARED_HOSTING -> t("Shared hosting", "استضافة مشتركة")
            NavBlockReason.SCHEME -> t("Not a web page", "مش صفحة ويب")
            else -> t("Not allowed", "مش مسموح")
        }
        val line = when (reason) {
            NavBlockReason.HARD_BLOCKED -> t("This site is on the hard-block list.", "الموقع ده في قائمة الحجب الصارم.")
            NavBlockReason.ADULT_NAME -> t("This address is named like adult content.", "العنوان ده شكله محتوى للبالغين.")
            NavBlockReason.RANDOM_SUBDOMAIN -> t("This address is a random name in front of an unlisted site.", "العنوان ده اسم عشوائي قدام موقع مش مدرج.")
            NavBlockReason.PROXY -> t("This address fetches pages from somewhere else.", "العنوان ده بيجيب الصفحات من مكان تاني.")
            NavBlockReason.SHELL -> t("This page was made somewhere else.", "الصفحة دي اتعملت في مكان تاني.")
            NavBlockReason.OBJECT_STORAGE -> t("This page is served from file storage.", "الصفحة دي بتتحمّل من تخزين ملفات.")
            NavBlockReason.BAIT_WORD -> t("This address has a bait word in front of an unknown domain.", "العنوان ده فيه كلمة طعم قدام دومين مش معروف.")
            NavBlockReason.SHARED_HOSTING -> t("Anyone can publish under this domain.", "أي حد يقدر ينشر تحت الدومين ده.")
            NavBlockReason.SCHEME -> t("This link does not open a web page, and SafeWeb does not hand it to another app.", "الرابط ده مش صفحة ويب، و SafeWeb مش بيسلمه لتطبيق تاني.")
            NavBlockReason.WORD -> t("The page contains a blocked word.", "الصفحة فيها كلمة ممنوعة.")
            else -> t("This site is not on the allowlist.", "الموقع ده مش في قائمة المسموح.")
        }
        val safeHost = escape(host)
        val details = "safeweb://details?u=" + encode(url)
        val rtl = if (arabic()) "direction:rtl;" else ""
        return """<style>
  @font-face { font-family:"IBM Plex Sans Arabic"; font-weight:400; font-display:swap;
    src:url("https://appassets.androidplatform.net/assets/fonts/IBMPlexSansArabic-Regular.ttf") format("truetype"); }
  @font-face { font-family:"IBM Plex Sans Arabic"; font-weight:500; font-display:swap;
    src:url("https://appassets.androidplatform.net/assets/fonts/IBMPlexSansArabic-Medium.ttf") format("truetype"); }
  @font-face { font-family:"IBM Plex Sans Arabic"; font-weight:600 700; font-display:swap;
    src:url("https://appassets.androidplatform.net/assets/fonts/IBMPlexSansArabic-SemiBold.ttf") format("truetype"); }
  .card { $rtl --surface-c:#1D1E1B; --surface-ch:#282925; --on-surface:#E6E3DA; --on-variant:#C4C0B4;
          --outline-v:#3F403A; --primary:#9BD1B7; --on-primary:#00382A;
          margin:0; padding:16px 18px calc(16px + env(safe-area-inset-bottom,0px)) 18px;
          background:var(--surface-c); color:var(--on-surface);
          border-top:1px solid var(--outline-v);
          font-family:"IBM Plex Sans Arabic","Noto Sans Arabic",system-ui,-apple-system,Roboto,Tahoma,sans-serif;
          box-shadow:0 -6px 24px rgba(0,0,0,.35); }
  .t { font-size:15px; line-height:22px; font-weight:600; margin:0 0 6px; unicode-bidi:plaintext; }
  .h { font-family:ui-monospace,Menlo,monospace; font-size:12px; line-height:18px;
       color:var(--on-variant); margin:0 0 10px; word-break:break-all; unicode-bidi:plaintext; }
  .l { font-size:13px; line-height:21px; color:var(--on-variant); margin:0 0 14px;
       unicode-bidi:plaintext; }
  .row { display:flex; gap:8px; }
  a { flex:1; text-align:center; padding:12px; border-radius:12px; text-decoration:none;
      font-size:14px; line-height:20px; font-weight:600;
      border:1px solid var(--outline-v); color:var(--on-surface); background:var(--surface-ch); }
  a.p { background:var(--primary); color:var(--on-primary); border-color:var(--primary); }
  @media (prefers-color-scheme: light) {
    .card { --surface-c:#F2EEE7; --surface-ch:#ECE8E0; --on-surface:#1C1B17; --on-variant:#4C4A42;
            --outline-v:#D9D4C8; --primary:#2E5D4C; --on-primary:#FFFFFF;
            box-shadow:0 -6px 20px rgba(0,0,0,.10); }
  }
</style>
<div class="card">
  <p class="t" dir="auto">${escape(title)}</p>
  <p class="h" dir="ltr">$safeHost</p>
  <p class="l" dir="auto">${escape(line)}</p>
  <div class="row">
    <a class="p" href="${escape(details)}">${escape(t("Why", "ليه"))}</a>
    <a href="safeweb://dismiss">${escape(t("Close", "إغلاق"))}</a>
  </div>
</div>"""
    }

    private fun duration(ms: Long): String {

        val totalMinutes = ms / 60_000
        val days = totalMinutes / 1440
        val hours = (totalMinutes % 1440) / 60
        val minutes = totalMinutes % 60
        if (arabic()) {
            return when {
                days > 0 -> "${arCount(days.toInt(), "يوم", "يومين", "أيام", "يوم")} " +
                        arCount(hours.toInt(), "ساعة", "ساعتين", "ساعات", "ساعة")
                hours > 0 -> "${arCount(hours.toInt(), "ساعة", "ساعتين", "ساعات", "ساعة")} " +
                        arCount(minutes.toInt(), "دقيقة", "دقيقتين", "دقايق", "دقيقة")
                else -> arCount(minutes.toInt(), "دقيقة", "دقيقتين", "دقايق", "دقيقة")
            }
        }
        return when {
            days > 0 -> "${days}d ${hours}h ${minutes}m"
            hours > 0 -> "${hours}h ${minutes}m"
            else -> "${minutes}m"
        }
    }

    private fun humanMinutes(minutes: Int): String {
        if (arabic()) {
            return when {
                minutes >= 1440 -> arCount(minutes / 1440, "يوم", "يومين", "أيام", "يوم")
                minutes >= 60 && minutes % 60 == 0 ->
                    arCount(minutes / 60, "ساعة", "ساعتين", "ساعات", "ساعة")
                else -> arCount(minutes, "دقيقة", "دقيقتين", "دقايق", "دقيقة")
            }
        }
        return when {
            minutes % 1440 == 0 && minutes >= 1440 -> "${minutes / 1440} days"
            minutes >= 60 && minutes % 60 == 0 -> "${minutes / 60} hours"
            else -> "$minutes minutes"
        }
    }

    /** Arabic counts: one, two, a few (3 to 10) and the rest each take a different form. */
    private fun arCount(n: Int, one: String, two: String, few: String, many: String): String = when {
        n == 1 -> one
        n == 2 -> two
        n in 3..10 -> "$n $few"
        else -> "$n $many"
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

package com.safeweb.browser.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderExtractorTest {

    private val englishArticle = """
        <!DOCTYPE html>
        <html lang="en">
        <head>
          <title>The Long Road Home | Example News</title>
          <meta property="og:title" content="The Long Road Home">
          <meta property="og:site_name" content="Example News">
          <meta name="author" content="Jane Writer">
        </head>
        <body>
          <header class="site-header"><nav>
            <a href="/a">Home</a><a href="/b">Politics</a><a href="/c">Sport</a>
          </nav></header>
          <div class="sidebar">
            <p>Subscribe to our newsletter for daily updates and offers.</p>
            <a href="/subscribe">Subscribe now and save fifty percent today</a>
          </div>
          <article class="article-body">
            <h1>The Long Road Home</h1>
            <p>The road home was longer than anyone remembered, winding through villages
               that had changed their names twice since the travellers last passed this way,
               and every milestone seemed to ask a question nobody wanted to answer.</p>
            <p>By the second evening the party had stopped counting the miles. What mattered
               was the light, the way it fell across the fields, and the quiet certainty
               that the last hill, whenever it came, would be climbed together.</p>
            <figure>
              <img src="/images/road.jpg" alt="The road at dusk" onerror="alert(1)">
              <figcaption>The road at dusk, photographed last spring.</figcaption>
            </figure>
            <p>When they finally saw the town below them, nobody cheered. They simply
               walked a little faster, the way people do when a long story is about to
               end well, and the lamps were already lit in the windows.</p>
            <p>Read <a href="/related-story">the earlier chapter</a> or
               <a href="javascript:alert(1)">this trap</a> for more.</p>
            <script>alert('xss')</script>
          </article>
          <footer class="site-footer"><p>Copyright Example News. All rights reserved.</p></footer>
        </body>
        </html>
    """.trimIndent()

    @Test
    fun extractsTheArticleAndLeavesTheChromeBehind() {
        val article = ReaderExtractor.extract(
            englishArticle, "https://example.com/news/long-road"
        )
        assertNotNull(article)
        article!!
        assertEquals("The Long Road Home", article.title)
        assertEquals("Jane Writer", article.byline)
        assertEquals("Example News", article.siteName)
        assertEquals("ltr", article.dir)
        assertTrue(article.contentHtml.contains("longer than anyone remembered"))
        assertTrue(article.contentHtml.contains("lamps were already lit"))
        assertFalse(article.contentHtml.contains("Subscribe"))
        assertFalse(article.contentHtml.contains("Copyright"))
        assertFalse(article.contentHtml.contains("Politics"))
    }

    @Test
    fun sanitizesScriptsHandlersAndDangerousLinks() {
        val article = ReaderExtractor.extract(
            englishArticle, "https://example.com/news/long-road"
        )!!
        assertFalse(article.contentHtml.contains("script"))
        assertFalse(article.contentHtml.contains("onerror"))
        assertFalse(article.contentHtml.contains("javascript:"))
        // The trap link is unwrapped to plain text, the real link is resolved absolute.
        assertTrue(article.contentHtml.contains("this trap"))
        assertTrue(article.contentHtml.contains("https://example.com/related-story"))
    }

    @Test
    fun imagesAreKeptResolvedAndLazy() {
        val article = ReaderExtractor.extract(
            englishArticle, "https://example.com/news/long-road"
        )!!
        assertTrue(article.contentHtml.contains("https://example.com/images/road.jpg"))
        assertTrue(article.contentHtml.contains("loading=\"lazy\""))
        assertTrue(article.contentHtml.contains("The road at dusk"))
    }

    @Test
    fun arabicArticleReadsRightToLeft() {
        val arabic = """
            <!DOCTYPE html>
            <html lang="ar" dir="rtl">
            <head><title>الطريق الطويل إلى البيت</title></head>
            <body>
              <nav><a href="/">الرئيسية</a><a href="/news">الأخبار</a></nav>
              <div class="article-content">
                <h1>الطريق الطويل إلى البيت</h1>
                <p>كان الطريق إلى البيت أطول مما تذكّره أي واحد منهم، يمرّ بقرى تغيّرت
                   أسماؤها مرتين منذ آخر مرة مرّوا من هنا، وكل علامة على الطريق بدت
                   وكأنها تسأل سؤالاً لا يريد أحد أن يجيب عنه.</p>
                <p>وفي المساء الثاني توقّفوا عن عدّ الأميال. ما كان يهمّ هو الضوء،
                   وكيف يسقط على الحقول، واليقين الهادئ بأن التل الأخير، متى جاء،
                   سيُصعد معاً كما بدأ الطريق معاً.</p>
                <p>وعندما رأوا البلدة أخيراً تحتهم، لم يهتف أحد. مشوا فقط بسرعة أكبر
                   قليلاً، كما يفعل الناس حين تقترب حكاية طويلة من نهاية طيبة،
                   وكانت المصابيح مضاءة في النوافذ بالفعل.</p>
              </div>
            </body>
            </html>
        """.trimIndent()
        val article = ReaderExtractor.extract(arabic, "https://example.com/ar/story")
        assertNotNull(article)
        article!!
        assertEquals("rtl", article.dir)
        assertEquals("ar", article.lang)
        assertTrue(article.contentHtml.contains("الطريق إلى البيت"))

        val rendered = ReaderExtractor.renderHtml(
            article, ReaderExtractor.Theme.LIGHT, ReaderExtractor.DEFAULT_FONT_INDEX
        )
        assertTrue(rendered.contains("dir=\"rtl\""))
    }

    @Test
    fun arabicWithoutDeclaredDirectionIsStillRtl() {
        val ratio = ReaderExtractor.rtlLetterRatio("هذا نص عربي طويل للقراءة والاختبار")
        assertTrue(ratio > 0.9)
        assertEquals(0.0, ReaderExtractor.rtlLetterRatio("plain english text"), 0.001)
    }

    @Test
    fun aLinkFarmIsNotAnArticle() {
        val index = """
            <html><head><title>Index</title></head><body>
            <div class="content">
              <p><a href="/1">First story headline here</a></p>
              <p><a href="/2">Second story headline here</a></p>
              <p><a href="/3">Third story headline here</a></p>
              <p><a href="/4">Fourth story headline here</a></p>
            </div>
            </body></html>
        """.trimIndent()
        assertNull(ReaderExtractor.extract(index, "https://example.com/"))
    }

    @Test
    fun aSparsePageIsNotAnArticle() {
        val sparse = """
            <html><head><title>Hi</title></head><body>
            <article><p>Short note.</p></article>
            </body></html>
        """.trimIndent()
        assertNull(ReaderExtractor.extract(sparse, "https://example.com/note"))
        assertNull(ReaderExtractor.extract("", "https://example.com/"))
    }

    @Test
    fun themesAndFontSizesRender() {
        val article = ReaderExtractor.extract(
            englishArticle, "https://example.com/news/long-road"
        )!!
        for (theme in ReaderExtractor.Theme.values()) {
            val html = ReaderExtractor.renderHtml(article, theme, 2)
            assertTrue(html.contains("The Long Road Home"))
            assertTrue(html.contains("font-size: 20px"))
        }
        val bigger = ReaderExtractor.renderHtml(article, ReaderExtractor.Theme.DARK, 4)
        assertTrue(bigger.contains("font-size: 25px"))
        assertTrue(bigger.contains("#121212"))
        val sepia = ReaderExtractor.renderHtml(article, ReaderExtractor.Theme.SEPIA, 0)
        assertTrue(sepia.contains("#f4ecd8"))
        assertEquals(
            ReaderExtractor.Theme.DARK,
            ReaderExtractor.Theme.LIGHT.next()
        )
        assertEquals(
            ReaderExtractor.Theme.LIGHT,
            ReaderExtractor.Theme.fromId("nonsense")
        )
    }

    @Test
    fun articleSurvivesTheCacheFileRoundTrip() {
        val article = ReaderExtractor.extract(
            englishArticle, "https://example.com/news/long-road"
        )!!
        val restored = ReaderExtractor.Article.fromJson(article.toJson())
        assertEquals(article.title, restored.title)
        assertEquals(article.byline, restored.byline)
        assertEquals(article.dir, restored.dir)
        assertEquals(article.contentHtml, restored.contentHtml)
        assertEquals(article.sourceUrl, restored.sourceUrl)
    }
}

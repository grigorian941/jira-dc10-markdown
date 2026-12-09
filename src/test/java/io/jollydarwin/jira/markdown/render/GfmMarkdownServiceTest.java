package io.jollydarwin.jira.markdown.render;

import com.atlassian.jira.issue.Issue;
import com.atlassian.jira.issue.RendererManager;
import com.atlassian.jira.issue.attachment.Attachment;
import com.atlassian.jira.issue.fields.renderer.IssueRenderContext;
import com.atlassian.jira.issue.fields.renderer.JiraRendererPlugin;
import com.atlassian.sal.api.ApplicationProperties;
import com.atlassian.sal.api.UrlMode;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.sql.Timestamp;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class GfmMarkdownServiceTest {

    @Mock
    private RendererManager rendererManager;

    @Mock
    private ApplicationProperties applicationProperties;

    @Test
    void rendersGfmTablesStrikethroughTaskListsAutolinkSoftbreakAndCode() {
        GfmMarkdownService service = new GfmMarkdownService();
        String md = """
                Line 1
                Line 2

                ~~deprecated~~ and https://example.com/docs

                | Name | Count |
                | :--- | ---: |
                | Alpha | 42 |

                - [x] Done task
                - [ ] Open task

                ```java
                System.out.println("ok");
                ```
                """;

        String html = service.render(md);
        Document doc = Jsoup.parseBodyFragment(html);

        assertTrue(html.contains("Line 1<br"), "Softbreak should render <br>");
        assertEquals("deprecated", doc.selectFirst("del").text());
        assertEquals("https://example.com/docs", doc.selectFirst("a").attr("href"));

        assertNotNull(doc.selectFirst("table"));
        assertEquals("left", doc.select("th").get(0).attr("align"));
        assertEquals("right", doc.select("th").get(1).attr("align"));
        assertEquals("42", doc.select("td").get(1).text());

        Elements checkboxes = doc.select("input[type=checkbox]");
        assertEquals(2, checkboxes.size());
        assertTrue(checkboxes.get(0).hasAttr("checked"));
        assertTrue(checkboxes.get(0).hasAttr("disabled"));
        assertFalse(checkboxes.get(1).hasAttr("checked"));
        assertTrue(checkboxes.get(1).hasAttr("disabled"));

        Element code = doc.selectFirst("pre > code.language-java");
        assertNotNull(code);
        assertTrue(code.text().contains("System.out.println(\"ok\");"));
    }

    @Test
    void parsesInlineImageSizesAndCleansAltText() {
        GfmMarkdownService service = new GfmMarkdownService();
        String md = """
                ![Arch diagram|width=500](https://cdn.example.com/arch.png)
                ![Short|320](https://cdn.example.com/short.png)
                ![Box|640x480](https://cdn.example.com/box.png)
                """;

        String html = service.render(md);
        Elements imgs = Jsoup.parseBodyFragment(html).select("img");
        assertEquals(3, imgs.size());

        Element first = imgs.get(0);
        assertEquals("Arch diagram", first.attr("alt"));
        assertEquals("500", first.attr("width"));
        assertEquals("max-width: 500px; height: auto;", first.attr("style"));
        assertTrue(first.hasClass("gfm-inline-image"));

        Element second = imgs.get(1);
        assertEquals("Short", second.attr("alt"));
        assertEquals("320", second.attr("width"));
        assertEquals("max-width: 320px; height: auto;", second.attr("style"));

        Element third = imgs.get(2);
        assertEquals("Box", third.attr("alt"));
        assertEquals("640", third.attr("width"));
        assertEquals("480", third.attr("height"));
        assertEquals("max-width: 640px; max-height: 480px; height: auto;", third.attr("style"));
    }

    @Test
    void resolvesLocalAttachmentsCaseInsensitivelyPickingNewestAndHandlesJiraWikiImageSyntax() {
        when(applicationProperties.getBaseUrl(UrlMode.RELATIVE)).thenReturn("/jira");

        Issue issue = mock(Issue.class);
        Attachment older = mock(Attachment.class);
        when(older.getFilename()).thenReturn("paste.png");
        when(older.getCreated()).thenReturn(Timestamp.valueOf("2026-01-01 10:00:00"));

        Attachment newer = mock(Attachment.class);
        when(newer.getId()).thenReturn(205L);
        when(newer.getFilename()).thenReturn("Paste.PNG");
        when(newer.getCreated()).thenReturn(Timestamp.valueOf("2026-02-01 10:00:00"));

        Attachment withSpace = mock(Attachment.class);
        when(withSpace.getId()).thenReturn(310L);
        when(withSpace.getFilename()).thenReturn("my shot.png");

        when(issue.getAttachments()).thenReturn(List.of(older, newer, withSpace));

        IssueRenderContext context = new IssueRenderContext(null);
        context.addParam(JiraAstTransformer.ISSUE_CONTEXT_KEY, issue);

        GfmMarkdownService service = new GfmMarkdownService(rendererManager, applicationProperties);
        String md = """
                ![Screen|width=500](paste.png)
                !paste.png|thumbnail!
                !my shot.png|width=400!
                !missing.png!
                Notice !important! stays text.
                """;

        String html = service.render(md, context);
        Document doc = Jsoup.parseBodyFragment(html);
        Elements imgs = doc.select("img");
        assertEquals(4, imgs.size());

        assertEquals("/jira/secure/attachment/205/Paste.PNG", imgs.get(0).attr("src"));
        assertEquals("500", imgs.get(0).attr("width"));
        assertFalse(imgs.get(0).hasAttr("data-attachment-name"));

        assertEquals("/jira/secure/attachment/205/Paste.PNG", imgs.get(1).attr("src"));
        assertTrue(imgs.get(1).hasClass("gfm-inline-image"));
        assertTrue(imgs.get(1).hasClass("gfm-thumbnail"));
        assertFalse(imgs.get(1).attr("style").contains("200px"), "Legacy |thumbnail! images must expand to full container width");

        assertEquals("/jira/secure/attachment/310/my%20shot.png", imgs.get(2).attr("src"));
        assertEquals("400", imgs.get(2).attr("width"));

        assertEquals("missing.png", imgs.get(3).attr("src"));
        assertEquals("missing.png", imgs.get(3).attr("data-attachment-name"));

        assertTrue(doc.text().contains("Notice !important! stays text."));

        // Also verify Markdown links to non-image attachments (used by @@ attachment picker)
        Attachment pdf = mock(Attachment.class);
        when(pdf.getId()).thenReturn(412L);
        when(pdf.getFilename()).thenReturn("spec v2.pdf");
        when(issue.getAttachments()).thenReturn(List.of(older, newer, withSpace, pdf));

        String linkHtml = service.render("[spec v2.pdf](spec%20v2.pdf)", context);
        Element pdfLink = Jsoup.parseBodyFragment(linkHtml).selectFirst("a");
        assertNotNull(pdfLink);
        assertEquals("/jira/secure/attachment/412/spec%20v2.pdf", pdfLink.attr("href"));
    }

    @Test
    void leavesCodeBlocksInlineCodeAndExistingLinksUntouchedWhileLinkingMentionsAndIssueKeys() {
        when(applicationProperties.getBaseUrl(UrlMode.RELATIVE)).thenReturn("/jira");
        JiraRendererPlugin wikiRenderer = mock(JiraRendererPlugin.class);
        when(rendererManager.getRendererForType(JiraAstTransformer.WIKI_RENDERER_TYPE)).thenReturn(wikiRenderer);
        when(wikiRenderer.render(eq("[~jdoe]"), any(IssueRenderContext.class)))
                .thenReturn("<p><a class=\"user-hover\" rel=\"jdoe\" href=\"/jira/secure/ViewProfile.jspa?name=jdoe\">John Doe</a></p>");

        GfmMarkdownService service = new GfmMarkdownService(rendererManager, applicationProperties);
        String md = """
                Assigned to [~jdoe] for PROJ-123 and SUB_TEAM-45.
                Inline `[~jdoe] PROJ-999 !paste.png!` stays literal.
                Existing [ticket PROJ-777](https://tracker.example.com/PROJ-777) and https://jira.example.com/browse/PROJ-888 stay single links.
                Raw <a href="/jira/browse/PROJ-555">PROJ-555</a> stays single link.

                ```bash
                echo "[~jdoe] PROJ-321 !paste.png!"
                ```
                """;

        String html = service.render(md, new IssueRenderContext(null));
        Document doc = Jsoup.parseBodyFragment(html);

        Element mention = doc.selectFirst("a.user-hover");
        assertNotNull(mention);
        assertEquals("/jira/secure/ViewProfile.jspa?name=jdoe", mention.attr("href"));
        assertEquals("John Doe", mention.text());

        Elements issueLinks = doc.select("a.issue-link");
        assertEquals(2, issueLinks.size());
        assertEquals("/jira/browse/PROJ-123", issueLinks.get(0).attr("href"));
        assertEquals("PROJ-123", issueLinks.get(0).attr("data-issue-key"));
        assertEquals("/jira/browse/SUB_TEAM-45", issueLinks.get(1).attr("href"));

        assertEquals("[~jdoe] PROJ-999 !paste.png!", doc.selectFirst("p > code").text());
        assertTrue(doc.selectFirst("pre > code").text().contains("[~jdoe] PROJ-321 !paste.png!"));

        // Verify no nested anchors were produced
        assertEquals(0, doc.select("a a").size());
        assertEquals(1, doc.select("a[href=https://tracker.example.com/PROJ-777]").size());
        assertEquals(1, doc.select("a[href=https://jira.example.com/browse/PROJ-888]").size());
        assertEquals(1, doc.select("a[href=/jira/browse/PROJ-555]").size());
    }

    @Test
    void fallsBackToProfileLinkWhenWikiRendererUnavailable() {
        when(applicationProperties.getBaseUrl(UrlMode.RELATIVE)).thenReturn("/");
        GfmMarkdownService service = new GfmMarkdownService(null, applicationProperties);

        String html = service.render("Ping [~alice.smith] on CORE-10");
        Document doc = Jsoup.parseBodyFragment(html);

        Element mention = doc.selectFirst("a.user-hover");
        assertNotNull(mention);
        assertEquals("/secure/ViewProfile.jspa?name=alice.smith", mention.attr("href"));
        assertEquals("alice.smith", mention.attr("rel"));
        assertEquals("@alice.smith", mention.text());

        Element issueLink = doc.selectFirst("a.issue-link");
        assertNotNull(issueLink);
        assertEquals("/browse/CORE-10", issueLink.attr("href"));
    }

    @Test
    void blocksXssVectorsWhilePreservingSafeJiraRelativeLinks() {
        GfmMarkdownService service = new GfmMarkdownService();
        String xssMarkdown = """
                <script>alert('xss')</script>

                <svg onload="alert(1)"></svg>

                <iframe src="https://evil.example"></iframe>

                <img src="https://example.com/ok.png" onerror="alert(1)" style="position:fixed;background:url(javascript:alert(1))">

                <img src="javascript:alert(1)" alt="bad">

                [js](javascript:alert(1))
                [JS](JaVaScRiPt:alert(1))
                [vb](vbscript:msgbox(1))
                [data](<data:text/html,alert(1)>)
                <a href="data:text/html,<script>alert(1)</script>">rawdata</a>
                ![badimg](javascript:alert(1))

                <input type="text" value="phish">

                <input type="checkbox" onclick="alert(1)">

                Safe link PROJ-1 and [local](/secure/attachment/1/file.png)
                """;

        String html = service.render(xssMarkdown);
        String lower = html.toLowerCase();

        assertFalse(lower.contains("<script"));
        assertFalse(lower.contains("<svg"));
        assertFalse(lower.contains("<iframe"));
        assertFalse(lower.contains("onerror"));
        assertFalse(lower.contains("onload"));
        assertFalse(lower.contains("onclick"));
        assertFalse(lower.contains("javascript:"), () -> "Unexpected javascript: in HTML: " + html);
        assertFalse(lower.contains("vbscript:"), () -> "Unexpected vbscript: in HTML: " + html);
        assertFalse(lower.contains("data:text/html"), () -> "Unexpected data:text/html in HTML: " + html);
        assertFalse(lower.contains("position:fixed"), () -> "Unexpected position:fixed in HTML: " + html);
        assertFalse(lower.contains("type=\"text\""), () -> "Unexpected type=text in HTML: " + html);

        Document doc = Jsoup.parseBodyFragment(html);
        Element safeCheckbox = doc.selectFirst("input[type=checkbox]");
        assertNotNull(safeCheckbox);
        assertTrue(safeCheckbox.hasAttr("disabled"));

        assertNotNull(doc.selectFirst("a[href=/browse/PROJ-1]"));
        assertNotNull(doc.selectFirst("a[href=/secure/attachment/1/file.png]"));
        assertNotNull(doc.selectFirst("img[src=https://example.com/ok.png]"));
    }

    @Test
    void rendersConcurrentlyWithoutCrossThreadStateLeakage() throws Exception {
        GfmMarkdownService service = new GfmMarkdownService();
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Callable<String>> tasks = java.util.stream.IntStream.range(0, 20)
                    .mapToObj(i -> (Callable<String>) () -> {
                        Issue issue = mock(Issue.class);
                        Attachment att = mock(Attachment.class);
                        when(att.getId()).thenReturn(1000L + i);
                        when(att.getFilename()).thenReturn("img-" + i + ".png");
                        when(issue.getAttachments()).thenReturn(List.of(att));
                        return service.render("![item|width=" + (100 + i) + "](img-" + i + ".png) KEY-" + i,
                                new IssueRenderContext(issue));
                    })
                    .toList();

            List<Future<String>> futures = pool.invokeAll(tasks);
            for (int i = 0; i < futures.size(); i++) {
                String html = futures.get(i).get();
                assertTrue(html.contains("/secure/attachment/" + (1000L + i) + "/img-" + i + ".png"));
                assertTrue(html.contains("width=\"" + (100 + i) + "\""));
                assertTrue(html.contains("KEY-" + i));
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void rendersSpoilersSafelyAndPreservesSpoilerSyntaxInsideCodeFences() {
        GfmMarkdownService service = new GfmMarkdownService();
        String md = """
                :::spoiler Логи ошибки <script>alert(1)</script>
                **Внутри** `код` и список:
                - пункт 1
                :::

                <details open onclick="alert(1)">
                <summary onmouseover="alert(2)">GitHub Spoiler</summary>

                Текст внутри HTML-спойлера
                </details>

                ```markdown
                :::spoiler Это пример в коде
                не превращается в тег
                :::
                ```
                """;

        String html = service.render(md);
        Document doc = Jsoup.parseBodyFragment(html);

        Elements details = doc.select("details");
        assertEquals(2, details.size());

        Element first = details.get(0);
        assertTrue(first.hasClass("gfm-spoiler"));
        assertEquals("Логи ошибки <script>alert(1)</script>", first.selectFirst("summary").text());
        assertFalse(html.contains("<script>alert(1)</script>"));
        assertEquals("Внутри", first.selectFirst("strong").text());

        Element second = details.get(1);
        assertTrue(second.hasAttr("open"));
        assertFalse(second.hasAttr("onclick"));
        assertFalse(second.selectFirst("summary").hasAttr("onmouseover"));
        assertEquals("GitHub Spoiler", second.selectFirst("summary").text());

        Element codeBlock = doc.selectFirst("pre > code.language-markdown");
        assertNotNull(codeBlock);
        assertTrue(codeBlock.text().contains(":::spoiler Это пример в коде"));
    }

    @Test
    void preservesLegacyJiraWikiCodeNoformatAndQuoteBlocksInComments() {
        GfmMarkdownService service = new GfmMarkdownService();
        String legacyComment = """
                Старый комментарий:
                {code:java|title=Demo.java}
                System.out.println("hello");
                {code}

                {noformat}
                RAW_STACK_LINE_1
                RAW_STACK_LINE_2
                {noformat}

                {quote}
                Цитата из старого комментария
                {quote}
                """;

        String html = service.render(legacyComment);
        Document doc = Jsoup.parseBodyFragment(html);

        Element javaCode = doc.selectFirst("pre > code.language-java");
        assertNotNull(javaCode);
        assertTrue(javaCode.text().contains("System.out.println(\"hello\");"));

        assertTrue(doc.select("pre > code").size() >= 2);
        assertTrue(html.contains("RAW_STACK_LINE_1"));

        Element bq = doc.selectFirst("blockquote");
        assertNotNull(bq);
        assertTrue(bq.text().contains("Цитата из старого комментария"));
    }

    @Test
    void preservesLegacyJiraWikiHeadingsMonospaceNestedBulletsAndLinks() {
        GfmMarkdownService service = new GfmMarkdownService();
        String legacyComment = """
                h3. 1. Что показывает UI
                В dashboard.js ({{{}#hero-score{}}}) выводится {{evt.score}} (в {{{}%{}}}):
                ** для сотрудника ({{{}role="staff"{}}}) — балл совпадения;
                ** для посетителя — с профилем {}посетителя{}, порог {}{{0.50}}{}.
                {color:#172b4d}Цветной текст{color} и [документация|https://example.com/docs] и [https://example.com/raw].
                bq. Одиночная цитата
                {panel:title=Важно}
                Текст внутри панели с {{inline_key}}
                {panel}
                Markdown code span `{{keep_literal}}` и объект {} остаются.
                """;

        String html = service.render(legacyComment);
        Document doc = Jsoup.parseBodyFragment(html);

        Element h3 = doc.selectFirst("h3");
        assertNotNull(h3);
        assertEquals("1. Что показывает UI", h3.text());

        Elements items = doc.select("ul > li");
        assertEquals(2, items.size());
        assertTrue(items.get(0).text().contains("для сотрудника"));
        assertTrue(items.get(1).text().contains("профилем посетителя"));
        assertFalse(html.contains("{{{}"));
        assertFalse(html.contains("{}{{"));
        assertFalse(html.contains("{color"));

        Elements codes = doc.select("code");
        List<String> codeTexts = codes.eachText();
        assertTrue(codeTexts.contains("#hero-score"));
        assertTrue(codeTexts.contains("evt.score"));
        assertTrue(codeTexts.contains("%"));
        assertTrue(codeTexts.contains("role=\"staff\""));
        assertTrue(codeTexts.contains("0.50"));
        assertTrue(codeTexts.contains("inline_key"));
        assertTrue(codeTexts.contains("{{keep_literal}}"));

        Element labeledLink = doc.selectFirst("a[href=https://example.com/docs]");
        assertNotNull(labeledLink);
        assertEquals("документация", labeledLink.text());
        assertNotNull(doc.selectFirst("a[href=https://example.com/raw]"));

        assertTrue(doc.select("blockquote").size() >= 2);
        assertTrue(doc.text().contains("Цветной текст"));
        assertTrue(doc.text().contains("и объект {} остаются"));
    }
}

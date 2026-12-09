package io.jollydarwin.jira.markdown.render;

import com.atlassian.jira.issue.RendererManager;
import com.atlassian.jira.issue.fields.renderer.IssueRenderContext;
import com.atlassian.sal.api.ApplicationProperties;
import com.atlassian.sal.api.UrlMode;
import org.commonmark.Extension;
import org.commonmark.ext.autolink.AutolinkExtension;
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.ext.task.list.items.TaskListItemsExtension;
import org.commonmark.node.Image;
import org.commonmark.node.Link;
import org.commonmark.node.Node;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.html.AttributeProvider;
import org.commonmark.renderer.html.HtmlRenderer;
import org.jsoup.nodes.Entities;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Thread-safe server-side GitHub Flavored Markdown renderer for Jira Data Center 10.7.4.
 * Combines CommonMark GFM extensions, AST-safe Jira integrations (attachments, mentions, issue keys),
 * and strict JSoup XSS sanitization.
 */
public class GfmMarkdownService {

    private static final List<Extension> EXTENSIONS = List.of(
            TablesExtension.create(),
            StrikethroughExtension.create(),
            TaskListItemsExtension.create(),
            AutolinkExtension.create()
    );

    private static final Parser PARSER = Parser.builder()
            .extensions(EXTENSIONS)
            .build();

    private static final ThreadLocal<RenderMetadata> CURRENT_RENDER = new ThreadLocal<>();

    private static final HtmlRenderer HTML_RENDERER = HtmlRenderer.builder()
            .extensions(EXTENSIONS)
            .softbreak("<br />\n")
            .attributeProviderFactory(context -> new JiraAttributeProvider())
            .build();

    private final RendererManager rendererManager;
    private final ApplicationProperties applicationProperties;

    /**
     * Creates a standalone {@link GfmMarkdownService} without Jira OSGi services
     * (mentions fall back to profile links and context path defaults to empty string).
     */
    public GfmMarkdownService() {
        this(null, null);
    }

    /**
     * Creates a {@link GfmMarkdownService} integrated with Jira's {@link RendererManager}
     * and SAL {@link ApplicationProperties}.
     *
     * @param rendererManager       optional Jira renderer manager for delegating {@code [~user]} mentions
     * @param applicationProperties optional SAL application properties for resolving context path
     */
    public GfmMarkdownService(RendererManager rendererManager, ApplicationProperties applicationProperties) {
        this.rendererManager = rendererManager;
        this.applicationProperties = applicationProperties;
    }

    /**
     * Renders GFM markdown without an issue context.
     *
     * @param markdown source markdown text (may be {@code null})
     * @return sanitized HTML string (never {@code null})
     */
    public String render(String markdown) {
        return render(markdown, null);
    }

    /**
     * Renders GFM markdown in the context of a Jira issue (for attachment resolution and mentions).
     *
     * @param markdown source markdown text (may be {@code null})
     * @param context  optional Jira {@link IssueRenderContext}
     * @return sanitized HTML string (never {@code null})
     */
    private static final Pattern SPOILER_OPEN = Pattern.compile("^\\s*::: ?spoiler(?:\\s+(.*))?\\s*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern SPOILER_CLOSE = Pattern.compile("^\\s*:::\\s*$");
    private static final Pattern WIKI_CODE_OPEN = Pattern.compile("^\\s*\\{code(?::([^}]*))?\\}\\s*(.*)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern WIKI_NOFORMAT_OPEN = Pattern.compile("^\\s*\\{noformat(?::[^}]*)?\\}\\s*(.*)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern WIKI_QUOTE_OPEN = Pattern.compile("^\\s*\\{quote\\}\\s*(.*)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern WIKI_PANEL_OPEN = Pattern.compile("^\\s*\\{panel(?::([^}]*))?\\}\\s*(.*)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern WIKI_LANG_EXTRACT = Pattern.compile("^(?:lang(?:uage)?=)?([a-zA-Z0-9_+#.-]+)");
    private static final Pattern WIKI_HEADING = Pattern.compile("^h([1-6])\\.\\s+(.+)$");
    private static final Pattern WIKI_NESTED_BULLET = Pattern.compile("^(\\*{2,6})\\s+(.+)$");
    private static final Pattern WIKI_BQ = Pattern.compile("^bq\\.\\s+(.+)$");
    private static final Pattern WIKI_MONO_ESCAPED = Pattern.compile("\\{\\{\\{\\}([^\\n{}]+?)\\{\\}\\}\\}");
    private static final Pattern WIKI_MONO_WRAPPED = Pattern.compile("\\{\\}\\{\\{([^\\n{}]+?)\\}\\}\\{\\}");
    private static final Pattern WIKI_MONO = Pattern.compile("\\{\\{([^\\n{}]+?)\\}\\}");
    private static final Pattern WIKI_EMPTY_BRACE_PREFIX = Pattern.compile("(?<=^|[\\s(\\[])\\{\\}(?=\\S)");
    private static final Pattern WIKI_EMPTY_BRACE_SUFFIX = Pattern.compile("(?<=\\S)\\{\\}(?=[\\s.,;:!?\\])]|$)");
    private static final Pattern WIKI_COLOR_TAG = Pattern.compile("\\{color(?::[^}]*)?\\}", Pattern.CASE_INSENSITIVE);
    private static final Pattern WIKI_LINK_LABELED = Pattern.compile("\\[([^\\]|\\n]+)\\|(https?://[^\\]\\s]+|mailto:[^\\]\\s]+)\\]");
    private static final Pattern WIKI_LINK_BARE = Pattern.compile("\\[(https?://[^\\]\\s]+)\\]");
    private static final Pattern INLINE_CODE_SPAN = Pattern.compile("(`+[^`]+`+)");

    public String render(String markdown, IssueRenderContext context) {
        if (markdown == null || markdown.isEmpty()) {
            return "";
        }

        String normalized = preprocessCustomBlocks(markdown);
        Node document = PARSER.parse(normalized);
        RenderMetadata metadata = new RenderMetadata();
        String contextPath = resolveContextPath();

        document.accept(new JiraAstTransformer(context, contextPath, rendererManager, metadata));

        String rawHtml;
        CURRENT_RENDER.set(metadata);
        try {
            rawHtml = HTML_RENDERER.render(document);
        } finally {
            CURRENT_RENDER.remove();
        }

        return HtmlSanitizer.sanitize(rawHtml);
    }

    /**
     * Fast single-pass O(n) preprocessor supporting:
     * 1) Custom Markdown spoilers: {@code :::spoiler Title ... :::} -> {@code <details><summary>...</summary>...</details>}
     * 2) Legacy Jira Wiki syntax in old comments:
     *    - Blocks: {@code {code:lang}}, {@code {noformat}}, {@code {quote}}, {@code {panel}}
     *    - Headings & quotes: {@code h1. .. h6.}, {@code bq. }
     *    - Nested bullet lists: {@code ** item}, {@code *** item}
     *    - Monospace & Visual Editor brace artifacts: {@code {{code}}}, {@code {{{}code{}}}}, {@code {}{{code}}{}}, {@code {}word{}}
     *    - Links & color tags: {@code [label|https://...]}, {@code [https://...]}, {@code {color:...}...{color}}
     * Never modifies content inside fenced code blocks ({@code ```}) or inline backtick code spans.
     */
    static String preprocessCustomBlocks(String markdown) {
        String lower = markdown.toLowerCase(Locale.ROOT);
        boolean mayHaveSpoiler = lower.contains(":::");
        boolean mayHaveWikiBlock = lower.contains("{code") || lower.contains("{noformat")
                || lower.contains("{quote}") || lower.contains("{panel");
        boolean mayHaveWikiInline = markdown.contains("{{") || markdown.contains("{}")
                || lower.contains("{color")
                || markdown.contains("|http") || markdown.contains("|mailto:") || markdown.contains("[http")
                || containsLegacyWikiLinePrefix(markdown);

        if (!mayHaveSpoiler && !mayHaveWikiBlock && !mayHaveWikiInline) {
            return markdown;
        }

        String[] lines = markdown.replace("\r\n", "\n").split("\n", -1);
        StringBuilder out = new StringBuilder(markdown.length() + 64);

        boolean inFence = false;
        int openSpoilers = 0;
        boolean inWikiCode = false;
        boolean inWikiNoformat = false;
        boolean inWikiQuote = false;
        boolean inWikiPanel = false;

        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];

            if (inWikiCode) {
                int closeIdx = indexOfIgnoreCase(line, "{code}");
                if (closeIdx >= 0) {
                    String before = line.substring(0, closeIdx);
                    if (!before.isEmpty()) {
                        out.append(before).append('\n');
                    }
                    out.append("```\n");
                    String after = line.substring(closeIdx + 6);
                    if (!after.isBlank()) {
                        out.append(mayHaveWikiInline ? normalizeLegacyWikiLine(after) : after).append('\n');
                    }
                    inWikiCode = false;
                } else {
                    out.append(line).append('\n');
                }
                continue;
            }

            if (inWikiNoformat) {
                int closeIdx = indexOfIgnoreCase(line, "{noformat}");
                if (closeIdx >= 0) {
                    String before = line.substring(0, closeIdx);
                    if (!before.isEmpty()) {
                        out.append(before).append('\n');
                    }
                    out.append("```\n");
                    String after = line.substring(closeIdx + 10);
                    if (!after.isBlank()) {
                        out.append(mayHaveWikiInline ? normalizeLegacyWikiLine(after) : after).append('\n');
                    }
                    inWikiNoformat = false;
                } else {
                    out.append(line).append('\n');
                }
                continue;
            }

            if (inWikiQuote || inWikiPanel) {
                String closeTag = inWikiPanel ? "{panel}" : "{quote}";
                int closeIdx = indexOfIgnoreCase(line, closeTag);
                if (closeIdx >= 0) {
                    String before = line.substring(0, closeIdx);
                    if (!before.isBlank()) {
                        out.append("> ").append(mayHaveWikiInline ? normalizeLegacyWikiLine(before) : before).append('\n');
                    }
                    out.append('\n');
                    String after = line.substring(closeIdx + closeTag.length());
                    if (!after.isBlank()) {
                        out.append(mayHaveWikiInline ? normalizeLegacyWikiLine(after) : after).append('\n');
                    }
                    inWikiQuote = false;
                    inWikiPanel = false;
                } else {
                    out.append("> ").append(mayHaveWikiInline ? normalizeLegacyWikiLine(line) : line).append('\n');
                }
                continue;
            }

            if (line.trim().startsWith("```")) {
                inFence = !inFence;
                out.append(line).append('\n');
                continue;
            }

            if (!inFence) {
                if (mayHaveSpoiler) {
                    Matcher spoilerOpen = SPOILER_OPEN.matcher(line);
                    if (spoilerOpen.matches()) {
                        String rawTitle = spoilerOpen.group(1);
                        String title = (rawTitle == null || rawTitle.isBlank()) ? "Подробнее" : rawTitle.trim();
                        out.append("\n<details class=\"gfm-spoiler\">\n<summary>")
                                .append(Entities.escape(title))
                                .append("</summary>\n\n");
                        openSpoilers++;
                        continue;
                    }
                    if (openSpoilers > 0 && SPOILER_CLOSE.matcher(line).matches()) {
                        out.append("\n</details>\n\n");
                        openSpoilers--;
                        continue;
                    }
                }

                if (mayHaveWikiBlock) {
                    Matcher codeOpen = WIKI_CODE_OPEN.matcher(line);
                    if (codeOpen.matches()) {
                        String lang = extractWikiCodeLang(codeOpen.group(1));
                        String rest = codeOpen.group(2) != null ? codeOpen.group(2) : "";
                        int inlineClose = indexOfIgnoreCase(rest, "{code}");
                        out.append("```").append(lang).append('\n');
                        if (inlineClose >= 0) {
                            out.append(rest, 0, inlineClose).append("\n```\n");
                            String tail = rest.substring(inlineClose + 6);
                            if (!tail.isBlank()) {
                                out.append(mayHaveWikiInline ? normalizeLegacyWikiLine(tail) : tail).append('\n');
                            }
                        } else {
                            if (!rest.isEmpty()) {
                                out.append(rest).append('\n');
                            }
                            inWikiCode = true;
                        }
                        continue;
                    }

                    Matcher nofOpen = WIKI_NOFORMAT_OPEN.matcher(line);
                    if (nofOpen.matches()) {
                        String rest = nofOpen.group(1) != null ? nofOpen.group(1) : "";
                        int inlineClose = indexOfIgnoreCase(rest, "{noformat}");
                        out.append("```\n");
                        if (inlineClose >= 0) {
                            out.append(rest, 0, inlineClose).append("\n```\n");
                        } else {
                            if (!rest.isEmpty()) {
                                out.append(rest).append('\n');
                            }
                            inWikiNoformat = true;
                        }
                        continue;
                    }

                    Matcher qOpen = WIKI_QUOTE_OPEN.matcher(line);
                    if (qOpen.matches()) {
                        String rest = qOpen.group(1) != null ? qOpen.group(1) : "";
                        int inlineClose = indexOfIgnoreCase(rest, "{quote}");
                        out.append('\n');
                        if (inlineClose >= 0) {
                            String body = rest.substring(0, inlineClose);
                            out.append("> ").append(mayHaveWikiInline ? normalizeLegacyWikiLine(body) : body).append("\n\n");
                        } else {
                            if (!rest.isBlank()) {
                                out.append("> ").append(mayHaveWikiInline ? normalizeLegacyWikiLine(rest) : rest).append('\n');
                            }
                            inWikiQuote = true;
                        }
                        continue;
                    }

                    Matcher pOpen = WIKI_PANEL_OPEN.matcher(line);
                    if (pOpen.matches()) {
                        String title = extractWikiPanelTitle(pOpen.group(1));
                        String rest = pOpen.group(2) != null ? pOpen.group(2) : "";
                        int inlineClose = indexOfIgnoreCase(rest, "{panel}");
                        out.append('\n');
                        if (!title.isEmpty()) {
                            out.append("> **").append(title).append("**\n");
                        }
                        if (inlineClose >= 0) {
                            String body = rest.substring(0, inlineClose);
                            if (!body.isBlank()) {
                                out.append("> ").append(mayHaveWikiInline ? normalizeLegacyWikiLine(body) : body).append('\n');
                            }
                            out.append('\n');
                        } else {
                            if (!rest.isBlank()) {
                                out.append("> ").append(mayHaveWikiInline ? normalizeLegacyWikiLine(rest) : rest).append('\n');
                            }
                            inWikiPanel = true;
                        }
                        continue;
                    }
                }

                if (mayHaveWikiInline) {
                    line = normalizeLegacyWikiLine(line);
                }
            }

            out.append(line).append('\n');
        }

        if (inWikiCode || inWikiNoformat) {
            out.append("```\n");
        }
        while (openSpoilers > 0) {
            out.append("\n</details>\n");
            openSpoilers--;
        }

        if (out.length() > 0 && out.charAt(out.length() - 1) == '\n' && !markdown.endsWith("\n")) {
            out.setLength(out.length() - 1);
        }
        return out.toString();
    }

    private static boolean containsLegacyWikiLinePrefix(String text) {
        int len = text.length();
        for (int i = 0; i < len; i++) {
            if (i == 0 || text.charAt(i - 1) == '\n') {
                char c = text.charAt(i);
                if (c == 'h' && i + 3 < len && text.charAt(i + 1) >= '1' && text.charAt(i + 1) <= '6'
                        && text.charAt(i + 2) == '.' && text.charAt(i + 3) == ' ') {
                    return true;
                }
                if (c == '*' && i + 2 < len && text.charAt(i + 1) == '*') {
                    int j = i + 2;
                    while (j < len && text.charAt(j) == '*') {
                        j++;
                    }
                    if (j < len && text.charAt(j) == ' ') {
                        return true;
                    }
                }
                if (c == 'b' && i + 3 < len && text.charAt(i + 1) == 'q'
                        && text.charAt(i + 2) == '.' && text.charAt(i + 3) == ' ') {
                    return true;
                }
            }
        }
        return false;
    }

    private static String normalizeLegacyWikiLine(String line) {
        if (line == null || line.isEmpty()) {
            return line;
        }
        String result = line;

        Matcher h = WIKI_HEADING.matcher(result);
        if (h.matches()) {
            int level = Integer.parseInt(h.group(1));
            result = "#".repeat(level) + " " + normalizeLegacyWikiInline(h.group(2));
            return result;
        }

        Matcher bq = WIKI_BQ.matcher(result);
        if (bq.matches()) {
            return "> " + normalizeLegacyWikiInline(bq.group(1));
        }

        Matcher bullet = WIKI_NESTED_BULLET.matcher(result);
        if (bullet.matches()) {
            int level = bullet.group(1).length();
            return "  ".repeat(level - 1) + "- " + normalizeLegacyWikiInline(bullet.group(2));
        }

        return normalizeLegacyWikiInline(result);
    }

    private static String normalizeLegacyWikiInline(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        if (text.indexOf('{') < 0 && text.indexOf('[') < 0) {
            return text;
        }
        // Preserve existing Markdown inline code spans (`...`)
        if (text.indexOf('`') < 0) {
            return transformWikiInlineChunk(text);
        }
        Matcher m = INLINE_CODE_SPAN.matcher(text);
        StringBuilder sb = new StringBuilder(text.length());
        int last = 0;
        while (m.find()) {
            if (m.start() > last) {
                sb.append(transformWikiInlineChunk(text.substring(last, m.start())));
            }
            sb.append(m.group(1));
            last = m.end();
        }
        if (last < text.length()) {
            sb.append(transformWikiInlineChunk(text.substring(last)));
        }
        return sb.toString();
    }

    private static String transformWikiInlineChunk(String chunk) {
        String s = chunk;
        if (s.contains("{{{}") && s.contains("{}}}")) {
            s = replaceWithInlineCode(WIKI_MONO_ESCAPED, s);
        }
        if (s.contains("{}{{") && s.contains("}}{}")) {
            s = replaceWithInlineCode(WIKI_MONO_WRAPPED, s);
        }
        if (s.contains("{{") && s.contains("}}")) {
            s = replaceWithInlineCode(WIKI_MONO, s);
        }
        if (s.contains("{}")) {
            s = WIKI_EMPTY_BRACE_PREFIX.matcher(s).replaceAll("");
            s = WIKI_EMPTY_BRACE_SUFFIX.matcher(s).replaceAll("");
        }
        if (s.indexOf('{') >= 0 && s.toLowerCase(Locale.ROOT).contains("{color")) {
            s = WIKI_COLOR_TAG.matcher(s).replaceAll("");
        }
        if (s.indexOf('[') >= 0) {
            if (s.contains("|http") || s.contains("|mailto:")) {
                s = WIKI_LINK_LABELED.matcher(s).replaceAll("[$1]($2)");
            }
            if (s.contains("[http")) {
                s = WIKI_LINK_BARE.matcher(s).replaceAll("<$1>");
            }
        }
        return s;
    }

    private static String replaceWithInlineCode(Pattern pattern, String input) {
        Matcher m = pattern.matcher(input);
        StringBuilder sb = new StringBuilder(input.length());
        int last = 0;
        while (m.find()) {
            sb.append(input, last, m.start());
            String code = m.group(1);
            if (code.indexOf('`') >= 0) {
                sb.append("`` ").append(code).append(" ``");
            } else {
                sb.append('`').append(code).append('`');
            }
            last = m.end();
        }
        if (last == 0) {
            return input;
        }
        sb.append(input, last, input.length());
        return sb.toString();
    }

    private static String extractWikiPanelTitle(String params) {
        if (params == null || params.isBlank()) {
            return "";
        }
        for (String part : params.split("\\|")) {
            String trimmed = part.trim();
            if (trimmed.toLowerCase(Locale.ROOT).startsWith("title=")) {
                return trimmed.substring(6).trim();
            }
        }
        return "";
    }

    private static int indexOfIgnoreCase(String haystack, String needleLower) {
        if (haystack == null || haystack.isEmpty()) {
            return -1;
        }
        return haystack.toLowerCase(Locale.ROOT).indexOf(needleLower);
    }

    private static String extractWikiCodeLang(String params) {
        if (params == null || params.isBlank()) {
            return "";
        }
        for (String part : params.split("\\|")) {
            String trimmed = part.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            if (trimmed.contains("=") && !trimmed.toLowerCase(Locale.ROOT).startsWith("lang")) {
                continue;
            }
            Matcher m = WIKI_LANG_EXTRACT.matcher(trimmed);
            if (m.find()) {
                return m.group(1);
            }
        }
        return "";
    }

    private String resolveContextPath() {
        if (applicationProperties == null) {
            return "";
        }
        try {
            String baseUrl = applicationProperties.getBaseUrl(UrlMode.RELATIVE);
            if (baseUrl == null) {
                return "";
            }
            String trimmed = baseUrl.trim();
            if (trimmed.isEmpty() || "/".equals(trimmed)) {
                return "";
            }
            while (trimmed.endsWith("/")) {
                trimmed = trimmed.substring(0, trimmed.length() - 1);
            }
            return trimmed;
        } catch (RuntimeException ex) {
            return "";
        }
    }

    private static final class JiraAttributeProvider implements AttributeProvider {

        @Override
        public void setAttributes(Node node, String tagName, Map<String, String> attributes) {
            RenderMetadata metadata = CURRENT_RENDER.get();
            if (metadata == null) {
                return;
            }

            if (node instanceof Image image) {
                applyImageAttributes(image, metadata, attributes);
            } else if (node instanceof Link link) {
                applyLinkAttributes(link, metadata, attributes);
            }
        }

        private static void applyImageAttributes(
                Image image,
                RenderMetadata metadata,
                Map<String, String> attributes
        ) {
            ImageMetadata imgMeta = metadata.getImageMetadata(image);
            if (imgMeta == null) {
                attributes.put("class", "gfm-inline-image");
                return;
            }

            attributes.put("class", imgMeta.isThumbnail() ? "gfm-inline-image gfm-thumbnail" : "gfm-inline-image");
            if (imgMeta.getWidth() != null) {
                attributes.put("width", String.valueOf(imgMeta.getWidth()));
            }
            if (imgMeta.getHeight() != null) {
                attributes.put("height", String.valueOf(imgMeta.getHeight()));
            }
            String style = imgMeta.buildSafeStyle();
            if (!style.isEmpty()) {
                attributes.put("style", style);
            }
            if (imgMeta.getUnresolvedAttachmentName() != null) {
                attributes.put("data-attachment-name", imgMeta.getUnresolvedAttachmentName());
            }
        }

        private static void applyLinkAttributes(
                Link link,
                RenderMetadata metadata,
                Map<String, String> attributes
        ) {
            String issueKey = metadata.getIssueKey(link);
            if (issueKey != null) {
                attributes.put("class", "issue-link");
                attributes.put("data-issue-key", issueKey);
                return;
            }
            String mentionUser = metadata.getMentionUsername(link);
            if (mentionUser != null) {
                attributes.put("class", "user-hover");
                attributes.put("rel", mentionUser);
            }
        }
    }
}

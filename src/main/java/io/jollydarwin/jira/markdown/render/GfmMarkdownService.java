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
    private static final Pattern WIKI_LANG_EXTRACT = Pattern.compile("^(?:lang(?:uage)?=)?([a-zA-Z0-9_+#.-]+)");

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
     * 2) Legacy Jira Wiki blocks in old comments: {@code {code:lang}...{code}}, {@code {noformat}...{noformat}}, {@code {quote}...{quote}}.
     * Never modifies content inside fenced code blocks ({@code ```}).
     */
    static String preprocessCustomBlocks(String markdown) {
        String lower = markdown.toLowerCase(Locale.ROOT);
        boolean mayHaveSpoiler = lower.contains(":::");
        boolean mayHaveWikiBlock = lower.contains("{code") || lower.contains("{noformat") || lower.contains("{quote}");
        if (!mayHaveSpoiler && !mayHaveWikiBlock) {
            return markdown;
        }

        String[] lines = markdown.replace("\r\n", "\n").split("\n", -1);
        StringBuilder out = new StringBuilder(markdown.length() + 64);

        boolean inFence = false;
        int openSpoilers = 0;
        boolean inWikiCode = false;
        boolean inWikiNoformat = false;
        boolean inWikiQuote = false;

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
                        out.append(after).append('\n');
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
                        out.append(after).append('\n');
                    }
                    inWikiNoformat = false;
                } else {
                    out.append(line).append('\n');
                }
                continue;
            }

            if (inWikiQuote) {
                int closeIdx = indexOfIgnoreCase(line, "{quote}");
                if (closeIdx >= 0) {
                    String before = line.substring(0, closeIdx);
                    if (!before.isBlank()) {
                        out.append("> ").append(before).append('\n');
                    }
                    out.append('\n');
                    String after = line.substring(closeIdx + 7);
                    if (!after.isBlank()) {
                        out.append(after).append('\n');
                    }
                    inWikiQuote = false;
                } else {
                    out.append("> ").append(line).append('\n');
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
                                out.append(tail).append('\n');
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
                        if (inlineClose >= 0) {
                            out.append("> ").append(rest, 0, inlineClose).append("\n\n");
                        } else {
                            if (!rest.isBlank()) {
                                out.append("> ").append(rest).append('\n');
                            }
                            inWikiQuote = true;
                        }
                        continue;
                    }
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

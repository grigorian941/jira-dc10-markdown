package io.jollydarwin.jira.markdown.render;

import com.atlassian.jira.issue.Issue;
import com.atlassian.jira.issue.RendererManager;
import com.atlassian.jira.issue.attachment.Attachment;
import com.atlassian.jira.issue.fields.renderer.IssueRenderContext;
import com.atlassian.jira.issue.fields.renderer.JiraRendererPlugin;
import org.commonmark.node.AbstractVisitor;
import org.commonmark.node.Code;
import org.commonmark.node.FencedCodeBlock;
import org.commonmark.node.HtmlBlock;
import org.commonmark.node.HtmlInline;
import org.commonmark.node.Image;
import org.commonmark.node.IndentedCodeBlock;
import org.commonmark.node.Link;
import org.commonmark.node.Node;
import org.commonmark.node.Text;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.util.Collection;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * AST transformer that integrates Jira attachments, {@code [~username]} mentions,
 * {@code PROJ-123} issue links, inline image sizing, and Jira {@code !file.png!} image syntax
 * without modifying code blocks, inline code, HTML blocks, or link destinations.
 */
final class JiraAstTransformer extends AbstractVisitor {

    static final String ISSUE_CONTEXT_KEY = "jira.issue";
    static final String WIKI_RENDERER_TYPE = "atlassian-wiki-renderer";

    private static final Pattern MD_ALT_SIZE_PATTERN = Pattern.compile(
            "^(.*?)\\s*\\|\\s*(width\\s*=\\s*\\d+(?:\\s*[,|]\\s*height\\s*=\\s*\\d+)?|height\\s*=\\s*\\d+(?:\\s*[,|]\\s*width\\s*=\\s*\\d+)?|\\d+(?:x\\d+)?|thumbnail)\\s*$",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern COMBINED_TEXT_TOKEN = Pattern.compile(
            "!([^\\s!|\\r\\n][^!|\\r\\n]*?\\.(?i:png|jpe?g|gif|webp|svg|bmp|ico|tiff?|avif)|(?i:https?://)[^\\s!|\\r\\n]+|[^\\s!|\\r\\n]+(?=\\|(?i:thumbnail|width=|height=|\\d)))(?:\\|([^!\\r\\n]+))?!"
                    + "|\\[~([a-zA-Z0-9._@+\\-]+)\\]"
                    + "|\\b([A-Z][A-Z0-9_]+-\\d+)\\b"
    );

    private static final Pattern WIDTH_PARAM = Pattern.compile("width\\s*=\\s*(\\d+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern HEIGHT_PARAM = Pattern.compile("height\\s*=\\s*(\\d+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern ALT_PARAM = Pattern.compile("alt\\s*=\\s*([^,|]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern SHORTHAND_SIZE_PARAM = Pattern.compile("^(\\d+)(?:x(\\d+))?$", Pattern.CASE_INSENSITIVE);
    private static final Pattern RAW_ANCHOR_OPEN = Pattern.compile("^<a\\b[^>]*>$", Pattern.CASE_INSENSITIVE);
    private static final Pattern RAW_ANCHOR_CLOSE = Pattern.compile("^</a\\s*>$", Pattern.CASE_INSENSITIVE);
    private static final Pattern OUTER_P_WRAPPER = Pattern.compile("^\\s*<p>(.*)</p>\\s*$", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);

    private final IssueRenderContext issueRenderContext;
    private final Issue issue;
    private final String contextPath;
    private final RendererManager rendererManager;
    private final RenderMetadata renderMetadata;

    private int insideLinkDepth;
    private int openRawAnchorDepth;

    JiraAstTransformer(
            IssueRenderContext issueRenderContext,
            String contextPath,
            RendererManager rendererManager,
            RenderMetadata renderMetadata
    ) {
        this.issueRenderContext = issueRenderContext;
        this.issue = extractIssue(issueRenderContext);
        this.contextPath = contextPath == null ? "" : contextPath;
        this.rendererManager = rendererManager;
        this.renderMetadata = renderMetadata;
    }

    @Override
    public void visit(Code code) {
        // Never touch inline code spans
    }

    @Override
    public void visit(FencedCodeBlock fencedCodeBlock) {
        // Never touch fenced code blocks
    }

    @Override
    public void visit(IndentedCodeBlock indentedCodeBlock) {
        // Never touch indented code blocks
    }

    @Override
    public void visit(HtmlBlock htmlBlock) {
        // Never touch raw HTML blocks
    }

    @Override
    public void visit(HtmlInline htmlInline) {
        String literal = htmlInline.getLiteral();
        if (literal != null) {
            String trimmed = literal.trim();
            if (RAW_ANCHOR_OPEN.matcher(trimmed).matches() && !trimmed.endsWith("/>")) {
                openRawAnchorDepth++;
            } else if (RAW_ANCHOR_CLOSE.matcher(trimmed).matches() && openRawAnchorDepth > 0) {
                openRawAnchorDepth--;
            }
        }
    }

    @Override
    public void visit(Link link) {
        String destination = link.getDestination();
        if (destination != null && !destination.isBlank()) {
            String trimmed = destination.trim();
            if (trimmed.startsWith("^") && trimmed.length() > 1) {
                trimmed = trimmed.substring(1).trim();
            }
            if (isLocalAttachmentFilename(trimmed)) {
                ResolvedImage resolved = resolveImageSource(trimmed);
                if (resolved.unresolvedName == null) {
                    link.setDestination(resolved.src);
                }
            }
        }
        insideLinkDepth++;
        try {
            visitChildren(link);
        } finally {
            insideLinkDepth--;
        }
    }

    @Override
    public void visit(Image image) {
        ParsedParams parsedParams = extractAndStripMarkdownImageSize(image);
        ResolvedImage resolved = resolveImageSource(image.getDestination());
        image.setDestination(resolved.src);
        renderMetadata.putImageMetadata(
                image,
                new ImageMetadata(parsedParams.width, parsedParams.height, parsedParams.thumbnail, resolved.unresolvedName)
        );
        // Do not transform text inside image alt
    }

    @Override
    public void visit(Text text) {
        if (insideLinkDepth > 0 || openRawAnchorDepth > 0) {
            return;
        }
        String literal = text.getLiteral();
        if (literal == null || literal.isEmpty()) {
            return;
        }

        Matcher matcher = COMBINED_TEXT_TOKEN.matcher(literal);
        if (!matcher.find()) {
            return;
        }

        int cursor = 0;
        matcher.reset();
        while (matcher.find()) {
            if (matcher.start() > cursor) {
                text.insertBefore(new Text(literal.substring(cursor, matcher.start())));
            }

            if (matcher.group(1) != null) {
                insertJiraImageNode(text, matcher.group(1), matcher.group(2));
            } else if (matcher.group(3) != null) {
                insertMentionNode(text, matcher.group(3));
            } else if (matcher.group(4) != null) {
                insertIssueLinkNode(text, matcher.group(4));
            }

            cursor = matcher.end();
        }

        if (cursor < literal.length()) {
            text.insertBefore(new Text(literal.substring(cursor)));
        }
        text.unlink();
    }

    private void insertJiraImageNode(Node anchor, String rawSource, String rawParams) {
        ParsedParams params = parseImageParams(rawParams);
        ResolvedImage resolved = resolveImageSource(rawSource);
        String alt = params.alt != null ? params.alt : rawSource;

        Image image = new Image(resolved.src, null);
        image.appendChild(new Text(alt));
        renderMetadata.putImageMetadata(
                image,
                new ImageMetadata(params.width, params.height, params.thumbnail, resolved.unresolvedName)
        );
        anchor.insertBefore(image);
    }

    private void insertMentionNode(Node anchor, String username) {
        String wikiRendered = tryRenderMentionViaWiki(username);
        if (wikiRendered != null) {
            HtmlInline htmlInline = new HtmlInline();
            htmlInline.setLiteral(wikiRendered);
            anchor.insertBefore(htmlInline);
            return;
        }

        String href = contextPath + "/secure/ViewProfile.jspa?name=" + urlEncodeQueryParam(username);
        Link link = new Link(href, null);
        link.appendChild(new Text("@" + username));
        renderMetadata.putMentionLink(link, username);
        anchor.insertBefore(link);
    }

    private String tryRenderMentionViaWiki(String username) {
        if (rendererManager == null) {
            return null;
        }
        JiraRendererPlugin wikiRenderer = rendererManager.getRendererForType(WIKI_RENDERER_TYPE);
        if (wikiRenderer == null) {
            return null;
        }
        IssueRenderContext ctx = issueRenderContext != null ? issueRenderContext : new IssueRenderContext(null);
        String rendered = wikiRenderer.render("[~" + username + "]", ctx);
        if (rendered == null || rendered.isBlank()) {
            return null;
        }
        String stripped = stripOuterParagraph(rendered).trim();
        if (stripped.isEmpty() || !stripped.toLowerCase(Locale.ROOT).contains("<a ")) {
            return null;
        }
        return stripped;
    }

    private static String stripOuterParagraph(String html) {
        Matcher m = OUTER_P_WRAPPER.matcher(html);
        if (m.matches()) {
            return m.group(1);
        }
        return html;
    }

    private void insertIssueLinkNode(Node anchor, String issueKey) {
        String href = contextPath + "/browse/" + urlEncodePathSegment(issueKey);
        Link link = new Link(href, null);
        link.appendChild(new Text(issueKey));
        renderMetadata.putIssueLink(link, issueKey);
        anchor.insertBefore(link);
    }

    private ParsedParams extractAndStripMarkdownImageSize(Image image) {
        Node lastChild = image.getLastChild();
        if (lastChild instanceof Text altTextNode) {
            String literal = altTextNode.getLiteral();
            if (literal != null) {
                Matcher matcher = MD_ALT_SIZE_PATTERN.matcher(literal);
                if (matcher.matches()) {
                    String cleanAlt = matcher.group(1).trim();
                    String paramSpec = matcher.group(2);
                    altTextNode.setLiteral(cleanAlt);
                    return parseImageParams(paramSpec);
                }
            }
        }
        return new ParsedParams(null, null, false, null);
    }

    private static ParsedParams parseImageParams(String rawParams) {
        if (rawParams == null || rawParams.isBlank()) {
            return new ParsedParams(null, null, false, null);
        }
        Integer width = null;
        Integer height = null;
        boolean thumbnail = false;
        String alt = null;

        String trimmed = rawParams.trim();
        Matcher shorthand = SHORTHAND_SIZE_PARAM.matcher(trimmed);
        if (shorthand.matches()) {
            width = parsePositiveInt(shorthand.group(1));
            if (shorthand.group(2) != null) {
                height = parsePositiveInt(shorthand.group(2));
            }
            return new ParsedParams(width, height, false, null);
        }

        if (trimmed.toLowerCase(Locale.ROOT).contains("thumbnail")) {
            thumbnail = true;
        }

        Matcher wMatcher = WIDTH_PARAM.matcher(trimmed);
        if (wMatcher.find()) {
            width = parsePositiveInt(wMatcher.group(1));
        }
        Matcher hMatcher = HEIGHT_PARAM.matcher(trimmed);
        if (hMatcher.find()) {
            height = parsePositiveInt(hMatcher.group(1));
        }
        Matcher altMatcher = ALT_PARAM.matcher(trimmed);
        if (altMatcher.find()) {
            alt = altMatcher.group(1).trim();
        }
        return new ParsedParams(width, height, thumbnail, alt);
    }

    private static Integer parsePositiveInt(String raw) {
        if (raw == null) {
            return null;
        }
        try {
            int val = Integer.parseInt(raw.trim());
            return val > 0 ? val : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private ResolvedImage resolveImageSource(String rawDestination) {
        if (rawDestination == null) {
            return new ResolvedImage("", null);
        }
        String src = rawDestination.trim();
        if (src.startsWith("^") && src.length() > 1) {
            src = src.substring(1).trim();
        }
        if (!isLocalAttachmentFilename(src)) {
            return new ResolvedImage(src, null);
        }

        Attachment attachment = findLatestAttachment(src);
        if (attachment != null && attachment.getId() != null && attachment.getFilename() != null) {
            String url = contextPath + "/secure/attachment/" + attachment.getId() + "/" + urlEncodePathSegment(attachment.getFilename());
            return new ResolvedImage(url, null);
        }

        String safeRelative = urlEncodePathSegment(src);
        return new ResolvedImage(safeRelative, src);
    }

    private Attachment findLatestAttachment(String rawFileName) {
        if (issue == null) {
            return null;
        }
        Collection<Attachment> attachments = issue.getAttachments();
        if (attachments == null || attachments.isEmpty()) {
            return null;
        }

        String decodedCandidate = tryDecodeSpaces(rawFileName);
        Attachment best = null;
        for (Attachment candidate : attachments) {
            if (candidate == null || candidate.getFilename() == null) {
                continue;
            }
            String fn = candidate.getFilename();
            if (!fn.equalsIgnoreCase(rawFileName) && !fn.equalsIgnoreCase(decodedCandidate)) {
                continue;
            }
            if (best == null || isNewerAttachment(candidate, best)) {
                best = candidate;
            }
        }
        return best;
    }

    private static boolean isNewerAttachment(Attachment candidate, Attachment currentBest) {
        Timestamp candCreated = candidate.getCreated();
        Timestamp bestCreated = currentBest.getCreated();
        if (candCreated != null && bestCreated != null) {
            int cmp = candCreated.compareTo(bestCreated);
            if (cmp != 0) {
                return cmp > 0;
            }
        } else if (candCreated != null) {
            return true;
        } else if (bestCreated != null) {
            return false;
        }

        long candId = candidate.getId() != null ? candidate.getId() : Long.MIN_VALUE;
        long bestId = currentBest.getId() != null ? currentBest.getId() : Long.MIN_VALUE;
        return candId > bestId;
    }

    private static boolean isLocalAttachmentFilename(String src) {
        if (src.isEmpty()) {
            return false;
        }
        String lower = src.toLowerCase(Locale.ROOT);
        if (lower.startsWith("http://") || lower.startsWith("https://") || lower.startsWith("//")) {
            return false;
        }
        return !src.contains("/") && !src.contains("\\") && !src.contains(":");
    }

    private static Issue extractIssue(IssueRenderContext context) {
        if (context == null) {
            return null;
        }
        if (context.getIssue() != null) {
            return context.getIssue();
        }
        Object paramIssue = context.getParam(ISSUE_CONTEXT_KEY);
        if (paramIssue instanceof Issue) {
            return (Issue) paramIssue;
        }
        return null;
    }

    private static String tryDecodeSpaces(String value) {
        try {
            return URLDecoder.decode(value.replace("+", "%2B"), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException ex) {
            return value;
        }
    }

    private static String urlEncodePathSegment(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static String urlEncodeQueryParam(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private record ParsedParams(Integer width, Integer height, boolean thumbnail, String alt) {
    }

    private record ResolvedImage(String src, String unresolvedName) {
    }
}

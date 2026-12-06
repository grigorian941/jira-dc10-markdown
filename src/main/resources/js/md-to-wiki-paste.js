/**
 * Hybrid Helper: 1-Click Markdown -> Jira Wiki Markup converter
 * for standard non-GFM Jira Wiki fields (when working in legacy Wiki projects).
 */
(function () {
    'use strict';

    function convertMarkdownToJiraWiki(md) {
        if (!md) {
            return '';
        }

        var codePlaceholders = [];
        var out = md.replace(/\r\n/g, '\n');

        // 1. Protect fenced code blocks ```lang ... ```
        out = out.replace(/```([a-zA-Z0-9_+-]*)\n([\s\S]*?)```/g, function (_, lang, code) {
            var header = lang ? '{code:' + lang + '}' : '{code}';
            var token = '@@GFMWIKICODE_' + codePlaceholders.length + '@@';
            codePlaceholders.push(header + '\n' + code.replace(/\n$/, '') + '\n{code}');
            return token;
        });

        // 2. Protect inline code `...`
        out = out.replace(/`([^`\n]+)`/g, function (_, inline) {
            var token = '@@GFMWIKICODE_' + codePlaceholders.length + '@@';
            codePlaceholders.push('{{' + inline + '}}');
            return token;
        });

        // 3. Convert GFM tables
        var lines = out.split('\n');
        var convertedLines = [];
        for (var i = 0; i < lines.length; i++) {
            var line = lines[i];
            var nextLine = i + 1 < lines.length ? lines[i + 1] : '';
            if (/^\s*\|(.+)\|\s*$/.test(line) && /^\s*\|(\s*:?-+:?\s*\|)+\s*$/.test(nextLine)) {
                var headers = line.trim().replace(/^\||\|$/g, '').split('|').map(function (c) { return c.trim(); });
                convertedLines.push('||' + headers.join('||') + '||');
                i++; // skip separator row
                while (i + 1 < lines.length && /^\s*\|(.+)\|\s*$/.test(lines[i + 1])) {
                    i++;
                    var cells = lines[i].trim().replace(/^\||\|$/g, '').split('|').map(function (c) { return c.trim(); });
                    convertedLines.push('|' + cells.join('|') + '|');
                }
                continue;
            }
            convertedLines.push(line);
        }
        out = convertedLines.join('\n');

        // 4. Headings # .. ######
        out = out.replace(/^(#{1,6})\s+(.+)$/gm, function (_, hashes, title) {
            return 'h' + hashes.length + '. ' + title.trim();
        });

        // 5. Task lists & bullet lists
        out = out.replace(/^(\s*)[-*+]\s+\[x\]\s+/gim, '$1* (/) ');
        out = out.replace(/^(\s*)[-*+]\s+\[ \]\s+/gm, '$1* (x) ');
        out = out.replace(/^(\s*)[-*+]\s+/gm, function (full, indent) {
            var depth = Math.floor((indent || '').length / 2) + 1;
            return new Array(depth + 1).join('*') + ' ';
        });
        out = out.replace(/^(\s*)\d+\.\s+/gm, function (full, indent) {
            var depth = Math.floor((indent || '').length / 2) + 1;
            return new Array(depth + 1).join('#') + ' ';
        });

        // 6. Blockquotes & horizontal rules
        out = out.replace(/^>\s?(.*)$/gm, 'bq. $1');
        out = out.replace(/^(?:---|\*\*\*|___)\s*$/gm, '----');

        // 7. Images ![alt](url) -> !url! and Links [text](url) -> [text|url]
        out = out.replace(/!\[([^\]]*)\]\(([^)]+)\)/g, function (_, alt, url) {
            var widthMatch = alt.match(/\|(?:width=)?(\d+)/i);
            return widthMatch ? '!' + url + '|width=' + widthMatch[1] + '!' : '!' + url + '!';
        });
        out = out.replace(/\[([^\]]+)\]\(([^)]+)\)/g, '[$1|$2]');

        // 8. Bold, Italic, Strikethrough
        var boldTokens = [];
        out = out.replace(/\*\*([^*\n]+)\*\*/g, function (_, b) {
            var tok = '@@GFMBOLD_' + boldTokens.length + '@@';
            boldTokens.push('*' + b + '*');
            return tok;
        });
        out = out.replace(/(^|[^*])\*([^*\n]+)\*(?!\*)/g, '$1_$2_');
        out = out.replace(/~~([^~\n]+)~~/g, '-$1-');
        out = out.replace(/@@GFMBOLD_(\d+)@@/g, function (_, idx) {
            return boldTokens[Number(idx)];
        });

        // 9. Restore code blocks
        out = out.replace(/@@GFMWIKICODE_(\d+)@@/g, function (_, idx) {
            return codePlaceholders[Number(idx)];
        });

        return out;
    }

    function attachHelperToWikiTextareas() {
        var wikiFields = document.querySelectorAll('textarea.wiki-textfield:not(.gfm-textarea)');
        wikiFields.forEach(function (ta) {
            if (ta.getAttribute('data-gfm-wiki-helper') === 'true') {
                return;
            }
            ta.setAttribute('data-gfm-wiki-helper', 'true');

            var bar = document.createElement('div');
            bar.className = 'gfm-md2wiki-bar';
            var btn = document.createElement('button');
            btn.type = 'button';
            btn.className = 'gfm-md2wiki-btn';
            btn.title = 'Конвертировать Markdown (выделенный фрагмент или всё поле) в стандартную разметку Jira Wiki';
            btn.textContent = '⇄ MD → Jira Wiki';

            btn.addEventListener('click', function (e) {
                e.preventDefault();
                var start = ta.selectionStart || 0;
                var end = ta.selectionEnd || 0;
                if (start !== end) {
                    var selected = ta.value.substring(start, end);
                    var convertedSel = convertMarkdownToJiraWiki(selected);
                    ta.value = ta.value.substring(0, start) + convertedSel + ta.value.substring(end);
                } else if (ta.value) {
                    ta.value = convertMarkdownToJiraWiki(ta.value);
                }
                ta.dispatchEvent(new Event('input', { bubbles: true }));
                ta.dispatchEvent(new Event('change', { bubbles: true }));
            });

            if (ta.parentNode) {
                ta.parentNode.insertBefore(bar, ta);
                bar.appendChild(btn);
            }
        });
    }

    function init() {
        attachHelperToWikiTextareas();
        if (window.JIRA && typeof window.JIRA.bind === 'function' && window.JIRA.Events && window.JIRA.Events.NEW_CONTENT_ADDED) {
            window.JIRA.bind(window.JIRA.Events.NEW_CONTENT_ADDED, attachHelperToWikiTextareas);
        }
    }

    if (document.readyState === 'loading') {
        document.addEventListener('DOMContentLoaded', init);
    } else {
        init();
    }
})();

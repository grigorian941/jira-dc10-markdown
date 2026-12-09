/**
 * GitHub Flavored Markdown Editor, Inline Screenshot Uploader,
 * LocalStorage Draft Backup, Unsaved-Changes Guard & Lightbox for Jira DC 10.7.4 (v1.1.0)
 */
(function () {
    'use strict';

    var STORAGE_MODE_KEY = 'jira.gfm.editor.mode';
    var DRAFT_PREFIX = 'jira.gfm.draft::';
    var DRAFT_TTL_MS = 14 * 24 * 60 * 60 * 1000; // 14 days
    var localAttachmentPreviewUrls = Object.create(null);
    var activeEditorControllers = [];
    var unsavedModalOpen = false;

    function getContextPath() {
        if (window.WRM && typeof window.WRM.contextPath === 'function') {
            return window.WRM.contextPath() || '';
        }
        if (window.AJS && typeof window.AJS.contextPath === 'function') {
            return window.AJS.contextPath() || '';
        }
        return window.contextPath || '';
    }

    function getAtlToken(form) {
        if (form) {
            var tokenInput = form.querySelector('input[name="atl_token"]');
            if (tokenInput && tokenInput.value) {
                return tokenInput.value;
            }
        }
        if (window.atl_token && typeof window.atl_token === 'string') {
            return window.atl_token;
        }
        if (window.AJS && window.AJS.Meta && typeof window.AJS.Meta.get === 'function') {
            return window.AJS.Meta.get('atl-token') || '';
        }
        var meta = document.querySelector('meta[name="atlassian-token"]');
        return meta ? (meta.getAttribute('content') || '') : '';
    }

    function isCreateDialogContext(textarea) {
        if (!textarea || !textarea.closest) {
            return false;
        }
        if (textarea.closest('#create-issue-dialog, #quick-create-dialog, #create-subtask-dialog, .jira-dialog-create-issue')) {
            return true;
        }
        var form = textarea.closest('form');
        if (form) {
            var action = form.getAttribute('action') || '';
            if (/CreateIssue|QuickCreateIssue|CreateSubTask/i.test(action)) {
                return true;
            }
        }
        return false;
    }

    function isCommentContext(textarea) {
        if (!textarea) {
            return false;
        }
        var name = (textarea.getAttribute('name') || '').toLowerCase();
        var id = (textarea.getAttribute('id') || '').toLowerCase();
        if (name === 'comment' || id === 'comment') {
            return true;
        }
        return Boolean(textarea.closest && textarea.closest('#addcomment, #issue-comment-add, #comment-edit, form[action*="AddComment"], form[action*="EditComment"]'));
    }

    function isInlineEditContext(textarea) {
        if (!textarea || !textarea.closest) {
            return false;
        }
        if (isCreateDialogContext(textarea) || isCommentContext(textarea)) {
            return false;
        }
        if (textarea.closest('#edit-issue-dialog, .jira-dialog-content, #issue-workflow-transition')) {
            return false;
        }
        return Boolean(textarea.closest('.editable-field, form.inline-edit-fields, #description-val, .user-content-block'));
    }

    function resolveIssueContext(textarea) {
        if (isCreateDialogContext(textarea)) {
            var form = textarea.closest ? textarea.closest('form') : null;
            var pidInput = form ? form.querySelector('input[name="pid"], select[name="pid"]') : null;
            return {
                isCreate: true,
                issueId: null,
                issueKey: null,
                projectId: pidInput ? (pidInput.value || 'new') : 'new'
            };
        }

        var issueId = textarea.getAttribute('data-issueid') || null;
        var issueKey = textarea.getAttribute('data-issuekey') || null;

        var parentForm = textarea.closest ? textarea.closest('form') : null;
        if (parentForm && !issueId) {
            var idInput = parentForm.querySelector('input[name="id"]');
            if (idInput && /^\d+$/.test(idInput.value)) {
                issueId = idInput.value;
            }
        }

        if (!issueId && window.JIRA && window.JIRA.Issue && typeof window.JIRA.Issue.getIssueId === 'function') {
            var jiraId = window.JIRA.Issue.getIssueId();
            if (jiraId) {
                issueId = String(jiraId);
            }
        }

        if (window.AJS && window.AJS.Meta && typeof window.AJS.Meta.get === 'function') {
            if (!issueId) {
                var metaId = window.AJS.Meta.get('issue-id');
                if (metaId) {
                    issueId = String(metaId);
                }
            }
            if (!issueKey) {
                var metaKey = window.AJS.Meta.get('issue-key');
                if (metaKey) {
                    issueKey = String(metaKey);
                }
            }
        }

        return {
            isCreate: !issueId && !issueKey,
            issueId: issueId ? Number(issueId) : null,
            issueKey: issueKey || null,
            projectId: null
        };
    }

    /* ======================================================================
       LocalStorage Draft Backup Helpers
       ====================================================================== */

    function getDraftKey(textarea) {
        var ctx = resolveIssueContext(textarea);
        var fieldId = textarea.getAttribute('name') || textarea.getAttribute('id') || 'field';
        if (ctx.isCreate) {
            return DRAFT_PREFIX + 'create::' + (ctx.projectId || 'new') + '::' + fieldId;
        }
        return DRAFT_PREFIX + 'issue::' + (ctx.issueKey || ctx.issueId || 'unknown') + '::' + fieldId;
    }

    function readDraft(key) {
        try {
            var raw = window.localStorage.getItem(key);
            if (!raw) {
                return null;
            }
            var parsed = JSON.parse(raw);
            if (!parsed || typeof parsed.v !== 'string') {
                return null;
            }
            if (parsed.ts && (Date.now() - parsed.ts > DRAFT_TTL_MS)) {
                window.localStorage.removeItem(key);
                return null;
            }
            return parsed;
        } catch (ignore) {
            return null;
        }
    }

    function writeDraft(key, value) {
        try {
            var payload = JSON.stringify({ v: value, ts: Date.now() });
            window.localStorage.setItem(key, payload);
            return true;
        } catch (ignore) {
            return false;
        }
    }

    function removeDraft(key) {
        try {
            window.localStorage.removeItem(key);
        } catch (ignore) {}
    }

    function pruneExpiredDrafts() {
        try {
            var now = Date.now();
            var toDelete = [];
            for (var i = 0; i < window.localStorage.length; i++) {
                var k = window.localStorage.key(i);
                if (k && k.indexOf(DRAFT_PREFIX) === 0) {
                    var parsed = readDraft(k);
                    if (!parsed || (parsed.ts && now - parsed.ts > DRAFT_TTL_MS)) {
                        toDelete.push(k);
                    }
                }
            }
            toDelete.forEach(removeDraft);
        } catch (ignore) {}
    }

    function formatTimeShort(ts) {
        var d = new Date(ts || Date.now());
        var pad = function (n) { return String(n).padStart(2, '0'); };
        return pad(d.getHours()) + ':' + pad(d.getMinutes()) + ':' + pad(d.getSeconds());
    }

    /* ======================================================================
       Text Selection & Formatting Utilities (Fix #7 & #8)
       ====================================================================== */

    function notifyTextareaChanged(textarea) {
        textarea.dispatchEvent(new Event('input', { bubbles: true }));
        textarea.dispatchEvent(new Event('change', { bubbles: true }));
    }

    function focusNoScroll(el) {
        if (!el || typeof el.focus !== 'function') {
            return;
        }
        try {
            el.focus({ preventScroll: true });
        } catch (ignore) {
            el.focus();
        }
    }

    function replaceSelection(textarea, replacement, selectStartOffset, selectEndOffset) {
        var start = textarea.selectionStart || 0;
        var end = textarea.selectionEnd || 0;
        var scrollTop = textarea.scrollTop;

        focusNoScroll(textarea);
        textarea.setSelectionRange(start, end);

        var insertedViaCommand = false;
        try {
            if (typeof document.execCommand === 'function') {
                insertedViaCommand = document.execCommand('insertText', false, replacement);
            }
        } catch (ignore) {
            insertedViaCommand = false;
        }

        if (!insertedViaCommand) {
            var val = textarea.value;
            textarea.value = val.substring(0, start) + replacement + val.substring(end);
        }

        var newStart = start + (typeof selectStartOffset === 'number' ? selectStartOffset : replacement.length);
        var newEnd = start + (typeof selectEndOffset === 'number' ? selectEndOffset : newStart - start);
        textarea.setSelectionRange(newStart, newEnd);
        textarea.scrollTop = scrollTop;
        notifyTextareaChanged(textarea);
    }

    /**
     * Inline formatting wrapper (Bold / Italic / Strike / Inline Code).
     * Strips leading/trailing whitespace & newlines before wrapping so "**" never lands on a new line.
     * Supports toggle-unwrap and multi-line selections cleanly.
     */
    function wrapInlineSelection(textarea, prefix, suffix, placeholder) {
        var start = textarea.selectionStart || 0;
        var end = textarea.selectionEnd || 0;
        var val = textarea.value;
        var selected = val.substring(start, end);

        if (!selected) {
            var emptyFull = prefix + (placeholder || '') + suffix;
            replaceSelection(textarea, emptyFull, prefix.length, prefix.length + (placeholder || '').length);
            return;
        }

        // Preserve leading and trailing whitespace / line breaks outside formatting markers
        var leadMatch = selected.match(/^(\s*)/);
        var trailMatch = selected.match(/(\s*)$/);
        var leadingWs = leadMatch ? leadMatch[1] : '';
        var trailingWs = trailMatch ? trailMatch[1] : '';
        var coreStart = leadingWs.length;
        var coreEnd = selected.length - trailingWs.length;

        if (coreEnd <= coreStart) {
            var wsOnly = prefix + (placeholder || '') + suffix;
            replaceSelection(textarea, leadingWs + wsOnly + trailingWs, leadingWs.length + prefix.length, leadingWs.length + prefix.length + (placeholder || '').length);
            return;
        }

        var core = selected.substring(coreStart, coreEnd);

        // Toggle OFF if already wrapped inside selection
        if (core.length >= prefix.length + suffix.length
            && core.indexOf(prefix) === 0
            && core.lastIndexOf(suffix) === core.length - suffix.length) {
            var unwrapped = core.substring(prefix.length, core.length - suffix.length);
            var fullUnwrapped = leadingWs + unwrapped + trailingWs;
            replaceSelection(textarea, fullUnwrapped, leadingWs.length, leadingWs.length + unwrapped.length);
            return;
        }

        // Toggle OFF if markers are right outside selection (preserving native Ctrl+Z undo stack)
        if (!leadingWs && !trailingWs
            && start >= prefix.length
            && val.substring(start - prefix.length, start) === prefix
            && val.substring(end, end + suffix.length) === suffix) {
            textarea.setSelectionRange(start - prefix.length, end + suffix.length);
            replaceSelection(textarea, core, 0, core.length);
            return;
        }

        // If selection spans multiple lines, wrap each non-empty line independently (keeping # / - prefixes intact)
        if (core.indexOf('\n') !== -1) {
            var wrappedLines = core.split('\n').map(function (line) {
                var m = line.match(/^(\s*(?:#{1,6}\s+|[-*+]\s+(?:\[[ xX]\]\s+)?|\d+\.\s+|>\s+)?)(.*?)(\s*)$/);
                if (!m || !m[2]) {
                    return line;
                }
                return m[1] + prefix + m[2] + suffix + m[3];
            }).join('\n');
            var fullMulti = leadingWs + wrappedLines + trailingWs;
            replaceSelection(textarea, fullMulti, leadingWs.length, leadingWs.length + wrappedLines.length);
            return;
        }

        var full = leadingWs + prefix + core + suffix + trailingWs;
        replaceSelection(textarea, full, leadingWs.length + prefix.length, leadingWs.length + prefix.length + core.length);
    }

    function wrapBlockSelection(textarea, prefix, suffix, placeholder) {
        var start = textarea.selectionStart || 0;
        var end = textarea.selectionEnd || 0;
        var selected = textarea.value.substring(start, end);
        var inner = selected ? selected.replace(/^\n+|\n+$/g, '') : (placeholder || '');
        var full = prefix + inner + suffix;
        replaceSelection(textarea, full, prefix.length, prefix.length + inner.length);
    }

    function toggleLinePrefix(textarea, prefix, numbered) {
        var start = textarea.selectionStart || 0;
        var end = textarea.selectionEnd || 0;
        var val = textarea.value;

        var lineStart = val.lastIndexOf('\n', Math.max(0, start - 1)) + 1;
        // If selection ends right after a newline (e.g. triple-click), don't include the next line
        var effectiveEnd = (end > start && val.charAt(end - 1) === '\n') ? end - 1 : end;
        var lineEndIdx = val.indexOf('\n', effectiveEnd);
        var lineEnd = lineEndIdx === -1 ? val.length : lineEndIdx;

        var block = val.substring(lineStart, lineEnd);
        var lines = block.split('\n');
        var transformed = lines.map(function (line, idx) {
            if (numbered) {
                var numPrefix = (idx + 1) + '. ';
                if (/^\d+\.\s+/.test(line)) {
                    return line.replace(/^\d+\.\s+/, '');
                }
                return numPrefix + line;
            }
            if (line.indexOf(prefix) === 0) {
                return line.substring(prefix.length);
            }
            return prefix + line;
        }).join('\n');

        textarea.setSelectionRange(lineStart, lineEnd);
        replaceSelection(textarea, transformed, 0, transformed.length);
    }

    function cycleImageWidthAtCursor(textarea) {
        var val = textarea.value;
        var pos = textarea.selectionStart || 0;
        var lineStart = val.lastIndexOf('\n', Math.max(0, pos - 1)) + 1;
        var lineEndIdx = val.indexOf('\n', pos);
        var lineEnd = lineEndIdx === -1 ? val.length : lineEndIdx;
        var line = val.substring(lineStart, lineEnd);

        var imgRegex = /!\[([^\]]*)\]\(([^)]+)\)/;
        var match = line.match(imgRegex);
        if (!match) {
            return null;
        }

        var rawAlt = match[1];
        var src = match[2];
        var baseAlt = rawAlt.replace(/\|(?:width=)?\d+(?:x\d+)?$/i, '').trim() || 'screenshot';
        var widthMatch = rawAlt.match(/\|(?:width=)?(\d+)/i);
        var currentWidth = widthMatch ? Number(widthMatch[1]) : 0;

        var presets = [800, 500, 300, 0];
        var nextIdx = presets.indexOf(currentWidth);
        var nextWidth = nextIdx === -1 ? 800 : presets[(nextIdx + 1) % presets.length];

        var newAlt = nextWidth > 0 ? (baseAlt + '|width=' + nextWidth) : baseAlt;
        var updatedLine = line.replace(imgRegex, '![' + newAlt + '](' + src + ')');

        textarea.setSelectionRange(lineStart, lineEnd);
        replaceSelection(textarea, updatedLine, 0, updatedLine.length);
        return nextWidth > 0 ? (nextWidth + 'px') : 'Авто (100%)';
    }

    function handleSmartEnterAndTab(event, textarea) {
        if ((event.ctrlKey || event.metaKey) && !event.altKey) {
            var key = event.key.toLowerCase();
            if (key === 'b') {
                event.preventDefault();
                wrapInlineSelection(textarea, '**', '**', 'жирный текст');
                return;
            }
            if (key === 'i') {
                event.preventDefault();
                wrapInlineSelection(textarea, '*', '*', 'курсив');
                return;
            }
            if (key === 'k') {
                event.preventDefault();
                var sel = textarea.value.substring(textarea.selectionStart || 0, textarea.selectionEnd || 0).trim();
                if (/^https?:\/\//i.test(sel)) {
                    replaceSelection(textarea, '[текст ссылки](' + sel + ')', 1, 13);
                } else {
                    wrapInlineSelection(textarea, '[', '](https://)', sel || 'текст ссылки');
                }
                return;
            }
        }

        if (event.key === 'Tab') {
            event.preventDefault();
            var start = textarea.selectionStart || 0;
            var end = textarea.selectionEnd || 0;
            var val = textarea.value;
            var lineStart = val.lastIndexOf('\n', Math.max(0, start - 1)) + 1;
            var effectiveEnd = (end > start && val.charAt(end - 1) === '\n') ? end - 1 : end;
            var lineEndIdx = val.indexOf('\n', effectiveEnd);
            var lineEnd = lineEndIdx === -1 ? val.length : lineEndIdx;
            var lines = val.substring(lineStart, lineEnd).split('\n');
            var edited = lines.map(function (l) {
                if (event.shiftKey) {
                    return l.replace(/^ {1,2}/, '');
                }
                return '  ' + l;
            }).join('\n');
            textarea.setSelectionRange(lineStart, lineEnd);
            replaceSelection(textarea, edited, 0, edited.length);
            return;
        }

        if (event.key === 'Enter' && !event.shiftKey && !event.ctrlKey && !event.metaKey) {
            var pos = textarea.selectionStart || 0;
            if (pos !== textarea.selectionEnd) {
                return;
            }
            var text = textarea.value;
            var curLineStart = text.lastIndexOf('\n', Math.max(0, pos - 1)) + 1;
            var curLine = text.substring(curLineStart, pos);

            var taskMatch = curLine.match(/^(\s*)([-*+])\s+\[[ xX]\]\s*(.*)$/);
            if (taskMatch) {
                event.preventDefault();
                if (!taskMatch[3].trim()) {
                    textarea.setSelectionRange(curLineStart, pos);
                    replaceSelection(textarea, '');
                } else {
                    replaceSelection(textarea, '\n' + taskMatch[1] + taskMatch[2] + ' [ ] ');
                }
                return;
            }

            var bulletMatch = curLine.match(/^(\s*)([-*+])\s+(.*)$/);
            if (bulletMatch) {
                event.preventDefault();
                if (!bulletMatch[3].trim()) {
                    textarea.setSelectionRange(curLineStart, pos);
                    replaceSelection(textarea, '');
                } else {
                    replaceSelection(textarea, '\n' + bulletMatch[1] + bulletMatch[2] + ' ');
                }
                return;
            }

            var numMatch = curLine.match(/^(\s*)(\d+)\.\s+(.*)$/);
            if (numMatch) {
                event.preventDefault();
                if (!numMatch[3].trim()) {
                    textarea.setSelectionRange(curLineStart, pos);
                    replaceSelection(textarea, '');
                } else {
                    var nextNum = Number(numMatch[2]) + 1;
                    replaceSelection(textarea, '\n' + numMatch[1] + nextNum + '. ');
                }
            }
        }
    }

    /* ======================================================================
       Inline Screenshot Uploader (Existing Issue + Create Issue Dialog)
       ====================================================================== */

    function generateScreenshotFilename(file) {
        var orig = (file && file.name) ? file.name.trim() : '';
        var ext = 'png';
        var extMatch = orig.match(/\.([a-zA-Z0-9]{2,5})$/);
        if (extMatch) {
            ext = extMatch[1].toLowerCase();
        } else if (file && file.type) {
            var mimePart = file.type.split('/')[1];
            if (mimePart) {
                ext = mimePart.replace('jpeg', 'jpg').replace(/[^a-z0-9]/gi, '');
            }
        }

        if (orig && !/^(image|clipboard|paste|blob)(\.[a-z0-9]+)?$/i.test(orig)) {
            return orig.replace(/[\\/:*?"<>|\[\]()]/g, '_');
        }

        var now = new Date();
        var pad = function (n) { return String(n).padStart(2, '0'); };
        var stamp = now.getFullYear()
            + pad(now.getMonth() + 1)
            + pad(now.getDate()) + '-'
            + pad(now.getHours())
            + pad(now.getMinutes())
            + pad(now.getSeconds());
        var rand = Math.random().toString(36).substring(2, 5);
        return 'screenshot-' + stamp + '-' + rand + '.' + ext;
    }

    function uploadToExistingIssue(issueTarget, file, filename) {
        var ctx = getContextPath();
        var formData = new FormData();
        formData.append('file', file, filename);

        return fetch(ctx + '/rest/api/2/issue/' + encodeURIComponent(issueTarget) + '/attachments', {
            method: 'POST',
            credentials: 'same-origin',
            headers: {
                'X-Atlassian-Token': 'no-check'
            },
            body: formData
        }).then(function (resp) {
            if (!resp.ok) {
                throw new Error('HTTP ' + resp.status);
            }
            return resp.json();
        }).then(function (items) {
            var first = Array.isArray(items) && items.length > 0 ? items[0] : null;
            var finalName = (first && first.filename) ? first.filename : filename;
            if (first && first.content) {
                localAttachmentPreviewUrls[finalName.toLowerCase()] = first.content;
            }
            return finalName;
        });
    }

    function resolveProjectMeta(form) {
        var scopes = [form, document];
        var projectId = '';
        var projectKey = '';
        var projectName = '';

        for (var i = 0; i < scopes.length; i++) {
            var root = scopes[i];
            if (!root || !root.querySelector) {
                continue;
            }
            if (!projectId) {
                var pidEl = root.querySelector('select[name="pid"], input[name="pid"], #project, #project-single-select select');
                if (pidEl && pidEl.value && /^\d+$/.test(String(pidEl.value).trim())) {
                    projectId = String(pidEl.value).trim();
                }
            }
            if (!projectKey && !projectName) {
                var fieldEl = root.querySelector('#project-field, input[id$="project-field"]');
                if (fieldEl && fieldEl.value) {
                    var txt = String(fieldEl.value).trim();
                    var keyMatch = txt.match(/\(([A-Z][A-Z0-9_]+)\)\s*$/);
                    if (keyMatch) {
                        projectKey = keyMatch[1];
                        projectName = txt.replace(/\s*\([A-Z][A-Z0-9_]+\)\s*$/, '').trim();
                    } else if (/^[A-Z][A-Z0-9_]+$/.test(txt)) {
                        projectKey = txt;
                    } else {
                        projectName = txt;
                    }
                }
            }
        }

        if (!projectId && window.AJS && window.AJS.Meta && typeof window.AJS.Meta.get === 'function') {
            var metaPid = window.AJS.Meta.get('project-id');
            if (metaPid && /^\d+$/.test(String(metaPid).trim())) {
                projectId = String(metaPid).trim();
            }
        }
        if (!projectKey && window.AJS && window.AJS.Meta && typeof window.AJS.Meta.get === 'function') {
            projectKey = window.AJS.Meta.get('project-key') || '';
        }

        return { projectId: projectId, projectKey: projectKey, projectName: projectName };
    }

    function uploadTemporaryAttachment(form, file, filename) {
        var ctx = getContextPath();
        var targetForm = form || document.querySelector('#create-issue-dialog form, #quick-create-dialog form, form.aui');
        var formTokenInput = targetForm ? targetForm.querySelector('input[name="formToken"]') : document.querySelector('input[name="formToken"]');
        var formToken = formTokenInput ? formTokenInput.value : '';
        if (!formToken && targetForm) {
            formToken = 'gfm-' + Date.now() + '-' + Math.random().toString(36).substring(2, 10);
            var ftHidden = document.createElement('input');
            ftHidden.type = 'hidden';
            ftHidden.name = 'formToken';
            ftHidden.value = formToken;
            targetForm.appendChild(ftHidden);
        }

        var proj = resolveProjectMeta(targetForm);
        var query = 'filename=' + encodeURIComponent(filename)
            + '&contentType=' + encodeURIComponent(file.type || 'image/png')
            + '&formToken=' + encodeURIComponent(formToken)
            + (proj.projectId ? '&projectId=' + encodeURIComponent(proj.projectId) : '')
            + (proj.projectKey ? '&projectKey=' + encodeURIComponent(proj.projectKey) : '')
            + (proj.projectName ? '&projectName=' + encodeURIComponent(proj.projectName) : '');

        return fetch(ctx + '/rest/markdown-gfm/1.0/temp-attachment?' + query, {
            method: 'POST',
            credentials: 'same-origin',
            headers: {
                'X-Atlassian-Token': 'no-check',
                'Content-Type': file.type || 'application/octet-stream'
            },
            body: file
        }).then(function (resp) {
            if (!resp.ok) {
                return resp.text().then(function (txt) {
                    var msg = 'HTTP ' + resp.status;
                    try {
                        var parsed = JSON.parse(txt);
                        if (parsed && parsed.error) { msg = parsed.error; }
                    } catch (ignore) {}
                    throw new Error(msg);
                });
            }
            return resp.json();
        }).then(function (data) {
            var tempId = data && data.id;
            var finalName = (data && data.name) ? data.name : filename;
            if (targetForm && tempId) {
                var existing = targetForm.querySelector('input[name="filetoconvert"][value="' + String(tempId) + '"]');
                if (!existing) {
                    var hiddenCheck = document.createElement('input');
                    hiddenCheck.type = 'checkbox';
                    hiddenCheck.name = 'filetoconvert';
                    hiddenCheck.value = String(tempId);
                    hiddenCheck.checked = true;
                    hiddenCheck.style.display = 'none';
                    targetForm.appendChild(hiddenCheck);
                }
            }
            return finalName;
        });
    }

    function handleImageFilesUpload(files, textarea, setStatus, schedulePreview) {
        var imageFiles = Array.prototype.filter.call(files || [], function (f) {
            return f && f.type && f.type.indexOf('image/') === 0;
        });
        if (!imageFiles.length) {
            return false;
        }

        var issueCtx = resolveIssueContext(textarea);
        var form = textarea.closest ? textarea.closest('form') : null;

        imageFiles.forEach(function (file) {
            var filename = generateScreenshotFilename(file);
            var localBlobUrl = URL.createObjectURL(file);
            localAttachmentPreviewUrls[filename.toLowerCase()] = localBlobUrl;

            var placeholder = '![Загрузка ' + filename + '...]()';
            var prefixNewline = (textarea.selectionStart > 0 && textarea.value.charAt(textarea.selectionStart - 1) !== '\n') ? '\n' : '';
            replaceSelection(textarea, prefixNewline + placeholder + '\n');
            setStatus('Загрузка скриншота ' + filename + '...', 'is-uploading');

            var uploadPromise;
            if (!issueCtx.isCreate && (issueCtx.issueKey || issueCtx.issueId)) {
                uploadPromise = uploadToExistingIssue(issueCtx.issueKey || String(issueCtx.issueId), file, filename);
            } else {
                uploadPromise = uploadTemporaryAttachment(form, file, filename);
            }

            uploadPromise.then(function (finalName) {
                if (finalName.toLowerCase() !== filename.toLowerCase() && !localAttachmentPreviewUrls[finalName.toLowerCase()]) {
                    localAttachmentPreviewUrls[finalName.toLowerCase()] = localBlobUrl;
                }
                if (issueCtx.issueKey) { delete issueAttachmentsCache[String(issueCtx.issueKey)]; }
                if (issueCtx.issueId) { delete issueAttachmentsCache[String(issueCtx.issueId)]; }
                var mdImage = '![' + finalName + '](' + finalName + ')';
                textarea.value = textarea.value.replace(placeholder, mdImage);
                notifyTextareaChanged(textarea);
                setStatus('Скриншот ' + finalName + ' прикреплён', '');
                schedulePreview();
            }).catch(function (err) {
                var fallbackNote = '<!-- Ошибка загрузки ' + filename + ': ' + (err && err.message ? err.message : 'ошибка сети') + ' -->';
                textarea.value = textarea.value.replace(placeholder, fallbackNote);
                notifyTextareaChanged(textarea);
                setStatus('Не удалось загрузить ' + filename + ' (' + (err && err.message ? err.message : 'ошибка') + ')', 'is-error');
            });
        });

        return true;
    }

    /* ======================================================================
       Safe Built-in @Mention & @@Attachment Picker
       ====================================================================== */

    var issueAttachmentsCache = Object.create(null);

    function formatFileSize(bytes) {
        if (!bytes || bytes <= 0) {
            return '';
        }
        if (bytes < 1024) {
            return bytes + ' B';
        }
        if (bytes < 1024 * 1024) {
            return Math.round(bytes / 1024) + ' KB';
        }
        return (bytes / (1024 * 1024)).toFixed(1) + ' MB';
    }

    function isImageAttachment(filename, mimeType) {
        if (mimeType && String(mimeType).toLowerCase().indexOf('image/') === 0) {
            return true;
        }
        return /\.(png|jpe?g|gif|webp|svg|bmp|ico|avif)$/i.test(filename || '');
    }

    function fetchIssueAttachments(textarea) {
        var ctx = resolveIssueContext(textarea);
        var target = (!ctx.isCreate && (ctx.issueKey || ctx.issueId)) ? String(ctx.issueKey || ctx.issueId) : null;

        var collectLocalSessionAttachments = function () {
            var list = [];
            Object.keys(localAttachmentPreviewUrls).forEach(function (k) {
                var url = localAttachmentPreviewUrls[k];
                list.push({
                    filename: k,
                    mimeType: isImageAttachment(k, '') ? 'image/png' : 'application/octet-stream',
                    thumbnail: isImageAttachment(k, '') ? url : null,
                    content: url,
                    size: 0
                });
            });
            return list;
        };

        if (!target) {
            return Promise.resolve(collectLocalSessionAttachments());
        }

        var cached = issueAttachmentsCache[target];
        if (cached && (Date.now() - cached.ts < 10000)) {
            return Promise.resolve(cached.list);
        }

        return fetch(getContextPath() + '/rest/api/2/issue/' + encodeURIComponent(target) + '?fields=attachment', {
            method: 'GET',
            credentials: 'same-origin',
            headers: { 'Accept': 'application/json' }
        }).then(function (r) {
            return r.ok ? r.json() : null;
        }).then(function (data) {
            var raw = (data && data.fields && Array.isArray(data.fields.attachment)) ? data.fields.attachment : [];
            var sorted = raw.slice().sort(function (a, b) {
                return Number(b.id || 0) - Number(a.id || 0);
            });
            issueAttachmentsCache[target] = { ts: Date.now(), list: sorted };
            return sorted;
        }).catch(function () {
            return collectLocalSessionAttachments();
        });
    }

    function setupMentionPicker(textarea, writePane) {
        var menu = document.createElement('div');
        menu.className = 'gfm-mention-menu';
        writePane.appendChild(menu);

        var items = [];
        var pickerKind = 'user'; // 'user' | 'attachment'
        var selectedIdx = 0;
        var activeTokenStart = -1;
        var activeTokenEnd = -1;
        var debounceTimer = null;
        var reqSeq = 0;

        var closeMenu = function () {
            menu.classList.remove('is-open');
            menu.innerHTML = '';
            items = [];
            activeTokenStart = -1;
            activeTokenEnd = -1;
        };

        var pickItem = function (item) {
            if (!item || activeTokenStart < 0) {
                return;
            }
            var inserted = '';
            if (pickerKind === 'attachment') {
                var fname = item.filename || '';
                if (!fname) {
                    return;
                }
                var safeDest = fname.replace(/ /g, '%20');
                if (isImageAttachment(fname, item.mimeType)) {
                    inserted = '![' + fname + '](' + safeDest + ') ';
                } else {
                    inserted = '[' + fname + '](' + safeDest + ') ';
                }
            } else {
                var uname = item.name || item.username || item.key || '';
                if (!uname) {
                    return;
                }
                inserted = '[~' + uname + '] ';
            }
            textarea.setSelectionRange(activeTokenStart, activeTokenEnd);
            replaceSelection(textarea, inserted, inserted.length, inserted.length);
            closeMenu();
        };

        var renderMenu = function (emptyMsg) {
            menu.innerHTML = '';
            var header = document.createElement('div');
            header.className = 'gfm-mention-header';
            header.textContent = pickerKind === 'attachment' ? '📎 Вложения и скрины задачи (@@)' : '👤 Упоминание пользователя (@)';
            menu.appendChild(header);

            if (!items.length) {
                if (emptyMsg) {
                    var empty = document.createElement('div');
                    empty.className = 'gfm-mention-empty';
                    empty.textContent = emptyMsg;
                    menu.appendChild(empty);
                    menu.classList.add('is-open');
                } else {
                    closeMenu();
                }
                return;
            }

            items.forEach(function (item, idx) {
                var btn = document.createElement('button');
                btn.type = 'button';
                btn.className = 'gfm-mention-item' + (idx === selectedIdx ? ' is-selected' : '');

                if (pickerKind === 'attachment') {
                    var fname = item.filename || '';
                    if (isImageAttachment(fname, item.mimeType) && (item.thumbnail || item.content)) {
                        var thumb = document.createElement('img');
                        thumb.className = 'gfm-att-thumb';
                        thumb.src = item.thumbnail || item.content;
                        thumb.alt = '';
                        btn.appendChild(thumb);
                    } else {
                        var icon = document.createElement('span');
                        icon.className = 'gfm-mention-icon';
                        icon.textContent = isImageAttachment(fname, item.mimeType) ? '🖼' : '📎';
                        btn.appendChild(icon);
                    }
                    var fnSpan = document.createElement('span');
                    fnSpan.textContent = fname;
                    btn.appendChild(fnSpan);

                    var sz = formatFileSize(item.size);
                    if (sz) {
                        var szSpan = document.createElement('span');
                        szSpan.className = 'gfm-mention-sub';
                        szSpan.textContent = sz;
                        btn.appendChild(szSpan);
                    }
                } else {
                    var avatar = item.avatarUrl || (item.avatarUrls && (item.avatarUrls['24x24'] || item.avatarUrls['16x16']));
                    if (avatar) {
                        var av = document.createElement('img');
                        av.src = avatar;
                        av.alt = '';
                        btn.appendChild(av);
                    }
                    var label = document.createElement('span');
                    label.textContent = item.displayName || item.name || item.username;
                    btn.appendChild(label);

                    var sub = document.createElement('span');
                    sub.className = 'gfm-mention-sub';
                    sub.textContent = '@' + (item.name || item.username || '');
                    btn.appendChild(sub);
                }

                btn.addEventListener('mousedown', function (e) {
                    e.preventDefault();
                    e.stopPropagation();
                    pickItem(item);
                });
                menu.appendChild(btn);
            });
            menu.classList.add('is-open');
        };

        var fetchUsers = function (query) {
            var ctx = getContextPath();
            var q = encodeURIComponent(query);
            return fetch(ctx + '/rest/api/2/user/picker?showAvatar=true&maxResults=8&query=' + q, {
                method: 'GET',
                credentials: 'same-origin',
                headers: { 'Accept': 'application/json' }
            }).then(function (r) {
                return r.ok ? r.json() : null;
            }).then(function (data) {
                if (data && Array.isArray(data.users) && data.users.length) {
                    return data.users;
                }
                return fetch(ctx + '/rest/api/2/user/search?maxResults=8&includeActive=true&username=' + q, {
                    method: 'GET',
                    credentials: 'same-origin',
                    headers: { 'Accept': 'application/json' }
                }).then(function (r2) {
                    return r2.ok ? r2.json() : [];
                }).then(function (arr) {
                    return Array.isArray(arr) ? arr : [];
                });
            }).catch(function () {
                return [];
            });
        };

        textarea.addEventListener('input', function () {
            var pos = textarea.selectionStart || 0;
            if (pos !== textarea.selectionEnd) {
                closeMenu();
                return;
            }
            var before = textarea.value.substring(0, pos);

            // 1. Check "@@" first -> attached files & screenshots of current issue
            var attMatch = before.match(/(?:^|[\s(])@@([^\s\r\n]{0,50})$/);
            if (attMatch) {
                pickerKind = 'attachment';
                var attQuery = (attMatch[1] || '').toLowerCase();
                activeTokenEnd = pos;
                activeTokenStart = pos - attMatch[0].length + (/^[\s(]/.test(attMatch[0]) ? 1 : 0);

                if (debounceTimer) {
                    clearTimeout(debounceTimer);
                }
                var attReq = ++reqSeq;
                debounceTimer = setTimeout(function () {
                    fetchIssueAttachments(textarea).then(function (allAtts) {
                        if (attReq !== reqSeq) {
                            return;
                        }
                        var filtered = allAtts.filter(function (a) {
                            return !attQuery || String(a.filename || '').toLowerCase().indexOf(attQuery) !== -1;
                        }).slice(0, 12);
                        items = filtered;
                        selectedIdx = 0;
                        renderMenu(filtered.length ? '' : 'К задаче пока нет прикреплённых файлов');
                    });
                }, 80);
                return;
            }

            // 2. Otherwise check single "@" or "[~" -> Jira user mention picker
            var m = before.match(/(?:^|[\s(])(?:@|\[~)([a-zA-Z0-9._\-\u0400-\u04FF ]{0,40})$/);
            if (!m) {
                closeMenu();
                return;
            }
            pickerKind = 'user';
            var query = (m[1] || '').trim();
            if (/\s{2,}/.test(m[1] || '')) {
                closeMenu();
                return;
            }
            activeTokenEnd = pos;
            activeTokenStart = pos - m[0].length + (/^[\s(]/.test(m[0]) ? 1 : 0);

            if (!query) {
                items = [];
                renderMenu('Введите имя или логин... (или @@ для файлов задачи)');
                return;
            }

            if (debounceTimer) {
                clearTimeout(debounceTimer);
            }
            var myReq = ++reqSeq;
            debounceTimer = setTimeout(function () {
                fetchUsers(query).then(function (users) {
                    if (myReq !== reqSeq) {
                        return;
                    }
                    items = users;
                    selectedIdx = 0;
                    renderMenu(users.length ? '' : 'Пользователи не найдены');
                });
            }, 150);
        });

        textarea.addEventListener('keydown', function (e) {
            if (!menu.classList.contains('is-open') || !items.length) {
                return;
            }
            if (e.key === 'ArrowDown') {
                e.preventDefault();
                selectedIdx = (selectedIdx + 1) % items.length;
                renderMenu();
            } else if (e.key === 'ArrowUp') {
                e.preventDefault();
                selectedIdx = (selectedIdx - 1 + items.length) % items.length;
                renderMenu();
            } else if (e.key === 'Enter' || e.key === 'Tab') {
                e.preventDefault();
                e.stopImmediatePropagation();
                pickItem(items[selectedIdx]);
            } else if (e.key === 'Escape') {
                e.preventDefault();
                e.stopPropagation();
                closeMenu();
            }
        }, true);

        textarea.addEventListener('blur', function () {
            setTimeout(closeMenu, 180);
        });
    }

    /* ======================================================================
       Unsaved Changes Dialog (Fix #5)
       ====================================================================== */

    function showUnsavedPrompt(controller) {
        if (unsavedModalOpen) {
            return;
        }
        unsavedModalOpen = true;

        var overlay = document.createElement('div');
        overlay.className = 'gfm-unsaved-overlay';
        overlay.innerHTML =
            '<div class="gfm-unsaved-dialog" role="dialog" aria-modal="true">' +
                '<h3 class="gfm-unsaved-title">Сохранить изменения?</h3>' +
                '<p class="gfm-unsaved-body">В поле Markdown есть несохранённый текст. Выберите, сохранить правки или выйти без сохранения.</p>' +
                '<div class="gfm-unsaved-actions">' +
                    '<button type="button" class="gfm-unsaved-btn" data-action="continue">Продолжить</button>' +
                    '<button type="button" class="gfm-unsaved-btn is-discard" data-action="discard">Выйти без сохранения</button>' +
                    '<button type="button" class="gfm-unsaved-btn is-save" data-action="save">Сохранить</button>' +
                '</div>' +
            '</div>';

        var cleanup = function () {
            unsavedModalOpen = false;
            if (overlay.parentNode) {
                overlay.parentNode.removeChild(overlay);
            }
        };

        overlay.addEventListener('mousedown', function (e) {
            e.stopPropagation();
        }, true);

        overlay.addEventListener('click', function (e) {
            e.stopPropagation();
            var btn = e.target.closest ? e.target.closest('[data-action]') : null;
            if (!btn) {
                return;
            }
            e.preventDefault();
            var action = btn.getAttribute('data-action');
            cleanup();
            if (action === 'save') {
                controller.triggerSave();
            } else if (action === 'discard') {
                controller.triggerDiscard();
            } else {
                controller.textarea.focus();
            }
        });

        document.body.appendChild(overlay);
    }

    /* ======================================================================
       Rendered Viewer Enhancements & Capture-Phase Lightbox (Fix #4)
       ====================================================================== */

    function toggleNthCheckboxInMarkdown(markdown, targetIndex, nextChecked) {
        if (typeof markdown !== 'string') {
            return null;
        }
        var lines = markdown.split('\n');
        var inFence = false;
        var seen = 0;
        var changed = false;

        for (var i = 0; i < lines.length; i++) {
            var line = lines[i];
            if (/^\s*```/.test(line)) {
                inFence = !inFence;
                continue;
            }
            if (inFence) {
                continue;
            }
            var m = line.match(/^(\s*[-*+]\s+\[)([ xX])(\]\s*.*)$/);
            if (m) {
                if (seen === targetIndex) {
                    lines[i] = m[1] + (nextChecked ? 'x' : ' ') + m[3];
                    changed = true;
                    break;
                }
                seen++;
            }
        }
        return changed ? lines.join('\n') : null;
    }

    function resolveRenderedTarget(renderedContainer) {
        if (!renderedContainer) {
            return null;
        }
        // Check if inside a Jira comment block first
        var commentBlock = renderedContainer.closest ? renderedContainer.closest('[id^="comment-"].activity-comment, [id^="comment-"].issue-data-block, [id^="comment-"]') : null;
        if (commentBlock && commentBlock.id) {
            var cm = commentBlock.id.match(/^comment-(\d+)$/);
            if (cm) {
                return { type: 'comment', commentId: cm[1] };
            }
        }
        var direct = renderedContainer.getAttribute('data-gfm-field-id');
        if (direct) {
            return { type: 'field', fieldId: direct };
        }
        var valHost = renderedContainer.closest ? renderedContainer.closest('[id$="-val"]') : null;
        if (valHost && valHost.id) {
            return { type: 'field', fieldId: valHost.id.replace(/-val$/, '') };
        }
        return null;
    }

    function updateNthImageWidthInMarkdown(markdown, targetIndex, widthPx) {
        if (typeof markdown !== 'string') {
            return null;
        }
        var lines = markdown.split('\n');
        var inFence = false;
        var seen = 0;
        var changed = false;
        var imgTokenRegex = /!\[([^\]]*)\]\(([^)]+)\)|!([^\s!|\r\n][^!|\r\n]*?\.(?:png|jpe?g|gif|webp|svg|bmp|ico|tiff?|avif))(?:\|([^!\r\n]+))?!/gi;

        for (var i = 0; i < lines.length; i++) {
            var line = lines[i];
            if (/^\s*```/.test(line)) {
                inFence = !inFence;
                continue;
            }
            if (inFence || line.indexOf('!') === -1) {
                continue;
            }
            lines[i] = line.replace(imgTokenRegex, function (full, mdAlt, mdSrc, wikiFile, wikiParams) {
                if (changed) {
                    return full;
                }
                if (seen !== targetIndex) {
                    seen++;
                    return full;
                }
                seen++;
                changed = true;
                if (typeof mdSrc === 'string') {
                    var baseAlt = (mdAlt || '').replace(/\|(?:width=)?\d+(?:x\d+)?$/i, '').trim() || 'screenshot';
                    var newAlt = widthPx > 0 ? (baseAlt + '|width=' + widthPx) : baseAlt;
                    return '![' + newAlt + '](' + mdSrc + ')';
                }
                if (typeof wikiFile === 'string') {
                    return widthPx > 0 ? ('!' + wikiFile + '|width=' + widthPx + '!') : ('!' + wikiFile + '|thumbnail!');
                }
                return full;
            });
            if (changed) {
                break;
            }
        }
        return changed ? lines.join('\n') : null;
    }

    function persistMarkdownMutation(issueKey, target, mutatorFn) {
        var ctx = getContextPath();
        if (target.type === 'comment') {
            var commentUrl = ctx + '/rest/api/2/issue/' + encodeURIComponent(issueKey) + '/comment/' + encodeURIComponent(target.commentId);
            return fetch(commentUrl, {
                method: 'GET',
                credentials: 'same-origin',
                headers: { 'Accept': 'application/json' }
            }).then(function (r) {
                if (!r.ok) { throw new Error('HTTP ' + r.status); }
                return r.json();
            }).then(function (data) {
                var currentBody = data ? data.body : null;
                var updated = mutatorFn(currentBody);
                if (updated === null) { throw new Error('Target token not found'); }
                return fetch(commentUrl, {
                    method: 'PUT',
                    credentials: 'same-origin',
                    headers: {
                        'Content-Type': 'application/json',
                        'X-Atlassian-Token': 'no-check'
                    },
                    body: JSON.stringify({ body: updated })
                });
            }).then(function (putResp) {
                if (!putResp.ok) { throw new Error('HTTP ' + putResp.status); }
            });
        }

        var issueUrl = ctx + '/rest/api/2/issue/' + encodeURIComponent(issueKey);
        return fetch(issueUrl + '?fields=' + encodeURIComponent(target.fieldId), {
            method: 'GET',
            credentials: 'same-origin',
            headers: { 'Accept': 'application/json' }
        }).then(function (r) {
            if (!r.ok) { throw new Error('HTTP ' + r.status); }
            return r.json();
        }).then(function (data) {
            var currentVal = data && data.fields ? data.fields[target.fieldId] : null;
            var updated = mutatorFn(currentVal);
            if (updated === null) { throw new Error('Target token not found'); }
            var body = { fields: {} };
            body.fields[target.fieldId] = updated;
            return fetch(issueUrl, {
                method: 'PUT',
                credentials: 'same-origin',
                headers: {
                    'Content-Type': 'application/json',
                    'X-Atlassian-Token': 'no-check'
                },
                body: JSON.stringify(body)
            });
        }).then(function (putResp) {
            if (!putResp.ok) { throw new Error('HTTP ' + putResp.status); }
        });
    }

    function resolvePageIssueKey() {
        if (window.AJS && window.AJS.Meta && typeof window.AJS.Meta.get === 'function') {
            var k = window.AJS.Meta.get('issue-key') || window.AJS.Meta.get('issue-id');
            if (k) {
                return String(k);
            }
        }
        if (window.JIRA && window.JIRA.Issue && typeof window.JIRA.Issue.getIssueId === 'function') {
            var id = window.JIRA.Issue.getIssueId();
            if (id) {
                return String(id);
            }
        }
        var keyLink = document.querySelector('#key-val, a.issue-link[data-issue-key]');
        if (keyLink) {
            return keyLink.getAttribute('data-issue-key') || (keyLink.textContent || '').trim();
        }
        return null;
    }

    function handleHoverImageResizeClick(sizeBtn) {
        var wrap = sizeBtn.closest ? sizeBtn.closest('.gfm-img-wrap') : null;
        var container = sizeBtn.closest ? sizeBtn.closest('.gfm-rendered-content') : null;
        var img = wrap ? wrap.querySelector('img') : null;
        if (!wrap || !container || !img) {
            return;
        }
        var targetWidth = Number(sizeBtn.getAttribute('data-gfm-width') || 0);
        var allImgs = Array.prototype.slice.call(container.querySelectorAll('img'));
        var idx = allImgs.indexOf(img);
        if (idx < 0) {
            return;
        }

        var prevWidthAttr = img.getAttribute('width');
        var prevStyleMaxWidth = img.style.maxWidth;

        // Optimistic UI update
        if (targetWidth > 0) {
            img.setAttribute('width', String(targetWidth));
            img.style.maxWidth = targetWidth + 'px';
            img.style.height = 'auto';
        } else {
            img.removeAttribute('width');
            img.style.maxWidth = '';
            img.style.height = '';
        }
        wrap.querySelectorAll('.gfm-img-size-btn').forEach(function (b) {
            b.classList.toggle('is-active', Number(b.getAttribute('data-gfm-width') || 0) === targetWidth);
        });

        // Case 1: Live Preview / Split inside active editor -> update textarea (with Ctrl+Z!)
        var editorRoot = container.closest ? container.closest('.gfm-editor-root') : null;
        if (editorRoot) {
            var ta = editorRoot.querySelector('textarea.gfm-textarea');
            if (ta) {
                var updated = updateNthImageWidthInMarkdown(ta.value, idx, targetWidth);
                if (updated !== null) {
                    ta.setSelectionRange(0, ta.value.length);
                    replaceSelection(ta, updated, updated.length, updated.length);
                }
            }
            return;
        }

        // Case 2: View Issue field or Comment -> persist via Jira REST API
        var issueKey = resolvePageIssueKey();
        var target = resolveRenderedTarget(container);
        if (!issueKey || !target) {
            return;
        }

        persistMarkdownMutation(issueKey, target, function (md) {
            return updateNthImageWidthInMarkdown(md, idx, targetWidth);
        }).catch(function () {
            // Rollback if user has no edit permission
            if (prevWidthAttr) {
                img.setAttribute('width', prevWidthAttr);
            } else {
                img.removeAttribute('width');
            }
            img.style.maxWidth = prevStyleMaxWidth;
        });
    }

    function handleInteractiveCheckboxClick(checkbox) {
        var container = checkbox.closest ? checkbox.closest('.gfm-rendered-content') : null;
        if (!container) {
            return;
        }
        var allBoxes = Array.prototype.slice.call(container.querySelectorAll('input[type="checkbox"]'));
        var idx = allBoxes.indexOf(checkbox);
        if (idx < 0) {
            return;
        }

        var nextChecked = !checkbox.checked;
        checkbox.checked = nextChecked;

        // Case 1: Live Preview / Split inside an active GFM editor -> update textarea directly (with Ctrl+Z!)
        var editorRoot = container.closest ? container.closest('.gfm-editor-root') : null;
        if (editorRoot) {
            var ta = editorRoot.querySelector('textarea.gfm-textarea');
            if (ta) {
                var updated = toggleNthCheckboxInMarkdown(ta.value, idx, nextChecked);
                if (updated !== null) {
                    ta.setSelectionRange(0, ta.value.length);
                    replaceSelection(ta, updated, updated.length, updated.length);
                }
            }
            return;
        }

        // Case 2: View Issue rendered field or Comment -> persist toggle via Jira REST API without opening Inline Edit!
        var issueKey = resolvePageIssueKey();
        var target = resolveRenderedTarget(container);
        if (!issueKey || !target) {
            checkbox.checked = !nextChecked;
            return;
        }

        checkbox.disabled = true;
        persistMarkdownMutation(issueKey, target, function (md) {
            return toggleNthCheckboxInMarkdown(md, idx, nextChecked);
        }).then(function () {
            checkbox.disabled = false;
        }).catch(function () {
            checkbox.checked = !nextChecked;
            checkbox.disabled = false;
        });
    }

    function detectCurrentImgWidthPreset(img) {
        var w = Number(img.getAttribute('width') || 0);
        if (!w && img.style && img.style.maxWidth) {
            var m = String(img.style.maxWidth).match(/^(\d+)px$/);
            if (m) {
                w = Number(m[1]);
            }
        }
        return (w === 300 || w === 500 || w === 800) ? w : 0;
    }

    function enhanceRenderedContainer(container) {
        if (!container) {
            return;
        }

        // Enable interactive GFM task-list checkboxes
        var checkboxes = container.querySelectorAll('input[type="checkbox"]');
        checkboxes.forEach(function (cb) {
            cb.removeAttribute('disabled');
            cb.disabled = false;
        });

        // Hydrate staged temporary screenshots & attach lightweight CSS-hover resize bar
        var imgs = container.querySelectorAll('img');
        imgs.forEach(function (img) {
            var name = (img.getAttribute('data-attachment-name') || '').toLowerCase();
            if (name && localAttachmentPreviewUrls[name]) {
                img.src = localAttachmentPreviewUrls[name];
            }
            if (img.parentNode && !img.parentNode.classList.contains('gfm-img-wrap')) {
                var wrap = document.createElement('span');
                wrap.className = 'gfm-img-wrap';
                img.parentNode.insertBefore(wrap, img);
                wrap.appendChild(img);

                var activePreset = detectCurrentImgWidthPreset(img);
                var bar = document.createElement('span');
                bar.className = 'gfm-img-size-bar';
                [
                    { w: 300, label: '300' },
                    { w: 500, label: '500' },
                    { w: 800, label: '800' },
                    { w: 0, label: '100%' }
                ].forEach(function (preset) {
                    var b = document.createElement('button');
                    b.type = 'button';
                    b.className = 'gfm-img-size-btn' + (activePreset === preset.w ? ' is-active' : '');
                    b.setAttribute('data-gfm-width', String(preset.w));
                    b.title = preset.w > 0 ? ('Ширина ' + preset.w + 'px') : 'Полная ширина (100%)';
                    b.textContent = preset.label;
                    bar.appendChild(b);
                });
                wrap.appendChild(bar);
            }
        });

        var preBlocks = container.querySelectorAll('pre');
        preBlocks.forEach(function (pre) {
            if (pre.querySelector('.gfm-copy-code-btn')) {
                return;
            }
            var btn = document.createElement('button');
            btn.type = 'button';
            btn.className = 'gfm-copy-code-btn';
            btn.textContent = 'Копировать';
            pre.appendChild(btn);
        });
    }

    function openLightbox(imgSrc, imgAlt) {
        var existing = document.querySelector('.gfm-lightbox-overlay');
        if (existing && existing.parentNode) {
            existing.parentNode.removeChild(existing);
        }
        var overlay = document.createElement('div');
        overlay.className = 'gfm-lightbox-overlay';
        var fullImg = document.createElement('img');
        fullImg.src = imgSrc;
        fullImg.alt = imgAlt || '';
        overlay.appendChild(fullImg);

        var close = function (ev) {
            if (ev) {
                ev.preventDefault();
                ev.stopPropagation();
            }
            if (overlay.parentNode) {
                overlay.parentNode.removeChild(overlay);
            }
            document.removeEventListener('keydown', onKey, true);
        };
        var onKey = function (e) {
            if (e.key === 'Escape') {
                close(e);
            }
        };
        overlay.addEventListener('mousedown', function (ev) {
            ev.stopPropagation();
        }, true);
        overlay.addEventListener('click', close, true);
        document.addEventListener('keydown', onKey, true);
        document.body.appendChild(overlay);
    }

    function getRenderedImageTarget(target) {
        if (!target || target.tagName !== 'IMG') {
            return null;
        }
        if (!target.closest || !target.closest('.gfm-rendered-content')) {
            return null;
        }
        var linkParent = target.closest('a');
        if (linkParent && linkParent.getAttribute('href') && linkParent.getAttribute('href') !== target.getAttribute('src')) {
            return null;
        }
        return target.src ? target : null;
    }

    // Capture-phase interception prevents Jira Inline Edit from opening when clicking an image, resize bar, spoiler summary, checkbox, or Copy button!
    function interceptViewerPointerEvent(e) {
        var sizeBtn = e.target && e.target.closest ? e.target.closest('.gfm-img-size-btn') : null;
        if (sizeBtn) {
            e.preventDefault();
            e.stopPropagation();
            if (typeof e.stopImmediatePropagation === 'function') {
                e.stopImmediatePropagation();
            }
            if (e.type === 'click') {
                handleHoverImageResizeClick(sizeBtn);
            }
            return;
        }

        // Spoiler <summary> toggle: stop propagation so Jira Inline Edit does NOT open, but keep native browser toggle (NO preventDefault)
        var summaryEl = e.target && e.target.closest ? e.target.closest('.gfm-rendered-content summary') : null;
        if (summaryEl) {
            e.stopPropagation();
            if (typeof e.stopImmediatePropagation === 'function') {
                e.stopImmediatePropagation();
            }
            return;
        }

        var checkbox = (e.target && e.target.tagName === 'INPUT' && e.target.type === 'checkbox'
            && e.target.closest && e.target.closest('.gfm-rendered-content')) ? e.target : null;
        if (checkbox) {
            e.preventDefault();
            e.stopPropagation();
            if (typeof e.stopImmediatePropagation === 'function') {
                e.stopImmediatePropagation();
            }
            if (e.type === 'click') {
                handleInteractiveCheckboxClick(checkbox);
            }
            return;
        }

        var copyBtn = e.target && e.target.closest ? e.target.closest('.gfm-copy-code-btn') : null;
        if (copyBtn) {
            e.preventDefault();
            e.stopPropagation();
            if (typeof e.stopImmediatePropagation === 'function') {
                e.stopImmediatePropagation();
            }
            if (e.type === 'click') {
                var pre = copyBtn.closest('pre');
                var codeEl = pre ? pre.querySelector('code') : null;
                var codeText = codeEl ? codeEl.textContent : (pre ? pre.textContent : '');
                if (navigator.clipboard && navigator.clipboard.writeText) {
                    navigator.clipboard.writeText(codeText).then(function () {
                        copyBtn.textContent = '✓ Скопировано';
                        setTimeout(function () { copyBtn.textContent = 'Копировать'; }, 1500);
                    });
                }
            }
            return;
        }

        var imgTarget = getRenderedImageTarget(e.target);
        if (imgTarget) {
            e.preventDefault();
            e.stopPropagation();
            if (typeof e.stopImmediatePropagation === 'function') {
                e.stopImmediatePropagation();
            }
            if (e.type === 'click') {
                openLightbox(imgTarget.src, imgTarget.alt);
            }
        }
    }

    document.addEventListener('pointerdown', interceptViewerPointerEvent, true);
    document.addEventListener('mousedown', interceptViewerPointerEvent, true);
    document.addEventListener('click', interceptViewerPointerEvent, true);

    /* ======================================================================
       Editor Mount & Lifecycle
       ====================================================================== */

    function hideDuplicateLegacyToolbars(textarea) {
        if (!textarea || !textarea.closest) {
            return;
        }
        var container = textarea.closest('.jira-wikifield, .field-group, .editable-field');
        if (!container) {
            return;
        }
        container.querySelectorAll('.wiki-edit-toolbar, .rte-toolbar').forEach(function (tb) {
            tb.style.display = 'none';
        });
    }

    function mountGfmEditor(textarea) {
        if (!textarea || textarea.getAttribute('data-gfm-mounted') === 'true') {
            return;
        }
        textarea.setAttribute('data-gfm-mounted', 'true');

        // Defense-in-depth against Jira mentions-feature (mountPhantomCaret), Wiki RichTextEditor, and Jira auto-expand height jumps
        textarea.classList.remove('wiki-textfield', 'mentionable', 'richeditor-cover', 'aui-expanding-textarea');
        textarea.style.height = '';
        textarea.style.maxHeight = '';
        hideDuplicateLegacyToolbars(textarea);

        // Prevent browser/Jira focus-scroll jump ("turbo scroll" down to comments) when starting text selection at top of long textarea
        textarea.addEventListener('mousedown', function () {
            if (document.activeElement !== textarea) {
                var savedWinX = window.scrollX || window.pageXOffset || 0;
                var savedWinY = window.scrollY || window.pageYOffset || 0;
                var savedTaScroll = textarea.scrollTop;
                var scrollParent = textarea.closest ? textarea.closest('.issue-body-content, #issue-content, .ghx-detail-contents, .jira-dialog-content') : null;
                var savedParentScroll = scrollParent ? scrollParent.scrollTop : 0;

                focusNoScroll(textarea);

                requestAnimationFrame(function () {
                    if (Math.abs((window.scrollY || window.pageYOffset || 0) - savedWinY) > 24) {
                        window.scrollTo(savedWinX, savedWinY);
                    }
                    if (scrollParent && Math.abs(scrollParent.scrollTop - savedParentScroll) > 24) {
                        scrollParent.scrollTop = savedParentScroll;
                    }
                    if (Math.abs(textarea.scrollTop - savedTaScroll) > 40) {
                        textarea.scrollTop = savedTaScroll;
                    }
                });
            }
        }, true);

        var initialValue = textarea.value || '';
        var draftKey = getDraftKey(textarea);
        var inlineMode = isInlineEditContext(textarea);
        var commentMode = isCommentContext(textarea);
        var isSubmitting = false;

        var savedMode = 'write';
        try {
            var m = window.localStorage.getItem(STORAGE_MODE_KEY);
            if (m === 'write' || m === 'split') {
                savedMode = m;
            }
        } catch (ignore) {}

        var root = document.createElement('div');
        root.className = 'gfm-editor-root' + (commentMode ? ' gfm-comment-mode' : '');
        root.setAttribute('data-mode', savedMode);

        var toolbar = document.createElement('div');
        toolbar.className = 'gfm-toolbar';
        toolbar.innerHTML =
            '<div class="gfm-mode-tabs">' +
                '<button type="button" class="gfm-mode-btn" data-set-mode="write" title="Режим редактирования Markdown">✏️ Редактор</button>' +
                '<button type="button" class="gfm-mode-btn" data-set-mode="split" title="Редактор и живое превью бок о бок">◫ Split</button>' +
                '<button type="button" class="gfm-mode-btn" data-set-mode="preview" title="Предпросмотр результата">👁 Превью</button>' +
            '</div>' +
            '<div class="gfm-tool-groups">' +
                '<button type="button" class="gfm-tool-btn" data-cmd="h1" title="Заголовок 1">H1</button>' +
                '<button type="button" class="gfm-tool-btn" data-cmd="h2" title="Заголовок 2">H2</button>' +
                '<button type="button" class="gfm-tool-btn" data-cmd="h3" title="Заголовок 3">H3</button>' +
                '<span class="gfm-tool-sep"></span>' +
                '<button type="button" class="gfm-tool-btn" data-cmd="bold" title="Жирный (Ctrl+B)"><b>B</b></button>' +
                '<button type="button" class="gfm-tool-btn" data-cmd="italic" title="Курсив (Ctrl+I)"><i>I</i></button>' +
                '<button type="button" class="gfm-tool-btn" data-cmd="strike" title="Зачёркнутый"><s>S</s></button>' +
                '<span class="gfm-tool-sep"></span>' +
                '<button type="button" class="gfm-tool-btn" data-cmd="ul" title="Маркированный список">• Список</button>' +
                '<button type="button" class="gfm-tool-btn" data-cmd="ol" title="Нумерованный список">1.</button>' +
                '<button type="button" class="gfm-tool-btn" data-cmd="task" title="Чек-лист задач">☑</button>' +
                '<button type="button" class="gfm-tool-btn" data-cmd="quote" title="Цитата">❝</button>' +
                '<button type="button" class="gfm-tool-btn" data-cmd="spoiler" title="Спойлер (сворачиваемый блок)">▸ Спойлер</button>' +
                '<span class="gfm-tool-sep"></span>' +
                '<button type="button" class="gfm-tool-btn" data-cmd="code" title="Инлайн-код">&lt;/&gt;</button>' +
                '<button type="button" class="gfm-tool-btn" data-cmd="codeblock" title="Блок кода">{ }</button>' +
                '<button type="button" class="gfm-tool-btn" data-cmd="table" title="Вставить таблицу GFM">⊞ Таблица</button>' +
                '<button type="button" class="gfm-tool-btn" data-cmd="link" title="Ссылка (Ctrl+K)">🔗</button>' +
                '<button type="button" class="gfm-tool-btn" data-cmd="mention" title="Упомянуть пользователя Jira (@имя)">@</button>' +
                '<span class="gfm-tool-sep"></span>' +
                '<button type="button" class="gfm-tool-btn" data-cmd="image" title="Загрузить скриншот / изображение (или Ctrl+V из буфера)">🖼 Скрин</button>' +
                '<button type="button" class="gfm-tool-btn" data-cmd="imgsize" title="Изменить ширину скриншота на текущей строке (800px / 500px / 300px / Авто)">↔ Размер</button>' +
                '<span class="gfm-tool-sep"></span>' +
                '<button type="button" class="gfm-tool-btn" data-cmd="fullscreen" title="Развернуть редактор на весь экран (Esc — выход)">⛶</button>' +
                '<button type="button" class="gfm-tool-btn" data-cmd="help" title="Шпаргалка по Markdown и скриншотам">?</button>' +
            '</div>';

        // Prevent toolbar clicks from stealing focus / collapsing textarea selection!
        toolbar.addEventListener('mousedown', function (e) {
            if (e.target && e.target.closest && e.target.closest('button')) {
                e.preventDefault();
            }
        });

        var helpPopover = document.createElement('div');
        helpPopover.className = 'gfm-help-popover';
        helpPopover.innerHTML =
            '<div class="gfm-help-grid">' +
                '<div><b>Скриншоты:</b> <code>Ctrl+V</code> прямо из буфера или перетащите файл мышью</div>' +
                '<div><b>Размер скрина:</b> <code>![описание|width=500](screen.png)</code> или кнопка <b>↔ Размер</b></div>' +
                '<div><b>Форматирование:</b> <code>**жирный**</code>, <code>*курсив*</code>, <code>~~зачёркнутый~~</code></div>' +
                '<div><b>Код:</b> <code>`инлайн`</code> или блок <code>```java ... ```</code></div>' +
                '<div><b>Упоминания и файлы:</b> <code>@имя</code> — человек, <code>@@</code> — вложения и скрины задачи</div>' +
                '<div><b>Спойлер:</b> <code>:::spoiler Заголовок ... :::</code> или <code>&lt;details&gt;&lt;summary&gt;...&lt;/summary&gt;...&lt;/details&gt;</code></div>' +
                '<div><b>Авто-бэкап:</b> текст сохраняется локально каждые 0.4с (защита от отвала VPN)</div>' +
            '</div>';

        var fileInput = document.createElement('input');
        fileInput.type = 'file';
        fileInput.accept = 'image/*';
        fileInput.multiple = true;
        fileInput.style.display = 'none';

        var workspace = document.createElement('div');
        workspace.className = 'gfm-workspace';

        var writePane = document.createElement('div');
        writePane.className = 'gfm-write-pane';

        var previewPane = document.createElement('div');
        previewPane.className = 'gfm-preview-pane gfm-rendered-content';
        previewPane.innerHTML = '<div class="gfm-preview-empty">Предпросмотр появится здесь...</div>';

        var statusBar = document.createElement('div');
        statusBar.className = 'gfm-statusbar';
        statusBar.innerHTML =
            '<span class="gfm-status-hint">GFM Markdown • Вставка скриншотов по <b>Ctrl+V</b> или Drag &amp; Drop</span>' +
            '<span class="gfm-status-right">' +
                '<span class="gfm-draft-indicator"></span>' +
                '<span class="gfm-status-msg"></span>' +
            '</span>';
        var statusMsgEl = statusBar.querySelector('.gfm-status-msg');
        var draftIndEl = statusBar.querySelector('.gfm-draft-indicator');

        var setStatus = function (msg, cls) {
            statusMsgEl.textContent = msg || '';
            statusMsgEl.className = 'gfm-status-msg' + (cls ? ' ' + cls : '');
        };

        var parent = textarea.parentNode;
        parent.insertBefore(root, textarea);
        writePane.appendChild(textarea);
        workspace.appendChild(writePane);
        workspace.appendChild(previewPane);
        root.appendChild(toolbar);
        root.appendChild(helpPopover);
        root.appendChild(fileInput);
        root.appendChild(workspace);
        root.appendChild(statusBar);

        setupMentionPicker(textarea, writePane);

        // Check for existing unrecovered draft in localStorage (Fix #6)
        var existingDraft = readDraft(draftKey);
        if (existingDraft) {
            if (existingDraft.v.trim() === initialValue.trim()) {
                // Server already has the saved version -> silently clean up old draft
                removeDraft(draftKey);
            } else if (existingDraft.v.trim().length > 0) {
                var banner = document.createElement('div');
                banner.className = 'gfm-draft-banner';
                banner.innerHTML =
                    '<span>💾 Найден несохранённый черновик от <b>' + formatTimeShort(existingDraft.ts) + '</b> (' + existingDraft.v.length + ' симв.)</span>' +
                    '<div class="gfm-draft-actions">' +
                        '<button type="button" class="gfm-draft-btn is-primary" data-draft="restore">Восстановить</button>' +
                        '<button type="button" class="gfm-draft-btn" data-draft="dismiss">Удалить</button>' +
                    '</div>';
                banner.addEventListener('click', function (e) {
                    var b = e.target.closest ? e.target.closest('[data-draft]') : null;
                    if (!b) {
                        return;
                    }
                    e.preventDefault();
                    e.stopPropagation();
                    if (b.getAttribute('data-draft') === 'restore') {
                        textarea.value = existingDraft.v;
                        notifyTextareaChanged(textarea);
                        schedulePreview();
                        draftIndEl.textContent = '💾 Восстановлен черновик';
                    } else {
                        removeDraft(draftKey);
                    }
                    if (banner.parentNode) {
                        banner.parentNode.removeChild(banner);
                    }
                });
                root.insertBefore(banner, workspace);
            }
        }

        // Auto-save draft to localStorage with 400ms debounce
        var draftTimer = null;
        var scheduleDraftBackup = function () {
            if (draftTimer) {
                clearTimeout(draftTimer);
            }
            draftTimer = setTimeout(function () {
                var current = textarea.value || '';
                if (current === initialValue || !current.trim()) {
                    removeDraft(draftKey);
                    draftIndEl.textContent = '';
                    return;
                }
                if (writeDraft(draftKey, current)) {
                    draftIndEl.textContent = '💾 Черновик ' + formatTimeShort(Date.now());
                }
            }, 400);
        };

        var previewTimer = null;
        var lastPreviewReqId = 0;

        var renderLivePreview = function () {
            var currentMode = root.getAttribute('data-mode');
            if (currentMode !== 'split' && currentMode !== 'preview') {
                return;
            }
            var md = textarea.value || '';
            if (!md.trim()) {
                previewPane.innerHTML = '<div class="gfm-preview-empty">Пусто — начните вводить Markdown или вставьте скриншот (Ctrl+V)...</div>';
                return;
            }

            var reqId = ++lastPreviewReqId;
            var ctx = resolveIssueContext(textarea);
            fetch(getContextPath() + '/rest/markdown-gfm/1.0/preview', {
                method: 'POST',
                credentials: 'same-origin',
                headers: {
                    'Content-Type': 'application/json',
                    'Accept': 'application/json',
                    'X-Atlassian-Token': 'no-check'
                },
                body: JSON.stringify({
                    markdown: md,
                    issueId: ctx.issueId,
                    issueKey: ctx.issueKey
                })
            }).then(function (r) {
                if (!r.ok) {
                    throw new Error('HTTP ' + r.status);
                }
                return r.json();
            }).then(function (data) {
                if (reqId !== lastPreviewReqId) {
                    return;
                }
                previewPane.innerHTML = (data && data.html) ? data.html : '';
                enhanceRenderedContainer(previewPane);
            }).catch(function () {
                if (reqId !== lastPreviewReqId) {
                    return;
                }
                previewPane.textContent = md;
            });
        };

        var schedulePreview = function () {
            if (previewTimer) {
                clearTimeout(previewTimer);
            }
            previewTimer = setTimeout(renderLivePreview, 200);
        };

        var applyMode = function (mode, persist) {
            root.setAttribute('data-mode', mode);
            toolbar.querySelectorAll('.gfm-mode-btn').forEach(function (btn) {
                btn.classList.toggle('is-active', btn.getAttribute('data-set-mode') === mode);
            });
            if (persist && (mode === 'write' || mode === 'split')) {
                try { window.localStorage.setItem(STORAGE_MODE_KEY, mode); } catch (ignore) {}
            }
            if (mode === 'split' || mode === 'preview') {
                renderLivePreview();
            }
        };

        applyMode(savedMode, false);

        var backdropEl = null;
        var toggleFullscreen = function (forceState) {
            var next = typeof forceState === 'boolean' ? forceState : !root.classList.contains('gfm-fullscreen');
            root.classList.toggle('gfm-fullscreen', next);
            var fsBtn = toolbar.querySelector('[data-cmd="fullscreen"]');
            if (fsBtn) {
                fsBtn.classList.toggle('is-active', next);
            }
            if (next) {
                backdropEl = document.createElement('div');
                backdropEl.className = 'gfm-fullscreen-backdrop';
                backdropEl.addEventListener('click', function () { toggleFullscreen(false); });
                root.parentNode.insertBefore(backdropEl, root);
                if (root.getAttribute('data-mode') === 'write') {
                    applyMode('split', false);
                }
            } else if (backdropEl && backdropEl.parentNode) {
                backdropEl.parentNode.removeChild(backdropEl);
                backdropEl = null;
            }
        };

        document.addEventListener('keydown', function (e) {
            if (e.key === 'Escape' && root.classList.contains('gfm-fullscreen')) {
                e.preventDefault();
                e.stopPropagation();
                toggleFullscreen(false);
            }
        }, true);

        toolbar.addEventListener('click', function (e) {
            var modeBtn = e.target.closest ? e.target.closest('[data-set-mode]') : null;
            if (modeBtn) {
                e.preventDefault();
                applyMode(modeBtn.getAttribute('data-set-mode'), true);
                return;
            }

            var toolBtn = e.target.closest ? e.target.closest('[data-cmd]') : null;
            if (!toolBtn) {
                return;
            }
            e.preventDefault();
            var cmd = toolBtn.getAttribute('data-cmd');

            switch (cmd) {
                case 'h1': toggleLinePrefix(textarea, '# ', false); break;
                case 'h2': toggleLinePrefix(textarea, '## ', false); break;
                case 'h3': toggleLinePrefix(textarea, '### ', false); break;
                case 'bold': wrapInlineSelection(textarea, '**', '**', 'жирный текст'); break;
                case 'italic': wrapInlineSelection(textarea, '*', '*', 'курсив'); break;
                case 'strike': wrapInlineSelection(textarea, '~~', '~~', 'текст'); break;
                case 'ul': toggleLinePrefix(textarea, '- ', false); break;
                case 'ol': toggleLinePrefix(textarea, '', true); break;
                case 'task': toggleLinePrefix(textarea, '- [ ] ', false); break;
                case 'quote': toggleLinePrefix(textarea, '> ', false); break;
                case 'spoiler':
                    wrapBlockSelection(textarea, '\n:::spoiler Подробнее\n', '\n:::\n', 'Скрытый текст, лог или скриншот');
                    break;
                case 'code': wrapInlineSelection(textarea, '`', '`', 'code'); break;
                case 'codeblock':
                    wrapBlockSelection(textarea, '\n```\n', '\n```\n', '// код');
                    break;
                case 'table':
                    replaceSelection(
                        textarea,
                        '\n| Колонка 1 | Колонка 2 | Колонка 3 |\n| --- | --- | --- |\n| Значение 1 | Значение 2 | Значение 3 |\n'
                    );
                    break;
                case 'link':
                    wrapInlineSelection(textarea, '[', '](https://)', 'текст ссылки');
                    break;
                case 'mention':
                    replaceSelection(textarea, '@');
                    break;
                case 'image':
                    fileInput.click();
                    return;
                case 'imgsize':
                    var nextSize = cycleImageWidthAtCursor(textarea);
                    if (nextSize) {
                        setStatus('Ширина скриншота: ' + nextSize, '');
                    } else {
                        setStatus('Поставьте курсор на строку с ![...](...)', '');
                    }
                    break;
                case 'fullscreen':
                    toggleFullscreen();
                    return;
                case 'help':
                    helpPopover.classList.toggle('is-open');
                    toolBtn.classList.toggle('is-active', helpPopover.classList.contains('is-open'));
                    return;
            }
            schedulePreview();
            scheduleDraftBackup();
        });

        fileInput.addEventListener('change', function () {
            if (fileInput.files && fileInput.files.length) {
                handleImageFilesUpload(fileInput.files, textarea, setStatus, schedulePreview);
                fileInput.value = '';
            }
        });

        textarea.addEventListener('keydown', function (e) {
            if (commentMode && (e.ctrlKey || e.metaKey) && e.key === 'Enter') {
                var cForm = textarea.closest ? textarea.closest('form') : null;
                var submitBtn = cForm ? cForm.querySelector('#issue-comment-add-submit, button.submit, button[type="submit"], input[type="submit"]') : null;
                if (submitBtn) {
                    e.preventDefault();
                    removeDraft(draftKey);
                    submitBtn.click();
                    return;
                }
            }
            handleSmartEnterAndTab(e, textarea);
        });

        textarea.addEventListener('input', function () {
            schedulePreview();
            scheduleDraftBackup();
        });

        // Clipboard screenshot paste in capture phase
        textarea.addEventListener('paste', function (e) {
            var cd = e.clipboardData || window.clipboardData;
            if (!cd) {
                return;
            }
            var extracted = [];
            if (cd.items && cd.items.length) {
                for (var i = 0; i < cd.items.length; i++) {
                    if (cd.items[i].type && cd.items[i].type.indexOf('image/') === 0) {
                        var f = cd.items[i].getAsFile();
                        if (f) {
                            extracted.push(f);
                        }
                    }
                }
            } else if (cd.files && cd.files.length) {
                extracted = Array.prototype.slice.call(cd.files);
            }

            if (extracted.length > 0) {
                e.preventDefault();
                e.stopPropagation();
                if (typeof e.stopImmediatePropagation === 'function') {
                    e.stopImmediatePropagation();
                }
                handleImageFilesUpload(extracted, textarea, setStatus, schedulePreview);
            }
        }, true);

        // Drag & drop screenshots
        root.addEventListener('dragover', function (e) {
            if (e.dataTransfer && e.dataTransfer.types && Array.prototype.indexOf.call(e.dataTransfer.types, 'Files') !== -1) {
                e.preventDefault();
                root.classList.add('gfm-drag-over');
            }
        });
        root.addEventListener('dragleave', function (e) {
            if (!root.contains(e.relatedTarget)) {
                root.classList.remove('gfm-drag-over');
            }
        });
        root.addEventListener('drop', function (e) {
            root.classList.remove('gfm-drag-over');
            if (e.dataTransfer && e.dataTransfer.files && e.dataTransfer.files.length) {
                var handled = handleImageFilesUpload(e.dataTransfer.files, textarea, setStatus, schedulePreview);
                if (handled) {
                    e.preventDefault();
                    e.stopPropagation();
                    if (typeof e.stopImmediatePropagation === 'function') {
                        e.stopImmediatePropagation();
                    }
                }
            }
        }, true);

        // Track form submit / cancel for draft cleanup & unsaved-changes guard
        var form = textarea.closest ? textarea.closest('form') : null;
        if (form) {
            form.addEventListener('submit', function () {
                isSubmitting = true;
                initialValue = textarea.value || '';
                // Note: if VPN drops and page reloads with old server text, user still has backup until server value matches!
                // Wait 2.5s and only remove draft if form actually closed/unmounted cleanly.
                setTimeout(function () {
                    if (!document.body.contains(root)) {
                        removeDraft(draftKey);
                    }
                }, 2500);
            });
        }

        var controller = {
            root: root,
            textarea: textarea,
            inlineMode: inlineMode,
            isDirty: function () {
                return !isSubmitting && document.body.contains(root) && (textarea.value || '') !== initialValue;
            },
            triggerSave: function () {
                isSubmitting = true;
                initialValue = textarea.value || '';
                var editable = root.closest ? root.closest('.editable-field, form') : form;
                var submitBtn = editable
                    ? editable.querySelector('button.submit, button[type="submit"], input[type="submit"]')
                    : null;
                if (submitBtn) {
                    submitBtn.click();
                } else if (form && typeof form.requestSubmit === 'function') {
                    form.requestSubmit();
                } else if (form) {
                    form.submit();
                }
                setTimeout(function () {
                    if (!document.body.contains(root)) {
                        removeDraft(draftKey);
                    }
                }, 2500);
            },
            triggerDiscard: function () {
                isSubmitting = true;
                textarea.value = initialValue;
                removeDraft(draftKey);
                var editable = root.closest ? root.closest('.editable-field, form') : form;
                var cancelBtn = editable ? editable.querySelector('button.cancel, a.cancel') : null;
                if (cancelBtn) {
                    cancelBtn.click();
                }
            }
        };

        activeEditorControllers.push(controller);
    }

    // Global Outside-Click Unsaved-Changes Guard for Inline Edit (Fix #5)
    document.addEventListener('mousedown', function (e) {
        if (unsavedModalOpen) {
            return;
        }
        // Prune unmounted editors
        activeEditorControllers = activeEditorControllers.filter(function (c) {
            return document.body.contains(c.root);
        });

        for (var i = 0; i < activeEditorControllers.length; i++) {
            var ctrl = activeEditorControllers[i];
            if (!ctrl.inlineMode || !ctrl.isDirty()) {
                continue;
            }
            var target = e.target;
            if (!target) {
                continue;
            }
            if (ctrl.root.contains(target)) {
                continue;
            }
            if (target.closest && target.closest('.gfm-unsaved-overlay, .gfm-lightbox-overlay, .save-options, button.submit, button.cancel, a.cancel, [type="submit"]')) {
                continue;
            }
            // User clicked outside a dirty Inline Edit Markdown field -> prompt cleanly!
            e.preventDefault();
            e.stopPropagation();
            if (typeof e.stopImmediatePropagation === 'function') {
                e.stopImmediatePropagation();
            }
            showUnsavedPrompt(ctrl);
            return;
        }
    }, true);

    // Protect against accidental tab close / refresh when dirty
    window.addEventListener('beforeunload', function (e) {
        var hasDirty = activeEditorControllers.some(function (c) {
            return c.isDirty();
        });
        if (hasDirty) {
            e.preventDefault();
            e.returnValue = '';
        }
    });

    function scanAndEnhanceAll(scope) {
        var rootNode = (scope && scope.querySelectorAll) ? scope : document;
        rootNode.querySelectorAll('textarea.gfm-textarea').forEach(mountGfmEditor);
        rootNode.querySelectorAll('.gfm-rendered-content').forEach(enhanceRenderedContainer);
    }

    function init() {
        pruneExpiredDrafts();
        scanAndEnhanceAll(document);

        if (window.JIRA && typeof window.JIRA.bind === 'function' && window.JIRA.Events && window.JIRA.Events.NEW_CONTENT_ADDED) {
            window.JIRA.bind(window.JIRA.Events.NEW_CONTENT_ADDED, function (e, $context) {
                var el = ($context && $context[0]) ? $context[0] : document;
                scanAndEnhanceAll(el);
            });
        }

        if (window.MutationObserver && document.body) {
            var scanScheduled = false;
            var observer = new MutationObserver(function () {
                if (scanScheduled) {
                    return;
                }
                scanScheduled = true;
                requestAnimationFrame(function () {
                    scanScheduled = false;
                    scanAndEnhanceAll(document);
                });
            });
            observer.observe(document.body, { childList: true, subtree: true });
        }
    }

    if (document.readyState === 'loading') {
        document.addEventListener('DOMContentLoaded', init);
    } else {
        init();
    }
})();
